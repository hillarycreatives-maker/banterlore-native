package com.banterlore.app.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedSessionPolicyTest {

    private fun decide(
        backgroundedForMs: Long? = 0L,
        coldStart: Boolean = false,
        paystackReturn: Boolean = false,
        accountChanged: Boolean = false,
        hasContent: Boolean = true
    ) = FeedSessionPolicy.decideResume(
        backgroundedForMs, coldStart, paystackReturn, accountChanged, hasContent
    )

    // ---- Lifecycle thresholds -------------------------------------------

    @Test
    fun shortNavigationPreservesPostAndAudio() {
        // Notifications/search/chat/profile round trips.
        assertEquals(FeedSessionPolicy.ResumeDecision.PRESERVE, decide(5_000L))
        assertEquals(FeedSessionPolicy.ResumeDecision.PRESERVE, decide(5 * 60_000L))
        assertEquals(
            FeedSessionPolicy.ResumeDecision.PRESERVE,
            decide(FeedSessionPolicy.STALE_AFTER_MS - 1L)
        )
        // No stop at all (dialog/overlay): preserve.
        assertEquals(FeedSessionPolicy.ResumeDecision.PRESERVE, decide(null))
    }

    @Test
    fun longBackgroundStartsFreshSession() {
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(FeedSessionPolicy.STALE_AFTER_MS)
        )
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(FeedSessionPolicy.STALE_AFTER_MS + 60_000L)
        )
        assertEquals(FeedSessionPolicy.ResumeDecision.FRESH_SESSION, decide(6 * 60 * 60_000L))
    }

    @Test
    fun coldStartAndProcessDeathAlwaysFresh() {
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(backgroundedForMs = 1_000L, coldStart = true)
        )
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(backgroundedForMs = null, coldStart = true)
        )
    }

    @Test
    fun paystackReturnNeverRotatesHoweverLong() {
        assertEquals(
            FeedSessionPolicy.ResumeDecision.PRESERVE,
            decide(backgroundedForMs = 45 * 60_000L, paystackReturn = true)
        )
    }

    @Test
    fun accountChangeAndEmptyFeedAreFresh() {
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(backgroundedForMs = 1_000L, accountChanged = true)
        )
        assertEquals(
            FeedSessionPolicy.ResumeDecision.FRESH_SESSION,
            decide(backgroundedForMs = 1_000L, hasContent = false)
        )
    }

    @Test
    fun stalePoolExpiry() {
        assertTrue(FeedSessionPolicy.isPoolStale(0L, 1_000L, 300_000L))
        assertFalse(FeedSessionPolicy.isPoolStale(1_000L, 1_000L + 299_999L, 300_000L))
        assertTrue(FeedSessionPolicy.isPoolStale(1_000L, 1_000L + 300_000L, 300_000L))
    }

    // ---- Seen demotion / fresh first post --------------------------------

    private data class Item(val id: String, val pinned: Boolean = false)

    @Test
    fun recentlySeenDemotedBehindFresh() {
        val now = 10_000_000_000L
        val items = listOf(Item("top"), Item("fresh1"), Item("seen2"), Item("fresh2"))
        val seenAt = mapOf(
            "top" to now - 60_000L,
            "seen2" to now - 120_000L
        )
        val ordered = FeedSessionPolicy.demoteRecentlySeen(
            items = items, nowMs = now, seed = 42L, lastFirstId = "top",
            getId = { it.id }, seenAtMs = { seenAt[it.id] ?: 0L },
            isPinned = { it.pinned }
        )
        assertEquals(listOf("fresh1", "fresh2", "top", "seen2"), ordered.map { it.id })
    }

    @Test
    fun pinnedStaysFirstAndOldSeenCountsAsFresh() {
        val now = 10_000_000_000L
        val items = listOf(
            Item("seen", pinned = false),
            Item("pin", pinned = true),
            Item("ancient")
        )
        val seenAt = mapOf(
            "seen" to now - 60_000L,
            "ancient" to now - FeedSessionPolicy.SEEN_DEMOTE_WINDOW_MS - 1L
        )
        val ordered = FeedSessionPolicy.demoteRecentlySeen(
            items = items, nowMs = now, seed = 7L, lastFirstId = null,
            getId = { it.id }, seenAtMs = { seenAt[it.id] ?: 0L },
            isPinned = { it.pinned }
        )
        assertEquals(listOf("pin", "ancient", "seen"), ordered.map { it.id })
    }

    @Test
    fun allSeenRotatesBySeedAndNeverRepeatsLastFirst() {
        val now = 10_000_000_000L
        val items = listOf(Item("a"), Item("b"), Item("c"), Item("d"))
        val seenAt = items.associate { it.id to now - 60_000L }
        val firsts = (0L..11L).map { seed ->
            FeedSessionPolicy.demoteRecentlySeen(
                items = items, nowMs = now, seed = seed, lastFirstId = "a",
                getId = { it.id }, seenAtMs = { seenAt[it.id] ?: 0L }
            ).first().id
        }
        assertTrue(firsts.none { it == "a" })
        assertTrue(firsts.toSet().size > 1)
    }

    // ---- Player / preload bounds ------------------------------------------

    @Test
    fun singleActivePlayerRule() {
        assertEquals(
            FeedSessionPolicy.PlayerAction.PLAY,
            FeedSessionPolicy.playerAction(
                isActivePage = true, isAppResumed = true,
                isUserPaused = false, ownsPlayer = true
            )
        )
        // User pause and backgrounding always win over autoplay.
        assertEquals(
            FeedSessionPolicy.PlayerAction.PAUSE,
            FeedSessionPolicy.playerAction(true, true, isUserPaused = true, ownsPlayer = true)
        )
        assertEquals(
            FeedSessionPolicy.PlayerAction.PAUSE,
            FeedSessionPolicy.playerAction(true, isAppResumed = false, false, ownsPlayer = true)
        )
        // Offscreen page that does not own the player must not touch it.
        assertEquals(
            FeedSessionPolicy.PlayerAction.NONE,
            FeedSessionPolicy.playerAction(false, true, false, ownsPlayer = false)
        )
        assertEquals(
            FeedSessionPolicy.PlayerAction.PAUSE,
            FeedSessionPolicy.playerAction(false, true, false, ownsPlayer = true)
        )
    }

    @Test
    fun preloadWindowIsBoundedDedupedAndExcludesActive() {
        val urls = listOf(
            "https://cdn/0.mp4", "https://cdn/1.mp4", "https://cdn/1.mp4",
            "https://cdn/2.mp4", "https://cdn/3.mp4", "https://cdn/4.mp4"
        )
        assertEquals(
            listOf("https://cdn/1.mp4", "https://cdn/2.mp4"),
            FeedSessionPolicy.preloadWindow(0, urls, activeUrl = "https://cdn/0.mp4")
        )
        // Active URL appearing again ahead is never preloaded.
        assertEquals(
            listOf("https://cdn/2.mp4", "https://cdn/3.mp4"),
            FeedSessionPolicy.preloadWindow(1, urls, activeUrl = "https://cdn/1.mp4")
        )
        assertEquals(emptyList<String>(), FeedSessionPolicy.preloadWindow(5, urls, null))
        assertEquals(emptyList<String>(), FeedSessionPolicy.preloadWindow(0, emptyList(), null))
        // Photo/text pages (blank URLs) are skipped, window still bounded.
        assertEquals(
            listOf("https://cdn/9.mp4"),
            FeedSessionPolicy.preloadWindow(
                0, listOf("https://cdn/0.mp4", "", "https://cdn/9.mp4"), "https://cdn/0.mp4"
            )
        )
    }

    // ---- Account isolation -------------------------------------------------

    @Test
    fun accountSwitchVerification() {
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.VERIFIED,
            FeedSessionPolicy.accountSwitchVerdict("user-b", "user-b", "user-b")
        )
        // Persisted id still the old account, or token subject is: mismatch.
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.MISMATCH,
            FeedSessionPolicy.accountSwitchVerdict("user-b", "user-a", "user-b")
        )
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.MISMATCH,
            FeedSessionPolicy.accountSwitchVerdict("user-b", "user-b", "user-a")
        )
        // Missing pieces are unverified, never silently verified.
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.UNVERIFIED,
            FeedSessionPolicy.accountSwitchVerdict("user-b", "", "user-b")
        )
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.UNVERIFIED,
            FeedSessionPolicy.accountSwitchVerdict("", "user-b", "user-b")
        )
        assertEquals(
            FeedSessionPolicy.AccountSwitchVerdict.UNVERIFIED,
            FeedSessionPolicy.accountSwitchVerdict(null, null, null)
        )
    }

    @Test
    fun staleRefreshTokenClearedOnlyOnAccountChangeWithoutReplacement() {
        // The "switch returns to same account" pairing.
        assertTrue(FeedSessionPolicy.shouldClearRefreshToken("user-a", "user-b", null))
        assertTrue(FeedSessionPolicy.shouldClearRefreshToken("user-a", "user-b", ""))
        assertFalse(FeedSessionPolicy.shouldClearRefreshToken("user-a", "user-b", "new-rt"))
        assertFalse(FeedSessionPolicy.shouldClearRefreshToken("user-a", "user-a", null))
        assertFalse(FeedSessionPolicy.shouldClearRefreshToken(null, "user-b", null))
        assertFalse(FeedSessionPolicy.shouldClearRefreshToken("user-a", null, null))
    }

    @Test
    fun foreignAuthBlobDetection() {
        assertTrue(FeedSessionPolicy.isForeignAuthBlob("user-a", "user-b"))
        assertFalse(FeedSessionPolicy.isForeignAuthBlob("user-b", "user-b"))
        assertFalse(FeedSessionPolicy.isForeignAuthBlob("", "user-b"))
        assertFalse(FeedSessionPolicy.isForeignAuthBlob("user-a", ""))
        assertFalse(FeedSessionPolicy.isForeignAuthBlob(null, null))
    }

    @Test
    fun lastFirstExcludedEvenWhenPinnedOrUnseen() {
        // Force-stop reopen: previous first post must not lead again even
        // if pinned or its seen entry is missing (web fallback cleared).
        val now = 10_000_000_000L
        val items = listOf(Item("top", pinned = true), Item("b"), Item("c"))
        val ordered = FeedSessionPolicy.demoteRecentlySeen(
            items = items, nowMs = now, seed = 1L, lastFirstId = "top",
            getId = { it.id }, seenAtMs = { 0L }, isPinned = { it.pinned }
        )
        assertTrue(ordered.first().id != "top")
    }
}
