package org.thoughtcrime.securesms.allin.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class FamilyPaceTest {

  private val minute = TimeUnit.MINUTES.toMillis(1)

  @Test
  fun `slows down only after five still minutes`() {
    val pace = FamilyPace(0)
    assertFalse(pace.onFix(moving = false, now = 4 * minute))
    assertTrue(pace.onFix(moving = false, now = 5 * minute))
    assertEquals(FamilyPace.SLOW_INTERVAL_MS, pace.intervalMs)
    assertFalse(pace.onFix(moving = false, now = 7 * minute))
  }

  @Test
  fun `moving speeds up at once and restarts the still time`() {
    val pace = FamilyPace(0)
    pace.onFix(moving = false, now = 5 * minute)
    assertTrue(pace.onFix(moving = true, now = 20 * minute))
    assertEquals(FamilyPace.FAST_INTERVAL_MS, pace.intervalMs)
    assertFalse(pace.onFix(moving = true, now = 21 * minute))
    assertFalse(pace.onFix(moving = false, now = 25 * minute))
    assertTrue(pace.onFix(moving = false, now = 26 * minute))
  }

  @Test
  fun `a locate request speeds up a still phone`() {
    val pace = FamilyPace(0)
    pace.onFix(moving = false, now = 5 * minute)
    assertTrue(pace.speedUp(60 * minute))
    assertFalse(pace.onFix(moving = false, now = 61 * minute))
    assertTrue(pace.onFix(moving = false, now = 65 * minute))
  }

  @Test
  fun `a still day asks about a quarter as often`() {
    val pace = FamilyPace(0)
    var now = 0L
    var fixes = 0
    while (now < TimeUnit.DAYS.toMillis(1)) {
      now += pace.intervalMs
      fixes++
      pace.onFix(moving = false, now = now)
    }
    assertTrue("$fixes fixes", fixes in 720..740)
  }
}
