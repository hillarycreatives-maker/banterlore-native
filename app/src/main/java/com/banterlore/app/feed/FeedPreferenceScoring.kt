package com.banterlore.app.feed

import java.security.MessageDigest
import kotlin.math.pow

/** Account-scoped engagement signals used to personalize and measure post discovery. */
enum class FeedPreferenceSignal {
    WATCHED,
    COMPLETED,
    SKIPPED,
    REWATCHED,
    COMMENTED,
    LIKED,
    UNLIKED,
    FAVORITED,
    NOT_INTERESTED
}

data class ClassifiedPlaybackSignal(
    val signal: FeedPreferenceSignal,
    val watchRatio: Double = 0.0
)

object FeedPreferenceScoring {
    const val HALF_LIFE_MS: Long = 21L * 24L * 60L * 60L * 1000L
    const val MAX_SCORE: Double = 4.0
    const val MIN_SCORE: Double = -4.0

    /** Stable account-specific preference namespace; the raw account ID is never used as a key. */
    fun accountScopeHash(accountId: String?): String {
        val normalizedId = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: "anonymous"
        return MessageDigest.getInstance("SHA-256")
            .digest(normalizedId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(20)
    }

    private val hashtagRegex = Regex("(?<![\\p{L}\\p{N}_])#([\\p{L}\\p{N}_]{2,32})")

    /** Extract explicit hashtags only; retained separately for compatibility and attribution. */
    fun extractTopics(caption: String): List<String> = hashtagRegex.findAll(caption)
        .map { it.groupValues[1].lowercase() }
        .distinct()
        .take(12)
        .toList()

    private val tokenRegex = Regex("[\\p{L}][\\p{L}\\p{N}_'-]{2,}")
    private val contentStopWords = setOf(
        "the", "and", "for", "with", "that", "this", "from", "you", "your", "are", "was", "were",
        "have", "has", "had", "but", "not", "all", "any", "our", "out", "about", "into", "just",
        "its", "they", "them", "their", "then", "than", "when", "what", "who", "how", "why",
        "can", "could", "would", "should", "will", "now", "too", "very", "get", "got", "one",
        "two", "new", "more", "some", "been", "being", "also", "here", "there", "where", "which",
        "kwa", "na", "ni", "ya", "za", "wa", "thee", "sana", "hii", "hiyo", "hapo", "sisi", "watu"
    )

    /** Lightweight multilingual caption topics; raw captions and comments are never retained. */
    fun extractContentTopics(caption: String): List<String> {
        if (caption.isBlank()) return emptyList()
        val words = tokenRegex.findAll(caption.lowercase())
            .map { it.value.trim('_', '-', '\'') }
            .filter { it.length >= 3 && it !in contentStopWords && !it.all(Char::isDigit) }
            .distinct()
            .take(14)
            .toList()
        val phrases = words.windowed(2).map { it.joinToString("_") }.take(8).toList()
        return buildList {
            extractTopics(caption).forEach { add("tag:$it") }
            words.forEach { add("word:$it") }
            phrases.forEach { add("phrase:$it") }
        }.distinct().take(32)
    }

    fun eventDelta(signal: FeedPreferenceSignal, watchRatio: Double = 0.0): Double = when (signal) {
        FeedPreferenceSignal.WATCHED -> if (watchRatio <= 0.0) 0.0 else 0.12 + 0.58 * watchRatio.coerceIn(0.0, 1.0)
        FeedPreferenceSignal.COMPLETED -> 0.75
        FeedPreferenceSignal.SKIPPED -> -0.55
        FeedPreferenceSignal.REWATCHED -> 0.35
        FeedPreferenceSignal.COMMENTED -> 0.70
        FeedPreferenceSignal.LIKED -> 0.55
        FeedPreferenceSignal.UNLIKED -> -0.35
        FeedPreferenceSignal.FAVORITED -> 1.00
        FeedPreferenceSignal.NOT_INTERESTED -> -2.50
    }

    /** Classifies one playback session; automatic looping alone never implies a rewatch. */
    fun playbackSignals(
        watchedMs: Long,
        durationMs: Long,
        completed: Boolean,
        priorSeenCount: Int
    ): List<ClassifiedPlaybackSignal> {
        if (watchedMs < 250L) return emptyList()
        val ratio = if (durationMs > 0L) {
            (watchedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
        } else {
            (watchedMs.toDouble() / 30_000.0).coerceIn(0.0, 1.0)
        }
        return buildList {
            add(ClassifiedPlaybackSignal(FeedPreferenceSignal.WATCHED, ratio))
            if (watchedMs < 2_000L && ratio < 0.20) add(ClassifiedPlaybackSignal(FeedPreferenceSignal.SKIPPED))
            if (completed && ratio >= 0.85) add(ClassifiedPlaybackSignal(FeedPreferenceSignal.COMPLETED))
            if (priorSeenCount > 1 && watchedMs >= 2_000L) add(ClassifiedPlaybackSignal(FeedPreferenceSignal.REWATCHED))
        }
    }

    fun decay(score: Double, ageMs: Long, halfLifeMs: Long = HALF_LIFE_MS): Double {
        if (ageMs <= 0L || halfLifeMs <= 0L) return score.coerceIn(MIN_SCORE, MAX_SCORE)
        val factor = 0.5.pow(ageMs.toDouble() / halfLifeMs.toDouble())
        return (score * factor).coerceIn(MIN_SCORE, MAX_SCORE)
    }

    fun updatedScore(currentScore: Double, delta: Double): Double =
        (currentScore + delta).coerceIn(MIN_SCORE, MAX_SCORE)

    /** Combines item, creator, and content-topic affinities while limiting any one signal's influence. */
    fun combine(itemScore: Double, creatorScore: Double, topicScores: List<Double>): Double {
        val topicScore = if (topicScores.isEmpty()) 0.0 else topicScores.average()
        return (itemScore.coerceIn(MIN_SCORE, MAX_SCORE) * 0.55 +
            creatorScore.coerceIn(MIN_SCORE, MAX_SCORE) * 0.35 +
            topicScore.coerceIn(MIN_SCORE, MAX_SCORE) * 0.45)
            .coerceIn(MIN_SCORE, MAX_SCORE)
    }
}