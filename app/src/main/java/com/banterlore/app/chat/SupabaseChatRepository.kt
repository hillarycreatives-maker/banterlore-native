package com.banterlore.app.chat

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Dispatchers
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
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SupabaseChatRepository(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val supabaseUrl = SupabaseClient.SUPABASE_URL
    private val anonKey = SupabaseClient.ANON_KEY
    private val jsonMediaType = "application/json".toMediaType()
    private val signedUrlCache = ConcurrentHashMap<String, Pair<String, Long>>()

    fun getCurrentUserId(): String? {
        SupabaseClient.init(context)
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: prefs.getString("user_id", null)?.takeIf { it.isNotBlank() }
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

    private fun getMyDisplayName(): String {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserName?.takeIf { it.isNotBlank() }
            ?: prefs.getString("username", null)?.takeIf { it.isNotBlank() }
            ?: "Someone"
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
        var token = currentAccessToken()
        for (attempt in 0..1) {
            var shouldRetry = false
            var resultPair: Pair<Boolean, Pair<Int, String>>? = null
            client.newCall(buildRequest(token)).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (resp.isSuccessful) {
                    resultPair = true to (resp.code to body)
                } else if (attempt == 0 && (resp.code == 401 || resp.code == 403 || body.contains("JWT", ignoreCase = true))) {
                    val refreshed = SupabaseClient.refreshAccessTokenBlocking(context, force = false)
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        token = refreshed
                        shouldRetry = true
                    } else {
                        resultPair = false to (resp.code to body)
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

    suspend fun loadConversations(): Result<List<ChatConversation>> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext Result.failure(IllegalStateException("Please sign in to view your messages."))

            val orFilter = myIds.flatMap { id -> listOf("sender_id.eq.$id", "receiver_id.eq.$id") }.joinToString(",")
            val url = "$supabaseUrl/rest/v1/direct_messages?select=id,sender_id,receiver_id,message,created_at,is_read,media_type,media_url&or=($orFilter)&order=created_at.desc&limit=300"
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
                var unread: Int
            )

            val aggMap = LinkedHashMap<String, ThreadAgg>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val sender = obj.optString("sender_id", "")
                val receiver = obj.optString("receiver_id", "")
                if (sender.isBlank() || receiver.isBlank()) continue
                val isMine = sender in myIdSet
                val partnerId = if (isMine) receiver else sender
                if (partnerId in myIdSet) continue

                val rawText = obj.optString("message", "").trim()
                val mediaType = obj.optString("media_type", "")
                val preview = when {
                    rawText == "[Message deleted]" -> "Message deleted"
                    rawText.isNotBlank() -> rawText
                    mediaType.startsWith("image") -> "Photo"
                    mediaType.startsWith("video") -> "Video"
                    mediaType.startsWith("audio") -> "Audio message"
                    obj.optString("media_url", "").isNotBlank() -> "Attachment"
                    else -> "Message"
                }
                val createdAt = obj.optString("created_at", "")
                val isRead = obj.optBoolean("is_read", false)

                val existing = aggMap[partnerId]
                if (existing == null) {
                    aggMap[partnerId] = ThreadAgg(
                        partnerId = partnerId,
                        lastMsg = preview,
                        lastAt = createdAt,
                        lastFromMe = isMine,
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
                    unreadCount = agg.unread
                )
            }
            Result.success(conversations)
        } catch (e: Exception) {
            Log.w(TAG, "loadConversations error: ${e.message}")
            Result.failure(IllegalStateException("Network error loading messages."))
        }
    }

    /**
     * Loads all mutual-follow Friends (people who follow each other with the signed-in user),
     * enriched with live stream status, online presence, and verification badges.
     * Sorted: Live now first, then online, then alphabetically.
     */
    suspend fun loadFriends(): List<ChatPartner> = withContext(Dispatchers.IO) {
        try {
            val myIds = getMyAllIds()
            if (myIds.isEmpty()) return@withContext emptyList()
            val myIdSet = myIds.toSet()
            val inClause = myIds.joinToString(",")

            val followingRaw = mutableSetOf<String>()
            val followersRaw = mutableSetOf<String>()

            val (okOut, resOut) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/follows?select=following_id&follower_id=in.($inClause)&limit=500")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (okOut) {
                val arr = JSONArray(resOut.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val fid = arr.optJSONObject(i)?.optString("following_id", "")?.trim().orEmpty()
                    if (fid.isNotBlank() && fid !in myIdSet) followingRaw.add(fid)
                }
            }

            val (okIn, resIn) = executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/rest/v1/follows?select=follower_id&following_id=in.($inClause)&limit=500")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .build()
            }
            if (okIn) {
                val arr = JSONArray(resIn.second.ifBlank { "[]" })
                for (i in 0 until arr.length()) {
                    val fid = arr.optJSONObject(i)?.optString("follower_id", "")?.trim().orEmpty()
                    if (fid.isNotBlank() && fid !in myIdSet) followersRaw.add(fid)
                }
            }

            if (followingRaw.isEmpty() || followersRaw.isEmpty()) return@withContext emptyList()

            // Hydrate profiles for the union so profiles.id vs profiles.user_id mismatches still match as friends
            val unionIds = (followingRaw + followersRaw).toList()
            val profiles = fetchProfilesMap(unionIds)

            fun canonicalKey(rawId: String): String {
                val p = profiles[rawId]
                return p?.userId?.takeIf { it.isNotBlank() } ?: rawId
            }

            val followingCanon = followingRaw.map(::canonicalKey).toSet()
            val followersCanon = followersRaw.map(::canonicalKey).toSet()
            val mutualCanon = followingCanon.intersect(followersCanon)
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
                    isFriend = true
                )
            }.sortedWith(
                compareByDescending<ChatPartner> { it.isLive }
                    .thenByDescending { it.isOnline }
                    .thenBy { it.displayName.lowercase() }
            )
        } catch (e: Exception) {
            Log.w(TAG, "loadFriends error: ${e.message}")
            emptyList()
        }
    }

    private fun fetchActiveLiveStreamsMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        // 1. streams table (is_live = true)
        try {
            val url = "$supabaseUrl/rest/v1/streams?select=id,user_id,host_id,is_live,status,is_demo&is_live=eq.true&limit=60"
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
                    if (o.optBoolean("is_demo", false)) continue
                    if (o.optString("status", "").equals("ended", ignoreCase = true)) continue
                    val sid = o.optString("id", "").trim()
                    if (sid.isBlank()) continue
                    val uid = o.optString("user_id", "").trim()
                    val hid = o.optString("host_id", "").trim()
                    if (uid.isNotBlank()) map[uid] = sid
                    if (hid.isNotBlank()) map[hid] = sid
                }
            }
        } catch (_: Exception) {}

        // 2. live_streams table (status in live,active)
        try {
            val url = "$supabaseUrl/rest/v1/live_streams?select=id,user_id,host_id,status,is_demo&status=in.(live,active)&limit=60"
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
                    if (o.optBoolean("is_demo", false)) continue
                    val sid = o.optString("id", "").trim()
                    if (sid.isBlank()) continue
                    val uid = o.optString("user_id", "").trim()
                    val hid = o.optString("host_id", "").trim()
                    if (uid.isNotBlank() && uid !in map) map[uid] = sid
                    if (hid.isNotBlank() && hid !in map) map[hid] = sid
                }
            }
        } catch (_: Exception) {}
        return map
    }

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
                val uid = po.optString("user_id", "").ifBlank { po.optString("id", "") }
                val pid = po.optString("id", "").ifBlank { null }
                if (uid.isBlank() || uid in myIdSet || (pid != null && pid in myIdSet)) continue
                ids.add(uid)
                list.add(
                    ChatPartner(
                        userId = uid,
                        altId = if (pid != uid) pid else null,
                        displayName = po.optString("display_name", "").ifBlank { po.optString("username", "User") },
                        username = po.optString("username", ""),
                        avatarUrl = po.optString("avatar_url", "").ifBlank { null }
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
            if (!ok) {
                // Retry without reply_to_id if schema doesn't expose it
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
                return@withContext Result.success(parseMessages(fbRes.second, myIdSet))
            }
            Result.success(parseMessages(res.second, myIdSet))
        } catch (e: Exception) {
            Log.w(TAG, "loadThread error: ${e.message}")
            Result.failure(IllegalStateException("Network error loading chat."))
        }
    }

    private suspend fun parseMessages(body: String, myIdSet: Set<String>): List<ChatMessage> {
        val arr = JSONArray(body.ifBlank { "[]" })
        val result = ArrayList<ChatMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val senderId = o.optString("sender_id", "")
            val text = o.optString("message", "")
            val rawMedia = o.optString("media_url", "").ifBlank { null }
            val resolvedMedia = if (rawMedia != null) resolveChatMediaUrl(rawMedia) else null
            result.add(
                ChatMessage(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    senderId = senderId,
                    receiverId = o.optString("receiver_id", ""),
                    text = text,
                    createdAt = o.optString("created_at", ""),
                    isMine = senderId in myIdSet,
                    isRead = o.optBoolean("is_read", false),
                    isDeleted = text == "[Message deleted]",
                    mediaUrl = resolvedMedia,
                    mediaType = o.optString("media_type", "").ifBlank { null },
                    fileName = o.optString("file_name", "").ifBlank { null },
                    replyToId = o.optString("reply_to_id", "").ifBlank { null },
                    deliveryState = MessageDeliveryState.SENT
                )
            )
        }
        return result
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
        val trySchemas = listOf(
            Triple(true, !replyToId.isNullOrBlank() && !replyToId.startsWith("temp-"), "return=representation"),
            Triple(false, !replyToId.isNullOrBlank() && !replyToId.startsWith("temp-"), "return=representation"),
            Triple(false, false, "return=representation"),
            Triple(true, false, "return=representation"),
            Triple(false, false, "return=minimal")
        )

        var lastError = "Couldn't send message."
        for (senderId in myIds) {
            for ((includeRecipient, includeReply, prefer) in trySchemas) {
                val payload = JSONObject().apply {
                    put("sender_id", senderId)
                    put("receiver_id", partnerId)
                    if (includeRecipient) put("recipient_id", partnerId)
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
                    val row = when {
                        trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                        trimmed.startsWith("{") -> JSONObject(trimmed)
                        else -> null
                    }
                    val savedId = row?.optString("id", "")?.ifBlank { null } ?: "sent-${System.currentTimeMillis()}"
                    val savedAt = row?.optString("created_at", "")?.ifBlank { null } ?: Instant.now().toString()
                    dispatchDmPush(senderId, partnerId, cleanText.ifBlank { if (mediaType?.startsWith("image") == true) "Sent a photo" else "Sent an attachment" }, savedId)
                    return@withContext Result.success(
                        ChatMessage(
                            id = savedId,
                            senderId = senderId,
                            receiverId = partnerId,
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
                    )
                } else {
                    lastError = "Send failed (${res.first})."
                    val lower = res.second.lowercase()
                    if (res.first == 400 || lower.contains("column") || lower.contains("schema") || lower.contains("recipient_id") || lower.contains("reply_to_id") || lower.contains("row-level security")) {
                        continue
                    }
                }
            }
        }
        Result.failure(IllegalStateException(lastError))
    }

    suspend fun uploadImageAttachment(uri: Uri): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            val uid = getCurrentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            val ext = when {
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                else -> "jpg"
            }
            tempFile = File.createTempFile("bl_chat_", ".$ext", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext Result.failure(IllegalStateException("Couldn't read selected image."))

            val fileName = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext"
            val uploadPath = "dm/$uid/$fileName"
            val uploadRes = SupabaseClient.uploadFileToBucketDetailed(
                context = context,
                bucket = "chat-attachments",
                path = uploadPath,
                file = tempFile,
                mimeType = mime
            )
            if (!uploadRes.publicUrl.isNullOrBlank()) {
                Result.success(uploadRes.publicUrl to mime)
            } else {
                Result.failure(IllegalStateException(uploadRes.errorMessage ?: "Image upload failed."))
            }
        } catch (e: Exception) {
            Log.w(TAG, "uploadImageAttachment error: ${e.message}")
            Result.failure(IllegalStateException("Couldn't upload image."))
        } finally {
            try { tempFile?.delete() } catch (_: Exception) {}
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

    private suspend fun dispatchDmPush(senderId: String, receiverId: String, preview: String, messageId: String) {
        if (senderId == receiverId) return
        try {
            val body = JSONObject().apply {
                put("title", "New message from ${getMyDisplayName()}")
                put("message", preview.take(180))
                put("targetType", "specific")
                put("targetUserIds", JSONArray().put(receiverId))
                put("actionUrl", "/messages/$senderId")
                put("eventType", "direct_message")
                if (!messageId.startsWith("sent-") && !messageId.startsWith("temp-")) {
                    put("eventId", messageId)
                }
                put("dispatchFcm", true)
            }.toString()
            executeWithAuthRetry { tok ->
                Request.Builder()
                    .url("$supabaseUrl/functions/v1/send-notification")
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $tok")
                    .addHeader("Content-Type", "application/json")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
            }
        } catch (_: Exception) {}
    }

    private suspend fun resolveChatMediaUrl(rawUrl: String): String {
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
                val pid = po.optString("id", "")
                val uid = po.optString("user_id", "").ifBlank { pid }
                val partner = ChatPartner(
                    userId = uid,
                    altId = if (pid.isNotBlank() && pid != uid) pid else null,
                    displayName = po.optString("display_name", ""),
                    username = po.optString("username", ""),
                    avatarUrl = po.optString("avatar_url", "").ifBlank { null }
                )
                if (pid.isNotBlank()) map[pid] = partner
                if (uid.isNotBlank()) map[uid] = partner
            }
        }
        // Fallback RPC for any missing user IDs (match Supabase parameter name _user_id)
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
                        val uid = obj.optString("user_id", "").ifBlank { id }
                        val partner = ChatPartner(
                            userId = uid,
                            altId = obj.optString("id", "").takeIf { it.isNotBlank() && it != uid },
                            displayName = obj.optString("display_name", ""),
                            username = obj.optString("username", ""),
                            avatarUrl = obj.optString("avatar_url", "").ifBlank { null }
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
                    val uid = o.optString("user_id", "")
                    if (uid.isBlank() || o.optBoolean("show_online", true).not()) continue
                    val lastSeen = o.optString("last_seen_at", "").ifBlank { null }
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
                    val uid = arr.getJSONObject(i).optString("user_id", "")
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

    companion object {
        private const val TAG = "SupabaseChatRepo"

        fun formatRelativeTime(iso: String?): String {
            if (iso.isNullOrBlank()) return ""
            return try {
                val instant = OffsetDateTime.parse(iso).toInstant()
                val diffSec = Duration.between(instant, Instant.now()).seconds.coerceAtLeast(0)
                when {
                    diffSec < 60 -> "now"
                    diffSec < 3600 -> "${diffSec / 60}m"
                    diffSec < 86400 -> "${diffSec / 3600}h"
                    diffSec < 604800 -> "${diffSec / 86400}d"
                    else -> "${diffSec / 604800}w"
                }
            } catch (_: Exception) {
                ""
            }
        }

        fun formatClockTime(iso: String?): String {
            if (iso.isNullOrBlank()) return ""
            return try {
                val zdt = OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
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
    }
}
