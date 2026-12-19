package com.banterlore.app.search

import android.content.Context
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SupabaseSearchRepository(private val context: Context) {

    private val api = NativeSupabaseApi(context)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "banterlore_search_prefs"
        private const val KEY_RECENT = "recent_searches_json"
        private const val MAX_RECENT = 12
        private const val POST_SELECT =
            "id,user_id,post_type,caption,media_url,media_urls,thumbnail_url,bg_color,created_at,views_count,moderation_status"
        private val NOISE_WORDS = setOf(
            "hi", "hii", "hello", "hey", "world", "test", "testing", "the", "and", "for", "that",
            "with", "this", "from", "your", "have", "just", "all", "are", "you", "not", "but",
            "can", "out", "now", "new", "one", "get", "our", "has", "was", "who", "how", "why",
            "when", "where", "what", "will", "too", "yes", "nah", "lol", "omg", "ok", "okay"
        )
    }

    fun currentUserId(): String? = api.currentUserId()
    fun isAuthenticated(): Boolean = api.isAuthenticated()

    // region Recent Searches
    fun getRecentSearches(): List<String> {
        return try {
            val raw = prefs.getString(KEY_RECENT, null) ?: return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length())
                .mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
                .take(MAX_RECENT)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveRecentSearch(term: String): List<String> {
        val clean = term.trim()
        if (clean.length < 2) return getRecentSearches()
        val updated = (listOf(clean) + getRecentSearches().filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_RECENT)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs.edit().putString(KEY_RECENT, arr.toString()).apply()
        return updated
    }

    fun clearRecentSearches() {
        prefs.edit().remove(KEY_RECENT).apply()
    }
    // endregion

    // region Discovery (Trending Words + Public Groups + Infinite Feed)
    suspend fun loadDiscovery(): SearchDiscoveryBundle = withContext(Dispatchers.IO) {
        coroutineScope {
            val trendingDef = async { loadQualityTrendingWords() }
            val groupsDef = async { loadTrendingGroups() }
            SearchDiscoveryBundle(
                trendingWords = trendingDef.await(),
                groups = groupsDef.await(),
                recentSearches = getRecentSearches()
            )
        }
    }

    private suspend fun loadQualityTrendingWords(): List<TrendingTopic> {
        val raw = mutableListOf<TrendingTopic>()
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
                                val term = item.optString("term", "")
                                    .ifBlank { item.optString("search_term", "") }.trim()
                                if (term.isNotBlank()) {
                                    raw.add(TrendingTopic(term, item.optLong("count", item.optLong("search_count", 0L)), false))
                                }
                            }
                            is String -> if (item.isNotBlank()) raw.add(TrendingTopic(item.trim(), 0L, false))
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
                                raw.add(TrendingTopic("#$name", item.optLong("use_count", item.optLong("post_count", 0L)), true))
                            }
                        } else if (item is String && item.isNotBlank()) {
                            raw.add(TrendingTopic("#${item.trim().removePrefix("#")}", 0L, true))
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // Directly supplement with real hashtags & trending_searches tables
        coroutineScope {
            val tagsDef = async { api.get("hashtags?select=name,use_count&order=use_count.desc&limit=18") }
            val searchesDef = async { api.get("trending_searches?select=term,count&order=count.desc&limit=18") }
            val recentCapsDef = async {
                api.get("user_posts?select=caption,views_count&or=(moderation_status.neq.deleted,moderation_status.is.null)&order=views_count.desc&limit=30")
            }

            tagsDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val name = o.optString("name", "").trim().removePrefix("#")
                    if (name.length >= 3) raw.add(TrendingTopic("#$name", o.optLong("use_count", 0L), true))
                }
            }

            searchesDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val term = o.optString("term", "").trim()
                    if (term.length >= 3) raw.add(TrendingTopic(term, o.optLong("count", 0L), false))
                }
            }

            // Extract real trending hashtags & keywords from top posts so suggestions stay rich & relevant
            recentCapsDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                val freq = HashMap<String, Long>()
                val tagRegex = Regex("#([a-zA-Z0-9_]{3,24})")
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val cap = o.optString("caption", "")
                    val weight = 1L + (o.optLong("views_count", 0L) / 20L).coerceAtMost(10L)
                    tagRegex.findAll(cap).forEach { m ->
                        val t = "#${m.groupValues[1].lowercase()}"
                        freq[t] = (freq[t] ?: 0L) + weight
                    }
                }
                freq.entries
                    .sortedByDescending { it.value }
                    .take(12)
                    .forEach { (k, v) -> raw.add(TrendingTopic(k, v, true)) }
            }
        }

        // Prefer meaningful real trending words over single generic greetings like "hello" / "world"
        val deduped = raw
            .filter { it.label.removePrefix("#").trim().length >= 3 }
            .distinctBy { it.label.removePrefix("#").lowercase() }
        val highQuality = deduped.filter { it.label.removePrefix("#").lowercase() !in NOISE_WORDS }
        val chosen = if (highQuality.size >= 4) highQuality else deduped
        return chosen.sortedByDescending { it.count }.take(18)
    }

    private suspend fun loadTrendingGroups(): List<SearchGroupItem> {
        val res = api.get(
            "groups?select=id,name,description,avatar_url&or=(is_private.eq.false,is_private.is.null)&limit=12"
        )
        if (!res.ok) return emptyList()
        return parseGroups(NativeSupabaseApi.parseJsonArray(res.body))
    }

    /**
     * Endless "Trending & New" feed page. Uses trending ordering on page 0 and newest posts
     * across subsequent pages; wraps seamlessly when reaching the end so scrolling never dies.
     */
    suspend fun loadDiscoveryFeedPage(offset: Int, limit: Int = 10): List<SearchPostItem> = withContext(Dispatchers.IO) {
        val safeOffset = offset.coerceAtLeast(0)
        val rawPosts = if (safeOffset == 0) {
            coroutineScope {
                val trendDef = async {
                    api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=views_count.desc,created_at.desc&limit=6"
                    )
                }
                val newDef = async {
                    api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=created_at.desc&limit=$limit"
                    )
                }
                val merged = LinkedHashMap<String, SearchPostItem>()
                val tList = trendDef.await().takeIf { it.ok }?.let { parsePosts(NativeSupabaseApi.parseJsonArray(it.body)) }.orEmpty()
                val nList = newDef.await().takeIf { it.ok }?.let { parsePosts(NativeSupabaseApi.parseJsonArray(it.body)) }.orEmpty()
                // Interleave trending and new for lively discovery
                val maxLen = maxOf(tList.size, nList.size)
                for (i in 0 until maxLen) {
                    tList.getOrNull(i)?.let { merged.putIfAbsent(it.id, it) }
                    nList.getOrNull(i)?.let { merged.putIfAbsent(it.id, it) }
                }
                merged.values.toList()
            }
        } else {
            val res = api.get(
                "user_posts?select=$POST_SELECT" +
                    "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                    "&order=created_at.desc&limit=$limit&offset=$safeOffset"
            )
            var list = if (res.ok) parsePosts(NativeSupabaseApi.parseJsonArray(res.body)) else emptyList()
            if (list.isEmpty()) {
                // Loop back smoothly across older/trending content so the feed truly never ends
                val count = api.countExact("user_posts?select=id&or=(moderation_status.neq.deleted,moderation_status.is.null)") ?: 0L
                if (count > 0L) {
                    val wrappedOffset = (safeOffset % count.toInt().coerceAtLeast(1)).coerceAtLeast(0)
                    val wrapOrder = if ((safeOffset / limit) % 2 == 0) "views_count.desc,created_at.desc" else "created_at.asc"
                    val wrapRes = api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=$wrapOrder&limit=$limit&offset=$wrappedOffset"
                    )
                    if (wrapRes.ok) {
                        list = parsePosts(NativeSupabaseApi.parseJsonArray(wrapRes.body))
                    }
                }
            }
            list
        }
        hydratePostsFull(rawPosts)
    }
    // endregion

    // region Live Autocomplete Suggestions
    suspend fun fetchSuggestions(
        rawQuery: String,
        recentSearches: List<String>,
        trendingWords: List<TrendingTopic>
    ): List<SearchSuggestionItem> = withContext(Dispatchers.IO) {
        val q = rawQuery.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val lower = q.removePrefix("#").lowercase()
        val cleanPat = "*${q.removePrefix("#").replace(",", " ").replace("(", "").replace(")", "")}*"
        val encPat = api.enc(cleanPat)

        val out = mutableListOf<SearchSuggestionItem>()
        recentSearches
            .filter { it.lowercase().contains(lower) }
            .take(2)
            .forEach { term ->
                out.add(SearchSuggestionItem("r_$term", term, term, "Recent search", null, SuggestionKind.RECENT))
            }

        trendingWords
            .filter { it.label.removePrefix("#").lowercase().contains(lower) }
            .take(2)
            .forEach { topic ->
                val sub = if (topic.isHashtag) "Trending hashtag" else "Trending search"
                out.add(
                    SearchSuggestionItem(
                        "t_${topic.label}",
                        topic.label,
                        topic.label,
                        sub,
                        null,
                        if (topic.isHashtag) SuggestionKind.HASHTAG else SuggestionKind.TRENDING
                    )
                )
            }

        if (lower.length >= 2) {
            coroutineScope {
                val usersDef = async {
                    var res = api.get(
                        "profiles?select=user_id,username,display_name,avatar_url" +
                            "&or=(display_name.ilike.$encPat,username.ilike.$encPat)&limit=4"
                    )
                    if (!res.ok) {
                        res = api.get(
                            "public_profiles?select=user_id,username,display_name,avatar_url" +
                                "&or=(display_name.ilike.$encPat,username.ilike.$encPat)&limit=4"
                        )
                    }
                    if (res.ok) NativeSupabaseApi.parseJsonArray(res.body) else JSONArray()
                }
                val songsDef = async {
                    val res = api.get(
                        "posted_songs?select=id,title,artist_name,cover_url&is_active=eq.true" +
                            "&or=(title.ilike.$encPat,artist_name.ilike.$encPat)&order=play_count.desc&limit=3"
                    )
                    if (res.ok) NativeSupabaseApi.parseJsonArray(res.body) else JSONArray()
                }

                val uArr = usersDef.await()
                for (i in 0 until uArr.length()) {
                    val o = uArr.optJSONObject(i) ?: continue
                    val uid = o.optString("user_id", "")
                    val un = o.optString("username", "").takeIf { it != "null" }.orEmpty()
                    val dn = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                        ?: un.takeIf { it.isNotBlank() }
                        ?: continue
                    val av = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" }
                    out.add(
                        SearchSuggestionItem(
                            "u_${uid.ifBlank { un }}",
                            un.ifBlank { dn },
                            dn,
                            if (un.isNotBlank()) "@$un" else "Creator",
                            av,
                            SuggestionKind.USER
                        )
                    )
                }

                val sArr = songsDef.await()
                for (i in 0 until sArr.length()) {
                    val o = sArr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    val title = o.optString("title", "").takeIf { it.isNotBlank() } ?: continue
                    val artist = o.optString("artist_name", "Unknown artist")
                    val cover = o.optString("cover_url", "").takeIf { it.isNotBlank() && it != "null" }
                    out.add(SearchSuggestionItem("s_$id", title, title, "Song • $artist", cover, SuggestionKind.SONG))
                }
            }
        }
        out.distinctBy { "${it.kind}_${it.query.lowercase()}" }.take(8)
    }
    // endregion

    // region Full Search Execution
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

                val hydratedPosts = hydratePostsFull(postsDef.await())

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

    private suspend fun fetchPeople(encPattern: String): List<SearchPerson> {
        var res = api.get(
            "profiles?select=id,user_id,username,display_name,avatar_url,bio,is_verified" +
                "&or=(display_name.ilike.$encPattern,username.ilike.$encPattern,bio.ilike.$encPattern)" +
                "&limit=25"
        )
        if (!res.ok) {
            res = api.get(
                "public_profiles?select=id,user_id,username,display_name,avatar_url,bio,is_verified" +
                    "&or=(display_name.ilike.$encPattern,username.ilike.$encPattern,bio.ilike.$encPattern)" +
                    "&limit=25"
            )
        }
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
        val followersMap = HashMap<String, Long>()
        val followingMap = HashMap<String, Long>()
        val subsMap = HashMap<String, Long>()

        if (uids.isNotEmpty()) {
            val inList = uids.joinToString(",")
            coroutineScope {
                val myFDef = async {
                    if (!myUid.isNullOrBlank() && api.isAuthenticated()) {
                        api.get("follows?select=following_id&follower_id=eq.$myUid&following_id=in.($inList)")
                    } else null
                }
                val bDef = async { api.get("verification_badges?select=user_id&user_id=in.($inList)") }
                val flrsDef = async { api.get("follows?select=following_id&following_id=in.($inList)&limit=1000") }
                val flngDef = async { api.get("follows?select=follower_id&follower_id=in.($inList)&limit=1000") }
                val subsDef = async { api.get("subscriptions?select=subscribed_to_id&subscribed_to_id=in.($inList)&limit=1000") }

                myFDef.await()?.takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) a.optJSONObject(i)?.optString("following_id")?.let { followingSet.add(it) }
                }
                bDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) a.optJSONObject(i)?.optString("user_id")?.let { verifiedSet.add(it) }
                }
                flrsDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val id = a.optJSONObject(i)?.optString("following_id").orEmpty()
                        if (id.isNotBlank()) followersMap[id] = (followersMap[id] ?: 0L) + 1L
                    }
                }
                flngDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val id = a.optJSONObject(i)?.optString("follower_id").orEmpty()
                        if (id.isNotBlank()) followingMap[id] = (followingMap[id] ?: 0L) + 1L
                    }
                }
                subsDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val id = a.optJSONObject(i)?.optString("subscribed_to_id").orEmpty()
                        if (id.isNotBlank()) subsMap[id] = (subsMap[id] ?: 0L) + 1L
                    }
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
                isFollowing = uid in followingSet,
                followersCount = followersMap[uid] ?: 0L,
                followingCount = followingMap[uid] ?: 0L,
                subscribersCount = subsMap[uid] ?: 0L
            )
        }
    }

    private suspend fun fetchPosts(encPattern: String): List<SearchPostItem> {
        val res = api.get(
            "user_posts?select=$POST_SELECT" +
                "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                "&caption.ilike.$encPattern&order=created_at.desc&limit=25"
        )
        if (!res.ok) return emptyList()
        return parsePosts(NativeSupabaseApi.parseJsonArray(res.body))
    }

    private fun parsePosts(arr: JSONArray): List<SearchPostItem> {
        val out = mutableListOf<SearchPostItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isBlank()) continue
            val mediaList = mutableListOf<String>()
            val mArr = o.optJSONArray("media_urls")
            if (mArr != null) {
                for (j in 0 until mArr.length()) {
                    mArr.optString(j).takeIf { it.isNotBlank() && it != "null" }?.let { mediaList.add(it) }
                }
            }
            val singleMedia = o.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" }
            val thumb = o.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" }
                ?: mediaList.firstOrNull()
                ?: singleMedia
            out.add(
                SearchPostItem(
                    id = id,
                    userId = o.optString("user_id", ""),
                    postType = o.optString("post_type", "post"),
                    caption = o.optString("caption", ""),
                    thumbnailUrl = thumb,
                    mediaUrl = singleMedia,
                    mediaUrls = mediaList,
                    bgColor = o.optString("bg_color", "").takeIf { it.isNotBlank() && it != "null" },
                    viewsCount = o.optLong("views_count", 0L),
                    createdAt = o.optString("created_at", "")
                )
            )
        }
        return out
    }

    private suspend fun hydratePostsFull(posts: List<SearchPostItem>): List<SearchPostItem> {
        if (posts.isEmpty()) return posts
        val uids = posts.map { it.userId }.filter { it.isNotBlank() }.distinct()
        val pids = posts.map { it.id }.filter { it.isNotBlank() }.distinct()
        val myUid = api.currentUserId()
        val myIds = if (!myUid.isNullOrBlank() && api.isAuthenticated()) api.getMyAllIds().toSet() else emptySet()

        val authorMap = HashMap<String, Triple<String, String, String?>>()
        val verifiedSet = mutableSetOf<String>()
        val followingSet = mutableSetOf<String>()
        val likesMap = HashMap<String, Long>()
        val commentsMap = HashMap<String, Long>()
        val repostsMap = HashMap<String, Long>()
        val likedByMe = mutableSetOf<String>()
        val repostedByMe = mutableSetOf<String>()

        coroutineScope {
            val profDef = async {
                if (uids.isEmpty()) return@async null
                val inU = uids.joinToString(",")
                var r = api.get("profiles?select=id,user_id,display_name,username,avatar_url,is_verified&or=(user_id.in.($inU),id.in.($inU))")
                if (!r.ok) {
                    r = api.get("public_profiles?select=id,user_id,display_name,username,avatar_url,is_verified&or=(user_id.in.($inU),id.in.($inU))")
                }
                r
            }
            val badgesDef = async {
                if (uids.isEmpty()) null else api.get("verification_badges?select=user_id&user_id=in.(${uids.joinToString(",")})")
            }
            val followDef = async {
                if (uids.isEmpty() || myUid.isNullOrBlank() || !api.isAuthenticated()) null
                else api.get("follows?select=following_id&follower_id=eq.$myUid&following_id=in.(${uids.joinToString(",")})")
            }
            val reactDef = async {
                if (pids.isEmpty()) null
                else api.get("reactions?select=content_id,user_id&content_id=in.(${pids.joinToString(",")})&reaction_type=eq.love&limit=1000")
            }
            val commentDef = async {
                if (pids.isEmpty()) null
                else api.get("comments?select=post_id&post_id=in.(${pids.joinToString(",")})&limit=1000")
            }
            val repostDef = async {
                if (pids.isEmpty()) null
                else api.get("reposts?select=post_id,user_id&post_id=in.(${pids.joinToString(",")})&limit=1000")
            }

            profDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val uid = o.optString("user_id", "")
                    val pid = o.optString("id", "")
                    val dn = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                        ?: o.optString("username", "").ifBlank { "Creator" }
                    val un = o.optString("username", "").takeIf { it != "null" }.orEmpty()
                    val av = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" }
                    val ver = o.optBoolean("is_verified", false)
                    if (uid.isNotBlank()) {
                        authorMap[uid] = Triple(dn, un, av)
                        if (ver) verifiedSet.add(uid)
                    }
                    if (pid.isNotBlank()) {
                        authorMap[pid] = Triple(dn, un, av)
                        if (ver) verifiedSet.add(pid)
                    }
                }
            }
            badgesDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) a.optJSONObject(i)?.optString("user_id")?.let { verifiedSet.add(it) }
            }
            followDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) a.optJSONObject(i)?.optString("following_id")?.let { followingSet.add(it) }
            }
            reactDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val cid = o.optString("content_id", "")
                    val u = o.optString("user_id", "")
                    if (cid.isNotBlank()) {
                        likesMap[cid] = (likesMap[cid] ?: 0L) + 1L
                        if (u in myIds) likedByMe.add(cid)
                    }
                }
            }
            commentDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val pid = a.optJSONObject(i)?.optString("post_id").orEmpty()
                    if (pid.isNotBlank()) commentsMap[pid] = (commentsMap[pid] ?: 0L) + 1L
                }
            }
            repostDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val pid = o.optString("post_id", "")
                    val u = o.optString("user_id", "")
                    if (pid.isNotBlank()) {
                        repostsMap[pid] = (repostsMap[pid] ?: 0L) + 1L
                        if (u in myIds) repostedByMe.add(pid)
                    }
                }
            }
        }

        return posts.map { p ->
            val info = authorMap[p.userId]
            p.copy(
                authorName = info?.first ?: p.authorName,
                authorHandle = info?.second ?: p.authorHandle,
                authorAvatar = info?.third ?: p.authorAvatar,
                isAuthorVerified = p.userId in verifiedSet,
                isAuthorFollowing = p.userId in followingSet,
                likesCount = likesMap[p.id] ?: 0L,
                commentsCount = commentsMap[p.id] ?: 0L,
                repostsCount = repostsMap[p.id] ?: 0L,
                isLiked = p.id in likedByMe,
                isReposted = p.id in repostedByMe
            )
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
            "groups?select=id,name,description,avatar_url" +
                "&and=(or(is_private.eq.false,is_private.is.null),or(name.ilike.$encPattern,description.ilike.$encPattern))&limit=15"
        )
        if (!res.ok) return emptyList()
        return parseGroups(NativeSupabaseApi.parseJsonArray(res.body))
    }

    private fun parseGroups(arr: JSONArray): List<SearchGroupItem> {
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
    // endregion

    // region Actions (Follow, Like, Repost)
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

    suspend fun toggleLike(postId: String, postType: String, currentlyLiked: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Sign in to like posts"))
        }
        val uid = myIds.first()
        if (currentlyLiked) {
            val del = api.delete("reactions?user_id=in.(${myIds.joinToString(",")})&content_id=eq.$postId&reaction_type=eq.love")
            if (del.ok) Result.success(false) else Result.failure(IllegalStateException("Could not remove like"))
        } else {
            val cType = if (postType.equals("post", true)) "user_post" else postType.ifBlank { "user_post" }
            val r = api.post(
                "reactions",
                JSONObject()
                    .put("user_id", uid)
                    .put("content_id", postId)
                    .put("content_type", cType)
                    .put("reaction_type", "love"),
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (r.ok) Result.success(true) else Result.failure(IllegalStateException("Could not like post"))
        }
    }

    suspend fun toggleRepost(postId: String, currentlyReposted: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Sign in to repost"))
        }
        val uid = myIds.first()
        if (currentlyReposted) {
            val del = api.delete("reposts?user_id=in.(${myIds.joinToString(",")})&post_id=eq.$postId")
            if (del.ok) Result.success(false) else Result.failure(IllegalStateException("Could not undo repost"))
        } else {
            val r = api.post(
                "reposts",
                JSONObject().put("user_id", uid).put("post_id", postId),
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (r.ok) Result.success(true) else Result.failure(IllegalStateException("Could not repost"))
        }
    }
    // endregion
}
