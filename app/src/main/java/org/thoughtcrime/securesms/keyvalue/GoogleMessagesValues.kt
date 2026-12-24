package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues
import org.signal.storage.keyvalue.booleanValue
import org.signal.storage.keyvalue.stringValue
import org.signal.storage.keyvalue.longValue

/**
 * AllIn: settings for the optional phone texts (Google Messages) integration. Off by default.
 */
class GoogleMessagesValues internal constructor(store: KeyValueStore) : SignalStoreValues(store) {
  companion object {
    private const val ENABLED: String = "google_messages.enabled"
    private const val AUTH: String = "google_messages.auth"
    private const val NOTIFICATIONS: String = "google_messages.notifications"
    private const val NOTIFIED_UP_TO: String = "google_messages.notified_up_to"
    private const val RELAY: String = "google_messages.relay"
    private const val DESKTOP_SEEN_AT: String = "google_messages.desktop_seen_at"
  }

  public override fun onFirstEverAppLaunch() = Unit

  override val keysToIncludeInBackup: List<String>
    get() = emptyList()

  var enabled by booleanValue(ENABLED, false)

  /** The pairing with Google Messages (keys and tokens) as JSON, or null when not paired. Never backed up. */
  var authJson: String? by stringValue(AUTH, null)

  var notificationsEnabled by booleanValue(NOTIFICATIONS, true)

  /** Timestamp (ms) of the newest incoming text already notified; 0 until the first sync. */
  var notifiedUpTo by longValue(NOTIFIED_UP_TO, 0)

  /** Whether AllIn on your computer may read and send these texts through this phone. */
  var relayToDesktop by booleanValue(RELAY, true)

  /** When AllIn on the computer last asked for something (ms); kept so new texts still go there after the app restarts. */
  var desktopSeenAt by longValue(DESKTOP_SEEN_AT, 0)

  val paired: Boolean
    get() = authJson != null
}
