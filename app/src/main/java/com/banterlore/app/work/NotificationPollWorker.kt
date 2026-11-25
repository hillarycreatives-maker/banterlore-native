package com.banterlore.app.work

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.NotificationHelper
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

        try {
            val activeToken = ensureValidToken(token) ?: return Result.success()
            val myIds = resolveAccountIds(userId, activeToken)
            syncPersonalSocialAlerts(activeToken)
            pollUnreadDirectMessages(userId, myIds, activeToken)
            pollUnreadUserNotifications(userId, myIds, activeToken)

            val followedIds = fetchFollowedCreatorIds(myIds, activeToken)
            val interactedIds = fetchRecentlyInteractedCreatorIds(myIds, activeToken)
            val contactIds = ContactRecommendationManager.getMatchedContactIds(applicationContext, userId)
            val socialCircleIds = (followedIds + interactedIds + contactIds).filter { !myIds.contains(it) }.toSet()

            pollFriendUnseenPosts(userId, myIds, followedIds, activeToken)
            pollLiveStreamsFromCircle(userId, myIds, socialCircleIds, activeToken)
            pollTrendingUnseenPost(userId, myIds, activeToken)
            pollTrendingTopic(userId, activeToken)
        } catch (e: Exception) {
            Log.w(TAG, "Notification poll notice: ${e.message}")
        }
        return Result.success()
    }

    private suspend fun ensureValidToken(initialToken: String): String? {
        val probeUrl = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notifications?select=id&limit=1"
        val probeReq = Request.Builder()
            .url(probeUrl)
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $initialToken")
            .build()
        return try {
            client.newCall(probeReq).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    SupabaseClient.refreshAccessToken(applicationContext) ?: initialToken
                } else {
                    initialToken
                }
            }
        } catch (_: Exception) {
            initialToken
        }
    }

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
                "?$filter&is_read=eq.false&order=created_at.desc&limit=10&select=id,sender_id,message,media_type"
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
        // Process oldest -> newest so MessagingStyle stacks chronologically with newest at bottom/top
        for (i in (arr.length() - 1) downTo 0) {
            val msg = arr.optJSONObject(i) ?: continue
            val msgId = msg.optString("id", "")
            val senderId = msg.optString("sender_id", "")
            if (msgId.isBlank() || senderId.isBlank() || myIds.contains(senderId)) continue

            val dedupKey = "dm_${userId}_$msgId"
            if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                NotificationHelper.wasAlreadyNotified(applicationContext, "dm_$msgId")
            ) continue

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
                mediaType == "voice_note" || mediaType == "audio" -> "Sent you a voice note"
                mediaType == "image" -> "Sent you a photo"
                mediaType == "video" -> "Sent you a video"
                mediaType == "sticker" -> "Sent you a sticker"
                mediaType.isNotEmpty() -> "Sent you an attachment"
                else -> "Sent you a message"
            }

            NotificationHelper.markAsNotified(applicationContext, dedupKey)
            val notifId = abs(("dm_partner_$senderId").hashCode())
            NotificationHelper.showNotification(
                applicationContext,
                senderName,
                preview,
                notifId,
                "/messages/$senderId",
                "message",
                avatarUrl,
                userId,
                null,
                null,
                null
            )
        }
    }

    private fun pollUnreadUserNotifications(userId: String, myIds: List<String>, token: String) {
        val idFilter = if (myIds.size > 1) {
            "user_id=in.(${myIds.joinToString(",")})"
        } else {
            "user_id=eq.$userId"
        }
        val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_notifications" +
            "?$idFilter&is_read=eq.false&order=created_at.desc&limit=10" +
            "&select=id,personalized_message,notifications(id,title,message,action_url,type)"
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
                val dedupKey = "notif_${userId}_$rowId"
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, "notif_$rowId")
                ) continue

                val notifObj = row.optJSONObject("notifications")
                val title = notifObj?.optString("title", "BanterLore")?.ifBlank { "BanterLore" } ?: "BanterLore"
                val message = row.optString("personalized_message", "").ifBlank {
                    notifObj?.optString("message", "You have a new update.") ?: "You have a new update."
                }
                val notifType = notifObj?.optString("type", "")?.ifBlank { "" } ?: ""
                val actionUrl = notifObj?.optString("action_url", "/notifications")?.ifBlank { "/notifications" }
                    ?: "/notifications"

                if (NotificationHelper.isRemovedLaughNotification(notifType, "$title $message")) {
                    NotificationHelper.markAsNotified(applicationContext, dedupKey)
                    continue
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                val notifId = abs(dedupKey.hashCode())
                val resolvedType = when {
                    notifType.isNotBlank() -> notifType
                    actionUrl.startsWith("/messages") -> "message"
                    else -> "social"
                }
                NotificationHelper.showNotification(
                    applicationContext,
                    title,
                    message,
                    notifId,
                    actionUrl,
                    resolvedType,
                    null,
                    userId,
                    null,
                    null,
                    null
                )
            }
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
        try {
            val sinceIso = isoHoursAgo(24)
            val idsParam = followedIds.take(60).joinToString(",")
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?user_id=in.($idsParam)&created_at=gte.$sinceIso" +
                "&order=created_at.desc&limit=10&select=id,user_id,caption,title,created_at"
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
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey) ||
                    NotificationHelper.wasAlreadyNotified(applicationContext, contactDedup)
                ) continue

                val (name, avatar) = fetchSenderProfile(authorId, token)
                val displayName = name ?: "Your friend"
                val caption = post.optString("caption", "").ifBlank { post.optString("title", "") }.trim()
                val preview = if (caption.isNotEmpty()) {
                    if (caption.length > 90) caption.take(87) + "..." else caption
                } else {
                    "Check out this new post from $displayName"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                NotificationHelper.showNotification(
                    applicationContext,
                    "New post from $displayName",
                    preview,
                    abs(dedupKey.hashCode()),
                    "/post/$postId",
                    "friend_post",
                    avatar,
                    userId,
                    null,
                    null,
                    null
                )
                sent++
                if (sent >= 2) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollFriendUnseenPosts notice: ${e.message}")
        }
    }

    private fun pollLiveStreamsFromCircle(
        userId: String,
        myIds: List<String>,
        socialCircleIds: Set<String>,
        token: String
    ) {
        if (socialCircleIds.isEmpty()) return
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/streams" +
                "?is_live=eq.true&order=created_at.desc&limit=20&select=id,user_id,title,thumbnail_url"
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

                val dedupKey = "live_circle_${userId}_$streamId"
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val (name, avatar) = fetchSenderProfile(hostId, token)
                val hostName = name ?: "A creator you follow"
                val streamTitle = stream.optString("title", "").trim().ifBlank { "Live now on BanterLore" }
                val thumb = stream.optString("thumbnail_url", "").takeIf { it.isNotBlank() && it != "null" } ?: avatar

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                NotificationHelper.showNotification(
                    applicationContext,
                    "$hostName is LIVE now",
                    "$streamTitle • Tap to watch",
                    abs(dedupKey.hashCode()),
                    "/live?stream=$streamId",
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

    private fun pollTrendingUnseenPost(userId: String, myIds: List<String>, token: String) {
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val cooldownKey = "last_trend_post_$userId"
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(cooldownKey, 0L) < TRENDING_POST_COOLDOWN_MS) return

        try {
            val sinceIso = isoHoursAgo(48)
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?created_at=gte.$sinceIso&order=views_count.desc&limit=10" +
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
                if (NotificationHelper.wasAlreadyNotified(applicationContext, dedupKey)) continue

                val (name, avatar) = if (authorId.isNotEmpty()) fetchSenderProfile(authorId, token) else Pair(null, null)
                val caption = post.optString("caption", "").ifBlank { post.optString("title", "") }.trim()
                val preview = when {
                    caption.isNotEmpty() && !name.isNullOrBlank() -> "$name: ${caption.take(80)}"
                    caption.isNotEmpty() -> caption.take(90)
                    !name.isNullOrBlank() -> "Check out this trending post by $name"
                    else -> "Check out what is trending on BanterLore right now"
                }

                NotificationHelper.markAsNotified(applicationContext, dedupKey)
                prefs.edit().putLong(cooldownKey, now).apply()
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
        val prefs = applicationContext.getSharedPreferences(POLL_PREFS, Context.MODE_PRIVATE)
        val cooldownKey = "last_trend_topic_$userId"
        val now = System.currentTimeMillis()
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

                val encoded = Uri.encode(topic)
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

    private fun fetchSeenPostIds(myIds: List<String>, postIds: List<String>, token: String): Set<String> {
        if (postIds.isEmpty()) return emptySet()
        val seen = mutableSetOf<String>()
        try {
            val userFilter = if (myIds.size > 1) "user_id=in.(${myIds.joinToString(",")})" else "user_id=eq.${myIds.first()}"
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/post_views" +
                "?$userFilter&post_id=in.(${postIds.joinToString(",")})&select=post_id"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return seen
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val pid = arr.optJSONObject(i)?.optString("post_id", "")?.trim().orEmpty()
                    if (pid.isNotEmpty()) seen.add(pid)
                }
            }
        } catch (_: Exception) {}
        return seen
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
    }
}
