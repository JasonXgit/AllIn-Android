package org.thoughtcrime.securesms.googlevoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.thoughtcrime.securesms.googlevoice.proto.RespListThreads
import org.thoughtcrime.securesms.googlevoice.proto.Thread

/** An answer from Google that can't be read must be an ordinary Google Voice failure, never something that ends the app. */
class GoogleVoiceDecodeTest {

  private val webPage = "<!doctype html><html><body>Sorry, something went wrong</body></html>".toByteArray()

  @Test
  fun `the decoder alone throws something callers do not expect`() {
    val error = assertThrows(Exception::class.java) { RespListThreads.ADAPTER.decode(webPage) }
    assertEquals(false, error is GoogleVoiceException)
  }

  @Test
  fun `a web page or a cut-off answer is a Google Voice failure`() {
    val good = RespListThreads(threads = listOf(Thread(ID = "t.+15550100", read = true))).encode()
    listOf(webPage, good.copyOf(good.size - 3), byteArrayOf(-1, -1, -1)).forEach { bytes ->
      assertThrows(GoogleVoiceException.Failed::class.java) { GoogleVoiceApi.decode("test", RespListThreads.ADAPTER, bytes) }
    }
  }

  @Test
  fun `a good answer is still read`() {
    val good = RespListThreads(threads = listOf(Thread(ID = "t.+15550100", read = true))).encode()
    assertEquals("t.+15550100", GoogleVoiceApi.decode("test", RespListThreads.ADAPTER, good).threads.single().ID)
  }
}
