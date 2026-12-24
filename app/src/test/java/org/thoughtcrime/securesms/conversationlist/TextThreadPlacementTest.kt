package org.thoughtcrime.securesms.conversationlist

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class TextThreadPlacementTest {

  @Test
  fun `threads go between the chats by date`() {
    assertEquals(listOf(3, 6, 8), TextThreadPlacement.positions(3, listOf(100L, 50L, 10L), listOf(90L, 60L, 40L)))
  }

  @Test
  fun `a chat with the same date comes after the thread`() {
    assertEquals(listOf(0), TextThreadPlacement.positions(0, listOf(50L), listOf(50L)))
  }

  @Test
  fun `no chats`() {
    assertEquals(listOf(2, 3), TextThreadPlacement.positions(2, listOf(9L, 8L), emptyList()))
  }

  @Test
  fun `same result as counting the newer chats for each thread`() {
    val random = Random(7)
    repeat(200) {
      val threads = List(random.nextInt(30)) { random.nextLong(100) }.sortedDescending()
      val chats = List(random.nextInt(60)) { random.nextLong(100) }.sortedDescending()
      val counted = threads.mapIndexed { index, date -> 4 + chats.count { it > date } + index }
      assertEquals(counted, TextThreadPlacement.positions(4, threads, chats))
    }
  }
}
