package org.thoughtcrime.securesms.googlevoice

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.util.LruCache
import androidx.annotation.WorkerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.signal.core.util.logging.Log
import org.thoughtcrime.securesms.googlevoice.proto.Message

/**
 * AllIn: calls and voicemails shown inside a Google Voice conversation. Google keeps them in their own threads (one
 * per call), so they're found by phone number. Recordings stay in memory only, like the rest of Google Voice data.
 */
object GoogleVoiceCalls {

  private val TAG = Log.tag(GoogleVoiceCalls::class.java)

  /** How many pages of the conversation list (20 each) are searched for calls with this number. */
  private const val PAGES = 3

  val CALL_TYPES = setOf(
    Message.Type.MISSED_CALL,
    Message.Type.INCOMING_CALL,
    Message.Type.OUTGOING_CALL,
    Message.Type.VOICEMAIL
  )

  /** Calls and voicemails with [phoneNumber] (E.164) among the recent conversations. */
  @WorkerThread
  @Throws(GoogleVoiceException::class)
  fun with(phoneNumber: String): List<Message> {
    val found = LinkedHashMap<String, Message>()
    var token: String? = null
    for (page in 0 until PAGES) {
      val response = GoogleVoiceApi.listThreads(token)
      response.threads
        .filter { !it.isText }
        .filter { thread ->
          phoneNumber in thread.phoneNumbers ||
            thread.contacts.any { it.phoneNumber == phoneNumber } ||
            thread.messages.any { it.contact?.phoneNumber == phoneNumber }
        }
        .flatMap { it.messages }
        .filter { it.type in CALL_TYPES }
        .forEach { found[it.ID] = it }
      token = response.paginationToken.takeIf { it.isNotBlank() } ?: break
    }
    Log.d(TAG, "Found ${found.size} calls/voicemails (${found.values.groupingBy { it.type }.eachCount()})")
    return found.values.toList()
  }

  /** A voicemail's words: Google's transcript, if it made one. */
  fun Message.voicemailTranscript(): String {
    if (text.isNotBlank()) return text
    return transcript?.tokens.orEmpty().joinToString(" ") { it.text.utf8() }.replace(Regex(" ([.,!?])"), "$1").trim()
  }

  // ---- Voicemail playback ----

  private val recordings = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ByteArray): Int = value.size
  }

  private val _playing = MutableStateFlow<String?>(null)

  /** The voicemail now playing (its message ID), or null. */
  val playing: StateFlow<String?> = _playing

  private var player: MediaPlayer? = null

  /** Downloads (first time) the recording, for [play]. */
  @WorkerThread
  @Throws(GoogleVoiceException::class)
  fun recording(messageId: String, mediaUrl: String?): ByteArray {
    recordings.get(messageId)?.let { return it }
    val bytes = GoogleVoiceApi.downloadVoicemail(messageId, mediaUrl)
    Log.i(TAG, "Voicemail downloaded: ${bytes.size} bytes")
    recordings.put(messageId, bytes)
    return bytes
  }

  /** Plays [bytes] from memory; stops whatever was playing. Throws if Android can't play the format. */
  fun play(messageId: String, bytes: ByteArray) {
    stop()
    val mediaPlayer = MediaPlayer()
    try {
      mediaPlayer.setAudioAttributes(
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
      )
      mediaPlayer.setDataSource(ByteArrayDataSource(bytes))
      mediaPlayer.setOnCompletionListener { stop() }
      mediaPlayer.prepare()
      mediaPlayer.start()
    } catch (e: Exception) {
      mediaPlayer.release()
      throw e
    }
    player = mediaPlayer
    _playing.value = messageId
  }

  fun stop() {
    player?.let {
      runCatching { it.stop() }
      it.release()
    }
    player = null
    _playing.value = null
  }

  private class ByteArrayDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
      if (position >= data.size) return -1
      val count = minOf(size, data.size - position.toInt())
      System.arraycopy(data, position.toInt(), buffer, offset, count)
      return count
    }

    override fun getSize(): Long = data.size.toLong()

    override fun close() = Unit
  }
}
