package com.banterlore.app.feed

import android.content.Context
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.InstallReferrerHelper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Random
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ln

/**
 * Single unified Seen-History & Fair-Shuffle Rotation Engine shared across ALL BanterLore feeds:
 * Home/Explore (WebView), Music (WebView), Live (WebView), Shop (WebView), movie-tagged posts,
 * Native Search pre-search recommendations, and Native Feed viewer.
 *
 * Rules:
 * - Unseen items ALWAYS come first, blended fairly (fresh <72h, low-view underexposed, trending)
 *   and shuffled using a fresh sessionSeed generated on every cold launch and pull-to-refresh.
 * - Seen items are pushed to the bottom for 7 days, then recycled (with fresh shuffle).
 * - Strict 3-post sliding creator spacing window across ALL tiers (relaxes gracefully only when
 *   fewer than 3 distinct creators remain in the candidate pool).
 * - Local-first storage for instant startup & offline support, synced in batches to Supabase
 *   keyed by both user account (user_id) and SHA-256 hashed device ID (device_hash).
 */
object FeedRotationManager {
    private const val TAG = "FeedRotation"
    private const val PREFS_BASE = "banterlore_feed_rotation_v2"
    @Volatile private var activePrefsName = "${PREFS_BASE}_anonymous"
    @Volatile private var activeAccountId = ""
    private val accountLock = Any()

    private fun accountScopedPrefsName(accountId: String): String {
        return "${PREFS_BASE}_${FeedPreferenceScoring.accountScopeHash(accountId)}"
    }

    private fun accountScopedDeviceHash(context: Context, accountId: String): String {
        val deviceHash = InstallReferrerHelper.getHashedDeviceId(context)
        if (accountId == "anonymous") return deviceHash
        return MessageDigest.getInstance("SHA-256")
            .digest("${deviceHash}:${accountId}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    private const val KEY_SEEN_MAP = "seen_map_v1"
    private const val KEY_PENDING_SYNC = "pending_sync_v1"
    private const val KEY_RECENT_SHOWN = "recent_shown_v1"
    private const val KEY_LAST_PULL_MS = "last_cloud_pull_ms"
    private const val KEY_LAST_FIRST_POST_ID = "last_first_post_id_v1"
    private const val KEY_PREFERENCE_SCORES = "preference_scores_v1"

    const val COOLDOWN_MS: Long = 7L * 24L * 3600L * 1000L // 7 days
    const val FRESH_WINDOW_MS: Long = 72L * 3600L * 1000L // 72 hours
    const val CREATOR_SPACING_WINDOW: Int = 3
    private const val MAX_LOCAL_ENTRIES = 3000
    private const val MAX_PREFERENCE_ENTRIES = 2000
    private const val MAX_RECENT_SHOWN = 50
    private const val CLOUD_PULL_MIN_INTERVAL_MS = 60_000L
    private const val SYNC_DEBOUNCE_MS = 4_000L

    data class SeenEntry(
        val itemType: String,
        val itemId: String,
        val seenCount: Int,
        val lastSeenAtMs: Long
    )

    private data class PreferenceEntry(val score: Double, val updatedAtMs: Long, val eventCount: Int = 1)

    private val seenMap = ConcurrentHashMap<String, SeenEntry>()
    private val pendingSync = ConcurrentHashMap<String, SeenEntry>()
    private val preferenceScores = ConcurrentHashMap<String, PreferenceEntry>()
    private val remotePreferenceScores = ConcurrentHashMap<String, PreferenceEntry>()
    private val preferenceSyncing = AtomicBoolean(false)
    private val preferenceSyncPending = AtomicBoolean(false)
    private val lastPreferenceSyncMs = AtomicLong(0L)
    private const val PREFERENCE_SYNC_MIN_INTERVAL_MS = 5_000L
    private val recentShownOrder = mutableListOf<String>()
    private val recentLock = Any()
    private val initialized = AtomicBoolean(false)
    private val syncing = AtomicBoolean(false)
    private val lastFlushRequestMs = AtomicLong(0L)
    private val sessionSeedRef = AtomicLong(generateSeed())
    private val preferenceRevisionRef = AtomicLong(0L)
    @Volatile
    private var lastFirstPostId: String = ""
    private val jsonMediaType = "application/json".toMediaType()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun generateSeed(): Long =
        System.nanoTime() xor (System.currentTimeMillis() * 31L) xor Random().nextLong()

    private fun mapKey(itemType: String, itemId: String): String =
        "${normalizeType(itemType)}:${itemId.trim()}"

    fun normalizeType(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "song", "song_clip", "music", "audio" -> "song"
        "movie", "film", "cinema" -> "movie"
        "live", "stream", "live_stream" -> "live"
        "product", "shop", "shop_product", "item" -> "product"
        else -> "post"
    }

    @JvmStatic
    fun init(context: Context) {
        ensureAccountScope(context.applicationContext)
    }

    private fun ensureAccountScope(context: Context) {
        val appContext = context.applicationContext
        SupabaseClient.init(appContext)
        val accountId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
        var accountChanged = false
        synchronized(accountLock) {
            if (activeAccountId != accountId || !initialized.get()) {
                accountChanged = true
                seenMap.clear()
                pendingSync.clear()
                preferenceScores.clear()
                remotePreferenceScores.clear()
                synchronized(recentLock) { recentShownOrder.clear() }
                activeAccountId = accountId
                activePrefsName = accountScopedPrefsName(accountId)
                loadLocal(appContext)
                lastFirstPostId = appContext.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
                    .getString(KEY_LAST_FIRST_POST_ID, "").orEmpty()
                rotateSessionSeed()
                initialized.set(true)
                preferenceRevisionRef.incrementAndGet()
            }
        }
        if (accountChanged && activeAccountId != "anonymous") syncPreferenceScoresAsync(appContext, force = true)
    }

    @JvmStatic
    fun getPreferenceRevision(): Long = preferenceRevisionRef.get()

    @JvmStatic
    fun rotateSessionSeed(): Long {
        val next = generateSeed()
        sessionSeedRef.set(next)
        return next
    }

    @JvmStatic
    fun getSessionSeed(): Long = sessionSeedRef.get()

    @JvmStatic
    fun getLastFirstPostId(context: Context): String {
        init(context)
        if (lastFirstPostId.isBlank()) {
            lastFirstPostId = context.applicationContext.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
                .getString(KEY_LAST_FIRST_POST_ID, "").orEmpty()
        }
        return lastFirstPostId
    }

    @JvmStatic
    fun setLastFirstPostId(context: Context, itemId: String?) {
        init(context)
        val clean = itemId?.trim().orEmpty()
        if (clean.isBlank() || clean.startsWith("bl_sug_")) return
        lastFirstPostId = clean
        try {
            // This single key determines the next session's first-post exclusion.
            // Commit it synchronously so an immediate force-stop cannot lose rotation state.
            context.applicationContext.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_FIRST_POST_ID, clean)
                .commit()
        } catch (_: Exception) {}
    }

    @JvmStatic
    fun <T> enforceFreshFirstItem(
        items: List<T>,
        excludedFirstId: String?,
        getId: (T) -> String
    ): List<T> {
        val ex = excludedFirstId?.trim().orEmpty()
        if (ex.isEmpty() || items.size <= 1) return items
        if (getId(items[0]).trim() != ex) return items
        val swapIdx = items.indexOfFirst { getId(it).trim() != ex }
        if (swapIdx <= 0) return items
        val mutable = items.toMutableList()
        val first = mutable.removeAt(0)
        // Push the previous session's top post down so scrolling up feels truly fresh
        val insertPos = minOf(swapIdx + 2, mutable.size)
        mutable.add(insertPos, first)
        return mutable
    }

    @JvmStatic
    fun markSeen(
        context: Context,
        itemType: String,
        itemId: String?,
        immediateFlush: Boolean = false
    ) {
        val cleanId = itemId?.trim().orEmpty()
        if (cleanId.isBlank() || cleanId.startsWith("bl_sug_")) return
        val appContext = context.applicationContext
        init(appContext)

        val normType = normalizeType(itemType)
        val key = mapKey(normType, cleanId)
        val now = System.currentTimeMillis()
        val existing = seenMap[key]
        // Deduplicate rapid repeated triggers inside 15s while keeping timestamp fresh
        val newCount = if (existing != null && now - existing.lastSeenAtMs < 15_000L) {
            existing.seenCount
        } else {
            (existing?.seenCount ?: 0) + 1
        }
        val entry = SeenEntry(
            itemType = normType,
            itemId = cleanId,
            seenCount = newCount,
            lastSeenAtMs = now
        )
        seenMap[key] = entry
        pendingSync[key] = entry
        recordRecentShown(key)
        persistLocal(appContext)

        if (immediateFlush || pendingSync.size >= 10 || now - lastFlushRequestMs.get() >= SYNC_DEBOUNCE_MS) {
            flushSyncAsync(appContext)
        }
    }

    /** Records local-only preference feedback in the active account's preference file. */
    @JvmStatic
    fun recordPreferenceSignal(
        context: Context,
        postId: String,
        creatorId: String,
        caption: String,
        signal: FeedPreferenceSignal,
        watchRatio: Double = 0.0,
        expectedAccountId: String? = null
    ) {
        val cleanPostId = postId.trim()
        if (cleanPostId.isBlank()) return
        val appContext = context.applicationContext
        init(appContext)
        val delta = FeedPreferenceScoring.eventDelta(signal, watchRatio)
        if (delta == 0.0) return

        synchronized(accountLock) {
            if (expectedAccountId != null && activeAccountId != expectedAccountId) return
            val now = System.currentTimeMillis()
            updatePreferenceScore("metric:signal:${signal.name.lowercase()}", 0.01, now)
            updatePreferenceScore("post:$cleanPostId", delta, now)
            val cleanCreatorId = creatorId.trim()
            if (cleanCreatorId.isNotBlank()) {
                val creatorMultiplier = if (signal == FeedPreferenceSignal.NOT_INTERESTED) 0.55 else 0.35
                updatePreferenceScore("creator:$cleanCreatorId", delta * creatorMultiplier, now)
            }
            val topicMultiplier = if (signal == FeedPreferenceSignal.NOT_INTERESTED) 0.45 else 0.40
            FeedPreferenceScoring.extractContentTopics(caption).forEach { topic ->
                updatePreferenceScore("topic:$topic", delta * topicMultiplier, now)
            }
            persistLocal(appContext)
            preferenceRevisionRef.incrementAndGet()
        }
        syncPreferenceScoresAsync(appContext)
    }

    /** Records watch feedback once when an active video page leaves composition. */
    @JvmStatic
    fun recordPlaybackFeedback(
        context: Context,
        postId: String,
        creatorId: String,
        caption: String,
        watchedMs: Long,
        durationMs: Long,
        completed: Boolean,
        expectedAccountId: String? = null,
        itemType: String = "post"
    ) {
        init(context.applicationContext)
        if (expectedAccountId != null && activeAccountId != expectedAccountId) return
        val seenCount = getSeenEntry(context, itemType, postId)?.seenCount ?: 0
        FeedPreferenceScoring.playbackSignals(watchedMs, durationMs, completed, seenCount)
            .forEach { classified ->
                recordPreferenceSignal(
                    context = context,
                    postId = postId,
                    creatorId = creatorId,
                    caption = caption,
                    signal = classified.signal,
                    watchRatio = classified.watchRatio,
                    expectedAccountId = expectedAccountId
                )
            }
    }

    @JvmStatic
    fun markSeenBatchJson(context: Context, jsonArrayStr: String?) {
        if (jsonArrayStr.isNullOrBlank()) return
        val appContext = context.applicationContext
        init(appContext)
        try {
            val arr = JSONArray(jsonArrayStr)
            val now = System.currentTimeMillis()
            var changed = false
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { o.optString("item_id") }.trim()
                if (id.isBlank() || id.startsWith("bl_sug_")) continue
                val type = normalizeType(o.optString("type").ifBlank { o.optString("item_type") })
                val ts = o.optLong("ts", o.optLong("last_seen_at_ms", now)).let { if (it > 0L) it else now }
                val key = mapKey(type, id)
                val existing = seenMap[key]
                val entry = if (existing == null || ts >= existing.lastSeenAtMs) {
                    SeenEntry(
                        itemType = type,
                        itemId = id,
                        seenCount = maxOf((existing?.seenCount ?: 0) + 1, o.optInt("count", 1)),
                        lastSeenAtMs = maxOf(existing?.lastSeenAtMs ?: 0L, ts)
                    )
                } else existing
                seenMap[key] = entry
                pendingSync[key] = entry
                recordRecentShown(key)
                changed = true
            }
            if (changed) {
                persistLocal(appContext)
                flushSyncAsync(appContext)
            }
        } catch (e: Exception) {
            Log.w(TAG, "markSeenBatchJson error: ${e.message}")
        }
    }

    @JvmStatic
    fun getSeenEntry(context: Context, itemType: String, itemId: String): SeenEntry? {
        init(context.applicationContext)
        return seenMap[mapKey(itemType, itemId)]
    }

    /**
     * Exposes the unified seen map as compact JSON for the WebView feeds:
     * { "post:<id>": [seenCount, lastSeenMs], ... } (or filtered keys "<id>": [count, ms] when itemType is provided).
     */
    @JvmStatic
    @JvmOverloads
    fun getSeenSnapshotJson(context: Context, itemType: String? = null): String {
        init(context.applicationContext)
        val filterType = itemType?.takeIf { it.isNotBlank() }?.let { normalizeType(it) }
        val obj = JSONObject()
        for ((k, v) in seenMap) {
            if (filterType != null && v.itemType != filterType) continue
            val arr = JSONArray().put(v.seenCount).put(v.lastSeenAtMs)
            obj.put(if (filterType != null) v.itemId else k, arr)
        }
        return obj.toString()
    }

    /**
     * Ranks and diversifies any list of feed items using:
     * 1. Unseen first (weighted fairness shuffle: fresh <72h + low-view boost + trending blend)
     * 2. Recycled (>7 days since last seen, shuffled with sessionSeed)
     * 3. Cooldown (seen within last 7 days, pushed to bottom, shuffled lightly by age + sessionSeed)
     * 4. Strict 3-post sliding creator spacing window across ALL buckets continuously.
     */
    fun <T> rankAndSpace(
        context: Context,
        items: List<T>,
        itemType: String,
        getId: (T) -> String,
        getCreatorId: (T) -> String?,
        getCreatedAtIso: (T) -> String?,
        getViewsCount: (T) -> Long,
        getLikesCount: (T) -> Long,
        seedOverride: Long? = null,
        getAffinityScore: (T) -> Double = { 0.0 },
        getTopicTags: (T) -> List<String> = { emptyList() },
        getCommentsCount: (T) -> Long = { 0L },
        getRepostsCount: (T) -> Long = { 0L },
        getItemType: (T) -> String = { itemType }
    ): List<T> {
        init(context.applicationContext)
        if (items.size <= 1) return items

        val now = System.currentTimeMillis()
        val seed = seedOverride ?: sessionSeedRef.get()
        val rng = Random(seed xor normalizeType(itemType).hashCode().toLong())
        val normType = normalizeType(itemType)

        // Deduplicate by ID first preserving latest occurrence
        val uniqueMap = LinkedHashMap<String, T>()
        for (it in items) {
            val id = getId(it).trim()
            if (id.isNotBlank() && !uniqueMap.containsKey(id)) {
                uniqueMap[id] = it
            }
        }
        val uniqueList = uniqueMap.values.toList()

        data class Scored<X>(
            val item: X,
            val id: String,
            val creatorId: String,
            val ageMs: Long,
            val views: Long,
            val likes: Long,
            val lastSeenMs: Long,
            val seenCount: Int,
            val randTie: Double,
            val fairScore: Double
        )

        val unseenFresh = mutableListOf<Scored<T>>()
        val unseenFair = mutableListOf<Scored<T>>()
        val unseenTrending = mutableListOf<Scored<T>>()
        val recycledPool = mutableListOf<Scored<T>>()
        val cooldownPool = mutableListOf<Scored<T>>()
        val justShownPool = mutableListOf<Scored<T>>()
        val recentSet = synchronized(recentLock) { recentShownOrder.toSet() }

        for (item in uniqueList) {
            val id = getId(item).trim()
            val creator = getCreatorId(item)?.trim().orEmpty()
            val createdMs = parseIsoToMs(getCreatedAtIso(item)) ?: (now - 10L * 24L * 3600L * 1000L)
            val ageMs = (now - createdMs).coerceAtLeast(0L)
            val views = getViewsCount(item).coerceAtLeast(0L)
            val likes = getLikesCount(item).coerceAtLeast(0L)
            val comments = getCommentsCount(item).coerceAtLeast(0L)
            val reposts = getRepostsCount(item).coerceAtLeast(0L)
            val itemNormType = normalizeType(getItemType(item))
            val entry = seenMap[mapKey(itemNormType, id)]
            val lastSeenMs = entry?.lastSeenAtMs ?: 0L
            val seenCount = entry?.seenCount ?: 0

            // Deterministic per-session random score so order stays stable within a launch
            // but reshuffles cleanly on every cold open or pull-to-refresh.
            val itemSeed = seed xor id.hashCode().toLong() xor (creator.hashCode().toLong() shl 17)
            val randTie = Random(itemSeed).nextDouble()

            val engagement = ln(1.0 + likes * 3.0 + comments * 2.0 + reposts * 1.2 + views * 0.4)
            val freshnessBoost = when {
                ageMs <= 24L * 3600L * 1000L -> 2.4
                ageMs <= FRESH_WINDOW_MS -> 1.5
                ageMs <= 7L * 24L * 3600L * 1000L -> 0.8
                else -> 0.2
            }
            val lowViewBoost = if (views <= 10L) 1.6 else if (views <= 30L) 0.9 else 0.0
            val affinityBoost = getAffinityScore(item).coerceIn(0.0, 5.0)
            val creatorHasHistory = creator.isNotBlank() &&
                (preferenceScores.containsKey("creator:$creator") || remotePreferenceScores.containsKey("creator:$creator"))
            val creatorDiscoveryBoost = if (creator.isNotBlank() && !creatorHasHistory) 0.35 else 0.0
            val behaviorBoost = if (normType == "post") {
                getPreferenceScore(id, creator, getTopicTags(item), now)
            } else 0.0
            val fairScore = freshnessBoost + lowViewBoost + engagement * 0.45 + affinityBoost +
                behaviorBoost + creatorDiscoveryBoost + randTie * 3.2

            val s = Scored(item, id, creator, ageMs, views, likes, lastSeenMs, seenCount, randTie, fairScore)
            val entryKey = mapKey(itemNormType, id)
            when {
                entryKey in recentSet -> justShownPool.add(s)
                seenCount == 0 || lastSeenMs <= 0L -> {
                    when {
                        ageMs <= FRESH_WINDOW_MS -> unseenFresh.add(s)
                        views <= 12L -> unseenFair.add(s)
                        else -> unseenTrending.add(s)
                    }
                }
                now - lastSeenMs >= COOLDOWN_MS -> recycledPool.add(s)
                else -> cooldownPool.add(s)
            }
        }

        // Weighted shuffle inside each bucket
        unseenFresh.sortByDescending { it.fairScore }
        unseenFair.sortByDescending { it.fairScore }
        unseenTrending.sortByDescending { it.fairScore }
        // Recycled & Cooldown: combine age-since-seen rank with strong session shuffle so it
        // NEVER replays the exact same oldest-seen-first loop on restart!
        recycledPool.sortByDescending {
            it.randTie * 4.0 + ((now - it.lastSeenMs).toDouble() / COOLDOWN_MS) + it.fairScore * 0.12
        }
        cooldownPool.sortByDescending {
            it.randTie * 3.5 + ((now - it.lastSeenMs).toDouble() / COOLDOWN_MS) + it.fairScore * 0.15
        }
        // Shuffle justShown using sessionSeed so restarts NEVER replay the same oldest-seen post at index 0
        justShownPool.sortByDescending { it.randTie * 3.0 - (it.lastSeenMs.toDouble() / maxOf(1.0, now.toDouble())) * 0.25 }

        // Interleave unseen pools fairly: Fresh + Low-view discovery + Trending
        val unseenBlended = mutableListOf<Scored<T>>()
        var fi = 0; var ui = 0; var ti = 0
        while (fi < unseenFresh.size || ui < unseenFair.size || ti < unseenTrending.size) {
            if (fi < unseenFresh.size) unseenBlended.add(unseenFresh[fi++])
            if (ui < unseenFair.size) unseenBlended.add(unseenFair[ui++])
            if (ti < unseenTrending.size) unseenBlended.add(unseenTrending[ti++])
            if (fi < unseenFresh.size && rng.nextBoolean()) unseenBlended.add(unseenFresh[fi++])
        }

        // Strict 3-post sliding creator spacing window ACROSS ALL BUCKETS continuously
        val out = mutableListOf<T>()
        val recentCreators = ArrayDeque<String>()

        fun drainWithSpacing(pool: MutableList<Scored<T>>) {
            while (pool.isNotEmpty()) {
                var pickedIdx = -1
                // Strictly enforce window of 3 first, relaxing only if remaining pool has no other creator
                for (win in listOf(CREATOR_SPACING_WINDOW, 2, 1, 0)) {
                    val blocked = if (win <= 0) emptySet() else recentCreators.takeLast(win).toSet()
                    pickedIdx = pool.indexOfFirst { cand ->
                        cand.creatorId.isBlank() || cand.creatorId !in blocked
                    }
                    if (pickedIdx >= 0) break
                }
                if (pickedIdx < 0) pickedIdx = 0
                val chosen = pool.removeAt(pickedIdx)
                out.add(chosen.item)
                if (chosen.creatorId.isNotBlank()) {
                    recentCreators.addLast(chosen.creatorId)
                    while (recentCreators.size > CREATOR_SPACING_WINDOW + 2) {
                        recentCreators.removeFirst()
                    }
                }
            }
        }

        drainWithSpacing(unseenBlended)
        drainWithSpacing(recycledPool)
        drainWithSpacing(cooldownPool)
        drainWithSpacing(justShownPool)
        val finalList = if (normType == "post") {
            enforceFreshFirstItem(out, getLastFirstPostId(context), getId)
        } else out
        synchronized(accountLock) {
            recordMetricCount("metric:rank:candidates", uniqueList.size, now)
            recordMetricCount("metric:rank:fresh", unseenFresh.size, now)
            recordMetricCount("metric:rank:low_view", unseenFair.size, now)
            recordMetricCount("metric:rank:trending", unseenTrending.size, now)
            recordMetricCount("metric:rank:recycled", recycledPool.size, now)
            recordMetricCount("metric:rank:cooldown", cooldownPool.size, now)
            recordMetricCount("metric:rank:output", finalList.size, now)
            val topCreatorCount = finalList.take(3).mapNotNull { getCreatorId(it)?.trim()?.takeIf(String::isNotBlank) }.distinct().size
            recordMetricCount("metric:rank:top3_creator_diversity", topCreatorCount, now)
            persistLocal(context.applicationContext)
        }
        syncPreferenceScoresAsync(context.applicationContext)
        return finalList
    }

    @JvmStatic
    fun flushSyncAsync(context: Context) {
        val appContext = context.applicationContext
        init(appContext)
        syncPreferenceScoresAsync(appContext)
        if (pendingSync.isEmpty()) return
        if (!syncing.compareAndSet(false, true)) return
        val accountId = activeAccountId
        val accountDeviceHash = accountScopedDeviceHash(appContext, accountId)
        val accountToken = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: SupabaseClient.ANON_KEY
        lastFlushRequestMs.set(System.currentTimeMillis())

        Thread {
            try {
                val deviceHash = accountDeviceHash
                val token = accountToken
                val snapshot = pendingSync.entries.toList().take(120)
                if (snapshot.isEmpty()) return@Thread

                val itemsJson = JSONArray()
                for ((_, entry) in snapshot) {
                    itemsJson.put(
                        JSONObject()
                            .put("item_type", entry.itemType)
                            .put("item_id", entry.itemId)
                            .put("seen_count", entry.seenCount)
                            .put("last_seen_at", Instant.ofEpochMilli(entry.lastSeenAtMs).toString())
                    )
                }

                val body = JSONObject()
                    .put("p_device_hash", deviceHash)
                    .put("p_items", itemsJson)
                    .toString()

                val req = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/sync_seen_items_batch")
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful && activeAccountId == accountId) {
                        for ((k, v) in snapshot) {
                            val current = pendingSync[k]
                            if (current != null && current.lastSeenAtMs <= v.lastSeenAtMs) {
                                pendingSync.remove(k)
                            }
                        }
                        persistPendingOnly(appContext)
                    } else {
                        Log.w(TAG, "sync_seen_items_batch HTTP ${resp.code}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "flushSyncAsync warning: ${e.message}")
            } finally {
                syncing.set(false)
            }
        }.start()
    }

    @JvmStatic
    @JvmOverloads
    fun pullCloudSeenAsync(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        init(appContext)
        val accountId = activeAccountId
        val prefs = appContext.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
        val lastPull = prefs.getLong(KEY_LAST_PULL_MS, 0L)
        if (!force && System.currentTimeMillis() - lastPull < CLOUD_PULL_MIN_INTERVAL_MS) return
        val accountToken = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: SupabaseClient.ANON_KEY
        val accountDeviceHash = accountScopedDeviceHash(appContext, accountId)

        Thread {
            try {
                val deviceHash = accountDeviceHash
                val token = accountToken
                val body = JSONObject()
                    .put("p_device_hash", deviceHash)
                    .put("p_days", 30)
                    .toString()

                val req = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/get_seen_items_window")
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@Thread
                    val text = resp.body?.string().orEmpty()
                    if (activeAccountId != accountId) return@Thread
                    val arr = JSONArray(text.ifBlank { "[]" })
                    var merged = 0
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val type = normalizeType(o.optString("item_type"))
                        val id = o.optString("item_id").trim()
                        if (id.isBlank()) continue
                        val count = o.optInt("seen_count", 1).coerceAtLeast(1)
                        val tsMs = parseIsoToMs(o.optString("last_seen_at")) ?: continue
                        val key = mapKey(type, id)
                        val existing = seenMap[key]
                        if (existing == null || tsMs > existing.lastSeenAtMs) {
                            seenMap[key] = SeenEntry(
                                itemType = type,
                                itemId = id,
                                seenCount = maxOf(existing?.seenCount ?: 0, count),
                                lastSeenAtMs = maxOf(existing?.lastSeenAtMs ?: 0L, tsMs)
                            )
                            merged++
                        }
                    }
                    prefs.edit().putLong(KEY_LAST_PULL_MS, System.currentTimeMillis()).apply()
                    if (merged > 0) {
                        persistLocal(appContext)
                        Log.d(TAG, "Merged $merged seen items from cloud")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "pullCloudSeenAsync warning: ${e.message}")
            }
        }.start()
    }

    /**
     * Sync per-device snapshots for signed-in accounts. Each device writes only its own row;
     * other devices are blended at ranking time, avoiding last-writer-wins data loss.
     */
    private fun syncPreferenceScoresAsync(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        if (activeAccountId.isBlank() || activeAccountId == "anonymous") return
        val now = System.currentTimeMillis()
        if (!force && now - lastPreferenceSyncMs.get() < PREFERENCE_SYNC_MIN_INTERVAL_MS) return
        if (!preferenceSyncing.compareAndSet(false, true)) {
            preferenceSyncPending.set(true)
            return
        }
        lastPreferenceSyncMs.set(now)
        val accountId = activeAccountId
        val accountToken = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() && it != SupabaseClient.ANON_KEY }
            ?: run { preferenceSyncing.set(false); return }
        val deviceHash = accountScopedDeviceHash(appContext, accountId)

        Thread {
            try {
                val pullUrl = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_feed_preference_scores" +
                    "?select=preference_key,score,updated_at,event_count" +
                    "&user_id=eq.$accountId&device_hash=neq.$deviceHash&order=updated_at.desc&limit=$MAX_PREFERENCE_ENTRIES"
                val pullRequest = Request.Builder().url(pullUrl)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $accountToken").get().build()
                val remoteRows = mutableMapOf<String, MutableList<PreferenceEntry>>()
                httpClient.newCall(pullRequest).execute().use { response ->
                    if (response.isSuccessful && activeAccountId == accountId) {
                        val rows = JSONArray(response.body?.string().orEmpty().ifBlank { "[]" })
                        for (i in 0 until rows.length()) {
                            val row = rows.optJSONObject(i) ?: continue
                            val key = row.optString("preference_key").trim()
                            val score = row.optDouble("score", Double.NaN)
                            val updatedAt = try { Instant.parse(row.optString("updated_at")).toEpochMilli() } catch (_: Exception) { 0L }
                            if (key.isBlank() || !score.isFinite() || updatedAt <= 0L) continue
                            remoteRows.getOrPut(key) { mutableListOf() }.add(PreferenceEntry(
                                score.coerceIn(FeedPreferenceScoring.MIN_SCORE, FeedPreferenceScoring.MAX_SCORE),
                                updatedAt, row.optInt("event_count", 1).coerceAtLeast(1)))
                        }
                        val mergedRemote = mutableMapOf<String, PreferenceEntry>()
                        val mergeNow = System.currentTimeMillis()
                        for ((key, entries) in remoteRows) {
                            if (entries.isEmpty()) continue
                            val decayed = entries.map { FeedPreferenceScoring.decay(it.score, (mergeNow - it.updatedAtMs).coerceAtLeast(0L)) }
                            mergedRemote[key] = PreferenceEntry(
                                decayed.average().coerceIn(FeedPreferenceScoring.MIN_SCORE, FeedPreferenceScoring.MAX_SCORE),
                                mergeNow, entries.sumOf { it.eventCount }.coerceAtLeast(1))
                        }
                        synchronized(accountLock) {
                            if (activeAccountId == accountId) {
                                remotePreferenceScores.clear()
                                remotePreferenceScores.putAll(mergedRemote)
                                preferenceRevisionRef.incrementAndGet()
                            }
                        }
                    } else if (!response.isSuccessful) {
                        Log.w(TAG, "pull feed preferences HTTP ${response.code}")
                    }
                }
                if (activeAccountId != accountId) return@Thread
                val rows = JSONArray()
                for ((key, entry) in preferenceScores.entries.toList().take(MAX_PREFERENCE_ENTRIES)) {
                    if (key.isBlank() || key.length > 160) continue
                    rows.put(JSONObject().put("user_id", accountId).put("device_hash", deviceHash)
                        .put("preference_key", key)
                        .put("score", entry.score)
                        .put("updated_at", Instant.ofEpochMilli(entry.updatedAtMs).toString())
                        .put("event_count", entry.eventCount))
                }
                if (rows.length() > 0) {
                    val pushRequest = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/rest/v1/user_feed_preference_scores?on_conflict=user_id,device_hash,preference_key")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer $accountToken")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", "resolution=merge-duplicates,return=minimal")
                        .post(rows.toString().toRequestBody(jsonMediaType)).build()
                    httpClient.newCall(pushRequest).execute().use { response ->
                        if (!response.isSuccessful) Log.w(TAG, "push feed preferences HTTP ${response.code}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "syncPreferenceScoresAsync warning: ${e.message}")
            } finally {
                preferenceSyncing.set(false)
                if (preferenceSyncPending.getAndSet(false) && activeAccountId == accountId) {
                    syncPreferenceScoresAsync(appContext, force = true)
                }
            }
        }.start()
    }
    private fun loadLocal(context: Context) {
        val prefs = context.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
        try {
            val raw = prefs.getString(KEY_SEEN_MAP, null)
            if (!raw.isNullOrBlank()) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val arr = obj.optJSONArray(key) ?: continue
                    val idx = key.indexOf(':')
                    if (idx <= 0 || idx >= key.length - 1) continue
                    val type = key.substring(0, idx)
                    val id = key.substring(idx + 1)
                    seenMap[key] = SeenEntry(
                        itemType = type,
                        itemId = id,
                        seenCount = arr.optInt(0, 1),
                        lastSeenAtMs = arr.optLong(1, 0L)
                    )
                }
            }
            val pendRaw = prefs.getString(KEY_PENDING_SYNC, null)
            if (!pendRaw.isNullOrBlank()) {
                val obj = JSONObject(pendRaw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val arr = obj.optJSONArray(key) ?: continue
                    val idx = key.indexOf(':')
                    if (idx <= 0 || idx >= key.length - 1) continue
                    pendingSync[key] = SeenEntry(
                        itemType = key.substring(0, idx),
                        itemId = key.substring(idx + 1),
                        seenCount = arr.optInt(0, 1),
                        lastSeenAtMs = arr.optLong(1, 0L)
                    )
                }
            }
            val recentRaw = prefs.getString(KEY_RECENT_SHOWN, null)
            if (!recentRaw.isNullOrBlank()) {
                val arr = JSONArray(recentRaw)
                synchronized(recentLock) {
                    recentShownOrder.clear()
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i, "").trim()
                        if (k.isNotEmpty() && k !in recentShownOrder) {
                            recentShownOrder.add(k)
                        }
                    }
                    while (recentShownOrder.size > MAX_RECENT_SHOWN) {
                        recentShownOrder.removeAt(0)
                    }
                }
            }
            val preferenceRaw = prefs.getString(KEY_PREFERENCE_SCORES, null)
            if (!preferenceRaw.isNullOrBlank()) {
                val obj = JSONObject(preferenceRaw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val values = obj.optJSONArray(key) ?: continue
                    val score = values.optDouble(0, 0.0)
                    val updatedAt = values.optLong(1, 0L)
                    if (key.isNotBlank() && updatedAt > 0L && score.isFinite()) {
                        preferenceScores[key] = PreferenceEntry(score, updatedAt, values.optInt(2, 1).coerceAtLeast(1))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "loadLocal error: ${e.message}")
        }
    }

    private fun recordMetricCount(key: String, count: Int, now: Long) {
        if (key.isBlank() || count <= 0) return
        val previous = preferenceScores[key]
        val decayed = previous?.let {
            FeedPreferenceScoring.decay(it.score, (now - it.updatedAtMs).coerceAtLeast(0L))
        } ?: 0.0
        preferenceScores[key] = PreferenceEntry(
            score = decayed,
            updatedAtMs = now,
            eventCount = ((previous?.eventCount ?: 0) + count).coerceAtMost(1_000_000)
        )
    }

    private fun updatePreferenceScore(key: String, delta: Double, now: Long) {
        if (key.isBlank() || delta == 0.0) return
        val previous = preferenceScores[key]
        val decayed = previous?.let {
            FeedPreferenceScoring.decay(it.score, (now - it.updatedAtMs).coerceAtLeast(0L))
        } ?: 0.0
        preferenceScores[key] = PreferenceEntry(FeedPreferenceScoring.updatedScore(decayed, delta), now, ((previous?.eventCount ?: 0) + 1).coerceAtMost(1_000_000))
    }

    private fun getPreferenceScore(postId: String, creatorId: String, topics: List<String>, now: Long): Double {
        fun score(key: String): Double {
            val local = preferenceScores[key]
            val remote = remotePreferenceScores[key]
            val localScore = local?.let { FeedPreferenceScoring.decay(it.score, (now - it.updatedAtMs).coerceAtLeast(0L)) }
            val remoteScore = remote?.let { FeedPreferenceScoring.decay(it.score, (now - it.updatedAtMs).coerceAtLeast(0L)) }
            return when {
                localScore != null && remoteScore != null -> {
                    val total = (local?.eventCount ?: 1) + (remote?.eventCount ?: 1)
                    val localWeight = ((local?.eventCount ?: 1).toDouble() / total.toDouble()).coerceIn(0.35, 0.80)
                    localScore * localWeight + remoteScore * (1.0 - localWeight)
                }
                localScore != null -> localScore
                remoteScore != null -> remoteScore
                else -> 0.0
            }
        }
        val topicScores = topics.mapNotNull { rawTopic ->
            val topic = rawTopic.trim().removePrefix("#").lowercase()
            val currentScore = score("topic:$topic")
            val legacyScore = if (topic.startsWith("tag:")) score("topic:${topic.removePrefix("tag:")}") else 0.0
            when {
                currentScore != 0.0 -> currentScore
                legacyScore != 0.0 -> legacyScore
                else -> null
            }
        }
        return FeedPreferenceScoring.combine(
            itemScore = score("post:$postId"),
            creatorScore = score("creator:$creatorId"),
            topicScores = topicScores
        )
    }

    private fun recordRecentShown(key: String) {
        synchronized(recentLock) {
            recentShownOrder.remove(key)
            recentShownOrder.add(key)
            while (recentShownOrder.size > MAX_RECENT_SHOWN) {
                recentShownOrder.removeAt(0)
            }
        }
    }

    private fun persistLocal(context: Context) {
        try {
            if (seenMap.size > MAX_LOCAL_ENTRIES) {
                val sorted = seenMap.entries.sortedByDescending { it.value.lastSeenAtMs }
                seenMap.clear()
                sorted.take(MAX_LOCAL_ENTRIES).forEach { seenMap[it.key] = it.value }
            }
            if (preferenceScores.size > MAX_PREFERENCE_ENTRIES) {
                val sorted = preferenceScores.entries.sortedByDescending { it.value.updatedAtMs }
                preferenceScores.clear()
                sorted.take(MAX_PREFERENCE_ENTRIES).forEach { preferenceScores[it.key] = it.value }
            }
            val obj = JSONObject()
            for ((k, v) in seenMap) {
                obj.put(k, JSONArray().put(v.seenCount).put(v.lastSeenAtMs))
            }
            val pendObj = JSONObject()
            for ((k, v) in pendingSync) {
                pendObj.put(k, JSONArray().put(v.seenCount).put(v.lastSeenAtMs))
            }
            val recentArr = JSONArray()
            synchronized(recentLock) {
                for (k in recentShownOrder) {
                    recentArr.put(k)
                }
            }
            val preferenceObj = JSONObject()
            for ((key, entry) in preferenceScores) {
                preferenceObj.put(key, JSONArray().put(entry.score).put(entry.updatedAtMs).put(entry.eventCount))
            }
            context.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SEEN_MAP, obj.toString())
                .putString(KEY_PENDING_SYNC, pendObj.toString())
                .putString(KEY_RECENT_SHOWN, recentArr.toString())
                .putString(KEY_PREFERENCE_SCORES, preferenceObj.toString())
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "persistLocal error: ${e.message}")
        }
    }

    private fun persistPendingOnly(context: Context) {
        try {
            val pendObj = JSONObject()
            for ((k, v) in pendingSync) {
                pendObj.put(k, JSONArray().put(v.seenCount).put(v.lastSeenAtMs))
            }
            context.getSharedPreferences(activePrefsName, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING_SYNC, pendObj.toString())
                .apply()
        } catch (_: Exception) {}
    }

    private fun parseIsoToMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return try {
            Instant.parse(raw.trim()).toEpochMilli()
        } catch (_: Exception) {
            try {
                val clean = raw.trim().replace(" ", "T")
                    .let { if (it.endsWith("Z") || it.contains("+")) it else "${it}Z" }
                Instant.parse(clean).toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
    }
}
