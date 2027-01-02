package com.banterlore.app.work

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.NotificationHelper
import com.banterlore.app.notifications.NotificationCategory
import com.banterlore.app.notifications.NotificationMuteItem
import com.banterlore.app.notifications.NotificationsSyncHelpers
import com.banterlore.app.recommendations.ContactRecommendationManager
import com.banterlore.app.upload.SupabaseClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Lightweight periodic WorkManager worker (zero Foreground Service) that checks for:
 *  - Unread Direct Messages (grouped per sender in NotificationHelper)
 *  - Unread user_notifications (excluding legacy "Time for a Laugh")
 *  - Unseen posts from friends / followed accounts
 *  - Active livestreams from friends, contacts, or interacted creators
 *  - Unseen trending posts & trending topics (tapping a topic immediately opens & runs Search)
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
        val userId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: NotificationHelper.getCurrentAccountId(applicationContext)?.takeIf { it.isNotBlank() }
            ?: return Result.success()

        var token = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() }
        if (token == null) {
            token = SupabaseClient.refreshAccessToken(applicationContext)
        }
        if (token.isNullOrBlank()) {
            return Result.success()
        }

        if (NotificationHelper.getCurrentAccountId(applicationContext).isNullOrBlank()) {
            NotificationHelper.setCurrentAccountInfo(
                applicationContext,
                userId,
                "",
                SupabaseClient.currentUserHandle ?: ""
            )
        }
        if (!isCurrentPollingAccount(userId)) return Result.success()

        try {
            val activeToken = ensureValidToken(token) ?: return Result.success()
            if (!isCurrentPollingAccount(userId)) return Result.success()
            val myIds = resolveAccountIds(userId, activeToken)
            if (!isCurrentPollingAccount(userId)) return Result.success()
            syncPersonalSocialAlerts(activeToken)
            pollUnreadDirectMessages(userId, myIds, activeToken)
            if (!isCurrentPollingAccount(userId)) return Result.success()
            pollUnreadUserNotifications(userId, myIds, activeToken)
            pollRecentPostEngagement(userId, myIds, activeToken)

            val followedIds = fetchFollowedCreatorIds(myIds, activeToken)
            val interactedIds = fetchRecentlyInteractedCreatorIds(myIds, activeToken)
            val contactIds = ContactRecommendationManager.getMatchedContactIds(applicationContext, userId)
            val socialCircleIds = (followedIds + interactedIds + contactIds).filter { !myIds.contains(it) }.toSet()

            if (!isCurrentPollingAccount(userId)) return Result.success()
            pollFriendUnseenPosts(userId, myIds, followedIds, activeToken)
            if (!isCurrentPollingAccount(userId)) return Result.success()
            pollLiveStreamsFromCircle(userId, myIds, socialCircleIds, activeToken)
            if (!isCurrentPollingAccount(userId)) return Result.success()
            pollTrendingUnseenPost(userId, myIds, activeToken)
            if (!isCurrentPollingAccount(userId)) return Result.success()
            pollTrendingTopic(userId, activeToken)
        } catch (e: Exception) {
            Log.w(TAG, "Notification poll notice: ${e.message}")
        }
        return Result.success()
    }

    // A fresh install starts a new push-delivery window. Server-side notification history remains intact.
    private fun notificationInstallCutoffIso(): String {
        val prefs = applicationContext.getSharedPreferences("banterlore_notification_delivery", Context.MODE_PRIVATE)
        var cutoff = prefs.getLong("install_cutoff_ms", 0L)
        if (cutoff <= 0L) {
            cutoff = System.currentTimeMillis()
            prefs.edit().putLong("install_cutoff_ms", cutoff).apply()
        }
        return java.time.Instant.ofEpochMilli(cutoff).toString()
    }

    private fun isJwtExpiringSoon(jwt: String): Boolean {
        return try {
            val parts = jwt.split(".")
            if (parts.size != 3) return true
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val claims = JSONObject(String(decoded, Charsets.UTF_8))
            val expSec = claims.optLong("exp", 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            expSec <= nowSec + 120L
        } catch (_: Exception) {
            true
        }
    }

    private suspend fun ensureValidToken(initialToken: String): String? {
        var candidate = initialToken
        if (isJwtExpiringSoon(candidate)) {
            candidate = SupabaseClient.refreshAccessToken(applicationContext, force = true) ?: return null
        }
        val probeUrl = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notifications?select=id&limit=1"
        val probeReq = Request.Builder()
            .url(probeUrl)
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $candidate")
            .build()
        return try {
            client.newCall(probeReq).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    val refreshed = SupabaseClient.refreshAccessToken(applicationContext, force = true)
                    refreshed?.takeIf { it.isNotBlank() && it != candidate }
                } else if (resp.isSuccessful) {
                    candidate
                } else if (shouldRetainTokenAfterProbeFailure(resp.code, !isJwtExpiringSoon(candidate))) {
                    candidate
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            candidate.takeIf { !isJwtExpiringSoon(it) }
        }
    }

    private fun isCurrentPollingAccount(userId: String): Boolean =
        isNotificationPollingAccountCurrent(
            expectedUserId = userId,
            authUserId = SupabaseClient.currentUserId,
            notificationAccountId = NotificationHelper.getCurrentAccountId(applicationContext)
        )

    private fun resolveAccountIds(userId: String, token: String): List<String> {
        val ids = linkedSetOf(userId)
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?or=(user_id.eq.$userId,id.eq.$userId)&select=id,user_id&limit=2"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ids.toList()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    row.optString("id", "").takeIf { it.isNotBlank() }?.let { ids.add(it) }
                    row.optString("user_id", "").takeIf { it.isNotBlank() }?.let { ids.add(it) }
                }
            }
        } catch (_: Exception) {}
        return ids.toList()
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

    private fun pollUnreadDirectMessages(userId: String, myIds: List<String>, token: String) {
        val idsJoined = myIds.joinToString(",")
        val combinedFilter = if (myIds.size > 1) {
            "or=(receiver_id.in.($idsJoined),recipient_id.in.($idsJoined))"
        } else {
            "or=(receiver_id.eq.$userId,recipient_id.eq.$userId)"
        }
        val fallbackFilter = if (myIds.size > 1) {
            "receiver_id=in.($idsJoined)"
        } else {
            "receiver_id=eq.$userId"
        }

        fun fetchDmArray(filter: String): JSONArray? {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/direct_messages" +
                "?$filter&is_read=eq.false&created_at=gte.${notificationInstallCutoffIso()}&order=created_at.desc&limit=15&select=id,sender_id,message,media_type,created_at"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            return client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else JSONArray(resp.body?.string() ?: "[]")
            }
        }

        val arr = fetchDmArray(combinedFilter) ?: fetchDmArray(fallbackFilter) ?: return
        if (arr.length() == 0) return

        // Do not let the closed-app fallback bypass notification mutes applied by the Edge Function.
        val mutes = fetchNotificationMutes(myIds, token) ?: return

        // Server-side truth: latest timestamp we sent a message to each partner (zero clock skew)
        val lastSentToPartner = fetchLastSentTimestampsByPartner(myIds, token)
        val nowMs = System.currentTimeMillis()
        val cleanedReadPartners = mutableSetOf<String>()

        // Process oldest -> newest so MessagingStyle stacks chronologically
        for (i in (arr.length() - 1) downTo 0) {
            val msg = arr.optJSONObject(i) ?: continue
            val msgId = msg.optString("id", "")
            val senderId = msg.optString("sender_id", "")
            if (msgId.isBlank() || senderId.isBlank() || myIds.contains(senderId)) continue

            val dedupKey = "dm_${userId}_$msgId"
            if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                NotificationHelper.wasAlreadyNotified(applicationContext, "dm_$msgId")
            ) continue

            val msgMs = parseIsoToMillis(msg.optString("created_at", ""))
            // Never push stale unread messages older than 24h
            if (msgMs > 0L && (nowMs - msgMs) > 24L * 3600L * 1000L) {
                if (!isCurrentPollingAccount(userId)) return
                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                continue
            }

            val senderProfile = fetchSenderProfileFull(senderId, token)
            val senderIds = senderProfile.allIds
            if (isMutedForActor(NotificationCategory.MESSAGE, null, null, senderIds, mutes)) {
                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                continue
            }

            val activePartner = NotificationHelper.getActiveChatPartner(applicationContext)
            if (!activePartner.isNullOrBlank() && senderIds.contains(activePartner)) {
                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                continue
            }

            // Skip if user already replied to this partner after this message (server timestamp check)
            val lastSentMs = senderIds.mapNotNull { lastSentToPartner[it] }.maxOrNull() ?: 0L
            if (msgMs > 0L && lastSentMs > 0L && msgMs <= lastSentMs) {
                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                if (cleanedReadPartners.add(senderId)) {
                    markDmThreadReadSilently(senderId, token)
                }
                continue
            }

            // Skip if user locally opened/replied to this partner after this message (15s clock-skew grace buffer)
            val localRepliedAt = senderIds.maxOfOrNull {
                NotificationHelper.getDmPartnerRepliedAt(applicationContext, it)
            } ?: 0L
            if (msgMs > 0L && localRepliedAt > 0L && (msgMs + 15_000L) < localRepliedAt) {
                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                if (cleanedReadPartners.add(senderId)) {
                    markDmThreadReadSilently(senderId, token)
                }
                continue
            }

            val senderName = senderProfile.name ?: "New Message"
            val avatarUrl = senderProfile.avatar
            val rawContent = msg.optString("message", "").trim()
            val mediaType = msg.optString("media_type", "")
            val preview = when {
                rawContent.isNotEmpty() -> rawContent
                mediaType == "voice_note" || mediaType == "audio" -> "Sent you a voice note"
                mediaType == "image" -> "Sent you a photo"
                mediaType == "video" -> "Sent you a video"
                mediaType == "sticker" -> "Sent you a sticker"
                mediaType.isNotEmpty() -> "Sent you an attachment"
                else -> "Sent you a message"
            }

            NotificationHelper.markAsNotified(applicationContext, dedupKey)
            val notifId = abs(("dm_partner_$senderId").hashCode())
            if (!isCurrentPollingAccount(userId)) return

            NotificationHelper.showNotification(
                applicationContext,
                senderName,
                preview,
                notifId,
                "/messages/$senderId",
                "message",
                avatarUrl,
                null,
                userId,
                null,
                null,
                null,
                null,
                senderId,
                null,
                "dm_$msgId"
            )
        }
    }

    private fun fetchLastSentTimestampsByPartner(myIds: List<String>, token: String): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        try {
            val senderFilter = if (myIds.size > 1) "sender_id=in.(${myIds.joinToString(",")})" else "sender_id=eq.${myIds.first()}"
            fun querySent(selectCols: String): JSONArray? {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/direct_messages" +
                    "?$senderFilter&order=created_at.desc&limit=60&select=$selectCols"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                return client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else JSONArray(resp.body?.string() ?: "[]")
                }
            }
            val arr = querySent("receiver_id,recipient_id,created_at") ?: querySent("receiver_id,created_at") ?: return result
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val ts = parseIsoToMillis(row.optString("created_at", ""))
                if (ts <= 0L) continue
                val r1 = row.optString("receiver_id", "").trim()
                val r2 = row.optString("recipient_id", "").trim()
                if (r1.isNotEmpty() && ts > (result[r1] ?: 0L)) result[r1] = ts
                if (r2.isNotEmpty() && ts > (result[r2] ?: 0L)) result[r2] = ts
            }
        } catch (_: Exception) {}
        return result
    }

    private fun markDmThreadReadSilently(partnerId: String, token: String) {
        try {
            val body = JSONObject().put("p_partner_id", partnerId).toString()
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/mark_dm_thread_read")
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    private fun fetchNotificationMutes(myIds: List<String>, token: String): List<NotificationMuteItem>? {
        if (myIds.isEmpty()) return emptyList()
        return try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notification_mutes" +
                "?user_id=in.(" + myIds.joinToString(",") + ")&select=mute_type,target_id,reason,created_at&limit=200"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "fetchNotificationMutes HTTP ${resp.code}; suppressing fallback pushes")
                    return null
                }
                val arr = JSONArray(resp.body?.string() ?: "[]")
                (0 until arr.length()).mapNotNull { index ->
                    val row = arr.optJSONObject(index) ?: return@mapNotNull null
                    val muteType = row.optString("mute_type", "").trim()
                    val targetId = row.optString("target_id", "").trim()
                    if (muteType.isBlank() || targetId.isBlank()) return@mapNotNull null
                    NotificationMuteItem(
                        muteType = muteType,
                        targetId = targetId,
                        reason = row.optString("reason", "").ifBlank { "$muteType: $targetId" },
                        createdAt = row.optString("created_at", "")
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchNotificationMutes failed; suppressing fallback pushes: ${e.message}")
            null
        }
    }

    private fun isMutedForActor(
        category: NotificationCategory,
        postId: String?,
        commentId: String?,
        actorIds: Collection<String>,
        mutes: List<NotificationMuteItem>
    ): Boolean {
        if (NotificationsSyncHelpers.isMutedByRules(category, postId, commentId, emptyList(), mutes)) return true
        return actorIds.any { actorId ->
            NotificationsSyncHelpers.isMutedByRules(category, postId, commentId, listOf(actorId), mutes)
        }
    }

    private fun pollUnreadUserNotifications(userId: String, myIds: List<String>, token: String) {
        val mutes = fetchNotificationMutes(myIds, token) ?: return
        val idFilter = if (myIds.size > 1) {
            "user_id=in.(${myIds.joinToString(",")})"
        } else {
            "user_id=eq.$userId"
        }
        fun fetchRows(selectClause: String): JSONArray? {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notifications" +
                "?$idFilter&is_read=eq.false&created_at=gte.${notificationInstallCutoffIso()}&order=created_at.desc&limit=10&select=$selectClause"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            return client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) JSONArray(resp.body?.string() ?: "[]")
                else {
                    Log.w(TAG, "pollUnreadUserNotifications HTTP ${resp.code} ($selectClause)")
                    null
                }
            }
        }

        val arr = fetchRows("id,push_dispatched_at,notification_id,personalized_message,push_notification_outbox(status),notifications(id,title,message,action_url,type,event_type,event_id,sender_id)")
            ?: fetchRows("id,push_dispatched_at,notification_id,personalized_message,push_notification_outbox(status),notifications(id,title,message,action_url,sender_id)")
            ?: return
        run {
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val rowId = row.optString("id", "")
                if (rowId.isBlank()) continue
                val dedupKey = "notif_${userId}_$rowId"
                val serverIdEarly = row.optString("notification_id", "")
                    .ifBlank { row.optJSONObject("notifications")?.optString("id", "").orEmpty() }
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, "notif_$rowId") ||
                    (serverIdEarly.isNotBlank() &&
                        NotificationHelper.wasAlreadyNotified(applicationContext, "notif_$serverIdEarly"))
                ) continue
                val pushOutbox = row.optJSONObject("push_notification_outbox")
                val outboxStatus = pushOutbox?.optString("status").orEmpty().ifBlank {
                    row.optJSONArray("push_notification_outbox")?.optJSONObject(0)?.optString("status").orEmpty()
                }
                val sharedPushKey = "notif_$rowId"
                val pushAlreadyHandled = row.optString("push_dispatched_at").isNotBlank() ||
                    outboxStatus in setOf("sent", "skipped_already_sent", "skipped_actor_cap")
                if (pushAlreadyHandled) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    NotificationHelper.markAsNotified(applicationContext, sharedPushKey)
                    continue
                }
                if (outboxStatus in setOf("pending", "processing")) continue

                val notifObj = row.optJSONObject("notifications")
                val serverNotificationId = row.optString("notification_id", "").ifBlank { notifObj?.optString("id", "").orEmpty() }
                val title = notifObj?.optString("title", "BanterLore")?.ifBlank { "BanterLore" } ?: "BanterLore"
                val message = row.optString("personalized_message", "").ifBlank {
                    notifObj?.optString("message", "You have a new update.") ?: "You have a new update."
                }
                val notifType = notifObj?.let { obj ->
                    obj.optString("event_type", "").ifBlank { obj.optString("type", "") }
                }.orEmpty()
                var actionUrl = notifObj?.optString("action_url", "/notifications")?.ifBlank { "/notifications" }
                    ?: "/notifications"

                if (NotificationHelper.isRemovedLaughNotification(notifType, "$title $message")) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    NotificationHelper.markAsNotified(applicationContext, "notif_$rowId")
                    continue
                }

                val category = NotificationCategory.fromMeta(notifType, title, message, actionUrl)
                val actorId = notifObj?.optString("sender_id", "")?.takeIf { it.isNotBlank() }
                    ?: NotificationsSyncHelpers.extractActorIdFromUrl(actionUrl)
                val postId = NotificationsSyncHelpers.extractPostIdFromUrl(actionUrl)
                val commentId = NotificationsSyncHelpers.extractCommentIdFromUrl(actionUrl)
                val actorProfile = actorId?.let { fetchSenderProfileFull(it, token) }
                val actorIds = actorProfile?.allIds.orEmpty()
                val muted = isMutedForActor(category, postId, commentId, actorIds.ifEmpty { listOfNotNull(actorId) }, mutes)
                if (muted) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    NotificationHelper.markAsNotified(applicationContext, "notif_$rowId")
                    continue
                }

                val metaLower = "$notifType $title $message".lowercase(Locale.ROOT)
                if ((actionUrl.startsWith("/post/") || actionUrl.startsWith("/song/")) &&
                    (metaLower.contains("comment") || metaLower.contains("replied") || actionUrl.contains("comment=")) &&
                    !actionUrl.contains("openComments=")
                ) {
                    actionUrl += (if (actionUrl.contains("?")) "&" else "?") + "openComments=1"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                NotificationHelper.markAsNotified(applicationContext, "notif_$rowId")
                if (serverNotificationId.isNotBlank()) {
                    NotificationHelper.markAsNotified(applicationContext, "notif_$serverNotificationId")
                }
                val notifId = abs(dedupKey.hashCode())
                val subjectThumbnail = postId?.let { fetchSubjectThumbnail(it, actionUrl, token) }
                val resolvedType = when {
                    notifType.isNotBlank() -> notifType
                    actionUrl.startsWith("/messages") -> "message"
                    else -> "social"
                }
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    title,
                    message,
                    notifId,
                    actionUrl,
                    resolvedType,
                    actorProfile?.avatar,
                    subjectThumbnail,
                    userId,
                    null,
                    null,
                    null,
                    serverNotificationId.ifBlank { null },
                    actorId,
                    null,
                    if (serverNotificationId.isNotBlank()) "notif_$serverNotificationId" else "unotif_$rowId"
                )
            }
        }
    }

    /**
     * Fallback for closed-app comment pushes: checks recent comments (last 2 hours) on the user's latest posts
     * so comment notifications (with inline Reply button) always arrive even if an edge push was missed.
     */
    private fun pollRecentPostEngagement(userId: String, myIds: List<String>, token: String) {
        val mutes = fetchNotificationMutes(myIds, token) ?: return
        try {
            val authorFilter = if (myIds.size > 1) "user_id=in.(${myIds.joinToString(",")})" else "user_id=eq.${myIds.first()}"
            val postsUrl = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?$authorFilter&order=created_at.desc&limit=10&select=id"
            val postsReq = Request.Builder()
                .url(postsUrl)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val postIds = client.newCall(postsReq).execute().use { resp ->
                if (!resp.isSuccessful) return
                val arr = JSONArray(resp.body?.string() ?: "[]")
                (0 until arr.length()).mapNotNull {
                    arr.optJSONObject(it)?.optString("id", "")?.trim()?.takeIf { id -> id.isNotEmpty() }
                }
            }
            val songsUrl = "${SupabaseClient.SUPABASE_URL}/rest/v1/posted_songs" +
                "?user_id=in.(" + myIds.joinToString(",") + ")&is_active=eq.true&select=id&limit=10"
            val songReq = Request.Builder()
                .url(songsUrl)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val songIds = client.newCall(songReq).execute().use { resp ->
                if (!resp.isSuccessful) emptyList()
                else {
                    val arr = JSONArray(resp.body?.string() ?: "[]")
                    (0 until arr.length()).mapNotNull {
                        arr.optJSONObject(it)?.optString("id", "")?.trim()?.takeIf { id -> id.isNotEmpty() }
                    }
                }
            }
            val contentIds = (postIds + songIds).distinct()
            if (contentIds.isEmpty()) return

            val sinceIso = isoHoursAgo(2)
            val idsParam = contentIds.joinToString(",")
            fun queryComments(col: String): JSONArray? {
                val selectedColumns = if (col == "song_id") "id,song_id,user_id,content,created_at"
                    else "id,$col,song_id,user_id,content,created_at"
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/comments" +
                    "?$col=in.($idsParam)&created_at=gte.$sinceIso&order=created_at.desc&limit=10&select=$selectedColumns"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                return client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else JSONArray(resp.body?.string() ?: "[]")
                }
            }

            val commentsById = linkedMapOf<String, JSONObject>()
            listOf("media_id", "post_id", "song_id").forEach { column ->
                val rows = queryComments(column) ?: return@forEach
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val id = row.optString("id", "").trim()
                    if (id.isNotEmpty() && !commentsById.containsKey(id)) commentsById[id] = row
                }
            }
            if (commentsById.isEmpty()) return
            for (row in commentsById.values) {
                val cmtId = row.optString("id", "").trim()
                val songId = row.optString("song_id", "").trim()
                val postId = row.optString("media_id", "").ifBlank { row.optString("post_id", "") }.ifBlank { songId }.trim()
                val actorId = row.optString("user_id", "").trim()
                val content = row.optString("content", "").trim()
                if (cmtId.isEmpty() || postId.isEmpty() || actorId.isEmpty() || myIds.contains(actorId)) continue

                val dedupKey = "cmt_eng_${userId}_$cmtId"
                val actorProfile = fetchSenderProfileFull(actorId, token)
                if (isMutedForActor(NotificationCategory.COMMENT, postId, cmtId, actorProfile.allIds, mutes)) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, "notif_$cmtId") ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, "cmt_$cmtId")
                ) continue

                val displayName = actorProfile.name ?: "Someone"
                val avatar = actorProfile.avatar
                val preview = if (content.isNotEmpty()) {
                    "\"" + (if (content.length > 110) content.take(107) + "..." else content) + "\""
                } else {
                    "Commented on your post"
                }
                val route = "/${if (songId.isNotBlank()) "song" else "post"}/$postId?actor=${Uri.encode(actorId)}&comment=${Uri.encode(cmtId)}&openComments=1"

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    "$displayName commented on your post",
                    preview,
                    abs(dedupKey.hashCode()),
                    route,
                    "comment",
                    avatar,
                    fetchSubjectThumbnail(postId, route, token),
                    userId,
                    null,
                    null,
                    null,
                    null,
                    actorId,
                    null,
                    "cmt_$cmtId"
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollRecentPostEngagement notice: ${e.message}")
        }
    }

    private fun fetchFollowedCreatorIds(myIds: List<String>, token: String): Set<String> {
        val result = linkedSetOf<String>()
        try {
            val filter = if (myIds.size > 1) "follower_id=in.(${myIds.joinToString(",")})" else "follower_id=eq.${myIds.first()}"
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/follows?$filter&select=following_id&limit=80"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return result
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val fid = arr.optJSONObject(i)?.optString("following_id", "")?.trim().orEmpty()
                    if (fid.isNotEmpty() && !myIds.contains(fid)) result.add(fid)
                }
            }
        } catch (_: Exception) {}
        return expandProfileIds(result, token)
    }

    private fun fetchRecentlyInteractedCreatorIds(myIds: List<String>, token: String): Set<String> {
        val postIds = linkedSetOf<String>()
        val creatorIds = linkedSetOf<String>()
        val filter = if (myIds.size > 1) "user_id=in.(${myIds.joinToString(",")})" else "user_id=eq.${myIds.first()}"
        // Collect posts the user recently reacted to or commented on
        listOf("post_reactions", "comments").forEach { table ->
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/$table?$filter&order=created_at.desc&limit=20&select=post_id"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val arr = JSONArray(resp.body?.string() ?: "[]")
                    for (i in 0 until arr.length()) {
                        val pid = arr.optJSONObject(i)?.optString("post_id", "")?.trim().orEmpty()
                        if (pid.isNotEmpty()) postIds.add(pid)
                    }
                }
            } catch (_: Exception) {}
        }
        if (postIds.isNotEmpty()) {
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                    "?id=in.(${postIds.take(30).joinToString(",")})&select=user_id"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        for (i in 0 until arr.length()) {
                            val uid = arr.optJSONObject(i)?.optString("user_id", "")?.trim().orEmpty()
                            if (uid.isNotEmpty() && !myIds.contains(uid)) creatorIds.add(uid)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return expandProfileIds(creatorIds, token)
    }

    /** Maps auth user_ids and profile.ids together so streams/posts match regardless of which UUID column is stored. */
    private fun expandProfileIds(rawIds: Set<String>, token: String): Set<String> {
        if (rawIds.isEmpty()) return emptySet()
        val expanded = linkedSetOf<String>()
        expanded.addAll(rawIds)
        try {
            val joined = rawIds.take(60).joinToString(",")
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?or=(user_id.in.($joined),id.in.($joined))&select=id,user_id&limit=100"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return expanded
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    row.optString("id", "").takeIf { it.isNotBlank() }?.let { expanded.add(it) }
                    row.optString("user_id", "").takeIf { it.isNotBlank() }?.let { expanded.add(it) }
                }
            }
        } catch (_: Exception) {}
        return expanded
    }

    private fun pollFriendUnseenPosts(
        userId: String,
        myIds: List<String>,
        followedIds: Set<String>,
        token: String
    ) {
        if (followedIds.isEmpty()) return
        val mutes = fetchNotificationMutes(myIds, token) ?: return
        try {
            val sinceIso = maxOf(isoHoursAgo(24), notificationInstallCutoffIso())
            val idsParam = followedIds.take(60).joinToString(",")
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?user_id=in.($idsParam)&created_at=gte.$sinceIso" +
                "&order=created_at.desc&limit=10&select=id,user_id,caption,title,created_at,media_url,media_urls"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val arr = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                JSONArray(resp.body?.string() ?: "[]")
            }
            if (arr.length() == 0) return

            val postIds = (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it)?.optString("id", "")?.takeIf { id -> id.isNotBlank() } }
            val seenIds = fetchSeenPostIds(myIds, postIds, token)

            var sent = 0
            for (i in 0 until arr.length()) {
                val post = arr.optJSONObject(i) ?: continue
                val postId = post.optString("id", "").trim()
                val authorId = post.optString("user_id", "").trim()
                if (postId.isEmpty() || authorId.isEmpty() || myIds.contains(authorId)) continue
                if (seenIds.contains(postId)) continue

                val dedupKey = "friend_post_${userId}_$postId"
                val contactDedup = "contact_post_${userId}_$postId"
                val authorProfile = fetchSenderProfileFull(authorId, token)
                if (isMutedForActor(NotificationCategory.FRIEND, postId, null, authorProfile.allIds, mutes)) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, contactDedup) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, "friend_post_$postId")
                ) continue

                val displayName = authorProfile.name ?: "Your friend"
                val avatar = authorProfile.avatar
                val caption = post.optString("caption", "").ifBlank { post.optString("title", "") }.trim()
                val preview = if (caption.isNotEmpty()) {
                    if (caption.length > 90) caption.take(87) + "..." else caption
                } else {
                    "Check out this new post from $displayName"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    "New post from $displayName",
                    preview,
                    abs(dedupKey.hashCode()),
                    "/post/$postId?actor=${Uri.encode(authorId)}",
                    "friend_post",
                    avatar,
                    firstMediaUrl(post.optString("media_url", ""), post.optString("media_urls", "")),
                    userId,
                    null,
                    null,
                    null,
                    null,
                    authorId,
                    null,
                    "friend_post_$postId"
                )
                sent++
                if (sent >= 2) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollFriendUnseenPosts notice: ${e.message}")
        }
    }

    private fun parseIsoEpochMs(raw: String?): Long {
        if (raw.isNullOrBlank() || raw == "null") return 0L
        return try {
            java.time.Instant.parse(raw).toEpochMilli()
        } catch (_: Exception) {
            try {
                java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            } catch (_: Exception) {
                0L
            }
        }
    }

    private fun pollLiveStreamsFromCircle(
        userId: String,
        myIds: List<String>,
        socialCircleIds: Set<String>,
        token: String
    ) {
        if (socialCircleIds.isEmpty()) return
        val mutes = fetchNotificationMutes(myIds, token) ?: return
        val maxHeartbeatAgeMs = 3L * 60L * 1000L
        val nowMs = System.currentTimeMillis()
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                "?is_live=eq.true&order=updated_at.desc&limit=20&select=id,user_id,title,thumbnail_url,updated_at,created_at"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val arr = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                JSONArray(resp.body?.string() ?: "[]")
            }
            for (i in 0 until arr.length()) {
                val stream = arr.optJSONObject(i) ?: continue
                val streamId = stream.optString("id", "").trim()
                val hostId = stream.optString("user_id", "").trim()
                if (streamId.isEmpty() || hostId.isEmpty() || myIds.contains(hostId)) continue
                if (!socialCircleIds.contains(hostId)) continue

                // Skip ghost/abandoned streams whose heartbeat stopped >3 minutes ago
                val updatedMs = parseIsoEpochMs(stream.optString("updated_at", ""))
                val createdMs = parseIsoEpochMs(stream.optString("created_at", ""))
                val freshnessMs = if (updatedMs > 0L) updatedMs else createdMs
                if (freshnessMs <= 0L || (nowMs - freshnessMs) > maxHeartbeatAgeMs) continue

                val dedupKey = "live_circle_${userId}_$streamId"
                val hostProfile = fetchSenderProfileFull(hostId, token)
                if (isMutedForActor(NotificationCategory.LIVE, null, null, hostProfile.allIds, mutes)) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val hostName = hostProfile.name ?: "A creator you follow"
                val avatar = hostProfile.avatar
                val streamTitle = stream.optString("title", "").trim().ifBlank { "Live now on BanterLore" }
                val thumb = stream.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" } ?: avatar

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    "$hostName is LIVE now",
                    "$streamTitle • Tap to watch",
                    abs(dedupKey.hashCode()),
                    "/live?stream=$streamId&from=push",
                    "live",
                    thumb,
                    userId,
                    null,
                    null,
                    null
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollLiveStreamsFromCircle notice: ${e.message}")
        }
    }

    private fun canSendRecommendation(userId: String, now: Long): Boolean {
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val latest = prefs.getLong("recommendation_latest_$userId", 0L)
        val previous = prefs.getLong("recommendation_previous_$userId", 0L)
        val windowStart = now - RECOMMENDATION_WINDOW_MS
        val sentInWindow = listOf(latest, previous).count { it >= windowStart && it <= now }
        if (sentInWindow >= MAX_RECOMMENDATIONS_PER_DAY) return false
        return latest == 0L || now - latest >= RECOMMENDATION_MIN_SPACING_MS
    }

    private fun markRecommendationSent(userId: String, now: Long) {
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val latest = prefs.getLong("recommendation_latest_$userId", 0L)
        prefs.edit()
            .putLong("recommendation_previous_$userId", latest)
            .putLong("recommendation_latest_$userId", now)
            .apply()
    }

    private fun pollTrendingUnseenPost(userId: String, myIds: List<String>, token: String) {
        val mutes = fetchNotificationMutes(myIds, token) ?: return
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val cooldownKey = "last_trend_post_$userId"
        val now = System.currentTimeMillis()
        if (!canSendRecommendation(userId, now)) return
        if (now - prefs.getLong(cooldownKey, 0L) < TRENDING_POST_COOLDOWN_MS) return

        try {
            val sinceIso = isoHoursAgo(48)
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?created_at=gte.$sinceIso&order=views_count.desc&limit=100" +
                "&select=id,user_id,caption,title,views_count"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val arr = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                JSONArray(resp.body?.string() ?: "[]")
            }
            if (arr.length() == 0) return

            val postIds = (0 until arr.length())
                .mapNotNull { arr.optJSONObject(it)?.optString("id", "")?.takeIf { id -> id.isNotBlank() } }
            val seenIds = fetchSeenPostIds(myIds, postIds, token)

            for (i in 0 until arr.length()) {
                val post = arr.optJSONObject(i) ?: continue
                val postId = post.optString("id", "").trim()
                val authorId = post.optString("user_id", "").trim()
                val views = post.optInt("views_count", 0)
                if (postId.isEmpty() || myIds.contains(authorId) || seenIds.contains(postId)) continue
                if (views < 5 && i > 0) continue

                val dedupKey = "trend_post_${userId}_$postId"
                val authorProfile = if (authorId.isNotEmpty()) fetchSenderProfileFull(authorId, token) else SenderProfile(null, null, emptySet())
                if (isMutedForActor(NotificationCategory.TREND, postId, null, authorProfile.allIds, mutes)) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val name = authorProfile.name
                val avatar = authorProfile.avatar
                val caption = post.optString("caption", "").ifBlank { post.optString("title", "") }.trim()
                val preview = when {
                    caption.isNotEmpty() && !name.isNullOrBlank() -> "$name: ${caption.take(80)}"
                    caption.isNotEmpty() -> caption.take(90)
                    !name.isNullOrBlank() -> "Check out this trending post by $name"
                    else -> "Check out what is trending on BanterLore right now"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                prefs.edit().putLong(cooldownKey, now).apply()
                markRecommendationSent(userId, now)
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    "Trending on BanterLore",
                    preview,
                    abs(dedupKey.hashCode()),
                    "/post/$postId",
                    "trend_alert",
                    avatar,
                    userId,
                    null,
                    null,
                    null
                )
                break
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollTrendingUnseenPost notice: ${e.message}")
        }
    }

    private fun pollTrendingTopic(userId: String, token: String) {
        val mutes = fetchNotificationMutes(listOf(userId), token) ?: return
        if (NotificationsSyncHelpers.isMutedByRules(NotificationCategory.TREND, null, null, emptyList(), mutes)) return
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val cooldownKey = "last_trend_topic_$userId"
        val now = System.currentTimeMillis()
        if (!canSendRecommendation(userId, now)) return
        if (now - prefs.getLong(cooldownKey, 0L) < TRENDING_TOPIC_COOLDOWN_MS) return

        try {
            val candidates = linkedSetOf<String>()
            // 1. Check trending_searches table if present
            try {
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/trending_searches?select=*&limit=8"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        for (i in 0 until arr.length()) {
                            val row = arr.optJSONObject(i) ?: continue
                            val term = row.optString("query", "")
                                .ifBlank { row.optString("term", "") }
                                .ifBlank { row.optString("topic", "") }
                                .ifBlank { row.optString("keyword", "") }
                                .trim()
                            if (term.length >= 2) candidates.add(term)
                        }
                    }
                }
            } catch (_: Exception) {}

            // 2. Fallback: extract top hashtag from recent trending posts
            if (candidates.isEmpty()) {
                val sinceIso = isoHoursAgo(72)
                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                    "?created_at=gte.$sinceIso&order=views_count.desc&limit=15&select=caption,title"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        val tagCounts = mutableMapOf<String, Int>()
                        val regex = Regex("#([A-Za-z0-9_]{3,28})")
                        for (i in 0 until arr.length()) {
                            val row = arr.optJSONObject(i) ?: continue
                            val text = "${row.optString("title", "")} ${row.optString("caption", "")}"
                            regex.findAll(text).forEach { m ->
                                val tag = "#${m.groupValues[1]}"
                                tagCounts[tag] = (tagCounts[tag] ?: 0) + 1
                            }
                        }
                        tagCounts.entries.sortedByDescending { it.value }.take(5).forEach { candidates.add(it.key) }
                    }
                }
            }

            for (topic in candidates) {
                val normalized = topic.lowercase(Locale.ROOT).trim()
                val dedupKey = "trend_topic_${userId}_$normalized"
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                prefs.edit().putLong(cooldownKey, now).apply()
                markRecommendationSent(userId, now)

                val encoded = Uri.encode(topic)
                if (!isCurrentPollingAccount(userId)) return

                NotificationHelper.showNotification(
                    applicationContext,
                    "Trending topic: $topic",
                    "Tap to explore what's buzzing on BanterLore",
                    abs(dedupKey.hashCode()),
                    "/search?q=$encoded",
                    "trend_topic",
                    null,
                    userId,
                    null,
                    null,
                    null
                )
                break
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollTrendingTopic notice: ${e.message}")
        }
    }

    /** First usable image URL from a media_url / media_urls pair. */
    private fun firstMediaUrl(mediaUrl: String?, mediaUrls: String?): String? {
        mediaUrl?.trim()?.takeIf { it.startsWith("http") }?.let { return it }
        val raw = mediaUrls?.trim().orEmpty()
        if (raw.isBlank()) return null
        return Regex("https?://[^\"\\s,\\]]+").find(raw)?.value
    }

    /** Subject thumbnail for a post/song route, for the left side of the push. */
    private fun fetchSubjectThumbnail(postId: String, actionUrl: String, token: String): String? {
        val isSong = actionUrl.startsWith("/song/") || actionUrl.contains("type=song")
        val url = if (isSong) {
            "${SupabaseClient.SUPABASE_URL}/rest/v1/posted_songs?id=eq.$postId&select=image_url&limit=1"
        } else {
            "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts?id=eq.$postId&select=media_url,media_urls&limit=1"
        }
        return try {
            val req = Request.Builder().url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else {
                    val row = JSONArray(resp.body?.string() ?: "[]").optJSONObject(0)
                    if (row == null) null
                    else firstMediaUrl(
                        row.optString("media_url", "").ifBlank { row.optString("image_url", "") },
                        row.optString("media_urls", "")
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchSeenPostIds(myIds: List<String>, postIds: List<String>, token: String): Set<String> {
        if (postIds.isEmpty()) return emptySet()
        val seen = mutableSetOf<String>()
        postIds.filterTo(seen) { postId ->
            com.banterlore.app.feed.FeedRotationManager.getSeenEntry(applicationContext, "post", postId) != null
        }
        if (myIds.isEmpty()) return postIds.toSet()
        try {
            val viewerFilter = if (myIds.size > 1) "viewer_id=in.(${myIds.joinToString(",")})" else "viewer_id=eq.${myIds.first()}"
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/post_views" +
                "?$viewerFilter&post_id=in.(${postIds.joinToString(",")})&select=post_id"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return postIds.toSet()
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val pid = arr.optJSONObject(i)?.optString("post_id", "")?.trim().orEmpty()
                    if (pid.isNotEmpty()) seen.add(pid)
                }
            }
        } catch (_: Exception) {
            return postIds.toSet()
        }
        return seen
    }

    private data class SenderProfile(val name: String?, val avatar: String?, val allIds: Set<String>)

    private fun fetchSenderProfileFull(senderId: String, token: String): SenderProfile {
        val ids = linkedSetOf(senderId)
        return try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?or=(user_id.eq.$senderId,id.eq.$senderId)&select=id,user_id,display_name,username,avatar_url&limit=1"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return SenderProfile(null, null, ids)
                val arr = JSONArray(resp.body?.string() ?: "[]")
                if (arr.length() == 0) return SenderProfile(null, null, ids)
                val obj = arr.getJSONObject(0)
                obj.optString("id", "").trim().takeIf { it.isNotEmpty() }?.let { ids.add(it) }
                obj.optString("user_id", "").trim().takeIf { it.isNotEmpty() }?.let { ids.add(it) }
                val name = obj.optString("display_name", "").ifBlank {
                    obj.optString("username", "").ifBlank { null }
                }
                val avatar = obj.optString("avatar_url", "").ifBlank { null }
                SenderProfile(name, avatar, ids)
            }
        } catch (_: Exception) {
            SenderProfile(null, null, ids)
        }
    }

    private fun fetchSenderProfile(senderId: String, token: String): Pair<String?, String?> {
        val p = fetchSenderProfileFull(senderId, token)
        return Pair(p.name, p.avatar)
    }

    private fun parseIsoToMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        val clean = iso.trim()
        val formats = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        // Normalize microsecond precision (e.g. .123456+00:00 -> .123+00:00) for SimpleDateFormat
        val normalized = clean.replace(Regex("\\.(\\d{3})\\d+"), ".$1")
        for (fmt in formats) {
            try {
                val sdf = SimpleDateFormat(fmt, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val d = sdf.parse(normalized)
                if (d != null) return d.time
            } catch (_: Exception) {}
        }
        return 0L
    }

    private fun isoHoursAgo(hours: Int): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(System.currentTimeMillis() - hours * 3600L * 1000L))
    }

    companion object {
        private const val TAG = "NotificationPollWorker"
        private const val POLL_PREFS = "banterlore_poll_cooldowns"
        private const val TRENDING_POST_COOLDOWN_MS = 6L * 60L * 60L * 1000L // 6 hours
        private const val TRENDING_TOPIC_COOLDOWN_MS = 8L * 60L * 60L * 1000L // 8 hours
        private const val MAX_RECOMMENDATIONS_PER_DAY = 2
        private const val RECOMMENDATION_WINDOW_MS = 24L * 60L * 60L * 1000L
        private const val RECOMMENDATION_MIN_SPACING_MS = 6L * 60L * 60L * 1000L
    }
}


/**
 * Only a valid JWT may be retained after a non-auth probe failure. Authentication
 * failures must always trigger refresh/re-authentication instead of stale-token reuse.
 */
internal fun shouldRetainTokenAfterProbeFailure(httpCode: Int, tokenUsable: Boolean): Boolean =
    httpCode != 401 && httpCode != 403 && tokenUsable

/**
 * Prevent a background poll started for one account from surfacing notifications
 * after the user has logged out or switched to another account.
 */
internal fun isNotificationPollingAccountCurrent(
    expectedUserId: String,
    authUserId: String?,
    notificationAccountId: String?
): Boolean {
    if (expectedUserId.isBlank() || authUserId.isNullOrBlank()) return false
    return authUserId == expectedUserId &&
        (notificationAccountId.isNullOrBlank() || notificationAccountId == expectedUserId)
}
