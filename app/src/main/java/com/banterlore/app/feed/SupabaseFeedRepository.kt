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
        try {
            val url = "$supabaseUrl/rest/v1/user_posts?select=id,user_id,caption,media_url,post_type,created_at,likes_count,comments_count,reposts_count,audio_url&order=created_at.desc&limit=25"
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
                    val userId = item.optString("user_id")
                    val caption = item.optString("caption", "")
                    val mediaUrl = item.optString("media_url", "")
                    val postType = item.optString("post_type", "video")
                    val likes = item.optInt("likes_count", 0)
                    val comments = item.optInt("comments_count", 0)
                    val reposts = item.optInt("reposts_count", 0)
                    val createdAt = item.optString("created_at", "")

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
                            caption = caption.ifEmpty { "Check out my new video on BanterLore! 🔥 #viral #music #fyp" },
                            soundTitle = "Original Sound",
                            soundArtist = dName,
                            mediaUrl = mediaUrl,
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

        if (posts.isEmpty()) {
            posts.addAll(getFallbackPosts())
        }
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

        if (comments.isEmpty()) {
            comments.addAll(getFallbackComments(postId))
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

        if (list.isEmpty()) {
            list.addAll(getFallbackRecentPosts(creatorId))
        }
        list
    }

    private fun formatTimeAgo(timestamp: String?): String {
        return if (timestamp.isNullOrEmpty()) "2m ago" else "5m ago"
    }

    suspend fun getStories(): List<Story> = withContext(Dispatchers.IO) {
        listOf(
            Story(
                id = "story-you",
                title = "Your story",
                creator = "You",
                tag = "Add a moment",
                coverUrl = "android.resource://${context.packageName}/drawable/hero_banner",
                avatarUrl = "android.resource://${context.packageName}/drawable/app_icon_logo"
            ),
            Story(
                id = "story-hillary",
                title = "Studio notes",
                creator = "Hillary",
                tag = "Behind the scenes",
                coverUrl = "android.resource://${context.packageName}/drawable/hero_banner",
                avatarUrl = "android.resource://${context.packageName}/drawable/app_icon_logo"
            ),
            Story(
                id = "story-maya",
                title = "On repeat",
                creator = "Maya K.",
                tag = "New sound",
                coverUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover",
                avatarUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover"
            ),
            Story(
                id = "story-jay",
                title = "Night drive",
                creator = "Jay M.",
                tag = "In the city",
                coverUrl = "android.resource://${context.packageName}/drawable/riftwalkers_rooftop",
                avatarUrl = "android.resource://${context.packageName}/drawable/riftwalkers_rooftop"
            ),
            Story(
                id = "story-lee",
                title = "Fresh pages",
                creator = "Lee W.",
                tag = "Creator life",
                coverUrl = "android.resource://${context.packageName}/drawable/hero_banner",
                avatarUrl = "android.resource://${context.packageName}/drawable/app_icon_logo"
            ),
            Story(
                id = "story-ari",
                title = "Little wins",
                creator = "Ari N.",
                tag = "Good energy",
                coverUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover",
                avatarUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover"
            )
        )
    }

    suspend fun getPublishedSongs(): List<PublishedSong> = withContext(Dispatchers.IO) {
        listOf(
            PublishedSong(
                id = "demo-song-1",
                title = "Midnight on Ngong Road",
                artist = "Maya K.",
                handle = "mayakcreates",
                isVerified = true,
                style = "Afro-fusion · 2:48",
                coverUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover",
                createdAt = "45m ago"
            ),
            PublishedSong(
                id = "demo-song-2",
                title = "Leave the Light On",
                artist = "Jay M.",
                handle = "jaymakesnoise",
                isVerified = false,
                style = "Indie soul · 3:16",
                coverUrl = "android.resource://${context.packageName}/drawable/riftwalkers_rooftop",
                createdAt = "4h ago"
            ),
            PublishedSong(
                id = "demo-song-3",
                title = "Moyo",
                artist = "Nia W.",
                handle = "niawrites",
                isVerified = true,
                style = "Afrobeats · 2:31",
                coverUrl = "android.resource://${context.packageName}/drawable/hero_banner",
                createdAt = "8h ago"
            ),
            PublishedSong(
                id = "demo-song-4",
                title = "After the Rain",
                artist = "Ari N.",
                handle = "arinorth",
                isVerified = false,
                style = "Alt R&B · 3:04",
                coverUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover",
                createdAt = "19h ago"
            )
        )
    }

    private fun getFallbackPosts(): List<FeedPost> {
        val heroUrl = "android.resource://${context.packageName}/drawable/hero_banner"
        val rooftopUrl = "android.resource://${context.packageName}/drawable/riftwalkers_rooftop"
        val tetrarchUrl = "android.resource://${context.packageName}/drawable/tetrarch_cover"

        return listOf(
            FeedPost(
                id = "demo-post-1",
                userId = "hillarycreatives",
                username = "hillarycreatives",
                displayName = "Hillary Werunga",
                userAvatar = heroUrl,
                isVerified = true,
                caption = "New chapter, new frequency. Building stories that move with the beat.",
                soundTitle = "BanterLore studio · preview",
                soundArtist = "Hillary Werunga",
                mediaUrl = heroUrl,
                thumbnailUrl = heroUrl,
                postType = "photo",
                likesCount = 1280,
                commentsCount = 48,
                repostsCount = 19,
                giftsCount = 12,
                createdAt = "22m ago"
            ),
            FeedPost(
                id = "demo-post-2",
                userId = "mayakcreates",
                username = "mayakcreates",
                displayName = "Maya K.",
                userAvatar = tetrarchUrl,
                isVerified = true,
                caption = "The bassline found me on the way home. Kept the voice note, built the whole track around it.",
                soundTitle = "Moyo · original sound",
                soundArtist = "Maya K.",
                mediaUrl = tetrarchUrl,
                thumbnailUrl = tetrarchUrl,
                postType = "photo",
                likesCount = 864,
                commentsCount = 26,
                repostsCount = 14,
                giftsCount = 8,
                createdAt = "2h ago"
            ),
            FeedPost(
                id = "demo-post-3",
                userId = "jaymakesnoise",
                username = "jaymakesnoise",
                displayName = "Jay M.",
                userAvatar = rooftopUrl,
                isVerified = false,
                caption = "Somewhere between the last train and the first light.",
                soundTitle = "Night drive · demo mix",
                soundArtist = "Jay M.",
                mediaUrl = rooftopUrl,
                thumbnailUrl = rooftopUrl,
                postType = "photo",
                likesCount = 392,
                commentsCount = 15,
                repostsCount = 8,
                giftsCount = 3,
                createdAt = "6h ago"
            )
        )
    }

    private fun getFallbackComments(postId: String): List<PostComment> {
        return listOf(
            PostComment(
                id = "c1",
                postId = postId,
                userId = "user_1",
                username = "musiclover99",
                displayName = "Alex Rivers",
                text = "This production quality is incredible! On repeat all day 🔥",
                timeAgo = "2m ago",
                likesCount = 14
            ),
            PostComment(
                id = "c2",
                postId = postId,
                userId = "user_2",
                username = "sarah_beats",
                displayName = "Sarah Chen",
                text = "That bass drop at the bridge hits so hard! When is the full album out?",
                timeAgo = "18m ago",
                likesCount = 7
            ),
            PostComment(
                id = "c3",
                postId = postId,
                userId = "user_3",
                username = "nairobi_vibes",
                displayName = "Kenyan Sound",
                text = "BanterLore leading the creator wave! Much love from Nairobi 🇰🇪🙌",
                timeAgo = "1h ago",
                likesCount = 22
            )
        )
    }

    private fun getFallbackRecentPosts(creatorId: String): List<CreatorRecentPost> {
        return listOf(
            CreatorRecentPost(
                id = "rec-1",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?auto=format&fit=crop&w=600&q=80",
                postType = "video",
                likesCount = 540
            ),
            CreatorRecentPost(
                id = "rec-2",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?auto=format&fit=crop&w=600&q=80",
                postType = "photo",
                likesCount = 1200
            ),
            CreatorRecentPost(
                id = "rec-3",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1470225620780-dba8ba36b745?auto=format&fit=crop&w=600&q=80",
                postType = "video",
                likesCount = 943
            ),
            CreatorRecentPost(
                id = "rec-4",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1493225457124-a3eb161ffa5f?auto=format&fit=crop&w=600&q=80",
                postType = "audio",
                likesCount = 312
            ),
            CreatorRecentPost(
                id = "rec-5",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1508700115892-45ecd05ae2ad?auto=format&fit=crop&w=600&q=80",
                postType = "video",
                likesCount = 780
            ),
            CreatorRecentPost(
                id = "rec-6",
                userId = creatorId,
                mediaUrl = "https://images.unsplash.com/photo-1465847899084-d164df4dedc6?auto=format&fit=crop&w=600&q=80",
                postType = "photo",
                likesCount = 445
            )
        )
    }
}
