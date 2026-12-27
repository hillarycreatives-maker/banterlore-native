package com.banterlore.app.profile

import android.content.Context
import android.net.Uri
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class SupabaseProfileRepository(private val context: Context) {

    companion object {
        @JvmStatic
        fun resolveProfileCandidateIds(userId: String?, profileId: String?, fallbackId: String? = null): List<String> =
            listOf(userId, profileId, fallbackId).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    }

    private val api = NativeSupabaseApi(context)

    fun currentUserId(): String? = api.currentUserId()
    fun isAuthenticated(): Boolean = api.isAuthenticated()

    suspend fun loadProfile(targetIdOrUsername: String?): Result<ProfileBundle> = withContext(Dispatchers.IO) {
        try {
            val myUid = api.currentUserId()
            val targetRaw = targetIdOrUsername?.trim().takeIf { !it.isNullOrBlank() } ?: myUid
                ?: return@withContext Result.failure(IllegalStateException("Please sign in to view your profile."))

            val isUuid = targetRaw.matches(Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"))
            val cols = NativeSupabaseApi.PUBLIC_PROFILE_COLUMNS
            val query = if (isUuid) {
                "profiles?select=$cols&or=(user_id.eq.$targetRaw,id.eq.$targetRaw)&limit=1"
            } else {
                "profiles?select=$cols&username=eq.${api.enc(targetRaw)}&limit=1"
            }
            var res = api.get(query)
            var row = if (res.ok) NativeSupabaseApi.parseJsonArray(res.body).optJSONObject(0) else null
            if (row == null) {
                val fallbackQuery = if (isUuid) {
                    "public_profiles?select=$cols&or=(user_id.eq.$targetRaw,id.eq.$targetRaw)&limit=1"
                } else {
                    "public_profiles?select=$cols&username=eq.${api.enc(targetRaw)}&limit=1"
                }
                res = api.get(fallbackQuery)
                row = if (res.ok) NativeSupabaseApi.parseJsonArray(res.body).optJSONObject(0) else null
            }

            if (row == null) {
                if (targetRaw == myUid && myUid.isNotBlank()) {
                    return@withContext Result.success(
                        ProfileBundle(
                            profile = ProfileSummary(
                                id = myUid,
                                userId = myUid,
                                username = SupabaseClient.currentUserHandle.orEmpty(),
                                displayName = SupabaseClient.currentUserName ?: "BanterLore Creator",
                                avatarUrl = null,
                                coverPhotoUrl = null,
                                bio = "",
                                country = "",
                                niche = "",
                                isPublic = true,
                                isVerified = false,
                                isOnline = true,
                                showEmail = false,
                                showPhone = false,
                                showFavorites = true,
                                subscriptionPriceKsh = 0,
                                subscribersFreeAllContent = false,
                                followersCount = 0L,
                                followingCount = 0L,
                                totalViewsCount = 0L,
                                isFollowing = false,
                                isBlocked = false,
                                isOwnProfile = true,
                                isAdmin = checkIsAdmin(myUid)
                            )
                        )
                    )
                }
                return@withContext Result.failure(IllegalStateException("Profile not found."))
            }

            val profileUserId = row.optString("user_id", "").ifBlank { targetRaw }
            val profileAltId = row.optString("id", "").takeIf { it.isNotBlank() && it != profileUserId }
            val allCandidateIds = resolveProfileCandidateIds(profileUserId, profileAltId, targetRaw)
            val isOwn = !myUid.isNullOrBlank() && (myUid == profileUserId || myUid == profileAltId)

            coroutineScope {
                val countsDef = async { fetchFollowCounts(profileUserId, allCandidateIds) }
                val viewsDef = async { fetchTotalViews(profileUserId) }
                val verifiedDef = async { fetchIsVerified(allCandidateIds, row.optBoolean("is_verified", false)) }
                val onlineDef = async { fetchIsOnline(allCandidateIds) }
                val liveDef = async { fetchIsLive(allCandidateIds) }
                val followingDef = async { if (!isOwn && !myUid.isNullOrBlank() && api.isAuthenticated()) fetchIsFollowing(myUid, allCandidateIds) else false }
                val blockedDef = async { if (!isOwn && !myUid.isNullOrBlank() && api.isAuthenticated()) fetchIsBlocked(myUid, allCandidateIds) else false }
                val adminDef = async { if (isOwn && !myUid.isNullOrBlank() && api.isAuthenticated()) checkIsAdmin(myUid) else false }
                val dobDef = async { if (isOwn) fetchOwnPrivateField("get_own_date_of_birth") else null }
                val phoneDef = async { if (isOwn) fetchOwnPrivateField("get_own_phone_number") else null }
                val socialDef = async { fetchSocialLinks(allCandidateIds) }
                val postsDef = async { fetchUserPosts(allCandidateIds) }
                val songsDef = async { fetchUserSongs(allCandidateIds) }
                val favsDef = async { fetchUserFavorites(allCandidateIds) }

                val (followers, following) = countsDef.await()
                val loadedPosts = postsDef.await()
                val rpcViews = viewsDef.await()
                val effectiveViews = maxOf(rpcViews, loadedPosts.sumOf { it.viewsCount })
                val summary = ProfileSummary(
                    id = row.optString("id", profileUserId),
                    userId = profileUserId,
                    username = row.optString("username", "").takeIf { it != "null" } ?: "",
                    displayName = row.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                        ?: row.optString("username", "").ifBlank { "Creator" },
                    avatarUrl = row.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" },
                    coverPhotoUrl = row.optString("cover_photo_url", "").takeIf { it.isNotBlank() && it != "null" },
                    bio = row.optString("bio", "").takeIf { it != "null" } ?: "",
                    country = row.optString("country", "").takeIf { it != "null" } ?: "",
                    niche = row.optString("niche", "").takeIf { it != "null" } ?: "",
                    isPublic = row.optBoolean("is_public", true),
                    isVerified = verifiedDef.await(),
                    isOnline = onlineDef.await(),
                    showEmail = row.optBoolean("show_email", false),
                    showPhone = row.optBoolean("show_phone", false),
                    showFavorites = row.optBoolean("show_favorites", true),
                    subscriptionPriceKsh = row.optInt("subscription_price_ksh", 0),
                    subscribersFreeAllContent = row.optBoolean("subscribers_free_all_content", false),
                    followersCount = followers,
                    followingCount = following,
                    totalViewsCount = effectiveViews,
                    isFollowing = followingDef.await(),
                    isBlocked = blockedDef.await(),
                    isOwnProfile = isOwn,
                    isAdmin = adminDef.await(),
                    socialLinks = socialDef.await(),
                    dateOfBirth = dobDef.await(),
                    phoneNumber = phoneDef.await(),
                    primaryDomain = row.optString("primary_domain", "").takeIf { it != "null" } ?: "",
                    selectedDomains = jsonArrayStrings(row.optJSONArray("selected_domains")),
                    specializations = jsonArrayStrings(row.optJSONArray("specializations")),
                    isLive = liveDef.await()
                )
                val loadedSongs = songsDef.await()
                val loadedFavorites = favsDef.await()
                // Do not return a private-profile bundle fetched under a previous account
                // if the user switched sessions while the parallel profile requests were running.
                if (api.currentUserId() != myUid) {
                    return@coroutineScope Result.failure(
                        IllegalStateException("Account changed while loading profile. Please refresh.")
                    )
                }
                Result.success(
                    ProfileBundle(
                        profile = summary,
                        posts = loadedPosts,
                        songs = loadedSongs,
                        favorites = loadedFavorites
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun jsonArrayStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optString(index).trim().takeIf { it.isNotBlank() && it != "null" }
        }.distinct()
    }

    private suspend fun fetchOwnPrivateField(functionName: String): String? {
        val res = api.rpc(functionName, JSONObject())
        if (!res.ok) return null
        val raw = res.body.trim()
        if (raw.isBlank() || raw == "null") return null
        val value = if (raw.startsWith("\"")) {
            try { org.json.JSONTokener(raw).nextValue()?.toString() } catch (_: Exception) { null }
        } else raw.removeSurrounding("\"")
        return value?.takeIf { it.isNotBlank() && it != "null" }
    }

    private suspend fun checkIsAdmin(userId: String): Boolean {
        val res = api.get("user_roles?select=role&user_id=eq.$userId&limit=5")
        if (!res.ok) return false
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        for (i in 0 until arr.length()) {
            val role = arr.optJSONObject(i)?.optString("role", "")?.lowercase() ?: ""
            if (role == "admin" || role == "super_admin") return true
        }
        return false
    }

    private suspend fun fetchFollowCounts(userId: String, candidateIds: List<String>): Pair<Long, Long> {
        var followers = 0L
        var following = 0L
        var rpcOk = false
        val res = api.rpc("get_follow_counts", JSONObject().put("p_user_id", userId))
        if (res.ok) {
            val obj = when {
                res.body.trim().startsWith("[") -> NativeSupabaseApi.parseJsonArray(res.body).optJSONObject(0)
                res.body.trim().startsWith("{") -> JSONObject(res.body)
                else -> null
            }
            if (obj != null) {
                followers = obj.optLong("followers_count", 0L)
                following = obj.optLong("following_count", 0L)
                rpcOk = true
            }
        }
        val ids = candidateIds.ifEmpty { listOf(userId) }.distinct()
        if (!rpcOk || (followers == 0L && following == 0L)) {
            val inClause = ids.joinToString(",")
            val fRes = api.countExact("follows?select=id&following_id=in.($inClause)")
            val fgRes = api.countExact("follows?select=id&follower_id=in.($inClause)")
            if (fRes != null && fRes > followers) followers = fRes
            if (fgRes != null && fgRes > following) following = fgRes
        }
        return followers to following
    }

    private suspend fun fetchTotalViews(userId: String): Long {
        val res = api.rpc("get_user_total_views", JSONObject().put("_user_id", userId))
        if (res.ok) {
            val raw = res.body.trim().removeSurrounding("\"")
            raw.toLongOrNull()?.let { return it }
        }
        return 0L
    }

    private suspend fun fetchIsVerified(candidateIds: List<String>, profileVerified: Boolean): Boolean {
        if (profileVerified) return true
        val ids = candidateIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val res = api.get("verification_badges?select=id&user_id=in.(${ids.joinToString(",")})&limit=1")
        return res.ok && NativeSupabaseApi.parseJsonArray(res.body).length() > 0
    }

    private suspend fun fetchIsLive(candidateIds: List<String>): Boolean {
        val ids = candidateIds.map { it.trim() }.filter { it.matches(Regex("^[0-9a-fA-F-]{36}$")) }.distinct()
        if (ids.isEmpty()) return false
        return try {
            val filter = ids.joinToString(",")
            val response = api.get("streams?select=id&user_id=in.($filter)&is_live=eq.true&limit=1")
            response.ok && NativeSupabaseApi.parseJsonArray(response.body).length() > 0
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun fetchIsOnline(candidateIds: List<String>): Boolean {
        val ids = candidateIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return false
        val res = api.get("online_presence?select=is_online&user_id=in.(${ids.joinToString(",")})&limit=20")
        if (!res.ok) return false
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).any { arr.optJSONObject(it)?.optBoolean("is_online", false) == true }
    }

    private suspend fun fetchIsFollowing(myUid: String, targetIds: List<String>): Boolean {
        if (targetIds.isEmpty()) return false
        val inClause = targetIds.joinToString(",")
        val res = api.get("follows?select=id&follower_id=eq.$myUid&following_id=in.($inClause)&limit=1")
        return res.ok && NativeSupabaseApi.parseJsonArray(res.body).length() > 0
    }

    private suspend fun fetchIsBlocked(myUid: String, targetIds: List<String>): Boolean {
        if (targetIds.isEmpty()) return false
        val inClause = targetIds.joinToString(",")
        val res = api.get("blocked_users?select=id&blocker_id=eq.$myUid&blocked_id=in.($inClause)&limit=1")
        return res.ok && NativeSupabaseApi.parseJsonArray(res.body).length() > 0
    }

    private suspend fun fetchSocialLinks(candidateIds: List<String>): List<SocialLinkItem> {
        val ids = candidateIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyList()
        val res = api.get("social_links?select=platform,url&user_id=in.(${ids.joinToString(",")})")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = LinkedHashMap<String, SocialLinkItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val platform = o.optString("platform", "").trim()
            val url = o.optString("url", "").trim()
            if (platform.isNotBlank() && url.isNotBlank()) {
                out.putIfAbsent("$platform|$url", SocialLinkItem(platform, url))
            }
        }
        return out.values.toList()
    }

    private suspend fun fetchUserPosts(ids: List<String>): List<ProfilePostCard> {
        if (ids.isEmpty()) return emptyList()
        val inClause = ids.joinToString(",")
        val res = api.get(
            "user_posts?select=id,post_type,caption,thumbnail_url,media_url,media_urls,views_count,created_at,moderation_status" +
                "&user_id=in.($inClause)&or=(moderation_status.neq.deleted,moderation_status.is.null)&order=created_at.desc&limit=40"
        )
        if (!res.ok) return emptyList()
        return hydratePostCardViews(parsePostCards(NativeSupabaseApi.parseJsonArray(res.body)))
    }

    private suspend fun fetchUserFavorites(candidateIds: List<String>): List<ProfilePostCard> {
        val ids = candidateIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyList()
        val res = api.get("post_favorites?select=post_id&user_id=in.(${ids.joinToString(",")})&order=created_at.desc&limit=30")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val pids = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("post_id")?.takeIf { s -> s.isNotBlank() } }.distinct()
        if (pids.isEmpty()) return emptyList()
        val postsRes = api.get(
            "user_posts?select=id,post_type,caption,thumbnail_url,media_url,media_urls,views_count,created_at" +
                "&id=in.(${pids.joinToString(",")})&or=(moderation_status.neq.deleted,moderation_status.is.null)"
        )
        if (!postsRes.ok) return emptyList()
        return hydratePostCardViews(parsePostCards(NativeSupabaseApi.parseJsonArray(postsRes.body)))
    }

    private suspend fun hydratePostCardViews(cards: List<ProfilePostCard>): List<ProfilePostCard> = coroutineScope {
        if (cards.isEmpty()) return@coroutineScope cards
        val pids = cards.map { it.id }.filter { it.isNotBlank() }.distinct()
        if (pids.isEmpty()) return@coroutineScope cards
        val inClause = pids.joinToString(",")
        val pvDef = async {
            val counts = HashMap<String, Int>()
            val r = api.get("post_views?select=post_id&post_id=in.($inClause)&limit=1000")
            if (r.ok) {
                val arr = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until arr.length()) {
                    val pid = arr.optJSONObject(i)?.optString("post_id", "").orEmpty()
                    if (pid.isNotBlank()) counts[pid] = (counts[pid] ?: 0) + 1
                }
            }
            counts
        }
        val vvDef = async {
            val counts = HashMap<String, Int>()
            val r = api.get("video_view_events?select=content_id&content_id=in.($inClause)&limit=1000")
            if (r.ok) {
                val arr = NativeSupabaseApi.parseJsonArray(r.body)
                for (i in 0 until arr.length()) {
                    val cid = arr.optJSONObject(i)?.optString("content_id", "").orEmpty()
                    if (cid.isNotBlank()) counts[cid] = (counts[cid] ?: 0) + 1
                }
            }
            counts
        }
        val pvCounts = pvDef.await()
        val vvCounts = vvDef.await()
        cards.map { c ->
            val best = com.banterlore.app.feed.SupabaseFeedRepository.resolveBestViewsCount(
                columnViews = c.viewsCount.toInt(),
                postViewsRows = pvCounts[c.id] ?: 0,
                videoViewRows = vvCounts[c.id] ?: 0
            ).toLong()
            if (best > c.viewsCount) c.copy(viewsCount = best) else c
        }
    }

    private fun parsePostCards(arr: JSONArray): List<ProfilePostCard> {
        val out = mutableListOf<ProfilePostCard>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isBlank()) continue
            val thumb = o.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" }
                ?: o.optJSONArray("media_urls")?.optString(0)?.takeIf { it.isNotBlank() && it != "null" }
                ?: o.optString("media_url", "").takeIf { it.isNotBlank() && it != "null" }
            out.add(
                ProfilePostCard(
                    id = id,
                    postType = o.optString("post_type", "post"),
                    caption = o.optString("caption", ""),
                    thumbnailUrl = thumb,
                    viewsCount = o.optLong("views_count", 0L),
                    createdAt = o.optString("created_at", "")
                )
            )
        }
        return out
    }

    private suspend fun fetchUserSongs(ids: List<String>): List<ProfileSongCard> {
        if (ids.isEmpty()) return emptyList()
        val inClause = ids.joinToString(",")
        val res = api.get(
            "posted_songs?select=id,title,artist_name,cover_url,audio_url,play_count" +
                "&user_id=in.($inClause)&is_active=eq.true&order=created_at.desc&limit=40"
        )
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = mutableListOf<ProfileSongCard>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val audio = o.optString("audio_url", "").trim()
            if (audio.isBlank() || audio == "null") continue
            out.add(
                ProfileSongCard(
                    id = o.optString("id", ""),
                    title = o.optString("title", "Untitled"),
                    artistName = o.optString("artist_name", "Creator"),
                    coverUrl = o.optString("cover_url", "").takeIf { it.isNotBlank() && it != "null" },
                    audioUrl = audio,
                    playCount = o.optLong("play_count", 0L)
                )
            )
        }
        return out
    }

    suspend fun toggleFollow(targetUserId: String, currentlyFollowing: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in to follow"))
        if (currentlyFollowing) {
            val r = api.delete("follows?follower_id=eq.$myUid&following_id=eq.$targetUserId")
            if (r.ok) Result.success(false) else Result.failure(IllegalStateException("Could not unfollow"))
        } else {
            val r = api.post(
                "follows",
                JSONObject().put("follower_id", myUid).put("following_id", targetUserId),
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (r.ok) {
                if (targetUserId.isNotBlank() && targetUserId != myUid) {
                    runCatching {
                        val actor = com.banterlore.app.upload.SupabaseClient.currentUserName?.takeIf { it.isNotBlank() }
                            ?: com.banterlore.app.upload.SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() }
                            ?: "Someone"
                        val pushBody = JSONObject()
                            .put("title", "$actor started following you")
                            .put("message", "Tap to view their profile")
                            .put("targetType", "specific")
                            .put("targetUserIds", org.json.JSONArray().put(targetUserId))
                            .put("actionUrl", "/user/$myUid?actor=$myUid")
                            .put("eventType", "follow")
                            .put("eventId", targetUserId)
                            .put("dispatchFcm", true)
                        val fnRes = api.invokeEdgeFunction("send-notification", pushBody)
                        if (!fnRes.ok) {
                            android.util.Log.w("SupabaseProfile", "follow push HTTP ${fnRes.code}: ${fnRes.body.take(180)}")
                        }
                    }
                }
                Result.success(true)
            } else Result.failure(IllegalStateException("Could not follow"))
        }
    }

    suspend fun toggleBlock(targetUserId: String, currentlyBlocked: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in required"))
        if (currentlyBlocked) {
            val r = api.delete("blocked_users?blocker_id=eq.$myUid&blocked_id=eq.$targetUserId")
            if (r.ok) Result.success(false) else Result.failure(IllegalStateException("Could not unblock user"))
        } else {
            val r = api.post(
                "blocked_users",
                JSONObject().put("blocker_id", myUid).put("blocked_id", targetUserId),
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (r.ok) Result.success(true) else Result.failure(IllegalStateException("Could not block user"))
        }
    }

    suspend fun reportUser(targetUserId: String, reason: String): Result<Unit> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in required"))
        val res = api.post(
            "content_reports",
            JSONObject()
                .put("reporter_id", myUid)
                .put("target_id", targetUserId)
                .put("content_type", "user")
                .put("reason", reason.ifBlank { "Inappropriate behavior" })
                .put("status", "pending"),
            prefer = "return=minimal"
        )
        if (res.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not submit report"))
    }

    suspend fun uploadProfilePhoto(uri: Uri, isCover: Boolean): Result<String> {
        val prefix = if (isCover) "covers" else "avatars"
        return api.uploadImageUri(uri, bucket = "media-uploads", prefix = prefix)
    }

    suspend fun checkUsernameAvailable(username: String, currentOwnUsername: String): Boolean {
        val clean = username.trim().lowercase().removePrefix("@")
        if (clean.length < 3) return false
        if (clean == currentOwnUsername.lowercase()) return true
        return SupabaseClient.isUsernameAvailable(clean)
    }

    suspend fun saveProfileSettings(
        displayName: String,
        username: String,
        bio: String,
        country: String,
        avatarUrl: String?,
        coverPhotoUrl: String?,
        isPublic: Boolean,
        showEmail: Boolean,
        showPhone: Boolean,
        showFavorites: Boolean,
        primaryDomain: String = "",
        selectedDomains: List<String> = emptyList(),
        specializations: List<String> = emptyList()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in required"))

        val cleanUsername = username.trim().lowercase().removePrefix("@").replace(Regex("[^a-z0-9._]"), "")
        if (cleanUsername.length < 3) return@withContext Result.failure(IllegalStateException("Username must be at least 3 characters."))

        val payload = JSONObject().apply {
            put("display_name", displayName.trim().ifBlank { cleanUsername })
            put("username", cleanUsername)
            put("bio", bio.trim())
            put("country", country.trim())
            if (!avatarUrl.isNullOrBlank()) put("avatar_url", avatarUrl)
            if (!coverPhotoUrl.isNullOrBlank()) put("cover_photo_url", coverPhotoUrl)
            put("is_public", isPublic)
            put("show_email", showEmail)
            put("show_phone", showPhone)
            put("show_favorites", showFavorites)
            put("primary_domain", primaryDomain.trim())
            put("selected_domains", JSONArray(selectedDomains.map { it.trim() }.filter { it.isNotBlank() }.distinct()))
            put("specializations", JSONArray(specializations.map { it.trim() }.filter { it.isNotBlank() }.distinct()))
            put("niche", specializations.firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: primaryDomain.trim())
        }
        val res = api.patch("profiles?user_id=eq.$myUid", payload, prefer = "return=representation")
        if (res.ok && NativeSupabaseApi.parseJsonArray(res.body).length() > 0) {
            SupabaseClient.persistSession(context, myUid, null, displayName.trim(), cleanUsername)
            return@withContext Result.success(Unit)
        }
        // Upsert fallback if profile row didn't exist yet
        payload.put("user_id", myUid)
        val upsert = api.post("profiles?on_conflict=user_id", payload, prefer = "resolution=merge-duplicates,return=minimal")
        if (upsert.ok) {
            SupabaseClient.persistSession(context, myUid, null, displayName.trim(), cleanUsername)
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(NativeSupabaseApi.extractErrorMessage(upsert.body, "Could not update profile")))
        }
    }

    suspend fun loadBlockedUsers(): Result<List<BlockedUserItem>> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in required"))
        val res = api.get("blocked_users?select=id,blocked_id,created_at&blocker_id=eq.$myUid&order=created_at.desc")
        if (!res.ok) return@withContext Result.failure(IllegalStateException("Could not load blocked users"))
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val blockedIds = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("blocked_id")?.takeIf { id -> id.isNotBlank() } }.distinct()
        val profMap = HashMap<String, Pair<String, String?>>()
        if (blockedIds.isNotEmpty()) {
            val inList = blockedIds.joinToString(",")
            val pRes = api.get("profiles?select=id,user_id,display_name,username,avatar_url&or=(user_id.in.($inList),id.in.($inList))")
            if (pRes.ok) {
                val pArr = NativeSupabaseApi.parseJsonArray(pRes.body)
                for (i in 0 until pArr.length()) {
                    val o = pArr.optJSONObject(i) ?: continue
                    val uid = o.optString("user_id", "")
                    val pid = o.optString("id", "")
                    val dn = o.optString("display_name", "").takeIf { it.isNotBlank() && it != "null" }
                        ?: o.optString("username", "").ifBlank { "User" }
                    val av = o.optString("avatar_url", "").takeIf { it.isNotBlank() && it != "null" }
                    if (uid.isNotBlank()) profMap[uid] = dn to av
                    if (pid.isNotBlank()) profMap[pid] = dn to av
                }
            }
        }
        val out = (0 until arr.length()).mapNotNull { idx ->
            val o = arr.optJSONObject(idx) ?: return@mapNotNull null
            val bid = o.optString("blocked_id", "")
            val info = profMap[bid]
            BlockedUserItem(
                id = o.optString("id", bid),
                blockedUserId = bid,
                displayName = info?.first ?: "User",
                avatarUrl = info?.second,
                createdAt = o.optString("created_at", "")
            )
        }
        Result.success(out)
    }

    suspend fun loadCoinTransactions(): Result<List<CoinTransactionItem>> = withContext(Dispatchers.IO) {
        val myUid = api.currentUserId()
        if (myUid.isNullOrBlank() || !api.isAuthenticated()) return@withContext Result.failure(IllegalStateException("Sign in required"))
        val res = api.get("coin_transactions?select=id,amount,transaction_type,description,status,created_at&user_id=eq.$myUid&order=created_at.desc&limit=100")
        if (!res.ok) return@withContext Result.failure(IllegalStateException("Could not load transactions"))
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = (0 until arr.length()).mapNotNull { idx ->
            val o = arr.optJSONObject(idx) ?: return@mapNotNull null
            CoinTransactionItem(
                id = o.optString("id", idx.toString()),
                amount = o.optLong("amount", 0L),
                type = o.optString("transaction_type", "transaction"),
                description = o.optString("description", "").takeIf { it != "null" } ?: "",
                status = o.optString("status", "completed").takeIf { it != "null" } ?: "completed",
                createdAt = o.optString("created_at", "")
            )
        }
        Result.success(out)
    }

    fun signOut() {
        SupabaseClient.clearSession(context)
    }
}
