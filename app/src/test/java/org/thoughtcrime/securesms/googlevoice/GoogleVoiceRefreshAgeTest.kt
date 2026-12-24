package org.thoughtcrime.securesms.googlevoice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleVoiceRefreshAgeTest {

  @Test
  fun `without live updates the list is checked every 15 seconds`() {
    assertFalse(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 11_000, live = false, justOpened = false))
    assertTrue(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 16_000, live = false, justOpened = false))
  }

  @Test
  fun `with live updates once a minute is enough`() {
    assertFalse(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 46_000, live = true, justOpened = false))
    assertTrue(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 61_000, live = true, justOpened = false))
  }

  @Test
  fun `the first check, or one after a failure, is always due`() {
    assertTrue(GoogleVoiceInbox.isDue(lastStartedAt = null, now = 5, live = true, justOpened = false))
  }

  @Test
  fun `opening the chat list checks at once, but not twice at app start`() {
    assertTrue(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 6_000, live = true, justOpened = true))
    assertFalse(GoogleVoiceInbox.isDue(lastStartedAt = 1_000, now = 2_000, live = false, justOpened = true))
  }
}
