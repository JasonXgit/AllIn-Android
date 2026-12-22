package org.thoughtcrime.securesms.conversationlist

/** AllIn: where Google Voice and phone text threads go among the unpinned chats, which are ordered by date. */
object TextThreadPlacement {

  /**
   * The position of each text thread in the combined list: [unpinnedStart], plus the chats newer than it, plus the
   * text threads before it. Both date lists are newest first; a chat with exactly the same date comes after the thread.
   */
  @JvmStatic
  fun positions(unpinnedStart: Int, threadDates: List<Long>, chatDates: List<Long>): List<Int> {
    var newerChats = 0
    return threadDates.mapIndexed { index, date ->
      while (newerChats < chatDates.size && chatDates[newerChats] > date) newerChats++
      unpinnedStart + newerChats + index
    }
  }
}
