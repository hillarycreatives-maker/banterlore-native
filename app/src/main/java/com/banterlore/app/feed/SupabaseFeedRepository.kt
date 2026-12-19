package com.banterlore.app.feed

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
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

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val supabaseUrl = "https://yjninmwqalgwkqbqythw.supabase.co"
    private val anonKey = "sb_publishable_fvf23WHW_VpbwurHfsKqiw_SqZk0Qjz"

    private fun authToken(): String {
        SupabaseClient.init(context)
        return SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: anonKey
    }

    // Current user device identity
    private val currentUserId: String by lazy {
        SupabaseClient.init(context)
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        var id = SupabaseClient.currentUserId ?: prefs.getString("user_id", null)
        if (id.isNullOrEmpty()) {
            val fallbackPrefs = context.getSharedPreferences("banterlore_native_prefs", Context.MODE_PRIVATE)
            id = fallbackPrefs.getString("user_id", null)
        }
        if (id.isNullOrEmpty()) {
            id = UUID.randomUUID().toString()
            context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                .edit().putString("user_id", id).apply()
        }
        id
    }

    private val currentDisplayName: String by lazy {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        var name = prefs.getString("display_name", null)
        if (name.isNullOrBlank() || name.equals("user", ignoreCase = true)) {
            name = SupabaseClient.currentUserName
        }
        if (name.isNullOrBlank() || name.equals("user", ignoreCase = true) || name.equals("creator", ignoreCase = true)) {
            val un = prefs.getString("username", null) ?: SupabaseClient.currentUserHandle
            name = if (!un.isNullOrBlank() && !un.equals("user", ignoreCase = true) && !un.equals("creator", ignoreCase = true)) un else "Loading..."
        }
        name
    }

    private val currentUsername: String by lazy {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        var un = prefs.getString("username", null)
        if (un.isNullOrBlank() || un.equals("user", ignoreCase = true) || un.equals("creator", ignoreCase = true)) {
            un = SupabaseClient.currentUserHandle
        }
        if (un.isNullOrBlank() || un.equals("user", ignoreCase = true) || un.equals("creator", ignoreCase = true)) {
            un = ""
        }
        un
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

    suspend fun recordPostView(postId: String, postType: String = "post") = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext
        try {
            val token = authToken()
            val viewerId = currentUserId.takeIf { it.isNotBlank() }
            val rpcJson = JSONObject().apply {
                put("p_post_id", postId)
                put("p_viewer_id", viewerId ?: JSONObject.NULL)
                put("p_device_id", viewerId ?: "native_android")
                put("p_post_type", postType)
            }
            val rpcReq = Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/record_post_view")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .post(rpcJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val rpcOk = client.newCall(rpcReq).execute().use { it.isSuccessful }
            if (!rpcOk) {
                val fallbackJson = JSONObject().apply {
                    put("post_id", postId)
                    put("viewer_id", viewerId ?: JSONObject.NULL)
                    put("device_id", viewerId ?: "native_android")
                    put("post_type", postType)
                }
                val fbReq = Request.Builder()
                    .url("$supabaseUrl/rest/v1/post_views")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Prefer", "resolution=ignore-duplicates")
                    .post(fallbackJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(fbReq).execute().close()
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "recordPostView warning: ${e.message}")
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

    suspend fun getFeedPostsResult(limit: Int = 20, offset: Int = 0): FeedLoadResult = withContext(Dispatchers.IO) {
        val posts = mutableListOf<FeedPost>()
        val purgedPostIds = setOf(
            "bd3f9065-9e4d-45cb-8cf7-e17c270c53f3",
            "10c1a749-b7ee-4284-9a02-67812e0818df",
            "20d23c9d-f03a-4b5c-8561-8cfcaf6c162b",
            "dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6",
            "a60872e4-2a74-4792-be0d-d06bbee574d3"
        )
        try {
            val token = authToken()
            val url = "$supabaseUrl/rest/v1/user_posts?id=not.in.(bd3f9065-9e4d-45cb-8cf7-e17c270c53f3,10c1a749-b7ee-4284-9a02-67812e0818df,20d23c9d-f03a-4b5c-8561-8cfcaf6c162b,dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6,a60872e4-2a74-4792-be0d-d06bbee574d3)&select=id,user_id,caption,media_url,media_urls,thumbnail_url,post_type,created_at,likes_count,comments_count,views_count,audio_url&order=created_at.desc&limit=$limit&offset=$offset"
            val (ok, body) = executeGet(url)
            if (!ok) {
                return@withContext FeedLoadResult(emptyList(), hasMore = false, errorMessage = "Couldn't load feed. Check your connection.")
            }

            val jsonArray = JSONArray(body.ifBlank { "[]" })
            val userIds = mutableSetOf<String>()
            val fetchedPostIds = mutableListOf<String>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val uid = obj.optString("user_id", "")
                if (uid.isNotEmpty()) userIds.add(uid)
                val pid = obj.optString("id", "")
                if (pid.isNotEmpty() && pid !in purgedPostIds) fetchedPostIds.add(pid)
            }

            val myIds = getAllUserIds(token)
            val likedIds = mutableSetOf<String>()
            val repostedIds = mutableSetOf<String>()
            if (fetchedPostIds.isNotEmpty() && myIds.isNotEmpty()) {
                val myIdsFilter = myIds.joinToString(",")
                val postIdsFilter = fetchedPostIds.joinToString(",")
                try {
                    val (rOk, rBody) = executeGet("$supabaseUrl/rest/v1/reactions?user_id=in.($myIdsFilter)&content_id=in.($postIdsFilter)&reaction_type=eq.love&select=content_id")
                    if (rOk) {
                        val arr = JSONArray(rBody.ifBlank { "[]" })
                        for (r in 0 until arr.length()) {
                            val cid = arr.getJSONObject(r).optString("content_id", "")
                            if (cid.isNotEmpty()) likedIds.add(cid)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Reactions hydration warning: ${e.message}")
                }
                try {
                    val (repOk, repBody) = executeGet("$supabaseUrl/rest/v1/reposts?user_id=in.($myIdsFilter)&post_id=in.($postIdsFilter)&select=post_id")
                    if (repOk) {
                        val arr = JSONArray(repBody.ifBlank { "[]" })
                        for (r in 0 until arr.length()) {
                            val pid = arr.getJSONObject(r).optString("post_id", "")
                            if (pid.isNotEmpty()) repostedIds.add(pid)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Reposts hydration warning: ${e.message}")
                }
                try {
                    val (rrOk, rrBody) = executeGet("$supabaseUrl/rest/v1/reactions?user_id=in.($myIdsFilter)&content_id=in.($postIdsFilter)&reaction_type=eq.repost&select=content_id")
                    if (rrOk) {
                        val arr = JSONArray(rrBody.ifBlank { "[]" })
                        for (r in 0 until arr.length()) {
                            val cid = arr.getJSONObject(r).optString("content_id", "")
                            if (cid.isNotEmpty()) repostedIds.add(cid)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Repost reaction hydration warning: ${e.message}")
                }
            }

            val profilesMap = mutableMapOf<String, Triple<String, String, String?>>()
            val verifiedIds = mutableSetOf<String>()
            profilesMap[currentUserId] = Triple(currentDisplayName, currentUsername, null)

            if (userIds.isNotEmpty()) {
                val idsFilter = userIds.joinToString(",")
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
                            if (pid.isNotEmpty()) profilesMap[pid] = info
                            if (puid.isNotEmpty()) profilesMap[puid] = info
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Profile lookup warning: ${e.message}")
                }
                try {
                    val (vOk, vBody) = executeGet("$supabaseUrl/rest/v1/verification_badges?user_id=in.($idsFilter)&select=user_id")
                    if (vOk) {
                        val vArr = JSONArray(vBody.ifBlank { "[]" })
                        for (v in 0 until vArr.length()) {
                            val vuid = vArr.getJSONObject(v).optString("user_id", "")
                            if (vuid.isNotEmpty()) verifiedIds.add(vuid)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("SupabaseFeed", "Verification lookup warning: ${e.message}")
                }
            }

            for (i in 0 until jsonArray.length()) {
                val item = jsonArray.getJSONObject(i)
                val id = item.optString("id")
                if (id in purgedPostIds) continue
                val userId = item.optString("user_id")
                val caption = item.optString("caption", "")
                val mediaUrl = item.optString("media_url", "")
                val audioUrl = item.optString("audio_url", "").ifBlank { null }
                val thumbUrl = item.optString("thumbnail_url", "").ifBlank { null }
                val postType = item.optString("post_type", "video")
                val likes = item.optInt("likes_count", 0)
                val comments = item.optInt("comments_count", 0)
                val reposts = item.optInt("reposts_count", 0)
                val views = item.optInt("views_count", 0)
                val createdAt = item.optString("created_at", "")

                val mediaUrlsList = mutableListOf<String>()
                val urlsArr = item.optJSONArray("media_urls")
                if (urlsArr != null) {
                    for (u in 0 until urlsArr.length()) {
                        val uStr = urlsArr.optString(u, "")
                        if (uStr.isNotBlank()) mediaUrlsList.add(uStr)
                    }
                } else if (mediaUrl.isNotBlank() && (postType == "image" || postType == "photo")) {
                    mediaUrlsList.add(mediaUrl)
                }

                val prof = profilesMap[userId]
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
                        userAvatar = prof?.third,
                        isVerified = verifiedIds.contains(userId),
                        caption = caption,
                        soundTitle = "Original Sound",
                        soundArtist = dName,
                        mediaUrl = mediaUrl,
                        mediaUrls = mediaUrlsList,
                        thumbnailUrl = thumbUrl ?: if (postType == "photo" || postType == "image") mediaUrl else null,
                        audioUrl = audioUrl,
                        postType = postType,
                        likesCount = likes.coerceAtLeast(0),
                        commentsCount = comments.coerceAtLeast(0),
                        repostsCount = reposts.coerceAtLeast(0),
                        viewsCount = views.coerceAtLeast(0),
                        isLiked = likedIds.contains(id),
                        isReposted = repostedIds.contains(id),
                        createdAt = createdAt
                    )
                )
            }
            FeedLoadResult(posts = posts, hasMore = jsonArray.length() >= limit, errorMessage = null)
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching feed posts from Supabase: ${e.message}")
            FeedLoadResult(emptyList(), hasMore = false, errorMessage = "Couldn't load feed. Please try again.")
        }
    }

    suspend fun getComments(postId: String): List<PostComment> = withContext(Dispatchers.IO) {
        val comments = mutableListOf<PostComment>()
        try {
            val url = "$supabaseUrl/rest/v1/comments?media_id=eq.$postId&select=id,media_id,user_id,content,created_at&order=created_at.desc&limit=50"
            val (ok, body) = executeGet(url)
            if (!ok) return@withContext emptyList()

            val jsonArray = JSONArray(body.ifBlank { "[]" })
            val userIds = mutableSetOf<String>()
            for (i in 0 until jsonArray.length()) {
                val uid = jsonArray.getJSONObject(i).optString("user_id", "")
                if (uid.isNotBlank()) userIds.add(uid)
            }

            val profileMap = mutableMapOf<String, Triple<String, String, String?>>()
            if (userIds.isNotEmpty()) {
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

    suspend fun addComment(postId: String, commentText: String): PostComment = withContext(Dispatchers.IO) {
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
            val json = JSONObject().apply {
                put("user_id", currentUserId)
                put("media_id", postId)
                put("content", commentText)
                put("parent_id", JSONObject.NULL)
            }
            val res = SupabaseClient.insertRow("comments", json, token)
            if (res == null) {
                val resolvedPid = SupabaseClient.resolveProfileId(currentUserId, token)
                if (!resolvedPid.isNullOrBlank() && resolvedPid != currentUserId) {
                    json.put("user_id", resolvedPid)
                    SupabaseClient.insertRow("comments", json, token)
                }
            }
            recordPostView(postId, "post")
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Failed to insert comment into Supabase: ${e.message}")
        }

        comment
    }

    suspend fun toggleLike(postId: String, shouldLike: Boolean) = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            val myIds = getAllUserIds(token)
            val myIdsFilter = myIds.joinToString(",")
            if (shouldLike) {
                recordPostView(postId, "post")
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
                val json = JSONObject().apply {
                    put("user_id", currentUserId)
                    put("content_id", postId)
                    put("content_type", "post")
                    put("reaction_type", "love")
                }
                val body = json.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$supabaseUrl/rest/v1/reactions")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Prefer", "resolution=merge-duplicates")
                    .post(body)
                    .build()
                val ok = client.newCall(request).execute().use { it.isSuccessful }
                if (!ok) {
                    val resolvedPid = myIds.firstOrNull { it != currentUserId }
                    if (!resolvedPid.isNullOrBlank()) {
                        json.put("user_id", resolvedPid)
                        val retryReq = Request.Builder()
                            .url("$supabaseUrl/rest/v1/reactions")
                            .addHeader("apikey", anonKey)
                            .addHeader("Authorization", "Bearer $token")
                            .addHeader("Prefer", "resolution=merge-duplicates")
                            .post(json.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        client.newCall(retryReq).execute().close()
                    }
                }
            } else {
                val filter = if (myIds.isNotEmpty()) "user_id=in.($myIdsFilter)" else "user_id=eq.$currentUserId"
                val url = "$supabaseUrl/rest/v1/reactions?$filter&content_id=eq.$postId&reaction_type=eq.love"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                client.newCall(request).execute().close()
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing reaction: ${e.message}")
        }
    }

    suspend fun toggleRepost(postId: String, shouldRepost: Boolean) = withContext(Dispatchers.IO) {
        try {
            val token = authToken()
            if (shouldRepost) {
                val json = JSONObject().apply {
                    put("user_id", currentUserId)
                    put("post_id", postId)
                }
                val body = json.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$supabaseUrl/rest/v1/reposts")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .post(body)
                    .build()
                client.newCall(request).execute().close()
            } else {
                val url = "$supabaseUrl/rest/v1/reposts?user_id=eq.$currentUserId&post_id=eq.$postId"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .delete()
                    .build()
                client.newCall(request).execute().close()
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing repost: ${e.message}")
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
            val url = "$supabaseUrl/rest/v1/posted_songs?select=id,title,artist_name,handle,is_verified,genre,cover_url,created_at&is_active=eq.true&audio_url=not.is.null&order=created_at.desc&limit=25"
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
                                artist = o.optString("artist_name").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) } ?: "Loading...",
                                handle = o.optString("handle").takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) } ?: "",
                                isVerified = o.optBoolean("is_verified", false),
                                style = o.optString("genre", "Original"),
                                coverUrl = o.optString("cover_url", ""),
                                createdAt = o.optString("created_at", "")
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
}
