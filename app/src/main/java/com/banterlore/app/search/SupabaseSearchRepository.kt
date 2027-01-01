package com.banterlore.app.search

import android.content.Context
import android.util.Log
import com.banterlore.app.chat.GroupChatUiState
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class SupabaseSearchRepository(private val context: Context) {

    private val api = NativeSupabaseApi(context)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val catalogHttp = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val TAG = "SupabaseSearchRepo"
        private const val PREFS_NAME = "banterlore_search_prefs"
        private const val KEY_RECENT_PREFIX = "recent_searches_json_"
        private const val MAX_RECENT = 12
        private const val POST_SELECT =
            "id,user_id,post_type,caption,video_url,media_url,media_urls,audio_url,thumbnail_url,bg_color,created_at,views_count,likes_count,comments_count,shares_count,moderation_status"
        private const val PEOPLE_SELECT_FULL =
            "id,user_id,display_name,username,avatar_url,bio,is_public,is_verified,is_artist,apple_music_artist_id,primary_domain,specializations"
        private const val PEOPLE_SELECT_MIN =
            "id,user_id,display_name,username,avatar_url"
        private const val SONG_SELECT_PRIMARY =
            "id,user_id,title,artist_name,style,genre,caption,image_url,cover_art_url,audio_url,plays_count"
        private const val SONG_SELECT_FALLBACK =
            "id,user_id,title,artist_name,cover_art_url,image_url,audio_url,plays_count"
        private const val SONG_SELECT_MIN =
            "id,user_id,title,artist_name,style,caption,image_url,cover_art_url,audio_url"

        private val PLACEHOLDER_NAMES = setOf(
            "user", "users", "anonymous", "banterlore member", "banterlore_member",
            "banterlore user", "banterlore_user", "member", "creator", "live creator",
            "banterlore creator", "banterlore_creator", "banterlore artist", "banterlore_artist",
            "loading", "loading...", "unknown", "guest", "someone", "null", "undefined"
        )
        private val NOISE_WORDS = setOf(
            "hi", "hii", "hello", "hey", "world", "test", "testing", "the", "and", "for", "that",
            "with", "this", "from", "your", "have", "just", "all", "are", "you", "not", "but",
            "can", "out", "now", "new", "one", "get", "our", "has", "was", "who", "how", "why",
            "when", "where", "what", "will", "too", "yes", "nah", "lol", "omg", "ok", "okay"
        )
        private const val CACHE_TTL_MS = 3 * 60_000L
        @Volatile private var cachedDiscovery: SearchDiscoveryBundle? = null
        @Volatile private var cachedDiscoveryPosts: List<SearchPostItem> = emptyList()
        @Volatile private var cachedDiscoveryPool: List<SearchPostItem> = emptyList()
        @Volatile private var cachedDiscoverySeed: Long = 0L
        @Volatile private var cachedAtMs: Long = 0L
        @Volatile private var cachedDiscoveryAccountScope: String = ""
        @Volatile private var cachedDiscoveryPoolAccountScope: String = ""
        @Volatile private var cachedDiscoveryPostsAccountScope: String = ""
        @Volatile private var cachedDiscoveryPreferenceRevision: Long = -1L

        @JvmStatic
        fun resolveRecentSearchesPrefsKey(userId: String?): String =
            KEY_RECENT_PREFIX + (userId?.trim()?.takeIf { it.isNotEmpty() } ?: "anon")
    }

    private fun currentAccountScope(): String =
        api.currentUserId()?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"

    private fun recentSearchesPrefsKey(): String = resolveRecentSearchesPrefsKey(api.currentUserId())

    fun getCachedDiscovery(): SearchDiscoveryBundle? =
        cachedDiscovery?.takeIf {
            cachedDiscoveryAccountScope == currentAccountScope() &&
                System.currentTimeMillis() - cachedAtMs < CACHE_TTL_MS
        }

    fun getCachedDiscoveryPosts(): List<SearchPostItem> {
        val seed = com.banterlore.app.feed.FeedRotationManager.getSessionSeed()
        return if (cachedDiscoveryPostsAccountScope == currentAccountScope() &&
            cachedDiscoverySeed == seed && cachedDiscoveryPreferenceRevision == com.banterlore.app.feed.FeedRotationManager.getPreferenceRevision() && System.currentTimeMillis() - cachedAtMs < CACHE_TTL_MS
        ) {
            cachedDiscoveryPosts
        } else {
            emptyList()
        }
    }

    fun currentUserId(): String? = api.currentUserId()
    fun isAuthenticated(): Boolean = api.isAuthenticated()

    // region JSON & Name Helpers
    private fun cleanJsonStr(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.optString(key, "").trim()
        return if (raw.equals("null", ignoreCase = true) || raw.equals("undefined", ignoreCase = true)) {
            ""
        } else {
            raw
        }
    }

    private fun isPlaceholderName(value: String?): Boolean {
        val cleaned = value?.trim()?.trimStart('@')?.lowercase().orEmpty()
        if (cleaned.isEmpty()) return true
        if (cleaned in PLACEHOLDER_NAMES) return true
        return !cleaned.any { it.isLetterOrDigit() }
    }

    private fun cleanDisplayName(displayName: String?, username: String?, fallback: String = "BanterLore Member"): String {
        val dn = displayName?.trim().orEmpty()
        if (!isPlaceholderName(dn)) return dn
        val un = username?.trim()?.trimStart('@').orEmpty()
        if (!isPlaceholderName(un)) return un
        return fallback
    }

    private fun resolveMediaUrl(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", true) || clean.equals("undefined", true)) return null
        return when {
            clean.startsWith("http://") || clean.startsWith("https://") -> clean
            clean.startsWith("/") -> "${api.supabaseUrl.trimEnd('/')}$clean"
            clean.contains("/") -> "${api.supabaseUrl.trimEnd('/')}/storage/v1/object/public/$clean"
            else -> null
        }
    }

    private fun sanitizeIlikeTerm(raw: String): String =
        raw.trim().replace(",", " ").replace("(", "").replace(")", "").replace("*", "")

    private fun buildInList(ids: Collection<String>): String =
        ids.map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("null", true) }
            .distinct()
            .joinToString(",")
    // endregion

    // region Recent Searches
    private fun readRecentSearches(key: String): List<String> {
        return try {
            val raw = prefs.getString(key, null) ?: return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length())
                .mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() && !s.equals("null", true) } }
                .take(MAX_RECENT)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getRecentSearches(): List<String> = readRecentSearches(recentSearchesPrefsKey())

    fun saveRecentSearch(term: String): List<String> {
        val clean = term.trim()
        val key = recentSearchesPrefsKey()
        if (clean.isEmpty()) return readRecentSearches(key)
        val updated = (listOf(clean) + readRecentSearches(key).filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_RECENT)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
        return updated
    }

    fun clearRecentSearches() {
        prefs.edit().remove(recentSearchesPrefsKey()).apply()
    }
    // endregion

    // region Discovery (Trending Words + Live Streams + Public Groups + Infinite Feed)
    suspend fun loadDiscovery(): SearchDiscoveryBundle = withContext(Dispatchers.IO) {
        val accountScope = currentAccountScope()
        val recentSearches = getRecentSearches()
        coroutineScope {
            val trendingDef = async { loadQualityTrendingWords() }
            val groupsDef = async { loadTrendingGroups() }
            val liveDef = async { fetchLiveStreams("") }
            val membersDef = async {
                api.countExact("public_profiles?select=id")
                    ?: api.countExact("profiles?select=id")
                    ?: 0L
            }
            val bundle = SearchDiscoveryBundle(
                trendingWords = trendingDef.await(),
                groups = groupsDef.await(),
                liveStreams = liveDef.await(),
                recentSearches = if (currentAccountScope() == accountScope) recentSearches else getRecentSearches(),
                totalMemberCount = membersDef.await()
            )
            if (currentAccountScope() == accountScope) {
                cachedDiscovery = bundle
                cachedDiscoveryAccountScope = accountScope
                cachedAtMs = System.currentTimeMillis()
            }
            bundle
        }
    }

    private suspend fun loadQualityTrendingWords(): List<TrendingTopic> {
        val raw = mutableListOf<TrendingTopic>()

        coroutineScope {
            val tagsDef = async { api.get("hashtags?select=tag,usage_count&order=usage_count.desc&limit=18") }
            val recentCapsDef = async {
                api.get("user_posts?select=caption,views_count&or=(moderation_status.neq.deleted,moderation_status.is.null)&order=views_count.desc&limit=40")
            }
            val songsDef = async {
                api.get("posted_songs?select=title,style,plays_count&or=(is_active.eq.true,is_active.is.null)&audio_url=not.is.null&order=plays_count.desc&limit=10")
            }

            // Clean words from captions (matching old Search's "Suggested for You" chips)
            recentCapsDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                val tagFreq = HashMap<String, Long>()
                val wordFreq = LinkedHashMap<String, Long>()
                val tagRegex = Regex("#([a-zA-Z0-9_]{3,24})")
                val wordSplitRegex = Regex("[^a-zA-Z0-9]+")
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val cap = cleanJsonStr(o, "caption")
                    if (cap.isEmpty()) continue
                    val weight = 1L + (o.optLong("views_count", 0L) / 20L).coerceAtMost(10L)
                    tagRegex.findAll(cap).forEach { m ->
                        val t = "#${m.groupValues[1].lowercase()}"
                        tagFreq[t] = (tagFreq[t] ?: 0L) + weight
                    }
                    val noTags = cap.replace(tagRegex, " ").replace(Regex("https?://\\S+"), " ")
                    noTags.split(wordSplitRegex).forEach { token ->
                        val w = token.trim().lowercase()
                        if (w.length in 4..18 && w.any { it.isLetter() } && w !in NOISE_WORDS) {
                            wordFreq[w] = (wordFreq[w] ?: 0L) + weight
                        }
                    }
                }
                wordFreq.entries
                    .sortedByDescending { it.value }
                    .take(8)
                    .forEach { (w, score) -> raw.add(TrendingTopic(w, score + 10L, false)) }
                tagFreq.entries
                    .sortedByDescending { it.value }
                    .take(10)
                    .forEach { (k, v) -> raw.add(TrendingTopic(k, v, true)) }
            }

            tagsDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val name = cleanJsonStr(o, "tag").removePrefix("#")
                    if (name.length >= 3) raw.add(TrendingTopic("#$name", o.optLong("usage_count", 0L), true))
                }
            }

            songsDef.await().takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val style = cleanJsonStr(o, "style")
                    if (style.length in 3..22) raw.add(TrendingTopic(style.lowercase(), 2L + o.optLong("plays_count", 0L), false))
                    val title = cleanJsonStr(o, "title")
                    if (title.length in 3..24) raw.add(TrendingTopic(title, 1L + o.optLong("plays_count", 0L), false))
                }
            }
        }

        val deduped = raw
            .filter { it.label.removePrefix("#").trim().length >= 3 }
            .distinctBy { it.label.removePrefix("#").lowercase() }
        val highQuality = deduped.filter { it.label.removePrefix("#").lowercase() !in NOISE_WORDS }
        val chosen = if (highQuality.size >= 4) highQuality else deduped
        return chosen.sortedByDescending { it.count }.take(14)
    }

    private suspend fun loadTrendingGroups(): List<SearchGroupItem> {
        // Never broaden discovery to an ambiguous privacy state if a query fallback is needed.
        var res = api.get(
            "groups?select=id,name,description,avatar_url,image_url,is_private,is_public,created_by,created_at,group_members(user_id)" +
                "&is_private=eq.false&is_public=eq.true&order=created_at.desc&limit=60"
        )
        if (!res.ok) {
            res = api.get(
                "groups?select=id,name,description,avatar_url,image_url,is_private,is_public,created_by,group_members(user_id)" +
                    "&is_private=eq.false&is_public=eq.true&limit=40"
            )
        }
        if (!res.ok) {
            Log.w(TAG, "loadTrendingGroups failed (${res.code}): ${res.body.take(180)}")
            return emptyList()
        }

        val rows = NativeSupabaseApi.parseJsonArray(res.body)
        val parsed = parseGroupsWithState(rows)
            .filter { group ->
                !group.isMember &&
                    !group.hasPendingJoinRequest &&
                    GroupRecommendationRanker.isPubliclyDiscoverable(
                        isPrivate = group.isPrivate,
                        isPublic = rows.findGroupPublicFlag(group.id)
                    )
            }
        if (parsed.isEmpty()) return emptyList()

        val friendIdentities = loadMutualFollowIds()
        val activityCounts = loadRecentPublicGroupActivityCounts()
        val signals = HashMap<String, GroupRecommendationRanker.Signals>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val groupId = cleanJsonStr(row, "id")
            if (groupId.isBlank()) continue
            // Treat missing public flags as non-discoverable: privacy must fail closed.
            if (!GroupRecommendationRanker.isPubliclyDiscoverable(
                    isPrivate = row.optBoolean("is_private", false),
                    isPublic = row.optBoolean("is_public", false)
                )) continue
            val members = row.optJSONArray("group_members")
            val memberIds = (0 until (members?.length() ?: 0)).mapNotNull { index ->
                members?.optJSONObject(index)?.let { cleanJsonStr(it, "user_id").takeIf(String::isNotBlank) }
            }
            val createdAt = cleanJsonStr(row, "created_at")
            val createdMs = runCatching { java.time.OffsetDateTime.parse(createdAt).toInstant().toEpochMilli() }.getOrDefault(0L)
            val ageHours = if (createdMs > 0L) ((System.currentTimeMillis() - createdMs).coerceAtLeast(0L) / 3_600_000.0) else 24.0 * 30.0
            signals[groupId] = GroupRecommendationRanker.Signals(
                friendMemberCount = GroupRecommendationRanker.countMutualFriendMembers(
                    memberIds = memberIds,
                    mutualFriendIds = friendIdentities.canonicalIds,
                    canonicalByAlias = friendIdentities.canonicalByAlias
                ),
                recentActivityCount = activityCounts[groupId] ?: 0,
                memberCount = maxOf(row.optInt("member_count", 0), members?.length() ?: 0, 1),
                ageHours = ageHours
            )
        }

        return parsed.filter { it.id in signals }.map { group ->
            val signal = signals[group.id] ?: GroupRecommendationRanker.Signals()
            group.copy(
                friendMemberCount = signal.friendMemberCount,
                recentActivityCount = signal.recentActivityCount,
                recommendationReason = GroupRecommendationRanker.reason(
                    signal.friendMemberCount, signal.recentActivityCount, signal.memberCount
                )
            )
        }.sortedByDescending { group ->
            val signal = signals[group.id] ?: GroupRecommendationRanker.Signals()
            GroupRecommendationRanker.score(signal)
        }.take(16)
    }

    private data class FriendIdentitySet(
        val canonicalIds: Set<String> = emptySet(),
        val canonicalByAlias: Map<String, String> = emptyMap()
    )

    // BanterLore defines friends as mutual follows (the same relationship used by Chats).
    private suspend fun loadMutualFollowIds(): FriendIdentitySet {
        val myIds = api.getMyAllIds().filter(String::isNotBlank).distinct()
        if (myIds.isEmpty()) return FriendIdentitySet()
        val inList = buildInList(myIds)
        val outgoing = api.get("follows?select=following_id&follower_id=in.($inList)&limit=1000")
        val incoming = api.get("follows?select=follower_id&following_id=in.($inList)&limit=1000")
        if (!outgoing.ok || !incoming.ok) return FriendIdentitySet()
        val following = NativeSupabaseApi.parseJsonArray(outgoing.body).let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanJsonStr(o, "following_id") } }.toSet()
        }
        val followers = NativeSupabaseApi.parseJsonArray(incoming.body).let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanJsonStr(o, "follower_id") } }.toSet()
        }
        val aliases = (following + followers + myIds).filter(String::isNotBlank).distinct()
        val aliasFilter = buildInList(aliases)
        var profileRows = api.get(
            "public_profiles?select=id,user_id&or=(id.in.($aliasFilter),user_id.in.($aliasFilter))"
        )
        if (!profileRows.ok) {
            profileRows = api.get(
                "profiles?select=id,user_id&or=(id.in.($aliasFilter),user_id.in.($aliasFilter))"
            )
        }
        val canonicalByAlias = HashMap<String, String>()
        if (profileRows.ok) {
            val rows = NativeSupabaseApi.parseJsonArray(profileRows.body)
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = cleanJsonStr(row, "id")
                val userId = cleanJsonStr(row, "user_id")
                if (userId.isNotBlank()) {
                    canonicalByAlias[userId] = userId
                    if (id.isNotBlank()) canonicalByAlias[id] = userId
                }
            }
        }
        fun canonicalize(ids: Set<String>) = ids.map { canonicalByAlias[it] ?: it }.toSet()
        val mutualCanonical = canonicalize(following).intersect(canonicalize(followers)) -
            canonicalize(myIds.toSet())
        return FriendIdentitySet(
            canonicalIds = mutualCanonical,
            canonicalByAlias = canonicalByAlias
        )
    }

    private fun JSONArray.findGroupPublicFlag(groupId: String): Boolean {
        for (index in 0 until length()) {
            val row = optJSONObject(index) ?: continue
            if (cleanJsonStr(row, "id") == groupId) return row.optBoolean("is_public", false)
        }
        return false
    }

    // group_messages RLS exposes only public-group messages to discovery callers.
    private suspend fun loadRecentPublicGroupActivityCounts(): Map<String, Int> {
        val result = api.get("group_messages?select=group_id,created_at&order=created_at.desc&limit=500")
        if (!result.ok) return emptyMap()
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        val counts = HashMap<String, Int>()
        val rows = NativeSupabaseApi.parseJsonArray(result.body)
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val groupId = cleanJsonStr(row, "group_id")
            val createdAt = cleanJsonStr(row, "created_at")
            val createdMs = runCatching { java.time.OffsetDateTime.parse(createdAt).toInstant().toEpochMilli() }.getOrDefault(0L)
            if (groupId.isNotBlank() && createdMs >= cutoff) counts[groupId] = (counts[groupId] ?: 0) + 1
        }
        return counts
    }

    private fun isFreshPost(createdAt: String): Boolean {
        if (createdAt.isBlank()) return false
        return try {
            val clean = createdAt.substringBefore(".").substringBefore("+").substringBefore("Z")
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val parsed = fmt.parse(clean) ?: return false
            (System.currentTimeMillis() - parsed.time) in 0L..(48L * 3_600_000L)
        } catch (_: Exception) {
            false
        }
    }

    private fun rankDiscoveryPool(items: List<SearchPostItem>, seed: Long): List<SearchPostItem> =
        com.banterlore.app.feed.FeedRotationManager.rankAndSpace(
            context = context,
            items = items,
            itemType = "post",
            getId = { it.id },
            getCreatorId = { it.userId },
            getCreatedAtIso = { it.createdAt },
            getViewsCount = { it.viewsCount },
            getLikesCount = { it.likesCount },
            seedOverride = seed,
            getAffinityScore = { post ->
                (if (post.isAuthorFollowing) 2.8 else 0.0) +
                    (if (post.isLiked) 1.6 else 0.0) +
                    (if (post.isReposted) 1.0 else 0.0)
            },
            getTopicTags = { com.banterlore.app.feed.FeedPreferenceScoring.extractContentTopics(it.caption) },
            getCommentsCount = { it.commentsCount },
            getRepostsCount = { maxOf(it.repostsCount, it.sharesCount) }
        )

    suspend fun loadDiscoveryFeedPage(offset: Int, limit: Int = 10): List<SearchPostItem> = withContext(Dispatchers.IO) {
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceAtLeast(1)
        val seed = com.banterlore.app.feed.FeedRotationManager.getSessionSeed()
        val preferenceRevision = com.banterlore.app.feed.FeedRotationManager.getPreferenceRevision()
        val accountScope = currentAccountScope()

        // Smooth in-session pagination, but rerank only unseen candidates when feedback changes.
        if (safeOffset > 0 && cachedDiscoveryPoolAccountScope == accountScope && cachedDiscoverySeed == seed && cachedDiscoveryPool.isNotEmpty() && safeOffset < cachedDiscoveryPool.size) {
            if (cachedDiscoveryPreferenceRevision != preferenceRevision) {
                val alreadyServed = cachedDiscoveryPool.take(safeOffset)
                val remainingPool = cachedDiscoveryPool.drop(safeOffset)
                cachedDiscoveryPool = alreadyServed + rankDiscoveryPool(remainingPool, seed)
                cachedDiscoveryPreferenceRevision = preferenceRevision
            }
            val slice = cachedDiscoveryPool.subList(safeOffset, minOf(safeOffset + safeLimit, cachedDiscoveryPool.size)).toList()
            return@withContext hydratePostsFull(slice)
        }

        val rawPosts = if (safeOffset == 0 || cachedDiscoverySeed != seed || cachedDiscoveryPoolAccountScope != accountScope) {
            val pool = coroutineScope {
                val trendDef = async {
                    api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=views_count.desc,created_at.desc&limit=25"
                    )
                }
                val newDef = async {
                    api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=created_at.desc&limit=45"
                    )
                }
                val fairDef = async {
                    api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=views_count.asc,created_at.desc&limit=25"
                    )
                }
                val merged = LinkedHashMap<String, SearchPostItem>()
                val tList = trendDef.await().takeIf { it.ok }?.let { parsePosts(NativeSupabaseApi.parseJsonArray(it.body)) }.orEmpty()
                val nList = newDef.await().takeIf { it.ok }?.let { parsePosts(NativeSupabaseApi.parseJsonArray(it.body)) }.orEmpty()
                val fList = fairDef.await().takeIf { it.ok }?.let { parsePosts(NativeSupabaseApi.parseJsonArray(it.body)) }.orEmpty()
                tList.forEach { merged.putIfAbsent(it.id, it.copy(discoveryBadge = "TRENDING")) }
                nList.forEach {
                    val badge = if (isFreshPost(it.createdAt)) "NEW" else "TRENDING"
                    merged.putIfAbsent(it.id, it.copy(discoveryBadge = badge))
                }
                fList.forEach {
                    val badge = if (isFreshPost(it.createdAt)) "NEW" else null
                    merged.putIfAbsent(it.id, it.copy(discoveryBadge = badge))
                }
                merged.values.toList()
            }

            val rankedPool = rankDiscoveryPool(pool, seed)
            if (currentAccountScope() == accountScope) {
                cachedDiscoveryPool = rankedPool
                cachedDiscoverySeed = seed
                cachedDiscoveryPoolAccountScope = accountScope
                cachedDiscoveryPreferenceRevision = preferenceRevision
            }
            rankedPool.take(safeLimit)
        } else {
            val res = api.get(
                "user_posts?select=$POST_SELECT" +
                    "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                    "&order=created_at.desc&limit=${safeLimit * 2}&offset=$safeOffset"
            )
            var list = if (res.ok) parsePosts(NativeSupabaseApi.parseJsonArray(res.body)) else emptyList()
            if (list.isEmpty()) {
                val count = api.countExact("user_posts?select=id&or=(moderation_status.neq.deleted,moderation_status.is.null)") ?: 0L
                if (count > 0L) {
                    val wrappedOffset = (safeOffset % count.toInt().coerceAtLeast(1)).coerceAtLeast(0)
                    val wrapOrder = if ((safeOffset / safeLimit) % 2 == 0) "views_count.desc,created_at.desc" else "views_count.asc,created_at.desc"
                    val wrapRes = api.get(
                        "user_posts?select=$POST_SELECT" +
                            "&or=(moderation_status.neq.deleted,moderation_status.is.null)" +
                            "&order=$wrapOrder&limit=${safeLimit * 2}&offset=$wrappedOffset"
                    )
                    if (wrapRes.ok) {
                        list = parsePosts(NativeSupabaseApi.parseJsonArray(wrapRes.body))
                    }
                }
            }
            val badged = list.map { item ->
                val badge = when {
                    isFreshPost(item.createdAt) -> "NEW"
                    item.viewsCount >= 5L -> "TRENDING"
                    else -> null
                }
                item.copy(discoveryBadge = badge)
            }
            com.banterlore.app.feed.FeedRotationManager.rankAndSpace(
                context = context,
                items = badged,
                itemType = "post",
                getId = { it.id },
                getCreatorId = { it.userId },
                getCreatedAtIso = { it.createdAt },
                getViewsCount = { it.viewsCount },
                getLikesCount = { it.likesCount },
                seedOverride = seed,
                getAffinityScore = { post ->
                    (if (post.isAuthorFollowing) 2.8 else 0.0) +
                        (if (post.isLiked) 1.6 else 0.0) +
                        (if (post.isReposted) 1.0 else 0.0)
                },
                getTopicTags = { com.banterlore.app.feed.FeedPreferenceScoring.extractContentTopics(it.caption) },
                getCommentsCount = { it.commentsCount },
                getRepostsCount = { maxOf(it.repostsCount, it.sharesCount) }
            ).take(safeLimit)
        }
        val hydrated = hydratePostsFull(rawPosts)
        if (safeOffset == 0 && hydrated.isNotEmpty() && currentAccountScope() == accountScope) {
            cachedDiscoveryPosts = hydrated
            cachedDiscoveryPostsAccountScope = accountScope
            cachedDiscoveryPreferenceRevision = com.banterlore.app.feed.FeedRotationManager.getPreferenceRevision()
            cachedAtMs = System.currentTimeMillis()
        }
        hydrated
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
        val lower = q.removePrefix("#").removePrefix("@").lowercase()
        val cleanTextPat = sanitizeIlikeTerm(q.removePrefix("#").removePrefix("@"))
        if (cleanTextPat.isBlank()) return@withContext emptyList()
        val encPat = api.enc("*$cleanTextPat*")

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

        if (lower.isNotEmpty()) {
            coroutineScope {
                val usersDef = async {
                    var res = api.get(
                        "public_profiles?select=id,user_id,username,display_name,avatar_url" +
                            "&or=(display_name.ilike.$encPat,username.ilike.$encPat)&limit=5"
                    )
                    if (!res.ok) {
                        res = api.get(
                            "profiles?select=id,user_id,username,display_name,avatar_url" +
                                "&or=(display_name.ilike.$encPat,username.ilike.$encPat)&limit=5"
                        )
                    }
                    if (res.ok) NativeSupabaseApi.parseJsonArray(res.body) else JSONArray()
                }
                val songsDef = async {
                    var res = api.get(
                        "posted_songs?select=id,title,artist_name,style,image_url,cover_art_url" +
                            "&and=(or(is_active.eq.true,is_active.is.null),or(title.ilike.$encPat,artist_name.ilike.$encPat,style.ilike.$encPat))" +
                            "&audio_url=not.is.null&limit=3"
                    )
                    if (!res.ok) {
                        res = api.get(
                            "posted_songs?select=id,title,artist_name,image_url,cover_art_url" +
                                "&and=(or(is_active.eq.true,is_active.is.null),or(title.ilike.$encPat,artist_name.ilike.$encPat))" +
                                "&audio_url=not.is.null&limit=3"
                        )
                    }
                    if (!res.ok) {
                        res = api.get(
                            "posted_songs?select=id,title,style,image_url,cover_art_url" +
                                "&and=(or(is_active.eq.true,is_active.is.null),or(title.ilike.$encPat,style.ilike.$encPat))" +
                                "&audio_url=not.is.null&limit=3"
                        )
                    }
                    if (res.ok) NativeSupabaseApi.parseJsonArray(res.body) else JSONArray()
                }

                val uArr = usersDef.await()
                for (i in 0 until uArr.length()) {
                    val o = uArr.optJSONObject(i) ?: continue
                    val uid = cleanJsonStr(o, "user_id").ifBlank { cleanJsonStr(o, "id") }
                    val un = cleanJsonStr(o, "username").trimStart('@')
                    val rawDn = cleanJsonStr(o, "display_name")
                    if (isPlaceholderName(rawDn) && isPlaceholderName(un)) continue
                    val dn = cleanDisplayName(rawDn, un)
                    val av = resolveMediaUrl(cleanJsonStr(o, "avatar_url"))
                    val cleanUn = if (!isPlaceholderName(un)) un else ""
                    out.add(
                        SearchSuggestionItem(
                            id = "u_${uid.ifBlank { cleanUn.ifBlank { dn } }}",
                            query = cleanUn.ifBlank { dn },
                            title = dn,
                            subtitle = if (cleanUn.isNotBlank()) "@$cleanUn" else "BanterLore",
                            avatarUrl = av,
                            kind = SuggestionKind.USER,
                            targetId = uid.ifBlank { null }
                        )
                    )
                }

                val sArr = songsDef.await()
                for (i in 0 until sArr.length()) {
                    val o = sArr.optJSONObject(i) ?: continue
                    val id = cleanJsonStr(o, "id")
                    val title = cleanJsonStr(o, "title")
                    if (title.isBlank()) continue
                    val artist = cleanJsonStr(o, "artist_name").ifBlank {
                        cleanJsonStr(o, "style").ifBlank { "Song" }
                    }
                    val cover = resolveMediaUrl(cleanJsonStr(o, "image_url").ifBlank { cleanJsonStr(o, "cover_art_url") })
                    out.add(
                        SearchSuggestionItem(
                            id = "s_$id",
                            query = title,
                            title = title,
                            subtitle = "Song • $artist",
                            avatarUrl = cover,
                            kind = SuggestionKind.SONG,
                            targetId = id.ifBlank { null }
                        )
                    )
                }
            }
        }
        out.distinctBy { "${it.kind}_${it.query.lowercase()}" }.take(8)
    }
    // endregion

    // region Full Search Execution (Exact Parity with Web Search)
    suspend fun searchAll(rawQuery: String): Result<SearchResultsBundle> = withContext(Dispatchers.IO) {
        val q = rawQuery.trim()
        if (q.isBlank()) return@withContext Result.success(SearchResultsBundle())

        val cleanQuery = sanitizeIlikeTerm(q.removePrefix("#").removePrefix("@"))
        if (cleanQuery.isBlank()) return@withContext Result.success(SearchResultsBundle())

        val encPattern = api.enc("*$cleanQuery*")

        try {
            coroutineScope {
                val peopleDef = async { fetchPeople(encPattern, cleanQuery) }
                val songsDef = async { fetchSongs(encPattern, cleanQuery) }
                val hashtagsDef = async { fetchHashtags(encPattern) }
                val soundsDef = async { fetchSounds(encPattern) }
                // Exact invite link/code search is the only way a non-member
                // can find a private group; ordinary search is public-only.
                val inviteCode = GroupChatUiState.extractInviteCode(q)
                val groupsDef = async {
                    if (inviteCode != null) fetchGroupByExactInvite(inviteCode)
                    else fetchGroups(cleanQuery)
                }
                val catalogDef = async { fetchCatalogSongs(cleanQuery) }

                val peopleOutcome = peopleDef.await()
                val people = peopleOutcome.items
                val matchedUserIds = people
                    .flatMap { listOf(it.userId, it.profileId) }
                    .filter { it.isNotBlank() }
                    .distinct()

                val dbHashtags = hashtagsDef.await()
                val postsOutcomeDef = async { fetchPosts(encPattern, cleanQuery, matchedUserIds, dbHashtags.map { it.id }) }
                val extraArtistSongsDef = async {
                    if (matchedUserIds.isNotEmpty()) fetchSongsByUsers(matchedUserIds) else emptyList()
                }
                val liveDef = async { fetchLiveStreams(cleanQuery, matchedUserIds.toSet()) }

                val postsOutcome = postsOutcomeDef.await()
                val baseSongs = songsDef.await()
                val extraSongs = extraArtistSongsDef.await()
                val mergedSongs = LinkedHashMap<String, SearchSongItem>()
                (baseSongs.items + extraSongs).forEach { mergedSongs.putIfAbsent(it.id, it) }

                val sounds = soundsDef.await()
                val groups = groupsDef.await()
                val normalizedSongTitles = mergedSongs.values.map {
                    it.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                }.filter { it.length >= 3 }
                val catalogSongs = catalogDef.await().filterNot { cat ->
                    val normCat = cat.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                    normCat.length >= 3 && normalizedSongTitles.any { t -> t == normCat || normCat.startsWith(t) || t.startsWith(normCat) }
                }
                val liveStreams = liveDef.await()

                val allPrimaryFailed = !peopleOutcome.ok && !postsOutcome.ok && !baseSongs.ok
                if (allPrimaryFailed) {
                    val reason = listOfNotNull(peopleOutcome.error, postsOutcome.error, baseSongs.error)
                        .firstOrNull()
                        ?: "Could not reach search service. Please check your connection and try again."
                    return@coroutineScope Result.failure(IllegalStateException(reason))
                }

                // Derive matching #hashtags from matched posts when the hashtags table is empty
                val hashtags = if (dbHashtags.isNotEmpty()) {
                    dbHashtags
                } else {
                    val tagRegex = Regex("#([a-zA-Z0-9_]{2,32})")
                    val freq = LinkedHashMap<String, Long>()
                    val lowerQ = cleanQuery.lowercase()
                    postsOutcome.items.forEach { p ->
                        tagRegex.findAll(p.caption).forEach { m ->
                            val tag = m.groupValues[1].lowercase()
                            if (tag.contains(lowerQ)) {
                                freq[tag] = (freq[tag] ?: 0L) + 1L
                            }
                        }
                    }
                    freq.entries
                        .sortedByDescending { it.value }
                        .take(15)
                        .map { (tag, count) -> SearchHashtagItem(id = "cap_$tag", name = tag, useCount = count) }
                }

                // Mix song posts matching the query into Posts just like the old search
                val songPosts = mergedSongs.values
                    .filter {
                        it.title.contains(cleanQuery, ignoreCase = true) ||
                            it.artistName.contains(cleanQuery, ignoreCase = true) ||
                            (it.artistUserId != null && it.artistUserId in matchedUserIds)
                    }
                    .take(12)
                    .map { s ->
                        SearchPostItem(
                            id = s.id,
                            userId = s.artistUserId.orEmpty(),
                            postType = "song",
                            caption = s.title,
                            thumbnailUrl = s.coverUrl,
                            mediaUrl = s.coverUrl,
                            audioUrl = s.audioUrl,
                            artistName = s.artistName,
                            authorName = s.artistName,
                            createdAt = ""
                        )
                    }

                val verifiedSongArtistIds = people
                    .filter { it.isVerified || it.isArtist }
                    .flatMap { listOf(it.userId, it.profileId) }
                    .filter { it.isNotBlank() }
                    .toHashSet()
                val songUids = mergedSongs.values.mapNotNull { it.artistUserId?.takeIf { u -> u.isNotBlank() } }.distinct()
                val missingVerifiedSongUids = songUids.filter { it !in verifiedSongArtistIds }
                if (missingVerifiedSongUids.isNotEmpty()) {
                    val inSU = buildInList(missingVerifiedSongUids.take(40))
                    val vbRes = api.get("verification_badges?select=user_id&user_id=in.($inSU)")
                    if (vbRes.ok) {
                        val arr = NativeSupabaseApi.parseJsonArray(vbRes.body)
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { verifiedSongArtistIds.add(cleanJsonStr(it, "user_id")) }
                        }
                    }
                    val ppRes = api.get("public_profiles?select=id,user_id,is_verified,is_artist&or=(user_id.in.($inSU),id.in.($inSU))")
                    if (ppRes.ok) {
                        val arr = NativeSupabaseApi.parseJsonArray(ppRes.body)
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            if (o.optBoolean("is_verified", false) || o.optBoolean("is_artist", false)) {
                                cleanJsonStr(o, "user_id").takeIf { it.isNotBlank() }?.let { verifiedSongArtistIds.add(it) }
                                cleanJsonStr(o, "id").takeIf { it.isNotBlank() }?.let { verifiedSongArtistIds.add(it) }
                            }
                        }
                    }
                }
                val finalSongs = mergedSongs.values.map { song ->
                    if (!song.isArtistVerified && song.artistUserId != null && song.artistUserId in verifiedSongArtistIds) {
                        song.copy(isArtistVerified = true)
                    } else song
                }

                val hydratedPosts = hydratePostsFull(
                    (postsOutcome.items + songPosts).distinctBy { it.id }
                )

                Result.success(
                    SearchResultsBundle(
                        people = people,
                        posts = hydratedPosts,
                        songs = finalSongs,
                        catalogSongs = catalogSongs,
                        hashtags = hashtags,
                        sounds = sounds,
                        liveStreams = liveStreams,
                        groups = groups
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "searchAll exception: ${e.message}")
            Result.failure(IllegalStateException(e.message ?: "Search failed. Please try again."))
        }
    }

    private data class QueryOutcome<T>(
        val ok: Boolean,
        val items: List<T>,
        val error: String? = null
    )

    private suspend fun fetchPeople(encPattern: String, cleanQuery: String): QueryOutcome<SearchPerson> {
        val tokens = cleanQuery.split(Regex("\\s+")).filter { it.length >= 3 }.take(3)
        val wordClauses = if (tokens.size >= 2) {
            tokens.flatMap { t ->
                val ep = api.enc("*$t*")
                listOf("display_name.ilike.$ep", "username.ilike.$ep")
            }
        } else emptyList()
        val coreOr = (listOf("display_name.ilike.$encPattern", "username.ilike.$encPattern") + wordClauses).joinToString(",")

        var res = api.get(
            "public_profiles?select=$PEOPLE_SELECT_FULL&or=($coreOr)&limit=30"
        )
        if (!res.ok) {
            Log.w(TAG, "public_profiles full query failed (${res.code}): ${res.body.take(180)}")
            res = api.get(
                "profiles?select=$PEOPLE_SELECT_FULL&or=($coreOr)&limit=30"
            )
        }
        if (!res.ok) {
            res = api.get(
                "public_profiles?select=$PEOPLE_SELECT_MIN&or=($coreOr)&limit=30"
            )
        }
        if (!res.ok) {
            res = api.get(
                "profiles?select=$PEOPLE_SELECT_MIN&or=($coreOr)&limit=30"
            )
        }
        if (!res.ok) {
            Log.w(TAG, "fetchPeople all fallbacks failed (${res.code}): ${res.body.take(180)}")
            return QueryOutcome(
                ok = false,
                items = emptyList(),
                error = NativeSupabaseApi.extractErrorMessage(res.body, "Could not load people (${res.code})")
            )
        }

        val combinedArr = JSONArray()
        val primaryArr = NativeSupabaseApi.parseJsonArray(res.body)
        for (i in 0 until primaryArr.length()) combinedArr.put(primaryArr.opt(i))

        // Best-effort secondary search across bio / primary_domain / niche so searching topics/roles also finds people
        if (cleanQuery.length >= 3) {
            val extraRes = api.get(
                "public_profiles?select=$PEOPLE_SELECT_FULL" +
                    "&or=(bio.ilike.$encPattern,primary_domain.ilike.$encPattern,niche.ilike.$encPattern)" +
                    "&limit=15"
            )
            val useRes = if (extraRes.ok) extraRes else api.get(
                "profiles?select=$PEOPLE_SELECT_FULL" +
                    "&or=(bio.ilike.$encPattern,primary_domain.ilike.$encPattern,niche.ilike.$encPattern)" +
                    "&limit=15"
            )
            if (useRes.ok) {
                val extraArr = NativeSupabaseApi.parseJsonArray(useRes.body)
                for (i in 0 until extraArr.length()) combinedArr.put(extraArr.opt(i))
            }
        }

        val arr = combinedArr
        val raw = mutableListOf<JSONObject>()
        val seenKeys = HashSet<String>()
        val allCandidateIds = LinkedHashSet<String>()

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.has("is_public") && !o.isNull("is_public") && !o.optBoolean("is_public", true)) {
                continue
            }
            val uid = cleanJsonStr(o, "user_id")
            val pid = cleanJsonStr(o, "id")
            val rawDn = cleanJsonStr(o, "display_name")
            val rawUn = cleanJsonStr(o, "username").trimStart('@')
            if (isPlaceholderName(rawDn) && isPlaceholderName(rawUn)) continue
            val dedupeKey = uid.ifBlank { pid }.ifBlank { rawUn.lowercase() }
            if (dedupeKey.isBlank() || !seenKeys.add(dedupeKey)) continue
            raw.add(o)
            if (uid.isNotBlank()) allCandidateIds.add(uid)
            if (pid.isNotBlank()) allCandidateIds.add(pid)
        }

        val myUid = api.currentUserId()
        val followingSet = HashSet<String>()
        val verifiedSet = HashSet<String>()
        val followersMap = HashMap<String, Long>()
        val followingMap = HashMap<String, Long>()
        val subsMap = HashMap<String, Long>()

        if (allCandidateIds.isNotEmpty()) {
            val inList = buildInList(allCandidateIds)
            coroutineScope {
                val myFDef = async {
                    if (!myUid.isNullOrBlank() && api.isAuthenticated()) {
                        api.get("follows?select=following_id&follower_id=eq.$myUid&following_id=in.($inList)")
                    } else null
                }
                val bDef = async { api.get("verification_badges?select=user_id&user_id=in.($inList)") }
                val flrsDef = async { api.get("follows?select=following_id,follower_id&following_id=in.($inList)&limit=1000") }
                val flngDef = async { api.get("follows?select=follower_id,following_id&follower_id=in.($inList)&limit=1000") }
                val subsDef = async { api.get("subscriptions?select=subscribed_to_id&subscribed_to_id=in.($inList)&limit=1000") }

                myFDef.await()?.takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        a.optJSONObject(i)?.let { followingSet.add(cleanJsonStr(it, "following_id")) }
                    }
                }
                bDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        a.optJSONObject(i)?.let { verifiedSet.add(cleanJsonStr(it, "user_id")) }
                    }
                }
                flrsDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val obj = a.optJSONObject(i) ?: continue
                        val target = cleanJsonStr(obj, "following_id")
                        val actor = cleanJsonStr(obj, "follower_id")
                        if (target.isNotBlank() && target != actor) {
                            followersMap[target] = (followersMap[target] ?: 0L) + 1L
                        }
                    }
                }
                flngDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val obj = a.optJSONObject(i) ?: continue
                        val actor = cleanJsonStr(obj, "follower_id")
                        val target = cleanJsonStr(obj, "following_id")
                        if (actor.isNotBlank() && actor != target) {
                            followingMap[actor] = (followingMap[actor] ?: 0L) + 1L
                        }
                    }
                }
                subsDef.await().takeIf { it.ok }?.let { r ->
                    val a = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until a.length()) {
                        val id = a.optJSONObject(i)?.let { cleanJsonStr(it, "subscribed_to_id") }.orEmpty()
                        if (id.isNotBlank()) subsMap[id] = (subsMap[id] ?: 0L) + 1L
                    }
                }
            }
        }

        val items = raw.map { o ->
            val uid = cleanJsonStr(o, "user_id").ifBlank { cleanJsonStr(o, "id") }
            val pid = cleanJsonStr(o, "id")
            val rawUn = cleanJsonStr(o, "username").trimStart('@')
            val cleanUn = if (!isPlaceholderName(rawUn)) rawUn else ""
            val disp = cleanDisplayName(cleanJsonStr(o, "display_name"), cleanUn)
            val specs = o.optJSONArray("specializations")
            val hasVerifiedArtistSpec = if (specs != null) {
                (0 until specs.length()).any { specs.optString(it).equals("Verified Artist", true) }
            } else false
            val isArtist = o.optBoolean("is_artist", false) ||
                cleanJsonStr(o, "apple_music_artist_id").isNotBlank() ||
                cleanJsonStr(o, "primary_domain").equals("Music Artist", true) ||
                hasVerifiedArtistSpec
            val flrsCount = (followersMap[uid] ?: 0L) + (if (pid.isNotBlank() && pid != uid) followersMap[pid] ?: 0L else 0L)
            val flngCount = (followingMap[uid] ?: 0L) + (if (pid.isNotBlank() && pid != uid) followingMap[pid] ?: 0L else 0L)
            val subCount = (subsMap[uid] ?: 0L) + (if (pid.isNotBlank() && pid != uid) subsMap[pid] ?: 0L else 0L)

            SearchPerson(
                userId = uid,
                profileId = pid,
                username = cleanUn,
                displayName = disp,
                avatarUrl = resolveMediaUrl(cleanJsonStr(o, "avatar_url")),
                bio = cleanJsonStr(o, "bio").takeIf { it.isNotBlank() },
                isVerified = uid in verifiedSet || (pid.isNotBlank() && pid in verifiedSet) || o.optBoolean("is_verified", false),
                isArtist = isArtist,
                isFollowing = uid in followingSet || (pid.isNotBlank() && pid in followingSet),
                followersCount = flrsCount,
                followingCount = flngCount,
                subscribersCount = subCount
            )
        }
        return QueryOutcome(ok = true, items = items)
    }

    private suspend fun fetchPosts(
        encPattern: String,
        cleanQuery: String,
        matchedUserIds: List<String>,
        hashtagIds: List<String>
    ): QueryOutcome<SearchPostItem> = coroutineScope {
        val captionDef = async {
            var r = api.get(
                "user_posts?select=$POST_SELECT" +
                    "&and=(or(moderation_status.neq.deleted,moderation_status.is.null),caption.ilike.$encPattern)" +
                    "&order=created_at.desc&limit=35"
            )
            if (!r.ok) {
                Log.w(TAG, "fetchPosts caption primary failed (${r.code}): ${r.body.take(180)}")
                r = api.get(
                    "user_posts?select=id,user_id,post_type,caption,video_url,media_url,media_urls,thumbnail_url,bg_color,created_at" +
                        "&caption=ilike.$encPattern&order=created_at.desc&limit=35"
                )
            }
            val words = cleanQuery.split(Regex("\\s+")).filter { it.length >= 3 }.take(3)
            if (r.ok && NativeSupabaseApi.parseJsonArray(r.body).length() == 0 && words.size >= 2) {
                val wordOr = words.joinToString(",") { "caption.ilike.${api.enc("*$it*")}" }
                val wr = api.get(
                    "user_posts?select=$POST_SELECT" +
                        "&and=(or(moderation_status.neq.deleted,moderation_status.is.null),or($wordOr))" +
                        "&order=created_at.desc&limit=35"
                )
                if (wr.ok) r = wr
            }
            r
        }
        val byAuthorDef = async {
            if (matchedUserIds.isEmpty()) null
            else {
                val inU = buildInList(matchedUserIds.take(40))
                var r = api.get(
                    "user_posts?select=$POST_SELECT" +
                        "&and=(or(moderation_status.neq.deleted,moderation_status.is.null),user_id.in.($inU))" +
                        "&order=created_at.desc&limit=35"
                )
                if (!r.ok) {
                    r = api.get(
                        "user_posts?select=id,user_id,post_type,caption,video_url,media_url,media_urls,thumbnail_url,bg_color,created_at" +
                            "&user_id=in.($inU)&order=created_at.desc&limit=35"
                    )
                }
                r
            }
        }
        val hashtagPostIdsDef = async {
            val realIds = hashtagIds.filterNot { it.startsWith("cap_") }
            if (realIds.isEmpty() || cleanQuery.length < 2) emptyList()
            else {
                val inH = buildInList(realIds.take(10))
                val r = api.get("post_hashtags?select=post_id&hashtag_id=in.($inH)&limit=40")
                if (r.ok) {
                    val arr = NativeSupabaseApi.parseJsonArray(r.body)
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanJsonStr(o, "post_id") }?.takeIf { s -> s.isNotBlank() } }.distinct()
                } else emptyList()
            }
        }

        val capRes = captionDef.await()
        val authRes = byAuthorDef.await()
        val htPostIds = hashtagPostIdsDef.await()
        val htPostsRes = if (htPostIds.isNotEmpty()) {
            val inP = buildInList(htPostIds.take(30))
            api.get(
                "user_posts?select=$POST_SELECT" +
                    "&and=(or(moderation_status.neq.deleted,moderation_status.is.null),id.in.($inP))" +
                    "&order=created_at.desc&limit=30"
            )
        } else null

        val anyOk = capRes.ok || authRes?.ok == true || htPostsRes?.ok == true
        if (!anyOk) {
            Log.w(TAG, "fetchPosts all failed (${capRes.code}): ${capRes.body.take(180)}")
            return@coroutineScope QueryOutcome(
                ok = false,
                items = emptyList(),
                error = NativeSupabaseApi.extractErrorMessage(capRes.body, "Could not load posts (${capRes.code})")
            )
        }

        val merged = LinkedHashMap<String, SearchPostItem>()
        if (capRes.ok) parsePosts(NativeSupabaseApi.parseJsonArray(capRes.body)).forEach { merged.putIfAbsent(it.id, it) }
        if (authRes?.ok == true) parsePosts(NativeSupabaseApi.parseJsonArray(authRes.body)).forEach { merged.putIfAbsent(it.id, it) }
        if (htPostsRes?.ok == true) parsePosts(NativeSupabaseApi.parseJsonArray(htPostsRes.body)).forEach { merged.putIfAbsent(it.id, it) }
        QueryOutcome(ok = true, items = merged.values.toList())
    }

    private fun parsePosts(arr: JSONArray): List<SearchPostItem> {
        val out = mutableListOf<SearchPostItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = cleanJsonStr(o, "id")
            if (id.isBlank()) continue
            val modStatus = cleanJsonStr(o, "moderation_status")
            if (modStatus.equals("deleted", ignoreCase = true)) continue
            val caption = cleanJsonStr(o, "caption")
            if (caption == "[deleted]") continue

            val mediaList = mutableListOf<String>()
            val mArr = o.optJSONArray("media_urls")
            if (mArr != null) {
                for (j in 0 until mArr.length()) {
                    resolveMediaUrl(mArr.optString(j))?.let { mediaList.add(it) }
                }
            }
            val videoUrlRaw = resolveMediaUrl(cleanJsonStr(o, "video_url"))
            val singleMedia = resolveMediaUrl(cleanJsonStr(o, "media_url")) ?: videoUrlRaw
            val audioUrl = resolveMediaUrl(cleanJsonStr(o, "audio_url"))
            val rawThumb = resolveMediaUrl(cleanJsonStr(o, "thumbnail_url"))
            val thumb = rawThumb ?: mediaList.firstOrNull() ?: singleMedia
            val postType = cleanJsonStr(o, "post_type").ifBlank { "post" }

            // Skip completely empty non-text posts
            if (postType.equals("text", true) && caption.isBlank()) continue

            out.add(
                SearchPostItem(
                    id = id,
                    userId = cleanJsonStr(o, "user_id"),
                    postType = postType,
                    caption = caption,
                    thumbnailUrl = thumb,
                    mediaUrl = singleMedia,
                    videoUrlRaw = videoUrlRaw,
                    mediaUrls = mediaList,
                    audioUrl = audioUrl,
                    bgColor = cleanJsonStr(o, "bg_color").takeIf { it.isNotBlank() },
                    viewsCount = o.optLong("views_count", 0L).coerceAtLeast(0L),
                    sharesCount = o.optLong("shares_count", 0L).coerceAtLeast(0L),
                    likesCount = o.optLong("likes_count", 0L).coerceAtLeast(0L),
                    commentsCount = o.optLong("comments_count", 0L).coerceAtLeast(0L),
                    createdAt = cleanJsonStr(o, "created_at")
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
        val verifiedSet = HashSet<String>()
        val followingSet = HashSet<String>()
        val likesMap = HashMap<String, Long>()
        val commentsMap = HashMap<String, Long>()
        val repostsMap = HashMap<String, Long>()
        val likedByMe = HashSet<String>()
        val repostedByMe = HashSet<String>()
        val postViewsMap = HashMap<String, Int>()
        val videoViewsMap = HashMap<String, Int>()

        coroutineScope {
            val profDef = async {
                if (uids.isEmpty()) return@async null
                val inU = buildInList(uids)
                var r = api.get("public_profiles?select=id,user_id,display_name,username,avatar_url&or=(user_id.in.($inU),id.in.($inU))")
                if (!r.ok) {
                    r = api.get("profiles?select=id,user_id,display_name,username,avatar_url&or=(user_id.in.($inU),id.in.($inU))")
                }
                r
            }
            val badgesDef = async {
                if (uids.isEmpty()) null else api.get("verification_badges?select=user_id&user_id=in.(${buildInList(uids)})")
            }
            val followDef = async {
                if (uids.isEmpty() || myUid.isNullOrBlank() || !api.isAuthenticated()) null
                else api.get("follows?select=following_id&follower_id=eq.$myUid&following_id=in.(${buildInList(uids)})")
            }
            val reactDef = async {
                if (pids.isEmpty()) null
                else api.get("reactions?select=content_id,user_id&content_id=in.(${buildInList(pids)})&reaction_type=eq.love&limit=1000")
            }
            val commentDef = async {
                if (pids.isEmpty()) null
                else {
                    val inP = buildInList(pids)
                    api.get("comments?select=post_id,media_id&or=(post_id.in.($inP),media_id.in.($inP))&limit=1000")
                }
            }
            val repostDef = async {
                if (pids.isEmpty()) null
                else api.get("reposts?select=post_id,user_id&post_id=in.(${buildInList(pids)})&limit=1000")
            }
            val postViewsDef = async {
                if (pids.isEmpty()) null
                else api.get("post_views?select=post_id&post_id=in.(${buildInList(pids)})&limit=1000")
            }
            val videoViewsDef = async {
                if (pids.isEmpty()) null
                else api.get("video_view_events?select=content_id&content_id=in.(${buildInList(pids)})&limit=1000")
            }

            profDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val uid = cleanJsonStr(o, "user_id")
                    val pid = cleanJsonStr(o, "id")
                    val rawUn = cleanJsonStr(o, "username").trimStart('@')
                    val cleanUn = if (!isPlaceholderName(rawUn)) rawUn else ""
                    val dn = cleanDisplayName(cleanJsonStr(o, "display_name"), cleanUn)
                    val av = resolveMediaUrl(cleanJsonStr(o, "avatar_url"))
                    if (uid.isNotBlank()) authorMap[uid] = Triple(dn, cleanUn, av)
                    if (pid.isNotBlank()) authorMap[pid] = Triple(dn, cleanUn, av)
                }
            }

            // Fallback RPC for any missing authors (prevents "Loading..." / blank creator labels)
            val missingUids = uids.filter { it !in authorMap }.take(8)
            if (missingUids.isNotEmpty()) {
                missingUids.map { missingId ->
                    async {
                        runCatching {
                            val r = api.rpc("get_public_profile", JSONObject().put("_user_id", missingId))
                            if (r.ok) {
                                val arr = NativeSupabaseApi.parseJsonArray(r.body)
                                val o = arr.optJSONObject(0) ?: if (r.body.trim().startsWith("{")) JSONObject(r.body) else null
                                if (o != null) {
                                    val rawUn = cleanJsonStr(o, "username").trimStart('@')
                                    val cleanUn = if (!isPlaceholderName(rawUn)) rawUn else ""
                                    val dn = cleanDisplayName(cleanJsonStr(o, "display_name"), cleanUn)
                                    val av = resolveMediaUrl(cleanJsonStr(o, "avatar_url"))
                                    synchronized(authorMap) {
                                        authorMap[missingId] = Triple(dn, cleanUn, av)
                                        if (o.optBoolean("is_verified", false)) verifiedSet.add(missingId)
                                    }
                                }
                            }
                        }
                    }
                }.forEach { it.await() }
            }

            badgesDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    a.optJSONObject(i)?.let { verifiedSet.add(cleanJsonStr(it, "user_id")) }
                }
            }
            followDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    a.optJSONObject(i)?.let { followingSet.add(cleanJsonStr(it, "following_id")) }
                }
            }
            reactDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val cid = cleanJsonStr(o, "content_id")
                    val u = cleanJsonStr(o, "user_id")
                    if (cid.isNotBlank()) {
                        likesMap[cid] = (likesMap[cid] ?: 0L) + 1L
                        if (u in myIds) likedByMe.add(cid)
                    }
                }
            }
            commentDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val pid = cleanJsonStr(o, "post_id").ifBlank { cleanJsonStr(o, "media_id") }
                    if (pid.isNotBlank()) commentsMap[pid] = (commentsMap[pid] ?: 0L) + 1L
                }
            }
            repostDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val pid = cleanJsonStr(o, "post_id")
                    val u = cleanJsonStr(o, "user_id")
                    if (pid.isNotBlank()) {
                        repostsMap[pid] = (repostsMap[pid] ?: 0L) + 1L
                        if (u in myIds) repostedByMe.add(pid)
                    }
                }
            }
            postViewsDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val pid = cleanJsonStr(o, "post_id")
                    if (pid.isNotBlank()) postViewsMap[pid] = (postViewsMap[pid] ?: 0) + 1
                }
            }
            videoViewsDef.await()?.takeIf { it.ok }?.let { r ->
                val a = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val cid = cleanJsonStr(o, "content_id")
                    if (cid.isNotBlank()) videoViewsMap[cid] = (videoViewsMap[cid] ?: 0) + 1
                }
            }
        }

        return posts.map { p ->
            val info = authorMap[p.userId]
            val resolvedName = info?.first ?: cleanDisplayName(p.artistName ?: p.authorName, p.authorHandle)
            val bestViews = com.banterlore.app.feed.SupabaseFeedRepository.resolveBestViewsCount(
                columnViews = p.viewsCount.toInt(),
                postViewsRows = postViewsMap[p.id] ?: 0,
                videoViewRows = videoViewsMap[p.id] ?: 0
            ).toLong()
            p.copy(
                authorName = resolvedName,
                authorHandle = info?.second ?: p.authorHandle,
                authorAvatar = info?.third ?: p.authorAvatar,
                isAuthorVerified = p.userId in verifiedSet,
                isAuthorFollowing = p.userId in followingSet,
                viewsCount = bestViews,
                likesCount = likesMap[p.id] ?: 0L,
                commentsCount = commentsMap[p.id] ?: 0L,
                repostsCount = repostsMap[p.id] ?: 0L,
                isLiked = p.id in likedByMe,
                isReposted = p.id in repostedByMe
            )
        }
    }

    private suspend fun fetchSongs(encPattern: String, cleanQuery: String): QueryOutcome<SearchSongItem> {
        val tokens = cleanQuery.split(Regex("\\s+")).filter { it.length >= 3 }.take(3)
        val wordClauses = if (tokens.size >= 2) {
            tokens.flatMap { t ->
                val ep = api.enc("*$t*")
                listOf("title.ilike.$ep", "artist_name.ilike.$ep")
            }
        } else emptyList()
        val orFull = (listOf(
            "title.ilike.$encPattern",
            "artist_name.ilike.$encPattern",
            "style.ilike.$encPattern",
            "caption.ilike.$encPattern"
        ) + wordClauses).joinToString(",")

        var res = api.get(
            "posted_songs?select=$SONG_SELECT_PRIMARY" +
                "&and=(or(is_active.eq.true,is_active.is.null),or($orFull))" +
                "&audio_url=not.is.null&order=plays_count.desc&limit=25"
        )
        if (!res.ok) {
            Log.w(TAG, "fetchSongs primary failed (${res.code}): ${res.body.take(180)}")
            res = api.get(
                "posted_songs?select=$SONG_SELECT_MIN" +
                    "&and=(or(is_active.eq.true,is_active.is.null),or($orFull))" +
                    "&audio_url=not.is.null&limit=25"
            )
        }
        if (!res.ok) {
            res = api.get(
                "posted_songs?select=$SONG_SELECT_MIN" +
                    "&and=(or(is_active.eq.true,is_active.is.null),or(title.ilike.$encPattern,style.ilike.$encPattern,caption.ilike.$encPattern))" +
                    "&audio_url=not.is.null&limit=25"
            )
        }
        if (!res.ok) {
            res = api.get(
                "posted_songs?select=$SONG_SELECT_FALLBACK" +
                    "&and=(or(is_active.eq.true,is_active.is.null),or(title.ilike.$encPattern,artist_name.ilike.$encPattern))" +
                    "&audio_url=not.is.null&limit=25"
            )
        }
        if (!res.ok) {
            Log.w(TAG, "fetchSongs all fallbacks failed (${res.code}): ${res.body.take(180)}")
            return QueryOutcome(
                ok = false,
                items = emptyList(),
                error = NativeSupabaseApi.extractErrorMessage(res.body, "Could not load songs (${res.code})")
            )
        }
        return QueryOutcome(ok = true, items = parseSongs(NativeSupabaseApi.parseJsonArray(res.body)))
    }

    private suspend fun fetchSongsByUsers(userIds: List<String>): List<SearchSongItem> {
        val inU = buildInList(userIds.take(40))
        if (inU.isEmpty()) return emptyList()
        var res = api.get(
            "posted_songs?select=$SONG_SELECT_PRIMARY&and=(or(is_active.eq.true,is_active.is.null),user_id.in.($inU))&audio_url=not.is.null&limit=25"
        )
        if (!res.ok) {
            res = api.get(
                "posted_songs?select=$SONG_SELECT_MIN&and=(or(is_active.eq.true,is_active.is.null),user_id.in.($inU))&audio_url=not.is.null&limit=25"
            )
        }
        return if (res.ok) parseSongs(NativeSupabaseApi.parseJsonArray(res.body)) else emptyList()
    }

    private fun parseSongs(arr: JSONArray): List<SearchSongItem> {
        val out = mutableListOf<SearchSongItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val audio = resolveMediaUrl(cleanJsonStr(o, "audio_url")) ?: continue
            val id = cleanJsonStr(o, "id")
            if (id.isBlank()) continue
            val cover = resolveMediaUrl(cleanJsonStr(o, "image_url").ifBlank { cleanJsonStr(o, "cover_art_url") })
            val artistRaw = cleanJsonStr(o, "artist_name")
            out.add(
                SearchSongItem(
                    id = id,
                    title = cleanJsonStr(o, "title").ifBlank { "Untitled Track" },
                    artistName = if (!isPlaceholderName(artistRaw)) artistRaw else "BanterLore Artist",
                    coverUrl = cover,
                    audioUrl = audio,
                    playCount = o.optLong("plays_count", 0L),
                    style = cleanJsonStr(o, "style").ifBlank { cleanJsonStr(o, "genre") }.takeIf { it.isNotBlank() },
                    artistUserId = cleanJsonStr(o, "user_id").takeIf { it.isNotBlank() },
                    isOfficial = false
                )
            )
        }
        return out
    }

    private suspend fun fetchCatalogSongs(query: String): List<SearchCatalogSongItem> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            val enc = URLEncoder.encode(query, "UTF-8")
            val url = "https://itunes.apple.com/search?term=$enc&entity=song&limit=25"
            val req = Request.Builder().url(url).build()
            val rawResults = catalogHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string().orEmpty()
                if (!body.trim().startsWith("{")) return@withContext emptyList()
                JSONObject(body).optJSONArray("results") ?: JSONArray()
            }

            val parsed = mutableListOf<JSONObject>()
            val seenTrackIds = HashSet<String>()
            val artistIds = LinkedHashSet<String>()
            for (i in 0 until rawResults.length()) {
                val o = rawResults.optJSONObject(i) ?: continue
                val tid = cleanJsonStr(o, "trackId")
                if (tid.isBlank() || !seenTrackIds.add(tid)) continue
                parsed.add(o)
                cleanJsonStr(o, "artistId").takeIf { it.isNotBlank() }?.let { artistIds.add(it) }
            }

            val claimedMap = HashMap<String, String>()
            if (artistIds.isNotEmpty()) {
                val inArtists = buildInList(artistIds.take(40))
                var r = api.get("public_profiles?select=user_id,apple_music_artist_id&apple_music_artist_id=in.($inArtists)")
                if (!r.ok) {
                    r = api.get("profiles?select=user_id,apple_music_artist_id&apple_music_artist_id=in.($inArtists)")
                }
                if (r.ok) {
                    val arr = NativeSupabaseApi.parseJsonArray(r.body)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val aid = cleanJsonStr(o, "apple_music_artist_id")
                        val uid = cleanJsonStr(o, "user_id")
                        if (aid.isNotBlank() && uid.isNotBlank()) claimedMap[aid] = uid
                    }
                }
            }

            parsed.map { o ->
                val tid = cleanJsonStr(o, "trackId")
                val aid = cleanJsonStr(o, "artistId").takeIf { it.isNotBlank() }
                val claimedUid = aid?.let { claimedMap[it] }
                val artwork = cleanJsonStr(o, "artworkUrl100")
                    .takeIf { it.startsWith("http") }
                    ?.replace("100x100bb", "300x300bb")
                SearchCatalogSongItem(
                    id = "catalog-$tid",
                    appleTrackId = tid,
                    title = cleanJsonStr(o, "trackName").ifBlank { "Unknown Track" },
                    artistName = cleanJsonStr(o, "artistName").ifBlank { "Unknown Artist" },
                    artistId = aid,
                    coverUrl = artwork,
                    style = cleanJsonStr(o, "primaryGenreName").takeIf { it.isNotBlank() },
                    collectionName = cleanJsonStr(o, "collectionName").takeIf { it.isNotBlank() },
                    artistOnBanterlore = claimedUid != null,
                    artistUserId = claimedUid
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun fetchHashtags(encPattern: String): List<SearchHashtagItem> {
        val res = api.get("hashtags?select=id,tag,usage_count&tag=ilike.$encPattern&order=usage_count.desc&limit=15")
        if (!res.ok) {
            Log.w(TAG, "fetchHashtags failed (${res.code}): ${res.body.take(180)}")
            return emptyList()
        }
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = cleanJsonStr(o, "tag").removePrefix("#")
            if (name.isBlank()) return@mapNotNull null
            SearchHashtagItem(
                id = cleanJsonStr(o, "id").ifBlank { name },
                name = name,
                useCount = o.optLong("usage_count", 0L)
            )
        }
    }

    private suspend fun fetchSounds(encPattern: String): List<SearchSoundItem> {
        val res = api.get("sounds?select=id,title,artist,duration,audio_url&title=ilike.$encPattern&limit=15")
        if (!res.ok) {
            Log.w(TAG, "fetchSounds failed (${res.code}): ${res.body.take(180)}")
            return emptyList()
        }
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = cleanJsonStr(o, "id").ifBlank { return@mapNotNull null }
            val title = cleanJsonStr(o, "title").ifBlank { return@mapNotNull null }
            SearchSoundItem(
                id = id,
                title = title,
                artist = cleanJsonStr(o, "artist").takeIf { it.isNotBlank() },
                playCount = 0L
            )
        }
    }

    private fun parseIsoEpochMs(raw: String): Long {
        if (raw.isBlank()) return 0L
        return try {
            java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                java.time.Instant.parse(raw).toEpochMilli()
            } catch (_: Exception) {
                0L
            }
        }
    }

    private fun isFreshLiveStream(o: JSONObject, nowMs: Long): Boolean {
        if (o.optBoolean("is_demo", false)) return false
        if (cleanJsonStr(o, "status").equals("ended", ignoreCase = true)) return false
        if (o.has("is_live") && !o.isNull("is_live") && !o.optBoolean("is_live", true)) return false
        if (cleanJsonStr(o, "ended_at").isNotBlank()) return false
        val uTs = maxOf(
            parseIsoEpochMs(cleanJsonStr(o, "updated_at")),
            parseIsoEpochMs(cleanJsonStr(o, "last_heartbeat_at"))
        )
        val cTs = maxOf(
            parseIsoEpochMs(cleanJsonStr(o, "started_at")),
            parseIsoEpochMs(cleanJsonStr(o, "created_at"))
        )
        if (uTs == 0L && cTs == 0L) return false
        val staleWindowMs = 150_000L // Matches web 2.5-minute active live heartbeat window
        if (uTs > 0L && (nowMs - uTs) > staleWindowMs) return false
        if (uTs == 0L && cTs > 0L && (nowMs - cTs) > staleWindowMs) return false
        return true
    }

    private suspend fun fetchLiveStreams(
        query: String,
        matchedUserIds: Set<String> = emptySet()
    ): List<SearchLiveStreamItem> = coroutineScope {
        val sDef = async { api.get("streams?select=*&is_live=eq.true&order=created_at.desc&limit=20") }
        val lsDef = async { api.get("live_streams?select=*&status=in.(live,active)&order=created_at.desc&limit=20") }

        val nowMs = System.currentTimeMillis()
        val rawRows = LinkedHashMap<String, JSONObject>()
        sDef.await().takeIf { it.ok }?.let { r ->
            val a = NativeSupabaseApi.parseJsonArray(r.body)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (!isFreshLiveStream(o, nowMs)) continue
                val id = cleanJsonStr(o, "id")
                if (id.isNotBlank()) rawRows[id] = o
            }
        }
        lsDef.await().takeIf { it.ok }?.let { r ->
            val a = NativeSupabaseApi.parseJsonArray(r.body)
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (!isFreshLiveStream(o, nowMs)) continue
                val id = cleanJsonStr(o, "id")
                if (id.isBlank()) continue
                val existing = rawRows[id]
                if (existing == null) {
                    rawRows[id] = o
                } else {
                    // The base streams table has no playback_url; enrich it from the live_streams view.
                    listOf("playback_url", "thumbnail_url", "room_type", "viewer_count", "updated_at", "started_at").forEach { key ->
                        if (cleanJsonStr(existing, key).isBlank() && cleanJsonStr(o, key).isNotBlank()) {
                            existing.put(key, o.opt(key))
                        }
                    }
                }
            }
        }
        if (rawRows.isEmpty()) return@coroutineScope emptyList()

        val uids = rawRows.values.mapNotNull { cleanJsonStr(it, "user_id").takeIf { s -> s.isNotBlank() } }.distinct()
        val profileMap = HashMap<String, Triple<String, String, String?>>()
        if (uids.isNotEmpty()) {
            val inU = buildInList(uids)
            var pr = api.get("public_profiles?select=id,user_id,display_name,username,avatar_url&or=(id.in.($inU),user_id.in.($inU))")
            if (!pr.ok) {
                pr = api.get("profiles?select=id,user_id,display_name,username,avatar_url&or=(id.in.($inU),user_id.in.($inU))")
            }
            if (pr.ok) {
                val a = NativeSupabaseApi.parseJsonArray(pr.body)
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    val dn = cleanDisplayName(cleanJsonStr(o, "display_name"), cleanJsonStr(o, "username"))
                    val un = cleanJsonStr(o, "username").trimStart('@')
                    val av = resolveMediaUrl(cleanJsonStr(o, "avatar_url"))
                    cleanJsonStr(o, "id").takeIf { it.isNotBlank() }?.let { profileMap[it] = Triple(dn, un, av) }
                    cleanJsonStr(o, "user_id").takeIf { it.isNotBlank() }?.let { profileMap[it] = Triple(dn, un, av) }
                }
            }
        }

        val items = rawRows.entries.map { (id, o) ->
            val uid = cleanJsonStr(o, "user_id")
            val pr = profileMap[uid]
            val dn = pr?.first ?: cleanDisplayName(cleanJsonStr(o, "display_name"), cleanJsonStr(o, "username"))
            val un = pr?.second ?: cleanJsonStr(o, "username").trimStart('@')
            val av = pr?.third ?: resolveMediaUrl(cleanJsonStr(o, "avatar_url"))
            val thumb = resolveMediaUrl(cleanJsonStr(o, "thumbnail_url")) ?: av
            val roomType = cleanJsonStr(o, "room_type").lowercase()
            val modeLabel = when {
                o.optBoolean("is_together", false) || roomType == "together" -> "Together"
                o.optBoolean("is_rooms", false) || roomType == "rooms" -> "Rooms"
                else -> "Single Stream"
            }
            SearchLiveStreamItem(
                id = id,
                userId = uid,
                title = cleanJsonStr(o, "title").ifBlank { "Live on BanterLore" },
                displayName = dn,
                username = un,
                avatarUrl = av,
                thumbnailUrl = thumb,
                playbackUrl = resolveMediaUrl(cleanJsonStr(o, "playback_url")),
                viewerCount = o.optLong("viewer_count", 1L).coerceAtLeast(1L),
                modeLabel = modeLabel
            )
        }

        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            val myIds = api.getMyAllIds().filter(String::isNotBlank).distinct()
            val followedIds = if (myIds.isEmpty()) emptySet() else {
                val follows = api.get("follows?select=following_id&follower_id=in.(${buildInList(myIds)})&limit=1000")
                if (follows.ok) {
                    val arr = NativeSupabaseApi.parseJsonArray(follows.body)
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanJsonStr(o, "following_id") } }.toSet()
                } else emptySet()
            }
            items.sortedWith(
                compareByDescending<SearchLiveStreamItem> { it.userId in followedIds }
                    .thenByDescending { it.viewerCount }
            ).take(10)
        } else {
            items.filter { st ->
                st.displayName.lowercase().contains(q) ||
                    st.username.lowercase().contains(q) ||
                    st.title.lowercase().contains(q) ||
                    st.userId in matchedUserIds ||
                    q == "live" || q == "livestream" || q == "stream"
            }
        }
    }

    private suspend fun fetchGroups(query: String): List<SearchGroupItem> {
        // Backend contract: search_groups(p_query, p_limit) returns public
        // groups plus private groups the caller belongs to; a private group
        // is never revealed to a non-member by name/id search.
        val rpc = api.post(
            "rpc/search_groups",
            JSONObject().put("p_query", query).put("p_limit", 15)
        )
        if (rpc.ok) {
            return parseGroupsWithState(NativeSupabaseApi.parseJsonArray(rpc.body))
        }
        Log.w(TAG, "search_groups failed (${rpc.code}): ${rpc.body.take(180)}")
        return emptyList()
    }

    /**
     * Exact invite lookup (code or full invite link). Returns at most the
     * one group the code belongs to, private included, so the join UI can
     * open. Never a name/description search.
     * Backend contract: rpc/preview_group_invite(p_invite_code text).
     */
    private suspend fun fetchGroupByExactInvite(code: String): List<SearchGroupItem> {
        val rpc = api.post(
            "rpc/preview_group_invite",
            JSONObject().put("p_invite_code", code)
        )
        if (!rpc.ok) return emptyList()
        val obj = try { JSONObject(rpc.body.trim()) } catch (_: Exception) { null }
            ?: return emptyList()
        if (!obj.optBoolean("success", false)) return emptyList()
        val synthetic = JSONObject().apply {
            put("id", cleanJsonStr(obj, "group_id"))
            put("name", cleanJsonStr(obj, "name"))
            put("description", cleanJsonStr(obj, "description"))
            put("avatar_url", cleanJsonStr(obj, "avatar_url"))
            put("is_private", obj.optBoolean("is_private", true))
            put("member_count", obj.optInt("member_count", 1))
            put("is_member", obj.optBoolean("is_member", false))
        }
        return parseGroupsWithState(JSONArray().put(synthetic), exactInviteMatch = true)
    }

    private suspend fun parseGroupsWithState(
        arr: JSONArray,
        exactInviteMatch: Boolean = false
    ): List<SearchGroupItem> {
        val myIds = try { api.getMyAllIds().toSet() } catch (_: Exception) { emptySet() }
        val localStore = com.banterlore.app.chat.ChatLocalStore(context)
        val pendingIds = localStore.getPendingJoinRequestGroupIds().toMutableSet()
        val uid = api.currentUserId()
        if (!uid.isNullOrBlank()) {
            try {
                val pRes = api.get("group_join_requests?select=group_id&user_id=eq.$uid&status=eq.pending")
                if (pRes.ok) {
                    val pArr = NativeSupabaseApi.parseJsonArray(pRes.body)
                    for (j in 0 until pArr.length()) {
                        val gid = pArr.optJSONObject(j)?.let { cleanJsonStr(it, "group_id") }.orEmpty()
                        if (gid.isNotBlank()) pendingIds.add(gid)
                    }
                }
            } catch (_: Exception) {}
        }
        val out = mutableListOf<SearchGroupItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = cleanJsonStr(o, "id")
            if (id.isBlank()) continue
            val rawAvatar = cleanJsonStr(o, "avatar_url")
                .ifBlank { cleanJsonStr(o, "image_url") }
                .ifBlank { cleanJsonStr(o, "icon_url") }
                .ifBlank { cleanJsonStr(o, "cover_url") }
            val createdBy = cleanJsonStr(o, "created_by")
            val membersArr = o.optJSONArray("group_members")
            var memberCount = o.optInt("member_count", 0)
            var isMember = (createdBy.isNotBlank() && createdBy in myIds) || o.optBoolean("is_member", false)
            if (membersArr != null) {
                if (membersArr.length() > memberCount) memberCount = membersArr.length()
                for (j in 0 until membersArr.length()) {
                    val mUid = membersArr.optJSONObject(j)?.let { cleanJsonStr(it, "user_id") }.orEmpty()
                    if (mUid.isNotBlank() && mUid in myIds) isMember = true
                }
            }
            if (memberCount < 1) memberCount = 1
            val isPrivate = o.optBoolean("is_private", false)
            // Defence in depth: even if a query returns a private group, it
            // never lists for a non-member outside an exact invite match.
            if (!GroupChatUiState.isVisibleInList(isPrivate, isMember, exactInviteMatch)) {
                continue
            }
            out.add(
                SearchGroupItem(
                    id = id,
                    name = cleanJsonStr(o, "name").ifBlank { "Community Group" },
                    description = cleanJsonStr(o, "description").takeIf { it.isNotBlank() },
                    avatarUrl = resolveMediaUrl(rawAvatar),
                    isPrivate = isPrivate,
                    isMember = isMember,
                    memberCount = memberCount,
                    hasPendingJoinRequest = !isMember && (id in pendingIds)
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
        val myIdsFilter = myIds.joinToString(",")
        if (currentlyLiked) {
            val del = api.delete("reactions?user_id=in.($myIdsFilter)&content_id=eq.$postId&reaction_type=eq.love")
            if (del.ok) Result.success(false)
            else Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(del.body, "Could not remove like")))
        } else {
            val isSong = postType.equals("song", true)
            val typesToTry = if (isSong) listOf("song", "post") else listOf("post")
            // Clear any duplicate reaction row before inserting
            runCatching { api.delete("reactions?user_id=in.($myIdsFilter)&content_id=eq.$postId&reaction_type=eq.love") }
            var lastErr = "Could not like post"
            for (ct in typesToTry) {
                for (uid in myIds) {
                    val payload = JSONObject()
                        .put("user_id", uid)
                        .put("content_id", postId)
                        .put("content_type", ct)
                        .put("reaction_type", "love")
                        .apply { if (!isSong) put("post_id", postId) }
                    var r = api.post("reactions", payload, prefer = "resolution=merge-duplicates,return=minimal")
                    if (!r.ok && !isSong) {
                        val fallbackNoPostId = JSONObject()
                            .put("user_id", uid)
                            .put("content_id", postId)
                            .put("content_type", ct)
                            .put("reaction_type", "love")
                        r = api.post("reactions", fallbackNoPostId, prefer = "resolution=merge-duplicates,return=minimal")
                    }
                    if (r.ok || r.code == 409) {
                        return@withContext Result.success(true)
                    }
                    lastErr = NativeSupabaseApi.extractErrorMessage(r.body, "Could not like post (${r.code})")
                }
            }
            Result.failure(IllegalStateException(lastErr))
        }
    }

    suspend fun toggleRepost(postId: String, currentlyReposted: Boolean, postType: String = "post"): Result<Boolean> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Sign in to repost"))
        }
        val myIdsFilter = myIds.joinToString(",")
        val isSong = postType.equals("song", true)
        val col = if (isSong) "song_id" else "post_id"
        if (currentlyReposted) {
            val del = api.delete("reposts?user_id=in.($myIdsFilter)&$col=eq.$postId")
            runCatching { api.delete("reactions?user_id=in.($myIdsFilter)&content_id=eq.$postId&reaction_type=eq.repost") }
            if (del.ok) Result.success(false)
            else Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(del.body, "Could not undo repost")))
        } else {
            var lastErr = "Could not repost"
            for (uid in myIds) {
                val r = api.post(
                    "reposts",
                    JSONObject().put("user_id", uid).put(col, postId),
                    prefer = "resolution=merge-duplicates,return=minimal"
                )
                if (r.ok || r.code == 409) {
                    return@withContext Result.success(true)
                }
                lastErr = NativeSupabaseApi.extractErrorMessage(r.body, "Could not repost (${r.code})")
            }
            // Fallback to reactions table when reposts schema differs
            for (uid in myIds) {
                val rJson = JSONObject()
                    .put("user_id", uid)
                    .put("content_id", postId)
                    .put("content_type", if (isSong) "song" else "post")
                    .put("reaction_type", "repost")
                val r = api.post("reactions", rJson, prefer = "resolution=merge-duplicates,return=minimal")
                if (r.ok || r.code == 409) {
                    return@withContext Result.success(true)
                }
            }
            Result.failure(IllegalStateException(lastErr))
        }
    }

    suspend fun recordShare(postId: String, currentCount: Long) = withContext(Dispatchers.IO) {
        if (postId.isBlank()) return@withContext
        runCatching {
            api.patch(
                "user_posts?id=eq.$postId",
                JSONObject().put("shares_count", (currentCount + 1L).coerceAtLeast(1L))
            )
        }
    }
    // endregion
}
