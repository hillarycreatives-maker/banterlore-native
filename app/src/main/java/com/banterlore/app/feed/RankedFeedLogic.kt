package com.banterlore.app.feed

/** Feed tabs served by the server ranking RPC (`get_ranked_feed`). */
enum class FeedTab(val rpcValue: String, val label: String) {
    FOR_YOU("for_you", "For You"),
    FOLLOWING("following", "Following")
}

/** One row returned by `get_ranked_feed`. */
data class RankedFeedRow(
    val postId: String,
    val score: Double = 0.0,
    val rankReasons: List<String> = emptyList(),
    val isBoosted: Boolean = false,
    val isPinned: Boolean = false
)

/** Keyset cursor for ranked pagination: resume strictly after this row. */
data class RankedFeedCursor(val score: Double, val postId: String)

/**
 * Pure client-side safeguards around the server-ranked feed. The server owns
 * ranking; this only guarantees no repeats, gentle creator spacing inside a
 * page, a stable pagination cursor, and the signal vocabulary sent to
 * `record_feed_signal`. Kept Android-free so it is unit-testable.
 */
object RankedFeedLogic {

    const val SIGNAL_LIKE = "like"
    const val SIGNAL_SAVE = "save"
    const val SIGNAL_UNSAVE = "unsave"
    const val SIGNAL_SHARE = "share"
    const val SIGNAL_COMMENT = "comment"
    const val SIGNAL_WATCH = "watch"
    const val SIGNAL_SKIP = "skip"
    const val SIGNAL_NOT_INTERESTED = "not_interested"
    const val SIGNAL_HIDE = "hide"

    /** Cursor for the next page, taken from the last ranked row served. */
    fun cursorFrom(rows: List<RankedFeedRow>): RankedFeedCursor? =
        rows.lastOrNull { it.postId.isNotBlank() }?.let { RankedFeedCursor(it.score, it.postId) }

    /** A full page means there may be more; a short page is the end state. */
    fun hasMore(rows: List<RankedFeedRow>, limit: Int): Boolean =
        limit > 0 && rows.size >= limit

    /**
     * Drops rows already on screen (or repeated inside the page) while
     * preserving server order.
     */
    fun dedupeRows(rows: List<RankedFeedRow>, existingIds: Set<String>): List<RankedFeedRow> {
        val seen = HashSet(existingIds)
        return rows.filter { it.postId.isNotBlank() && seen.add(it.postId) }
    }

    /**
     * Creator spacing: avoid the same creator appearing again within the
     * previous [minGap] positions when another creator is available later in
     * the page. Pinned posts keep their server position at the front; the
     * relative order of everything else is otherwise preserved, so this never
     * undoes the server ranking beyond breaking up creator runs.
     */
    fun <T> spaceCreators(
        items: List<T>,
        recentCreatorIds: List<String> = emptyList(),
        minGap: Int = 2,
        isPinned: (T) -> Boolean = { false },
        creatorId: (T) -> String
    ): List<T> {
        if (items.size <= 1 || minGap <= 0) return items
        val pinned = items.filter(isPinned)
        val rest = items.filterNot(isPinned).toMutableList()
        val result = ArrayList<T>(items.size)
        result.addAll(pinned)
        val recent = ArrayDeque<String>()
        recentCreatorIds.takeLast(minGap).forEach { if (it.isNotBlank()) recent.addLast(it) }
        pinned.forEach { post ->
            val creator = creatorId(post)
            if (creator.isNotBlank()) {
                recent.addLast(creator)
                while (recent.size > minGap) recent.removeFirst()
            }
        }
        while (rest.isNotEmpty()) {
            val index = rest.indexOfFirst { creatorId(it).isBlank() || creatorId(it) !in recent }
            val next = if (index >= 0) rest.removeAt(index) else rest.removeAt(0)
            result.add(next)
            val creator = creatorId(next)
            if (creator.isNotBlank()) {
                recent.addLast(creator)
                while (recent.size > minGap) recent.removeFirst()
            }
        }
        return result
    }

    /**
     * Signals for one playback/dwell session, derived from the player's real
     * watched time and media duration. A quick swipe-away also counts as a
     * skip. There is no separate completion signal in the deployed backend:
     * completion is the watch/duration ratio the server computes from the
     * seconds sent with the watch signal, so a finished video is one watch.
     */
    fun watchSignals(watchedMs: Long, durationMs: Long, completed: Boolean): List<String> {
        if (watchedMs < 250L) return emptyList()
        val ratio = if (durationMs > 0L) {
            (watchedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        return buildList {
            add(SIGNAL_WATCH)
            if (!completed && watchedMs < 2_000L && (durationMs <= 0L || ratio < 0.20)) {
                add(SIGNAL_SKIP)
            }
        }
    }

    /** Human label for a machine rank reason, for transparent "why" text. */
    fun reasonLabel(reason: String): String = when (reason.trim().lowercase()) {
        "boosted", "paid_boost", "boost" -> "Boosted by the creator"
        "pinned", "admin_pin", "pin" -> "Pinned by BanterLore"
        "following", "followed_creator" -> "From a creator you follow"
        "cold_start", "new_creator", "new_post" -> "New on BanterLore"
        "similar_interest", "interest_match", "topic_match" -> "Similar to posts you engage with"
        "popular", "trending", "engagement" -> "Popular right now"
        "fresh", "recent" -> "Recently posted"
        "local", "nearby", "country" -> "Popular in your country"
        else -> reason.trim().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
