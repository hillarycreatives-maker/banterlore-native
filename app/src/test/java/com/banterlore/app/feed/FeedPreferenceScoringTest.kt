package com.banterlore.app.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPreferenceScoringTest {
    @Test
    fun extractTopics_normalizesDeduplicatesAndLimitsToExplicitHashtags() {
        assertEquals(
            listOf("food", "北京", "hello"),
            FeedPreferenceScoring.extractTopics("A #Food caption #food #北京 #x foo#hidden #hello-world")
        )
        val many = (1..20).joinToString(" ") { "#topic$it" }
        assertEquals(12, FeedPreferenceScoring.extractTopics(many).size)
    }

    @Test
    fun accountNamespaceIsStablePrivateAndIsolatedBetweenAccounts() {
        val accountA = FeedPreferenceScoring.accountScopeHash("account-a")
        assertEquals(accountA, FeedPreferenceScoring.accountScopeHash(" account-a "))
        assertNotEquals(accountA, FeedPreferenceScoring.accountScopeHash("account-b"))
        assertEquals(FeedPreferenceScoring.accountScopeHash(null), FeedPreferenceScoring.accountScopeHash("anonymous"))
        assertEquals(20, accountA.length)
    }

    @Test
    fun contentTopicsIncludeMeaningfulCaptionWordsAndPhrasesWithoutRetainingRawText() {
        val topics = FeedPreferenceScoring.extractContentTopics("New street food in Nairobi #Kenya and amazing local music")
        assertTrue(topics.contains("tag:kenya"))
        assertTrue(topics.contains("word:street"))
        assertTrue(topics.contains("word:music"))
        assertTrue(topics.contains("phrase:street_food"))
        assertFalse(topics.contains("word:and"))
    }

    @Test
    fun signalWeightsRewardExplicitPositiveActionsAndPenalizeNotInterested() {
        assertTrue(FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.FAVORITED) >
            FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.COMMENTED))
        assertTrue(FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.LIKED) > 0.0)
        assertTrue(FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.UNLIKED) < 0.0)
        assertTrue(FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.FAVORITED) >
            FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.LIKED))
        assertTrue(FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.NOT_INTERESTED) <
            FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.SKIPPED))
        assertEquals(0.0, FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.WATCHED), 0.0)
        assertEquals(0.70, FeedPreferenceScoring.eventDelta(FeedPreferenceSignal.WATCHED, 1.0), 0.0001)
        assertEquals(-4.0, FeedPreferenceScoring.updatedScore(-3.9, -1.0), 0.0)
    }

    @Test
    fun preferenceScoresDecayByHalfLifeAndDoNotEscapeBounds() {
        assertEquals(2.0, FeedPreferenceScoring.decay(4.0, FeedPreferenceScoring.HALF_LIFE_MS), 0.0001)
        assertEquals(-2.0, FeedPreferenceScoring.decay(-4.0, FeedPreferenceScoring.HALF_LIFE_MS), 0.0001)
        assertEquals(4.0, FeedPreferenceScoring.decay(8.0, 0L), 0.0)
    }

    @Test
    fun combinedAffinityUsesItemCreatorAndTopicWithBoundedOutput() {
        val positive = FeedPreferenceScoring.combine(3.0, 2.0, listOf(4.0, 2.0))
        val negative = FeedPreferenceScoring.combine(-3.0, -2.0, listOf(-4.0))
        assertTrue(positive > 0.0)
        assertTrue(negative < 0.0)
        assertTrue(FeedPreferenceScoring.combine(4.0, 4.0, listOf(4.0)) <= FeedPreferenceScoring.MAX_SCORE)
    }

    @Test
    fun shortLowRatioWatchIsSkipButNaturalCompletionIsNotAnAutomaticRewatch() {
        val shortSkip = FeedPreferenceScoring.playbackSignals(
            watchedMs = 900L,
            durationMs = 10_000L,
            completed = false,
            priorSeenCount = 1
        ).map { it.signal }
        assertEquals(listOf(FeedPreferenceSignal.WATCHED, FeedPreferenceSignal.SKIPPED), shortSkip)

        val naturalEnd = FeedPreferenceScoring.playbackSignals(
            watchedMs = 10_000L,
            durationMs = 10_000L,
            completed = true,
            priorSeenCount = 1
        ).map { it.signal }
        assertTrue(naturalEnd.contains(FeedPreferenceSignal.COMPLETED))
        assertFalse(naturalEnd.contains(FeedPreferenceSignal.REWATCHED))

        val falseCompletion = FeedPreferenceScoring.playbackSignals(2_000L, 20_000L, true, 1)
        assertFalse(falseCompletion.any { it.signal == FeedPreferenceSignal.COMPLETED })
    }

    @Test
    fun repeatExposureCountsAsRewatchOnlyAfterASecondSeenSession() {
        val first = FeedPreferenceScoring.playbackSignals(5_000L, 10_000L, false, 1)
        val repeat = FeedPreferenceScoring.playbackSignals(5_000L, 10_000L, false, 2)
        assertFalse(first.any { it.signal == FeedPreferenceSignal.REWATCHED })
        assertTrue(repeat.any { it.signal == FeedPreferenceSignal.REWATCHED })
        val briefRepeat = FeedPreferenceScoring.playbackSignals(1_000L, 10_000L, false, 3)
        assertFalse(briefRepeat.any { it.signal == FeedPreferenceSignal.REWATCHED })
        assertTrue(FeedPreferenceScoring.playbackSignals(200L, 1_000L, false, 4).isEmpty())
        assertTrue(FeedPreferenceScoring.playbackSignals(300L, 10_000L, false, 1)
            .any { it.signal == FeedPreferenceSignal.SKIPPED })
    }
}