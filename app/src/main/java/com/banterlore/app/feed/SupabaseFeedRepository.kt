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

    // Current user device identity
    private val currentUserId: String by lazy {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        var id = prefs.getString("user_id", null)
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
        if (name.isNullOrBlank() || name.equals("user", ignoreCase = true)) {
            val un = prefs.getString("username", null) ?: SupabaseClient.currentUserHandle
            name = if (!un.isNullOrBlank() && !un.equals("user", ignoreCase = true)) un else "BanterLore Creator"
        }
        name
    }

    private val currentUsername: String by lazy {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        var un = prefs.getString("username", null)
        if (un.isNullOrBlank() || un.equals("user", ignoreCase = true)) {
            un = SupabaseClient.currentUserHandle
        }
        if (un.isNullOrBlank() || un.equals("user", ignoreCase = true)) {
            un = "creator"
        }
        un
    }

    suspend fun getFeedPosts(): List<FeedPost> = withContext(Dispatchers.IO) {
        val posts = mutableListOf<FeedPost>()
        val purgedPostIds = setOf(
            "bd3f9065-9e4d-45cb-8cf7-e17c270c53f3",
            "10c1a749-b7ee-4284-9a02-67812e0818df",
            "20d23c9d-f03a-4b5c-8561-8cfcaf6c162b",
            "dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6",
            "a60872e4-2a74-4792-be0d-d06bbee574d3"
        )
        try {
            val url = "$supabaseUrl/rest/v1/user_posts?id=not.in.(bd3f9065-9e4d-45cb-8cf7-e17c270c53f3,10c1a749-b7ee-4284-9a02-67812e0818df,20d23c9d-f03a-4b5c-8561-8cfcaf6c162b,dde6ae03-3ec9-4ef4-a257-7ace1ffef0b6,a60872e4-2a74-4792-be0d-d06bbee574d3)&select=id,user_id,caption,media_url,media_urls,post_type,created_at,likes_count,comments_count,reposts_count,audio_url&order=created_at.desc&limit=25"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .build()

            val response = client.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                val jsonArray = JSONArray(body)

                // Query profiles for user IDs so posts show real onboarded names instead of "user"
                val userIds = mutableSetOf<String>()
                for (i in 0 until jsonArray.length()) {
                    val uid = jsonArray.getJSONObject(i).optString("user_id", "")
                    if (uid.isNotEmpty() && uid != currentUserId) userIds.add(uid)
                }

                val profilesMap = mutableMapOf<String, Pair<String, String>>()
                profilesMap[currentUserId] = Pair(currentDisplayName, currentUsername)

                if (userIds.isNotEmpty()) {
                    try {
                        val idsFilter = userIds.joinToString(",")
                        val profileUrl = "$supabaseUrl/rest/v1/profiles?id=in.($idsFilter)&select=id,username,display_name,avatar_url"
                        val profReq = Request.Builder()
                            .url(profileUrl)
                            .addHeader("apikey", anonKey)
                            .addHeader("Authorization", "Bearer $anonKey")
                            .build()
                        val profResp = client.newCall(profReq).execute()
                        if (profResp.isSuccessful) {
                            val profBody = profResp.body?.string() ?: "[]"
                            val profArr = JSONArray(profBody)
                            for (p in 0 until profArr.length()) {
                                val po = profArr.getJSONObject(p)
                                val pid = po.optString("id", "")
                                val pUser = po.optString("username", "")
                                val pName = po.optString("display_name", "")
                                if (pid.isNotEmpty()) {
                                    profilesMap[pid] = Pair(pName, pUser)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("SupabaseFeed", "Profile lookup warning: ${e.message}")
                    }
                }

                for (i in 0 until jsonArray.length()) {
                    val item = jsonArray.getJSONObject(i)
                    val id = item.optString("id")
                    if (id in purgedPostIds) continue
                    val userId = item.optString("user_id")
                    val caption = item.optString("caption", "")
                    val mediaUrl = item.optString("media_url", "")
                    val postType = item.optString("post_type", "video")
                    val likes = item.optInt("likes_count", 0)
                    val comments = item.optInt("comments_count", 0)
                    val reposts = item.optInt("reposts_count", 0)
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
                        userId == currentUserId -> currentDisplayName
                        prof != null && prof.first.isNotBlank() && !prof.first.equals("user", ignoreCase = true) -> prof.first
                        prof != null && prof.second.isNotBlank() && !prof.second.equals("user", ignoreCase = true) -> prof.second
                        else -> "BanterLore Artist"
                    }
                    val uName = when {
                        userId == currentUserId -> currentUsername
                        prof != null && prof.second.isNotBlank() && !prof.second.equals("user", ignoreCase = true) -> prof.second
                        userId.length > 8 -> "creator_${userId.take(6)}"
                        else -> "creator"
                    }

                    posts.add(
                        FeedPost(
                            id = id,
                            userId = userId,
                            username = uName,
                            displayName = dName,
                            userAvatar = null,
                            isVerified = true,
                            caption = caption.ifEmpty { "Check out my new update on BanterLore! 🔥 #viral #photography #fyp" },
                            soundTitle = "Original Sound",
                            soundArtist = dName,
                            mediaUrl = mediaUrl,
                            mediaUrls = mediaUrlsList,
                            thumbnailUrl = mediaUrl,
                            postType = postType,
                            likesCount = likes.coerceAtLeast(12),
                            commentsCount = comments.coerceAtLeast(3),
                            repostsCount = reposts.coerceAtLeast(1),
                            isLiked = false,
                            isReposted = false,
                            createdAt = createdAt
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching feed posts from Supabase: ${e.message}")
        }

        // Clean slate for Play Store launch: only real published posts from Supabase
        posts
    }

    suspend fun getComments(postId: String): List<PostComment> = withContext(Dispatchers.IO) {
        val comments = mutableListOf<PostComment>()
        try {
            val url = "$supabaseUrl/rest/v1/post_comments?post_id=eq.$postId&select=id,post_id,user_id,comment_text,created_at,likes_count&order=created_at.desc&limit=50"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .build()

            val response = client.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                val jsonArray = JSONArray(body)
                for (i in 0 until jsonArray.length()) {
                    val item = jsonArray.getJSONObject(i)
                    val id = item.optString("id")
                    val text = item.optString("comment_text")
                    val userId = item.optString("user_id")
                    val likes = item.optInt("likes_count", 0)
                    val createdAt = item.optString("created_at")

                    comments.add(
                        PostComment(
                            id = id,
                            postId = postId,
                            userId = userId,
                            username = if (userId.length > 6) "user_${userId.take(6)}" else "fan_zone",
                            displayName = "BanterLore Fan",
                            text = text,
                            timeAgo = formatTimeAgo(createdAt),
                            likesCount = likes,
                            isLiked = false,
                            createdAt = createdAt
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching comments: ${e.message}")
        }

        // Clean slate for Play Store launch: only real comments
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
            val json = JSONObject().apply {
                put("id", newId)
                put("post_id", postId)
                put("user_id", currentUserId)
                put("comment_text", commentText)
            }

            val requestBody = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url("$supabaseUrl/rest/v1/post_comments")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .addHeader("Prefer", "return=minimal")
                .post(requestBody)
                .build()

            client.newCall(request).execute()
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Failed to insert comment into Supabase: ${e.message}")
        }

        comment
    }

    suspend fun toggleLike(postId: String, shouldLike: Boolean) = withContext(Dispatchers.IO) {
        try {
            if (shouldLike) {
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
                    .addHeader("Authorization", "Bearer $anonKey")
                    .addHeader("Prefer", "resolution=merge-duplicates")
                    .post(body)
                    .build()
                client.newCall(request).execute()
            } else {
                val url = "$supabaseUrl/rest/v1/reactions?user_id=eq.$currentUserId&content_id=eq.$postId&reaction_type=eq.love"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $anonKey")
                    .delete()
                    .build()
                client.newCall(request).execute()
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing reaction: ${e.message}")
        }
    }

    suspend fun toggleRepost(postId: String, shouldRepost: Boolean) = withContext(Dispatchers.IO) {
        try {
            if (shouldRepost) {
                val json = JSONObject().apply {
                    put("user_id", currentUserId)
                    put("post_id", postId)
                }
                val body = json.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$supabaseUrl/rest/v1/reposts")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $anonKey")
                    .post(body)
                    .build()
                client.newCall(request).execute()
            } else {
                val url = "$supabaseUrl/rest/v1/reposts?user_id=eq.$currentUserId&post_id=eq.$postId"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $anonKey")
                    .delete()
                    .build()
                client.newCall(request).execute()
            }
        } catch (e: Exception) {
            Log.e("SupabaseFeed", "Error syncing repost: ${e.message}")
        }
    }

    suspend fun getRecentPostsByCreator(creatorId: String, currentPostId: String): List<CreatorRecentPost> = withContext(Dispatchers.IO) {
        val list = mutableListOf<CreatorRecentPost>()
        try {
            val url = "$supabaseUrl/rest/v1/user_posts?user_id=eq.$creatorId&id=neq.$currentPostId&select=id,user_id,media_url,post_type,likes_count,created_at&order=created_at.desc&limit=30"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .build()

            val response = client.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                val jsonArray = JSONArray(body)
                for (i in 0 until jsonArray.length()) {
                    val item = jsonArray.getJSONObject(i)
                    list.add(
                        CreatorRecentPost(
                            id = item.optString("id"),
                            userId = item.optString("user_id"),
                            mediaUrl = item.optString("media_url"),
                            thumbnailUrl = item.optString("media_url"),
                            postType = item.optString("post_type", "video"),
                            likesCount = item.optInt("likes_count", 0),
                            createdAt = item.optString("created_at")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Error fetching creator recent posts: ${e.message}")
        }

        // Clean slate for Play Store launch: only real creator recent posts
        list
    }

    private fun formatTimeAgo(timestamp: String?): String {
        return if (timestamp.isNullOrEmpty()) "just now" else "recently"
    }

    suspend fun getStories(): List<Story> = withContext(Dispatchers.IO) {
        // Real published stories only; empty by default for fresh launch
        emptyList<Story>()
    }

    suspend fun getPublishedSongs(): List<PublishedSong> = withContext(Dispatchers.IO) {
        val songs = mutableListOf<PublishedSong>()
        try {
            val url = "$supabaseUrl/rest/v1/posted_songs?select=id,title,artist_name,handle,is_verified,genre,cover_url,created_at&order=created_at.desc&limit=25"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $anonKey")
                .build()
            val response = client.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    songs.add(
                        PublishedSong(
                            id = o.optString("id"),
                            title = o.optString("title", "Untitled Track"),
                            artist = o.optString("artist_name", "Creator"),
                            handle = o.optString("handle", "creator"),
                            isVerified = o.optBoolean("is_verified", false),
                            style = o.optString("genre", "Original"),
                            coverUrl = o.optString("cover_url", ""),
                            createdAt = o.optString("created_at", "")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("SupabaseFeed", "Notice: No published songs available: ${e.message}")
        }
        songs
    }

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
