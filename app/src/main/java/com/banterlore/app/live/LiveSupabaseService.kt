package com.banterlore.app.live

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class AgoraTokenResponse(
    val ok: Boolean,
    val token: String = "",
    val appId: String = AgoraChannelMath.AGORA_APP_ID,
    val error: String? = null
)

data class GiftDeductionResult(
    val ok: Boolean,
    val newBalance: Double = 0.0,
    val insufficient: Boolean = false,
    val error: String? = null
)

/**
 * Native Kotlin client for BanterLore's Supabase Livestream backend:
 *  - Calls deployed `agora-token` Edge Function (never stores Agora Primary Certificate on device!)
 *  - Creates, updates, fetches, and ends `live_streams` & `streams` records
 *  - Uploads optional cover photos to `media-uploads` Storage bucket
 *  - Connects to Supabase Realtime WebSocket for live chat, likes, gifts, presence, Rooms pairing, and Together seats
 */
class LiveSupabaseService(private val context: Context) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun isoNow(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun parseIsoToMs(raw: String?): Long {
        if (raw.isNullOrBlank() || raw == "null") return 0L
        val clean = raw.trim()
        val formats = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val parsed = sdf.parse(clean)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {}
        }
        return 0L
    }

    private fun bearerToken(): String {
        SupabaseClient.init(context)
        return SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: SupabaseClient.ANON_KEY
    }

    suspend fun fetchAgoraToken(channelName: String, role: String, uid: Int): AgoraTokenResponse =
        withContext(Dispatchers.IO) {
            try {
                SupabaseClient.init(context)
                val isPublisher = role.equals("publisher", ignoreCase = true)
                if (isPublisher) {
                    try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
                }
                var jwt = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() && it != SupabaseClient.ANON_KEY }
                if (isPublisher && jwt.isNullOrBlank()) {
                    return@withContext AgoraTokenResponse(
                        ok = false,
                        error = "Sign in required to broadcast live."
                    )
                }
                val payload = JSONObject().apply {
                    put("channelName", channelName)
                    put("role", role)
                    put("uid", uid)
                }

                for (attempt in 0..1) {
                    val authToken = if (!jwt.isNullOrBlank()) jwt else SupabaseClient.ANON_KEY
                    val req = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/functions/v1/agora-token")
                        .post(payload.toString().toRequestBody(jsonMedia))
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer $authToken")
                        .build()
                    http.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        val obj = try { JSONObject(raw) } catch (_: Exception) { null }
                        if (resp.isSuccessful && obj != null && obj.optString("token").isNotBlank()) {
                            return@withContext AgoraTokenResponse(
                                ok = true,
                                token = obj.optString("token"),
                                appId = obj.optString("appId").ifBlank { AgoraChannelMath.AGORA_APP_ID }
                            )
                        }
                        if (attempt == 0 && isPublisher && resp.code == 401) {
                            val refreshed = try {
                                SupabaseClient.refreshAccessTokenBlocking(context, force = true)
                            } catch (_: Exception) { null }
                            if (!refreshed.isNullOrBlank() && refreshed != jwt) {
                                jwt = refreshed
                                return@use
                            }
                        }
                        val errMsg = obj?.optString("error")?.takeIf { it.isNotBlank() }
                            ?: "Token server error (HTTP ${resp.code})"
                        Log.w(TAG, "agora-token failed (${resp.code}): $raw")
                        return@withContext AgoraTokenResponse(ok = false, error = errMsg)
                    }
                }
                AgoraTokenResponse(ok = false, error = "Invalid or expired session. Please sign in again.")
            } catch (e: Exception) {
                Log.e(TAG, "fetchAgoraToken exception", e)
                AgoraTokenResponse(ok = false, error = e.message ?: "Network error contacting token server")
            }
        }

    private fun isPlaceholderName(raw: String?): Boolean {
        val s = raw?.trim()?.lowercase().orEmpty()
        return s.isEmpty() || s == "null" || s == "creator" || s == "live creator" ||
            s == "banterlore creator" || s == "user" || s == "unknown" || s == "anonymous"
    }

    private fun resolveDisplayName(rawDn: String?, rawUn: String?, title: String? = null): String {
        val dn = rawDn?.trim().orEmpty()
        if (!isPlaceholderName(dn)) return dn
        val un = rawUn?.trim().orEmpty().removePrefix("@")
        if (!isPlaceholderName(un)) return un
        val fromTitle = title?.trim()
            ?.replace(Regex("'?s\\s+(live|room|stream)$", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()
        if (fromTitle.isNotEmpty() && !isPlaceholderName(fromTitle) &&
            !fromTitle.equals("Live Broadcast", ignoreCase = true) &&
            !fromTitle.equals("Live Stream", ignoreCase = true)
        ) {
            return fromTitle
        }
        return "Loading..."
    }

    suspend fun fetchUserProfile(userId: String): Triple<String, String, String?> =
        withContext(Dispatchers.IO) {
            val isSelf = userId.isNotBlank() && userId == SupabaseClient.currentUserId
            val selfName = if (isSelf) SupabaseClient.currentUserName?.takeIf { !isPlaceholderName(it) } else null
            val selfHandle = if (isSelf) SupabaseClient.currentUserHandle?.takeIf { !isPlaceholderName(it) } else null
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                    "?select=id,user_id,display_name,username,avatar_url&or=(user_id.eq.$userId,id.eq.$userId)&limit=1"
                val req = Request.Builder()
                    .url(url)
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer ${bearerToken()}")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                    if (arr.length() > 0) {
                        val p = arr.getJSONObject(0)
                        val rawDn = p.optString("display_name").takeIf { !isPlaceholderName(it) }
                        val rawUn = p.optString("username").takeIf { !isPlaceholderName(it) }
                        val dn = rawDn ?: rawUn ?: selfName ?: ""
                        val un = rawUn ?: selfHandle ?: ""
                        val av = p.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                        return@withContext Triple(dn, un, av)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchUserProfile notice: ${e.message}")
            }
            // Fallback to get_public_profile RPC when direct profiles SELECT is RLS-restricted
            try {
                val rpcReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/get_public_profile")
                    .post(JSONObject().put("_user_id", userId).toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer ${bearerToken()}")
                    .build()
                http.newCall(rpcReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty().trim()
                    val obj = when {
                        raw.startsWith("[") -> JSONArray(raw).optJSONObject(0)
                        raw.startsWith("{") -> JSONObject(raw)
                        else -> null
                    }
                    if (obj != null) {
                        val rawDn = obj.optString("display_name").takeIf { !isPlaceholderName(it) }
                        val rawUn = obj.optString("username").takeIf { !isPlaceholderName(it) }
                        val dn = rawDn ?: rawUn ?: selfName ?: ""
                        val un = rawUn ?: selfHandle ?: ""
                        val av = obj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                        return@withContext Triple(dn, un, av)
                    }
                }
            } catch (_: Exception) {}
            Triple(selfName ?: "", selfHandle ?: "", null)
        }

    private fun resolveProfileIdBlocking(userId: String): String? {
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?select=id,user_id&or=(user_id.eq.$userId,id.eq.$userId)&limit=1"
            val req = Request.Builder()
                .url(url)
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                if (arr.length() > 0) {
                    val p = arr.getJSONObject(0)
                    val pid = p.optString("id").takeIf { it.isNotBlank() && it != "null" }
                    if (pid != null) return pid
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun postRestTable(table: String, row: JSONObject, token: String): Pair<Int, String> {
        val req = Request.Builder()
            .url("${SupabaseClient.SUPABASE_URL}/rest/v1/$table")
            .post(JSONArray().put(row).toString().toRequestBody(jsonMedia))
            .header("apikey", SupabaseClient.ANON_KEY)
            .header("Authorization", "Bearer $token")
            .header("Prefer", "return=minimal")
            .build()
        return http.newCall(req).execute().use { resp ->
            resp.code to (resp.body?.string().orEmpty())
        }
    }

    suspend fun uploadCoverPhoto(streamId: String, uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var n: Int
                while (input.read(buf).also { n = it } != -1) out.write(buf, 0, n)
                out.toByteArray()
            } ?: return@withContext null
            val cleanId = streamId.replace(Regex("[^a-zA-Z0-9_-]"), "").take(24).ifEmpty { "live" }
            val path = "live-covers/cover-$cleanId-${System.currentTimeMillis()}.jpg"
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/storage/v1/object/media-uploads/$path")
                .post(bytes.toRequestBody("image/jpeg".toMediaType()))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("x-upsert", "true")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    return@withContext "${SupabaseClient.SUPABASE_URL}/storage/v1/object/public/media-uploads/$path"
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "uploadCoverPhoto notice: ${e.message}")
        }
        null
    }

    suspend fun createLiveStream(
        userId: String,
        displayName: String,
        username: String,
        avatarUrl: String?,
        title: String,
        welcomeMessage: String?,
        mode: LiveMode,
        togetherSlots: Int,
        coverUrl: String?
    ): LiveStreamRecord = withContext(Dispatchers.IO) {
        require(mode != LiveMode.TOGETHER) { "This feature is currently locked and still in production. It will be available in a future update." }
        // Ensure JWT is fresh BEFORE DB inserts without rotating a still-valid refresh token
        SupabaseClient.init(context)
        try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
        var token = bearerToken()
        val jwtSub = SupabaseClient.extractJwtSub(token)
        val profileId = resolveProfileIdBlocking(userId.ifBlank { jwtSub.orEmpty() })
        // Try profileId first (if streams.user_id references profiles.id), then auth.uid()
        val userIdCandidates = listOfNotNull(
            profileId,
            userId.takeIf { it.isNotBlank() },
            jwtSub?.takeIf { it.isNotBlank() }
        ).distinct()

        val id = UUID.randomUUID().toString()
        val keyPrefix = userId.replace(Regex("[^a-zA-Z0-9]"), "").take(8).ifEmpty { "live" }
        val streamKey = "live_${keyPrefix}_${System.currentTimeMillis().toString(36)}"
        val finalTitle = title.trim().ifEmpty { "$displayName's Live" }

        // Close any leftover is_live=true rows for this creator so duplicate cards can never accumulate
        if (userIdCandidates.isNotEmpty()) {
            try {
                val cleanupPatch = JSONObject().put("is_live", false).put("viewer_count", 0)
                val cleanupFilter = if (userIdCandidates.size > 1) {
                    "user_id=in.(${userIdCandidates.joinToString(",")})&is_live=eq.true"
                } else {
                    "user_id=eq.${userIdCandidates.first()}&is_live=eq.true"
                }
                val cleanupReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?$cleanupFilter")
                    .patch(cleanupPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(cleanupReq).execute().close()
            } catch (e: Exception) {
                Log.w(TAG, "Pre-create stale stream cleanup notice: ${e.message}")
            }
        }

        // Insert into `streams` base table (note: `live_streams` is a read-only SQL view backed by `streams`;
        // `streams` does NOT have a `playback_url` column — `live_streams` computes it).
        var streamsInserted = false
        var lastInsertError: String? = null
        var retriedAuthRefresh = false
        for (uidCand in userIdCandidates) {
            if (streamsInserted) break
            try {
                val sRow = JSONObject().apply {
                    put("id", id)
                    put("user_id", uidCand)
                    put("title", finalTitle)
                    put("description", "")
                    put("thumbnail_url", coverUrl ?: avatarUrl ?: JSONObject.NULL)
                    put("welcome_message", welcomeMessage?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                    put("stream_key", streamKey)
                    put("is_live", true)
                    put("viewer_count", 1)
                    put("likes_count", 0)
                    put("room_type", mode.wireValue)
                    if (mode == LiveMode.ROOMS) put("room_status", "searching")
                    if (mode == LiveMode.TOGETHER) put("together_slots", togetherSlots.coerceIn(3, 10))
                }
                var (code, body) = postRestTable("streams", sRow, token)
                // If session JWT was rejected (401), force-refresh once and retry
                if (code == 401 && !retriedAuthRefresh) {
                    retriedAuthRefresh = true
                    val refreshed = try {
                        SupabaseClient.refreshAccessTokenBlocking(context, force = true)
                    } catch (_: Exception) { null }
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        token = refreshed
                        val retryAuth = postRestTable("streams", sRow, token)
                        code = retryAuth.first
                        body = retryAuth.second
                    }
                }
                // Dynamically strip any unknown column reported by PostgREST (PGRST204 / 42703)
                var stripAttempts = 0
                while (code !in 200..299 && stripAttempts < 4 &&
                    (body.contains("PGRST204") || body.contains("42703") || body.contains("column"))
                ) {
                    val missingCol = extractMissingColumnName(body)
                    if (missingCol != null && sRow.has(missingCol) &&
                        missingCol !in setOf("id", "user_id", "title", "is_live")
                    ) {
                        sRow.remove(missingCol)
                        stripAttempts++
                        val retryStrip = postRestTable("streams", sRow, token)
                        code = retryStrip.first
                        body = retryStrip.second
                    } else {
                        break
                    }
                }
                // Final bare-minimum fallback if schema differs further
                if (code !in 200..299 &&
                    (body.contains("PGRST204") || body.contains("42703") || body.contains("column") || body.contains("schema"))
                ) {
                    val minimalRow = JSONObject().apply {
                        put("id", id)
                        put("user_id", uidCand)
                        put("title", finalTitle)
                        put("stream_key", streamKey)
                        put("is_live", true)
                    }
                    val retry = postRestTable("streams", minimalRow, token)
                    code = retry.first
                    body = retry.second
                }
                if (code in 200..299) {
                    streamsInserted = true
                    Log.d(TAG, "streams insert succeeded for id=$id uid=$uidCand")
                } else {
                    lastInsertError = "HTTP $code: $body"
                    Log.w(TAG, "streams insert failed ($code) uid=$uidCand: $body")
                }
            } catch (e: Exception) {
                lastInsertError = e.message
                Log.w(TAG, "streams insert notice: ${e.message}")
            }
        }

        if (!streamsInserted) {
            throw IllegalStateException(
                if (lastInsertError?.contains("401") == true || lastInsertError?.contains("JWT", ignoreCase = true) == true) {
                    "Your session expired. Please sign in again to go live."
                } else {
                    "Could not create livestream room. ${lastInsertError.orEmpty()}"
                }
            )
        }

        notifyFollowersWentLiveAsync(
            hostUserId = userId,
            hostProfileId = profileId,
            hostDisplayName = displayName,
            streamTitle = finalTitle,
            streamId = id,
            token = token
        )

        LiveStreamRecord(
            id = id,
            userId = userId,
            title = finalTitle,
            streamKey = streamKey,
            roomType = mode,
            hostDisplayName = displayName,
            hostUsername = username,
            hostAvatarUrl = avatarUrl,
            thumbnailUrl = coverUrl ?: avatarUrl,
            welcomeMessage = welcomeMessage?.trim()?.takeIf { it.isNotEmpty() },
            viewerCount = 1,
            likesCount = 0,
            togetherSlots = togetherSlots.coerceIn(3, 10)
        )
    }

    private fun notifyFollowersWentLiveAsync(
        hostUserId: String,
        hostProfileId: String?,
        hostDisplayName: String,
        streamTitle: String,
        streamId: String,
        token: String
    ) {
        Thread {
            try {
                val hostIds = listOfNotNull(hostUserId.takeIf { it.isNotBlank() }, hostProfileId?.takeIf { it.isNotBlank() }).distinct()
                if (hostIds.isEmpty()) return@Thread
                val filter = if (hostIds.size > 1) {
                    "following_id=in.(${hostIds.joinToString(",")})"
                } else {
                    "following_id=eq.${hostIds.first()}"
                }
                val followsReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/follows?$filter&select=follower_id&limit=40")
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                val followerIds = linkedSetOf<String>()
                http.newCall(followsReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@Thread
                    val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                    for (i in 0 until arr.length()) {
                        val fid = arr.optJSONObject(i)?.optString("follower_id", "")?.trim().orEmpty()
                        if (fid.isNotEmpty() && !hostIds.contains(fid)) followerIds.add(fid)
                    }
                }
                if (followerIds.isEmpty()) return@Thread

                // Send real-time FCM push + Alert Center alert to each follower via send-notification Edge Function
                for (followerId in followerIds.take(25)) {
                    try {
                        val body = JSONObject().apply {
                            put("eventType", "friend_activity")
                            put("recipientUserId", followerId)
                            put("actorName", hostDisplayName)
                            put("title", "$hostDisplayName is LIVE now")
                            put("message", "$streamTitle • Tap to watch live")
                            put("actionUrl", "/live?stream=$streamId")
                        }
                        val pushReq = Request.Builder()
                            .url("${SupabaseClient.SUPABASE_URL}/functions/v1/send-notification")
                            .post(body.toString().toRequestBody(jsonMedia))
                            .header("apikey", SupabaseClient.ANON_KEY)
                            .header("Authorization", "Bearer $token")
                            .build()
                        http.newCall(pushReq).execute().close()
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "notifyFollowersWentLiveAsync notice: ${e.message}")
            }
        }.start()
    }

    suspend fun updateStreamMetadata(streamId: String, title: String?, welcomeMessage: String?) =
        withContext(Dispatchers.IO) {
            try {
                val patch = JSONObject()
                if (!title.isNullOrBlank()) patch.put("title", title.trim())
                if (welcomeMessage != null) patch.put("welcome_message", welcomeMessage.trim())
                if (patch.length() == 0) return@withContext
                val req = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                    .patch(patch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer ${bearerToken()}")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(req).execute().close()
            } catch (e: Exception) {
                Log.w(TAG, "updateStreamMetadata notice: ${e.message}")
            }
        }

    private fun extractMissingColumnName(errorBody: String): String? {
        // Matches PostgREST: Could not find the 'playback_url' column of 'streams'
        val pgrstMatch = Regex("Could not find the '([a-zA-Z0-9_]+)' column").find(errorBody)
        if (pgrstMatch != null) return pgrstMatch.groupValues.getOrNull(1)
        // Matches Postgres: column streams.playback_url does not exist OR column "playback_url" of relation "streams" does not exist
        val pgMatch = Regex("column\\s+\"?(?:[a-zA-Z0-9_]+\\.)?([a-zA-Z0-9_]+)\"?\\s+(?:of relation|does not exist)").find(errorBody)
        return pgMatch?.groupValues?.getOrNull(1)
    }

    fun endLiveStreamFireAndForget(streamId: String, hostUserId: String? = null) {
        cleanupScope.launch {
            endLiveStream(streamId, hostUserId)
        }
    }

    suspend fun endLiveStream(streamId: String, hostUserId: String? = null) = withContext(Dispatchers.IO) {
        SupabaseClient.init(context)
        try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
        var token = bearerToken()
        val sPatch = JSONObject().put("is_live", false).put("viewer_count", 0)
        try {
            for (attempt in 0..1) {
                val req3 = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?${streamEndRowFilter(streamId)}")
                    .patch(sPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                var retryAfterRefresh = false
                var succeeded = false
                http.newCall(req3).execute().use { response ->
                    if (response.isSuccessful) {
                        succeeded = true
                    } else if (attempt == 0 && response.code == 401) {
                        val refreshed = try {
                            SupabaseClient.refreshAccessTokenBlocking(context, force = true)
                        } catch (_: Exception) { null }
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            retryAfterRefresh = true
                        }
                    } else {
                        Log.w(TAG, "Could not end stream $streamId (HTTP ${response.code})")
                    }
                }
                if (succeeded || !retryAfterRefresh) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not end stream $streamId: ${e.message}")
        }

        // Also close any other lingering is_live=true rows for this host so no ghost block survives
        val cleanHost = hostUserId?.trim().orEmpty()
        if (cleanHost.isNotEmpty()) {
            try {
                val jwtSub = SupabaseClient.extractJwtSub(token)
                val profileId = resolveProfileIdBlocking(cleanHost)
                val hostIds = listOfNotNull(cleanHost, profileId, jwtSub?.takeIf { it.isNotBlank() }).distinct()
                val filter = if (hostIds.size > 1) {
                    "user_id=in.(${hostIds.joinToString(",")})&is_live=eq.true"
                } else {
                    "user_id=eq.${hostIds.first()}&is_live=eq.true"
                }
                val sweepReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?$filter")
                    .patch(sPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(sweepReq).execute().close()
                // Also unpublish any live user_posts rows for this host
                val upFilter = if (hostIds.size > 1) {
                    "user_id=in.(${hostIds.joinToString(",")})&post_type=eq.live&is_published=eq.true"
                } else {
                    "user_id=eq.${hostIds.first()}&post_type=eq.live&is_published=eq.true"
                }
                val upReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts?$upFilter")
                    .patch(JSONObject().put("is_published", false).toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(upReq).execute().close()
            } catch (_: Exception) {}
        }

        // Best-effort update on live_streams if writable
        try {
            val lsPatch = JSONObject().put("status", "ended").put("ended_at", isoNow())
            val lsReq = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams?id=eq.$streamId")
                .patch(lsPatch.toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer $token")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(lsReq).execute().close()
        } catch (_: Exception) {}
    }

    suspend fun touchStreamHeartbeat(streamId: String, viewerCount: Int, likesCount: Int) =
        withContext(Dispatchers.IO) {
            if (streamId.isBlank()) return@withContext
            val token = bearerToken()
            val patch = JSONObject().apply {
                put("viewer_count", maxOf(1, viewerCount))
                put("likes_count", maxOf(0, likesCount))
                put("updated_at", isoNow())
            }
            try {
                val req = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                    .patch(patch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val missing = extractMissingColumnName(body)
                        if (missing != null && patch.has(missing)) {
                            patch.remove(missing)
                            if (patch.length() > 0) {
                                val retry = Request.Builder()
                                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                                    .patch(patch.toString().toRequestBody(jsonMedia))
                                    .header("apikey", SupabaseClient.ANON_KEY)
                                    .header("Authorization", "Bearer $token")
                                    .header("Prefer", "return=minimal")
                                    .build()
                                http.newCall(retry).execute().close()
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

    fun persistLikesCountFireAndForget(streamId: String, likesCount: Int) {
        if (streamId.isBlank()) return
        cleanupScope.launch {
            persistLikesCount(streamId, likesCount)
        }
    }

    suspend fun persistLikesCount(streamId: String, likesCount: Int) = withContext(Dispatchers.IO) {
        if (streamId.isBlank()) return@withContext
        try {
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                .patch(JSONObject().put("likes_count", maxOf(0, likesCount)).toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    suspend fun updateStreamRoomsPartner(streamId: String, partner: RoomsPartner?) =
        withContext(Dispatchers.IO) {
            if (streamId.isBlank()) return@withContext
            val patch = JSONObject().apply {
                put("room_type", LiveMode.ROOMS.wireValue)
                put("room_status", if (partner != null) "paired" else "searching")
                put("partner_stream_id", partner?.streamId ?: JSONObject.NULL)
                put("partner_user_id", partner?.userId?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            }
            try {
                val token = bearerToken()
                var req = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                    .patch(patch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        var retries = 0
                        while (retries < 3 && patch.length() > 0 &&
                            (body.contains("PGRST204") || body.contains("42703") || body.contains("column"))
                        ) {
                            val missing = extractMissingColumnName(body) ?: break
                            if (!patch.has(missing)) break
                            patch.remove(missing)
                            retries++
                        }
                        if (patch.length() > 0 && retries > 0) {
                            req = Request.Builder()
                                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                                .patch(patch.toString().toRequestBody(jsonMedia))
                                .header("apikey", SupabaseClient.ANON_KEY)
                                .header("Authorization", "Bearer $token")
                                .header("Prefer", "return=minimal")
                                .build()
                            http.newCall(req).execute().close()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "updateStreamRoomsPartner notice: ${e.message}")
            }
        }

    private fun localCommentPrefs() =
        context.applicationContext.getSharedPreferences(LOCAL_COMMENTS_PREFS, Context.MODE_PRIVATE)

    private fun loadLocalStreamComments(streamId: String): List<LiveChatMessage> {
        if (streamId.isBlank()) return emptyList()
        return try {
            val raw = localCommentPrefs().getString("c_$streamId", null).orEmpty()
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val list = ArrayList<LiveChatMessage>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("text")
                if (text.isBlank()) continue
                list.add(
                    LiveChatMessage(
                        id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                        userId = o.optString("user_id"),
                        displayName = o.optString("display_name", "Viewer"),
                        username = o.optString("username"),
                        avatarUrl = o.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                        text = text,
                        giftEmoji = o.optString("gift_emoji").takeIf { it.isNotBlank() && it != "null" },
                        giftName = o.optString("gift_name").takeIf { it.isNotBlank() && it != "null" },
                        giftCoins = o.optInt("gift_coins", 0),
                        timestampMs = o.optLong("ts", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLocalStreamComment(streamId: String, msg: LiveChatMessage) {
        if (streamId.isBlank() || msg.isSystem) return
        try {
            val existing = loadLocalStreamComments(streamId).filterNot { it.id == msg.id }.toMutableList()
            existing.add(msg)
            val trimmed = existing.takeLast(80)
            val arr = JSONArray()
            for (m in trimmed) {
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("user_id", m.userId)
                        put("display_name", m.displayName)
                        put("username", m.username)
                        put("avatar_url", m.avatarUrl ?: JSONObject.NULL)
                        put("text", m.text)
                        put("gift_emoji", m.giftEmoji ?: JSONObject.NULL)
                        put("gift_name", m.giftName ?: JSONObject.NULL)
                        put("gift_coins", m.giftCoins)
                        put("ts", m.timestampMs)
                    }
                )
            }
            localCommentPrefs().edit().putString("c_$streamId", arr.toString()).apply()
        } catch (_: Exception) {}
    }

    suspend fun saveStreamComment(streamId: String, msg: LiveChatMessage) =
        withContext(Dispatchers.IO) {
            if (streamId.isBlank() || msg.isSystem || msg.text.isBlank()) return@withContext
            saveLocalStreamComment(streamId, msg)
            if (streamCommentsTableMissing) return@withContext
            try {
                val row = JSONObject().apply {
                    put("id", msg.id)
                    put("stream_id", streamId)
                    put("user_id", msg.userId.ifBlank { JSONObject.NULL })
                    put("display_name", msg.displayName)
                    put("username", msg.username)
                    put("avatar_url", msg.avatarUrl ?: JSONObject.NULL)
                    put("text", msg.text)
                }
                val (code, body) = postRestTable("stream_comments", row, bearerToken())
                if (code == 404 || body.contains("PGRST205") || body.contains("42P01")) {
                    streamCommentsTableMissing = true
                }
            } catch (_: Exception) {}
        }

    suspend fun fetchStreamComments(streamId: String): List<LiveChatMessage> =
        withContext(Dispatchers.IO) {
            if (streamId.isBlank()) return@withContext emptyList()
            val merged = LinkedHashMap<String, LiveChatMessage>()
            // 1. Hydrate local cache immediately so returning users see their comments right away
            for (m in loadLocalStreamComments(streamId)) {
                merged[m.id] = m
            }
            // 2. Fetch persisted comments from Supabase `stream_comments` table if provisioned
            if (!streamCommentsTableMissing) {
                try {
                    val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/stream_comments" +
                        "?select=*&stream_id=eq.$streamId&order=created_at.asc&limit=80"
                    val req = Request.Builder()
                        .url(url)
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer ${bearerToken()}")
                        .get()
                        .build()
                    http.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val arr = JSONArray(raw.ifBlank { "[]" })
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val text = o.optString("text").ifBlank { o.optString("message") }
                                if (text.isBlank()) continue
                                val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                                merged[id] = LiveChatMessage(
                                    id = id,
                                    userId = o.optString("user_id"),
                                    displayName = o.optString("display_name", "Viewer"),
                                    username = o.optString("username"),
                                    avatarUrl = o.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                                    text = text,
                                    timestampMs = parseIsoToMs(o.optString("created_at")).takeIf { it > 0L }
                                        ?: System.currentTimeMillis()
                                )
                            }
                        } else if (resp.code == 404 || raw.contains("PGRST205") || raw.contains("42P01")) {
                            streamCommentsTableMissing = true
                        }
                    }
                } catch (_: Exception) {}
            }
            merged.values.sortedBy { it.timestampMs }.takeLast(80)
        }

    suspend fun isStreamStillLive(streamId: String): Boolean = withContext(Dispatchers.IO) {
        if (streamId.isBlank()) return@withContext false
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                "?select=id,is_live,updated_at,created_at&id=eq.$streamId&limit=1"
            val req = Request.Builder()
                .url(url)
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext true
                val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                if (arr.length() == 0) return@withContext false
                val row = arr.getJSONObject(0)
                if (!row.optBoolean("is_live", false)) return@withContext false
                val now = System.currentTimeMillis()
                val updatedMs = parseIsoToMs(row.optString("updated_at"))
                val createdMs = parseIsoToMs(row.optString("created_at"))
                if (updatedMs > 0L && now - updatedMs > STALE_HEARTBEAT_MS) return@withContext false
                if (updatedMs == 0L && createdMs > 0L && now - createdMs > STALE_FALLBACK_MS) return@withContext false
                true
            }
        } catch (_: Exception) {
            true
        }
    }

    suspend fun fetchWalletBalance(userId: String): Double = withContext(Dispatchers.IO) {
        val cleanUid = userId.trim()
        if (cleanUid.isEmpty() || cleanUid.startsWith("viewer_")) return@withContext 0.0
        SupabaseClient.init(context)
        try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
        val token = bearerToken()
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/wallets?select=balance&user_id=eq.$cleanUid&limit=1"
            val req = Request.Builder()
                .url(url)
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext 0.0
                val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                if (arr.length() == 0) return@withContext 0.0
                val bal = arr.getJSONObject(0).optDouble("balance", 0.0)
                if (bal.isNaN() || bal < 0.0) 0.0 else bal
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchWalletBalance notice: ${e.message}")
            0.0
        }
    }

    /**
     * Strictly verifies the sender has enough coins in Supabase `wallets` and atomically deducts
     * them using a conditional `balance=gte.<cost>` filter + `Prefer: return=representation`.
     * NEVER allows sending a gift when balance is 0 or less than the gift price.
     */
    suspend fun deductCoinsAndCreditHost(
        senderId: String,
        hostId: String?,
        giftCost: Int,
        giftId: String,
        streamId: String?
    ): GiftDeductionResult = withContext(Dispatchers.IO) {
        val cleanSender = senderId.trim()
        if (cleanSender.isEmpty() || cleanSender.startsWith("viewer_")) {
            return@withContext GiftDeductionResult(ok = false, error = "Sign in to send gifts.")
        }
        if (giftCost <= 0) {
            return@withContext GiftDeductionResult(ok = false, error = "Invalid gift price.")
        }
        SupabaseClient.init(context)
        try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
        var token = bearerToken()
        if (token == SupabaseClient.ANON_KEY) {
            return@withContext GiftDeductionResult(ok = false, error = "Please sign in to send gifts.")
        }

        // 1. Read authoritative live wallet balance from Supabase
        val currentBalance = fetchWalletBalance(cleanSender)
        if (currentBalance < giftCost.toDouble()) {
            return@withContext GiftDeductionResult(
                ok = false,
                newBalance = currentBalance,
                insufficient = true,
                error = "Insufficient coins"
            )
        }

        // 2. Atomic conditional deduction: ONLY updates if wallets.balance >= giftCost
        val nextBalance = Math.round((currentBalance - giftCost) * 100.0) / 100.0
        var deductedBalance: Double? = null
        try {
            val deductPatch = JSONObject().put("balance", maxOf(0.0, nextBalance))
            for (attempt in 0..1) {
                val deductReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/wallets?user_id=eq.$cleanSender&balance=gte.$giftCost&select=balance")
                    .patch(deductPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=representation")
                    .build()
                var retry401 = false
                http.newCall(deductReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val arr = try { JSONArray(raw.ifBlank { "[]" }) } catch (_: Exception) { JSONArray() }
                        if (arr.length() > 0) {
                            deductedBalance = arr.getJSONObject(0).optDouble("balance", nextBalance)
                        } else {
                            // 0 rows matched balance >= giftCost -> insufficient coins!
                            return@withContext GiftDeductionResult(
                                ok = false,
                                newBalance = fetchWalletBalance(cleanSender),
                                insufficient = true,
                                error = "Insufficient coins"
                            )
                        }
                    } else if (attempt == 0 && resp.code == 401) {
                        val refreshed = try { SupabaseClient.refreshAccessTokenBlocking(context, force = true) } catch (_: Exception) { null }
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            retry401 = true
                        }
                    } else {
                        Log.w(TAG, "Wallet deduct failed (${resp.code}): $raw")
                        return@withContext GiftDeductionResult(
                            ok = false,
                            newBalance = currentBalance,
                            error = "Could not process coin payment."
                        )
                    }
                }
                if (!retry401) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wallet deduct exception: ${e.message}")
            return@withContext GiftDeductionResult(
                ok = false,
                newBalance = currentBalance,
                error = "Network error processing gift."
            )
        }

        val finalBal = deductedBalance ?: return@withContext GiftDeductionResult(
            ok = false,
            newBalance = fetchWalletBalance(cleanSender),
            insufficient = true,
            error = "Insufficient coins"
        )

        // 3. Credit host share according to platform_economy_settings (default 90%)
        val cleanHost = hostId?.trim().orEmpty()
        if (cleanHost.isNotEmpty() && cleanHost != cleanSender) {
            try {
                var pct = 0.90
                try {
                    val ecoReq = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/rest/v1/platform_economy_settings?select=gift_receiver_percent&limit=1")
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer $token")
                        .get()
                        .build()
                    http.newCall(ecoReq).execute().use { r ->
                        if (r.isSuccessful) {
                            val arr = JSONArray(r.body?.string().orEmpty().ifBlank { "[]" })
                            if (arr.length() > 0) {
                                val rawPct = arr.getJSONObject(0).optDouble("gift_receiver_percent", 90.0)
                                if (!rawPct.isNaN()) pct = (rawPct.coerceIn(0.0, 100.0)) / 100.0
                            }
                        }
                    }
                } catch (_: Exception) {}

                val hostShare = Math.round(giftCost * pct * 100.0) / 100.0
                val platformShare = Math.round((giftCost - hostShare) * 100.0) / 100.0

                // Check host wallet
                val hwReq = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/wallets?select=balance&user_id=eq.$cleanHost&limit=1")
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                var hostExists = false
                var hostCurrent = 0.0
                http.newCall(hwReq).execute().use { r ->
                    if (r.isSuccessful) {
                        val arr = JSONArray(r.body?.string().orEmpty().ifBlank { "[]" })
                        if (arr.length() > 0) {
                            hostExists = true
                            hostCurrent = arr.getJSONObject(0).optDouble("balance", 0.0)
                        }
                    }
                }
                if (hostExists) {
                    val nextHostBal = Math.round((hostCurrent + hostShare) * 100.0) / 100.0
                    val patchHw = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/rest/v1/wallets?user_id=eq.$cleanHost")
                        .patch(JSONObject().put("balance", nextHostBal).toString().toRequestBody(jsonMedia))
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer $token")
                        .header("Prefer", "return=minimal")
                        .build()
                    http.newCall(patchHw).execute().close()
                } else {
                    postRestTable(
                        "wallets",
                        JSONObject().put("user_id", cleanHost).put("balance", hostShare),
                        token
                    )
                }

                // Best-effort log gift transaction
                if (!streamId.isNullOrBlank()) {
                    try {
                        val tx = JSONObject().apply {
                            put("sender_id", cleanSender)
                            put("receiver_id", cleanHost)
                            put("gift_id", giftId)
                            put("content_id", streamId)
                            put("content_type", "live")
                            put("coins_spent", giftCost)
                            put("receiver_share", hostShare)
                            put("platform_share", platformShare)
                        }
                        postRestTable("gift_transactions", tx, token)
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "Credit host share notice: ${e.message}")
            }
        }

        GiftDeductionResult(ok = true, newBalance = finalBal)
    }

    suspend fun checkIsFollowing(myUserId: String, hostUserId: String): Boolean = withContext(Dispatchers.IO) {
        if (myUserId.isBlank() || hostUserId.isBlank() || myUserId == hostUserId || myUserId.startsWith("viewer_")) {
            return@withContext false
        }
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/follows" +
                "?select=id&follower_id=eq.$myUserId&following_id=eq.$hostUserId&limit=1"
            val req = Request.Builder()
                .url(url)
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                arr.length() > 0
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun toggleFollow(myUserId: String, hostUserId: String, currentlyFollowing: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (myUserId.isBlank() || hostUserId.isBlank() || myUserId == hostUserId || myUserId.startsWith("viewer_")) {
                return@withContext currentlyFollowing
            }
            val token = bearerToken()
            try {
                if (currentlyFollowing) {
                    val req = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/rest/v1/follows?follower_id=eq.$myUserId&following_id=eq.$hostUserId")
                        .delete()
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer $token")
                        .build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) return@withContext false
                    }
                } else {
                    val row = JSONObject().put("follower_id", myUserId).put("following_id", hostUserId)
                    val (code, _) = postRestTable("follows", row, token)
                    if (code in 200..299 || code == 409) return@withContext true
                }
            } catch (e: Exception) {
                Log.w(TAG, "toggleFollow notice: ${e.message}")
            }
            currentlyFollowing
        }

    /** Loads followed creators in one request so live recommendations avoid N+1 lookups. */
    suspend fun fetchFollowedHostIds(myUserId: String): Set<String> = withContext(Dispatchers.IO) {
        val uid = myUserId.trim()
        if (uid.isBlank() || uid.startsWith("viewer_")) return@withContext emptySet()
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/follows?select=following_id&follower_id=eq.$uid&limit=500"
            val req = Request.Builder()
                .url(url)
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptySet()
                val rows = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                buildSet {
                    for (i in 0 until rows.length()) {
                        val id = rows.optJSONObject(i)?.optString("following_id").orEmpty().trim()
                        if (id.isNotBlank() && id != uid && id != "null") add(id)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchFollowedHostIds notice: ${e.message}")
            emptySet()
        }
    }

    suspend fun fetchActiveStreams(excludeStreamId: String? = null): List<LiveStreamRecord> =
        withContext(Dispatchers.IO) {
            val byId = LinkedHashMap<String, LiveStreamRecord>()
            val seenHostUserIds = mutableSetOf<String>()
            val now = System.currentTimeMillis()
            val token = bearerToken()
            // 1. Query `streams` where is_live = true (newest first; deduplicate by host & skip stale ghosts)
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                    "?select=*&is_live=eq.true&order=created_at.desc&limit=30"
                val req = Request.Builder()
                    .url(url)
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val id = o.optString("id")
                            if (id.isBlank() || id == excludeStreamId) continue
                            val updatedMs = parseIsoToMs(o.optString("updated_at"))
                            val createdMs = parseIsoToMs(o.optString("created_at"))
                            // Skip ghost streams whose heartbeat/timestamps are stale or missing
                            if (updatedMs == 0L && createdMs == 0L) continue
                            if (updatedMs > 0L && now - updatedMs > STALE_HEARTBEAT_MS) continue
                            if (updatedMs == 0L && createdMs > 0L && now - createdMs > STALE_FALLBACK_MS) continue
                            val uid = o.optString("user_id")
                            if (uid.isNotBlank() && !seenHostUserIds.add(uid)) continue
                            val rawTitle = o.optString("title")
                            val (rawDn, un, av) = if (uid.isNotBlank()) fetchUserProfile(uid) else Triple("", "", null)
                            val dn = resolveDisplayName(rawDn, un, rawTitle)
                            val partnerStreamId = o.optString("partner_stream_id").takeIf { it.isNotBlank() && it != "null" }
                            val partnerUserId = o.optString("partner_user_id").takeIf { it.isNotBlank() && it != "null" }
                            var partnerDn: String? = null
                            var partnerAv: String? = null
                            if (!partnerUserId.isNullOrBlank()) {
                                val (pDn, pUn, pAv) = fetchUserProfile(partnerUserId)
                                partnerDn = resolveDisplayName(pDn, pUn, null).takeIf { it != "Loading..." }
                                partnerAv = pAv
                            }
                            val guestArr = o.optJSONArray("together_guests")
                            val guestAvatars = mutableListOf<String>()
                            var guestCount = o.optInt("guest_count", 0)
                            if (guestArr != null) {
                                guestCount = maxOf(guestCount, guestArr.length())
                                for (gi in 0 until guestArr.length()) {
                                    val gObj = guestArr.optJSONObject(gi) ?: continue
                                    val gAv = gObj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                                    if (gAv != null && guestAvatars.size < 4) guestAvatars.add(gAv)
                                }
                            }
                            val rawModeWire = o.optString("room_type").ifBlank { o.optString("mode") }
                            val resolvedMode = when {
                                rawModeWire.equals("rooms", ignoreCase = true) || !partnerStreamId.isNullOrBlank() -> LiveMode.ROOMS
                                rawModeWire.equals("together", ignoreCase = true) ||
                                    rawModeWire.equals("multi_guests", ignoreCase = true) ||
                                    rawModeWire.equals("multi_8", ignoreCase = true) ||
                                    guestCount > 0 -> LiveMode.TOGETHER
                                else -> LiveMode.SOLO
                            }
                            byId[id] = LiveStreamRecord(
                                id = id,
                                userId = uid,
                                title = rawTitle.ifBlank { if (dn != "Loading...") "$dn's Live" else "Live" },
                                streamKey = o.optString("stream_key", id),
                                roomType = resolvedMode,
                                hostDisplayName = dn,
                                hostUsername = un,
                                hostAvatarUrl = av,
                                thumbnailUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" } ?: av,
                                welcomeMessage = o.optString("welcome_message").takeIf { it.isNotBlank() && it != "null" },
                                viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                                likesCount = o.optInt("likes_count", 0),
                                togetherSlots = o.optInt("together_slots", 4).coerceIn(3, 10),
                                partnerStreamId = partnerStreamId,
                                partnerUserId = partnerUserId,
                                partnerDisplayName = partnerDn,
                                partnerAvatarUrl = partnerAv,
                                togetherGuestCount = guestCount,
                                guestAvatarUrls = guestAvatars,
                                createdAtMs = createdMs,
                                updatedAtMs = updatedMs
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchActiveStreams streams notice: ${e.message}")
            }

            // 2. Also query `live_streams` where status in (live, active)
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams" +
                    "?select=*&status=in.(live,active)&order=started_at.desc&limit=30"
                val req = Request.Builder()
                    .url(url)
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val id = o.optString("id").ifBlank { o.optString("livepeer_stream_id") }
                            if (id.isBlank() || id == excludeStreamId || byId.containsKey(id)) continue
                            val updatedMs = parseIsoToMs(o.optString("updated_at"))
                            val createdMs = parseIsoToMs(o.optString("started_at").ifBlank { o.optString("created_at") })
                            if (updatedMs == 0L && createdMs == 0L) continue
                            if (updatedMs > 0L && now - updatedMs > STALE_HEARTBEAT_MS) continue
                            if (updatedMs == 0L && createdMs > 0L && now - createdMs > STALE_FALLBACK_MS) continue
                            val uid = o.optString("user_id")
                            if (uid.isNotBlank() && !seenHostUserIds.add(uid)) continue
                            val rawTitle = o.optString("title")
                            val (rawDn, un, av) = if (uid.isNotBlank()) fetchUserProfile(uid) else Triple("", "", null)
                            val dn = resolveDisplayName(rawDn, un, rawTitle)
                            val rawModeWire = o.optString("room_type").ifBlank { o.optString("mode") }
                            val partnerStreamId = o.optString("partner_stream_id").takeIf { it.isNotBlank() && it != "null" }
                            val partnerUserId = o.optString("partner_user_id").takeIf { it.isNotBlank() && it != "null" }
                            val guestArr = o.optJSONArray("together_guests")
                            val guestAvatars = mutableListOf<String>()
                            var guestCount = o.optInt("guest_count", 0)
                            if (guestArr != null) {
                                guestCount = maxOf(guestCount, guestArr.length())
                                for (gi in 0 until guestArr.length()) {
                                    val gObj = guestArr.optJSONObject(gi) ?: continue
                                    val gAv = gObj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                                    if (gAv != null && guestAvatars.size < 4) guestAvatars.add(gAv)
                                }
                            }
                            val resolvedMode = when {
                                rawModeWire.equals("rooms", ignoreCase = true) || !partnerStreamId.isNullOrBlank() -> LiveMode.ROOMS
                                rawModeWire.equals("together", ignoreCase = true) ||
                                    rawModeWire.equals("multi_guests", ignoreCase = true) ||
                                    rawModeWire.equals("multi_8", ignoreCase = true) ||
                                    guestCount > 0 -> LiveMode.TOGETHER
                                else -> LiveMode.SOLO
                            }
                            byId[id] = LiveStreamRecord(
                                id = id,
                                userId = uid,
                                title = rawTitle.ifBlank { if (dn != "Loading...") "$dn's Live" else "Live" },
                                streamKey = o.optString("stream_key", id),
                                roomType = resolvedMode,
                                hostDisplayName = dn,
                                hostUsername = un,
                                hostAvatarUrl = av,
                                thumbnailUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" } ?: av,
                                welcomeMessage = null,
                                viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                                likesCount = o.optInt("likes_count", 0),
                                togetherSlots = o.optInt("together_slots", 4).coerceIn(3, 10),
                                partnerStreamId = partnerStreamId,
                                partnerUserId = partnerUserId,
                                togetherGuestCount = guestCount,
                                guestAvatarUrls = guestAvatars,
                                createdAtMs = createdMs,
                                updatedAtMs = updatedMs
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchActiveStreams live_streams notice: ${e.message}")
            }
            byId.values.toList()
        }

    /**
     * Lightweight Supabase Realtime Phoenix v1 WebSocket client for instant chat, likes,
     * gifts, presence counts, Rooms pairing, and Together guest invitations.
     */
    fun openRealtimeSession(
        streamId: String,
        myUserId: String,
        myDisplayName: String,
        myUsername: String,
        myAvatarUrl: String?,
        isHost: Boolean,
        isRoomsMode: Boolean,
        onBroadcast: (topic: String, event: String, payload: JSONObject) -> Unit,
        onPresenceCount: (count: Int) -> Unit,
        onGlobalTopicJoined: () -> Unit = {},
        onStreamTopicJoined: () -> Unit = {}
    ): RealtimeSession {
        val session = RealtimeSession(
            http = http,
            streamId = streamId,
            myUserId = myUserId,
            myDisplayName = myDisplayName,
            myUsername = myUsername,
            myAvatarUrl = myAvatarUrl,
            isHost = isHost,
            isRoomsMode = isRoomsMode,
            onBroadcast = onBroadcast,
            onPresenceCount = onPresenceCount,
            onGlobalTopicJoined = onGlobalTopicJoined,
            onStreamTopicJoined = onStreamTopicJoined
        )
        session.connect()
        return session
    }

    class RealtimeSession(
        private val http: OkHttpClient,
        private val streamId: String,
        private val myUserId: String,
        private val myDisplayName: String,
        private val myUsername: String,
        private val myAvatarUrl: String?,
        private val isHost: Boolean,
        private val isRoomsMode: Boolean,
        private val onBroadcast: (topic: String, event: String, payload: JSONObject) -> Unit,
        private val onPresenceCount: (count: Int) -> Unit,
        private val onGlobalTopicJoined: () -> Unit = {},
        private val onStreamTopicJoined: () -> Unit = {}
    ) {
        private val refCounter = AtomicInteger(1)
        private val scheduler = Executors.newSingleThreadScheduledExecutor()
        private var heartbeatFuture: ScheduledFuture<*>? = null
        private var reconnectFuture: ScheduledFuture<*>? = null
        @Volatile
        private var ws: WebSocket? = null
        @Volatile
        private var socketOpen = false
        @Volatile
        private var closed = false
        private var reconnectAttempt = 0
        private val presenceKeys = mutableSetOf<String>()
        private val joinedTopics = ConcurrentHashMap.newKeySet<String>()
        private val pendingByTopic = ConcurrentHashMap<String, ConcurrentLinkedQueue<JSONObject>>()

        val streamTopic = "realtime:stream:$streamId"
        val globalTopic = "realtime:banterlore-global-live-v2"
        val roomsTopic = "realtime:banterlore-rooms-match-v1"

        fun connect() {
            if (closed) return
            val wsUrl = SupabaseClient.SUPABASE_URL
                .replace("https://", "wss://")
                .replace("http://", "ws://") +
                "/realtime/v1/websocket?apikey=${SupabaseClient.ANON_KEY}&vsn=1.0.0"

            val req = Request.Builder().url(wsUrl).build()
            ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (closed) {
                        webSocket.close(1000, "closed")
                        return
                    }
                    Log.d(TAG, "Supabase Realtime connected for stream=$streamId")
                    socketOpen = true
                    reconnectAttempt = 0
                    joinedTopics.clear()
                    joinTopic(streamTopic, withPresence = true)
                    joinTopic(globalTopic, withPresence = isHost)
                    if (isRoomsMode) joinTopic(roomsTopic, withPresence = false)
                    heartbeatFuture?.cancel(false)
                    heartbeatFuture = scheduler.scheduleAtFixedRate({
                        sendRaw(
                            JSONObject().apply {
                                put("topic", "phoenix")
                                put("event", "heartbeat")
                                put("payload", JSONObject())
                                put("ref", refCounter.getAndIncrement().toString())
                            }
                        )
                    }, 20, 20, TimeUnit.SECONDS)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val msg = JSONObject(text)
                        val topic = msg.optString("topic")
                        val event = msg.optString("event")
                        val payload = msg.optJSONObject("payload") ?: JSONObject()

                        when (event) {
                            "broadcast" -> {
                                val innerEvent = payload.optString("event")
                                val innerPayload = payload.optJSONObject("payload") ?: JSONObject()
                                if (innerEvent.isNotBlank()) {
                                    onBroadcast(topic, innerEvent, innerPayload)
                                }
                            }
                            "presence_state" -> {
                                if (topic == streamTopic) {
                                    synchronized(presenceKeys) {
                                        presenceKeys.clear()
                                        val it = payload.keys()
                                        while (it.hasNext()) presenceKeys.add(it.next())
                                        onPresenceCount(maxOf(1, presenceKeys.size))
                                    }
                                }
                            }
                            "presence_diff" -> {
                                if (topic == streamTopic) {
                                    synchronized(presenceKeys) {
                                        payload.optJSONObject("joins")?.keys()?.forEach { presenceKeys.add(it) }
                                        payload.optJSONObject("leaves")?.keys()?.forEach { presenceKeys.remove(it) }
                                        onPresenceCount(maxOf(1, presenceKeys.size))
                                    }
                                }
                            }
                            "phx_reply" -> {
                                if (payload.optString("status") == "ok" && topic.isNotBlank() && topic != "phoenix") {
                                    val firstJoin = joinedTopics.add(topic)
                                    flushPendingForTopic(topic)
                                    if (firstJoin) {
                                        if (topic == streamTopic) {
                                            trackPresence()
                                            onStreamTopicJoined()
                                        } else if (topic == globalTopic && isHost) {
                                            onGlobalTopicJoined()
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Realtime parse notice: ${e.message}")
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    socketOpen = false
                    joinedTopics.clear()
                    if (!closed) scheduleReconnect()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    socketOpen = false
                    joinedTopics.clear()
                    Log.w(TAG, "Realtime socket failure: ${t.message}")
                    if (!closed) scheduleReconnect()
                }
            })
        }

        private fun scheduleReconnect() {
            if (closed) return
            reconnectFuture?.cancel(false)
            val delayMs = when (reconnectAttempt) {
                0 -> 1500L
                1 -> 3000L
                2 -> 6000L
                else -> 10_000L
            }
            reconnectAttempt++
            try {
                reconnectFuture = scheduler.schedule({
                    if (!closed) {
                        Log.d(TAG, "Reconnecting Supabase Realtime for stream=$streamId (attempt=$reconnectAttempt)")
                        connect()
                    }
                }, delayMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {}
        }

        private fun joinTopic(topic: String, withPresence: Boolean) {
            val cfg = JSONObject().apply {
                put("broadcast", JSONObject().apply {
                    put("ack", false)
                    put("self", false)
                })
                if (withPresence) {
                    put("presence", JSONObject().apply { put("key", myUserId) })
                }
            }
            sendRaw(
                JSONObject().apply {
                    put("topic", topic)
                    put("event", "phx_join")
                    put("payload", JSONObject().put("config", cfg))
                    put("ref", refCounter.getAndIncrement().toString())
                }
            )
        }

        private fun enqueueOrSend(topic: String, obj: JSONObject) {
            if (closed) return
            if (socketOpen && joinedTopics.contains(topic)) {
                sendRaw(obj)
            } else {
                val q = pendingByTopic.getOrPut(topic) { ConcurrentLinkedQueue() }
                q.add(obj)
                while (q.size > 40) q.poll()
            }
        }

        private fun flushPendingForTopic(topic: String) {
            val q = pendingByTopic[topic] ?: return
            while (!closed && socketOpen) {
                val next = q.poll() ?: break
                sendRaw(next)
            }
        }

        private fun trackPresence() {
            val meta = JSONObject().apply {
                put("user_id", myUserId)
                put("display_name", myDisplayName)
                put("username", myUsername)
                put("avatar_url", myAvatarUrl ?: JSONObject.NULL)
                put("role", if (isHost) "host" else "viewer")
            }
            enqueueOrSend(
                streamTopic,
                JSONObject().apply {
                    put("topic", streamTopic)
                    put("event", "presence")
                    put("payload", JSONObject().apply {
                        put("type", "presence")
                        put("event", "track")
                        put("payload", meta)
                    })
                    put("ref", refCounter.getAndIncrement().toString())
                }
            )
        }

        fun trackGlobalPresence(meta: JSONObject) {
            enqueueOrSend(
                globalTopic,
                JSONObject().apply {
                    put("topic", globalTopic)
                    put("event", "presence")
                    put("payload", JSONObject().apply {
                        put("type", "presence")
                        put("event", "track")
                        put("payload", meta)
                    })
                    put("ref", refCounter.getAndIncrement().toString())
                }
            )
        }

        fun sendBroadcast(topic: String = streamTopic, event: String, payload: JSONObject) {
            enqueueOrSend(
                topic,
                JSONObject().apply {
                    put("topic", topic)
                    put("event", "broadcast")
                    put("payload", JSONObject().apply {
                        put("type", "broadcast")
                        put("event", event)
                        put("payload", payload)
                    })
                    put("ref", refCounter.getAndIncrement().toString())
                }
            )
        }

        private fun sendRaw(obj: JSONObject) {
            if (closed) return
            try { ws?.send(obj.toString()) } catch (_: Exception) {}
        }

        fun close() {
            closed = true
            socketOpen = false
            joinedTopics.clear()
            pendingByTopic.clear()
            try { heartbeatFuture?.cancel(true) } catch (_: Exception) {}
            try { reconnectFuture?.cancel(true) } catch (_: Exception) {}
            try { ws?.close(1000, "closed") } catch (_: Exception) {}
            ws = null
            try { scheduler.shutdownNow() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TAG = "BanterLiveSupabase"
        private const val LOCAL_COMMENTS_PREFS = "banterlore_live_comments_cache"
        private const val STALE_HEARTBEAT_MS = 150_000L // 2.5 minutes without DB heartbeat = ghost stream
        private const val STALE_FALLBACK_MS = 150_000L // 2.5 minutes fallback if table lacks updated_at
        @Volatile
        private var streamCommentsTableMissing = false
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
