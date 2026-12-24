package org.thoughtcrime.securesms.allin.deals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DealsSyncTest {

  private fun deal(id: Long, read: Boolean = false, starred: Boolean = false, title: String = "Deal $id") = Deal(id = id, title = title, fetchedAt = id * 10, read = read, starred = starred)

  /** Answers like the site: newest first, [size] at a time. */
  private fun site(deals: List<Deal>, size: Int = 3, calls: MutableList<String?> = mutableListOf()): (String?) -> DealsApi.ItemsPage = { before ->
    calls += before
    val rest = deals.sortedByDescending { it.id }.filter { before == null || it.id < before.substringAfter(':').toLong() }
    DealsApi.ItemsPage(rest.take(size), rest.size > size)
  }

  @Test
  fun addsOnlyTheNewDeals() {
    val calls = mutableListOf<String?>()
    val known = DealsData(deals = (1L..50L).map { deal(it) }, unreadOnServer = 900)
    val result = DealsSync.addNewUnread(known, 904, site((1L..54L).map { deal(it) }, calls = calls))
    assertEquals((1L..54L).toSet(), result?.map { it.id }?.toSet())
    assertEquals(listOf(null, "520:52"), calls)
  }

  @Test
  fun nothingNewTakesOnePage() {
    val calls = mutableListOf<String?>()
    val known = DealsData(deals = (1L..50L).map { deal(it) }, unreadOnServer = 50)
    val result = DealsSync.addNewUnread(known, 50, site((1L..50L).map { deal(it, title = "newer copy") }, calls = calls))
    assertEquals(50, result?.size)
    assertEquals(1, calls.size)
    assertEquals("newer copy", result?.first { it.id == 50L }?.title)
  }

  @Test
  fun readOnTheWebsiteFetchesEverything() {
    val known = DealsData(deals = (1L..50L).map { deal(it) }, unreadOnServer = 50)
    // Fewer than before, and: two read there while one new came in.
    assertNull(DealsSync.addNewUnread(known, 48, site((1L..48L).map { deal(it) })))
    assertNull(DealsSync.addNewUnread(known, 50, site((3L..52L).map { deal(it) }.filter { it.id != 51L })))
  }

  @Test
  fun tooManyNewDealsFetchesEverything() {
    val known = DealsData(deals = (1L..5L).map { deal(it) }, unreadOnServer = 5)
    assertNull(DealsSync.addNewUnread(known, 100, site((1L..100L).map { deal(it) })))
  }

  @Test
  fun unknownCountsFetchEverything() {
    val known = DealsData(deals = listOf(deal(1)), unreadOnServer = 1)
    assertNull(DealsSync.addNewUnread(known, null, site(listOf(deal(1)))))
    assertNull(DealsSync.addNewUnread(known.copy(unreadOnServer = null), 1, site(listOf(deal(1)))))
    assertNull(DealsSync.addNewUnread(DealsData(unreadOnServer = 0), 0, site(emptyList())))
  }

  @Test
  fun readDealsLeaveAndOldStarsAreDropped() {
    val known = DealsData(deals = listOf(deal(1, starred = true), deal(2, read = true), deal(3), deal(4)), unreadOnServer = 3)
    val result = DealsSync.addNewUnread(known, 3, site(listOf(deal(1), deal(3), deal(4)), size = 2))
    assertEquals(setOf(1L, 3L, 4L), result?.map { it.id }?.toSet())
    assertEquals(false, result?.first { it.id == 1L }?.starred)
  }
}
