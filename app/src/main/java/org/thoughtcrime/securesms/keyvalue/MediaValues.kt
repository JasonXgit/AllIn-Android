package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues
import org.signal.storage.keyvalue.booleanValue
import org.signal.storage.keyvalue.stringValue

/**
 * AllIn: settings for the optional Media entry (movies, TV shows and music on Jason's servers) in the chat list.
 * Off by default. The API keys live here, in Signal's encrypted database, and are never included in backups.
 */
class MediaValues internal constructor(store: KeyValueStore) : SignalStoreValues(store) {
  companion object {
    private const val ENABLED: String = "media.enabled"
    private const val MOVIES_KEY: String = "media.movies_key"
    private const val TV_KEY: String = "media.tv_key"
    private const val MUSIC_KEY: String = "media.music_key"
  }

  public override fun onFirstEverAppLaunch() = Unit

  override val keysToIncludeInBackup: List<String>
    get() = emptyList()

  var enabled by booleanValue(ENABLED, false)

  var moviesKey by stringValue(MOVIES_KEY, "")

  var tvKey by stringValue(TV_KEY, "")

  var musicKey by stringValue(MUSIC_KEY, "")

  val anySignedIn: Boolean
    get() = moviesKey.isNotEmpty() || tvKey.isNotEmpty() || musicKey.isNotEmpty()
}
