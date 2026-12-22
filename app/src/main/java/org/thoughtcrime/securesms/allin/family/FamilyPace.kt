package org.thoughtcrime.securesms.allin.family

import java.util.concurrent.TimeUnit

/**
 * AllIn: how often Family asks Android for a location. Often while the phone moves, seldom once it has been still for a
 * while. Only the asking slows down: reports still go out every 2 minutes while moving and every 15 while still.
 * Times are elapsed milliseconds from any one clock.
 */
class FamilyPace(private var fastSince: Long) {

  companion object {
    val FAST_INTERVAL_MS: Long = TimeUnit.SECONDS.toMillis(30)
    val SLOW_INTERVAL_MS: Long = TimeUnit.MINUTES.toMillis(2)

    /** How long the phone must be still before slowing down (a red light or a shop queue shouldn't). */
    val STILL_BEFORE_SLOW_MS: Long = TimeUnit.MINUTES.toMillis(5)
  }

  var intervalMs: Long = FAST_INTERVAL_MS
    private set

  /** A new location arrived. Returns true if [intervalMs] changed. */
  fun onFix(moving: Boolean, now: Long): Boolean {
    if (moving) return speedUp(now)
    if (intervalMs == FAST_INTERVAL_MS && now - fastSince >= STILL_BEFORE_SLOW_MS) {
      intervalMs = SLOW_INTERVAL_MS
      return true
    }
    return false
  }

  /** The phone started to move, or someone asked where it is. Returns true if [intervalMs] changed. */
  fun speedUp(now: Long): Boolean {
    fastSince = now
    if (intervalMs == FAST_INTERVAL_MS) return false
    intervalMs = FAST_INTERVAL_MS
    return true
  }
}
