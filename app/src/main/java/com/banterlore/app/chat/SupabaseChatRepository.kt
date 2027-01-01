package com.banterlore.app.chat

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SupabaseChatRepository(private val context: Context) {

    val localStore = ChatLocalStore(context)

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val supabaseUrl = SupabaseClient.SUPABASE_URL
    private val anonKey = SupabaseClient.ANON_KEY
    private val jsonMediaType = "application/json".toMediaType()
    private val signedUrlCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getCurrentUserId(): String? {
        SupabaseClient.init(context)
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: prefs.getString("user_id", null)?.takeIf { it.isNotBlank() }
    }

    fun getMyDisplayName(): String {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserName?.takeIf { it.isNotBlank() }
            ?: prefs.getString("username", null)?.takeIf { it.isNotBlank() }
            ?: "You"
    }

    fun getMyAvatarUrl(): String? {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return prefs.getString("avatar_url", null)?.takeIf { it.isNotBlank() && it != "null" }
    }

    fun getMyInitials(): String {
        val name = getMyDisplayName().trim()
        val parts = name.split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.isNotEmpty() -> parts[0].take(2).uppercase()
            else -> "ME"
        }
    }

    fun isAuthenticated(): Boolean {
        SupabaseClient.init(context)
        val tok = SupabaseClient.currentUserToken
        return !getCurrentUserId().isNullOrBlank() && !tok.isNullOrBlank() && tok != anonKey
    }

    private fun currentAccessToken(): String {
        SupabaseClient.init(context)
        return SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: anonKey
    }

    private suspend fun getMyAllIds(): List<String> {
        val uid = getCurrentUserId() ?: return emptyList()
        val ids = mutableListOf(uid)
        try {
            val pid = SupabaseClient.resolveProfileId(uid, currentAccessToken(), context)
            if (!pid.isNullOrBlank() && pid != uid) ids.add(pid)
        } catch (_: Exception) {}
        return ids.distinct()
    }

    private fun executeWithAuthRetry(buildRequest: (String) -> Request): Pair<Boolean, Pair<Int, String>> {
        val expectedUserId = getCurrentUserId()?.takeIf { it.isNotBlank() }
            ?: return false to (401 to "No authenticated account")
        var token = currentAccessToken()
        if (SupabaseClient.extractJwtSub(token) != expectedUserId) {
            return false to (401 to "Session identity changed")
        }
        for (attempt in 0..1) {
            var shouldRetry = false
            var resultPair: Pair<Boolean, Pair<Int, String>>? = null
            client.newCall(buildRequest(token)).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                // Discard even a successful response if the active account changed while it was in flight.
                if (getCurrentUserId() != expectedUserId ||
                    SupabaseClient.extractJwtSub(token) != expectedUserId
                ) {
                    resultPair = false to (401 to "Account changed during request")
                } else if (resp.isSuccessful) {
                    resultPair = true to (resp.code to body)
                } else if (attempt == 0 && (resp.code == 401 || resp.code == 403 || body.contains("JWT", ignoreCase = true))) {
                    val refreshed = SupabaseClient.refreshAccessTokenBlocking(context, force = false)
                    if (getCurrentUserId() == expectedUserId &&
                        !refreshed.isNullOrBlank() &&
                        SupabaseClient.extractJwtSub(refreshed) == expectedUserId &&
                        refreshed != token
                    ) {
                        token = refreshed
                        shouldRetry = true
                    } else {
                        resultPair = false to (resp.code to "Session changed or expired")
                    }
                } else {
                    resultPair = false to (resp.code to body)
                }
            }
            if (resultPair != null) return resultPair!!
            if (!shouldRetry) break
        }
        return false to (401 to "")
    }

    private fun encode(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun cleanStr(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        val v = o.optString(key, "").trim()
        return if (v.equals("null", true) || v.equals("undefined", true)) "" else v
    }

    private fun parseIsoInstant(iso: String?): Instant {
        if (iso.isNullOrBlank()) return Instant.EPOCH
        return try {
            OffsetDateTime.parse(iso).toInstant()
        } catch (_: Exception) {
            try {
                Instant.parse(iso)
            } catch (_: Exception) {
                Instant.EPOCH
            }
        }
    }

    // region Inbox Snapshot (Merged DMs + Chronological Mutual Friends + Stories + Groups)
    suspend fun loadInboxSnapshot(): Result<InboxSnapshot> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext Result.failure(IllegalStateException("Please sign in to view your messages."))

            coroutineScope {
                val convDef = async { loadConversations() }
                val friendsDef = async { loadFriendsWithTimestamps() }
                val storiesDef = async { loadStoriesBar() }
                val groupsDef = async { loadGroups() }

                val convResult = convDef.await()
                val friends = friendsDef.await()
                val stories = storiesDef.await()
                val groups = groupsDef.await()

                if (convResult.isFailure && friends.isEmpty() && groups.isEmpty()) {
                    return@coroutineScope Result.failure(
                        convResult.exceptionOrNull() ?: IllegalStateException("Could not load messages.")
                    )
                }

                val conversations = convResult.getOrDefault(emptyList())
                val pinnedIds = localStore.getPinnedChatIds()
                val convPartnerIds = HashSet<String>()
                val rows = mutableListOf<InboxRow>()

                conversations.forEach { conv ->
                    convPartnerIds.add(conv.partner.userId)
                    conv.partner.altId?.let { convPartnerIds.add(it) }
                    val enriched = conv.copy(isPinned = conv.partner.userId in pinnedIds)
                    rows.add(InboxRow.ConversationItem(enriched))
                }

                // Merge mutual friends with NO DM messages yet directly into the chronological Chats list
                // sorted by the timestamp they became mutual friends (later of the two follow dates).
                friends.forEach { friend ->
                    val alreadyChatted = friend.userId in convPartnerIds ||
                        (friend.altId != null && friend.altId in convPartnerIds)
                    if (!alreadyChatted) {
                        rows.add(
                            InboxRow.NewFriendItem(
                                partner = friend,
                                connectedAtIso = friend.friendSinceIso ?: ""
                            )
                        )
                    }
                }

                val sortedRows = rows.sortedWith(
                    compareByDescending<InboxRow> {
                        it is InboxRow.ConversationItem && it.conversation.isPinned
                    }.thenByDescending { parseIsoInstant(it.sortTimeIso) }
                )

                val resultSnapshot = InboxSnapshot(
                    rows = sortedRows,
                    friends = friends,
                    stories = stories,
                    groups = groups
                )
                localStore.saveCachedInboxSnapshot(resultSnapshot)
                Result.success(resultSnapshot)
            }
        } catch (e: Exception) {
            Log.w(TAG, "loadInboxSnapshot error: ${e.message}")
            Result.failure(IllegalStateException("Network error loading messages."))
        }
    }

    suspend fun loadConversations(): Result<List<ChatConversation>> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext Result.failure(IllegalStateException("Please sign in to view your messages."))

            val orFilter = myIds.flatMap { id -> listOf("sender_id.eq.$id", "receiver_id.eq.$id") }.joinToString(",")
            val url = "$supabaseUrl/rest/v1/direct_messages?select=id,sender_id,receiver_id,message,created_at,is_read,media_type,media_url&or=($orFilter)&order=created_at.desc&limit=350"
            val (ok, codeBody) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (!ok) {
                return@withContext Result.failure(IllegalStateException("Couldn't load conversations (${codeBody.first})."))
            }

            val arr = JSONArray(codeBody.second.ifBlank { "[]" })
            val myIdSet = myIds.toSet()

            data class ThreadAgg(
                val partnerId: String,
                var lastMsg: String,
                var lastAt: String,
                var lastFromMe: Boolean,
                var lastRead: Boolean,
                var lastDeleted: Boolean,
                var unread: Int
            )

            val aggMap = LinkedHashMap<String, ThreadAgg>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val sender = cleanStr(obj, "sender_id")
                val receiver = cleanStr(obj, "receiver_id")
                if (sender.isBlank() || receiver.isBlank()) continue
                val isMine = sender in myIdSet
                val partnerId = if (isMine) receiver else sender
                if (partnerId in myIdSet) continue

                val rawText = cleanStr(obj, "message")
                val mediaType = cleanStr(obj, "media_type")
                val isDeleted = rawText == "[Message deleted]"
                val preview = when {
                    isDeleted -> "[Message deleted]"
                    rawText.isNotBlank() -> rawText
                    mediaType.startsWith("image/gif") || mediaType == "gif" -> "GIF"
                    mediaType == "sticker" -> "Sticker"
                    mediaType.startsWith("image") -> "Photo"
                    mediaType.startsWith("video") -> "Video"
                    mediaType.startsWith("audio") -> "Voice note"
                    cleanStr(obj, "media_url").isNotBlank() -> "Attachment"
                    else -> "Message"
                }
                val createdAt = cleanStr(obj, "created_at")
                val isRead = obj.optBoolean("is_read", false)

                val existing = aggMap[partnerId]
                if (existing == null) {
                    aggMap[partnerId] = ThreadAgg(
                        partnerId = partnerId,
                        lastMsg = preview,
                        lastAt = createdAt,
                        lastFromMe = isMine,
                        lastRead = isRead,
                        lastDeleted = isDeleted,
                        unread = if (!isMine && !isRead) 1 else 0
                    )
                } else if (!isMine && !isRead) {
                    existing.unread += 1
                }
            }

            val partnerIds = aggMap.keys.toList()
            val profiles = fetchProfilesMap(partnerIds)
            val allCandidateIds = (partnerIds + profiles.values.flatMap { listOfNotNull(it.userId, it.altId) }).distinct()
            val presence = fetchPresenceMap(allCandidateIds)
            val verified = fetchVerifiedSet(allCandidateIds)
            val liveMap = fetchActiveLiveStreamsMap()
            val pinnedIds = localStore.getPinnedChatIds()

            val conversations = aggMap.values.map { agg ->
                val prof = profiles[agg.partnerId]
                val canonicalId = prof?.userId?.takeIf { it.isNotBlank() } ?: agg.partnerId
                val altId = prof?.altId ?: if (canonicalId != agg.partnerId) agg.partnerId else null
                val pres = presence[agg.partnerId] ?: presence[canonicalId] ?: altId?.let { presence[it] }
                val streamId = liveMap[canonicalId] ?: liveMap[agg.partnerId] ?: altId?.let { liveMap[it] }
                ChatConversation(
                    partner = ChatPartner(
                        userId = canonicalId,
                        altId = altId,
                        displayName = prof?.displayName?.takeIf { it.isNotBlank() }
                            ?: prof?.username?.takeIf { it.isNotBlank() }
                            ?: "BanterLore User",
                        username = prof?.username.orEmpty(),
                        avatarUrl = prof?.avatarUrl,
                        isVerified = (agg.partnerId in verified) || (canonicalId in verified),
                        isOnline = pres?.first == true,
                        lastSeenAt = pres?.second,
                        isLive = !streamId.isNullOrBlank(),
                        liveStreamId = streamId
                    ),
                    lastMessage = agg.lastMsg,
                    lastMessageAt = agg.lastAt,
                    lastMessageFromMe = agg.lastFromMe,
                    lastMessageRead = agg.lastRead,
                    lastMessageDeleted = agg.lastDeleted,
                    unreadCount = agg.unread,
                    isPinned = canonicalId in pinnedIds
                )
            }
            Result.success(conversations)
        } catch (e: Exception) {
            Log.w(TAG, "loadConversations error: ${e.message}")
            Result.failure(IllegalStateException("Network error loading messages."))
        }
    }

    /**
     * Backwards-compatible alias for legacy callers (e.g. older NativeChatScreens.kt).
     */
    suspend fun loadFriends(): List<ChatPartner> = loadFriendsWithTimestamps()

    /**
     * Loads mutual-follow friends enriched with the exact friendship timestamp
     * (max(my_follow.created_at, their_follow.created_at)) so new friends sort
     * chronologically alongside DM chats inside the main Chats list.
     */
    suspend fun loadFriendsWithTimestamps(): List<ChatPartner> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext emptyList()
            val myIdSet = myIds.toSet()
            val inClause = myIds.joinToString(",")

            val followingTimes = mutableMapOf<String, String>()
            val followersTimes = mutableMapOf<String, String>()

            val (okOut, resOut) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/follows?select=following_id,created_at&follower_id=in.($inClause)&limit=500")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (okOut) {
                val arr = JSONArray(resOut.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fid = cleanStr(o, "following_id")
                    if (fid.isNotBlank() && fid !in myIdSet) {
                        followingTimes[fid] = cleanStr(o, "created_at")
                    }
                }
            }

            val (okIn, resIn) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/follows?select=follower_id,created_at&following_id=in.($inClause)&limit=500")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (okIn) {
                val arr = JSONArray(resIn.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fid = cleanStr(o, "follower_id")
                    if (fid.isNotBlank() && fid !in myIdSet) {
                        followersTimes[fid] = cleanStr(o, "created_at")
                    }
                }
            }

            if (followingTimes.isEmpty() || followersTimes.isEmpty()) return@withContext emptyList()

            val unionIds = (followingTimes.keys + followersTimes.keys).toList()
            val profiles = fetchProfilesMap(unionIds)

            fun canonicalKey(rawId: String): String =
                profiles[rawId]?.userId?.takeIf { it.isNotBlank() } ?: rawId

            val outCanon = mutableMapOf<String, String>()
            followingTimes.forEach { (id, ts) ->
                val ck = canonicalKey(id)
                if (ck !in outCanon || parseIsoInstant(ts).isAfter(parseIsoInstant(outCanon[ck]))) {
                    outCanon[ck] = ts
                }
            }
            val inCanon = mutableMapOf<String, String>()
            followersTimes.forEach { (id, ts) ->
                val ck = canonicalKey(id)
                if (ck !in inCanon || parseIsoInstant(ts).isAfter(parseIsoInstant(inCanon[ck]))) {
                    inCanon[ck] = ts
                }
            }

            val mutualCanon = outCanon.keys.intersect(inCanon.keys)
            if (mutualCanon.isEmpty()) return@withContext emptyList()

            val allFriendIds = (mutualCanon + mutualCanon.mapNotNull { profiles[it]?.altId }).distinct()
            val presence = fetchPresenceMap(allFriendIds)
            val verified = fetchVerifiedSet(allFriendIds)
            val liveMap = fetchActiveLiveStreamsMap()

            mutualCanon.mapNotNull { uid ->
                val prof = profiles[uid]
                if (uid in myIdSet || (prof?.altId != null && prof.altId in myIdSet)) return@mapNotNull null
                val altId = prof?.altId
                val pres = presence[uid] ?: altId?.let { presence[it] }
                val streamId = liveMap[uid] ?: altId?.let { liveMap[it] }
                val tOut = outCanon[uid].orEmpty()
                val tIn = inCanon[uid].orEmpty()
                val connectedIso = if (parseIsoInstant(tOut).isAfter(parseIsoInstant(tIn))) tOut else tIn
                ChatPartner(
                    userId = uid,
                    altId = altId,
                    displayName = prof?.displayName?.takeIf { it.isNotBlank() }
                        ?: prof?.username?.takeIf { it.isNotBlank() }
                        ?: "BanterLore User",
                    username = prof?.username.orEmpty(),
                    avatarUrl = prof?.avatarUrl,
                    isVerified = (uid in verified) || (altId != null && altId in verified),
                    isOnline = pres?.first == true,
                    lastSeenAt = pres?.second,
                    isLive = !streamId.isNullOrBlank(),
                    liveStreamId = streamId,
                    isFriend = true,
                    friendSinceIso = connectedIso
                )
            }.sortedByDescending { parseIsoInstant(it.friendSinceIso) }
        } catch (e: Exception) {
            Log.w(TAG, "loadFriendsWithTimestamps error: ${e.message}")
            emptyList()
        }
    }
    // endregion

    // region Stories / Status Bar (Strictly 24h stories only)
    suspend fun loadStoriesBar(): List<StoryRingGroup> = withContext(Dispatchers.IO) {
        val myUid = getCurrentUserId()
        val myIds = getMyAllIds().toSet()
        val sinceIso = Instant.now().minus(Duration.ofHours(24)).toString()
        val viewedIds = localStore.getViewedStoryIds()
        val hiddenIds = localStore.getStorySettings().hiddenUserIds

        val grouped = LinkedHashMap<String, MutableList<StoryEntry>>()
        try {
            val url = "$supabaseUrl/rest/v1/stories?select=id,title,description,cover_image_url,author_id,is_published,created_at&is_published=eq.true&created_at=gte.${encode(sinceIso)}&order=created_at.asc&limit=100"
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (ok) {
                val arr = JSONArray(res.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = cleanStr(o, "id")
                    val authorId = cleanStr(o, "author_id")
                    if (id.isBlank() || authorId.isBlank()) continue
                    if (authorId in hiddenIds && authorId !in myIds) continue
                    grouped.getOrPut(authorId) { mutableListOf() }.add(
                        StoryEntry(
                            id = id,
                            authorId = authorId,
                            title = cleanStr(o, "title"),
                            description = cleanStr(o, "description"),
                            imageUrl = cleanStr(o, "cover_image_url").ifBlank { null },
                            createdAt = cleanStr(o, "created_at")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "loadStoriesBar error: ${e.message}")
        }

        val authorIds = grouped.keys.toList()
        val profiles = if (authorIds.isNotEmpty()) fetchProfilesMap(authorIds) else emptyMap()
        val verifiedAuthors = fetchVerifiedSet(authorIds)
        val out = mutableListOf<StoryRingGroup>()

        // My Status is always first
        val myStories = grouped.entries.filter { it.key in myIds }.flatMap { it.value }
        out.add(
            StoryRingGroup(
                authorId = myUid.orEmpty(),
                displayName = if (myStories.isNotEmpty()) "My Status" else "Add Status",
                avatarUrl = getMyAvatarUrl(),
                isMine = true,
                hasUnread = myStories.isNotEmpty(),
                stories = myStories
            )
        )

        grouped.entries
            .filter { it.key !in myIds }
            .forEach { (aid, list) ->
                val p = profiles[aid]
                val name = p?.displayName?.takeIf { it.isNotBlank() }
                    ?: p?.username?.takeIf { it.isNotBlank() }
                    ?: "Creator"
                out.add(
                    StoryRingGroup(
                        authorId = aid,
                        displayName = name,
                        avatarUrl = p?.avatarUrl,
                        isMine = false,
                        hasUnread = list.any { it.id !in viewedIds },
                        isVerified = aid in verifiedAuthors,
                        stories = list
                    )
                )
            }
        out
    }

    suspend fun publishStory(uri: Uri, caption: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in to post a status."))
        val uploadRes = uploadMediaToBucket(uri, bucket = "media-uploads", folder = "stories/$uid")
        val mediaUrl = uploadRes.getOrNull()?.first
            ?: return@withContext Result.failure(uploadRes.exceptionOrNull() ?: IllegalStateException("Couldn't upload status."))
        val payload = JSONObject().apply {
            put("author_id", uid)
            put("title", caption.trim().ifBlank { "Status update" })
            put("description", caption.trim())
            put("cover_image_url", mediaUrl)
            put("is_published", true)
        }
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/stories")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (ok) Result.success(Unit) else Result.failure(IllegalStateException("Couldn't publish status (${res.first})."))
    }
    // endregion

    // region Groups (List, Create, Join, Messages)
    private fun fetchMyPendingJoinRequestGroupIds(): Set<String> {
        val local = localStore.getPendingJoinRequestGroupIds().toMutableSet()
        try {
            val uid = getCurrentUserId() ?: return local
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_join_requests?select=group_id,status&user_id=eq.$uid&status=eq.pending")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (ok) {
                val arr = JSONArray(res.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val gid = arr.optJSONObject(i)?.let { cleanStr(it, "group_id") }.orEmpty()
                    if (gid.isNotBlank()) {
                        local.add(gid)
                        localStore.setPendingJoinRequest(gid, true)
                    }
                }
            }
        } catch (_: Exception) {}
        return local
    }

    private fun parseGroupObject(
        o: JSONObject,
        myIds: Set<String>,
        pendingGroupIds: Set<String>
    ): GroupItem? {
        val id = cleanStr(o, "id")
        if (id.isBlank()) return null
        val name = cleanStr(o, "name").ifBlank { "Community Group" }
        val desc = cleanStr(o, "description").ifBlank { "Tap to view group" }
        val rawAvatar = cleanStr(o, "avatar_url")
            .ifBlank { cleanStr(o, "image_url") }
            .ifBlank { cleanStr(o, "cover_url") }
        val avatar = rawAvatar.takeIf { it.isNotBlank() }?.let { raw ->
            when {
                raw.startsWith("http") -> raw
                raw.startsWith("/") -> "$supabaseUrl$raw"
                else -> "$supabaseUrl/storage/v1/object/public/$raw"
            }
        }
        val createdBy = cleanStr(o, "created_by")
        val membersArr = o.optJSONArray("group_members")
        var memberCount = o.optInt("member_count", 0)
        var isMember = createdBy in myIds || o.optBoolean("is_member", false)
        var isAdmin = createdBy in myIds || o.optBoolean("is_admin", false)
        if (membersArr != null) {
            if (membersArr.length() > memberCount) memberCount = membersArr.length()
            for (j in 0 until membersArr.length()) {
                val mo = membersArr.optJSONObject(j) ?: continue
                val mUid = cleanStr(mo, "user_id")
                val role = cleanStr(mo, "role").lowercase(Locale.ROOT)
                if (mUid in myIds) {
                    isMember = true
                    if (role == "admin" || role == "owner" || role == "creator") isAdmin = true
                }
            }
        }
        if (memberCount < 1) memberCount = 1
        val createdAt = cleanStr(o, "updated_at").ifBlank { cleanStr(o, "created_at") }
        val isRecent = Duration.between(parseIsoInstant(createdAt), Instant.now()).toHours() in 0..48
        // Respect explicit is_private=true ONLY (do NOT flip legacy rows where both is_public and is_private defaulted to false)
        val isPrivate = o.optBoolean("is_private", false)
        val requireApproval = o.optBoolean("require_admin_approval", isPrivate)
        val whoSend = cleanStr(o, "who_can_send_messages").ifBlank { "all" }
        val whoEdit = cleanStr(o, "who_can_edit_group_info").ifBlank { "all" }
        val whoAdd = cleanStr(o, "who_can_add_members").ifBlank { "all" }
        val slowMode = o.optInt("slow_mode_seconds", 0).coerceAtLeast(0)
        // Backend never returns invite_code (hash-only invites); only a code
        // this admin device created via create_group_invite is kept locally.
        val inviteCode = localStore.getGroupInviteCode(id).ifBlank { null }
        val hasPending = !isMember && (id in pendingGroupIds)
        if (isMember && id in pendingGroupIds) {
            localStore.setPendingJoinRequest(id, false)
        }
        return GroupItem(
            id = id,
            name = name,
            description = desc,
            avatarUrl = avatar,
            createdBy = createdBy,
            isPrivate = isPrivate,
            memberCount = memberCount,
            isMember = isMember,
            isHot = isRecent || memberCount >= 5,
            updatedAt = createdAt,
            requireAdminApproval = requireApproval,
            whoCanSendMessages = whoSend,
            whoCanEditGroupInfo = whoEdit,
            whoCanAddMembers = whoAdd,
            slowModeSeconds = slowMode,
            inviteCode = inviteCode,
            hasPendingJoinRequest = hasPending,
            isAdmin = isAdmin,
            isCreator = createdBy.isNotBlank() && createdBy in myIds
        )
    }

    /** POST a backend-contract RPC; returns (ok, (httpCode, body)). */
    private fun postGroupRpc(name: String, body: JSONObject): Pair<Boolean, Pair<Int, String>> =
        executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/$name")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody(jsonMediaType))
                .build()
        }

    private fun rpcObject(body: String): JSONObject? {
        val trimmed = body.trim()
        return try {
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun fetchGroupsByQuery(
        query: String,
        myIds: Set<String>,
        pendingGroupIds: Set<String>
    ): List<GroupItem>? {
        var (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/groups?select=*,group_members(user_id,role)&$query")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .build()
        }
        if (!ok) {
            val fb = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/groups?select=*&$query")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            ok = fb.first
            res = fb.second
        }
        if (!ok) return null
        val arr = JSONArray(res.second.ifBlank { "[]" })
        val out = mutableListOf<GroupItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseGroupObject(o, myIds, pendingGroupIds)?.let { out.add(it) }
        }
        return out
    }

    /**
     * Discover + My Groups in one list.
     *
     * Discover is public groups only. My Groups is fetched separately by
     * membership (and by creator) so a user's own groups never fall off the
     * end of the newest-first discover page — that truncation is what made
     * joined groups "disappear". Private groups are included ONLY when the
     * user is a member: a private group must never appear in discover, the
     * Private Groups page, or search for a non-member. A non-member reaches
     * one only through an exact invite link/code (loadGroupByInviteCode).
     */
    suspend fun loadGroups(): List<GroupItem> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds().toSet()
            val pendingGroupIds = fetchMyPendingJoinRequestGroupIds()
            val deletedIds = localStore.getDeletedGroupIds()

            // Backend contract: search_groups = discover (public + private
            // groups I belong to); list_my_private_groups = my private page.
            val rpcDiscover = mutableListOf<GroupItem>()
            var rpcOk = false
            val (searchOk, searchRes) = postGroupRpc(
                "search_groups",
                JSONObject().put("p_query", "").put("p_limit", 100)
            )
            if (searchOk) {
                rpcOk = true
                val arr = try { JSONArray(searchRes.second.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { o ->
                        parseGroupObject(o, myIds, pendingGroupIds)?.let { rpcDiscover.add(it) }
                    }
                }
            }
            val (privOk, privRes) = postGroupRpc(
                "list_my_private_groups",
                JSONObject().put("p_limit", 200)
            )
            if (privOk) {
                rpcOk = true
                val privArr = rpcObject(privRes.second)?.optJSONArray("groups")
                if (privArr != null) {
                    for (i in 0 until privArr.length()) {
                        privArr.optJSONObject(i)?.let { o ->
                            parseGroupObject(o, myIds, pendingGroupIds)?.let { rpcDiscover.add(it) }
                        }
                    }
                }
            }
            val discover = if (rpcOk) rpcDiscover else fetchGroupsByQuery(
                "is_private=eq.false&order=created_at.desc&limit=80",
                myIds, pendingGroupIds
            )

            // My memberships, regardless of how old the group is.
            val myGroupIds = LinkedHashSet<String>()
            if (myIds.isNotEmpty()) {
                val inClause = myIds.joinToString(",") { encode(it) }
                val (memOk, memRes) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/group_members?select=group_id&user_id=in.($inClause)&limit=500")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .build()
                }
                if (memOk) {
                    val arr = JSONArray(memRes.second.ifBlank { "[]" })
                    for (i in 0 until arr.length()) {
                        val gid = arr.optJSONObject(i)?.let { cleanStr(it, "group_id") }.orEmpty()
                        if (gid.isNotBlank()) myGroupIds.add(gid)
                    }
                }
            }
            val mine = if (myGroupIds.isEmpty()) {
                emptyList()
            } else {
                // Chunk the id list so the URL stays bounded.
                myGroupIds.chunked(50).flatMap { chunk ->
                    fetchGroupsByQuery(
                        "id=in.(${chunk.joinToString(",") { encode(it) }})&limit=50",
                        myIds, pendingGroupIds
                    ).orEmpty()
                }
            }
            // Groups I created, even if my member row is missing.
            val created = if (myIds.isEmpty()) {
                emptyList()
            } else {
                val inClause = myIds.joinToString(",") { encode(it) }
                fetchGroupsByQuery(
                    "created_by=in.($inClause)&order=created_at.desc&limit=200",
                    myIds, pendingGroupIds
                ).orEmpty()
            }

            if (discover == null && mine.isEmpty() && created.isEmpty()) {
                return@withContext localStore.getCachedInboxSnapshot()?.groups
                    .orEmpty()
                    .filter { GroupChatUiState.isVisibleInList(it.isPrivate, it.isMember) }
            }

            val merged = LinkedHashMap<String, GroupItem>()
            // Mine/created first so membership state wins over discover rows.
            (mine + created + discover.orEmpty()).forEach { g ->
                val existing = merged[g.id]
                merged[g.id] = when {
                    existing == null -> g
                    // Keep the row that knows I am a member/admin.
                    g.isMember && !existing.isMember -> g
                    existing.isMember && !g.isMember -> existing
                    else -> existing
                }
            }
            merged.values
                .filter { it.id !in deletedIds }
                .filter { GroupChatUiState.isVisibleInList(it.isPrivate, it.isMember) }
                .sortedWith(
                    compareByDescending<GroupItem> { it.isMember }
                        .thenByDescending { parseIsoInstant(it.updatedAt) }
                )
        } catch (e: Exception) {
            Log.w(TAG, "loadGroups error: ${e.message}")
            localStore.getCachedInboxSnapshot()?.groups
                .orEmpty()
                .filter { GroupChatUiState.isVisibleInList(it.isPrivate, it.isMember) }
        }
    }

    /**
     * Resolve an exact invite code/link to its group. This is the ONLY way a
     * non-member can find a private group, so the lookup is exact-match only
     * (never name/description search).
     *
     * Backend contract: rpc/preview_group_invite(p_invite_code text) ->
     * {success, status, group_id, name, description, avatar_url, is_private,
     * member_count, is_member, expires_at}. Joining is redeem_group_invite.
     */
    suspend fun loadGroupByInviteCode(code: String): GroupItem? = withContext(Dispatchers.IO) {
        val clean = code.trim()
        if (clean.isBlank()) return@withContext null
        try {
            val myIds = getMyAllIds().toSet()
            val pendingGroupIds = fetchMyPendingJoinRequestGroupIds()
            val (ok, res) = postGroupRpc(
                "preview_group_invite",
                JSONObject().put("p_invite_code", clean)
            )
            if (ok) {
                val obj = rpcObject(res.second)
                if (obj != null && obj.optBoolean("success", false)) {
                    val gid = cleanStr(obj, "group_id")
                    // Full row when readable (public group or already member).
                    if (gid.isNotBlank()) {
                        loadGroupById(gid)?.let { return@withContext it.copy(inviteCode = clean) }
                    }
                    // Private non-member: preview metadata only, join UI only.
                    val synthetic = JSONObject().apply {
                        put("id", gid)
                        put("name", cleanStr(obj, "name"))
                        put("description", cleanStr(obj, "description"))
                        put("avatar_url", cleanStr(obj, "avatar_url"))
                        put("is_private", obj.optBoolean("is_private", true))
                        put("is_public", !obj.optBoolean("is_private", true))
                        put("member_count", obj.optInt("member_count", 1))
                        put("is_member", obj.optBoolean("is_member", false))
                    }
                    parseGroupObject(synthetic, myIds, pendingGroupIds)
                        ?.let { return@withContext it.copy(inviteCode = clean) }
                }
                // Invalid/expired/revoked invite: no table fallback (the
                // plaintext invite_code column is nulled server-side).
                return@withContext null
            }
            // Legacy group_invite=<groupId> links: get_group only ever
            // returns public groups or groups I belong to.
            if (clean.matches(Regex("[0-9a-fA-F-]{36}"))) {
                return@withContext loadGroupById(clean)
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "loadGroupByInviteCode error: ${e.message}")
            null
        }
    }

    suspend fun loadGroupById(groupId: String): GroupItem? = withContext(Dispatchers.IO) {
        val cleanId = groupId.trim()
        if (cleanId.isBlank()) return@withContext null
        try {
            val myIds = getMyAllIds().toSet()
            val pendingGroupIds = fetchMyPendingJoinRequestGroupIds()
            // Backend contract: get_group(p_group_id) -> group JSON or null
            // (null for a private group I do not belong to: no leak).
            val (rpcOk, rpcRes) = postGroupRpc(
                "get_group",
                JSONObject().put("p_group_id", cleanId)
            )
            if (rpcOk) {
                if (rpcRes.second.trim() == "null") return@withContext null
                rpcObject(rpcRes.second)?.let { obj ->
                    parseGroupObject(obj, myIds, pendingGroupIds)?.let { return@withContext it }
                }
            }
            val encodedId = URLEncoder.encode(cleanId, "UTF-8")
            var url = "$supabaseUrl/rest/v1/groups?select=*,group_members(user_id,role)&id=eq.$encodedId&limit=1"
            var (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (!ok) {
                url = "$supabaseUrl/rest/v1/groups?select=*&id=eq.$encodedId&limit=1"
                val fb = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url(url)
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .build()
                }
                ok = fb.first
                res = fb.second
            }
            if (!ok) return@withContext null
            val o = JSONArray(res.second.ifBlank { "[]" }).optJSONObject(0) ?: return@withContext null
            parseGroupObject(o, myIds, pendingGroupIds)
        } catch (e: Exception) {
            Log.w(TAG, "loadGroupById error: ${e.message}")
            null
        }
    }

    suspend fun createGroup(
        name: String,
        description: String,
        isPrivate: Boolean,
        participantIds: List<String>
    ): Result<GroupItem> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val cleanName = name.trim()
        if (cleanName.isBlank()) return@withContext Result.failure(IllegalStateException("Enter a group name."))

        val payload = JSONObject().apply {
            put("name", cleanName)
            put("description", description.trim())
            put("created_by", uid)
            put("is_private", isPrivate)
            put("is_public", !isPrivate)
        }
        var (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/groups")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=representation")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (!ok) {
            // Fallback without is_private / is_public mismatch
            val minimal = JSONObject().apply {
                put("name", cleanName)
                put("description", description.trim())
                put("created_by", uid)
                put("is_public", !isPrivate)
            }
            val retry = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/groups")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .post(minimal.toString().toRequestBody(jsonMediaType))
                    .build()
            }
            ok = retry.first
            res = retry.second
        }
        if (!ok) return@withContext Result.failure(IllegalStateException("Could not create group (${res.first})."))

        val obj = JSONArray(res.second.ifBlank { "[]" }).optJSONObject(0)
            ?: return@withContext Result.failure(IllegalStateException("Group created without response."))
        val gid = cleanStr(obj, "id")

        // Add creator as admin + selected participants as members
        val adminRow = JSONObject().put("group_id", gid).put("user_id", uid).put("role", "admin")
        executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_members")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                .post(adminRow.toString().toRequestBody(jsonMediaType))
                .build()
        }
        val extra = participantIds.filter { it.isNotBlank() && it != uid }.distinct()
        if (extra.isNotEmpty()) {
            val batch = JSONArray()
            extra.forEach { mid ->
                batch.put(JSONObject().put("group_id", gid).put("user_id", mid).put("role", "member"))
            }
            executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_members")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                    .post(batch.toString().toRequestBody(jsonMediaType))
                    .build()
            }
        }

        Result.success(
            GroupItem(
                id = gid,
                name = cleanName,
                description = description.trim().ifBlank { "Tap to view group" },
                createdBy = uid,
                isPrivate = isPrivate,
                memberCount = 1 + extra.size,
                isMember = true,
                isHot = true,
                updatedAt = cleanStr(obj, "created_at").ifBlank { Instant.now().toString() },
                requireAdminApproval = isPrivate,
                inviteCode = localStore.getGroupInviteCode(gid).ifBlank { null },
                isAdmin = true
            )
        )
    }

    suspend fun joinGroup(groupId: String): Boolean = joinGroupDetailed(groupId).isSuccess

    suspend fun joinGroupDetailed(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanGroupId = groupId.trim()
        if (cleanGroupId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid group."))
        }
        val uid = getCurrentUserId()
            ?: return@withContext Result.failure(IllegalStateException("Please sign in to join groups."))
        val myIds = (getMyAllIds() + uid).filter { it.isNotBlank() }.distinct()

        // Prefer the server-side RPC. Never bypass an RPC authorization failure with
        // a direct table insert; only use the compatibility path when the RPC is absent.
        val rpcBody = JSONObject().put("p_group_id", cleanGroupId).toString()
        val (rpcOk, rpcRes) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/join_public_group")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .post(rpcBody.toRequestBody(jsonMediaType))
                .build()
        }
        if (rpcOk) {
            val raw = rpcRes.second.trim()
            val rpcObj = try {
                when {
                    raw.startsWith("{") -> JSONObject(raw)
                    raw.startsWith("[") -> JSONArray(raw).optJSONObject(0)
                    else -> null
                }
            } catch (_: Exception) { null }
            val status = rpcObj?.optString("status").orEmpty()
            if (status == "request_required" || rpcObj?.optBoolean("requires_request", false) == true) {
                return@withContext Result.failure(
                    IllegalStateException("This group requires admin approval. Please send a join request.")
                )
            }
            if (rpcObj?.has("success") == true && !rpcObj.optBoolean("success")) {
                return@withContext Result.failure(
                    IllegalStateException(rpcObj.optString("error").ifBlank { "Could not join group." })
                )
            }
            if (!rpcObj?.optString("error").isNullOrBlank()) {
                return@withContext Result.failure(IllegalStateException(rpcObj?.optString("error").orEmpty()))
            }
            if (raw == "false") {
                return@withContext Result.failure(IllegalStateException("Could not join group."))
            }
            return@withContext Result.success(Unit)
        }

        val rpcError = rpcRes.second.lowercase()
        val rpcMissing = rpcRes.first == 404 ||
            rpcError.contains("pgrst202") ||
            rpcError.contains("could not find the function") ||
            rpcError.contains("function public.join_public_group")
        if (!rpcMissing) {
            Log.w(TAG, "join_public_group RPC failed (${rpcRes.first}): ${rpcRes.second.take(220)}")
            return@withContext Result.failure(
                IllegalStateException("Could not join group (${rpcRes.first}). ${rpcRes.second.take(140)}")
            )
        }

        // Compatibility path for older production schemas. Read membership using
        // both known IDs, but create new membership only for auth.uid(), which is
        // the identity enforced by the live group_members INSERT policy.
        val idFilter = if (myIds.size == 1) {
            "user_id=eq.${encode(myIds.first())}"
        } else {
            "user_id=in.(${myIds.joinToString(",") { encode(it) }})"
        }
        val (existingOk, existingRes) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_members?select=id&group_id=eq.${encode(cleanGroupId)}&$idFilter&limit=1")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .build()
        }
        if (existingOk) {
            val existing = try { JSONArray(existingRes.second.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
            if (existing.length() > 0) return@withContext Result.success(Unit)
        } else {
            Log.w(TAG, "Could not verify existing group membership (${existingRes.first}): ${existingRes.second.take(180)}")
            return@withContext Result.failure(
                IllegalStateException("Could not verify group membership. Please refresh and try again.")
            )
        }

        var lastCode = 0
        var lastBody = ""
        val payloads = listOf(
            JSONObject().put("group_id", cleanGroupId).put("user_id", uid).put("role", "member"),
            JSONObject().put("group_id", cleanGroupId).put("user_id", uid)
        )
        for ((index, payload) in payloads.withIndex()) {
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_members")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=minimal")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()
            }
            val lower = res.second.lowercase()
            if (ok) return@withContext Result.success(Unit)
            if (res.first == 409 || lower.contains("23505") || lower.contains("duplicate")) {
                val (verifyOk, verifyRes) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/group_members?select=id&group_id=eq.${encode(cleanGroupId)}&user_id=eq.${encode(uid)}&limit=1")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .build()
                }
                if (verifyOk) {
                    val rows = try { JSONArray(verifyRes.second.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
                    if (rows.length() > 0) return@withContext Result.success(Unit)
                }
                return@withContext Result.failure(IllegalStateException("Group membership already exists but could not be verified."))
            }
            lastCode = res.first
            lastBody = res.second
            if (index == 0 && (lower.contains("column") && lower.contains("role") && (lower.contains("does not exist") || lower.contains("schema cache")))) {
                continue
            }
            break
        }

        val hint = when {
            lastCode == 401 || lastCode == 403 || lastBody.lowercase().contains("row-level security") ->
                "Could not join group (permission denied). Please refresh and try again."
            lastCode > 0 -> "Could not join group ($lastCode). ${lastBody.take(140)}"
            else -> "Could not join group. Check your connection."
        }
        Result.failure(IllegalStateException(hint))
    }

    suspend fun loadGroupMessages(groupId: String): Result<List<ChatMessage>> = withContext(Dispatchers.IO) {
        val myIds = getMyAllIds().toSet()
        // Backend contract: get_group_messages(p_group_id, p_limit) returns
        // newest-first; public history is readable by non-members, private
        // history is members-only (empty for outsiders). Reverse for UI.
        val (rpcOk, rpcRes) = postGroupRpc(
            "get_group_messages",
            JSONObject().put("p_group_id", groupId).put("p_limit", 200)
        )
        val body = if (rpcOk) {
            val newestFirst = try {
                JSONArray(rpcRes.second.ifBlank { "[]" })
            } catch (_: Exception) { JSONArray() }
            JSONArray().apply {
                for (i in newestFirst.length() - 1 downTo 0) {
                    newestFirst.optJSONObject(i)?.let { put(it) }
                }
            }.toString()
        } else {
            // Direct table select under the same RLS as a fallback.
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_messages?select=id,group_id,sender_id,content,message,media_url,media_type,reply_to_id,created_at&group_id=eq.$groupId&order=created_at.asc&limit=200")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (!ok) {
                return@withContext Result.failure(
                    IllegalStateException("Couldn't load group messages (${res.first}).")
                )
            }
            res.second
        }
        val arr = JSONArray(body.ifBlank { "[]" })
        val senderIds = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanStr(o, "sender_id") }?.takeIf { s -> s.isNotBlank() } }.distinct()
        val profs = if (senderIds.isNotEmpty()) fetchProfilesMap(senderIds) else emptyMap()
        val verifiedSenders = fetchVerifiedSet(senderIds)
        val pinnedId = localStore.getPinnedMessageId("grp_$groupId")
        val starredIds = localStore.getStarredMessageIds()
        val out = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = cleanStr(o, "id").ifBlank { UUID.randomUUID().toString() }
            val senderId = cleanStr(o, "sender_id")
            val text = cleanStr(o, "content").ifBlank { cleanStr(o, "message") }
            val rawMedia = cleanStr(o, "media_url").ifBlank { null }
            val resolved = if (rawMedia != null) resolveChatMediaUrl(rawMedia) else null
            val p = profs[senderId]
            val localReacts = localStore.getLocalReactions(id).map { MessageReaction(it, 1, true) }
            out.add(
                ChatMessage(
                    id = id,
                    senderId = senderId,
                    senderName = p?.displayName?.ifBlank { p.username } ?: "Member",
                    senderAvatarUrl = p?.avatarUrl,
                    isVerified = senderId in verifiedSenders,
                    receiverId = groupId,
                    text = text,
                    createdAt = cleanStr(o, "created_at"),
                    isMine = senderId in myIds,
                    isDeleted = text == "[Message deleted]",
                    mediaUrl = resolved,
                    mediaType = cleanStr(o, "media_type").ifBlank { null },
                    replyToId = cleanStr(o, "reply_to_id").ifBlank { null },
                    reactions = localReacts,
                    isPinned = id == pinnedId,
                    isStarred = id in starredIds,
                    deliveryState = MessageDeliveryState.SENT
                )
            )
        }
        localStore.saveCachedMessages("grp_$groupId", out)
        Result.success(out)
    }

    suspend fun sendGroupMessage(
        groupId: String,
        text: String,
        mediaUrl: String? = null,
        mediaType: String? = null,
        replyToId: String? = null
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val cleanText = text.trim()
        val preview = cleanText.ifBlank {
            when {
                mediaType == "gif" || mediaType == "image/gif" -> "Sent a GIF"
                mediaType == "sticker" -> "Sent a sticker"
                mediaType?.startsWith("audio") == true -> "Sent a voice note"
                mediaType?.startsWith("video") == true -> "Sent a video"
                !mediaUrl.isNullOrBlank() -> "Sent a photo"
                else -> "New message"
            }
        }
        val tries = listOf("content")
        var lastErr = "Couldn't send group message."
        for (col in tries) {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("sender_id", uid)
                put(col, cleanText)
                if (!mediaUrl.isNullOrBlank()) put("media_url", mediaUrl)
                if (!mediaType.isNullOrBlank()) put("media_type", mediaType)
                if (!replyToId.isNullOrBlank() && !replyToId.startsWith("temp-")) put("reply_to_id", replyToId)
            }
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_messages")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()
            }
            if (ok) {
                val obj = try {
                    val trimmed = res.second.trim()
                    when {
                        trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                        trimmed.startsWith("{") -> JSONObject(trimmed)
                        else -> null
                    }
                } catch (_: Exception) {
                    null
                }
                val id = obj?.let { cleanStr(it, "id") }?.ifBlank { null } ?: "sent-${UUID.randomUUID()}"
                val at = obj?.let { cleanStr(it, "created_at") }?.ifBlank { null } ?: Instant.now().toString()
                localStore.recordOptimisticGroupBump(groupId, preview, at)
                pushScope.launch { ackGroupMessage(groupId, id) }
                return@withContext Result.success(
                    ChatMessage(
                        id = id,
                        senderId = uid,
                        senderName = getMyDisplayName(),
                        senderAvatarUrl = getMyAvatarUrl(),
                        receiverId = groupId,
                        text = cleanText,
                        createdAt = at,
                        isMine = true,
                        mediaUrl = mediaUrl,
                        mediaType = mediaType,
                        replyToId = replyToId,
                        deliveryState = MessageDeliveryState.SENT
                    )
                )
            } else {
                lastErr = "Send failed (${res.first}). ${res.second.take(140)}"
            }
        }
        Result.failure(IllegalStateException(lastErr))
    }

    suspend fun requestToJoinGroup(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId()
            ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val cleanGroupId = groupId.trim()
        if (cleanGroupId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid group."))
        }

        // Prefer the server-side private-group request RPC. Do not silently turn an
        // authorization or validation error into a direct INSERT.
        val rpcBody = JSONObject().put("p_group_id", cleanGroupId).toString()
        val (rpcOk, rpcRes) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/request_private_group_join")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .post(rpcBody.toRequestBody(jsonMediaType))
                .build()
        }
        if (rpcOk) {
            val raw = rpcRes.second.trim()
            val rpcObj = try {
                when {
                    raw.startsWith("{") -> JSONObject(raw)
                    raw.startsWith("[") -> JSONArray(raw).optJSONObject(0)
                    else -> null
                }
            } catch (_: Exception) { null }
            when (rpcObj?.optString("status").orEmpty()) {
                "already_member" -> {
                    localStore.setPendingJoinRequest(cleanGroupId, false)
                    return@withContext Result.failure(IllegalStateException("You are already a member of this group."))
                }
                "public_group" -> {
                    localStore.setPendingJoinRequest(cleanGroupId, false)
                    return@withContext Result.failure(IllegalStateException("This group is public. Use Join Group instead."))
                }
                else -> {
                    if (rpcObj?.has("success") == true && !rpcObj.optBoolean("success")) {
                        localStore.setPendingJoinRequest(cleanGroupId, false)
                        return@withContext Result.failure(
                            IllegalStateException(rpcObj.optString("error").ifBlank { "Could not send join request." })
                        )
                    }
                    localStore.setPendingJoinRequest(cleanGroupId, true)
                    return@withContext Result.success(Unit)
                }
            }
        }

        val rpcError = rpcRes.second.lowercase()
        val rpcMissing = rpcRes.first == 404 ||
            rpcError.contains("pgrst202") ||
            rpcError.contains("could not find the function") ||
            rpcError.contains("function public.request_private_group_join")
        if (!rpcMissing) {
            localStore.setPendingJoinRequest(cleanGroupId, false)
            Log.w(TAG, "request_private_group_join RPC failed (${rpcRes.first}): ${rpcRes.second.take(220)}")
            return@withContext Result.failure(
                IllegalStateException("Could not send join request (${rpcRes.first}). ${rpcRes.second.take(140)}")
            )
        }

        // Compatibility fallback while the request RPC migration is not deployed.
        // RLS still requires user_id = auth.uid(), so use only the canonical auth ID.
        val payload = JSONObject().apply {
            put("group_id", cleanGroupId)
            put("user_id", uid)
            put("status", "pending")
        }
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_join_requests")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (ok) {
            localStore.setPendingJoinRequest(cleanGroupId, true)
            return@withContext Result.success(Unit)
        }
        val lower = res.second.lowercase()
        if (res.first == 409 || lower.contains("23505") || lower.contains("duplicate")) {
            val (verifyOk, verifyRes) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_join_requests?select=id,status&group_id=eq.${encode(cleanGroupId)}&user_id=eq.${encode(uid)}&status=eq.pending&limit=1")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (verifyOk) {
                val rows = try { JSONArray(verifyRes.second.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
                if (rows.length() > 0) {
                    localStore.setPendingJoinRequest(cleanGroupId, true)
                    return@withContext Result.success(Unit)
                }
            }
        }
        localStore.setPendingJoinRequest(cleanGroupId, false)
        Log.w(TAG, "requestToJoinGroup failed (${res.first}): ${res.second.take(220)}")
        Result.failure(
            IllegalStateException("Could not send join request (${res.first}). ${res.second.take(140)}")
        )
    }

    /**
     * Join via an exact invite code sent by a group admin.
     * Backend contract: rpc/redeem_group_invite(p_invite_code text) ->
     * {success, status: joined|already_member|invalid_invite, group_id, group}.
     * Private groups join ONLY this way (no join-request fallback).
     */
    suspend fun joinGroupWithInvite(code: String, groupId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val clean = code.trim()
            if (clean.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Invalid invite."))
            }
            val (ok, res) = postGroupRpc(
                "redeem_group_invite",
                JSONObject().put("p_invite_code", clean)
            )
            if (!ok) {
                Log.w(TAG, "redeem_group_invite HTTP ${res.first}: ${res.second.take(200)}")
                return@withContext Result.failure(
                    IllegalStateException("Could not join with this invite (${res.first}).")
                )
            }
            val obj = rpcObject(res.second)
            when (obj?.optString("status").orEmpty()) {
                "joined", "already_member" -> Result.success(Unit)
                else -> Result.failure(
                    IllegalStateException(
                        obj?.optString("error")?.ifBlank { null }
                            ?: "This invite link is invalid, expired, or revoked."
                    )
                )
            }
        }

    suspend fun loadGroupJoinRequests(groupId: String): List<GroupJoinRequest> = withContext(Dispatchers.IO) {
        try {
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_join_requests?select=id,group_id,user_id,status,created_at&group_id=eq.$groupId&status=eq.pending&order=created_at.asc")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (!ok) return@withContext emptyList()
            val arr = JSONArray(res.second.ifBlank { "[]" })
            val userIds = (0 until arr.length()).mapNotNull {
                arr.optJSONObject(it)?.let { o -> cleanStr(o, "user_id") }?.takeIf { s -> s.isNotBlank() }
            }.distinct()
            val profs = if (userIds.isNotEmpty()) fetchProfilesMap(userIds) else emptyMap()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val uid = cleanStr(o, "user_id")
                val id = cleanStr(o, "id")
                if (id.isBlank() || uid.isBlank()) return@mapNotNull null
                val p = profs[uid]
                GroupJoinRequest(
                    id = id,
                    groupId = groupId,
                    userId = uid,
                    displayName = p?.displayName?.ifBlank { p.username } ?: "BanterLore User",
                    username = p?.username.orEmpty(),
                    avatarUrl = p?.avatarUrl,
                    status = cleanStr(o, "status").ifBlank { "pending" },
                    createdAt = cleanStr(o, "created_at")
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "loadGroupJoinRequests error: ${e.message}")
            emptyList()
        }
    }

    suspend fun approveJoinRequest(requestId: String, groupId: String, userId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val rpcBody = JSONObject().put("p_request_id", requestId)
        val (rpcOk, _) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/approve_group_join_request")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .post(rpcBody.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (rpcOk) return@withContext Result.success(Unit)
        // Fallback: insert group member + patch request status
        val memberPayload = JSONObject().put("group_id", groupId).put("user_id", userId).put("role", "member")
        val (mOk, mRes) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_members")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                .post(memberPayload.toString().toRequestBody(jsonMediaType))
                .build()
        }
        val patchBody = JSONObject().put("status", "approved")
        executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_join_requests?id=eq.$requestId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .patch(patchBody.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (mOk) Result.success(Unit) else Result.failure(IllegalStateException("Could not approve request (${mRes.first})."))
    }

    suspend fun declineJoinRequest(requestId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val patchBody = JSONObject().put("status", "rejected")
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/group_join_requests?id=eq.$requestId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .patch(patchBody.toString().toRequestBody(jsonMediaType))
                .build()
        }
        if (ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not decline request (${res.first})."))
    }

    suspend fun updateGroupGovernance(
        groupId: String,
        isPrivate: Boolean,
        requireAdminApproval: Boolean,
        whoCanSendMessages: String,
        whoCanEditGroupInfo: String,
        whoCanAddMembers: String,
        slowModeSeconds: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        // Backend contract: update_group_settings(p_group_id, p_patch).
        // Governance keys are admin-only server-side.
        val patch = JSONObject().apply {
            put("is_private", isPrivate)
            put("is_public", !isPrivate)
            put("require_admin_approval", requireAdminApproval)
            put("who_can_send_messages", whoCanSendMessages)
            put("who_can_edit_group_info", whoCanEditGroupInfo)
            put("who_can_add_members", whoCanAddMembers)
            put("slow_mode_seconds", slowModeSeconds)
        }
        val (ok, res) = postGroupRpc(
            "update_group_settings",
            JSONObject().put("p_group_id", groupId).put("p_patch", patch)
        )
        if (ok) Result.success(Unit)
        else Result.failure(
            IllegalStateException("Could not save group settings (${res.first}). ${res.second.take(140)}")
        )
    }

    /** Admin-only invite metadata (no codes/hashes): list_group_invites. */
    suspend fun listGroupInvites(groupId: String): JSONArray = withContext(Dispatchers.IO) {
        val (ok, res) = postGroupRpc(
            "list_group_invites",
            JSONObject().put("p_group_id", groupId)
        )
        if (!ok) JSONArray()
        else try { JSONArray(res.second.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
    }

    /** Admin-only: revoke one invite by id (revoke_group_invite). */
    suspend fun revokeGroupInvite(inviteId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val (ok, res) = postGroupRpc(
            "revoke_group_invite",
            JSONObject().put("p_invite_id", inviteId)
        )
        if (ok) Result.success(Unit)
        else Result.failure(IllegalStateException("Could not revoke invite (${res.first})."))
    }

    /**
     * Admin-only: create a fresh invite (create_group_invite). The plaintext
     * code is returned once and kept only in this device's local store so
     * Copy can reuse it; the server stores only its hash.
     */
    suspend fun createGroupInviteCode(groupId: String): String = withContext(Dispatchers.IO) {
        val (ok, res) = postGroupRpc(
            "create_group_invite",
            JSONObject().put("p_group_id", groupId)
        )
        val code = if (ok) rpcObject(res.second)?.let { cleanStr(it, "invite_code") }.orEmpty() else ""
        if (code.isNotBlank()) localStore.saveGroupInviteCode(groupId, code)
        code
    }

    /**
     * Reset = revoke every existing invite (revoke_all_group_invites), then
     * create a fresh one (create_group_invite). Returns the new code, or ""
     * when the caller is not a group admin / the call failed.
     */
    suspend fun resetGroupInviteCode(groupId: String): String = withContext(Dispatchers.IO) {
        val (ok, res) = postGroupRpc(
            "revoke_all_group_invites",
            JSONObject().put("p_group_id", groupId)
        )
        if (!ok) {
            Log.w(TAG, "revoke_all_group_invites HTTP ${res.first}: ${res.second.take(200)}")
            return@withContext ""
        }
        createGroupInviteCode(groupId)
    }

    /**
     * Delete a group (creator/admin). Membership removal is leaveGroup();
     * the two must not be conflated, or a member tapping "Leave" would try
     * to delete the whole group and a creator's failed delete would silently
     * degrade into leaving.
     */
    suspend fun deleteGroup(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/groups?id=eq.${encode(groupId)}")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .delete()
                .build()
        }
        if (!ok) {
            return@withContext Result.failure(
                IllegalStateException("Could not delete group (${res.first}). Only the group creator/admin can delete it.")
            )
        }
        localStore.markGroupDeleted(groupId)
        localStore.clearGroupThreadCache(groupId)
        Result.success(Unit)
    }

    /** Leave a group: remove only my membership row(s). */
    suspend fun leaveGroup(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val myIds = getMyAllIds()
        if (myIds.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Please sign in first."))
        }
        var lastCode = 0
        for (uid in myIds) {
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/group_members?group_id=eq.${encode(groupId)}&user_id=eq.${encode(uid)}")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .delete()
                    .build()
            }
            if (ok) {
                localStore.clearGroupThreadCache(groupId)
                return@withContext Result.success(Unit)
            }
            lastCode = res.first
        }
        Result.failure(IllegalStateException("Could not leave group ($lastCode)."))
    }

    suspend fun loadGroupMembers(group: GroupItem): List<GroupMemberItem> =
        withContext(Dispatchers.IO) {
            try {
                val myIds = getMyAllIds().toSet()
                val (ok, res) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/group_members?select=user_id,role&group_id=eq.${encode(group.id)}&limit=500")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .build()
                }
                if (!ok) return@withContext emptyList()
                val arr = JSONArray(res.second.ifBlank { "[]" })
                val rows = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uid = cleanStr(o, "user_id")
                    if (uid.isNotBlank()) rows.add(uid to cleanStr(o, "role").ifBlank { "member" })
                }
                // Creator may have no member row on legacy groups.
                if (group.createdBy.isNotBlank() && rows.none { it.first == group.createdBy }) {
                    rows.add(0, group.createdBy to "creator")
                }
                val profs = fetchProfilesMap(rows.map { it.first }.distinct())
                rows.distinctBy { it.first }.map { (uid, role) ->
                    val p = profs[uid]
                    GroupMemberItem(
                        userId = uid,
                        displayName = p?.displayName?.ifBlank { p.username } ?: "Member",
                        username = p?.username.orEmpty(),
                        avatarUrl = p?.avatarUrl,
                        role = role,
                        isCreator = uid == group.createdBy,
                        isMe = uid in myIds
                    )
                }.sortedWith(
                    compareByDescending<GroupMemberItem> { it.isCreator }
                        .thenByDescending { it.role == "admin" || it.role == "owner" }
                        .thenBy { it.displayName.lowercase(Locale.ROOT) }
                )
            } catch (e: Exception) {
                Log.w(TAG, "loadGroupMembers error: ${e.message}")
                emptyList()
            }
        }

    /** Edit group name/description via update_group_settings (creator/admin,
     *  or plain member when who_can_edit_group_info='all', enforced server-side). */
    suspend fun updateGroupInfo(
        groupId: String,
        name: String,
        description: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Enter a group name."))
        }
        val patch = JSONObject()
            .put("name", cleanName)
            .put("description", description.trim())
        val (ok, res) = postGroupRpc(
            "update_group_settings",
            JSONObject().put("p_group_id", groupId).put("p_patch", patch)
        )
        if (ok) Result.success(Unit)
        else Result.failure(
            IllegalStateException("Could not save group info (${res.first}). ${res.second.take(140)}")
        )
    }

    // region Group settings sync (account + per-group member settings)
    //
    // Backend contract (authoritative):
    //   rpc/get_my_group_notification_settings() -> account settings JSON
    //   rpc/update_my_group_notification_settings(p_patch jsonb)
    //   rpc/get_group_settings(p_group_id) -> {group, my_member_settings,
    //                                          account_settings} or null
    //   rpc/get_my_group_member_settings(p_group_id)
    //   rpc/update_my_group_member_settings(p_group_id, p_patch jsonb)
    // Account group push defaults OFF; per-group push_enabled is tri-state
    // server-side (null = inherit account) and the toggle renders
    // effective.push_enabled. Local store stays the offline cache.

    private fun callSettingsRpc(name: String, body: JSONObject): JSONObject? {
        val (ok, res) = postGroupRpc(name, body)
        if (!ok) return null
        if (res.second.trim() == "null") return null
        return rpcObject(res.second)
    }

    private fun accountSettingsFromRemote(remote: JSONObject, local: GroupSettings): GroupSettings =
        GroupSettings(
            groupPushEnabled = remote.optBoolean("group_push_enabled", local.groupPushEnabled),
            whoCanAdd = when (cleanStr(remote, "who_can_add_to_groups")) {
                "everyone" -> "Everyone"; "following" -> "Following"
                "followers" -> "Followers"; "no_one_except" -> "No one except..."
                "friends" -> "Friends"; else -> local.whoCanAdd
            },
            alertFrequency = when (cleanStr(remote, "alert_frequency")) {
                "mentions_only" -> "Mentions Only"; "mute" -> "Mute All"
                "all" -> "All"; else -> local.alertFrequency
            },
            highPriorityAlerts = remote.optBoolean("high_priority_alerts", local.highPriorityAlerts),
            whoCanTag = when (cleanStr(remote, "who_can_tag")) {
                "friends" -> "Friends Only"; "admins" -> "Group Admins Only"
                "nobody" -> "Nobody"; "everyone" -> "Everyone"
                else -> local.whoCanTag
            },
            readReceiptsInGroups = remote.optBoolean("read_receipts_in_groups", local.readReceiptsInGroups),
            typingIndicators = remote.optBoolean("typing_indicators", local.typingIndicators),
            disappearingDefault = when (cleanStr(remote, "disappearing_default")) {
                "24h" -> "24 Hours"; "7d" -> "7 Days"; "30d" -> "30 Days"
                "90d" -> "90 Days"; "off" -> "Off"; else -> local.disappearingDefault
            },
            autoCleanMedia = remote.optBoolean("auto_clean_media", local.autoCleanMedia),
            lowDataUsage = remote.optBoolean("low_data_usage", local.lowDataUsage)
        )

    suspend fun loadAccountGroupSettings(): GroupSettings = withContext(Dispatchers.IO) {
        val local = localStore.getGroupSettings()
        val remote = try {
            callSettingsRpc("get_my_group_notification_settings", JSONObject())
        } catch (_: Exception) { null } ?: return@withContext local
        val merged = accountSettingsFromRemote(remote, local)
        localStore.saveGroupSettings(merged)
        merged
    }

    suspend fun saveAccountGroupSettings(settings: GroupSettings) = withContext(Dispatchers.IO) {
        localStore.saveGroupSettings(settings)
        try {
            val patch = JSONObject().apply {
                put("group_push_enabled", settings.groupPushEnabled)
                put("who_can_add_to_groups", when (settings.whoCanAdd) {
                    "Everyone" -> "everyone"; "Following" -> "following"
                    "Followers" -> "followers"; "No one except..." -> "no_one_except"
                    else -> "friends"
                })
                put("alert_frequency", when (settings.alertFrequency) {
                    "Mentions Only" -> "mentions_only"; "Mute All" -> "mute"; else -> "all"
                })
                put("high_priority_alerts", settings.highPriorityAlerts)
                put("who_can_tag", when (settings.whoCanTag) {
                    "Friends Only" -> "friends"; "Group Admins Only" -> "admins"
                    "Nobody" -> "nobody"; else -> "everyone"
                })
                put("read_receipts_in_groups", settings.readReceiptsInGroups)
                put("typing_indicators", settings.typingIndicators)
                put("disappearing_default", when (settings.disappearingDefault) {
                    "24 Hours" -> "24h"; "7 Days" -> "7d"; "30 Days" -> "30d"
                    "90 Days" -> "90d"; else -> "off"
                })
                put("auto_clean_media", settings.autoCleanMedia)
                put("low_data_usage", settings.lowDataUsage)
            }
            callSettingsRpc(
                "update_my_group_notification_settings",
                JSONObject().put("p_patch", patch)
            )
        } catch (_: Exception) {}
        Unit
    }

    private fun memberSettingsFromRemote(
        remote: JSONObject,
        local: IndividualGroupSettings
    ): IndividualGroupSettings {
        val effective = remote.optJSONObject("effective")
        val push = when {
            remote.has("push_enabled") && !remote.isNull("push_enabled") ->
                remote.optBoolean("push_enabled", local.pushEnabled)
            effective != null -> effective.optBoolean("push_enabled", false)
            else -> local.pushEnabled
        }
        val mutedUntilMs = when {
            !remote.has("muted_until") || remote.isNull("muted_until") -> 0L
            else -> try {
                Instant.parse(cleanStr(remote, "muted_until")).toEpochMilli()
            } catch (_: Exception) { local.mutedUntilMs }
        }
        val extra = remote.optJSONObject("extra")
        return IndividualGroupSettings(
            pushEnabled = push,
            muteMode = extra?.let { cleanStr(it, "mute_mode") }?.ifBlank { null }
                ?: if (mutedUntilMs > System.currentTimeMillis()) "Always" else "Unmuted",
            mutedUntilMs = mutedUntilMs,
            customTone = cleanStr(remote, "custom_tone").ifBlank { local.customTone },
            alertOnlyOnMentions = cleanStr(remote, "alert_mode") == "mentions_only",
            disappearingDuration = cleanStr(remote, "disappearing_duration")
                .ifBlank { local.disappearingDuration }
        )
    }

    suspend fun loadMemberGroupSettings(groupId: String): IndividualGroupSettings =
        withContext(Dispatchers.IO) {
            val local = localStore.getIndividualGroupSettings(groupId)
            // get_group_settings bundles group + my member settings + account
            // settings (null for a private group I do not belong to).
            val bundle = try {
                callSettingsRpc("get_group_settings", JSONObject().put("p_group_id", groupId))
            } catch (_: Exception) { null }
            val remote = bundle?.optJSONObject("my_member_settings") ?: try {
                callSettingsRpc(
                    "get_my_group_member_settings",
                    JSONObject().put("p_group_id", groupId)
                )
            } catch (_: Exception) { null } ?: return@withContext local
            bundle?.optJSONObject("account_settings")?.let { account ->
                localStore.saveGroupSettings(
                    accountSettingsFromRemote(account, localStore.getGroupSettings())
                )
            }
            val merged = memberSettingsFromRemote(remote, local)
            localStore.saveIndividualGroupSettings(groupId, merged)
            merged
        }

    suspend fun saveMemberGroupSettings(groupId: String, settings: IndividualGroupSettings) =
        withContext(Dispatchers.IO) {
            localStore.saveIndividualGroupSettings(groupId, settings)
            try {
                val muted = settings.mutedUntilMs > System.currentTimeMillis()
                val patch = JSONObject().apply {
                    put("push_enabled", settings.pushEnabled)
                    put("alert_mode", when {
                        muted -> "mute"
                        settings.alertOnlyOnMentions -> "mentions_only"
                        else -> "all"
                    })
                    if (settings.mutedUntilMs == Long.MAX_VALUE) {
                        put("muted_until", "9999-12-31T00:00:00Z")
                    } else if (settings.mutedUntilMs > 0L) {
                        put("muted_until", Instant.ofEpochMilli(settings.mutedUntilMs).toString())
                    } else {
                        put("muted_until", JSONObject.NULL)
                    }
                    put("custom_tone", settings.customTone)
                    put("disappearing_duration", settings.disappearingDuration)
                    put("extra", JSONObject().put("mute_mode", settings.muteMode))
                }
                callSettingsRpc(
                    "update_my_group_member_settings",
                    JSONObject().put("p_group_id", groupId).put("p_patch", patch)
                )
            } catch (_: Exception) {}
            Unit
        }
    // endregion

    suspend fun reportConversation(partnerId: String, reason: String = "Inappropriate conversation"): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val payload = JSONObject().apply {
            put("reporter_id", uid)
            put("reported_user_id", partnerId)
            put("reason", reason)
        }
        executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/reports")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
        }
        Result.success(Unit)
    }

    fun mergeMessages(server: List<ChatMessage>, existing: List<ChatMessage>): List<ChatMessage> {
        val uniqueServer = dedupeMessagesById(server)
        val serverIds = uniqueServer.map { it.id }.toSet()
        val pendingOrFailed = dedupeMessagesById(existing).filter {
            it.deliveryState != MessageDeliveryState.SENT && it.id !in serverIds
        }
        return if (pendingOrFailed.isEmpty()) uniqueServer else dedupeMessagesById(uniqueServer + pendingOrFailed)
    }
    // endregion

    // region Search & Partner Loading
    suspend fun searchUsers(query: String): List<ChatPartner> = withContext(Dispatchers.IO) {
        val q = query.trim().removePrefix("@")
        if (q.length < 2) return@withContext emptyList()
        try {
            val myIdSet = getMyAllIds().toSet()
            val pat = encode("*$q*")
            val url = "$supabaseUrl/rest/v1/profiles?or=(username.ilike.$pat,display_name.ilike.$pat)&select=id,user_id,username,display_name,avatar_url&limit=20"
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (!ok) return@withContext emptyList()
            val arr = JSONArray(res.second.ifBlank { "[]" })
            val list = mutableListOf<ChatPartner>()
            val ids = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val po = arr.getJSONObject(i)
                val uid = cleanStr(po, "user_id").ifBlank { cleanStr(po, "id") }
                val pid = cleanStr(po, "id").ifBlank { null }
                if (uid.isBlank() || uid in myIdSet || (pid != null && pid in myIdSet)) continue
                ids.add(uid)
                list.add(
                    ChatPartner(
                        userId = uid,
                        altId = if (pid != uid) pid else null,
                        displayName = cleanStr(po, "display_name").ifBlank { cleanStr(po, "username").ifBlank { "User" } },
                        username = cleanStr(po, "username"),
                        avatarUrl = cleanStr(po, "avatar_url").ifBlank { null }
                    )
                )
            }
            val verified = fetchVerifiedSet(ids)
            list.map { it.copy(isVerified = it.userId in verified) }
        } catch (e: Exception) {
            Log.w(TAG, "searchUsers error: ${e.message}")
            emptyList()
        }
    }

    suspend fun loadPartnerProfile(partnerId: String): ChatPartner = withContext(Dispatchers.IO) {
        val map = fetchProfilesMap(listOf(partnerId))
        val prof = map[partnerId]
        val pres = fetchPresenceMap(listOf(partnerId, prof?.userId.orEmpty()).filter { it.isNotBlank() })
        val presencePair = pres[partnerId] ?: prof?.userId?.let { pres[it] }
        val verified = fetchVerifiedSet(listOf(partnerId, prof?.userId.orEmpty()).filter { it.isNotBlank() })
        ChatPartner(
            userId = prof?.userId?.ifBlank { partnerId } ?: partnerId,
            altId = prof?.altId,
            displayName = prof?.displayName?.takeIf { it.isNotBlank() }
                ?: prof?.username?.takeIf { it.isNotBlank() }
                ?: "BanterLore User",
            username = prof?.username.orEmpty(),
            avatarUrl = prof?.avatarUrl,
            isVerified = (partnerId in verified) || (prof?.userId?.let { it in verified } == true),
            isOnline = presencePair?.first == true,
            lastSeenAt = presencePair?.second
        )
    }
    // endregion

    // region DM Thread, Send, Media, Reactions, Forward, Delete
    suspend fun loadThread(partnerId: String, partnerAltId: String? = null): Result<List<ChatMessage>> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext Result.failure(IllegalStateException("Please sign in to chat."))
            val partnerIds = listOfNotNull(partnerId, partnerAltId).filter { it.isNotBlank() }.distinct()
            val myIdSet = myIds.toSet()

            val pairs = mutableListOf<String>()
            for (me in myIds) {
                for (p in partnerIds) {
                    pairs.add("and(sender_id.eq.$me,receiver_id.eq.$p)")
                    pairs.add("and(sender_id.eq.$p,receiver_id.eq.$me)")
                }
            }
            val url = "$supabaseUrl/rest/v1/direct_messages?select=id,sender_id,receiver_id,message,created_at,is_read,media_url,media_type,file_name,reply_to_id&or=(${pairs.joinToString(",")})&order=created_at.asc&limit=250"
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            val body = if (ok) {
                res.second
            } else {
                val fallbackUrl = "$supabaseUrl/rest/v1/direct_messages?select=id,sender_id,receiver_id,message,created_at,is_read,media_url,media_type,file_name&or=(${pairs.joinToString(",")})&order=created_at.asc&limit=250"
                val (fbOk, fbRes) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url(fallbackUrl)
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .build()
                }
                if (!fbOk) {
                    return@withContext Result.failure(IllegalStateException("Couldn't load messages (${fbRes.first})."))
                }
                fbRes.second
            }
            val parsed = parseMessages(body, myIdSet, partnerId)
            localStore.saveCachedMessages("dm_$partnerId", parsed)
            Result.success(parsed)
        } catch (e: Exception) {
            Log.w(TAG, "loadThread error: ${e.message}")
            Result.failure(IllegalStateException("Network error loading chat."))
        }
    }

    private suspend fun parseMessages(body: String, myIdSet: Set<String>, threadId: String): List<ChatMessage> {
        val arr = JSONArray(body.ifBlank { "[]" })
        val senderIds = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { row -> cleanStr(row, "sender_id") }?.takeIf { id -> id.isNotBlank() } }.distinct()
        val senderProfiles = if (senderIds.isNotEmpty()) fetchProfilesMap(senderIds) else emptyMap()
        val verifiedSenders = fetchVerifiedSet(senderIds)
        val pinnedId = localStore.getPinnedMessageId("dm_$threadId")
        val starredIds = localStore.getStarredMessageIds()
        val result = ArrayList<ChatMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = cleanStr(o, "id").ifBlank { UUID.randomUUID().toString() }
            val senderId = cleanStr(o, "sender_id")
            val text = cleanStr(o, "message")
            val rawMedia = cleanStr(o, "media_url").ifBlank { null }
            val resolvedMedia = if (rawMedia != null) resolveChatMediaUrl(rawMedia) else null
            val localReacts = localStore.getLocalReactions(id).map { MessageReaction(it, 1, true) }
            result.add(
                ChatMessage(
                    id = id,
                    senderId = senderId,
                    senderName = senderProfiles[senderId]?.displayName?.ifBlank { senderProfiles[senderId]?.username.orEmpty() }.orEmpty(),
                    senderAvatarUrl = senderProfiles[senderId]?.avatarUrl,
                    isVerified = senderId in verifiedSenders,
                    receiverId = cleanStr(o, "receiver_id"),
                    text = text,
                    createdAt = cleanStr(o, "created_at"),
                    isMine = senderId in myIdSet,
                    isRead = o.optBoolean("is_read", false),
                    isDeleted = text == "[Message deleted]",
                    mediaUrl = resolvedMedia,
                    mediaType = cleanStr(o, "media_type").ifBlank { null },
                    fileName = cleanStr(o, "file_name").ifBlank { null },
                    replyToId = cleanStr(o, "reply_to_id").ifBlank { null },
                    reactions = localReacts,
                    isPinned = id == pinnedId,
                    isStarred = id in starredIds,
                    deliveryState = MessageDeliveryState.SENT
                )
            )
        }
        val byId = result.associateBy { it.id }
        return result.map { m ->
            val rp = m.replyToId?.let { byId[it] }
            if (rp != null) {
                val snippet = when {
                    rp.isDeleted -> "Message deleted"
                    rp.text.isNotBlank() -> rp.text.take(64)
                    rp.mediaType?.startsWith("image") == true -> "Photo"
                    rp.mediaType?.startsWith("video") == true -> "Video"
                    rp.mediaType?.startsWith("audio") == true -> "Voice note"
                    else -> "Attachment"
                }
                m.copy(replyPreview = snippet)
            } else m
        }
    }

    suspend fun toggleReaction(messageId: String, emoji: String): Boolean = withContext(Dispatchers.IO) {
        val added = localStore.toggleLocalReaction(messageId, emoji)
        try {
            val uid = getCurrentUserId() ?: return@withContext added
            if (added) {
                val body = JSONObject()
                    .put("user_id", uid)
                    .put("content_id", messageId)
                    .put("content_type", "direct_message")
                    .put("reaction_type", emoji)
                executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/reactions")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                        .post(body.toString().toRequestBody(jsonMediaType))
                        .build()
                }
            } else {
                executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/reactions?user_id=eq.$uid&content_id=eq.$messageId&reaction_type=eq.${encode(emoji)}")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .delete()
                        .build()
                }
            }
        } catch (_: Exception) {}
        added
    }

    suspend fun markThreadRead(partnerId: String, partnerAltId: String? = null) = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext
            val payload = JSONObject().apply { put("p_partner_id", partnerId) }.toString()
            executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/rpc/mark_dm_thread_read")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toRequestBody(jsonMediaType))
                    .build()
            }
            val partnerIds = listOfNotNull(partnerId, partnerAltId).filter { it.isNotBlank() }.distinct()
            val patchBody = JSONObject().apply { put("is_read", true) }.toString()
            val patchUrl = "$supabaseUrl/rest/v1/direct_messages?sender_id=in.(${partnerIds.joinToString(",")})&receiver_id=in.(${myIds.joinToString(",")})&is_read=eq.false"
            executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(patchUrl)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .patch(patchBody.toRequestBody(jsonMediaType))
                    .build()
            }
        } catch (e: Exception) {
            Log.w(TAG, "markThreadRead notice: ${e.message}")
        }
    }

    suspend fun sendMessage(
        partnerId: String,
        text: String,
        mediaUrl: String? = null,
        mediaType: String? = null,
        fileName: String? = null,
        replyToId: String? = null
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        val myIds = getMyAllIds()
        if (myIds.isEmpty()) return@withContext Result.failure(IllegalStateException("Please sign in to send messages."))

        val cleanText = text.trim()
        val hasValidReply = !replyToId.isNullOrBlank() && !replyToId.startsWith("temp-") && !replyToId.startsWith("sent-")
        val receiverCandidates = mutableListOf(partnerId)
        var resolvedPartnerAlt: String? = null
        try {
            val cachedPartner = localStore.getCachedInboxSnapshot()?.rows
                ?.firstOrNull { it.partner.userId == partnerId || it.partner.altId == partnerId }
                ?.partner
            if (cachedPartner != null) {
                if (cachedPartner.userId.isNotBlank() && cachedPartner.userId !in receiverCandidates) {
                    receiverCandidates.add(cachedPartner.userId)
                }
                if (!cachedPartner.altId.isNullOrBlank() && cachedPartner.altId !in receiverCandidates) {
                    receiverCandidates.add(cachedPartner.altId)
                    resolvedPartnerAlt = cachedPartner.altId
                }
            }
        } catch (_: Exception) {}

        // Try direct_messages insert mirroring pre-native web sendDmRow:
        // start WITHOUT recipient_id first, only add recipient_id on 23502/recipient_id error,
        // drop reply_to_id on column/schema mismatch, fall back to return=minimal on RLS/PGRST116,
        // and expand both sender_id and receiver_id candidates on 23503/42501/409/foreign key errors.
        suspend fun tryInsertPair(senderId: String, receiverId: String): Pair<Result<ChatMessage>?, Pair<Int, String>> {
            var includeReply = hasValidReply
            var includeRecipient = false
            var prefer = "return=representation"
            val attempted = mutableSetOf<String>()
            var lastCode = 0
            var lastBody = ""

            repeat(5) {
                val sig = "$includeRecipient|$includeReply|$prefer"
                if (!attempted.add(sig)) return@repeat
                val payload = JSONObject().apply {
                    put("sender_id", senderId)
                    put("receiver_id", receiverId)
                    if (includeRecipient) put("recipient_id", receiverId)
                    put("message", cleanText)
                    put("is_read", false)
                    if (!mediaUrl.isNullOrBlank()) put("media_url", mediaUrl)
                    if (!mediaType.isNullOrBlank()) put("media_type", mediaType)
                    if (!fileName.isNullOrBlank()) put("file_name", fileName)
                    if (includeReply && !replyToId.isNullOrBlank()) put("reply_to_id", replyToId)
                }
                val (ok, res) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/direct_messages")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", prefer)
                        .post(payload.toString().toRequestBody(jsonMediaType))
                        .build()
                }
                if (ok) {
                    val trimmed = res.second.trim()
                    val row = try {
                        when {
                            trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                            trimmed.startsWith("{") -> JSONObject(trimmed)
                            else -> null
                        }
                    } catch (_: Exception) {
                        null
                    }
                    val savedId = row?.let { cleanStr(it, "id") }?.ifBlank { null } ?: "sent-${UUID.randomUUID()}"
                    val savedAt = row?.let { cleanStr(it, "created_at") }?.ifBlank { null } ?: Instant.now().toString()
                    val pushPreview = formatDmPreview(cleanText, mediaType, mediaUrl)
                    try {
                        com.banterlore.app.NotificationHelper.markDmPartnerRepliedNow(context, partnerId)
                        com.banterlore.app.NotificationHelper.clearDmNotificationHistory(context, partnerId)
                    } catch (_: Exception) {}
                    try {
                        localStore.recordOptimisticConversationBump(
                            partnerId = partnerId,
                            lastMessage = pushPreview,
                            lastMessageAt = savedAt,
                            fromMe = true
                        )
                    } catch (_: Exception) {}
                    val targetIds = (listOf(partnerId, receiverId) + receiverCandidates)
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                    pushScope.launch {
                        dispatchDmPush(senderId, targetIds, pushPreview, savedId)
                    }
                    return Pair(
                        Result.success(
                            ChatMessage(
                                id = savedId,
                                senderId = senderId,
                                receiverId = receiverId,
                                text = cleanText,
                                createdAt = savedAt,
                                isMine = true,
                                isRead = false,
                                mediaUrl = mediaUrl,
                                mediaType = mediaType,
                                fileName = fileName,
                                replyToId = if (includeReply) replyToId else null,
                                deliveryState = MessageDeliveryState.SENT
                            )
                        ),
                        res
                    )
                }

                lastCode = res.first
                lastBody = res.second
                val lower = lastBody.lowercase()
                when {
                    includeReply && (lower.contains("pgrst204") || lower.contains("42703") || lower.contains("22p02") || lower.contains("reply_to_id") || lower.contains("column") || lower.contains("schema")) -> {
                        includeReply = false
                    }
                    !includeRecipient && (lower.contains("23502") || lower.contains("recipient_id")) -> {
                        includeRecipient = true
                    }
                    includeRecipient && (lower.contains("pgrst204") || lower.contains("42703") || lower.contains("recipient_id")) -> {
                        includeRecipient = false
                    }
                    prefer != "return=minimal" && ((lower.contains("row-level security") && lower.contains("returning")) || lower.contains("pgrst116") || lastCode == 403) -> {
                        prefer = "return=minimal"
                    }
                    else -> return Pair(null, lastCode to lastBody)
                }
            }
            return Pair(null, lastCode to lastBody)
        }

        var lastError = "Couldn't send message."
        var triedProfilesFetch = false
        var rIdx = 0
        var sIdx = 0
        val triedPairs = mutableSetOf<String>()

        while (sIdx < myIds.size) {
            rIdx = 0
            while (rIdx < receiverCandidates.size) {
                val sid = myIds[sIdx]
                val rid = receiverCandidates[rIdx]
                val pairKey = "$sid->$rid"
                if (triedPairs.add(pairKey)) {
                    val (successResult, errPair) = tryInsertPair(sid, rid)
                    if (successResult != null) return@withContext successResult
                    val code = errPair.first
                    val lower = errPair.second.lowercase()
                    lastError = "Send failed ($code)."
                    val isCandidateRetryable = shouldRetryDmIdentityCandidates(code, lower)
                    if (!isCandidateRetryable) {
                        return@withContext Result.failure(IllegalStateException(lastError))
                    }
                    if (!triedProfilesFetch && resolvedPartnerAlt == null) {
                        triedProfilesFetch = true
                        try {
                            val profMap = fetchProfilesMap(listOf(partnerId))
                            profMap[partnerId]?.let { p ->
                                if (p.userId.isNotBlank() && p.userId !in receiverCandidates) receiverCandidates.add(p.userId)
                                if (!p.altId.isNullOrBlank() && p.altId !in receiverCandidates) receiverCandidates.add(p.altId)
                            }
                        } catch (_: Exception) {}
                    }
                }
                rIdx++
            }
            sIdx++
        }
        Result.failure(IllegalStateException(lastError))
    }

    suspend fun uploadImageAttachment(uri: Uri): Result<Pair<String, String>> =
        uploadMediaToBucket(uri, bucket = "chat-attachments", folder = "dm/${getCurrentUserId() ?: "anon"}")

    suspend fun uploadMediaToBucket(
        uri: Uri,
        bucket: String = "chat-attachments",
        folder: String = "dm/${getCurrentUserId() ?: "anon"}"
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            val ext = when {
                mime.contains("mp4") || mime.contains("video") -> "mp4"
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                mime.contains("audio") || mime.contains("m4a") -> "m4a"
                else -> "jpg"
            }
            tempFile = File.createTempFile("bl_chat_", ".$ext", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext Result.failure(IllegalStateException("Couldn't read selected file."))

            val fileName = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext"
            val uploadPath = "$folder/$fileName"
            val uploadRes = SupabaseClient.uploadFileToBucketDetailed(
                context = context,
                bucket = bucket,
                path = uploadPath,
                file = tempFile,
                mimeType = mime
            )
            if (!uploadRes.publicUrl.isNullOrBlank()) {
                Result.success(uploadRes.publicUrl to mime)
            } else {
                Result.failure(IllegalStateException(uploadRes.errorMessage ?: "Upload failed."))
            }
        } catch (e: Exception) {
            Log.w(TAG, "uploadMediaToBucket error: ${e.message}")
            Result.failure(IllegalStateException("Couldn't upload media."))
        } finally {
            try { tempFile?.delete() } catch (_: Exception) {}
        }
    }

    suspend fun uploadVoiceNote(file: File): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
            val uploadPath = "dm/$uid/${System.currentTimeMillis()}_voice.m4a"
            val res = SupabaseClient.uploadFileToBucketDetailed(
                context = context,
                bucket = "chat-attachments",
                path = uploadPath,
                file = file,
                mimeType = "audio/mp4"
            )
            if (!res.publicUrl.isNullOrBlank()) {
                Result.success(res.publicUrl to "audio/mp4")
            } else {
                Result.failure(IllegalStateException(res.errorMessage ?: "Voice upload failed."))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Couldn't upload voice note."))
        }
    }

    suspend fun deleteMessage(messageId: String): Boolean = withContext(Dispatchers.IO) {
        if (messageId.startsWith("temp-") || messageId.startsWith("sent-")) return@withContext true
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext false
            val patch = JSONObject().apply {
                put("message", "[Message deleted]")
                put("media_url", JSONObject.NULL)
                put("media_type", JSONObject.NULL)
                put("file_name", JSONObject.NULL)
            }.toString()
            val url = "$supabaseUrl/rest/v1/direct_messages?id=eq.$messageId&sender_id=in.(${myIds.joinToString(",")})"
            val (ok, _) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .patch(patch.toRequestBody(jsonMediaType))
                    .build()
            }
            ok
        } catch (e: Exception) {
            Log.w(TAG, "deleteMessage notice: ${e.message}")
            false
        }
    }
    // endregion

    // region Blocked Users & Presence
    suspend fun loadBlockedUsers(): List<ChatPartner> = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext emptyList()
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/blocked_users?select=blocked_id&blocker_id=eq.$uid")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .build()
        }
        if (!ok) return@withContext emptyList()
        val arr = JSONArray(res.second.ifBlank { "[]" })
        val ids = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> cleanStr(o, "blocked_id") }?.takeIf { s -> s.isNotBlank() } }.distinct()
        if (ids.isEmpty()) return@withContext emptyList()
        val map = fetchProfilesMap(ids)
        ids.map { id ->
            map[id] ?: ChatPartner(userId = id, displayName = "Blocked User")
        }
    }

    suspend fun blockUser(targetId: String): Boolean = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext false
        val body = JSONObject().put("blocker_id", uid).put("blocked_id", targetId)
        val (ok, _) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/blocked_users")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=ignore-duplicates,return=minimal")
                .post(body.toString().toRequestBody(jsonMediaType))
                .build()
        }
        ok
    }

    suspend fun unblockUser(targetId: String): Boolean = withContext(Dispatchers.IO) {
        val uid = getCurrentUserId() ?: return@withContext false
        val (ok, _) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/blocked_users?blocker_id=eq.$uid&blocked_id=eq.$targetId")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .delete()
                .build()
        }
        ok
    }

    suspend fun touchOnlinePresence() = withContext(Dispatchers.IO) {
        try {
            val uid = getCurrentUserId() ?: return@withContext
            val body = JSONObject().apply {
                put("user_id", uid)
                put("is_online", true)
                put("last_seen_at", Instant.now().toString())
            }.toString()
            executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/online_presence")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "resolution=merge-duplicates")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
            }
        } catch (_: Exception) {}
    }
    // endregion

    // region Helpers
    private fun fetchActiveLiveStreamsMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        try {
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/streams?select=id,user_id,host_id,is_live,status,is_demo&is_live=eq.true&limit=60")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (ok) {
                val arr = JSONArray(res.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optBoolean("is_demo", false)) continue
                    if (cleanStr(o, "status").equals("ended", ignoreCase = true)) continue
                    val sid = cleanStr(o, "id")
                    if (sid.isBlank()) continue
                    cleanStr(o, "user_id").takeIf { it.isNotBlank() }?.let { map[it] = sid }
                    cleanStr(o, "host_id").takeIf { it.isNotBlank() }?.let { map[it] = sid }
                }
            }
        } catch (_: Exception) {}
        return map
    }

    private suspend fun dispatchDmPush(senderId: String, receiverIds: List<String>, preview: String, messageId: String) {
        val targets = receiverIds.map { it.trim() }.filter { it.isNotBlank() && it != senderId }.distinct()
        if (targets.isEmpty()) return
        try {
            val senderLabel = getMyDisplayName().takeIf { it.isNotBlank() && it != "You" } ?: "Someone"
            val targetArr = JSONArray().apply { targets.forEach { put(it) } }
            val body = JSONObject().apply {
                put("title", "New message from $senderLabel")
                put("message", preview.trim().ifBlank { "Sent you a message" }.take(180))
                put("targetType", "specific")
                put("targetUserIds", targetArr)
                put("actionUrl", "/messages/$senderId")
                put("eventType", "direct_message")
                if (messageId.isNotBlank() && !messageId.startsWith("sent-") && !messageId.startsWith("temp-")) {
                    put("eventId", messageId)
                }
                put("dispatchFcm", true)
            }.toString()
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/functions/v1/send-notification")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
            }
            if (!ok) {
                Log.w(TAG, "dispatchDmPush HTTP ${res.first}: ${res.second.take(240)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "dispatchDmPush error: ${e.message}")
        }
    }

    /**
     * Optional ack after inserting into group_messages. The DB trigger owns
     * in-app rows + opt-in-only push (default OFF); clients must NOT fan out
     * pushes themselves. send-notification verifies membership + the real
     * message and acks; route is /messages/groups/<id>?message=<id>.
     */
    private suspend fun ackGroupMessage(groupId: String, messageId: String) {
        if (messageId.isBlank() || messageId.startsWith("sent-") ||
            messageId.startsWith("temp-") || messageId.startsWith("local-")
        ) return
        try {
            val body = JSONObject().apply {
                put("eventType", "group_message")
                put("groupId", groupId)
                put("messageId", messageId)
                put("actionUrl", "/messages/groups/$groupId?message=$messageId")
            }.toString()
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/functions/v1/send-notification")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
            }
            if (!ok) {
                Log.w(TAG, "ackGroupMessage HTTP ${res.first}: ${res.second.take(240)}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "ackGroupMessage error: ${e.message}")
        }
    }

    private suspend fun resolveChatMediaUrl(rawUrl: String): String {
        if (rawUrl.startsWith("/media/")) return "file:///android_asset/web$rawUrl"
        if (rawUrl.startsWith("https://banterlore.app/media/")) {
            return "file:///android_asset/web" + rawUrl.removePrefix("https://banterlore.app")
        }
        val objPath = extractChatAttachmentPath(rawUrl) ?: return rawUrl
        val now = System.currentTimeMillis()
        signedUrlCache[objPath]?.let { (cachedUrl, exp) ->
            if (exp > now) return cachedUrl
        }
        return try {
            val body = JSONObject().apply {
                put("path", objPath)
                put("expiresIn", 180)
            }.toString()
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/functions/v1/chat-attachment-url")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
            }
            if (ok && res.second.trim().startsWith("{")) {
                val signed = JSONObject(res.second).optString("signedUrl", "").takeIf { it.startsWith("http") }
                if (signed != null) {
                    signedUrlCache[objPath] = signed to (now + 120_000L)
                    return signed
                }
            }
            rawUrl
        } catch (_: Exception) {
            rawUrl
        }
    }

    private fun extractChatAttachmentPath(url: String): String? {
        val marker = "chat-attachments/"
        val idx = url.indexOf(marker)
        if (idx < 0) return null
        return url.substring(idx + marker.length).substringBefore("?").takeIf { it.isNotBlank() }
    }

    private fun fetchProfilesMap(ids: List<String>): Map<String, ChatPartner> {
        val clean = ids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, ChatPartner>()
        val filter = clean.joinToString(",")
        val url = "$supabaseUrl/rest/v1/profiles?or=(user_id.in.($filter),id.in.($filter))&select=id,user_id,username,display_name,avatar_url"
        val (ok, res) = executeWithAuthRetry { tok ->
            Request.Builder()
                .url(url)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $tok")
                .build()
        }
        if (ok) {
            val arr = JSONArray(res.second.ifBlank { "[]" })
            for (i in 0 until arr.length()) {
                val po = arr.getJSONObject(i)
                val pid = cleanStr(po, "id")
                val uid = cleanStr(po, "user_id").ifBlank { pid }
                val partner = ChatPartner(
                    userId = uid,
                    altId = if (pid.isNotBlank() && pid != uid) pid else null,
                    displayName = cleanStr(po, "display_name"),
                    username = cleanStr(po, "username"),
                    avatarUrl = cleanStr(po, "avatar_url").ifBlank { null }
                )
                if (pid.isNotBlank()) map[pid] = partner
                if (uid.isNotBlank()) map[uid] = partner
            }
        }
        for (id in clean) {
            if (id in map) continue
            try {
                val body = JSONObject().apply { put("_user_id", id) }.toString()
                val (rOk, rRes) = executeWithAuthRetry { tok ->
                    Request.Builder()
                        .url("$supabaseUrl/rest/v1/rpc/get_public_profile")
                        .addHeader("apikey", anonKey)
                        .addHeader("Authorization", "Bearer $tok")
                        .addHeader("Content-Type", "application/json")
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                }
                if (rOk) {
                    val trimmed = rRes.second.trim()
                    val obj = when {
                        trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                        trimmed.startsWith("{") -> JSONObject(trimmed)
                        else -> null
                    }
                    if (obj != null) {
                        val uid = cleanStr(obj, "user_id").ifBlank { id }
                        val partner = ChatPartner(
                            userId = uid,
                            altId = cleanStr(obj, "id").takeIf { it.isNotBlank() && it != uid },
                            displayName = cleanStr(obj, "display_name"),
                            username = cleanStr(obj, "username"),
                            avatarUrl = cleanStr(obj, "avatar_url").ifBlank { null }
                        )
                        map[id] = partner
                        map[uid] = partner
                    }
                }
            } catch (_: Exception) {}
        }
        return map
    }

    private fun fetchPresenceMap(ids: List<String>): Map<String, Pair<Boolean, String?>> {
        val clean = ids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, Pair<Boolean, String?>>()
        try {
            val url = "$supabaseUrl/rest/v1/online_presence?user_id=in.(${clean.joinToString(",")})&select=user_id,is_online,last_seen_at,show_online"
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (ok) {
                val arr = JSONArray(res.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val uid = cleanStr(o, "user_id")
                    if (uid.isBlank() || !o.optBoolean("show_online", true)) continue
                    val lastSeen = cleanStr(o, "last_seen_at").ifBlank { null }
                    val isRecentOnline = o.optBoolean("is_online", false) && isWithinMinutes(lastSeen, 5)
                    map[uid] = isRecentOnline to lastSeen
                }
            }
        } catch (_: Exception) {}
        return map
    }

    private fun fetchVerifiedSet(ids: List<String>): Set<String> {
        val clean = ids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptySet()
        val set = mutableSetOf<String>()
        try {
            val url = "$supabaseUrl/rest/v1/verification_badges?user_id=in.(${clean.joinToString(",")})&select=user_id"
            val (ok, res) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url(url)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (ok) {
                val arr = JSONArray(res.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val uid = cleanStr(arr.getJSONObject(i), "user_id")
                    if (uid.isNotBlank()) set.add(uid)
                }
            }
        } catch (_: Exception) {}
        return set
    }

    private fun isWithinMinutes(iso: String?, minutes: Long): Boolean {
        if (iso.isNullOrBlank()) return false
        return try {
            val then = OffsetDateTime.parse(iso).toInstant()
            Duration.between(then, Instant.now()).toMinutes() <= minutes
        } catch (_: Exception) {
            false
        }
    }
    // endregion

    companion object {
        private const val TAG = "SupabaseChatRepo"

        /** Formats dates exactly like the original screen recording: time today, Yesterday, or M/d */
        fun formatInboxDate(iso: String?): String {
            if (iso.isNullOrBlank()) return ""
            return try {
                val zdt = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
                val today = LocalDate.now()
                val msgDate = zdt.toLocalDate()
                when {
                    msgDate == today -> formatClockTime(iso)
                    msgDate == today.minusDays(1) -> "Yesterday"
                    else -> "${msgDate.monthValue}/${msgDate.dayOfMonth}"
                }
            } catch (_: Exception) {
                ""
            }
        }

        /** Formats group dates like the recording: Dec 19, Dec 18, Nov 26 */
        fun formatGroupDate(iso: String?): String {
            if (iso.isNullOrBlank()) return ""
            return try {
                val zdt = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
                zdt.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
            } catch (_: Exception) {
                ""
            }
        }

        fun formatRelativeTime(iso: String?): String = formatInboxDate(iso)

        fun formatClockTime(iso: String?): String {
            if (iso.isNullOrBlank()) return ""
            return try {
                val zdt = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
                val hour = zdt.hour
                val min = zdt.minute.toString().padStart(2, '0')
                val ampm = if (hour >= 12) "PM" else "AM"
                val h12 = when {
                    hour == 0 -> 12
                    hour > 12 -> hour - 12
                    else -> hour
                }
                "$h12:$min $ampm"
            } catch (_: Exception) {
                ""
            }
        }

        @JvmStatic
        fun isMissingGroupMessagesTable(httpCode: Int, body: String): Boolean {
            if (httpCode == 404) return true
            val lower = body.lowercase()
            return lower.contains("pgrst205") ||
                lower.contains("42p01") ||
                (lower.contains("relation") && lower.contains("does not exist")) ||
                lower.contains("could not find the table")
        }

        @JvmStatic
        fun shouldRetryDmIdentityCandidates(httpCode: Int, lowerBody: String): Boolean {
            return httpCode == 409 ||
                httpCode == 403 ||
                lowerBody.contains("23503") ||
                lowerBody.contains("42501") ||
                lowerBody.contains("foreign key") ||
                lowerBody.contains("row-level security") ||
                lowerBody.contains("violates")
        }

        @JvmStatic
        fun formatDmPreview(cleanText: String, mediaType: String?, mediaUrl: String? = null): String {
            if (cleanText.isNotBlank()) return cleanText
            return when {
                mediaType == "gif" || mediaType == "image/gif" -> "Sent a GIF"
                mediaType == "sticker" -> "Sent a sticker"
                mediaType?.startsWith("image") == true -> "Sent a photo"
                mediaType?.startsWith("video") == true -> "Sent a video"
                mediaType?.startsWith("audio") == true -> "Sent a voice note"
                !mediaUrl.isNullOrBlank() -> "Sent an attachment"
                else -> "Sent a message"
            }
        }

        @JvmStatic
        fun dedupeMessagesById(list: List<ChatMessage>): List<ChatMessage> {
            if (list.size <= 1) return list
            val map = LinkedHashMap<String, ChatMessage>(list.size)
            for (msg in list) {
                val existing = map[msg.id]
                if (existing == null) {
                    map[msg.id] = msg
                } else {
                    // Prefer SENT over SENDING/FAILED and keep isRead = true once read
                    val preferred = when {
                        existing.deliveryState != MessageDeliveryState.SENT && msg.deliveryState == MessageDeliveryState.SENT -> msg
                        existing.deliveryState == MessageDeliveryState.SENT && msg.deliveryState != MessageDeliveryState.SENT -> existing
                        msg.isRead && !existing.isRead -> msg
                        else -> msg.copy(isRead = existing.isRead || msg.isRead)
                    }
                    map[msg.id] = preferred
                }
            }
            return map.values.toList()
        }

        @JvmStatic
        fun reconcileSentMessage(
            existing: List<ChatMessage>,
            tempId: String,
            result: Result<ChatMessage>
        ): List<ChatMessage> {
            val saved = result.getOrNull()
            if (saved == null) {
                return dedupeMessagesById(
                    existing.map { m ->
                        if (m.id == tempId) m.copy(deliveryState = MessageDeliveryState.FAILED) else m
                    }
                )
            }
            // If the polling loop already inserted the real server ID before send returned,
            // remove the temp row cleanly instead of creating two items with the same LazyColumn key.
            val alreadyHasRealId = existing.any { it.id == saved.id && it.id != tempId }
            val updated = if (alreadyHasRealId) {
                existing.filterNot { it.id == tempId }.map { m ->
                    if (m.id == saved.id) m.copy(
                        deliveryState = MessageDeliveryState.SENT,
                        isRead = m.isRead || saved.isRead
                    ) else m
                }
            } else {
                existing.map { m ->
                    if (m.id == tempId) saved else m
                }
            }
            return dedupeMessagesById(updated)
        }
    }
}
