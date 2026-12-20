package com.banterlore.app.notifications

import android.content.Context
import android.net.Uri
import com.banterlore.app.NotificationHelper
import com.banterlore.app.network.NativeSupabaseApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class SupabaseNotificationsRepository(private val context: Context) {

    private val api = NativeSupabaseApi(context)
    private val prefs = context.getSharedPreferences("banterlore_native_alerts_v2", Context.MODE_PRIVATE)

    fun isAuthenticated(): Boolean = api.isAuthenticated()

    private fun readPrefsKey(): String = "read_ids_${api.currentUserId() ?: "anon"}"
    private fun hiddenPrefsKey(): String = "hidden_ids_${api.currentUserId() ?: "anon"}"
    private fun repliedPrefsKey(): String = "replied_ids_${api.currentUserId() ?: "anon"}"

    private fun getStringSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun addToStringSet(key: String, values: Collection<String>) {
        if (values.isEmpty()) return
        val next = getStringSet(key).toMutableSet()
        next.addAll(values)
        if (next.size > 500) {
            val trimmed = next.toList().takeLast(500).toSet()
            prefs.edit().putStringSet(key, trimmed).apply()
        } else {
            prefs.edit().putStringSet(key, next).apply()
        }
    }

    suspend fun loadAll(): Result<NotificationsUiState.Ready> = withContext(Dispatchers.IO) {
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Please sign in to view your alerts."))
        }
        val uid = api.currentUserId() ?: myIds.first()
        val inClause = myIds.joinToString(",")
        val localRead = getStringSet(readPrefsKey())
        val localHidden = getStringSet(hiddenPrefsKey())
        val localReplied = getStringSet(repliedPrefsKey())

        try {
            val (rawNotifs, rawFollows, myFollowingSet, mutes, myPostsMap, mySongsMap) = coroutineScope {
                val nDef = async { fetchUserNotifications(inClause) }
                val fDef = async { fetchRecentFollowers(inClause) }
                val mfDef = async { fetchFollowingSet(inClause) }
                val mDef = async { fetchMutesInternal(uid) }
                val pDef = async { fetchMyPostsMap(inClause) }
                val sDef = async { fetchMySongsMap(inClause) }
                Hex(nDef.await(), fDef.await(), mfDef.await(), mDef.await(), pDef.await(), sDef.await())
            }

            // Hydrate synthetic likes, comments, reposts from recent activity on user's posts & songs
            val contentIds = (myPostsMap.keys + mySongsMap.keys).distinct().take(40)
            val syntheticItems = if (contentIds.isNotEmpty()) {
                hydrateContentActivity(myIds, contentIds, myPostsMap, mySongsMap, localRead)
            } else {
                emptyList()
            }

            // Merge DB notifications + synthetic follower alerts + synthetic content alerts
            val combined = mutableListOf<NativeNotificationItem>()
            combined.addAll(rawNotifs)

            // Index DB rows to avoid duplicating synthetic items
            val dbFollowActors = rawNotifs.filter { it.category == NotificationCategory.FOLLOW }
                .mapNotNull { it.actorId }
                .toMutableSet()
            val dbTargetKeys = rawNotifs.mapNotNull { item ->
                val target = item.postId ?: item.commentId
                if (target != null) "${item.category.key}:$target" else null
            }.toMutableSet()

            for (syn in syntheticItems) {
                val key = syn.postId?.let { "${syn.category.key}:$it" }
                if (key == null || key !in dbTargetKeys) {
                    combined.add(syn)
                    if (key != null) dbTargetKeys.add(key)
                }
            }

            for (fRow in rawFollows) {
                if (fRow.followerId in myIds || fRow.followerId in dbFollowActors) continue
                val sid = "synth_follow_${fRow.followerId}"
                combined.add(
                    NativeNotificationItem(
                        id = sid,
                        notificationId = sid,
                        title = "New Follower",
                        message = "started following you",
                        actionUrl = "/user/${fRow.followerId}",
                        isRead = sid in localRead,
                        createdAt = fRow.createdAt,
                        category = NotificationCategory.FOLLOW,
                        actorId = fRow.followerId,
                        isSynthetic = true,
                        isFollowingBack = fRow.followerId in myFollowingSet
                    )
                )
                dbFollowActors.add(fRow.followerId)
            }

            // Collect profile IDs, post/song IDs, and stream IDs for batch enrichment
            val actorIdsToFetch = combined.mapNotNull { it.actorId }.distinct().take(120)
            val postIdsToFetch = combined.filter { it.targetType != "song" }.mapNotNull { it.postId }.distinct().take(80)
            val songIdsToFetch = combined.filter { it.targetType == "song" }.mapNotNull { it.postId }.distinct().take(80)
            val streamIdsToFetch = combined.mapNotNull { it.streamId }.distinct().take(40)

            val (profilesMap, extraPosts, extraSongs, liveMap) = coroutineScope {
                val pr = async { fetchProfilesMap(actorIdsToFetch) }
                val ep = async { fetchPostPreviews(postIdsToFetch) }
                val es = async { fetchSongPreviews(songIdsToFetch) }
                val lv = async { fetchLiveStatusMap(streamIdsToFetch) }
                Quad(pr.await(), ep.await(), es.await(), lv.await())
            }

            val allPostPreviews = myPostsMap + extraPosts
            val allSongPreviews = mySongsMap + extraSongs

            val enriched = combined
                .filter { it.id !in localHidden && it.rawIds.none { rid -> rid in localHidden } }
                .filter { item -> !isMutedByUser(item, mutes) }
                .map { item ->
                    val prof = item.actorId?.let { profilesMap[it] }
                    val actorName = prof?.displayName?.ifBlank { prof.username } ?: item.actorName
                    val previewUrl = item.previewImageUrl ?: when (item.targetType) {
                        "song" -> item.postId?.let { allSongPreviews[it] }
                        else -> item.postId?.let { allPostPreviews[it] } ?: item.postId?.let { allSongPreviews[it] }
                    }
                    val isLive = item.streamId?.let { liveMap[it] == true } ?: item.isLiveNow
                    val cleanTitle = if (item.category == NotificationCategory.FOLLOW && !actorName.isNullOrBlank()) {
                        actorName
                    } else {
                        item.title
                    }
                    val cleanMsg = if (item.isSynthetic && !actorName.isNullOrBlank()) {
                        when (item.category) {
                            NotificationCategory.FOLLOW -> "started following you"
                            NotificationCategory.LIKE -> if (item.targetType == "song") "$actorName liked your song" else "$actorName liked your post"
                            NotificationCategory.COMMENT -> if (item.targetType == "song") "$actorName commented on your song" else "$actorName commented on your post"
                            NotificationCategory.SHARE -> if (item.targetType == "song") "$actorName reposted your song" else "$actorName reposted your post"
                            else -> item.message
                        }
                    } else {
                        item.message
                    }
                    val isCommentReplyEligible = item.category == NotificationCategory.COMMENT || item.category == NotificationCategory.COMMENT_REPLY
                    item.copy(
                        title = cleanTitle,
                        message = cleanMsg,
                        isRead = item.isRead || item.id in localRead,
                        actorName = actorName,
                        actorHandle = prof?.username ?: item.actorHandle,
                        actorAvatarUrl = prof?.avatarUrl ?: item.actorAvatarUrl,
                        actorVerified = prof?.isVerified ?: item.actorVerified,
                        previewImageUrl = previewUrl,
                        isLiveNow = isLive,
                        canReplyInline = isCommentReplyEligible && !item.postId.isNullOrBlank(),
                        repliedOnce = item.id in localReplied || item.repliedOnce,
                        isFollowingBack = item.actorId?.let { it in myFollowingSet } ?: item.isFollowingBack
                    )
                }
                .sortedByDescending { it.createdAt }

            val followersTab = enriched.filter { it.category == NotificationCategory.FOLLOW }
            val alertsTab = enriched.filter { it.category != NotificationCategory.FOLLOW }

            Result.success(NotificationsUiState.Ready(alerts = alertsTab, followers = followersTab, mutes = mutes))
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.message ?: "Failed to sync notifications."))
        }
    }

    suspend fun markSingleRead(item: NativeNotificationItem) = withContext(Dispatchers.IO) {
        addToStringSet(readPrefsKey(), item.rawIds + item.id)
        if (!item.isSynthetic && api.isAuthenticated()) {
            val ids = item.rawIds.filter { !it.startsWith("synth_") }
            if (ids.isNotEmpty()) {
                api.patch(
                    "user_notifications?id=in.(${ids.joinToString(",")})",
                    JSONObject().put("is_read", true),
                    prefer = "return=minimal"
                )
            }
        }
    }

    suspend fun markAllRead(allItems: List<NativeNotificationItem>): Result<Unit> = withContext(Dispatchers.IO) {
        addToStringSet(readPrefsKey(), allItems.flatMap { it.rawIds + it.id })
        val myIds = api.getMyAllIds()
        if (myIds.isEmpty() || !api.isAuthenticated()) return@withContext Result.success(Unit)
        try {
            NotificationHelper.markAllNotificationsAsRead(context)
        } catch (_: Exception) {}
        val res = api.patch(
            "user_notifications?user_id=in.(${myIds.joinToString(",")})&is_read=eq.false",
            JSONObject().put("is_read", true),
            prefer = "return=minimal"
        )
        if (res.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not mark all notifications read."))
    }

    suspend fun hideNotification(item: NativeNotificationItem) = withContext(Dispatchers.IO) {
        addToStringSet(hiddenPrefsKey(), item.rawIds + item.id)
        markSingleRead(item)
    }

    suspend fun toggleFollowBack(actorId: String, currentlyFollowing: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        if (actorId.isBlank() || actorId == uid) return@withContext Result.failure(IllegalStateException("Invalid user."))
        if (currentlyFollowing) {
            val res = api.delete("follows?follower_id=eq.$uid&following_id=eq.$actorId")
            if (res.ok) Result.success(false) else Result.failure(IllegalStateException("Could not unfollow right now."))
        } else {
            val payload = JSONObject()
                .put("follower_id", uid)
                .put("following_id", actorId)
            val res = api.post(
                "follows?on_conflict=follower_id,following_id",
                payload,
                prefer = "resolution=ignore-duplicates,return=minimal"
            )
            if (res.ok || res.code == 409) {
                try {
                    api.invokeEdgeFunction(
                        "send-notification",
                        JSONObject()
                            .put("title", "New Follower")
                            .put("message", "followed you back")
                            .put("targetType", "specific")
                            .put("targetUserIds", JSONArray().put(actorId))
                            .put("actionUrl", "/user/$uid")
                            .put("eventType", "follow")
                            .put("dispatchFcm", true)
                    )
                } catch (_: Exception) {}
                Result.success(true)
            } else {
                Result.failure(IllegalStateException("Could not follow back right now."))
            }
        }
    }

    suspend fun replyToComment(item: NativeNotificationItem, replyText: String): Result<Unit> = withContext(Dispatchers.IO) {
        val clean = replyText.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalStateException("Write a reply first."))
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val postId = item.postId ?: return@withContext Result.failure(IllegalStateException("Target post missing."))

        val payload = JSONObject().apply {
            put("user_id", uid)
            if (item.targetType == "song") {
                put("media_id", postId)
            } else {
                put("post_id", postId)
            }
            if (!item.commentId.isNullOrBlank()) put("parent_id", item.commentId)
            put("content", clean)
        }
        var res = api.post("comments", payload)
        if (!res.ok) {
            val fallback = JSONObject().apply {
                put("user_id", uid)
                put("post_id", postId)
                if (!item.commentId.isNullOrBlank()) put("parent_id", item.commentId)
                put("text", clean)
            }
            res = api.post("comments", fallback)
        }
        if (!res.ok) {
            return@withContext Result.failure(IllegalStateException("Could not post reply."))
        }
        addToStringSet(repliedPrefsKey(), listOf(item.id))
        markSingleRead(item)

        val recipientId = item.actorId
        if (!recipientId.isNullOrBlank() && recipientId != uid) {
            try {
                val baseRoute = if (item.targetType == "song") "/song/$postId" else "/post/$postId"
                val route = if (!item.commentId.isNullOrBlank()) {
                    "$baseRoute?comment=${Uri.encode(item.commentId)}&openComments=1"
                } else {
                    "$baseRoute?openComments=1"
                }
                api.invokeEdgeFunction(
                    "send-notification",
                    JSONObject()
                        .put("title", "New Reply")
                        .put("message", clean.take(180))
                        .put("targetType", "specific")
                        .put("targetUserIds", JSONArray().put(recipientId))
                        .put("actionUrl", route)
                        .put("eventType", "comment_reply")
                        .put("eventId", item.commentId ?: postId)
                        .put("dispatchFcm", true)
                )
            } catch (_: Exception) {}
        }
        Result.success(Unit)
    }

    suspend fun muteTarget(muteType: String, targetId: String, reason: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required."))
        if (targetId.isBlank()) return@withContext Result.failure(IllegalStateException("Nothing to mute."))
        val rpcRes = api.rpc(
            "mute_notification_target",
            JSONObject()
                .put("p_mute_type", muteType)
                .put("p_target_id", targetId)
                .put("p_reason", reason)
        )
        if (rpcRes.ok) return@withContext Result.success(Unit)

        val upsertRes = api.post(
            "user_notification_mutes?on_conflict=user_id,mute_type,target_id",
            JSONObject()
                .put("user_id", uid)
                .put("mute_type", muteType)
                .put("target_id", targetId)
                .put("reason", reason),
            prefer = "resolution=merge-duplicates,return=minimal"
        )
        if (upsertRes.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not mute notifications."))
    }

    suspend fun unmuteTarget(muteType: String, targetId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required."))
        val rpcRes = api.rpc(
            "unmute_notification_target",
            JSONObject()
                .put("p_mute_type", muteType)
                .put("p_target_id", targetId)
        )
        if (rpcRes.ok) return@withContext Result.success(Unit)
        val delRes = api.delete(
            "user_notification_mutes?user_id=eq.$uid&mute_type=eq.${api.enc(muteType)}&target_id=eq.${api.enc(targetId)}"
        )
        if (delRes.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not turn alerts back on."))
    }

    suspend fun saveRecoveryPhone(phone: String): Result<Unit> = withContext(Dispatchers.IO) {
        val clean = phone.trim()
        if (clean.length < 7) return@withContext Result.failure(IllegalStateException("Please enter a valid phone number."))
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val res = api.patch(
            "profiles?user_id=eq.$uid",
            JSONObject().put("phone_number", clean),
            prefer = "return=minimal"
        )
        if (res.ok) Result.success(Unit) else Result.failure(IllegalStateException("Could not save phone number."))
    }

    private suspend fun fetchUserNotifications(inClause: String): List<NativeNotificationItem> {
        val fullRes = api.get(
            "user_notifications?select=id,user_id,notification_id,is_read,personalized_message,created_at," +
                "notifications(id,title,message,action_url,event_type,event_id,sender_id)" +
                "&user_id=in.($inClause)&order=created_at.desc&limit=120"
        )
        val res = if (fullRes.ok) fullRes else api.get(
            "user_notifications?select=id,user_id,notification_id,is_read,created_at," +
                "notifications(id,title,message,action_url)" +
                "&user_id=in.($inClause)&order=created_at.desc&limit=120"
        )
        if (!res.ok) {
            android.util.Log.w("BanterLoreAlerts", "user_notifications fetch failed HTTP ${res.code}: ${res.body.take(240)}")
            return emptyList()
        }
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val list = mutableListOf<NativeNotificationItem>()
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val nested = row.optJSONObject("notifications")
            val id = row.clean("id")
            if (id.isBlank()) continue
            val notifId = row.clean("notification_id").ifBlank { nested?.clean("id").orEmpty() }
            val title = nested?.clean("title").orEmpty().ifBlank { "BanterLore" }
            val personalized = row.clean("personalized_message")
            val msg = personalized.ifBlank { nested?.clean("message").orEmpty() }
            val actionUrl = nested?.clean("action_url")?.ifBlank { null }
            val eventType = nested?.clean("event_type")?.ifBlank { null }
            val eventId = nested?.clean("event_id")?.ifBlank { null }
            val senderId = nested?.clean("sender_id")?.ifBlank { null }

            val parsed = parseRouteMeta(actionUrl, eventType, eventId, senderId)
            val category = NotificationCategory.fromMeta(eventType, title, msg, actionUrl)

            list.add(
                NativeNotificationItem(
                    id = id,
                    notificationId = notifId,
                    title = title,
                    message = msg,
                    actionUrl = actionUrl,
                    isRead = row.optBoolean("is_read", false),
                    createdAt = row.clean("created_at").ifBlank { Instant.now().toString() },
                    category = category,
                    actorId = parsed.actorId,
                    postId = parsed.postId,
                    targetType = parsed.targetType,
                    commentId = parsed.commentId,
                    streamId = parsed.streamId
                )
            )
        }
        return list
    }

    private suspend fun fetchRecentFollowers(inClause: String): List<FollowRow> {
        val res = api.get("follows?select=follower_id,created_at&following_id=in.($inClause)&order=created_at.desc&limit=40")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val fid = o.clean("follower_id")
            if (fid.isBlank()) null else FollowRow(fid, o.clean("created_at"))
        }
    }

    private suspend fun fetchFollowingSet(inClause: String): Set<String> {
        val res = api.get("follows?select=following_id&follower_id=in.($inClause)&limit=400")
        if (!res.ok) return emptySet()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.clean("following_id")?.takeIf { it.isNotBlank() }
        }.toSet()
    }

    private suspend fun fetchMutesInternal(uid: String): List<NotificationMuteItem> {
        val rpcRes = api.rpc("get_user_notification_mutes")
        val arr = if (rpcRes.ok) {
            NativeSupabaseApi.parseJsonArray(rpcRes.body)
        } else {
            val tbl = api.get("user_notification_mutes?select=mute_type,target_id,reason,created_at&user_id=eq.$uid&order=created_at.desc")
            if (tbl.ok) NativeSupabaseApi.parseJsonArray(tbl.body) else JSONArray()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val mType = o.clean("mute_type")
            val tId = o.clean("target_id")
            if (mType.isBlank() || tId.isBlank()) return@mapNotNull null
            NotificationMuteItem(
                muteType = mType,
                targetId = tId,
                reason = o.clean("reason").ifBlank { "$mType: $tId" },
                createdAt = o.clean("created_at")
            )
        }
    }

    private suspend fun fetchMyPostsMap(inClause: String): Map<String, String> {
        val res = api.get("user_posts?select=id,media_url,thumbnail_url,image_url&user_id=in.($inClause)&order=created_at.desc&limit=40")
        if (!res.ok) return emptyMap()
        return parsePreviewMap(res.body)
    }

    private suspend fun fetchMySongsMap(inClause: String): Map<String, String> {
        val res = api.get("posted_songs?select=id,cover_url,thumbnail_url,artwork_url&user_id=in.($inClause)&order=created_at.desc&limit=40")
        if (!res.ok) return emptyMap()
        return parsePreviewMap(res.body)
    }

    private suspend fun fetchPostPreviews(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val res = api.get("user_posts?select=id,media_url,thumbnail_url,image_url&id=in.(${ids.joinToString(",")})")
        return if (res.ok) parsePreviewMap(res.body) else emptyMap()
    }

    private suspend fun fetchSongPreviews(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val res = api.get("posted_songs?select=id,cover_url,thumbnail_url,artwork_url&id=in.(${ids.joinToString(",")})")
        return if (res.ok) parsePreviewMap(res.body) else emptyMap()
    }

    private suspend fun fetchLiveStatusMap(streamIds: List<String>): Map<String, Boolean> {
        if (streamIds.isEmpty()) return emptyMap()
        val res = api.get("streams?select=id,is_live&id=in.(${streamIds.joinToString(",")})")
        if (!res.ok) return emptyMap()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val out = mutableMapOf<String, Boolean>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sid = o.clean("id")
            if (sid.isNotBlank()) out[sid] = o.optBoolean("is_live", false)
        }
        return out
    }

    private suspend fun fetchProfilesMap(ids: List<String>): Map<String, MiniProfile> {
        if (ids.isEmpty()) return emptyMap()
        val inc = ids.joinToString(",")
        val resByUid = api.get("profiles?select=id,user_id,username,display_name,avatar_url,is_verified&user_id=in.($inc)")
        val resByPid = api.get("profiles?select=id,user_id,username,display_name,avatar_url,is_verified&id=in.($inc)")
        val map = mutableMapOf<String, MiniProfile>()
        fun ingest(body: String) {
            val arr = NativeSupabaseApi.parseJsonArray(body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = MiniProfile(
                    displayName = o.clean("display_name"),
                    username = o.clean("username"),
                    avatarUrl = o.clean("avatar_url").ifBlank { null },
                    isVerified = o.optBoolean("is_verified", false)
                )
                o.clean("user_id").takeIf { it.isNotBlank() }?.let { map[it] = p }
                o.clean("id").takeIf { it.isNotBlank() }?.let { map[it] = p }
            }
        }
        if (resByUid.ok) ingest(resByUid.body)
        if (resByPid.ok) ingest(resByPid.body)
        return map
    }

    private suspend fun hydrateContentActivity(
        myIds: List<String>,
        contentIds: List<String>,
        myPosts: Map<String, String>,
        mySongs: Map<String, String>,
        localRead: Set<String>
    ): List<NativeNotificationItem> = coroutineScope {
        val inc = contentIds.joinToString(",")
        val out = mutableListOf<NativeNotificationItem>()

        val likesDef = async { api.get("reactions?select=id,user_id,post_id,content_id,created_at&post_id=in.($inc)&order=created_at.desc&limit=30") }
        val commentsDef = async { api.get("comments?select=id,user_id,post_id,media_id,content,created_at&post_id=in.($inc)&order=created_at.desc&limit=30") }
        val repostsDef = async { api.get("reposts?select=id,user_id,post_id,created_at&post_id=in.($inc)&order=created_at.desc&limit=25") }

        val likesRes = likesDef.await()
        if (likesRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(likesRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val actor = o.clean("user_id")
                val pid = o.clean("post_id").ifBlank { o.clean("content_id") }
                if (actor.isBlank() || pid.isBlank() || actor in myIds) continue
                val isSong = pid in mySongs && pid !in myPosts
                val sid = "synth_like_${pid}_$actor"
                out.add(
                    NativeNotificationItem(
                        id = sid,
                        notificationId = sid,
                        title = if (isSong) "Song Like" else "Post Like",
                        message = if (isSong) "liked your song" else "liked your post",
                        actionUrl = if (isSong) "/song/$pid" else "/post/$pid",
                        isRead = sid in localRead,
                        createdAt = o.clean("created_at"),
                        category = NotificationCategory.LIKE,
                        actorId = actor,
                        postId = pid,
                        targetType = if (isSong) "song" else "post",
                        previewImageUrl = mySongs[pid] ?: myPosts[pid],
                        isSynthetic = true
                    )
                )
            }
        }

        val cmtRes = commentsDef.await()
        if (cmtRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(cmtRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val actor = o.clean("user_id")
                val pid = o.clean("post_id").ifBlank { o.clean("media_id") }
                val cid = o.clean("id")
                if (actor.isBlank() || pid.isBlank() || actor in myIds) continue
                val isSong = pid in mySongs && pid !in myPosts
                val sid = "synth_comment_${cid.ifBlank { pid }}"
                val snippet = o.clean("content").take(90)
                out.add(
                    NativeNotificationItem(
                        id = sid,
                        notificationId = sid,
                        title = if (isSong) "New Song Comment" else "New Comment",
                        message = snippet.ifBlank { "commented on your ${if (isSong) "song" else "post"}" },
                        actionUrl = "${if (isSong) "/song/$pid" else "/post/$pid"}?comment=$cid&openComments=1",
                        isRead = sid in localRead,
                        createdAt = o.clean("created_at"),
                        category = NotificationCategory.COMMENT,
                        actorId = actor,
                        postId = pid,
                        commentId = cid.ifBlank { null },
                        targetType = if (isSong) "song" else "post",
                        previewImageUrl = mySongs[pid] ?: myPosts[pid],
                        isSynthetic = true
                    )
                )
            }
        }

        val repRes = repostsDef.await()
        if (repRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(repRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val actor = o.clean("user_id")
                val pid = o.clean("post_id")
                if (actor.isBlank() || pid.isBlank() || actor in myIds) continue
                val isSong = pid in mySongs && pid !in myPosts
                val sid = "synth_repost_${pid}_$actor"
                out.add(
                    NativeNotificationItem(
                        id = sid,
                        notificationId = sid,
                        title = "Post Reposted",
                        message = if (isSong) "reposted your song" else "reposted your post",
                        actionUrl = if (isSong) "/song/$pid" else "/post/$pid",
                        isRead = sid in localRead,
                        createdAt = o.clean("created_at"),
                        category = NotificationCategory.SHARE,
                        actorId = actor,
                        postId = pid,
                        targetType = if (isSong) "song" else "post",
                        previewImageUrl = mySongs[pid] ?: myPosts[pid],
                        isSynthetic = true
                    )
                )
            }
        }
        out
    }

    private fun parsePreviewMap(body: String): Map<String, String> {
        val arr = NativeSupabaseApi.parseJsonArray(body)
        val out = mutableMapOf<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.clean("id")
            val url = o.clean("thumbnail_url")
                .ifBlank { o.clean("cover_url") }
                .ifBlank { o.clean("artwork_url") }
                .ifBlank { o.clean("image_url") }
                .ifBlank { o.clean("media_url") }
            if (id.isNotBlank() && url.isNotBlank()) out[id] = url
        }
        return out
    }

    private fun parseRouteMeta(
        actionUrl: String?,
        eventType: String?,
        eventId: String?,
        senderId: String?
    ): RouteMeta {
        val raw = actionUrl.orEmpty()
        var postId: String? = null
        var targetType = "post"
        var commentId: String? = null
        var actorId: String? = senderId
        var streamId: String? = null

        if (raw.isNotBlank()) {
            try {
                val uri = Uri.parse(if (raw.startsWith("http")) raw else "https://banterlore.app$raw")
                val path = uri.path.orEmpty()
                when {
                    path.startsWith("/post/") -> {
                        postId = path.removePrefix("/post/").split("/")[0].trim().ifBlank { null }
                        targetType = "post"
                    }
                    path.startsWith("/song/") -> {
                        postId = path.removePrefix("/song/").split("/")[0].trim().ifBlank { null }
                        targetType = "song"
                    }
                    path.startsWith("/user/") -> {
                        if (actorId.isNullOrBlank()) {
                            actorId = path.removePrefix("/user/").split("/")[0].trim().ifBlank { null }
                        }
                    }
                    path.startsWith("/messages/") -> {
                        val seg = path.removePrefix("/messages/").split("/")[0].trim()
                        if (seg.isNotBlank() && seg != "groups" && seg != "settings" && actorId.isNullOrBlank()) {
                            actorId = seg
                        }
                    }
                }
                commentId = uri.getQueryParameter("comment")?.takeIf { it.isNotBlank() }
                if (actorId.isNullOrBlank()) {
                    actorId = uri.getQueryParameter("actor")?.takeIf { it.isNotBlank() }
                }
                streamId = uri.getQueryParameter("stream")?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {}
        }
        if (postId == null && (eventType == "like" || eventType == "comment" || eventType == "repost")) {
            postId = eventId
        }
        if (streamId == null && eventType == "live_started") {
            streamId = eventId
        }
        return RouteMeta(actorId, postId, targetType, commentId, streamId)
    }

    private fun isMutedByUser(item: NativeNotificationItem, mutes: List<NotificationMuteItem>): Boolean {
        if (mutes.isEmpty()) return false
        for (m in mutes) {
            when (m.muteType.lowercase()) {
                "category" -> if (m.targetId.equals(item.category.key, ignoreCase = true) || m.targetId.equals("all", ignoreCase = true)) return true
                "user" -> if (!item.actorId.isNullOrBlank() && m.targetId == item.actorId) return true
                "post" -> if (!item.postId.isNullOrBlank() && m.targetId == item.postId) return true
                "comment" -> if (!item.commentId.isNullOrBlank() && m.targetId == item.commentId) return true
            }
        }
        return false
    }

    private fun JSONObject.clean(key: String): String {
        val v = optString(key, "")
        return if (v == "null") "" else v.trim()
    }

    private data class RouteMeta(
        val actorId: String?,
        val postId: String?,
        val targetType: String,
        val commentId: String?,
        val streamId: String?
    )

    private data class FollowRow(val followerId: String, val createdAt: String)
    private data class MiniProfile(val displayName: String, val username: String, val avatarUrl: String?, val isVerified: Boolean)
    private data class Hex<A, B, C, D, E, F>(val a: A, val b: B, val c: C, val d: D, val e: E, val f: F)
    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
