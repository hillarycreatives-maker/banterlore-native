package com.banterlore.app.search

import android.content.Context
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SupabaseSearchRepository(context: Context) {

    private val api = NativeSupabaseApi(context)

    fun currentUserId(): String? = api.currentUserId()
    fun isAuthenticated(): Boolean = api.isAuthenticated()

    suspend fun loadTrending(): List<TrendingTopic> = withContext(Dispatchers.IO) {
        val topics = mutableListOf<TrendingTopic>()
        try {
            val rpcRes = api.rpc("get_dynamic_trending_bundle")
            if (rpcRes.ok && rpcRes.body.trim().startsWith("{")) {
                val obj = JSONObject(rpcRes.body)
                val searches = obj.optJSONArray("searches") ?: obj.optJSONArray("trending_searches")
                if (searches != null) {
                    for (i in 0 until searches.length()) {
                        val item = searches.opt(i)
                        when (item) {
                            is JSONObject -> {
                                val term = item.optString("term", "").ifBlank { item.optString("search_term", "") }.trim()
                                if (term.isNotBlank()) topics.add(TrendingTopic(term, item.optLong("search_count", item.optLong("count", 0L)), false))
                            }
                            is String -> if (item.isNotBlank()) topics.add(TrendingTopic(item.trim(), 0L, false))
                        }
                    }
                }
                val tags = obj.optJSONArray("hashtags") ?: obj.optJSONArray("trending_hashtags")
                if (tags != null) {
                    for (i in 0 until tags.length()) {
                        val item = tags.opt(i)
                        if (item is JSONObject) {
                            val name = item.optString("tag", "").ifBlank { item.optString("name", "") }.trim().removePrefix("#")
                            if (name.isNotBlank()) {
                                topics.add(TrendingTopic("#$name", item.optLong("use_count", item.optLong("post_count", 0L)), true))
                            }
                        } else if (item is String && item.isNotBlank()) {
                            val clean = item.trim().removePrefix("#")
                            topics.add(TrendingTopic("#$clean", 0L, true))
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        if (topics.isEmpty()) {
            try {
                val tagsRes = api.get("hashtags?select=name,use_count&order=use_count.desc&limit=12")
                if (tagsRes.ok) {
                    val arr = NativeSupabaseApi.parseJsonArray(tagsRes.body)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("name", "").trim().removePrefix("#")
                        if (name.isNotBlank()) topics.add(TrendingTopic("#$name", o.optLong("use_count", 0L), true))
                    }
                }
            } catch (_: Exception) {}
        }
        topics.distinctBy { it.label.lowercase() }.take(18)
    }

    suspend fun searchAll(rawQuery: String): Result<SearchResultsBundle> = withContext(Dispatchers.IO) {
        val q = rawQuery.trim()
        if (q.isBlank()) return@withContext Result.success(SearchResultsBundle())

        val cleanQuery = q.removePrefix("#").trim()
        if (cleanQuery.length >= 2) {
            try {
                api.rpc("increment_search_count", JSONObject().put("search_term", cleanQuery))
            } catch (_: Exception) {}
        }

        val pattern = "*${cleanQuery.replace(",", " ").replace("(", "").replace(")", "")}*"
        val encPattern = api.enc(pattern)

        try {
            coroutineScope {
                val peopleDef = async { fetchPeople(encPattern) }
                val postsDef = async { fetchPosts(encPattern) }
                val songsDef = async { fetchSongs(encPattern) }
                val groupsDef = async { fetchGroups(encPattern) }

                val posts = postsDef.await()
                val hydratedPosts = hydratePostAuthors(posts)

                Result.success(
                    SearchResultsBundle(
                        people = peopleDef.await(),
                        posts = hydratedPosts,
                        songs = songsDef.await(),
                        groups = groupsDef.await()
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun toggleFollow(targetUserId: String, currentlyFollowing: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId()
        if (uid.isNullOrBlank() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Sign in to follow creators"))
        }
        if (currentlyFollowing) {
            val del = api.delete("follows?follower_id=eq.$uid&following_id=eq.$targetUserId")
            if (del.ok) Result.success(false) else Result.failure(IllegalStateException("Could not unfollow"))
        } else {
            val ins = api.post(
                "follows",
                JSONObject().put("follower_id", uid).put("following_id", targetUserId),
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (ins.ok) Result.success(true) else Result.failure(IllegalStateException("Could not follow"))
        }
    }

    private suspend fun fetchPeople(encPattern: String): List<SearchPerson> {
        val res = api.get(
            "profiles?select=user_id,username,display_name,avatar_url,bio,is_verified" +
                "&or=(display_name.ilike.$encPattern,username.ilike.$encPattern,bio.ilike.$encPattern)" +
                "&limit=25"
        )
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val uids = mutableListOf<String>()
        val raw = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uid = o.optString("user_id", "")
            if (uid.isNotBlank()) {
                uids.add(uid)
                raw.add(o)
            }
        }
        val myUid = api.currentUserId()
        val followingSet = mutableSetOf<String>()
        val verifiedSet = mutableSetOf<String>()
        if (uids.isNotEmpty()) {
            val inList = uids.joinToString(",")
            if (!myUid.isNullOrBlank() && api.isAuthenticated()) {
                val fRes = api.get("follows?select=following_id&follower_id=eq.$myUid&following_id=in.($inList)")
                if (fRes.ok) {
                    val fArr = NativeSupabaseApi.parseJsonArray(fRes.body)
                    for (i in 0 until fArr.length()) {
                        fArr.optJSONObject(i)?.optString("following_id")?.let { followingSet.add(it) }
                    }
                }
            }
            val bRes = api.get("verification_badges?select=user_id&user_id=in.($inList)")
            if (bRes.ok) {
                val bArr = NativeSupabaseApi.parseJsonArray(bRes.body)
                for (i in 0 until bArr.length()) {
                    bArr.optJSONObject(i)?.optString("user_id")?.let { verifiedSet.add(it) }
                }
            }
        }
        return raw.map { o ->
            val uid = o.optString("user_id", "")
            val disp = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                ?: o.optString("username", "").ifBlank { "Creator" }
            SearchPerson(
                userId = uid,
                username = o.optString("username", "").takeIf { it != "null" } ?: "",
                displayName = disp,
                avatarUrl = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" },
                bio = o.optString("bio", "").takeIf { it.isNotBlank() && it != "null" },
                isVerified = o.optBoolean("is_verified", false) || uid in verifiedSet,
                isFollowing = uid in followingSet
            )
        }
    }

    private suspend fun fetchPosts(encPattern: String): List<SearchPostItem> {
        val res = api.get(
            "user_posts?select=id,user_id,post_type,caption,media_url,media_urls,thumbnail_url,created_at,views_count,moderation_status" +
                "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                "&caption.ilike.$encPattern&order=created_at.desc&limit=25"
        )
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = mutableListOf<SearchPostItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isBlank()) continue
            val thumb = o.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" }
                ?: (o.optJSONArray("media_urls")?.optString(0)?.takeIf { it.isNotBlank() && it != "null" })
                ?: o.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" }
            out.add(
                SearchPostItem(
                    id = id,
                    userId = o.optString("user_id", ""),
                    postType = o.optString("post_type", "post"),
                    caption = o.optString("caption", ""),
                    thumbnailUrl = thumb,
                    mediaUrl = o.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" },
                    viewsCount = o.optLong("views_count", 0L),
                    createdAt = o.optString("created_at", ""),
                    authorName = "Creator",
                    authorHandle = "",
                    authorAvatar = null
                )
            )
        }
        return out
    }

    private suspend fun hydratePostAuthors(posts: List<SearchPostItem>): List<SearchPostItem> {
        val uids = posts.map { it.userId }.filter { it.isNotBlank() }.distinct()
        if (uids.isEmpty()) return posts
        val res = api.get("profiles?select=user_id,display_name,username,avatar_url&user_id=in.(${uids.joinToString(",")})")
        if (!res.ok) return posts
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val map = HashMap<String, Triple<String, String, String?>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uid = o.optString("user_id", "")
            if (uid.isNotBlank()) {
                val dn = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                    ?: o.optString("username", "").ifBlank { "Creator" }
                val un = o.optString("username", "").takeIf { it != "null" } ?: ""
                val av = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" }
                map[uid] = Triple(dn, un, av)
            }
        }
        return posts.map { p ->
            val info = map[p.userId]
            if (info != null) p.copy(authorName = info.first, authorHandle = info.second, authorAvatar = info.third) else p
        }
    }

    private suspend fun fetchSongs(encPattern: String): List<SearchSongItem> {
        val res = api.get(
            "posted_songs?select=id,title,artist_name,cover_url,audio_url,play_count,is_official" +
                "&is_active=eq.true&audio_url=not.is.null" +
                "&or=(title.ilike.$encPattern,artist_name.ilike.$encPattern)" +
                "&order=play_count.desc&limit=25"
        )
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = mutableListOf<SearchSongItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val audio = o.optString("audio_url", "").trim()
            if (audio.isBlank() || audio == "null") continue
            out.add(
                SearchSongItem(
                    id = o.optString("id", ""),
                    title = o.optString("title", "Untitled Track"),
                    artistName = o.optString("artist_name", "Unknown Artist"),
                    coverUrl = o.optString("cover_url", "").takeIf { it.isNotBlank() && it != "null" },
                    audioUrl = audio,
                    playCount = o.optLong("play_count", 0L),
                    isOfficial = o.optBoolean("is_official", false)
                )
            )
        }
        return out
    }

    private suspend fun fetchGroups(encPattern: String): List<SearchGroupItem> {
        val res = api.get(
            "groups?select=id,name,description,avatar_url&or=(is_private.eq.false,is_private.is.null)" +
                "&or=(name.ilike.$encPattern,description.ilike.$encPattern)&limit=15"
        )
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = mutableListOf<SearchGroupItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isBlank()) continue
            out.add(
                SearchGroupItem(
                    id = id,
                    name = o.optString("name", "Community Group"),
                    description = o.optString("description", "").takeIf { it.isNotBlank() && it != "null" },
                    avatarUrl = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" }
                )
            )
        }
        return out
    }
}
