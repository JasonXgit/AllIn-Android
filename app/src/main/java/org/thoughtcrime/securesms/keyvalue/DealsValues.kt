package org.thoughtcrime.securesms.keyvalue

import org.signal.storage.keyvalue.KeyValueStore
import org.signal.storage.keyvalue.SignalStoreValues
import org.signal.storage.keyvalue.booleanValue
import org.signal.storage.keyvalue.stringValue

/**
 * AllIn: settings for the optional Deals entry (Jason's Deal Reader RSS site) in the chat list. Off by default.
 */
class DealsValues internal constructor(store: KeyValueStore) : SignalStoreValues(store) {
  companion object {
    private const val ENABLED: String = "deals.enabled"
    private const val SIGNED_IN: String = "deals.signed_in"
    private const val SERVER_URL: String = "deals.server_url"

    const val DEFAULT_SERVER_URL = "https://rss.jason.ky"
  }

  public override fun onFirstEverAppLaunch() = Unit

  override val keysToIncludeInBackup: List<String>
    get() = emptyList()

  var enabled by booleanValue(ENABLED, false)

  var signedIn by booleanValue(SIGNED_IN, false)

  /** The Deal Reader's address, without a trailing slash. */
  var serverUrl by stringValue(SERVER_URL, DEFAULT_SERVER_URL)
}
