package org.thoughtcrime.securesms.googlevoice

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.WorkerThread
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.ui.compose.DayNightPreviews
import org.signal.core.ui.compose.Previews
import org.signal.core.ui.compose.Scaffolds
import org.signal.core.ui.compose.SignalIcons
import org.signal.core.ui.compose.theme.SignalTheme
import org.signal.core.ui.R as CoreUiR
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.BaseActivity
import org.thoughtcrime.securesms.googlevoice.GoogleVoiceCalls.voicemailTranscript
import org.thoughtcrime.securesms.googlevoice.proto.Message
import org.thoughtcrime.securesms.util.DateUtils
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * AllIn: one Google Voice conversation, loaded from Google and re-checked every few seconds while on screen, with a
 * box to reply (text and photos). Sent messages show straight away (see [GoogleVoiceOutbox]), retry by themselves,
 * and are marked Sent, or "Not sent. Tap to retry."
 */
class GoogleVoiceConversationActivity : BaseActivity() {

  companion object {
    private val TAG = Log.tag(GoogleVoiceConversationActivity::class.java)

    private const val EXTRA_THREAD_ID = "thread_id"
    private const val EXTRA_NAME = "name"

    /** How often the open conversation is re-checked for new messages. */
    private const val REFRESH_MS = 5_000L

    /** How often calls and voicemails with this number are re-checked. */
    private const val CALLS_REFRESH_MS = 60_000L

    @JvmStatic
    fun createIntent(context: Context, threadId: String, name: String): Intent {
      return Intent(context, GoogleVoiceConversationActivity::class.java)
        .putExtra(EXTRA_THREAD_ID, threadId)
        .putExtra(EXTRA_NAME, name)
    }
  }

  private val theme = DynamicNoActionBarTheme()

  private var serverMessages by mutableStateOf<List<BubbleMessage>?>(null)
  private var calls by mutableStateOf<List<BubbleMessage>>(emptyList())
  private var error by mutableStateOf<String?>(null)
  private var draft by mutableStateOf("")
  private var attachment by mutableStateOf<PreparedPhoto?>(null)

  private lateinit var threadId: String
  private var recipients: List<String> = emptyList()

  override fun onCreate(savedInstanceState: Bundle?) {
    theme.onCreate(this)
    super.onCreate(savedInstanceState)

    threadId = requireNotNull(intent.getStringExtra(EXTRA_THREAD_ID))
    val name = intent.getStringExtra(EXTRA_NAME) ?: "Google Voice"

    GoogleVoiceOutbox.warmUp()

    setContent {
      SignalTheme {
        // Texts being sent live in GoogleVoiceOutbox, so they survive this screen closing or rotating.
        val outbox by GoogleVoiceOutbox.items.collectAsState()
        GoogleVoiceConversationScreen(
          name = name,
          messages = serverMessages?.let { server ->
            val known = server.mapTo(HashSet()) { it.id }
            (server + calls.filter { it.id !in known }).sortedBy { it.timestamp } +
              outbox.filter { it.threadId == threadId }.map { it.toBubble() }
          },
          error = error,
          draft = draft,
          attachment = attachment?.preview,
          onDraftChange = { draft = it },
          onPhotoPicked = ::onPhotoPicked,
          onRemoveAttachment = { attachment = null },
          onSendClick = ::onSendClick,
          onRetryClick = GoogleVoiceOutbox::retry,
          onNavigationClick = { finish() }
        )
      }
    }

    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.RESUMED) {
        while (true) {
          loadThread()
          delay(REFRESH_MS)
        }
      }
    }

    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.RESUMED) {
        while (true) {
          loadCalls()
          delay(CALLS_REFRESH_MS)
        }
      }
    }
  }

  /** Calls and voicemails live in Google's call threads, found by this conversation's phone number (one-to-one only). */
  private suspend fun loadCalls() {
    // Wait for the thread to tell us the number.
    while (serverMessages == null && error == null) delay(500)
    val number = recipients.singleOrNull() ?: return
    try {
      calls = withContext(Dispatchers.IO) { GoogleVoiceCalls.with(number).map { it.toBubble(showSender = false) } }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't load calls", e)
    }
  }

  override fun onResume() {
    super.onResume()
    theme.onResume(this)
    GoogleVoiceNotifications.openThreadId = threadId
    GoogleVoiceNotifications.cancel(threadId)
  }

  override fun onPause() {
    GoogleVoiceNotifications.openThreadId = null
    GoogleVoiceCalls.stop()
    super.onPause()
  }

  private suspend fun loadThread() {
    try {
      val thread = withContext(Dispatchers.IO) { GoogleVoiceApi.getThread(threadId) }
      recipients = thread?.phoneNumbers.orEmpty()
      val group = recipients.size > 1
      val loaded = withContext(Dispatchers.IO) {
        thread?.messages.orEmpty()
          .filter { it.type == Message.Type.SMS_IN || it.type == Message.Type.SMS_OUT || it.type in GoogleVoiceCalls.CALL_TYPES }
          .sortedBy { it.timestamp }
          .map { it.toBubble(showSender = group) }
      }

      // Once Google lists a message we sent, show Google's copy instead of ours.
      GoogleVoiceOutbox.acknowledge(threadId) { sent -> loaded.any { sent.matches(it) } }
      serverMessages = loaded
      error = null

      if (thread != null && !thread.read) {
        GoogleVoiceInbox.markReadLocally(threadId)
        withContext(Dispatchers.IO) { GoogleVoiceApi.markRead(threadId) }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Couldn't load thread", e)
      if (serverMessages == null) {
        error = if (e is GoogleVoiceException.NotSignedIn) "Signed out of Google Voice. Sign in again in Settings." else "Couldn't load this conversation."
      }
    }
  }

  private fun onPhotoPicked(uri: Uri) {
    lifecycleScope.launch {
      try {
        val (jpeg, preview) = withContext(Dispatchers.IO) { GoogleVoicePhotos.prepareForSending(this@GoogleVoiceConversationActivity, uri) }
        attachment = PreparedPhoto(jpeg, preview)
      } catch (e: Exception) {
        Log.w(TAG, "Couldn't read photo", e)
        Toast.makeText(this@GoogleVoiceConversationActivity, "Couldn't use that photo.", Toast.LENGTH_LONG).show()
      }
    }
  }

  private fun onSendClick() {
    val text = draft.trim()
    val photo = attachment
    if (text.isEmpty() && photo == null) return

    GoogleVoiceOutbox.send(threadId, recipients, text, photo?.jpeg, photo?.preview)
    draft = ""
    attachment = null
  }
}

enum class SendStatus { RECEIVED, SENDING, SENT, FAILED }

data class BubbleMessage(
  val id: String,
  val text: String,
  val timestamp: Long,
  val outgoing: Boolean,
  val attachmentIds: List<String> = emptyList(),
  val localPhoto: Bitmap? = null,
  val status: SendStatus = SendStatus.RECEIVED,
  /** Who sent it, for incoming texts in group conversations. */
  val sender: String? = null,
  val kind: BubbleKind = BubbleKind.TEXT,
  /** Calls and voicemails: how long, in seconds. */
  val durationSeconds: Int = 0,
  /** Voicemails: Google's link to the recording, if it gave one. */
  val mediaUrl: String? = null
)

enum class BubbleKind { TEXT, MISSED_CALL, INCOMING_CALL, OUTGOING_CALL, VOICEMAIL }

internal class PreparedPhoto(val jpeg: ByteArray, val preview: Bitmap)

private fun GoogleVoiceOutbox.Item.toBubble() = BubbleMessage(
  id = localId,
  text = text,
  timestamp = timestamp,
  outgoing = true,
  localPhoto = preview,
  status = when (status) {
    GoogleVoiceOutbox.Status.SENDING -> SendStatus.SENDING
    GoogleVoiceOutbox.Status.SENT -> SendStatus.SENT
    GoogleVoiceOutbox.Status.FAILED -> SendStatus.FAILED
  }
)

/** True if [server] is Google's copy of this sent text. */
private fun GoogleVoiceOutbox.Item.matches(server: BubbleMessage): Boolean {
  if (serverId != null && server.id == serverId) return true
  return server.kind == BubbleKind.TEXT && server.outgoing && server.text == text && server.timestamp >= timestamp - TimeUnit.MINUTES.toMillis(2)
}

@WorkerThread
private fun Message.toBubble(showSender: Boolean): BubbleMessage {
  val mms = MMS
  val senderNumber = mms?.senderPhoneNumber?.takeIf { it.isNotBlank() } ?: contact?.phoneNumber.orEmpty()
  val sender = if (showSender && type == Message.Type.SMS_IN && senderNumber.isNotBlank()) {
    GoogleVoiceContacts.displayName(senderNumber, contact?.name)
  } else {
    null
  }
  val kind = when (type) {
    Message.Type.MISSED_CALL -> BubbleKind.MISSED_CALL
    Message.Type.INCOMING_CALL -> BubbleKind.INCOMING_CALL
    Message.Type.OUTGOING_CALL, Message.Type.OUTGOING_CALL_CANCELLED -> BubbleKind.OUTGOING_CALL
    Message.Type.VOICEMAIL -> BubbleKind.VOICEMAIL
    else -> BubbleKind.TEXT
  }
  return BubbleMessage(
    id = ID,
    text = when (kind) {
      BubbleKind.VOICEMAIL -> voicemailTranscript()
      BubbleKind.TEXT -> text.ifBlank { mms?.text.orEmpty() }
      else -> ""
    },
    timestamp = timestamp,
    outgoing = type == Message.Type.SMS_OUT || kind == BubbleKind.OUTGOING_CALL,
    attachmentIds = mms?.attachments.orEmpty().filter { it.ID.isNotBlank() }.map { it.ID },
    sender = sender,
    kind = kind,
    durationSeconds = durationSeconds.toInt(),
    mediaUrl = mediaURL.takeIf { it.isNotBlank() }
  )
}

@Composable
private fun GoogleVoiceConversationScreen(
  name: String,
  messages: List<BubbleMessage>?,
  error: String?,
  draft: String,
  attachment: Bitmap?,
  onDraftChange: (String) -> Unit,
  onPhotoPicked: (Uri) -> Unit,
  onRemoveAttachment: () -> Unit,
  onSendClick: () -> Unit,
  onRetryClick: (String) -> Unit,
  onNavigationClick: () -> Unit
) {
  Scaffolds.Settings(
    title = name,
    onNavigationClick = onNavigationClick,
    navigationIcon = SignalIcons.ArrowStart.imageVector,
    bottomBar = {
      if (messages != null) {
        ComposeBar(
          draft = draft,
          attachment = attachment,
          onDraftChange = onDraftChange,
          onPhotoPicked = onPhotoPicked,
          onRemoveAttachment = onRemoveAttachment,
          onSendClick = onSendClick
        )
      }
    }
  ) { paddingValues ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(paddingValues)
    ) {
      when {
        error != null -> Text(text = error, modifier = Modifier.align(Alignment.Center).padding(24.dp))
        messages == null -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        else -> LazyColumn(
          modifier = Modifier.fillMaxSize(),
          reverseLayout = true,
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          // The list is drawn bottom-up, so each day header comes right after (= above) the first message of its day.
          messages.indices.reversed().forEach { i ->
            val message = messages[i]
            item(key = message.id) { Bubble(message, onRetryClick) }
            if (needsDayHeader(message.timestamp, messages.getOrNull(i - 1)?.timestamp)) {
              item(key = "day-${message.id}") { DayHeader(message.timestamp) }
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun ComposeBar(
  draft: String,
  attachment: Bitmap?,
  onDraftChange: (String) -> Unit,
  onPhotoPicked: (Uri) -> Unit,
  onRemoveAttachment: () -> Unit,
  onSendClick: () -> Unit,
  placeholder: String = "Google Voice message",
  accent: Color = GoogleVoiceAccent
) {
  val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onPhotoPicked) }
  val canSend = draft.isNotBlank() || attachment != null

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(MaterialTheme.colorScheme.surface)
      .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
      .padding(horizontal = 8.dp, vertical = 6.dp)
  ) {
    if (attachment != null) {
      Box(modifier = Modifier.padding(start = 48.dp, bottom = 6.dp)) {
        Image(
          bitmap = attachment.asImageBitmap(),
          contentDescription = "Photo to send",
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .size(96.dp)
            .clip(RoundedCornerShape(12.dp))
        )
        IconButton(
          onClick = onRemoveAttachment,
          modifier = Modifier
            .align(Alignment.TopEnd)
            .size(28.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
        ) {
          Icon(painter = painterResource(CoreUiR.drawable.symbol_x_24), contentDescription = "Remove photo", modifier = Modifier.size(18.dp))
        }
      }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
        Icon(
          painter = painterResource(CoreUiR.drawable.symbol_photo_24),
          contentDescription = "Attach a photo",
          tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      TextField(
        value = draft,
        onValueChange = onDraftChange,
        placeholder = { Text(placeholder) },
        maxLines = 5,
        shape = RoundedCornerShape(24.dp),
        colors = TextFieldDefaults.colors(
          focusedIndicatorColor = Color.Transparent,
          unfocusedIndicatorColor = Color.Transparent,
          disabledIndicatorColor = Color.Transparent
        ),
        modifier = Modifier.weight(1f)
      )
      IconButton(onClick = onSendClick, enabled = canSend) {
        Icon(
          painter = painterResource(CoreUiR.drawable.symbol_send_fill_24),
          contentDescription = "Send",
          tint = if (canSend) accent else MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}

@Composable
private fun Bubble(message: BubbleMessage, onRetryClick: (String) -> Unit) {
  when (message.kind) {
    BubbleKind.TEXT -> TextBubble(message, onRetryClick)
    BubbleKind.VOICEMAIL -> VoicemailBubble(message)
    else -> CallRow(message)
  }
}

private fun formatDuration(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

/** A call, as one centered line like Signal's call events: "Missed call · 3:14 PM". */
@Composable
private fun CallRow(message: BubbleMessage) {
  val context = LocalContext.current
  val time = DateUtils.getOnlyTimeString(context, message.timestamp)
  val missed = message.kind == BubbleKind.MISSED_CALL
  val label = when (message.kind) {
    BubbleKind.MISSED_CALL -> "Missed call"
    BubbleKind.INCOMING_CALL -> "Incoming call"
    else -> "Outgoing call"
  }
  val duration = if (!missed && message.durationSeconds > 0) " · ${formatDuration(message.durationSeconds)}" else ""
  val color = if (missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Icon(painter = painterResource(CoreUiR.drawable.symbol_phone_24), contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
    Text(
      text = "  $label · $time$duration",
      style = MaterialTheme.typography.labelMedium,
      color = color
    )
  }
}

/** A voicemail: play button, length and Google's transcript. */
@Composable
private fun VoicemailBubble(message: BubbleMessage) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val playing by GoogleVoiceCalls.playing.collectAsState()
  var loading by remember(message.id) { mutableStateOf(false) }
  val isPlaying = playing == message.id
  val time = DateUtils.getBriefRelativeTimeSpanString(context, Locale.getDefault(), message.timestamp).first

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 2.dp),
    horizontalArrangement = Arrangement.Start
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 300.dp)
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp))
        .bubbleClicks(message.text, null)
        .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          enabled = !loading,
          onClick = {
            if (isPlaying) {
              GoogleVoiceCalls.stop()
              return@IconButton
            }
            loading = true
            scope.launch {
              try {
                val bytes = withContext(Dispatchers.IO) { GoogleVoiceCalls.recording(message.id, message.mediaUrl) }
                GoogleVoiceCalls.play(message.id, bytes)
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                Log.w("GoogleVoiceVoicemail", "Couldn't play voicemail", e)
                Toast.makeText(context, "Couldn't play this voicemail. It can be heard in the Google Voice app.", Toast.LENGTH_LONG).show()
              } finally {
                loading = false
              }
            }
          }
        ) {
          if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
          } else {
            Icon(
              painter = painterResource(if (isPlaying) CoreUiR.drawable.symbol_pause_24 else CoreUiR.drawable.symbol_play_fill_24),
              contentDescription = if (isPlaying) "Stop" else "Play voicemail",
              tint = GoogleVoiceAccent
            )
          }
        }
        Text(
          text = "Voicemail" + if (message.durationSeconds > 0) " · ${formatDuration(message.durationSeconds)}" else "",
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface
        )
      }
      Column(modifier = Modifier.padding(start = 8.dp)) {
        if (message.text.isNotBlank()) {
          MessageText(message.text)
        } else {
          Text(text = "No transcript", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(text = time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun TextBubble(message: BubbleMessage, onRetryClick: (String) -> Unit) {
  val context = LocalContext.current
  val time = DateUtils.getBriefRelativeTimeSpanString(context, Locale.getDefault(), message.timestamp).first
  val footer = when (message.status) {
    SendStatus.RECEIVED -> time
    SendStatus.SENDING -> "Sending…"
    SendStatus.SENT -> "$time · Sent"
    SendStatus.FAILED -> "Not sent. Tap to retry."
  }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 2.dp),
    horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start
  ) {
    Column(
      modifier = Modifier
        .widthIn(max = 300.dp)
        .background(
          color = if (message.outgoing) GoogleVoiceAccent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceVariant,
          shape = RoundedCornerShape(18.dp)
        )
        .bubbleClicks(message.text, if (message.status == SendStatus.FAILED) ({ onRetryClick(message.id) }) else null)
        .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
      message.sender?.let { Text(text = it, style = MaterialTheme.typography.labelMedium, color = GoogleVoiceAccent) }
      message.localPhoto?.let { BubblePicture(it) }
      message.attachmentIds.forEach { AttachmentPhoto(it) }
      if (message.text.isNotEmpty()) {
        MessageText(message.text)
      }
      Text(
        text = footer,
        style = MaterialTheme.typography.labelSmall,
        color = if (message.status == SendStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@Composable
private fun AttachmentPhoto(attachmentId: String) {
  val bitmap by produceState<Bitmap?>(initialValue = null, attachmentId) {
    value = withContext(Dispatchers.IO) {
      try {
        GoogleVoicePhotos.load(attachmentId)
      } catch (e: GoogleVoiceException) {
        null
      }
    }
  }

  val loaded = bitmap
  if (loaded != null) {
    BubblePicture(loaded)
  } else {
    Box(modifier = Modifier.size(160.dp).padding(bottom = 4.dp), contentAlignment = Alignment.Center) {
      CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
    }
  }
}


@DayNightPreviews
@Composable
private fun GoogleVoiceConversationScreenPreview() {
  Previews.Preview {
    GoogleVoiceConversationScreen(
      name = "Pizza Place",
      messages = listOf(
        BubbleMessage("1", "Can I order a large pepperoni?", 1, outgoing = true),
        BubbleMessage("2", "Sure! Ready in 20 minutes.", 2, outgoing = false),
        BubbleMessage("3", "Thanks!", 3, outgoing = true, status = SendStatus.SENDING)
      ),
      error = null,
      draft = "On my way",
      attachment = null,
      onDraftChange = {},
      onPhotoPicked = {},
      onRemoveAttachment = {},
      onSendClick = {},
      onRetryClick = {},
      onNavigationClick = {}
    )
  }
}
