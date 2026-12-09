package com.banterlore.app.live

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

    suspend fun fetchUserProfile(userId: String): Triple<String, String, String?> =
        withContext(Dispatchers.IO) {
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
                        val dn = p.optString("display_name").ifBlank {
                            p.optString("username").ifBlank { SupabaseClient.currentUserName ?: "Creator" }
                        }
                        val un = p.optString("username").ifBlank { SupabaseClient.currentUserHandle ?: "creator" }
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
                        val dn = obj.optString("display_name").ifBlank {
                            obj.optString("username").ifBlank { SupabaseClient.currentUserName ?: "Creator" }
                        }
                        val un = obj.optString("username").ifBlank { SupabaseClient.currentUserHandle ?: "creator" }
                        val av = obj.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }
                        return@withContext Triple(dn, un, av)
                    }
                }
            } catch (_: Exception) {}
            Triple(
                SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Creator",
                SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "creator",
                null
            )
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

    suspend fun endLiveStream(streamId: String) = withContext(Dispatchers.IO) {
        SupabaseClient.init(context)
        try { SupabaseClient.refreshAccessTokenBlocking(context, force = false) } catch (_: Exception) {}
        var token = bearerToken()
        try {
            val sPatch = JSONObject().put("is_live", false)
            for (attempt in 0..1) {
                val req3 = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?${streamEndRowFilter(streamId)}")
                    .patch(sPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer $token")
                    .header("Prefer", "return=minimal")
                    .build()
                var retryAfterRefresh = false
                http.newCall(req3).execute().use { response ->
                    if (response.isSuccessful) return@withContext
                    if (attempt == 0 && response.code == 401) {
                        val refreshed = try {
                            SupabaseClient.refreshAccessTokenBlocking(context, force = true)
                        } catch (_: Exception) { null }
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            retryAfterRefresh = true
                        }
                    }
                    if (!retryAfterRefresh) {
                        Log.w(TAG, "Could not end stream $streamId (HTTP ${response.code})")
                    }
                }
                if (!retryAfterRefresh) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not end stream $streamId: ${e.message}")
        }
    }

    suspend fun fetchActiveStreams(excludeStreamId: String? = null): List<LiveStreamRecord> =
        withContext(Dispatchers.IO) {
            val byId = LinkedHashMap<String, LiveStreamRecord>()
            val token = bearerToken()
            // 1. Query `streams` where is_live = true
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                    "?select=*&is_live=eq.true&order=created_at.desc&limit=25"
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
                            val uid = o.optString("user_id")
                            val (dn, un, av) = if (uid.isNotBlank()) fetchUserProfile(uid) else Triple("Creator", "", null)
                            byId[id] = LiveStreamRecord(
                                id = id,
                                userId = uid,
                                title = o.optString("title").ifBlank { "$dn's Live" },
                                streamKey = o.optString("stream_key", id),
                                roomType = LiveMode.fromWire(o.optString("room_type")),
                                hostDisplayName = dn,
                                hostUsername = un,
                                hostAvatarUrl = av,
                                thumbnailUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" } ?: av,
                                welcomeMessage = o.optString("welcome_message").takeIf { it.isNotBlank() && it != "null" },
                                viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                                likesCount = o.optInt("likes_count", 0),
                                togetherSlots = o.optInt("together_slots", 4).coerceIn(3, 10)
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
                    "?select=*&status=in.(live,active)&order=started_at.desc&limit=25"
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
                            val uid = o.optString("user_id")
                            val (dn, un, av) = if (uid.isNotBlank()) fetchUserProfile(uid) else Triple("Creator", "", null)
                            byId[id] = LiveStreamRecord(
                                id = id,
                                userId = uid,
                                title = o.optString("title").ifBlank { "$dn's Live" },
                                streamKey = o.optString("stream_key", id),
                                roomType = LiveMode.SOLO,
                                hostDisplayName = dn,
                                hostUsername = un,
                                hostAvatarUrl = av,
                                thumbnailUrl = av,
                                welcomeMessage = null,
                                viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                                likesCount = o.optInt("likes_count", 0),
                                togetherSlots = 4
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
        onGlobalTopicJoined: () -> Unit = {}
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
            onGlobalTopicJoined = onGlobalTopicJoined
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
        private val onGlobalTopicJoined: () -> Unit = {}
    ) {
        private val refCounter = AtomicInteger(1)
        private val scheduler = Executors.newSingleThreadScheduledExecutor()
        private var heartbeatFuture: ScheduledFuture<*>? = null
        @Volatile
        private var ws: WebSocket? = null
        @Volatile
        private var closed = false
        private val presenceKeys = mutableSetOf<String>()

        val streamTopic = "realtime:stream:$streamId"
        val globalTopic = "realtime:banterlore-global-live-v2"
        val roomsTopic = "realtime:banterlore-rooms-match-v1"

        fun connect() {
            val wsUrl = SupabaseClient.SUPABASE_URL
                .replace("https://", "wss://")
                .replace("http://", "ws://") +
                "/realtime/v1/websocket?apikey=${SupabaseClient.ANON_KEY}&vsn=1.0.0"

            val req = Request.Builder().url(wsUrl).build()
            ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "Supabase Realtime connected for stream=$streamId")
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
                                if (payload.optString("status") == "ok") {
                                    if (topic == streamTopic) {
                                        trackPresence()
                                    } else if (topic == globalTopic && isHost) {
                                        onGlobalTopicJoined()
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Realtime parse notice: ${e.message}")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.w(TAG, "Realtime socket failure: ${t.message}")
                }
            })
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

        private fun trackPresence() {
            val meta = JSONObject().apply {
                put("user_id", myUserId)
                put("display_name", myDisplayName)
                put("username", myUsername)
                put("avatar_url", myAvatarUrl ?: JSONObject.NULL)
                put("role", if (isHost) "host" else "viewer")
            }
            sendRaw(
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
            sendRaw(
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
            sendRaw(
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
            try { heartbeatFuture?.cancel(true) } catch (_: Exception) {}
            try { ws?.close(1000, "closed") } catch (_: Exception) {}
            ws = null
            try { scheduler.shutdownNow() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TAG = "BanterLiveSupabase"
    }
}
