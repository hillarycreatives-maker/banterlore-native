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
                    try { SupabaseClient.refreshAccessTokenBlocking(context) } catch (_: Exception) {}
                }
                val jwt = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() }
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
                val reqBuilder = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/functions/v1/agora-token")
                    .post(payload.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Content-Type", "application/json")
                if (!jwt.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $jwt")
                } else {
                    reqBuilder.header("Authorization", "Bearer ${SupabaseClient.ANON_KEY}")
                }
                http.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val obj = try { JSONObject(raw) } catch (_: Exception) { null }
                    if (resp.isSuccessful && obj != null && obj.optString("token").isNotBlank()) {
                        AgoraTokenResponse(
                            ok = true,
                            token = obj.optString("token"),
                            appId = obj.optString("appId").ifBlank { AgoraChannelMath.AGORA_APP_ID }
                        )
                    } else {
                        val errMsg = obj?.optString("error")?.takeIf { it.isNotBlank() }
                            ?: "Token server error (HTTP ${resp.code})"
                        Log.w(TAG, "agora-token failed (${resp.code}): $raw")
                        AgoraTokenResponse(ok = false, error = errMsg)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "fetchAgoraToken exception", e)
                AgoraTokenResponse(ok = false, error = e.message ?: "Network error contacting token server")
            }
        }

    suspend fun fetchUserProfile(userId: String): Triple<String, String, String?> =
        withContext(Dispatchers.IO) {
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                    "?select=display_name,username,avatar_url&user_id=eq.$userId&limit=1"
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
            Triple(
                SupabaseClient.currentUserName?.takeIf { it.isNotBlank() } ?: "Creator",
                SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() } ?: "creator",
                null
            )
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
        val id = UUID.randomUUID().toString()
        val keyPrefix = userId.replace(Regex("[^a-zA-Z0-9]"), "").take(8).ifEmpty { "live" }
        val streamKey = "live_${keyPrefix}_${System.currentTimeMillis().toString(36)}"
        val finalTitle = title.trim().ifEmpty { "$displayName's Live" }
        val nowIso = isoNow()

        // 1. Insert into `live_streams` (used by BanterLore Live feed)
        try {
            val row = JSONObject().apply {
                put("id", id)
                put("user_id", userId)
                put("livepeer_stream_id", id)
                put("stream_key", streamKey)
                put("playback_id", streamKey)
                put("playback_url", "agora://${AgoraChannelMath.streamIdToChannel(id)}")
                put("rtmp_ingest_url", "agora://${AgoraChannelMath.streamIdToChannel(id)}")
                put("title", finalTitle)
                put("status", "live")
                put("started_at", nowIso)
            }
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams")
                .post(JSONArray().put(row).toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(req).execute().close()
        } catch (e: Exception) {
            Log.w(TAG, "live_streams insert notice: ${e.message}")
        }

        // 2. Insert into `streams` (metadata table used by Rooms/Together/Recommendations)
        try {
            val sRow = JSONObject().apply {
                put("id", id)
                put("user_id", userId)
                put("title", finalTitle)
                put("description", "")
                put("thumbnail_url", coverUrl ?: avatarUrl ?: JSONObject.NULL)
                put("welcome_message", welcomeMessage?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                put("stream_key", streamKey)
                put("is_live", true)
                put("viewer_count", 1)
                put("likes_count", 0)
                put("playback_url", "agora://${AgoraChannelMath.streamIdToChannel(id)}")
                put("room_type", mode.wireValue)
                if (mode == LiveMode.ROOMS) put("room_status", "searching")
                if (mode == LiveMode.TOGETHER) put("together_slots", togetherSlots.coerceIn(3, 10))
            }
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams")
                .post(JSONArray().put(sRow).toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(req).execute().close()
        } catch (e: Exception) {
            Log.w(TAG, "streams insert notice: ${e.message}")
        }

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

                if (!title.isNullOrBlank()) {
                    val lsPatch = JSONObject().put("title", title.trim())
                    val req2 = Request.Builder()
                        .url("${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams?id=eq.$streamId")
                        .patch(lsPatch.toString().toRequestBody(jsonMedia))
                        .header("apikey", SupabaseClient.ANON_KEY)
                        .header("Authorization", "Bearer ${bearerToken()}")
                        .header("Prefer", "return=minimal")
                        .build()
                    http.newCall(req2).execute().close()
                }
            } catch (e: Exception) {
                Log.w(TAG, "updateStreamMetadata notice: ${e.message}")
            }
        }

    suspend fun endLiveStream(streamId: String, userId: String?) = withContext(Dispatchers.IO) {
        val endedPatch = JSONObject().apply {
            put("status", "ended")
            put("ended_at", isoNow())
        }
        try {
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams?id=eq.$streamId")
                .patch(endedPatch.toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(req).execute().close()
        } catch (_: Exception) {}

        if (!userId.isNullOrBlank()) {
            try {
                val req2 = Request.Builder()
                    .url("${SupabaseClient.SUPABASE_URL}/rest/v1/live_streams?user_id=eq.$userId&status=eq.live")
                    .patch(endedPatch.toString().toRequestBody(jsonMedia))
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer ${bearerToken()}")
                    .header("Prefer", "return=minimal")
                    .build()
                http.newCall(req2).execute().close()
            } catch (_: Exception) {}
        }

        try {
            val sPatch = JSONObject().put("is_live", false)
            val req3 = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/streams?id=eq.$streamId")
                .patch(sPatch.toString().toRequestBody(jsonMedia))
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer ${bearerToken()}")
                .header("Prefer", "return=minimal")
                .build()
            http.newCall(req3).execute().close()
        } catch (_: Exception) {}
    }

    suspend fun fetchActiveStreams(excludeStreamId: String? = null): List<LiveStreamRecord> =
        withContext(Dispatchers.IO) {
            val list = mutableListOf<LiveStreamRecord>()
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                    "?select=*,profiles(username,display_name,avatar_url)&is_live=eq.true&order=created_at.desc&limit=25"
                val req = Request.Builder()
                    .url(url)
                    .header("apikey", SupabaseClient.ANON_KEY)
                    .header("Authorization", "Bearer ${bearerToken()}")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string().orEmpty().ifBlank { "[]" })
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val id = o.optString("id")
                            if (id.isBlank() || id == excludeStreamId) continue
                            val prof = o.optJSONObject("profiles")
                            list.add(
                                LiveStreamRecord(
                                    id = id,
                                    userId = o.optString("user_id"),
                                    title = o.optString("title").ifBlank { "Live Broadcast" },
                                    streamKey = o.optString("stream_key", id),
                                    roomType = LiveMode.fromWire(o.optString("room_type")),
                                    hostDisplayName = prof?.optString("display_name")?.ifBlank { null }
                                        ?: prof?.optString("username")?.ifBlank { null }
                                        ?: "Creator",
                                    hostUsername = prof?.optString("username").orEmpty(),
                                    hostAvatarUrl = prof?.optString("avatar_url")?.takeIf { it.isNotBlank() && it != "null" },
                                    thumbnailUrl = o.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" },
                                    welcomeMessage = o.optString("welcome_message").takeIf { it.isNotBlank() && it != "null" },
                                    viewerCount = maxOf(1, o.optInt("viewer_count", 1)),
                                    likesCount = o.optInt("likes_count", 0),
                                    togetherSlots = o.optInt("together_slots", 4).coerceIn(3, 10)
                                )
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchActiveStreams notice: ${e.message}")
            }
            list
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
        onPresenceCount: (count: Int) -> Unit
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
            onPresenceCount = onPresenceCount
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
        private val onPresenceCount: (count: Int) -> Unit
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
                    joinTopic(globalTopic, withPresence = false)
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
                                if (topic == streamTopic && payload.optString("status") == "ok") {
                                    trackPresence()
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
