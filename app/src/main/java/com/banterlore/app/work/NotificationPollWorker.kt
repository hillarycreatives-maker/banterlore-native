package com.banterlore.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.SupabaseClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Lightweight periodic WorkManager worker (zero Foreground Service) that checks for
 * unread direct messages and user notifications even if the app is backgrounded or closed.
 */
class NotificationPollWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    override suspend fun doWork(): Result {
        SupabaseClient.init(applicationContext)
        val userId = SupabaseClient.currentUserId
        val token = SupabaseClient.currentUserToken
        if (userId.isNullOrBlank() || token.isNullOrBlank()) {
            return Result.success()
        }

        try {
            syncPersonalSocialAlerts(token)
            pollUnreadDirectMessages(userId, token)
            pollUnreadUserNotifications(userId, token)
        } catch (e: Exception) {
            Log.w(TAG, "Notification poll notice: ${e.message}")
        }
        return Result.success()
    }

    private fun syncPersonalSocialAlerts(token: String) {
        try {
            val payload = JSONObject().put("p_watched_post_ids", JSONArray()).toString()
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/sync_personal_social_alerts")
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    private fun pollUnreadDirectMessages(userId: String, token: String) {
        val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/direct_messages" +
            "?receiver_id=eq.$userId&is_read=eq.false&order=created_at.desc&limit=5&select=id,sender_id,message,media_type"
        val req = Request.Builder()
            .url(url)
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $token")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return
            val arr = JSONArray(resp.body?.string() ?: "[]")
            for (i in 0 until arr.length()) {
                val msg = arr.optJSONObject(i) ?: continue
                val msgId = msg.optString("id", "")
                val senderId = msg.optString("sender_id", "")
                if (msgId.isBlank() || senderId.isBlank() || senderId == userId) continue

                val dedupKey = "dm_$msgId"
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val activePartner = NotificationHelper.getActiveChatPartner(applicationContext)
                if (!activePartner.isNullOrBlank() && activePartner == senderId) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }

                val senderInfo = fetchSenderProfile(senderId, token)
                val senderName = senderInfo.first ?: "New Message"
                val avatarUrl = senderInfo.second
                val rawContent = msg.optString("message", "").trim()
                val mediaType = msg.optString("media_type", "")
                val preview = when {
                    rawContent.isNotEmpty() -> rawContent
                    mediaType == "voice_note" -> "Sent you a voice note"
                    mediaType == "audio" -> "Sent you a voice note"
                    mediaType == "image" -> "Sent you a photo"
                    mediaType == "video" -> "Sent you a video"
                    mediaType == "sticker" -> "Sent you a sticker"
                    mediaType.isNotEmpty() -> "Sent you an attachment"
                    else -> "Sent you a message"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                val notifId = Math.abs(dedupKey.hashCode())
                NotificationHelper.showNotification(
                    applicationContext,
                    senderName,
                    preview,
                    notifId,
                    "/messages/$senderId",
                    "message",
                    avatarUrl
                )
            }
        }
    }

    private fun pollUnreadUserNotifications(userId: String, token: String) {
        val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notifications" +
            "?user_id=eq.$userId&is_read=eq.false&order=created_at.desc&limit=5" +
            "&select=id,personalized_message,notifications(id,title,message,action_url)"
        val req = Request.Builder()
            .url(url)
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $token")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return
            val arr = JSONArray(resp.body?.string() ?: "[]")
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val rowId = row.optString("id", "")
                if (rowId.isBlank()) continue
                val dedupKey = "notif_$rowId"
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val notifObj = row.optJSONObject("notifications")
                val title = notifObj?.optString("title", "BanterLore")?.ifBlank { "BanterLore" } ?: "BanterLore"
                val message = row.optString("personalized_message", "").ifBlank {
                    notifObj?.optString("message", "You have a new update.") ?: "You have a new update."
                }
                val actionUrl = notifObj?.optString("action_url", "/notifications")?.ifBlank { "/notifications" }
                    ?: "/notifications"

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                val notifId = Math.abs(dedupKey.hashCode())
                NotificationHelper.showNotification(
                    applicationContext,
                    title,
                    message,
                    notifId,
                    actionUrl,
                    if (actionUrl.startsWith("/messages")) "message" else "social",
                    null
                )
            }
        }
    }

    private fun fetchSenderProfile(senderId: String, token: String): Pair<String?, String?> {
        return try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?or=(user_id.eq.$senderId,id.eq.$senderId)&select=display_name,username,avatar_url&limit=1"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Pair(null, null)
                val arr = JSONArray(resp.body?.string() ?: "[]")
                if (arr.length() == 0) return Pair(null, null)
                val obj = arr.getJSONObject(0)
                val name = obj.optString("display_name", "").ifBlank {
                    obj.optString("username", "").ifBlank { null }
                }
                val avatar = obj.optString("avatar_url", "").ifBlank { null }
                Pair(name, avatar)
            }
        } catch (_: Exception) {
            Pair(null, null)
        }
    }

    companion object {
        private const val TAG = "NotificationPollWorker"
    }
}
