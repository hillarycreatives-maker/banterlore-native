package com.banterlore.app.feed

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import com.banterlore.app.upload.SupabaseClient
import java.util.UUID
import java.util.concurrent.TimeUnit

class SupabaseFeedRepository(private val context: Context) {

    companion object {
        private const val FEED_POST_SELECT =
            "id,user_id,caption,video_url,media_url,media_urls,thumbnail_url,post_type,created_at,likes_count,comments_count,shares_count,views_count,audio_url"
        private const val PURGED_IDS_FILTER =
            "bd3f9065-9e4d-45cb-8cf7-e17c270c53f3,10c1a749-b7ee-4284-9a02-67812e0818df,20d23c9d-f03a-4b5c-8561-8cfcaf6c162b,dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6,a60872e4-2a74-4792-be0d-d06bbee574d3"
        private val PURGED_POST_IDS = setOf(
            "bd3f9065-9e4d-45cb-8cf7-e17c270c53f3",
            "10c1a749-b7ee-4284-9a02-67812e0818df",
            "20d23c9d-f03a-4b5c-8561-8cfcaf6c162b",
            "dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6",
            "a60872e4-2a74-4792-be0d-d06bbee574d3"
        )
        @Volatile private var cachedRankedPool: List<FeedPost> = emptyList()
        @Volatile private var cachedPoolSeed: Long = 0L
        @Volatile private var cachedPoolAtMs: Long = 0L
        @Volatile private var cachedPoolAccountScope: String = ""
        @Volatile private var cachedPoolPreferenceRevision: Long = -1L
        private const val RANKED_POOL_TTL_MS = 5L * 60_000L

        /**
         * Drop the cached ranked pool immediately (account switch, logout,
         * fresh session). The pool is process-wide, so without this the
         * previous account's/session's page could be served again.
         */
        @JvmStatic
        fun invalidateCachedPool() {
            cachedRankedPool = emptyList()
            cachedPoolSeed = 0L
            cachedPoolAtMs = 0L
            cachedPoolAccountScope = ""
            cachedPoolPreferenceRevision = -1L
        }
        private const val VIEW_DEVICE_ID_PREF_KEY = "view_tracking_device_id"
        private val viewDeviceIdLock = Any()

        @JvmStatic
        fun normalizeViewPostType(rawType: String?): String {
            return when (rawType?.trim()?.lowercase()) {
                "song", "song_clip", "audio", "music" -> "song"
                else -> "post"
            }
        }

        @JvmStatic
        fun resolveBestViewsCount(
            columnViews: Int,
            postViewsRows: Int,
            videoViewRows: Int = 0
        ): Int = maxOf(columnViews.coerceAtLeast(0), postViewsRows.coerceAtLeast(0), videoViewRows.coerceAtLeast(0))

        @JvmStatic
        fun parseRpcViewCount(rawBody: String?): Int? {
            val clean = rawBody?.trim().orEmpty()
            if (clean.isEmpty() || clean == "null") return null
            clean.toIntOrNull()?.takeIf { it >= 0 }?.let { return it }
            return try {
                val obj = JSONObject(clean)
                obj.optInt("views_count", -1).takeIf { it >= 0 }
                    ?: obj.optInt("play_count", -1).takeIf { it >= 0 }
                    ?: obj.optInt("count", -1).takeIf { it >= 0 }
            } catch (_: Exception) {
                null
            }
        }
    }

    private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val supabaseUrl = "https://yjninmwqalgwkqbqythw.supabase.co"
    private val anonKey = "sb_publishable_fvf23WHW_VpbwurHfsKqiw_SqZk0Qjz"

    private fun authToken(): String {
        SupabaseClient.init(context)
        val token = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: return anonKey
        // Never send a token whose JWT subject is a different account than
        // the persisted user id (stale pairing after a switch): ranked
        // results/signals would be attributed to the previous account.
        val subject = SupabaseClient.extractJwtSub(token)
        val uid = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
        if (subject != null && uid != null && subject != uid) return anonKey
        return token
    }

    private fun anonymousViewDeviceId(): String = synchronized(viewDeviceIdLock) {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        prefs.getString(VIEW_DEVICE_ID_PREF_KEY, null)?.takeIf { it.isNotBlank() } ?: run {
            val generated = "native_android_${UUID.randomUUID()}"
            prefs.edit().putString(VIEW_DEVICE_ID_PREF_KEY, generated).commit()
            prefs.getString(VIEW_DEVICE_ID_PREF_KEY, null)?.takeIf { it.isNotBlank() } ?: generated
        }
    }

    // Resolve identity at point of use. A repository can outlive an account switch;
    // caching this value (or writing a synthetic UUID into the auth prefs) can attribute
    // feed actions to the previous account.
    private val currentUserId: String
        get() {
            SupabaseClient.init(context)
            return SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: ""
        }

    private val currentDisplayName: String
        get() {
            SupabaseClient.init(context)
            val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
            val candidates = listOf(
                SupabaseClient.currentUserName,
                prefs.getString("display_name", null),
                SupabaseClient.currentUserHandle,
                prefs.getString("username", null)
            )
            return candidates.firstOrNull {
                !it.isNullOrBlank() && !it.equals("user", true) && !it.equals("creator", true)
            } ?: "Loading..."
        }

    private val currentUsername: String
        get() {
            SupabaseClient.init(context)
            val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
            val value = SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() }
                ?: prefs.getString("username", null)
            return value?.takeIf {
                it.isNotBlank() && !it.equals("user", true) && !it.equals("creator", true)
            } ?: ""
        }

    private suspend fun getAllUserIds(token: String): List<String> {
        val ids = mutableListOf<String>()
        if (currentUserId.isNotBlank()) ids.add(currentUserId)
        try {
            val resolvedPid = SupabaseClient.resolveProfileId(currentUserId, token)
            if (!resolvedPid.isNullOrBlank() && resolvedPid != currentUserId) {
                ids.add(resolvedPid)
            }
        } catch (_: Exception) {}
        return ids.distinct()
    }

    suspend fun recordQualifiedVideoPlayback(postId: String, postType: String, ownerId: String?) = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext
        try {
            val token = authToken()
            val viewerCandidates = getAllUserIds(token)
            val primaryViewer = viewerCandidates.firstOrNull()
            val deviceId = primaryViewer ?: anonymousViewDeviceId()
            val payload = JSONObject().apply {
                put("p_content_id", postId)
                put("p_content_type", if (normalizeViewPostType(postType) == "song") "song" else postType.trim().lowercase().ifBlank { "post" })
                put("p_watch_seconds", 30)
                put("p_device_id", deviceId)
                put("p_is_boosted", false)
            }
            val request = Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/record_video_view")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) Log.w("SupabaseFeed", "Qualified playback RPC failed (${response.code}) for $postId")
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Qualified playback tracking warning: ${e.message}")
        }
    }

    suspend fun recordPostView(
        postId: String,
        postType: String = "post",
        ownerId: String? = null
    ): Int? = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext null
        val normalizedType = normalizeViewPostType(postType)
        FeedRotationManager.markSeen(context, normalizedType, postId, immediateFlush = false)
        var authoritativeCount: Int? = null
        try {
            val token = authToken()
            val viewerCandidates = getAllUserIds(token)
            val primaryViewer = viewerCandidates.firstOrNull()
            val deviceId = primaryViewer ?: anonymousViewDeviceId()
            val jsonMedia = "application/json".toMediaType()

            // 1. Primary RPC: record_post_view with normalized post_type ("post" | "song")
            var rpcOk = false
            var attempt = 0
            var retryableFailure = true
            val rpcJson = JSONObject().apply {
                put("p_post_id", postId)
                put("p_viewer_id", primaryViewer ?: JSONObject.NULL)
                put("p_device_id", deviceId)
                put("p_post_type", normalizedType)
                // Select the canonical text-ID overload explicitly; the UUID compatibility
                // overload has the same first four argument names and defaults.
                put("p_is_boosted", false)
            }
            val rpcReq = Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/record_post_view")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .post(rpcJson.toString().toRequestBody(jsonMedia))
                .build()
            while (attempt < 2 && !rpcOk && retryableFailure) {
                retryableFailure = false
                try {
                    client.newCall(rpcReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            authoritativeCount = parseRpcViewCount(body)
                            rpcOk = authoritativeCount != null
                            retryableFailure = !rpcOk
                            if (!rpcOk) {
                                Log.w("SupabaseFeed", "record_post_view returned no parseable count for $postId: ${body.take(200)}")
                            }
                        } else {
                            retryableFailure = resp.code == 429 || resp.code >= 500
                            Log.w("SupabaseFeed", "record_post_view RPC failed (${resp.code}) for $postId: ${body.take(200)}")
                        }
                    }
                } catch (e: Exception) {
                    retryableFailure = true
                    Log.w("SupabaseFeed", "record_post_view attempt ${attempt + 1} warning for $postId: ${e.message}")
                }
                attempt++
                if (!rpcOk && retryableFailure && attempt < 2) delay(400L)
            }

            if (rpcOk && authoritativeCount == 0) {
                val canonicalCount = fetchAccurateViewCount(postId, normalizedType)
                if (canonicalCount > 0) authoritativeCount = canonicalCount
            }

            // Never write directly to post_views: the protected recorder RPC is the
            // only supported path. A failed RPC remains a failed view attempt.
            if (!rpcOk) {
                Log.w("SupabaseFeed", "View was not recorded because record_post_view failed for $postId")
            }

        } catch (e: Exception) {
            Log.w("SupabaseFeed", "recordPostView warning: ${e.message}")
        }
        authoritativeCount
    }

    suspend fun fetchAccurateViewCount(postId: String, postType: String = "post"): Int = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext 0
        try {
            val payload = JSONObject().put("p_post_ids", JSONArray().put(postId))
            val request = Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/get_posts_view_counts")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer ${authToken()}")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w("SupabaseFeed", "get_posts_view_counts failed (${response.code}) for $postId")
                    0
                } else {
                    val rows = JSONArray(response.body?.string().orEmpty())
                    rows.optJSONObject(0)?.optLong("views_count", 0L)
                        ?.coerceAtLeast(0L)?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "fetchAccurateViewCount warning: ${e.message}")
            0
        }
    }

    private fun executeGet(url: String): Pair<Boolean, String> {
        var token = authToken()
        for (attempt in 0..1) {
            var shouldRetry = false
            var result: Pair<Boolean, String>? = null
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    result = true to body
                } else if (attempt == 0 && (response.code == 401 || response.code == 403)) {
                    val refreshed = SupabaseClient.refreshAccessTokenBlocking(context, force = false)
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        token = refreshed
                        shouldRetry = true
                    } else {
                        Log.w("SupabaseFeed", "GET failed (${response.code}) for $url")
                        result = false to body
                    }
                } else {
                    Log.w("SupabaseFeed", "GET failed (${response.code}) for $url")
                    result = false to body
                }
            }
            if (result != null) return result!!
            if (!shouldRetry) break
        }
        return false to ""
    }

    suspend fun getFeedPosts(): List<FeedPost> = getFeedPostsResult(limit = 25, offset = 0).posts

    suspend fun getPostByIdFast(postId: String): FeedPost? = withContext(Dispatchers.IO) {
        if (postId.isBlank() || postId in PURGED_POST_IDS) return@withContext null
        try {
            val token = authToken()
            val url = "$supabaseUrl/rest/v1/user_posts?id=eq.$postId&select=$FEED_POST_SELECT&limit=1"
            val (ok, body) = executeGet(url)
            if (!ok) return@withContext null
            val jsonArray = JSONArray(body.ifBlank { "[]" })
            if (jsonArray.length() == 0) return@withContext null
            hydratePosts(jsonArray, token).firstOrNull()
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "getPostByIdFast warning: ${e.message}")
            null
        }
    }

    suspend fun getFeedPostsResult(
        limit: Int = 20,
        offset: Int = 0,
        seedOverride: Long? = null
    ): FeedLoadResult = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val safeLimit = limit.coerceAtLeast(1)
            val safeOffset = offset.coerceAtLeast(0)
            // Use the caller's session seed when given: the ranked RPC page
            // and this local fallback must belong to the same session, or
            // pagination mixes two rankings and repeats the first page.
            val seed = seedOverride ?: FeedRotationManager.getSessionSeed()
            val preferenceRevision = FeedRotationManager.getPreferenceRevision()
            val accountScope = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
            val now = System.currentTimeMillis()

            // A cached pool is valid only for the account and session that created it.
            if (cachedPoolAccountScope != accountScope || cachedPoolSeed != seed) {
                cachedRankedPool = emptyList()
                cachedPoolSeed = 0L
                cachedPoolAtMs = 0L
                cachedPoolPreferenceRevision = -1L
                cachedPoolAccountScope = accountScope
            }

            // Reuse the ranked pool for smooth in-session pagination with zero repeat jumps
            if (safeOffset > 0 && cachedPoolSeed == seed &&
                !FeedSessionPolicy.isPoolStale(cachedPoolAtMs, now, RANKED_POOL_TTL_MS) &&
                safeOffset < cachedRankedPool.size) {
                if (cachedPoolPreferenceRevision != preferenceRevision) {
                    val alreadyServed = cachedRankedPool.take(safeOffset)
                    val remainingPool = cachedRankedPool.drop(safeOffset)
                    val rerankedRemaining = FeedRotationManager.rankAndSpace(
                        context = context,
                        items = remainingPool,
                        itemType = "post",
                        getId = { it.id },
                        getCreatorId = { it.userId },
                        getCreatedAtIso = { it.createdAt },
                        getViewsCount = { it.viewsCount.toLong() },
                        getLikesCount = { it.likesCount.toLong() },
                        seedOverride = seed,
                        getAffinityScore = { post ->
                            (if (post.isFollowing) 2.8 else 0.0) +
                                (if (post.isSubscribed) 2.4 else 0.0) +
                                (if (post.isLiked) 1.6 else 0.0) +
                                (if (post.isReposted) 1.0 else 0.0)
                        },
                        getTopicTags = { FeedPreferenceScoring.extractContentTopics(it.caption) },
                        getCommentsCount = { it.commentsCount.toLong() },
                        getRepostsCount = { it.repostsCount.toLong() },
                        getItemType = { it.postType }
                    )
                    cachedRankedPool = alreadyServed + rerankedRemaining
                    cachedPoolPreferenceRevision = preferenceRevision
                    cachedPoolAtMs = now
                }
                val slice = cachedRankedPool.subList(safeOffset, minOf(safeOffset + safeLimit, cachedRankedPool.size)).toList()
                return@withContext FeedLoadResult(
                    posts = slice,
                    hasMore = (safeOffset + safeLimit) < cachedRankedPool.size || cachedRankedPool.size >= 60,
                    errorMessage = null
                )
            }

            if (safeOffset == 0) {
                val rawPool = coroutineScope {
                    val fetchNewest = maxOf(safeLimit * 4, 60)
                    val newestDef = async {
                        executeGet("$supabaseUrl/rest/v1/user_posts?id=not.in.($PURGED_IDS_FILTER)&select=$FEED_POST_SELECT&order=created_at.desc&limit=$fetchNewest")
                    }
                    val lowViewDef = async {
                        executeGet("$supabaseUrl/rest/v1/user_posts?id=not.in.($PURGED_IDS_FILTER)&select=$FEED_POST_SELECT&order=views_count.asc,created_at.desc&limit=25")
                    }
                    val (nOk, nBody) = newestDef.await()
                    val (lOk, lBody) = lowViewDef.await()
                    if (!nOk && !lOk) return@coroutineScope null

                    val mergedMap = LinkedHashMap<String, JSONObject>()
                    fun addAll(raw: String) {
                        val arr = JSONArray(raw.ifBlank { "[]" })
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val id = obj.optString("id", "").trim()
                            if (id.isNotBlank() && id !in PURGED_POST_IDS && !mergedMap.containsKey(id)) {
                                mergedMap[id] = obj
                            }
                        }
                    }
                    if (nOk) addAll(nBody)
                    if (lOk) addAll(lBody)
                    mergedMap.values.toList()
                }
                if (rawPool == null) {
                    return@withContext FeedLoadResult(emptyList(), hasMore = false, errorMessage = "Couldn't load feed. Check your connection.")
                }

                val mergedArr = JSONArray()
                rawPool.forEach { mergedArr.put(it) }
                val allPosts = hydratePosts(mergedArr, token)
                // Pass the complete candidate pool to the rotation engine. It owns the
                // unseen -> recycled -> cooldown ordering; filtering seen posts here
                // made those buckets unreachable and caused the feed to collapse
                // when the unseen subset was exhausted.
                val ranked = FeedRotationManager.rankAndSpace(
                    context = context,
                    items = allPosts,
                    itemType = "post",
                    getId = { it.id },
                    getCreatorId = { it.userId },
                    getCreatedAtIso = { it.createdAt },
                    getViewsCount = { it.viewsCount.toLong() },
                    getLikesCount = { it.likesCount.toLong() },
                    seedOverride = seed,
                    getAffinityScore = { post ->
                        (if (post.isFollowing) 2.8 else 0.0) +
                            (if (post.isSubscribed) 2.4 else 0.0) +
                            (if (post.isLiked) 1.6 else 0.0) +
                            (if (post.isReposted) 1.0 else 0.0)
                    },
                    getTopicTags = { FeedPreferenceScoring.extractContentTopics(it.caption) },
                    getCommentsCount = { it.commentsCount.toLong() },
                    getRepostsCount = { it.repostsCount.toLong() },
                        getItemType = { it.postType }
                )
                cachedRankedPool = ranked
                cachedPoolSeed = seed
                cachedPoolAtMs = now
                cachedPoolPreferenceRevision = preferenceRevision
                val page = ranked.take(safeLimit)
                return@withContext FeedLoadResult(
                    posts = page,
                    hasMore = ranked.size > safeLimit || rawPool.size >= 60,
                    errorMessage = null
                )
            }

            // Deep pagination beyond initial pool
            val url = "$supabaseUrl/rest/v1/user_posts?id=not.in.($PURGED_IDS_FILTER)&select=$FEED_POST_SELECT&order=created_at.desc&limit=$safeLimit&offset=$safeOffset"
            val (ok, body) = executeGet(url)
            if (!ok) {
                return@withContext FeedLoadResult(emptyList(), hasMore = false, errorMessage = "Couldn't load feed. Check your connection.")
            }

            val jsonArray = JSONArray(body.ifBlank { "[]" })
            // Keep seen posts in the candidate pool so the rotation engine can
            // place them in its cooldown/recycling tiers instead of silently
            // dropping them from pagination.
            val posts = hydratePosts(jsonArray, token)
            val ranked = FeedRotationManager.rankAndSpace(
                context = context,
                items = posts,
                itemType = "post",
                getId = { it.id },
                getCreatorId = { it.userId },
                getCreatedAtIso = { it.createdAt },
                getViewsCount = { it.viewsCount.toLong() },
                getLikesCount = { it.likesCount.toLong() },
                seedOverride = seed,
                getAffinityScore = { post ->
                    (if (post.isFollowing) 2.8 else 0.0) +
                        (if (post.isSubscribed) 2.4 else 0.0) +
                        (if (post.isLiked) 1.6 else 0.0) +
                        (if (post.isReposted) 1.0 else 0.0)
                },
                getTopicTags = { FeedPreferenceScoring.extractContentTopics(it.caption) },
                getCommentsCount = { it.commentsCount.toLong() },
                getRepostsCount = { it.repostsCount.toLong() },
                        getItemType = { it.postType }
            )
            FeedLoadResult(posts = ranked, hasMore = jsonArray.length() >= safeLimit, errorMessage = null)
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching feed posts from Supabase: ${e.message}")
            FeedLoadResult(emptyList(), hasMore = false, errorMessage = "Couldn't load feed. Please try again.")
        }
    }


    // =====================================================================
    // Algorithm feed: server ranking (get_ranked_feed) with local fallback,
    // engagement signals (record_feed_signal) and saves (toggle_save).
    // Every call is tolerant of the backend not being deployed yet: a
    // missing RPC falls back to the existing local ranking / favorites
    // table instead of breaking the feed.
    // =====================================================================

    /** POST an RPC; returns (httpCode, body). Code -1 means network failure. */
    private fun executeRpc(name: String, payload: JSONObject): Pair<Int, String> {
        return try {
            val request = Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/$name")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer ${authToken()}")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                response.code to (response.body?.string() ?: "")
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "RPC $name warning: ${e.message}")
            -1 to ""
        }
    }

    private fun isRpcUnavailable(code: Int, body: String): Boolean =
        code == 404 || code == 400 ||
            body.contains("PGRST202") || body.contains("PGRST204") ||
            body.contains("Could not find the function")

    /**
     * One page for [tab]. Tries the server-ranked feed first; when the RPC
     * is unavailable (not deployed yet, kill switch, or an error) it falls
     * back to the existing local ranking so the feed never breaks. Following
     * fallback filters the local pool to followed creators.
     */
    suspend fun getFeedPage(
        tab: FeedTab,
        limit: Int = 15,
        cursorScore: Double? = null,
        cursorId: String? = null,
        sessionSeed: Long = FeedRotationManager.getSessionSeed(),
        fallbackOffset: Int = 0,
        existingIds: Set<String> = emptySet(),
        recentCreatorIds: List<String> = emptyList()
    ): FeedLoadResult = withContext(Dispatchers.IO) {
        val ranked = getRankedFeedPage(tab, limit, cursorScore, cursorId, sessionSeed, existingIds, recentCreatorIds)
        if (ranked != null) return@withContext ranked
        // Local fallback ranking (existing behaviour).
        if (tab == FeedTab.FOR_YOU) {
            return@withContext getFeedPostsResult(
                limit = limit, offset = fallbackOffset, seedOverride = sessionSeed
            )
        }
        val pool = getFeedPostsResult(limit = 60, offset = 0, seedOverride = sessionSeed)
        val following = pool.posts.filter { it.isFollowing && it.id !in existingIds }
        val page = RankedFeedLogic.spaceCreators(
            items = following.drop(fallbackOffset).take(limit),
            recentCreatorIds = recentCreatorIds,
            isPinned = { it.isPinned },
            creatorId = { it.userId }
        )
        FeedLoadResult(
            posts = page,
            hasMore = following.size > fallbackOffset + page.size,
            errorMessage = if (page.isEmpty() && fallbackOffset == 0) pool.errorMessage else null
        )
    }

    /** Null means "server ranking unavailable, use local fallback". */
    private suspend fun getRankedFeedPage(
        tab: FeedTab,
        limit: Int,
        cursorScore: Double?,
        cursorId: String?,
        sessionSeed: Long,
        existingIds: Set<String>,
        recentCreatorIds: List<String>
    ): FeedLoadResult? {
        val safeLimit = limit.coerceIn(1, 50)
        fun payload(seedAsNumber: Boolean) = JSONObject().apply {
            put("p_tab", tab.rpcValue)
            put("p_limit", safeLimit)
            if (cursorScore != null) put("p_cursor_score", cursorScore) else put("p_cursor_score", JSONObject.NULL)
            if (!cursorId.isNullOrBlank()) put("p_cursor_id", cursorId) else put("p_cursor_id", JSONObject.NULL)
            if (seedAsNumber) put("p_session_seed", sessionSeed) else put("p_session_seed", sessionSeed.toString())
        }
        var (code, body) = executeRpc("get_ranked_feed", payload(seedAsNumber = false))
        if (code !in 200..299 && isRpcUnavailable(code, body)) {
            // Seed column type is backend-defined; retry once as a number.
            val retry = executeRpc("get_ranked_feed", payload(seedAsNumber = true))
            if (retry.first in 200..299) {
                code = retry.first; body = retry.second
            }
        }
        if (code !in 200..299) {
            Log.w("SupabaseFeed", "get_ranked_feed unavailable ($code); local ranking fallback")
            return null
        }
        val rows = try {
            val arr = JSONArray(body.ifBlank { "[]" })
            (0 until arr.length()).mapNotNull { i ->
                val row = arr.optJSONObject(i) ?: return@mapNotNull null
                val postId = row.optString("post_id").ifBlank { row.optString("id") }.trim()
                if (postId.isBlank() || postId in PURGED_POST_IDS) return@mapNotNull null
                val reasons = mutableListOf<String>()
                val reasonsArr = row.optJSONArray("rank_reasons")
                if (reasonsArr != null) {
                    for (r in 0 until reasonsArr.length()) {
                        reasonsArr.optString(r).takeIf { it.isNotBlank() }?.let { reasons.add(it) }
                    }
                } else {
                    row.optString("rank_reasons").takeIf { it.isNotBlank() && it != "null" }
                        ?.split(",")?.forEach { part -> part.trim().takeIf { it.isNotEmpty() }?.let { reasons.add(it) } }
                }
                RankedFeedRow(
                    postId = postId,
                    score = row.optDouble("score", 0.0),
                    rankReasons = reasons,
                    isBoosted = row.optBoolean("is_boosted", false),
                    isPinned = row.optBoolean("is_pinned", false)
                )
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "get_ranked_feed parse warning: ${e.message}")
            return null
        }
        val cursor = RankedFeedLogic.cursorFrom(rows)
        val hasMore = RankedFeedLogic.hasMore(rows, safeLimit)
        val uniqueRows = RankedFeedLogic.dedupeRows(rows, existingIds)
        if (uniqueRows.isEmpty()) {
            return FeedLoadResult(
                posts = emptyList(),
                hasMore = hasMore,
                nextCursorScore = cursor?.score,
                nextCursorId = cursor?.postId,
                usedServerRanking = true
            )
        }
        val idsFilter = uniqueRows.joinToString(",") { it.postId }
        val (ok, postsBody) = executeGet(
            "$supabaseUrl/rest/v1/user_posts?id=in.($idsFilter)&select=$FEED_POST_SELECT"
        )
        if (!ok) return null
        val hydrated = hydratePosts(JSONArray(postsBody.ifBlank { "[]" }), authToken())
            .associateBy { it.id }
        val ordered = uniqueRows.mapNotNull { row ->
            hydrated[row.postId]?.copy(
                isBoosted = row.isBoosted,
                isPinned = row.isPinned,
                rankScore = row.score,
                rankReasons = row.rankReasons
            )
        }
        val spaced = RankedFeedLogic.spaceCreators(
            items = ordered,
            recentCreatorIds = recentCreatorIds,
            isPinned = { it.isPinned },
            creatorId = { it.userId }
        )
        recordFeedImpressionsAsync(spaced.map { it.id }, sessionSeed)
        return FeedLoadResult(
            posts = spaced,
            hasMore = hasMore,
            nextCursorScore = cursor?.score,
            nextCursorId = cursor?.postId,
            usedServerRanking = true
        )
    }

    /**
     * Fire-and-forget engagement signal for the ranking backend. Never
     * blocks or breaks the UI; a missing RPC is simply dropped (local
     * preference scoring still records the same actions on-device).
     */
    /**
     * Record shown IDs so the server demotes this session's head next cold
     * start. Fire-and-forget; anon sessions are rejected server-side.
     */
    fun recordFeedImpressionsAsync(postIds: List<String>, sessionSeed: Long) {
        val ids = postIds.filter { it.isNotBlank() }.distinct().take(100)
        if (ids.isEmpty()) return
        pushScope.launch {
            val payload = JSONObject().apply {
                put("p_post_ids", JSONArray(ids))
                put("p_session_seed", sessionSeed.toString())
            }
            executeRpc("record_feed_impressions", payload)
        }
    }

    fun recordFeedSignalAsync(
        postId: String,
        signal: String,
        watchMs: Long? = null,
        durationMs: Long? = null
    ) {
        if (postId.isBlank() || signal.isBlank()) return
        pushScope.launch { recordFeedSignal(postId, signal, watchMs, durationMs) }
    }

    suspend fun recordFeedSignal(
        postId: String,
        signal: String,
        watchMs: Long? = null,
        durationMs: Long? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (postId.isBlank() || signal.isBlank()) return@withContext false
        // Deployed contract: record_feed_signal(p_post_id uuid, p_signal text,
        // p_watch_seconds numeric, p_duration_seconds numeric). Callers track
        // milliseconds, so convert to seconds here; a non-positive duration
        // is sent as null so the backend keeps the stored duration.
        val payload = JSONObject().apply {
            put("p_post_id", postId)
            put("p_signal", signal)
            if (watchMs != null && watchMs > 0L) {
                put("p_watch_seconds", watchMs / 1000.0)
            } else {
                put("p_watch_seconds", JSONObject.NULL)
            }
            if (durationMs != null && durationMs > 0L) {
                put("p_duration_seconds", durationMs / 1000.0)
            } else {
                put("p_duration_seconds", JSONObject.NULL)
            }
        }
        val (code, _) = executeRpc("record_feed_signal", payload)
        code in 200..299
    }

    /**
     * Toggles a save through `toggle_save`, falling back to the existing
     * favorites table when the RPC is not deployed yet. Returns the new
     * saved state, or null when the save could not be persisted.
     */
    suspend fun toggleSave(postId: String, currentlySaved: Boolean): Boolean? = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext null
        // Deployed contract: toggle_save(p_post_id uuid) -> (saved, saves_count).
        val (code, body) = executeRpc("toggle_save", JSONObject().put("p_post_id", postId))
        if (code in 200..299) {
            val saved = parseToggleSaveResult(body) ?: !currentlySaved
            recordFeedSignalAsync(
                postId,
                if (saved) RankedFeedLogic.SIGNAL_SAVE else RankedFeedLogic.SIGNAL_UNSAVE
            )
            return@withContext saved
        }
        if (!isRpcUnavailable(code, body)) return@withContext null
        val fallbackOk = toggleFavorite(postId, !currentlySaved)
        if (!fallbackOk) return@withContext null
        recordFeedSignalAsync(
            postId,
            if (!currentlySaved) RankedFeedLogic.SIGNAL_SAVE else RankedFeedLogic.SIGNAL_UNSAVE
        )
        !currentlySaved
    }

    private fun parseToggleSaveResult(body: String): Boolean? {
        val clean = body.trim()
        if (clean == "true") return true
        if (clean == "false") return false
        return try {
            val obj = when {
                clean.startsWith("{") -> JSONObject(clean)
                clean.startsWith("[") -> JSONArray(clean).optJSONObject(0)
                else -> null
            } ?: return null
            when {
                obj.has("saved") -> obj.optBoolean("saved")
                obj.has("is_saved") -> obj.optBoolean("is_saved")
                obj.has("isSaved") -> obj.optBoolean("isSaved")
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun hydratePosts(jsonArray: JSONArray, token: String): List<FeedPost> = coroutineScope {
        val posts = mutableListOf<FeedPost>()
        val userIds = mutableSetOf<String>()
        val fetchedPostIds = mutableListOf<String>()
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val uid = obj.optString("user_id", "")
            if (uid.isNotEmpty()) userIds.add(uid)
            val pid = obj.optString("id", "")
            if (pid.isNotEmpty() && pid !in PURGED_POST_IDS) fetchedPostIds.add(pid)
        }

        val myIds = getAllUserIds(token)
        val hasReactionsScope = fetchedPostIds.isNotEmpty() && myIds.isNotEmpty()
        val myIdsFilter = myIds.joinToString(",")
        val postIdsFilter = fetchedPostIds.joinToString(",")
        val idsFilter = userIds.joinToString(",")

        val likesDeferred = async {
            val set = mutableSetOf<String>()
            if (!hasReactionsScope) return@async set
            try {
                val (rOk, rBody) = executeGet("$supabaseUrl/rest/v1/reactions?user_id=in.($myIdsFilter)&content_id=in.($postIdsFilter)&reaction_type=eq.love&select=content_id")
                if (rOk) {
                    val arr = JSONArray(rBody.ifBlank { "[]" })
                    for (r in 0 until arr.length()) {
                        val cid = arr.getJSONObject(r).optString("content_id", "")
                        if (cid.isNotEmpty()) set.add(cid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Reactions hydration warning: ${e.message}")
            }
            set
        }

        val repostsDeferred = async {
            val set = mutableSetOf<String>()
            if (!hasReactionsScope) return@async set
            try {
                val (repOk, repBody) = executeGet("$supabaseUrl/rest/v1/reposts?user_id=in.($myIdsFilter)&post_id=in.($postIdsFilter)&select=post_id")
                if (repOk) {
                    val arr = JSONArray(repBody.ifBlank { "[]" })
                    for (r in 0 until arr.length()) {
                        val pid = arr.getJSONObject(r).optString("post_id", "")
                        if (pid.isNotEmpty()) set.add(pid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Reposts hydration warning: ${e.message}")
            }
            set
        }

        val repostReactionsDeferred = async {
            val set = mutableSetOf<String>()
            if (!hasReactionsScope) return@async set
            try {
                val (rrOk, rrBody) = executeGet("$supabaseUrl/rest/v1/reactions?user_id=in.($myIdsFilter)&content_id=in.($postIdsFilter)&reaction_type=eq.repost&select=content_id")
                if (rrOk) {
                    val arr = JSONArray(rrBody.ifBlank { "[]" })
                    for (r in 0 until arr.length()) {
                        val cid = arr.getJSONObject(r).optString("content_id", "")
                        if (cid.isNotEmpty()) set.add(cid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Repost reaction hydration warning: ${e.message}")
            }
            set
        }

        val profilesDeferred = async {
            val map = mutableMapOf<String, Triple<String, String, String?>>()
            map[currentUserId] = Triple(currentDisplayName, currentUsername, null)
            if (userIds.isEmpty()) return@async map
            try {
                val (pOk, profBody) = executeGet("$supabaseUrl/rest/v1/profiles?or=(user_id.in.($idsFilter),id.in.($idsFilter))&select=id,user_id,username,display_name,avatar_url")
                if (pOk) {
                    val profArr = JSONArray(profBody.ifBlank { "[]" })
                    for (p in 0 until profArr.length()) {
                        val po = profArr.getJSONObject(p)
                        val pid = po.optString("id", "")
                        val puid = po.optString("user_id", "")
                        val pUser = po.optString("username", "")
                        val pName = po.optString("display_name", "")
                        val pAvatar = po.optString("avatar_url", "").ifBlank { null }
                        val info = Triple(pName, pUser, pAvatar)
                        if (pid.isNotEmpty()) map[pid] = info
                        if (puid.isNotEmpty()) map[puid] = info
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Profile lookup warning: ${e.message}")
            }
            map
        }

        val publicProfilesDeferred = async {
            val map = mutableMapOf<String, Triple<String, String, String?>>()
            if (userIds.isEmpty()) return@async map
            try {
                val (pOk, profBody) = executeGet("$supabaseUrl/rest/v1/public_profiles?or=(user_id.in.($idsFilter),id.in.($idsFilter))&select=id,user_id,username,display_name,avatar_url")
                if (pOk) {
                    val profArr = JSONArray(profBody.ifBlank { "[]" })
                    for (p in 0 until profArr.length()) {
                        val po = profArr.getJSONObject(p)
                        val pid = po.optString("id", "")
                        val puid = po.optString("user_id", "")
                        val pUser = po.optString("username", "")
                        val pName = po.optString("display_name", "")
                        val pAvatar = po.optString("avatar_url", "").ifBlank { null }
                        val info = Triple(pName, pUser, pAvatar)
                        if (pid.isNotEmpty()) map[pid] = info
                        if (puid.isNotEmpty()) map[puid] = info
                    }
                }
            } catch (_: Exception) {}
            map
        }

        val verifiedDeferred = async {
            val set = mutableSetOf<String>()
            if (userIds.isEmpty()) return@async set
            try {
                val (vOk, vBody) = executeGet("$supabaseUrl/rest/v1/verification_badges?user_id=in.($idsFilter)&select=user_id")
                if (vOk) {
                    val vArr = JSONArray(vBody.ifBlank { "[]" })
                    for (v in 0 until vArr.length()) {
                        val vuid = vArr.getJSONObject(v).optString("user_id", "")
                        if (vuid.isNotEmpty()) set.add(vuid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Verification lookup warning: ${e.message}")
            }
            set
        }

        val followingDeferred = async {
            val set = mutableSetOf<String>()
            if (userIds.isEmpty() || myIds.isEmpty()) return@async set
            try {
                val (fOk, fBody) = executeGet("$supabaseUrl/rest/v1/follows?follower_id=in.($myIdsFilter)&following_id=in.($idsFilter)&select=following_id")
                if (fOk) {
                    val fArr = JSONArray(fBody.ifBlank { "[]" })
                    for (f in 0 until fArr.length()) {
                        val fuid = fArr.getJSONObject(f).optString("following_id", "")
                        if (fuid.isNotEmpty()) set.add(fuid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Follow lookup warning: ${e.message}")
            }
            set
        }

        val subscribedDeferred = async {
            val set = mutableSetOf<String>()
            if (userIds.isEmpty() || myIds.isEmpty()) return@async set
            try {
                val (sOk, sBody) = executeGet("$supabaseUrl/rest/v1/subscriptions?subscriber_id=in.($myIdsFilter)&subscribed_to_id=in.($idsFilter)&select=subscribed_to_id")
                if (sOk) {
                    val sArr = JSONArray(sBody.ifBlank { "[]" })
                    for (s in 0 until sArr.length()) {
                        val suid = sArr.getJSONObject(s).optString("subscribed_to_id", "")
                        if (suid.isNotEmpty()) set.add(suid)
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Subscription lookup warning: ${e.message}")
            }
            set
        }

        val repostCountsDeferred = async {
            val map = mutableMapOf<String, Int>()
            if (fetchedPostIds.isEmpty()) return@async map
            try {
                val (rcOk, rcBody) = executeGet("$supabaseUrl/rest/v1/reposts?post_id=in.($postIdsFilter)&select=post_id&limit=1000")
                if (rcOk) {
                    val arr = JSONArray(rcBody.ifBlank { "[]" })
                    for (r in 0 until arr.length()) {
                        val pid = arr.getJSONObject(r).optCleanString("post_id", "")
                        if (pid.isNotEmpty()) map[pid] = (map[pid] ?: 0) + 1
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Repost count hydration warning: ${e.message}")
            }
            map
        }

        val savedDeferred = async {
            val mine = mutableSetOf<String>()
            val counts = mutableMapOf<String, Int>()
            if (fetchedPostIds.isNotEmpty()) {
                try {
                    val (sOk, sBody) = executeGet("$supabaseUrl/rest/v1/post_favorites?post_id=in.($postIdsFilter)&select=post_id,user_id&limit=1000")
                    if (sOk) {
                        val arr = JSONArray(sBody.ifBlank { "[]" })
                        for (r in 0 until arr.length()) {
                            val row = arr.optJSONObject(r) ?: continue
                            val pid = row.optString("post_id", "")
                            if (pid.isEmpty()) continue
                            counts[pid] = (counts[pid] ?: 0) + 1
                            if (row.optString("user_id", "") in myIds) mine.add(pid)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Save hydration warning: ${e.message}")
                }
            }
            mine to counts
        }

        val postViewCountsDeferred = async {
            val map = mutableMapOf<String, Int>()
            if (fetchedPostIds.isEmpty()) return@async map
            try {
                val payload = JSONObject().put("p_post_ids", JSONArray(fetchedPostIds.distinct()))
                val request = Request.Builder()
                    .url("$supabaseUrl/rest/v1/rpc/get_posts_view_counts")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val rows = JSONArray(response.body?.string().orEmpty())
                        for (i in 0 until rows.length()) {
                            val row = rows.optJSONObject(i) ?: continue
                            val id = row.optString("post_id", "").trim()
                            if (id.isNotBlank()) map[id] = row.optLong("views_count", 0L)
                                .coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        }
                    } else {
                        Log.w("SupabaseFeed", "get_posts_view_counts failed (${response.code})")
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "Canonical view-count hydration warning: ${e.message}")
            }
            map
        }

        val likedIds = likesDeferred.await()
        val repostedIds = repostsDeferred.await() + repostReactionsDeferred.await()
        val repostCountsMap = repostCountsDeferred.await()
        val (savedIds, saveCountsMap) = savedDeferred.await()
        val postViewCountsMap = postViewCountsDeferred.await()
        val profilesMap = profilesDeferred.await()
        val publicProfilesMap = publicProfilesDeferred.await()
        val verifiedIds = verifiedDeferred.await()
        val followingIds = followingDeferred.await()
        val subscribedIds = subscribedDeferred.await()

        fun resolveFeedMediaUrl(raw: String?): String? {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean.equals("null", true) || clean.equals("undefined", true)) return null
            return when {
                clean.startsWith("http://") || clean.startsWith("https://") -> clean
                clean.startsWith("/") -> "$supabaseUrl$clean"
                clean.contains("/") -> "$supabaseUrl/storage/v1/object/public/$clean"
                else -> null
            }
        }

        fun isVideoMedia(url: String?): Boolean {
            val clean = url?.trim()?.substringBefore("?")?.substringBefore("#")?.lowercase().orEmpty()
            return clean.endsWith(".mp4") || clean.endsWith(".m3u8") || clean.endsWith(".webm") ||
                clean.endsWith(".mov") || clean.endsWith(".m4v") || clean.endsWith(".mkv")
        }

        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.getJSONObject(i)
            val id = item.optCleanString("id")
            if (id in PURGED_POST_IDS) continue
            val userId = item.optCleanString("user_id")
            val caption = item.optCleanString("caption", "")
            val videoUrlRaw = resolveFeedMediaUrl(item.optCleanString("video_url", ""))
            val mediaUrlRaw = resolveFeedMediaUrl(item.optCleanString("media_url", "")) ?: ""
            val audioUrl = resolveFeedMediaUrl(item.optCleanString("audio_url", ""))
            val thumbUrl = resolveFeedMediaUrl(item.optCleanString("thumbnail_url", ""))?.takeUnless { isVideoMedia(it) }
            val postType = item.optCleanString("post_type", "video")
            val likes = item.optInt("likes_count", 0)
            val comments = item.optInt("comments_count", 0)
            val shares = maxOf(item.optInt("shares_count", 0), repostCountsMap[id] ?: 0)
            val views = postViewCountsMap[id] ?: item.optInt("views_count", 0).coerceAtLeast(0)
            val createdAt = item.optCleanString("created_at", "")

            val mediaUrlsList = mutableListOf<String>()
            val urlsArr = item.optJSONArray("media_urls")
            if (urlsArr != null) {
                for (u in 0 until urlsArr.length()) {
                    resolveFeedMediaUrl(urlsArr.optString(u, ""))?.let { mediaUrlsList.add(it) }
                }
            } else if (mediaUrlRaw.isNotBlank() && !isVideoMedia(mediaUrlRaw) && (postType == "image" || postType == "photo")) {
                mediaUrlsList.add(mediaUrlRaw)
            }

            val isSongOrAudio = postType.equals("audio", true) || postType.equals("song", true) || postType.equals("song_clip", true)
            val hasVideoSource = !isSongOrAudio && (
                !videoUrlRaw.isNullOrBlank() ||
                    postType.lowercase() in setOf("video", "reel", "short", "movie", "clip") ||
                    isVideoMedia(mediaUrlRaw) ||
                    mediaUrlsList.any { isVideoMedia(it) }
                )
            val effectivePostType = when {
                isSongOrAudio -> postType
                hasVideoSource -> "video"
                else -> postType
            }
            val resolvedMediaUrl = when {
                hasVideoSource -> videoUrlRaw
                    ?: mediaUrlRaw.takeIf { isVideoMedia(it) }
                    ?: mediaUrlsList.firstOrNull { isVideoMedia(it) }
                    ?: mediaUrlRaw
                else -> mediaUrlRaw
            }
            val finalMediaUrls = if (hasVideoSource) emptyList() else mediaUrlsList.filterNot { isVideoMedia(it) }

            val prof = profilesMap[userId]?.takeIf { it.first.isNotBlank() || it.second.isNotBlank() }
                ?: publicProfilesMap[userId]
                ?: profilesMap[userId]
            val dName = when {
                prof != null && prof.first.isNotBlank() && !prof.first.equals("user", ignoreCase = true) && !prof.first.equals("creator", ignoreCase = true) -> prof.first
                prof != null && prof.second.isNotBlank() && !prof.second.equals("user", ignoreCase = true) && !prof.second.equals("creator", ignoreCase = true) -> prof.second
                userId == currentUserId -> currentDisplayName
                else -> "Creator"
            }
            val uName = when {
                prof != null && prof.second.isNotBlank() && !prof.second.equals("user", ignoreCase = true) && !prof.second.equals("creator", ignoreCase = true) -> prof.second
                userId == currentUserId -> currentUsername
                else -> ""
            }

            posts.add(
                FeedPost(
                    id = id,
                    userId = userId,
                    username = uName,
                    displayName = dName,
                    userAvatar = resolveFeedMediaUrl(prof?.third),
                    isVerified = verifiedIds.contains(userId),
                    caption = caption,
                    soundTitle = "Original Sound",
                    soundArtist = dName,
                    mediaUrl = resolvedMediaUrl,
                    mediaUrls = finalMediaUrls,
                    thumbnailUrl = thumbUrl ?: if (!hasVideoSource && (effectivePostType == "photo" || effectivePostType == "image")) mediaUrlRaw.ifBlank { null } else null,
                    audioUrl = audioUrl,
                    postType = effectivePostType,
                    likesCount = likes.coerceAtLeast(0),
                    commentsCount = comments.coerceAtLeast(0),
                    repostsCount = shares.coerceAtLeast(0),
                    viewsCount = views.coerceAtLeast(0),
                    isLiked = likedIds.contains(id),
                    isReposted = repostedIds.contains(id),
                    isFollowing = followingIds.contains(userId),
                    isSubscribed = subscribedIds.contains(userId),
                    createdAt = createdAt,
                    sharesCount = item.optInt("shares_count", 0).coerceAtLeast(0),
                    savesCount = saveCountsMap[id] ?: 0,
                    isSaved = savedIds.contains(id)
                )
            )
        }
        posts
    }

    suspend fun getComments(postId: String, isSong: Boolean = false): List<PostComment> = withContext(Dispatchers.IO) {
        val comments = mutableListOf<PostComment>()
        try {
            val cols = if (isSong) listOf("song_id", "media_id", "post_id") else listOf("media_id", "post_id")
            var body = "[]"
            var fetched = false
            for (col in cols) {
                val url = "$supabaseUrl/rest/v1/comments?$col=eq.$postId&select=id,$col,user_id,content,created_at&order=created_at.desc&limit=50"
                val (ok, respBody) = executeGet(url)
                if (ok) {
                    body = respBody
                    fetched = true
                    break
                }
            }
            if (!fetched) return@withContext emptyList()

            val jsonArray = JSONArray(body.ifBlank { "[]" })
            val userIds = mutableSetOf<String>()
            for (i in 0 until jsonArray.length()) {
                val uid = jsonArray.getJSONObject(i).optString("user_id", "")
                if (uid.isNotBlank()) userIds.add(uid)
            }

            val profileMap = mutableMapOf<String, Triple<String, String, String?>>()
            val verifiedCommentUsers = mutableSetOf<String>()
            if (userIds.isNotEmpty()) {
                val verifiedFilter = userIds.joinToString(",")
                val (vOk, vBody) = executeGet("$supabaseUrl/rest/v1/verification_badges?user_id=in.($verifiedFilter)&select=user_id")
                if (vOk) {
                    val verifiedRows = JSONArray(vBody.ifBlank { "[]" })
                    for (v in 0 until verifiedRows.length()) {
                        verifiedRows.optJSONObject(v)?.optString("user_id")?.takeIf { it.isNotBlank() }?.let(verifiedCommentUsers::add)
                    }
                }
                val filter = userIds.joinToString(",")
                val (pOk, pBody) = executeGet("$supabaseUrl/rest/v1/profiles?or=(user_id.in.($filter),id.in.($filter))&select=id,user_id,username,display_name,avatar_url")
                if (pOk) {
                    val pArr = JSONArray(pBody.ifBlank { "[]" })
                    for (p in 0 until pArr.length()) {
                        val po = pArr.getJSONObject(p)
                        val info = Triple(
                            po.optString("display_name", ""),
                            po.optString("username", ""),
                            po.optString("avatar_url", "").ifBlank { null }
                        )
                        val pid = po.optString("id", "")
                        val puid = po.optString("user_id", "")
                        if (pid.isNotBlank()) profileMap[pid] = info
                        if (puid.isNotBlank()) profileMap[puid] = info
                    }
                }
            }

            for (i in 0 until jsonArray.length()) {
                val item = jsonArray.getJSONObject(i)
                val id = item.optString("id")
                val text = item.optString("content")
                val userId = item.optString("user_id")
                val createdAt = item.optString("created_at")
                val prof = profileMap[userId]
                val uName = prof?.second?.takeIf { it.isNotBlank() }
                    ?: if (userId.length > 6) "user_${userId.take(6)}" else "member"
                val dName = prof?.first?.takeIf { it.isNotBlank() } ?: uName

                comments.add(
                    PostComment(
                        id = id,
                        postId = postId,
                        userId = userId,
                        username = uName,
                        displayName = dName,
                        userAvatar = prof?.third,
                        isVerified = userId in verifiedCommentUsers,
                        text = text,
                        timeAgo = formatTimeAgo(createdAt),
                        likesCount = 0,
                        isLiked = false,
                        createdAt = createdAt
                    )
                )
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching comments: ${e.message}")
        }

        comments
    }

    suspend fun addComment(
        postId: String,
        commentText: String,
        isSong: Boolean = false,
        ownerId: String? = null
    ): PostComment = withContext(Dispatchers.IO) {
        val newId = UUID.randomUUID().toString()
        val comment = PostComment(
            id = newId,
            postId = postId,
            userId = currentUserId,
            username = currentUsername,
            displayName = currentDisplayName,
            text = commentText,
            timeAgo = "just now",
            likesCount = 0,
            isLiked = false
        )

        try {
            val token = authToken()
            val cols = if (isSong) listOf("song_id", "media_id", "post_id") else listOf("media_id", "post_id")
            val resolvedPid = try {
                SupabaseClient.resolveProfileId(currentUserId, token, context)
            } catch (_: Exception) { null }
            val uidCandidates = listOfNotNull(
                resolvedPid?.takeIf { it.isNotBlank() },
                currentUserId.takeIf { it.isNotBlank() && it != resolvedPid }
            )
            var saved = false
            for (col in cols) {
                for (uid in uidCandidates) {
                    val json = JSONObject().apply {
                        put("user_id", uid)
                        put(col, postId)
                        if (isSong && col != "post_id") {
                            put("post_id", JSONObject.NULL)
                        }
                        put("content", commentText)
                        put("parent_id", JSONObject.NULL)
                    }
                    val res = SupabaseClient.insertRowDetailed(context, "comments", json, token)
                    if (res.data != null) {
                        saved = true
                        break
                    }
                    val errLower = res.errorBody.lowercase()
                    val isMissingCol = errLower.contains("pgrst204") ||
                        errLower.contains("42703") ||
                        errLower.contains("could not find the '$col'")
                    if (isMissingCol) break
                    val isTargetFk = (errLower.contains("23503") || errLower.contains("foreign key")) &&
                        !errLower.contains("comments_user_id_fkey") &&
                        !errLower.contains("user_id")
                    if (isTargetFk) break
                }
                if (saved) break
            }
            if (saved) {
                val actorName = currentDisplayName.takeIf { it.isNotBlank() && it != "User" }
                    ?: currentUsername.takeIf { it.isNotBlank() }
                    ?: "Someone"
                val routePrefix = if (isSong) "song" else "post"
                dispatchSocialPushAsync(
                    postId = postId,
                    explicitOwnerId = ownerId,
                    isSong = isSong,
                    eventType = "comment",
                    title = "$actorName commented on your ${if (isSong) "song" else "post"}",
                    message = commentText.trim().take(140),
                    actionUrl = "/$routePrefix/$postId?openComments=1"
                )
            }
            if (!saved) {
                throw IllegalStateException("Your comment could not be saved. Please try again.")
            }
            recordPostView(postId, if (isSong) "song" else "post", ownerId = ownerId)
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Failed to insert comment into Supabase: ${e.message}")
            throw e
        }

        comment
    }

    suspend fun toggleLike(
        postId: String,
        shouldLike: Boolean,
        isSong: Boolean = false,
        ownerId: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext false
        try {
            val token = authToken()
            val myIds = getAllUserIds(token)
            val myIdsFilter = myIds.joinToString(",")
            val contentType = if (isSong) "song" else "post"
            if (shouldLike) {
                recordPostView(postId, contentType, ownerId = ownerId)
                if (myIds.isNotEmpty()) {
                    val cleanUrl = "$supabaseUrl/rest/v1/reactions?user_id=in.($myIdsFilter)&content_id=eq.$postId&reaction_type=eq.love"
                    val cleanReq = Request.Builder()
                        .url(cleanUrl)
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $token")
                        .delete()
                        .build()
                    try { client.newCall(cleanReq).execute().close() } catch (_: Exception) {}
                }
                val typesToTry = if (isSong) listOf("song", "post") else listOf("post")
                var saved = false
                for (ct in typesToTry) {
                    val uidCandidates = myIds.ifEmpty { listOf(currentUserId) }
                    for (uid in uidCandidates) {
                        val json = JSONObject().apply {
                            put("user_id", uid)
                            put("content_id", postId)
                            put("content_type", ct)
                            put("reaction_type", "love")
                            if (!isSong) put("post_id", postId)
                        }
                        val req = Request.Builder()
                            .url("$supabaseUrl/rest/v1/reactions")
                            .addHeader("apikey", anonKey)
                            .addHeader("Authorization", "Bearer $token")
                            .addHeader("Prefer", "resolution=merge-duplicates")
                            .post(json.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        if (client.newCall(req).execute().use { it.isSuccessful }) {
                            saved = true
                            break
                        }
                    }
                    if (saved) break
                }
                if (!saved) return@withContext false
                val actorName = currentDisplayName.takeIf { it.isNotBlank() && it != "User" }
                    ?: currentUsername.takeIf { it.isNotBlank() }
                    ?: "Someone"
                val routePrefix = if (isSong) "song" else "post"
                dispatchSocialPushAsync(
                    postId = postId,
                    explicitOwnerId = ownerId,
                    isSong = isSong,
                    eventType = "like",
                    title = "$actorName liked your ${if (isSong) "song" else "post"}",
                    message = "Tap to view",
                    actionUrl = "/$routePrefix/$postId"
                )
                true
            } else {
                val filter = if (myIds.isNotEmpty()) "user_id=in.($myIdsFilter)" else "user_id=eq.$currentUserId"
                val url = "$supabaseUrl/rest/v1/reactions?$filter&content_id=eq.$postId&reaction_type=eq.love"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                client.newCall(request).execute().use { it.isSuccessful }
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing reaction: ${e.message}")
            false
        }
    }

    suspend fun toggleRepost(
        postId: String,
        shouldRepost: Boolean,
        isSong: Boolean = false,
        ownerId: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext false
        try {
            val token = authToken()
            val myIds = getAllUserIds(token)
            val myIdsFilter = myIds.joinToString(",")
            val col = if (isSong) "song_id" else "post_id"
            if (shouldRepost) {
                var saved = false
                val uidCandidates = myIds.ifEmpty { listOf(currentUserId) }
                for (uid in uidCandidates) {
                    val json = JSONObject().apply {
                        put("user_id", uid)
                        put(col, postId)
                    }
                    val req = Request.Builder()
                        .url("$supabaseUrl/rest/v1/reposts")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $token")
                        .post(json.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    if (client.newCall(req).execute().use { it.isSuccessful }) {
                        saved = true
                        break
                    }
                }
                if (!saved && isSong) {
                    // Legacy-schema fallback: persist song reposts as reactions.
                    for (uid in uidCandidates) {
                        val rJson = JSONObject().apply {
                            put("user_id", uid)
                            put("content_id", postId)
                            put("content_type", "song")
                            put("reaction_type", "repost")
                        }
                        val req = Request.Builder()
                            .url("$supabaseUrl/rest/v1/reactions")
                            .addHeader("apikey", anonKey)
                            .addHeader("Authorization", "Bearer $token")
                            .addHeader("Prefer", "resolution=merge-duplicates")
                            .post(rJson.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        if (client.newCall(req).execute().use { it.isSuccessful }) {
                            saved = true
                            break
                        }
                    }
                }
                if (!saved) return@withContext false
                val actorName = currentDisplayName.takeIf { it.isNotBlank() && it != "User" }
                    ?: currentUsername.takeIf { it.isNotBlank() }
                    ?: "Someone"
                val routePrefix = if (isSong) "song" else "post"
                dispatchSocialPushAsync(
                    postId = postId,
                    explicitOwnerId = ownerId,
                    isSong = isSong,
                    eventType = "repost",
                    title = "$actorName reposted your ${if (isSong) "song" else "post"}",
                    message = "Shared with their followers",
                    actionUrl = "/$routePrefix/$postId"
                )
                true
            } else {
                val filter = if (myIds.isNotEmpty()) "user_id=in.($myIdsFilter)" else "user_id=eq.$currentUserId"
                val url = "$supabaseUrl/rest/v1/reposts?$filter&$col=eq.$postId"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                val repostDeleted = client.newCall(request).execute().use { it.isSuccessful }
                if (!repostDeleted) return@withContext false
                if (isSong) {
                    val rUrl = "$supabaseUrl/rest/v1/reactions?$filter&content_id=eq.$postId&reaction_type=eq.repost"
                    val rReq = Request.Builder()
                        .url(rUrl)
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $token")
                        .delete()
                        .build()
                    client.newCall(rReq).execute().use { it.isSuccessful }
                } else true
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing repost: ${e.message}")
            false
        }
    }

    suspend fun toggleFollow(targetUserId: String, currentlyFollowing: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (targetUserId.isBlank() || targetUserId == currentUserId) return@withContext currentlyFollowing
        try {
            val token = authToken()
            val myIds = getAllUserIds(token)
            val myIdsFilter = myIds.joinToString(",")
            if (currentlyFollowing) {
                val filter = if (myIds.isNotEmpty()) "follower_id=in.($myIdsFilter)" else "follower_id=eq.$currentUserId"
                val req = Request.Builder()
                    .url("$supabaseUrl/rest/v1/follows?$filter&following_id=eq.$targetUserId")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                val ok = client.newCall(req).execute().use { it.isSuccessful }
                if (ok) false else currentlyFollowing
            } else {
                val json = JSONObject().apply {
                    put("follower_id", currentUserId)
                    put("following_id", targetUserId)
                }
                val res = SupabaseClient.insertRow("follows", json, token)
                if (res != null) {
                    dispatchFollowPushAsync(targetUserId)
                    return@withContext true
                }
                val resolvedPid = myIds.firstOrNull { it != currentUserId }
                if (!resolvedPid.isNullOrBlank()) {
                    json.put("follower_id", resolvedPid)
                    if (SupabaseClient.insertRow("follows", json, token) != null) {
                        dispatchFollowPushAsync(targetUserId)
                        return@withContext true
                    }
                }
                currentlyFollowing
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error toggling follow: ${e.message}")
            currentlyFollowing
        }
    }

    private fun dispatchFollowPushAsync(targetUserId: String) {
        if (targetUserId.isBlank() || targetUserId == currentUserId) return
        val actorName = currentDisplayName.takeIf { it.isNotBlank() && it != "User" }
            ?: currentUsername.takeIf { it.isNotBlank() }
            ?: "Someone"
        dispatchSocialPushAsync(
            postId = targetUserId,
            explicitOwnerId = targetUserId,
            isSong = false,
            eventType = "follow",
            title = "$actorName started following you",
            message = "Tap to view their profile",
            actionUrl = "/user/$currentUserId?actor=$currentUserId"
        )
    }

    private fun dispatchSocialPushAsync(
        postId: String,
        explicitOwnerId: String?,
        isSong: Boolean,
        eventType: String,
        title: String,
        message: String,
        actionUrl: String
    ) {
        pushScope.launch {
            try {
                val token = authToken()
                val myIds = getAllUserIds(token).toSet()
                var targetOwner = explicitOwnerId?.trim().orEmpty()
                if (targetOwner.isBlank()) {
                    val table = if (isSong) "posted_songs" else "user_posts"
                    val (ok, body) = executeGet("$supabaseUrl/rest/v1/$table?id=eq.$postId&select=user_id&limit=1")
                    if (ok) {
                        targetOwner = JSONArray(body.ifBlank { "[]" }).optJSONObject(0)?.optCleanString("user_id", "").orEmpty()
                    }
                }
                if (targetOwner.isBlank() || targetOwner == currentUserId || targetOwner in myIds) return@launch

                val payload = JSONObject().apply {
                    put("title", title)
                    put("message", message.ifBlank { "Tap to view" })
                    put("targetType", "specific")
                    put("targetUserIds", JSONArray().put(targetOwner))
                    put("actionUrl", actionUrl)
                    put("eventType", eventType)
                    put("eventId", postId)
                    put("dedupe_key", "$eventType:$currentUserId:$postId:${System.currentTimeMillis() / 10000L}")
                    put("dispatchFcm", true)
                }.toString()

                val req = Request.Builder()
                    .url("$supabaseUrl/functions/v1/send-notification")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val err = resp.body?.string()?.take(200).orEmpty()
                        Log.w("SupabaseFeed", "social push ($eventType) HTTP ${resp.code}: $err")
                    }
                }
            } catch (e: Exception) {
                Log.w("SupabaseFeed", "social push ($eventType) error: ${e.message}")
            }
        }
    }

    suspend fun toggleSubscribe(targetUserId: String, currentlySubscribed: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (targetUserId.isBlank() || targetUserId == currentUserId) return@withContext currentlySubscribed
        try {
            val token = authToken()
            val myIds = getAllUserIds(token)
            val myIdsFilter = myIds.joinToString(",")
            if (currentlySubscribed) {
                val filter = if (myIds.isNotEmpty()) "subscriber_id=in.($myIdsFilter)" else "subscriber_id=eq.$currentUserId"
                val req = Request.Builder()
                    .url("$supabaseUrl/rest/v1/subscriptions?$filter&subscribed_to_id=eq.$targetUserId")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                val ok = client.newCall(req).execute().use { it.isSuccessful }
                if (ok) false else currentlySubscribed
            } else {
                val json = JSONObject().apply {
                    put("subscriber_id", currentUserId)
                    put("subscribed_to_id", targetUserId)
                }
                val res = SupabaseClient.insertRow("subscriptions", json, token)
                if (res != null) return@withContext true
                val resolvedPid = myIds.firstOrNull { it != currentUserId }
                if (!resolvedPid.isNullOrBlank()) {
                    json.put("subscriber_id", resolvedPid)
                    if (SupabaseClient.insertRow("subscriptions", json, token) != null) return@withContext true
                }
                currentlySubscribed
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error toggling subscribe: ${e.message}")
            currentlySubscribed
        }
    }

    suspend fun getRecentPostsByCreator(creatorId: String, currentPostId: String): List<CreatorRecentPost> = withContext(Dispatchers.IO) {
        val list = mutableListOf<CreatorRecentPost>()
        try {
            val token = authToken()
            val url = "$supabaseUrl/rest/v1/user_posts?user_id=eq.$creatorId&id=neq.$currentPostId&select=id,user_id,media_url,thumbnail_url,post_type,likes_count,created_at&order=created_at.desc&limit=30"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .build()

            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: "[]"
                    val jsonArray = JSONArray(body)
                    for (i in 0 until jsonArray.length()) {
                        val item = jsonArray.getJSONObject(i)
                        val mUrl = item.optString("media_url")
                        val tUrl = item.optString("thumbnail_url", "").ifBlank { mUrl }
                        list.add(
                            CreatorRecentPost(
                                id = item.optString("id"),
                                userId = item.optString("user_id"),
                                mediaUrl = mUrl,
                                thumbnailUrl = tUrl,
                                postType = item.optString("post_type", "video"),
                                likesCount = item.optInt("likes_count", 0),
                                createdAt = item.optString("created_at")
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching creator recent posts: ${e.message}")
        }

        list
    }

    private fun formatTimeAgo(timestamp: String?): String {
        if (timestamp.isNullOrBlank()) return "just now"
        return try {
            val instant = java.time.OffsetDateTime.parse(timestamp).toInstant()
            val diffSec = java.time.Duration.between(instant, java.time.Instant.now()).seconds.coerceAtLeast(0)
            when {
                diffSec < 60 -> "just now"
                diffSec < 3600 -> "${diffSec / 60}m"
                diffSec < 86400 -> "${diffSec / 3600}h"
                diffSec < 604800 -> "${diffSec / 86400}d"
                else -> "${diffSec / 604800}w"
            }
        } catch (_: Exception) {
            "recently"
        }
    }

    suspend fun getStories(): List<Story> = withContext(Dispatchers.IO) {
        emptyList<Story>()
    }

    suspend fun getPublishedSongs(): List<PublishedSong> = withContext(Dispatchers.IO) {
        val songs = mutableListOf<PublishedSong>()
        try {
            val token = authToken()
            val url = "$supabaseUrl/rest/v1/posted_songs?select=id,title,artist_name,handle,is_verified,genre,cover_url,created_at&is_active=eq.true&order=created_at.desc&limit=25"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: "[]"
                    val arr = JSONArray(body)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        songs.add(
                            PublishedSong(
                                id = o.optString("id"),
                                title = o.optString("title", "Untitled Track"),
                                artist = o.optCleanString("artist_name").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) } ?: "Artist",
                                handle = o.optCleanString("handle").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) } ?: "",
                                isVerified = o.optBoolean("is_verified", false),
                                style = o.optCleanString("genre", "Original"),
                                coverUrl = o.optCleanString("cover_url", ""),
                                createdAt = o.optCleanString("created_at", "")
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Notice: No published songs available: ${e.message}")
        }
        songs
    }

    suspend fun reportPost(postId: String, reason: String = "inappropriate"): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val json = JSONObject().apply {
                put("reporter_id", currentUserId)
                put("content_id", postId)
                put("content_type", "post")
                put("reason", reason)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/reports")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .post(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error reporting post: ${e.message}")
            false
        }
    }

    suspend fun blockUser(blockedUserId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (blockedUserId.isBlank() || blockedUserId == currentUserId) return@withContext false
            val token = authToken()
            val json = JSONObject().apply {
                put("blocker_id", currentUserId)
                put("blocked_id", blockedUserId)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/user_blocks")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Prefer", "resolution=merge-duplicates")
                .post(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error blocking user: ${e.message}")
            false
        }
    }

    suspend fun toggleFavorite(postId: String, shouldFavorite: Boolean, contentType: String = "post"): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            if (shouldFavorite) {
                val json = JSONObject().apply {
                    put("user_id", currentUserId)
                    put("post_id", postId)
                    put("content_type", contentType)
                }
                val res = SupabaseClient.insertRow("post_favorites", json, token)
                if (res != null) return@withContext true
                val resolvedPid = SupabaseClient.resolveProfileId(currentUserId, token)
                if (!resolvedPid.isNullOrBlank() && resolvedPid != currentUserId) {
                    json.put("user_id", resolvedPid)
                    return@withContext SupabaseClient.insertRow("post_favorites", json, token) != null
                }
                false
            } else {
                val url = "$supabaseUrl/rest/v1/post_favorites?user_id=eq.$currentUserId&post_id=eq.$postId"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error toggling favorite: ${e.message}")
            false
        }
    }

    suspend fun setContentInterest(postId: String, interest: String = "not_interested", contentType: String = "post"): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val json = JSONObject().apply {
                put("user_id", currentUserId)
                put("content_id", postId)
                put("content_type", contentType)
                put("interest", interest)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/user_content_interest")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Prefer", "resolution=merge-duplicates")
                .post(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error setting content interest: ${e.message}")
            false
        }
    }

    suspend fun toggleDownloadsLocked(postId: String, locked: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val body = JSONObject().apply { put("downloads_locked", locked) }.toString()
                .toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/user_posts?id=eq.$postId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .patch(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun toggleCommentsDisabled(postId: String, disabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val body = JSONObject().apply { put("comments_disabled", disabled) }.toString()
                .toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/user_posts?id=eq.$postId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .patch(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun deletePost(postId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val req = Request.Builder()
                .url("$supabaseUrl/rest/v1/user_posts?id=eq.$postId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .delete()
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    fun isCurrentUser(userId: String): Boolean = userId == currentUserId

    private fun getFallbackPosts(): List<FeedPost> {
        return emptyList()
    }

    private fun getFallbackComments(postId: String): List<PostComment> {
        return emptyList()
    }

    private fun getFallbackRecentPosts(creatorId: String): List<CreatorRecentPost> {
        return emptyList()
    }

    private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
        if (isNull(key)) return fallback
        val v = optString(key, fallback).trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true) || v.equals("undefined", ignoreCase = true)) fallback else v
    }
}
