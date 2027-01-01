package com.banterlore.app.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RankedFeedLogicTest {

    private fun row(id: String, score: Double = 0.0) = RankedFeedRow(postId = id, score = score)

    @Test
    fun cursorComesFromLastRankedRowAndShortPageEndsFeed() {
        val rows = listOf(row("a", 9.5), row("b", 8.0), row("c", 7.25))
        val cursor = RankedFeedLogic.cursorFrom(rows)
        assertEquals(7.25, cursor!!.score, 0.0)
        assertEquals("c", cursor.postId)
        assertTrue(RankedFeedLogic.hasMore(rows, limit = 3))
        assertFalse(RankedFeedLogic.hasMore(rows, limit = 15))
        assertNull(RankedFeedLogic.cursorFrom(emptyList()))
    }

    @Test
    fun dedupeDropsExistingAndRepeatedRowsKeepingServerOrder() {
        val rows = listOf(row("a"), row("b"), row("a"), row("c"), row("b"))
        val unique = RankedFeedLogic.dedupeRows(rows, existingIds = setOf("c"))
        assertEquals(listOf("a", "b"), unique.map { it.postId })
    }

    @Test
    fun creatorSpacingBreaksUpRunsButKeepsPinnedFirst() {
        data class Item(val id: String, val creator: String, val pinned: Boolean = false)
        val items = listOf(
            Item("p1", "creator-a", pinned = true),
            Item("1", "creator-a"),
            Item("2", "creator-a"),
            Item("3", "creator-b"),
            Item("4", "creator-c"),
            Item("5", "creator-a")
        )
        val spaced = RankedFeedLogic.spaceCreators(
            items = items,
            isPinned = { it.pinned },
            creatorId = { it.creator }
        )
        assertEquals("p1", spaced.first().id)
        assertEquals(items.map { it.id }.toSet(), spaced.map { it.id }.toSet())
        // Creator runs are broken up while other creators are available;
        // the tail is all creator-a, where repeats are unavoidable.
        assertEquals(listOf("p1", "3", "4"), spaced.take(3).map { it.id })
        for (i in 1..3) {
            val window = spaced.subList(maxOf(0, i - 2), i).map { it.creator }
            assertFalse(spaced[i].creator in window)
        }
    }

    @Test
    fun creatorSpacingRespectsRecentCreatorsFromPreviousPage() {
        val items = listOf("a" to "creator-x", "b" to "creator-y", "c" to "creator-z")
        val spaced = RankedFeedLogic.spaceCreators(
            items = items,
            recentCreatorIds = listOf("creator-x"),
            creatorId = { it.second }
        )
        assertEquals("b", spaced.first().first)
    }

    @Test
    fun watchSignalsClassifySkipCompletionAndWatch() {
        assertEquals(emptyList<String>(), RankedFeedLogic.watchSignals(100L, 60_000L, completed = false))
        assertEquals(
            listOf("watch", "skip"),
            RankedFeedLogic.watchSignals(900L, 60_000L, completed = false)
        )
        // Completion travels as watch seconds/duration, not its own signal.
        assertEquals(
            listOf("watch"),
            RankedFeedLogic.watchSignals(58_000L, 60_000L, completed = true)
        )
        assertEquals(
            listOf("watch"),
            RankedFeedLogic.watchSignals(20_000L, 60_000L, completed = false)
        )
        // Unknown duration (photo/text dwell): quick leave is still a skip.
        assertEquals(
            listOf("watch", "skip"),
            RankedFeedLogic.watchSignals(800L, 0L, completed = false)
        )
    }

    @Test
    fun reasonLabelsAreTransparent() {
        assertEquals("Boosted by the creator", RankedFeedLogic.reasonLabel("paid_boost"))
        assertEquals("Pinned by BanterLore", RankedFeedLogic.reasonLabel("pinned"))
        assertEquals("From a creator you follow", RankedFeedLogic.reasonLabel("following"))
    }

    @Test
    fun feedTabsUseBackendRpcValues() {
        assertEquals("for_you", FeedTab.FOR_YOU.rpcValue)
        assertEquals("following", FeedTab.FOLLOWING.rpcValue)
    }
}
