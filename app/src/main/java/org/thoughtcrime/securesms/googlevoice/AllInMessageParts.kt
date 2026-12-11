package org.thoughtcrime.securesms.googlevoice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.util.DateUtils
import java.io.File
import java.util.Locale
import org.signal.core.ui.R as CoreUiR

/**
 * AllIn: pieces shared by the Google Voice and phone-text conversation screens so their bubbles behave like Signal's:
 * links, emails and phone numbers are tappable, pictures open full screen (pinch to zoom, share, save), a long press
 * copies the text, and messages are grouped under day headers.
 */

private const val TAG = "AllInMessageParts"

/** Turns links, email addresses and phone numbers in [text] into tappable links (same detection Signal uses). */
fun linkify(text: String, linkColor: Color): AnnotatedString {
  val spannable = SpannableString(text)
  val found = Linkify.addLinks(spannable, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS)
  if (!found) return AnnotatedString(text)

  val style = TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
  return buildAnnotatedString {
    append(text)
    spannable.getSpans(0, spannable.length, URLSpan::class.java).forEach { span ->
      addLink(LinkAnnotation.Url(span.url, style), spannable.getSpanStart(span), spannable.getSpanEnd(span))
    }
  }
}

/** Message text with tappable links. */
@Composable
fun MessageText(text: String) {
  val linkColor = MaterialTheme.colorScheme.primary
  val annotated = remember(text, linkColor) { linkify(text, linkColor) }
  Text(text = annotated, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
}

/** Tap does [onClick] (if any); long press copies [text] to the clipboard, like Signal's "Copy". */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.bubbleClicks(text: String, onClick: (() -> Unit)?): Modifier {
  val context = LocalContext.current
  if (text.isEmpty()) {
    return if (onClick != null) this.clickable(onClick = onClick) else this
  }
  return this.combinedClickable(
    onClick = { onClick?.invoke() },
    onLongClick = { copyToClipboard(context, text) }
  )
}

fun copyToClipboard(context: Context, text: String) {
  val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
  clipboard.setPrimaryClip(ClipData.newPlainText("Message", text))
  // Android 13+ shows its own "Copied" notice.
  if (Build.VERSION.SDK_INT < 33) {
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
  }
}

/** "Today", "Yesterday" or the date, centered between messages from different days. */
@Composable
fun DayHeader(timestamp: Long) {
  val context = LocalContext.current
  Text(
    text = DateUtils.getConversationDateHeaderString(context, Locale.getDefault(), timestamp),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 8.dp),
    textAlign = TextAlign.Center
  )
}

/** True if a day header belongs above the message at [timestamp], given the message before it ([previous], or null). */
fun needsDayHeader(timestamp: Long, previous: Long?): Boolean = previous == null || !DateUtils.isSameDay(previous, timestamp)

/** A picture inside a bubble. Tapping it opens it full screen. */
@Composable
fun BubblePicture(bitmap: Bitmap) {
  var open by remember { mutableStateOf(false) }
  Image(
    bitmap = bitmap.asImageBitmap(),
    contentDescription = "Photo",
    contentScale = ContentScale.Fit,
    modifier = Modifier
      .padding(bottom = 4.dp)
      .heightIn(max = 320.dp)
      .clip(RoundedCornerShape(12.dp))
      .clickable { open = true }
  )
  if (open) {
    PhotoViewer(bitmap = bitmap, onDismiss = { open = false })
  }
}

/** Full-screen picture: pinch or double-tap to zoom, drag to move, buttons to share and save. */
@Composable
fun PhotoViewer(bitmap: Bitmap, onDismiss: () -> Unit) {
  val context = LocalContext.current
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(Color.Black)
    ) {
      Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "Photo",
        contentScale = ContentScale.Fit,
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(Unit) {
            detectTapGestures(
              onDoubleTap = {
                if (scale > 1f) {
                  scale = 1f
                  offset = Offset.Zero
                } else {
                  scale = 2.5f
                }
              }
            )
          }
          .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
              scale = (scale * zoom).coerceIn(1f, 6f)
              offset = if (scale == 1f) Offset.Zero else offset + pan
            }
          }
          .graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = offset.x
            translationY = offset.y
          }
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .windowInsetsPadding(WindowInsets.safeDrawing)
          .background(Color.Black.copy(alpha = 0.4f))
          .padding(4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        IconButton(onClick = onDismiss) {
          Icon(painter = painterResource(CoreUiR.drawable.symbol_x_24), contentDescription = "Close", tint = Color.White)
        }
        Row {
          IconButton(onClick = { sharePhoto(context, bitmap) }) {
            Icon(painter = painterResource(CoreUiR.drawable.symbol_share_android_24), contentDescription = "Share", tint = Color.White)
          }
          IconButton(onClick = { savePhoto(context, bitmap) }) {
            Icon(painter = painterResource(CoreUiR.drawable.symbol_save_android_24), contentDescription = "Save to phone", tint = Color.White)
          }
        }
      }
    }
  }
}

private fun sharePhoto(context: Context, bitmap: Bitmap) {
  try {
    val dir = File(context.externalCacheDir ?: context.cacheDir, "allin-share").apply { mkdirs() }
    // Only the latest shared picture is kept.
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND)
      .setType("image/jpeg")
      .putExtra(Intent.EXTRA_STREAM, uri)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
  } catch (e: Exception) {
    Log.w(TAG, "Couldn't share photo", e)
    Toast.makeText(context, "Couldn't share this photo.", Toast.LENGTH_LONG).show()
  }
}

private fun savePhoto(context: Context, bitmap: Bitmap) {
  if (Build.VERSION.SDK_INT < 29) {
    Toast.makeText(context, "Saving needs Android 10 or newer. Use Share instead.", Toast.LENGTH_LONG).show()
    return
  }
  try {
    val values = ContentValues().apply {
      put(MediaStore.Images.Media.DISPLAY_NAME, "OhanaMessenger-${System.currentTimeMillis()}.jpg")
      put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
      put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Ohana Messenger")
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("No media store")
    resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    Toast.makeText(context, "Saved to Pictures/Ohana Messenger", Toast.LENGTH_SHORT).show()
  } catch (e: Exception) {
    Log.w(TAG, "Couldn't save photo", e)
    Toast.makeText(context, "Couldn't save this photo.", Toast.LENGTH_LONG).show()
  }
}
