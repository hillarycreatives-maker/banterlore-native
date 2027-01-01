package com.banterlore.app.feed

/**
 * Pure lifecycle / freshness decisions for the feed, shared by the native
 * feed screen and (via the same constants) the WebView shell.
 *
 * The rule the user experiences:
 *  - Short navigation away and back (notifications, search, chat, profile,
 *    a Paystack checkout) preserves the exact post, position and audio.
 *  - A long background, screen-off, swipe-away / force-stop / process
 *    death, or an account switch starts a fresh ranked session: new seed,
 *    recently-seen posts demoted, stale cached pools dropped.
 *
 * No Android dependencies so every branch is JVM-unit-testable.
 */
object FeedSessionPolicy {

    /**
     * Background interval after which a resume is a fresh session rather
     * than a return to the same post. Matches the WebView shell's existing
     * idle-rotation intent (MainActivity.BACKGROUND_IDLE_REFRESH_MS) so the
     * native feed and the bundled-web home feed agree.
     */
    const val STALE_AFTER_MS: Long = 15L * 60L * 1000L

    /** A post seen within this window is demoted on a fresh session. */
    const val SEEN_DEMOTE_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L

    /** Bounded look-ahead: at most this many upcoming videos are preloaded. */
    const val MAX_PRELOAD_AHEAD: Int = 2

    enum class ResumeDecision {
        /** Same post, same position, audio restored as left. */
        PRESERVE,

        /** New seed + fresh ranked first page; scroll back to the top. */
        FRESH_SESSION
    }

    /**
     * @param backgroundedForMs how long the feed was stopped, or null when
     *   there was no stop (dialog, permission sheet, in-app overlay).
     * @param coldStart true on process death / swipe-away / force-stop /
     *   first composition of a new process: always fresh, however short
     *   the absence was, because no live player/position survives anyway.
     * @param paystackReturn a checkout return is never idle time, however
     *   long the user spent paying.
     * @param accountChanged the signed-in account differs from the account
     *   the visible feed was loaded for.
     * @param hasContent false when nothing is on screen yet to preserve.
     */
    fun decideResume(
        backgroundedForMs: Long?,
        coldStart: Boolean,
        paystackReturn: Boolean,
        accountChanged: Boolean,
        hasContent: Boolean
    ): ResumeDecision = when {
        accountChanged -> ResumeDecision.FRESH_SESSION
        paystackReturn && hasContent -> ResumeDecision.PRESERVE
        coldStart -> ResumeDecision.FRESH_SESSION
        !hasContent -> ResumeDecision.FRESH_SESSION
        backgroundedForMs == null -> ResumeDecision.PRESERVE
        backgroundedForMs >= STALE_AFTER_MS -> ResumeDecision.FRESH_SESSION
        else -> ResumeDecision.PRESERVE
    }

    /** True when a cached ranked pool is too old to serve again. */
    fun isPoolStale(cachedAtMs: Long, nowMs: Long, ttlMs: Long): Boolean =
        cachedAtMs <= 0L || nowMs - cachedAtMs >= ttlMs

    /**
     * The bounded preload window: the next [MAX_PRELOAD_AHEAD] playable
     * URLs after [currentIndex], de-duplicated, never including the active
     * URL. Anything outside this window must have its preload cancelled so
     * background downloads never compete with the playing video.
     */
    fun preloadWindow(
        currentIndex: Int,
        videoUrls: List<String>,
        activeUrl: String?
    ): List<String> {
        if (videoUrls.isEmpty()) return emptyList()
        val active = activeUrl?.trim().orEmpty()
        val wanted = LinkedHashSet<String>()
        var idx = currentIndex + 1
        while (idx <= videoUrls.lastIndex && wanted.size < MAX_PRELOAD_AHEAD) {
            val url = videoUrls[idx].trim()
            if (url.startsWith("http") && url != active) wanted.add(url)
            idx++
        }
        return wanted.toList()
    }

    enum class PlayerAction { PLAY, PAUSE, NONE }

    /**
     * Single-active-player rule: only the settled, foreground, not
     * user-paused page may play; every other surface pauses the shared
     * player if (and only if) it currently owns it.
     */
    fun playerAction(
        isActivePage: Boolean,
        isAppResumed: Boolean,
        isUserPaused: Boolean,
        ownsPlayer: Boolean
    ): PlayerAction = when {
        isActivePage && isAppResumed && !isUserPaused -> PlayerAction.PLAY
        ownsPlayer -> PlayerAction.PAUSE
        else -> PlayerAction.NONE
    }

    /**
     * Fresh-session ordering. The server seed jitter is tiny (max +0.05),
     * so the same top post wins every cold start unless the client demotes
     * what this account/device already saw. Stable partition:
     * pinned (admin intent) -> not recently seen -> recently seen.
     * The previous session's first post is always demoted out of slot 0
     * when any alternative exists. When everything was seen, the seen
     * bucket is rotated by [seed] so consecutive fresh sessions do not
     * replay the identical first post.
     */
    fun <T> demoteRecentlySeen(
        items: List<T>,
        nowMs: Long,
        seed: Long,
        lastFirstId: String?,
        getId: (T) -> String,
        seenAtMs: (T) -> Long,
        isPinned: (T) -> Boolean = { false }
    ): List<T> {
        if (items.size <= 1) return items
        val excludedFirst = lastFirstId?.trim().orEmpty()
        fun recentlySeen(item: T): Boolean {
            val seenAt = seenAtMs(item)
            return seenAt > 0L && nowMs - seenAt < SEEN_DEMOTE_WINDOW_MS
        }
        val pinned = items.filter { isPinned(it) }
        val rest = items.filterNot { isPinned(it) }
        val fresh = rest.filterNot { recentlySeen(it) }
        var seen = rest.filter { recentlySeen(it) }
        if (fresh.isEmpty() && seen.size > 1) {
            val rotateBy = ((seed % seen.size) + seen.size).toInt() % seen.size
            if (rotateBy != 0) seen = seen.drop(rotateBy) + seen.take(rotateBy)
        }
        val ordered = pinned + fresh + seen
        if (excludedFirst.isEmpty() || getId(ordered.first()).trim() != excludedFirst) {
            return ordered
        }
        val swapIdx = ordered.indexOfFirst { getId(it).trim() != excludedFirst }
        if (swapIdx <= 0) return ordered
        val mutable = ordered.toMutableList()
        val first = mutable.removeAt(0)
        mutable.add(minOf(swapIdx + 2, mutable.size), first)
        return mutable
    }

    enum class AccountSwitchVerdict { VERIFIED, MISMATCH, UNVERIFIED }

    /**
     * A switch is only verified when the persisted native user id and the
     * access token's JWT subject both equal the account the user switched
     * to. Anything else must not enter the feed as that account: retry
     * once (the web layer may persist the session a beat later), then
     * surface the mismatch instead of silently showing the old account.
     */
    fun accountSwitchVerdict(
        expectedUserId: String?,
        nativeUserId: String?,
        tokenSubject: String?
    ): AccountSwitchVerdict {
        val expected = expectedUserId?.trim().orEmpty()
        val native = nativeUserId?.trim().orEmpty()
        val subject = tokenSubject?.trim().orEmpty()
        if (expected.isEmpty()) return AccountSwitchVerdict.UNVERIFIED
        if (native.isEmpty() || subject.isEmpty()) return AccountSwitchVerdict.UNVERIFIED
        return if (native == expected && subject == expected) {
            AccountSwitchVerdict.VERIFIED
        } else {
            AccountSwitchVerdict.MISMATCH
        }
    }

    /**
     * When the account changes and the new session arrives without a
     * refresh token, the previous account's refresh token must be dropped.
     * Keeping it pairs the new user id with the old account's refresh
     * token, and the next native refresh silently rotates back to the
     * old account ("switch returns to the same account").
     */
    fun shouldClearRefreshToken(
        previousUserId: String?,
        newUserId: String?,
        providedRefreshToken: String?
    ): Boolean {
        val prev = previousUserId?.trim().orEmpty()
        val next = newUserId?.trim().orEmpty()
        return prev.isNotEmpty() && next.isNotEmpty() && prev != next &&
            providedRefreshToken.isNullOrBlank()
    }

    /** True when a stored auth blob belongs to a different account. */
    fun isForeignAuthBlob(blobUserId: String?, nativeUserId: String?): Boolean {
        val blob = blobUserId?.trim().orEmpty()
        val native = nativeUserId?.trim().orEmpty()
        return blob.isNotEmpty() && native.isNotEmpty() && blob != native
    }
}
