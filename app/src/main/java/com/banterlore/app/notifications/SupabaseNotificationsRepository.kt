package com.banterlore.app.notifications

import android.content.Context
import com.banterlore.app.NotificationHelper
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class SupabaseNotificationsRepository(private val context: Context) {

    private val api = NativeSupabaseApi(context)

    fun isAuthenticated(): Boolean = api.isAuthenticated()

    suspend fun loadNotifications(): Result<List<NativeNotificationItem>> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Please sign in to view your alerts."))
        }
        val inClause = myIds.joinToString(",")
        val res = api.get(
            "user_notifications?select=id,user_id,notification_id,is_read,created_at,notifications(id,title,message,action_url)" +
                "&user_id=in.($inClause)&order=created_at.desc&limit=100"
        )
        if (!res.ok) {
            return@withContext Result.failure(IllegalStateException("Could not load notifications (${res.code})."))
        }
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val list = mutableListOf<NativeNotificationItem>()
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val nested = row.optJSONObject("notifications")
            val id = row.optString("id", "")
            val notifId = row.optString("notification_id", "").ifBlank { nested?.optString("id", "") ?: "" }
            val title = nested?.optString("title", "")?.takeIf { it.isNotBlank() && it != "null" } ?: "BanterLore"
            val msg = nested?.optString("message", "")?.takeIf { it.isNotBlank() && it != "null" } ?: ""
            val actionUrl = nested?.optString("action_url", "")?.takeIf { it.isNotBlank() && it != "null" }
            if (id.isNotBlank()) {
                list.add(
                    NativeNotificationItem(
                        id = id,
                        notificationId = notifId,
                        title = title,
                        message = msg,
                        actionUrl = actionUrl,
                        isRead = row.optBoolean("is_read", false),
                        createdAt = row.optString("created_at", "")
                    )
                )
            }
        }
        Result.success(list)
    }

    suspend fun markSingleRead(id: String) = withContext(Dispatchers.IO) {
        if (!api.isAuthenticated() || id.isBlank()) return@withContext
        api.patch("user_notifications?id=eq.$id", JSONObject().put("is_read", true), prefer = "return=minimal")
    }

    suspend fun markAllRead(): Result<Unit> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) return@withContext Result.success(Unit)
        try {
            NotificationHelper.markAllNotificationsAsRead(context)
        } catch (_: Exception) {}
        val inClause = myIds.joinToString(",")
        val res = api.patch(
            "user_notifications?user_id=in.($inClause)&is_read=eq.false",
            JSONObject().put("is_read", true),
            prefer = "return=minimal"
        )
        if (res.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not mark notifications read"))
    }

    suspend fun muteFromActionUrl(actionUrl: String?, title: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required"))
        val cleanUrl = actionUrl.orEmpty()
        val (muteType, targetId) = when {
            cleanUrl.startsWith("/user/") -> "user" to cleanUrl.removePrefix("/user/").split("?", "#")[0]
            cleanUrl.startsWith("/post/") -> "post" to cleanUrl.removePrefix("/post/").split("?", "#")[0]
            else -> "category" to title.lowercase().take(48)
        }
        if (targetId.isBlank()) return@withContext Result.failure(IllegalStateException("No target to mute"))
        val rpcRes = api.rpc(
            "mute_notification_target",
            JSONObject()
                .put("p_mute_type", muteType)
                .put("p_target_id", targetId)
                .put("p_reason", "Muted from Notifications")
        )
        if (rpcRes.ok) return@withContext Result.success(Unit)

        val upsertRes = api.post(
            "user_notification_mutes?on_conflict=user_id,mute_type,target_id",
            JSONObject()
                .put("user_id", uid)
                .put("mute_type", muteType)
                .put("target_id", targetId)
                .put("reason", "Muted from Notifications"),
            prefer = "resolution=merge-duplicates,return=minimal"
        )
        if (upsertRes.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not mute"))
    }
}
