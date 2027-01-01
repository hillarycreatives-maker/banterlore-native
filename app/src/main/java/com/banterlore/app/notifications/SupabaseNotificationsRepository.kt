package com.banterlore.app.notifications

import android.content.Context
import android.net.Uri
import com.banterlore.app.NotificationHelper
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.notifications.NotificationsSyncHelpers.ContentPreview
import com.banterlore.app.notifications.NotificationsSyncHelpers.MiniProfile
import com.banterlore.app.notifications.NotificationsSyncHelpers.RawAlertRecord
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

class SupabaseNotificationsRepository(private val context: Context) {

    private val api = NativeSupabaseApi(context)
    private val prefs = context.getSharedPreferences("banterlore_native_alerts_v2", Context.MODE_PRIVATE)

    fun isAuthenticated(): Boolean = api.isAuthenticated()

    private fun readPrefsKey(): String = "read_ids_${api.currentUserId() ?: "anon"}"
    private fun seenAtPrefsKey(): String = "seen_at_${api.currentUserId() ?: "anon"}"
    private fun hiddenPrefsKey(): String = "hidden_ids_${api.currentUserId() ?: "anon"}"
    private fun repliedPrefsKey(): String = "replied_map_${api.currentUserId() ?: "anon"}"

    private fun getStringSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun addToStringSet(key: String, values: Collection<String>, limit: Int = 600) {
        if (values.isEmpty()) return
        val next = getStringSet(key).toMutableSet()
        next.addAll(values.filter { it.isNotBlank() })
        val trimmed = if (next.size > limit) next.toList().takeLast(limit).toSet() else next
        prefs.edit().putStringSet(key, trimmed).apply()
    }

    private fun getRepliedMap(): Map<String, String> {
        val raw = prefs.getString(repliedPrefsKey(), "{}").orEmpty()
        return runCatching {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) map[k] = v
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun saveReplyPreview(groupKey: String, legacyId: String, replyText: String) {
        val obj = runCatching { JSONObject(prefs.getString(repliedPrefsKey(), "{}").orEmpty()) }
            .getOrDefault(JSONObject())
        if (groupKey.isNotBlank()) obj.put(groupKey, replyText)
        if (legacyId.isNotBlank()) obj.put(legacyId, replyText)
        prefs.edit().putString(repliedPrefsKey(), obj.toString()).apply()
    }

    private fun cachePrefsKey(): String = "center_cache_${api.currentUserId() ?: "anon"}"

    /** Instant cached center state for first paint; null on first ever open. */
    fun loadCached(): NotificationsUiState.Ready? {
        val raw = prefs.getString(cachePrefsKey(), null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            NotificationsUiState.Ready(
                activity = parseCachedItems(obj.optJSONArray("activity")),
                followers = parseCachedItems(obj.optJSONArray("followers")),
                mutes = parseCachedMutes(obj.optJSONArray("mutes"))
            )
        }.getOrNull()
    }

    private fun saveCache(state: NotificationsUiState.Ready) {
        runCatching {
            val obj = JSONObject()
                .put("activity", JSONArray(state.activity.map { cacheItemJson(it) }))
                .put("followers", JSONArray(state.followers.map { cacheItemJson(it) }))
                .put("mutes", JSONArray(state.mutes.map {
                    JSONObject().put("muteType", it.muteType).put("targetId", it.targetId)
                        .put("reason", it.reason).put("createdAt", it.createdAt)
                }))
                .put("saved_at", System.currentTimeMillis())
            prefs.edit().putString(cachePrefsKey(), obj.toString()).apply()
        }
    }

    private fun cacheItemJson(it: NativeNotificationItem): JSONObject = JSONObject()
        .put("id", it.id).put("notificationId", it.notificationId)
        .put("title", it.title).put("message", it.message)
        .put("actionUrl", it.actionUrl ?: JSONObject.NULL)
        .put("isRead", it.isRead).put("createdAt", it.createdAt)
        .put("category", it.category.name)
        .put("headerActorPart", it.headerActorPart).put("suffixText", it.suffixText)
        .put("commentText", it.commentText ?: JSONObject.NULL)
        .put("replyPreviewText", it.replyPreviewText ?: JSONObject.NULL)
        .put("actorId", it.actorId ?: JSONObject.NULL)
        .put("actorIds", JSONArray(it.actorIds))
        .put("actorName", it.actorName ?: JSONObject.NULL)
        .put("primaryActorName", it.primaryActorName ?: JSONObject.NULL)
        .put("actorHandle", it.actorHandle ?: JSONObject.NULL)
        .put("actorAvatarUrl", it.actorAvatarUrl ?: JSONObject.NULL)
        .put("actorVerified", it.actorVerified)
        .put("postId", it.postId ?: JSONObject.NULL)
        .put("targetType", it.targetType)
        .put("commentId", it.commentId ?: JSONObject.NULL)
        .put("previewImageUrl", it.previewImageUrl ?: JSONObject.NULL)
        .put("previewCaption", it.previewCaption ?: JSONObject.NULL)
        .put("previewIsVideo", it.previewIsVideo)
        .put("streamId", it.streamId ?: JSONObject.NULL)
        .put("isLiveNow", it.isLiveNow)
        .put("isOfficialNotice", it.isOfficialNotice)
        .put("isVerificationNotice", it.isVerificationNotice)
        .put("isSynthetic", it.isSynthetic)
        .put("canReplyInline", it.canReplyInline)
        .put("repliedOnce", it.repliedOnce)
        .put("isFollowingBack", it.isFollowingBack)
        .put("groupedCount", it.groupedCount)
        .put("rawIds", JSONArray(it.rawIds))

    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun parseCachedItems(arr: JSONArray?): List<NativeNotificationItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            NativeNotificationItem(
                id = o.optString("id"), notificationId = o.optString("notificationId"),
                title = o.optString("title"), message = o.optString("message"),
                actionUrl = o.nullableString("actionUrl"),
                isRead = o.optBoolean("isRead"), createdAt = o.optString("createdAt"),
                category = runCatching {
                    NotificationCategory.valueOf(o.optString("category"))
                }.getOrDefault(NotificationCategory.OTHER),
                headerActorPart = o.optString("headerActorPart"),
                suffixText = o.optString("suffixText"),
                commentText = o.nullableString("commentText"),
                replyPreviewText = o.nullableString("replyPreviewText"),
                actorId = o.nullableString("actorId"),
                actorIds = o.optJSONArray("actorIds")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }
                } ?: emptyList(),
                actorName = o.nullableString("actorName"),
                primaryActorName = o.nullableString("primaryActorName"),
                actorHandle = o.nullableString("actorHandle"),
                actorAvatarUrl = o.nullableString("actorAvatarUrl"),
                actorVerified = o.optBoolean("actorVerified"),
                postId = o.nullableString("postId"),
                targetType = o.optString("targetType", "post"),
                commentId = o.nullableString("commentId"),
                previewImageUrl = o.nullableString("previewImageUrl"),
                previewCaption = o.nullableString("previewCaption"),
                previewIsVideo = o.optBoolean("previewIsVideo"),
                streamId = o.nullableString("streamId"),
                isLiveNow = o.optBoolean("isLiveNow"),
                isOfficialNotice = o.optBoolean("isOfficialNotice"),
                isVerificationNotice = o.optBoolean("isVerificationNotice"),
                isSynthetic = o.optBoolean("isSynthetic"),
                canReplyInline = o.optBoolean("canReplyInline"),
                repliedOnce = o.optBoolean("repliedOnce"),
                isFollowingBack = o.optBoolean("isFollowingBack"),
                groupedCount = o.optInt("groupedCount", 1),
                rawIds = o.optJSONArray("rawIds")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }
                } ?: listOf(o.optString("id"))
            )
        }
    }

    private fun parseCachedMutes(arr: JSONArray?): List<NotificationMuteItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            NotificationMuteItem(
                muteType = o.optString("muteType"), targetId = o.optString("targetId"),
                reason = o.optString("reason"), createdAt = o.optString("createdAt")
            )
        }
    }

    /**
     * Fire-and-forget mark-all on a repository-owned scope. Leaving the center
     * disposes the screen's composition scope, which used to cancel the flush
     * and leave everything unread (incl. the verified notice) on next open.
     */
    fun markAllReadAsync(allItems: List<NativeNotificationItem>) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { markAllRead(allItems) }
        }
    }

    suspend fun loadAll(pageLimit: Int = 60): Result<NotificationsUiState.Ready> = withContext(Dispatchers.IO) {
        val baseUid = api.currentUserId()
        if (baseUid.isNullOrBlank() || !api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Please sign in to view your alerts."))
        }

        // Server-side social alert backfill must not block first paint.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { api.rpc("sync_personal_social_alerts") }
        }
        // Retry a mark-all whose server patch previously failed.
        if (prefs.getBoolean("pending_mark_all_${api.currentUserId() ?: "anon"}", false)) {
            val uid0 = api.currentUserId()
            if (!uid0.isNullOrBlank()) {
                val retry = api.patch(
                    "user_notifications?user_id=eq.$uid0&is_read=eq.false",
                    JSONObject().put("is_read", true), prefer = "return=minimal"
                )
                if (retry.ok) {
                    prefs.edit().remove("pending_mark_all_$uid0").apply()
                }
            }
        }

        val myIds = linkedSetOf<String>()
        myIds.addAll(api.getMyAllIds())
        myIds.add(baseUid)

        // Local read receipts apply only to synthetic/local-only rows. Database
        // notifications always take their read state from user_notifications.
        val localRead = getStringSet(readPrefsKey())
        val localDismissed = getStringSet(hiddenPrefsKey())
        val repliedMap = getRepliedMap()
        val seenAtMs = prefs.getLong(seenAtPrefsKey(), 0L)

        try {
            val (selfProfInfo, selfVerifRows, mutes) = coroutineScope {
                val spDef = async { fetchSelfProfiles(myIds.toList()) }
                val svDef = async { fetchSelfVerificationRows(myIds.toList()) }
                val mDef = async { fetchMutesInternal(baseUid) }
                Triple(spDef.await(), svDef.await(), mDef.await())
            }

            myIds.addAll(selfProfInfo.allIds)
            val myIdsList = myIds.toList()
            val myIdsInClause = myIdsList.joinToString(",")
            val isSelfVerified = selfProfInfo.isVerified || selfVerifRows.isNotEmpty()
            val verifGrantedAt = selfVerifRows.firstOrNull()?.grantedAt

            val myNames = linkedSetOf<String>()
            fun addMyName(raw: String?) {
                val cl = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (cl.isBlank()) return
                myNames.add(cl)
                val base = cl.replace(Regex("\\s*\\([^)]*\\)\\s*"), " ").replace(Regex("\\s+"), " ").trim()
                if (base.isNotBlank()) myNames.add(base)
            }
            addMyName(SupabaseClient.currentUserName)
            SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() }?.let {
                addMyName(it)
                addMyName("@$it")
            }
            selfProfInfo.names.forEach(::addMyName)

            fun isSelfId(id: String?): Boolean = !id.isNullOrBlank() && id in myIds
            fun isSelfName(nm: String?): Boolean {
                val cl = nm?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (cl.isBlank()) return false
                if (cl in myNames) return true
                val base = cl.replace(Regex("\\s*\\([^)]*\\)\\s*"), " ").replace(Regex("\\s+"), " ").trim()
                return base.isNotBlank() && base in myNames
            }

            val (dbRowsRaw, rawFollows, myFollowingSet, myPostsMap, mySongsMap, burnedIds) = coroutineScope {
                val nDef = async { fetchUserNotifications(myIdsInClause, pageLimit.coerceIn(20, 200)) }
                val fDef = async { fetchRecentFollowers(myIdsInClause) }
                val mfDef = async { fetchFollowingSet(myIdsInClause) }
                val pDef = async { fetchMyPostsMap(myIdsInClause) }
                val sDef = async { fetchMySongsMap(myIdsInClause) }
                val bDef = async { fetchBurnedUserIds() }
                Hex(nDef.await(), fDef.await(), mfDef.await(), pDef.await(), sDef.await(), bDef.await())
            }

            val songIdSet = mySongsMap.keys.toSet()
            val dbRows = dbRowsRaw.filter { row ->
                row.id !in localDismissed &&
                    !NotificationsSyncHelpers.isRemovedLaughNotif(row.title, row.message, row.rawType) &&
                    !NotificationsSyncHelpers.isRecoveryPhoneNotif(row.title, row.actionUrl)
            }

            val validFollows = rawFollows.filter { !isSelfId(it.followerId) }
            val usedFollowIndices = mutableSetOf<Int>()
            fun pickFollower(targetMs: Long): String? {
                if (validFollows.isEmpty()) return null
                val avail = validFollows.indices.filter { it !in usedFollowIndices }
                val pool = avail.ifEmpty { validFollows.indices.toList() }
                var bestIdx = -1
                var bestDiff = Long.MAX_VALUE
                for (idx in pool) {
                    val diff = abs(NotificationsSyncHelpers.parseIsoMillis(validFollows[idx].createdAt) - targetMs)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        bestIdx = idx
                    }
                }
                if (bestIdx >= 0 && (bestDiff < 24L * 3600_000L || validFollows.size == 1 || bestDiff < 7L * 86400_000L)) {
                    usedFollowIndices.add(bestIdx)
                    return validFollows[bestIdx].followerId
                }
                return null
            }

            // Hydrate likes, comments, reposts across user's posts and songs
            val allOwnContentIds = (myPostsMap.keys + mySongsMap.keys).distinct().take(100)
            val activity = if (allOwnContentIds.isNotEmpty()) {
                fetchContentActivityRows(allOwnContentIds)
            } else {
                ActivityBundle()
            }

            val likesByPost = mutableMapOf<String, MutableList<String>>()
            val commentsByPost = mutableMapOf<String, MutableList<String>>()
            val commentById = mutableMapOf<String, CommentSnippet>()
            val latestCommentByKey = mutableMapOf<String, CommentSnippet>()
            val actorIdsToFetch = linkedSetOf<String>()
            val actorNamesToLookup = linkedSetOf<String>()
            val postIdsToFetch = linkedSetOf<String>()
            val songIdsToFetch = linkedSetOf<String>()

            for (rx in activity.reactions) {
                val pid = rx.contentId
                if (pid.isBlank() || rx.userId.isBlank() || isSelfId(rx.userId)) continue
                actorIdsToFetch.add(rx.userId)
                if (NotificationsSyncHelpers.isSongContent(rx.contentType, pid, songIdSet)) songIdsToFetch.add(pid) else postIdsToFetch.add(pid)
                val list = likesByPost.getOrPut(pid) { mutableListOf() }
                if (rx.userId !in list) list.add(rx.userId)
            }

            for (cm in activity.comments) {
                val pid = cm.targetId
                if (cm.id.isNotBlank() && cm.content.isNotBlank()) {
                    commentById[cm.id] = CommentSnippet(cm.id, cm.userId, pid, cm.content)
                }
                if (pid.isBlank() || cm.userId.isBlank() || isSelfId(cm.userId)) continue
                actorIdsToFetch.add(cm.userId)
                if (NotificationsSyncHelpers.isSongContent(if (cm.isSong) "song" else null, pid, songIdSet)) songIdsToFetch.add(pid) else postIdsToFetch.add(pid)
                val list = commentsByPost.getOrPut(pid) { mutableListOf() }
                if (cm.userId !in list) list.add(cm.userId)
                if (cm.content.isNotBlank()) {
                    latestCommentByKey.putIfAbsent("${pid}_${cm.userId}", CommentSnippet(cm.id, cm.userId, pid, cm.content))
                    latestCommentByKey.putIfAbsent(pid, CommentSnippet(cm.id, cm.userId, pid, cm.content))
                }
            }

            for (rp in activity.reposts) {
                if (rp.postId.isBlank() || rp.userId.isBlank() || isSelfId(rp.userId)) continue
                actorIdsToFetch.add(rp.userId)
                if (NotificationsSyncHelpers.isSongContent(null, rp.postId, songIdSet)) songIdsToFetch.add(rp.postId) else postIdsToFetch.add(rp.postId)
            }

            // Extra comments referenced by DB notifications' action_url (?comment=...)
            val extraCommentIds = dbRows.mapNotNull { it.commentId }.filter { it.isNotBlank() && it !in commentById }.distinct().take(50)
            if (extraCommentIds.isNotEmpty()) {
                fetchExtraCommentsById(extraCommentIds).forEach { cm ->
                    if (cm.id.isNotBlank() && cm.content.isNotBlank()) {
                        commentById[cm.id] = cm
                    }
                }
            }

            // Stage 1: Resolve DB rows against hydrated activity rows & parsed actors
            val matchedDbRows = dbRows.map { row ->
                val url = row.actionUrl
                var mActor = row.actorId ?: NotificationsSyncHelpers.extractActorIdFromUrl(url)
                var mPost = row.postId ?: NotificationsSyncHelpers.extractPostIdFromUrl(url)
                var mType = row.targetType ?: NotificationsSyncHelpers.extractTargetTypeFromUrl(url)
                var mCid = row.commentId ?: NotificationsSyncHelpers.extractCommentIdFromUrl(url)
                var mCtxt = row.commentText

                val titleLower = row.title.lowercase(Locale.ROOT)
                val msgLower = row.message.lowercase(Locale.ROOT)
                val isFollow = titleLower.contains("follow") ||
                    msgLower.contains("started following") ||
                    msgLower.contains("followed you")
                val parsedActors = NotificationsSyncHelpers.parseGroupedMessageActors(row.message)
                var firstActorName = parsedActors.names.firstOrNull()

                if (isFollow) {
                    if (isSelfId(mActor)) mActor = null
                    if (isSelfName(firstActorName)) firstActorName = null
                }

                val rowMs = NotificationsSyncHelpers.parseIsoMillis(row.createdAt)
                if (isFollow && mActor.isNullOrBlank()) {
                    mActor = pickFollower(rowMs)
                } else if (mPost.isNullOrBlank() || mActor.isNullOrBlank() || mCid.isNullOrBlank()) {
                    if (titleLower.contains("like") || titleLower.contains("react")) {
                        val matchRx = activity.reactions.find {
                            !isSelfId(it.userId) && abs(NotificationsSyncHelpers.parseIsoMillis(it.createdAt) - rowMs) < 45_000L
                        }
                        if (matchRx != null) {
                            if (mPost.isNullOrBlank()) mPost = matchRx.contentId
                            if (mActor.isNullOrBlank()) mActor = matchRx.userId
                            if (mType.isNullOrBlank() && NotificationsSyncHelpers.isSongContent(matchRx.contentType, matchRx.contentId, songIdSet)) {
                                mType = "song"
                            }
                        }
                    } else if (titleLower.contains("comment") || titleLower.contains("repl")) {
                        val matchCm = activity.comments.find {
                            !isSelfId(it.userId) && abs(NotificationsSyncHelpers.parseIsoMillis(it.createdAt) - rowMs) < 90_000L
                        }
                        if (matchCm != null) {
                            if (mPost.isNullOrBlank()) mPost = matchCm.targetId
                            if (mActor.isNullOrBlank()) mActor = matchCm.userId
                            if (mCid.isNullOrBlank()) mCid = matchCm.id
                            if (mCtxt.isBlank()) mCtxt = matchCm.content
                            if (mType.isNullOrBlank() && NotificationsSyncHelpers.isSongContent(if (matchCm.isSong) "song" else null, matchCm.targetId, songIdSet)) {
                                mType = "song"
                            }
                        }
                    }
                }

                if (mCtxt.isBlank()) {
                    mCtxt = when {
                        !mCid.isNullOrBlank() && commentById[mCid] != null -> commentById[mCid]!!.content
                        !mPost.isNullOrBlank() && !mActor.isNullOrBlank() && latestCommentByKey["${mPost}_${mActor}"] != null -> {
                            val found = latestCommentByKey["${mPost}_${mActor}"]!!
                            if (mCid.isNullOrBlank()) mCid = found.id
                            found.content
                        }
                        else -> NotificationsSyncHelpers.extractQuotedComment(row.message)
                    }
                }

                if (!mActor.isNullOrBlank()) actorIdsToFetch.add(mActor)
                parsedActors.names.filter { !isSelfName(it) }.forEach { actorNamesToLookup.add(it) }
                if (!firstActorName.isNullOrBlank() && !isSelfName(firstActorName)) actorNamesToLookup.add(firstActorName)
                if (!mPost.isNullOrBlank()) {
                    if (NotificationsSyncHelpers.isSongContent(mType, mPost, songIdSet)) songIdsToFetch.add(mPost) else postIdsToFetch.add(mPost)
                }

                row.copy(
                    isRead = row.isRead || row.id in localRead || row.notificationId in localRead,
                    actorId = mActor,
                    actorName = firstActorName,
                    parsedNames = parsedActors.names.filter { !isSelfName(it) },
                    parsedTotalCount = parsedActors.totalCount,
                    postId = mPost,
                    targetType = mType ?: if (NotificationsSyncHelpers.isSongContent(null, mPost, songIdSet)) "song" else "post",
                    commentId = mCid,
                    commentText = mCtxt,
                    isFollow = isFollow
                )
            }

            validFollows.forEach { if (it.followerId.isNotBlank()) actorIdsToFetch.add(it.followerId) }

            // Fetch profiles by IDs and by parsed names, plus verification badges in parallel
            val (idProfiles, nameProfiles) = coroutineScope {
                val idDef = async { fetchProfilesByIds(actorIdsToFetch.toList(), burnedIds) }
                val nmDef = async { fetchProfilesByNames(actorNamesToLookup.toList(), burnedIds) }
                idDef.await() to nmDef.await()
            }

            val allProfileIdsForVerif = (actorIdsToFetch + nameProfiles.values.map { it.userId }).distinct().take(150)
            val verifiedBadgeIds = fetchVerifiedUserIds(allProfileIdsForVerif)

            val profilesMap = mutableMapOf<String, MiniProfile>()
            fun registerProfile(p: MiniProfile) {
                val verified = !p.isBurned && (p.isVerified || p.userId in verifiedBadgeIds || (p.profileId != null && p.profileId in verifiedBadgeIds))
                val merged = p.copy(isVerified = verified)
                profilesMap[merged.userId] = merged
                merged.profileId?.takeIf { it.isNotBlank() }?.let { profilesMap[it] = merged }
                merged.displayName?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }?.let { profilesMap[it] = merged }
                merged.username?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }?.let { profilesMap[it] = merged }
            }
            idProfiles.forEach(::registerProfile)
            nameProfiles.values.forEach(::registerProfile)

            // Finalize DB rows, excluding self-triggered non-verification alerts & burned actors cleanly
            val resolvedDbRows = matchedDbRows.mapNotNull { row ->
                var actorId = row.actorId
                val actorNameLower = row.actorName?.trim()?.lowercase(Locale.ROOT)
                if (actorId.isNullOrBlank() && !actorNameLower.isNullOrBlank()) {
                    actorId = profilesMap[actorNameLower]?.userId
                }
                val isContactRow = Regex("contact|is on banterlore", RegexOption.IGNORE_CASE)
                    .containsMatchIn("${row.title} ${row.message}")
                if ((row.isFollow || isContactRow) && (isSelfId(actorId) || (actorId.isNullOrBlank() && isSelfName(row.actorName)))) {
                    return@mapNotNull null
                }
                if (isSelfId(actorId) && !row.title.contains("verification", ignoreCase = true)) {
                    return@mapNotNull null
                }
                if (row.isFollow && isSelfId(actorId)) actorId = null
                val rawSafeName = if (row.isFollow && isSelfName(row.actorName)) null else row.actorName
                val safeName = if (isContactRow) NotificationsSyncHelpers.cleanContactText(rawSafeName) else rawSafeName
                val profName = actorId?.let { profilesMap[it]?.displayName }
                    ?.takeIf { !NotificationsSyncHelpers.isBadPlaceholderName(it) && !(row.isFollow && isSelfName(it)) }

                row.copy(
                    message = if (isContactRow) NotificationsSyncHelpers.cleanContactText(row.message) else row.message,
                    actorId = actorId,
                    actorName = (profName ?: safeName)?.takeIf { it.isNotBlank() },
                    isContact = isContactRow
                )
            }

            // Build existing-key dedup set just like Notifications-Dy8v7Rjy.js
            val existingKeys = mutableSetOf<String>()
            for (it in resolvedDbRows) {
                val tLow = it.title.lowercase(Locale.ROOT)
                val uLow = it.actionUrl.orEmpty().lowercase(Locale.ROOT)
                if (tLow.contains("verification") || uLow.contains("verification-badge")) existingKeys.add("verif")
                if (tLow.contains("follow")) {
                    NotificationsSyncHelpers.followActorKey(it.actorId, it.actorName)
                        ?.let(existingKeys::add)
                    it.parsedNames.forEach { nm ->
                        NotificationsSyncHelpers.followActorKey(null, nm)?.let(existingKeys::add)
                    }
                }
                if ((tLow.contains("like") || tLow.contains("react")) && !it.postId.isNullOrBlank() && !it.actorId.isNullOrBlank()) {
                    existingKeys.add("like:${it.postId}:${it.actorId}")
                }
                if (tLow.contains("comment") && !it.commentId.isNullOrBlank()) existingKeys.add("comment:${it.commentId}")
                if ((tLow.contains("repost") || tLow.contains("share")) && !it.postId.isNullOrBlank() && !it.actorId.isNullOrBlank()) {
                    existingKeys.add("repost:${it.postId}:${it.actorId}")
                }
            }

            fun resolveName(id: String): String {
                val p = profilesMap[id]
                return when {
                    p != null && !NotificationsSyncHelpers.isBadPlaceholderName(p.displayName) -> p.displayName!!
                    p != null && !NotificationsSyncHelpers.isBadPlaceholderName(p.username) -> "@${p.username}"
                    else -> "Someone"
                }
            }

            val syntheticRows = mutableListOf<RawAlertRecord>()
            val syntheticNowMs = System.currentTimeMillis()

            // Synthetic self verification notice if verified and not already in DB/dismissed
            if (isSelfVerified && "verif" !in existingKeys) {
                val vid = "synth_verif_$baseUid"
                // Stable first-seen stamp: previously a blank granted_at became
                // Instant.now() on every load, pinning an old verified notice
                // unread at the top forever.
                val firstSeenKey = "verif_first_seen_$baseUid"
                var firstSeenMs = prefs.getLong(firstSeenKey, 0L)
                if (firstSeenMs <= 0L && NotificationsSyncHelpers.parseIsoMillis(verifGrantedAt) <= 0L) {
                    firstSeenMs = System.currentTimeMillis()
                    prefs.edit().putLong(firstSeenKey, firstSeenMs).apply()
                }
                val verifCreatedAt = NotificationsSyncHelpers.syntheticVerificationCreatedAt(
                    verifGrantedAt, firstSeenMs, syntheticNowMs
                )
                if (vid !in localDismissed && verifCreatedAt != null) {
                    syntheticRows.add(
                        RawAlertRecord(
                            id = vid,
                            notificationId = vid,
                            title = "Congratulations! You are BanterLore Verified",
                            message = "Congratulations! Your account is officially BanterLore Verified. Tap to see what your verification badge means and how it helps you.",
                            actionUrl = "/notifications#verification-badge-details",
                            isRead = vid in localRead ||
                                (seenAtMs > 0L &&
                                    NotificationsSyncHelpers.parseIsoMillis(verifCreatedAt) in 1L..seenAtMs),
                            createdAt = verifCreatedAt,
                            rawType = "verification",
                            isSynthetic = true
                        )
                    )
                }
            }

            // Synthetic follows
            for (fl in validFollows) {
                if (fl.followerId.isBlank() || isSelfId(fl.followerId)) continue
                if (!NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(fl.createdAt, seenAtMs, syntheticNowMs)) continue
                val fid = "synth_follow_${fl.followerId}"
                val nm = resolveName(fl.followerId)
                val followIdKey = NotificationsSyncHelpers.followActorKey(fl.followerId, null)
                val followNameKey = NotificationsSyncHelpers.followActorKey(null, nm)
                if (fid in localDismissed || followIdKey in existingKeys ||
                    (followNameKey != null && followNameKey in existingKeys)
                ) continue
                followIdKey?.let(existingKeys::add)
                followNameKey?.let(existingKeys::add)
                syntheticRows.add(
                    RawAlertRecord(
                        id = fid,
                        notificationId = fid,
                        title = "New Follower",
                        message = "$nm started following you",
                        actionUrl = "/user/${fl.followerId}",
                        isRead = fid in localRead,
                        createdAt = fl.createdAt.ifBlank { Instant.now().toString() },
                        rawType = "follow",
                        actorId = fl.followerId,
                        actorName = nm,
                        actorAvatarUrl = profilesMap[fl.followerId]?.avatarUrl,
                        isFollow = true,
                        isSynthetic = true
                    )
                )
            }

            // Synthetic likes on user's posts & songs
            for (rx in activity.reactions) {
                val pid = rx.contentId
                if (pid.isBlank() || rx.userId.isBlank() || isSelfId(rx.userId)) continue
                if (!NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(rx.createdAt, seenAtMs, syntheticNowMs)) continue
                val lid = "synth_like_${pid}_${rx.userId}"
                if (lid in localDismissed || "like:$pid:${rx.userId}" in existingKeys) continue
                existingKeys.add("like:$pid:${rx.userId}")
                val nm = resolveName(rx.userId)
                val tp = if (NotificationsSyncHelpers.isSongContent(rx.contentType, pid, songIdSet)) "song" else "post"
                syntheticRows.add(
                    RawAlertRecord(
                        id = lid,
                        notificationId = lid,
                        title = "New Like",
                        message = "$nm liked your $tp",
                        actionUrl = "/post/$pid?type=$tp&actor=${rx.userId}",
                        isRead = lid in localRead,
                        createdAt = rx.createdAt.ifBlank { Instant.now().toString() },
                        rawType = "like",
                        actorId = rx.userId,
                        actorName = nm,
                        actorAvatarUrl = profilesMap[rx.userId]?.avatarUrl,
                        postId = pid,
                        targetType = tp,
                        isSynthetic = true
                    )
                )
            }

            // Synthetic comments on user's posts & songs
            for (cm in activity.comments) {
                val pid = cm.targetId
                if (pid.isBlank() || cm.userId.isBlank() || isSelfId(cm.userId)) continue
                if (!NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(cm.createdAt, seenAtMs, syntheticNowMs)) continue
                val cidKey = cm.id.ifBlank { "${pid}_${cm.userId}_${cm.createdAt}" }
                val sid = "synth_comment_$cidKey"
                if (sid in localDismissed || (cm.id.isNotBlank() && "comment:${cm.id}" in existingKeys)) continue
                if (cm.id.isNotBlank()) existingKeys.add("comment:${cm.id}")
                val nm = resolveName(cm.userId)
                val tp = if (NotificationsSyncHelpers.isSongContent(if (cm.isSong) "song" else null, pid, songIdSet)) "song" else "post"
                val snippet = cm.content.trim().take(180)
                val quotePart = if (snippet.isNotBlank()) ": \"$snippet\"" else ""
                val cidParam = if (cm.id.isNotBlank()) "&comment=${Uri.encode(cm.id)}" else ""
                syntheticRows.add(
                    RawAlertRecord(
                        id = sid,
                        notificationId = sid,
                        title = "New Comment",
                        message = "$nm commented on your $tp$quotePart",
                        actionUrl = "/post/$pid?type=$tp&actor=${cm.userId}$cidParam&openComments=1",
                        isRead = sid in localRead,
                        createdAt = cm.createdAt.ifBlank { Instant.now().toString() },
                        rawType = "comment",
                        actorId = cm.userId,
                        actorName = nm,
                        actorAvatarUrl = profilesMap[cm.userId]?.avatarUrl,
                        postId = pid,
                        targetType = tp,
                        commentId = cm.id.ifBlank { null },
                        commentText = snippet,
                        isSynthetic = true
                    )
                )
            }

            // Synthetic reposts on user's posts & songs
            for (rp in activity.reposts) {
                if (rp.postId.isBlank() || rp.userId.isBlank() || isSelfId(rp.userId)) continue
                if (!NotificationsSyncHelpers.shouldCreateSyntheticActivityNotification(rp.createdAt, seenAtMs, syntheticNowMs)) continue
                val rid = "synth_repost_${rp.postId}_${rp.userId}"
                if (rid in localDismissed || "repost:${rp.postId}:${rp.userId}" in existingKeys) continue
                existingKeys.add("repost:${rp.postId}:${rp.userId}")
                val nm = resolveName(rp.userId)
                val tp = if (NotificationsSyncHelpers.isSongContent(null, rp.postId, songIdSet)) "song" else "post"
                syntheticRows.add(
                    RawAlertRecord(
                        id = rid,
                        notificationId = rid,
                        title = "Post Reposted",
                        message = "$nm reposted your $tp",
                        actionUrl = "/post/${rp.postId}?type=$tp&actor=${rp.userId}",
                        isRead = rid in localRead,
                        createdAt = rp.createdAt.ifBlank { Instant.now().toString() },
                        rawType = "repost",
                        actorId = rp.userId,
                        actorName = nm,
                        actorAvatarUrl = profilesMap[rp.userId]?.avatarUrl,
                        postId = rp.postId,
                        targetType = tp,
                        isSynthetic = true
                    )
                )
            }

            // Merge locally stored push tray notifications (_nativeRows)
            val existingForPushDedup = resolvedDbRows + syntheticRows
            val nativePushRows = loadNativePushRows(
                myIds = myIds,
                localDismissed = localDismissed,
                localRead = localRead,
                seenAtMs = seenAtMs,
                existingAll = existingForPushDedup,
                commentById = commentById
            )

            // Collect any additional post/song IDs from synthetic/native push rows
            for (row in nativePushRows) {
                if (!row.postId.isNullOrBlank()) {
                    if (NotificationsSyncHelpers.isSongContent(row.targetType, row.postId, songIdSet)) songIdsToFetch.add(row.postId)
                    else postIdsToFetch.add(row.postId)
                }
            }

            val rawCombined = (resolvedDbRows + nativePushRows + syntheticRows)
                .filter {
                    !NotificationsSyncHelpers.isRemovedLaughNotif(it.title, it.message, it.rawType) &&
                        !NotificationsSyncHelpers.isRecoveryPhoneNotif(it.title, it.actionUrl) &&
                        NotificationCategory.isVisibleInNotificationCenter(it.rawType, it.title, it.message, it.actionUrl)
                }
                .sortedByDescending { NotificationsSyncHelpers.parseIsoMillis(it.createdAt) }

            // Fetch post/song previews and live stream status in parallel
            val missingPostIds = postIdsToFetch.filter { it !in myPostsMap }.take(60)
            val missingSongIds = songIdsToFetch.filter { it !in mySongsMap }.take(40)

            val liveStreamIds = linkedSetOf<String>()
            val liveHostIds = linkedSetOf<String>()
            for (it in rawCombined) {
                val u = it.actionUrl.orEmpty()
                val tt = "${it.title} ${it.message}".lowercase(Locale.ROOT)
                if (u.contains("/live", ignoreCase = true) || tt.contains("live")) {
                    it.streamId?.takeIf { s -> s.isNotBlank() }?.let(liveStreamIds::add)
                    NotificationsSyncHelpers.extractStreamIdFromUrl(u)?.let(liveStreamIds::add)
                    it.actorId?.takeIf { a -> a.isNotBlank() }?.let(liveHostIds::add)
                }
            }

            val (extraPostsMap, extraSongsMap, liveStatusMap) = coroutineScope {
                val epDef = async { fetchPostPreviews(missingPostIds) }
                val esDef = async { fetchSongPreviews(missingSongIds) }
                val lvDef = async { fetchFreshLiveStatusMap(liveStreamIds.toList(), liveHostIds.toList()) }
                Triple(epDef.await(), esDef.await(), lvDef.await())
            }

            val allPreviews = myPostsMap + mySongsMap + extraPostsMap + extraSongsMap

            // Pre-native grouping (Te)
            val groupedMap = linkedMapOf<String, GroupAccumulator>()
            for (n in rawCombined) {
                val category = NotificationCategory.fromMeta(n.rawType, n.title, n.message, n.actionUrl)
                val postId = n.postId?.takeIf { it.isNotBlank() }
                val cid = n.commentId?.takeIf { it.isNotBlank() }
                val targetType = n.targetType ?: if (NotificationsSyncHelpers.isSongContent(null, postId, songIdSet)) "song" else "post"
                val actorId = n.actorId?.takeIf { it.isNotBlank() }
                val actorName = n.actorName?.takeIf { it.isNotBlank() }
                    ?: NotificationsSyncHelpers.parseGroupedMessageActors(n.message).names.firstOrNull()

                val groupKey = when {
                    (category == NotificationCategory.COMMENT_LIKE || category == NotificationCategory.COMMENT_REPLY) &&
                        (cid != null || postId != null) -> "${category.key}:comment:${cid ?: postId}"
                    category == NotificationCategory.COMMENT && cid != null -> "comment:item:$cid"
                    (category == NotificationCategory.LIKE ||
                        category == NotificationCategory.COMMENT ||
                        category == NotificationCategory.FAVORITE ||
                        category == NotificationCategory.SHARE) && postId != null -> "${category.key}:$targetType:$postId"
                    category == NotificationCategory.FOLLOW && (actorId != null || actorName != null) ->
                        NotificationsSyncHelpers.followActorKey(
                            actorId ?: actorName?.trim()?.lowercase(Locale.ROOT)
                                ?.let { profilesMap[it]?.userId },
                            actorName
                        ) ?: "${category.key}:${n.id}"
                    category == NotificationCategory.MESSAGE && (actorId != null || actorName != null) ->
                        "message:${actorId ?: actorName}"
                    else -> "${category.key}:${n.id}"
                }

                val dbLikeIds = if (category == NotificationCategory.LIKE && postId != null) {
                    likesByPost[postId].orEmpty()
                } else emptyList()
                val dbCommentIds = if (category == NotificationCategory.COMMENT && cid == null && postId != null) {
                    commentsByPost[postId].orEmpty()
                } else emptyList()

                val mergedActors = (listOfNotNull(actorId) + dbLikeIds + dbCommentIds).distinct()
                val mergedNames = (listOfNotNull(actorName) + n.parsedNames).distinct()
                val cText = n.commentText.ifBlank { NotificationsSyncHelpers.extractQuotedComment(n.message) }

                val existing = groupedMap[groupKey]
                if (existing != null) {
                    mergedActors.forEach { if (it !in existing.actorIds) existing.actorIds.add(it) }
                    mergedNames.forEach { if (it !in existing.actorNames) existing.actorNames.add(it) }
                    if (n.parsedTotalCount > existing.totalCount) existing.totalCount = n.parsedTotalCount
                    if (existing.commentId.isNullOrBlank() && !cid.isNullOrBlank()) existing.commentId = cid
                    if (existing.commentText.isBlank() && cText.isNotBlank()) existing.commentText = cText
                    existing.rawIds.add(n.id)
                    existing.rawItems.add(n)
                    if (NotificationsSyncHelpers.parseIsoMillis(n.createdAt) > NotificationsSyncHelpers.parseIsoMillis(existing.latestAt)) {
                        existing.latestAt = n.createdAt
                        if (cText.isNotBlank()) existing.commentText = cText
                    }
                    if (!n.isRead) existing.hasUnread = true
                } else {
                    groupedMap[groupKey] = GroupAccumulator(
                        key = groupKey,
                        category = category,
                        postId = postId,
                        commentId = cid,
                        commentText = cText,
                        targetType = targetType,
                        actorIds = mergedActors.toMutableList(),
                        actorNames = mergedNames.toMutableList(),
                        totalCount = maxOf(n.parsedTotalCount, mergedActors.size, mergedNames.size, 1),
                        rawIds = mutableListOf(n.id),
                        latestAt = n.createdAt,
                        hasUnread = !n.isRead,
                        rawItems = mutableListOf(n)
                    )
                }
            }

            // Build formatted UI items sorted by latestAt desc & excluding muted groups
            val finalItems = groupedMap.values
                .filter { grp ->
                    !NotificationsSyncHelpers.isMutedByRules(
                        category = grp.category,
                        postId = grp.postId,
                        commentId = grp.commentId,
                        actorIds = grp.actorIds,
                        mutes = mutes
                    )
                }
                .sortedByDescending { NotificationsSyncHelpers.parseIsoMillis(it.latestAt) }
                .map { grp ->
                    val primaryRaw = grp.rawItems.first()
                    val header = NotificationsSyncHelpers.formatGroupedHeader(
                        category = grp.category,
                        rawTitle = primaryRaw.title,
                        rawMsg = primaryRaw.message,
                        actionUrl = primaryRaw.actionUrl,
                        rawType = primaryRaw.rawType,
                        actorIds = grp.actorIds,
                        actorNames = grp.actorNames,
                        totalCount = grp.totalCount,
                        targetType = grp.targetType,
                        profilesMap = profilesMap,
                        verifiedIds = verifiedBadgeIds,
                        liveStatusMap = liveStatusMap,
                        rawAvatarUrl = primaryRaw.actorAvatarUrl
                    )

                    val preview = grp.postId?.let { allPreviews[it] }
                    val rawPreviewUrl = grp.rawItems.firstNotNullOfOrNull { it.previewImageUrl }
                    val cleanTitle = NotificationsSyncHelpers.stripEmoji(primaryRaw.title.ifBlank { "BanterLore" })
                    val cleanMessage = NotificationsSyncHelpers.stripEmoji(primaryRaw.message)
                    val sid = primaryRaw.streamId ?: NotificationsSyncHelpers.extractStreamIdFromUrl(primaryRaw.actionUrl)
                    val isCommentReplyEligible = grp.category == NotificationCategory.COMMENT || grp.category == NotificationCategory.COMMENT_REPLY
                    val replyPreview = repliedMap[grp.key] ?: grp.rawIds.firstNotNullOfOrNull { repliedMap[it] }
                    val firstActorId = header.actorId ?: grp.actorIds.firstOrNull()

                    NativeNotificationItem(
                        id = grp.key,
                        notificationId = primaryRaw.notificationId,
                        title = cleanTitle,
                        message = cleanMessage,
                        actionUrl = primaryRaw.actionUrl,
                        isRead = !grp.hasUnread,
                        createdAt = grp.latestAt,
                        category = grp.category,
                        headerActorPart = header.displayName,
                        suffixText = header.suffix,
                        commentText = grp.commentText.takeIf { it.isNotBlank() },
                        replyPreviewText = replyPreview,
                        actorId = firstActorId,
                        actorIds = grp.actorIds.toList(),
                        actorName = header.displayName,
                        primaryActorName = header.primaryActorName,
                        actorHandle = firstActorId?.let { profilesMap[it]?.username },
                        actorAvatarUrl = header.avatarUrl,
                        actorVerified = header.isVerified,
                        postId = grp.postId,
                        targetType = preview?.let { if (it.isSong) "song" else grp.targetType } ?: grp.targetType,
                        commentId = grp.commentId,
                        previewImageUrl = preview?.mediaUrl ?: rawPreviewUrl,
                        previewCaption = preview?.caption,
                        previewIsVideo = preview?.isVideo == true,
                        streamId = sid,
                        isLiveNow = header.isStillLive,
                        isOfficialNotice = header.isOfficialBanterLore,
                        isVerificationNotice = header.isOfficialBanterLore && (
                            cleanTitle.contains("verif", ignoreCase = true) ||
                                primaryRaw.actionUrl.orEmpty().contains("verification-badge", ignoreCase = true)
                            ),
                        isSynthetic = grp.rawItems.all { it.isSynthetic },
                        canReplyInline = isCommentReplyEligible && !grp.postId.isNullOrBlank(),
                        repliedOnce = !replyPreview.isNullOrBlank(),
                        isFollowingBack = firstActorId?.let { it in myFollowingSet } == true,
                        groupedCount = grp.totalCount,
                        rawIds = grp.rawIds.distinct()
                    )
                }

            val followersTab = finalItems.filter { it.category == NotificationCategory.FOLLOW }
            val activityTab = finalItems.filter { it.category != NotificationCategory.FOLLOW }

            if (!api.isAuthenticated() || api.currentUserId() != baseUid) {
                return@withContext Result.failure(IllegalStateException("Account changed while notifications were loading. Please refresh."))
            }

            val readyState = NotificationsUiState.Ready(
                activity = activityTab,
                followers = followersTab,
                mutes = mutes
            )
            saveCache(readyState)
            Result.success(readyState)
        } catch (e: Exception) {
            Result.failure(IllegalStateException(e.message ?: "Failed to sync notifications."))
        }
    }

    fun findOfficialNoticeById(
        items: List<NativeNotificationItem>,
        detailId: String,
        ctaOverride: String?
    ): OfficialNoticeDetail? {
        val matched = items.find { it.id == detailId || detailId in it.rawIds || it.notificationId == detailId }
        if (matched != null) {
            val url = ctaOverride?.takeIf { it.isNotBlank() } ?: matched.actionUrl
            return OfficialNoticeDetail(
                id = matched.id,
                title = matched.title.ifBlank { "BanterLore Notice" },
                message = matched.message.ifBlank { "Official notice from BanterLore." },
                createdAt = matched.createdAt,
                actionUrl = url,
                isVerification = matched.isVerificationNotice ||
                    matched.title.contains("verif", ignoreCase = true) ||
                    url.orEmpty().contains("verification-badge", ignoreCase = true)
            )
        }

        // Fallback lookup in NotificationHelper local push store (when deep-linked directly from OS push shade)
        val storedJson = runCatching { NotificationHelper.getStoredNotificationsJson(context) }.getOrNull() ?: "[]"
        val arr = NativeSupabaseApi.parseJsonArray(storedJson)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.clean("id") == detailId) {
                val title = NotificationsSyncHelpers.stripEmoji(o.clean("title").ifBlank { "BanterLore Notice" })
                val msg = NotificationsSyncHelpers.stripEmoji(o.clean("message"))
                val url = ctaOverride?.takeIf { it.isNotBlank() } ?: o.clean("action_url").ifBlank { o.clean("route") }
                val ts = o.clean("created_at").ifBlank { Instant.now().toString() }
                return OfficialNoticeDetail(
                    id = detailId,
                    title = title,
                    message = msg.ifBlank { "Official notice from BanterLore." },
                    createdAt = ts,
                    actionUrl = url.ifBlank { "/notifications" },
                    isVerification = title.contains("verif", ignoreCase = true) || url.contains("verification-badge", ignoreCase = true)
                )
            }
        }
        return null
    }

    suspend fun fetchFreshLiveStreamJson(item: NativeNotificationItem): String? = withContext(Dispatchers.IO) {
        val sid = item.streamId ?: NotificationsSyncHelpers.extractStreamIdFromUrl(item.actionUrl)
        val hostId = item.actorId
        val now = System.currentTimeMillis()
        try {
            if (!sid.isNullOrBlank()) {
                val res = api.get("streams?select=*&or=(id.eq.${api.enc(sid)},stream_key.eq.${api.enc(sid)})&limit=1")
                if (res.ok) {
                    val obj = NativeSupabaseApi.parseJsonArray(res.body).optJSONObject(0)
                    if (obj != null && obj.optBoolean("is_live", false)) {
                        val ts = maxOf(
                            NotificationsSyncHelpers.parseIsoMillis(obj.clean("updated_at")),
                            NotificationsSyncHelpers.parseIsoMillis(obj.clean("created_at"))
                        )
                        if (ts > 0L && (now - ts) <= 180_000L) return@withContext obj.toString()
                    }
                }
            }
            if (!hostId.isNullOrBlank()) {
                val res = api.get("streams?select=*&user_id=eq.${api.enc(hostId)}&is_live=eq.true&order=updated_at.desc&limit=1")
                if (res.ok) {
                    val obj = NativeSupabaseApi.parseJsonArray(res.body).optJSONObject(0)
                    if (obj != null && obj.optBoolean("is_live", false)) {
                        val ts = maxOf(
                            NotificationsSyncHelpers.parseIsoMillis(obj.clean("updated_at")),
                            NotificationsSyncHelpers.parseIsoMillis(obj.clean("created_at"))
                        )
                        if (ts > 0L && (now - ts) <= 180_000L) return@withContext obj.toString()
                    }
                }
            }
        } catch (_: Exception) {}
        null
    }

    suspend fun markSingleRead(item: NativeNotificationItem) = withContext(Dispatchers.IO) {
        val allIds = (item.rawIds + item.id + item.notificationId).distinct()
        // Optimistic local receipt first so a refresh cannot resurrect unread.
        addToStringSet(readPrefsKey(), allIds)
        val dbIds = item.rawIds.filter {
            it.isNotBlank() && !it.startsWith("synth_") && !it.startsWith("push_") && !it.startsWith("contact_") && !it.startsWith("notif_")
        }

        // Server state is authoritative. Do not mark a database-backed alert locally
        // as read unless its user_notifications update succeeds.
        if (dbIds.isNotEmpty()) {
            if (!api.isAuthenticated()) return@withContext
            val uid = api.currentUserId() ?: return@withContext
            val myIds = (api.getMyAllIds() + uid).distinct()
            val filter = NotificationsSyncHelpers.buildReadUpdateFilter(myIds, dbIds)
                ?: return@withContext
            val response = api.patch(
                "user_notifications?$filter",
                JSONObject().put("is_read", true),
                prefer = "return=minimal"
            )
            if (!response.ok) return@withContext
        }

        val localOnlyIds = allIds.filter {
            it.startsWith("synth_") || it.startsWith("push_") ||
                it.startsWith("contact_") || it.startsWith("notif_")
        }
        if (dbIds.isEmpty() || localOnlyIds.isNotEmpty()) {
            addToStringSet(readPrefsKey(), localOnlyIds)
        }
        allIds.forEach { rid ->
            if (!rid.startsWith("synth_")) {
                runCatching { NotificationHelper.markNotificationAsRead(context, rid) }
            }
        }
    }

    suspend fun markAllRead(allItems: List<NativeNotificationItem>): Result<Unit> = withContext(Dispatchers.IO) {
        if (!api.isAuthenticated()) {
            return@withContext Result.failure(IllegalStateException("Sign in to update notification read state."))
        }
        val uid = api.currentUserId()
            ?: return@withContext Result.failure(IllegalStateException("Your session is no longer available."))
        val myIds = (api.getMyAllIds() + uid).distinct()
        if (myIds.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Could not resolve the notification recipient."))
        }

        // Instant optimistic local state FIRST (read ids incl. DB rows, seen
        // watermark, tray clear, cache). The screen already flipped its UI;
        // this makes the flip survive refresh/reopen even if the patch lags.
        val ids = allItems.flatMap { it.rawIds + it.id + it.notificationId }.distinct()
        addToStringSet(readPrefsKey(), ids)
        prefs.edit().putLong(seenAtPrefsKey(), System.currentTimeMillis() + 5_000L).apply()
        runCatching { NotificationHelper.markAllNotificationsAsRead(context) }
        loadCached()?.let { cached ->
            saveCache(cached.copy(
                activity = cached.activity.map { it.copy(isRead = true) },
                followers = cached.followers.map { it.copy(isRead = true) }
            ))
        }

        val res = api.patch(
            "user_notifications?user_id=in.(${myIds.joinToString(",")})&is_read=eq.false",
            JSONObject().put("is_read", true),
            prefer = "return=minimal"
        )
        if (!res.ok) {
            // Keep the optimistic state; retry the server patch on next load.
            prefs.edit().putBoolean("pending_mark_all_$uid", true).apply()
            return@withContext Result.failure(IllegalStateException("Could not mark all notifications read."))
        }
        prefs.edit().remove("pending_mark_all_$uid").apply()
        Result.success(Unit)
    }

    suspend fun hideNotification(item: NativeNotificationItem) = withContext(Dispatchers.IO) {
        val ids = (item.rawIds + item.id).distinct()
        addToStringSet(hiddenPrefsKey(), ids)
        ids.forEach { rid ->
            runCatching { NotificationHelper.deleteStoredNotification(context, rid) }
        }
        val dbIds = item.rawIds.filter {
            it.isNotBlank() && !it.startsWith("synth_") && !it.startsWith("push_") && !it.startsWith("contact_") && !it.startsWith("notif_")
        }
        val uid = api.currentUserId()
        if (dbIds.isNotEmpty() && !uid.isNullOrBlank() && api.isAuthenticated()) {
            val myIds = api.getMyAllIds().ifEmpty { listOf(uid) }
            api.delete("user_notifications?user_id=in.(${myIds.joinToString(",")})&id=in.(${dbIds.joinToString(",")})")
        }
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

    suspend fun replyToComment(item: NativeNotificationItem, replyText: String): Result<String> = withContext(Dispatchers.IO) {
        val clean = replyText.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalStateException("Write a reply first."))
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Please sign in first."))
        val postId = item.postId ?: return@withContext Result.failure(IllegalStateException("Target post missing."))

        val token = api.currentToken()
        val resolvedPid = runCatching { SupabaseClient.resolveProfileId(uid, token, context) }.getOrNull()
        val uidCandidates = listOfNotNull(resolvedPid, uid).distinct()
        val targetCols = if (item.targetType == "song") {
            listOf("song_id", "media_id", "post_id")
        } else {
            listOf("post_id", "media_id")
        }

        var insertedId: String? = null
        var lastError = ""
        outer@ for (col in targetCols) {
            for (parentOpt in listOfNotNull(item.commentId?.takeIf { it.isNotBlank() }, "").ifEmpty { listOf("") }) {
                val parentVal = parentOpt.takeIf { it.isNotBlank() }
                var advanceToNextCol = false
                for (uidCand in uidCandidates) {
                    val payload = JSONObject().apply {
                        put("user_id", uidCand)
                        put("content", clean)
                        put(col, postId)
                        if (col != "post_id") put("post_id", JSONObject.NULL)
                        if (parentVal != null) put("parent_id", parentVal)
                    }
                    val res = SupabaseClient.insertRowDetailed(context, "comments", payload, token)
                    if (res.data != null) {
                        insertedId = res.data.optString("id", "").takeIf { it.isNotBlank() }
                        break@outer
                    }
                    lastError = res.errorBody
                    val isMissingCol = lastError.contains("PGRST204") ||
                        lastError.contains("42703") ||
                        lastError.contains("column", ignoreCase = true)
                    val isUserFkErr = lastError.contains("comments_user_id_fkey", ignoreCase = true)
                    val isParentFkErr = lastError.contains("parent_id", ignoreCase = true)
                    val isTargetFkErr = (lastError.contains("23503") || lastError.contains("foreign key", ignoreCase = true)) && !isUserFkErr && !isParentFkErr
                    if (isMissingCol || isTargetFkErr) {
                        advanceToNextCol = true
                        break
                    }
                    if (!isUserFkErr && !isParentFkErr && lastError.isBlank()) break
                }
                if (advanceToNextCol) break
            }
        }

        if (insertedId == null && lastError.isNotBlank()) {
            val userMsg = when {
                item.targetType == "song" && (lastError.contains("PGRST204") || lastError.contains("comments_post_id_fkey")) ->
                    "Comments on songs require the database update (see migration)."
                else -> NativeSupabaseApi.extractErrorMessage(lastError, "Could not post reply.")
            }
            return@withContext Result.failure(IllegalStateException(userMsg))
        }

        saveReplyPreview(item.id, item.notificationId, clean)
        markSingleRead(item)

        val recipientId = item.actorIds.firstOrNull { !it.isNullOrBlank() && it != uid } ?: item.actorId?.takeIf { it != uid }
        if (!recipientId.isNullOrBlank()) {
            try {
                val qsType = if (item.targetType == "song") "song" else "post"
                val cid = insertedId ?: item.commentId.orEmpty()
                val route = "/post/$postId?type=$qsType" +
                    (if (cid.isNotBlank()) "&comment=${Uri.encode(cid)}" else "") +
                    "&openComments=1"
                val myLabel = SupabaseClient.currentUserName?.takeIf {
                    !NotificationsSyncHelpers.isBadPlaceholderName(it)
                } ?: "Someone"
                api.invokeEdgeFunction(
                    "send-notification",
                    JSONObject()
                        .put("title", "Comment Replies")
                        .put("message", "$myLabel replied to your comment: \"${clean.take(110)}\"")
                        .put("targetType", "specific")
                        .put("targetUserIds", JSONArray().put(recipientId))
                        .put("actionUrl", route)
                        .put("eventType", "comment_reply")
                        .put("eventId", cid.ifBlank { postId })
                        .put("dispatchFcm", true)
                )
            } catch (_: Exception) {}
        }
        Result.success(clean)
    }

    suspend fun muteTarget(
        muteType: String,
        targetId: String,
        reason: String,
        itemToDismiss: NativeNotificationItem? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required."))
        val cleanType = muteType.lowercase(Locale.ROOT).trim()
        val cleanTarget = targetId.trim()
        if (cleanTarget.isBlank()) return@withContext Result.failure(IllegalStateException("Nothing to mute."))

        // Update local native mutes mirror immediately (just like saveLocalMutes)
        val existingLocal = NotificationsSyncHelpers.parseLocalMutesJson(NotificationHelper.getNotificationMutesJson(context))
        val newEntry = NotificationMuteItem(
            muteType = cleanType,
            targetId = cleanTarget,
            reason = reason.ifBlank { cleanTarget },
            createdAt = Instant.now().toString()
        )
        val mergedLocal = listOf(newEntry) + existingLocal.filterNot {
            it.muteType.equals(cleanType, true) && it.targetId == cleanTarget
        }
        runCatching {
            NotificationHelper.setNotificationMutesJson(context, NotificationsSyncHelpers.mergeMutesJson(mergedLocal))
        }

        if (itemToDismiss != null) {
            hideNotification(itemToDismiss)
        }

        val rpcRes = api.rpc(
            "mute_notification_target",
            JSONObject()
                .put("p_mute_type", cleanType)
                .put("p_target_id", cleanTarget)
                .put("p_reason", reason.ifBlank { cleanTarget })
        )
        if (rpcRes.ok) return@withContext Result.success(Unit)

        val upsertRes = api.post(
            "user_notification_mutes?on_conflict=user_id,mute_type,target_id",
            JSONObject()
                .put("user_id", uid)
                .put("mute_type", cleanType)
                .put("target_id", cleanTarget)
                .put("reason", reason.ifBlank { cleanTarget }),
            prefer = "resolution=merge-duplicates,return=minimal"
        )
        if (upsertRes.ok) Result.success(Unit) else Result.success(Unit) // Local mute always applies immediately
    }

    suspend fun unmuteTarget(muteType: String, targetId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = api.currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required."))
        val cleanType = muteType.lowercase(Locale.ROOT).trim()
        val cleanTarget = targetId.trim()

        val existingLocal = NotificationsSyncHelpers.parseLocalMutesJson(NotificationHelper.getNotificationMutesJson(context))
        val nextLocal = existingLocal.filterNot {
            it.muteType.equals(cleanType, true) && it.targetId == cleanTarget
        }
        runCatching {
            NotificationHelper.setNotificationMutesJson(context, NotificationsSyncHelpers.mergeMutesJson(nextLocal))
        }

        val rpcRes = api.rpc(
            "unmute_notification_target",
            JSONObject()
                .put("p_mute_type", cleanType)
                .put("p_target_id", cleanTarget)
        )
        if (rpcRes.ok) return@withContext Result.success(Unit)
        api.delete(
            "user_notification_mutes?user_id=eq.$uid&mute_type=eq.${api.enc(cleanType)}&target_id=eq.${api.enc(cleanTarget)}"
        )
        Result.success(Unit)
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

    private fun loadNativePushRows(
        myIds: Set<String>,
        localDismissed: Set<String>,
        localRead: Set<String>,
        seenAtMs: Long,
        existingAll: List<RawAlertRecord>,
        commentById: Map<String, CommentSnippet>
    ): List<RawAlertRecord> {
        val storedJson = runCatching { NotificationHelper.getStoredNotificationsJson(context) }.getOrNull() ?: return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(storedJson)
        val out = mutableListOf<RawAlertRecord>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val id = p.clean("id")
            if (id.isBlank() || id in localDismissed) continue
            val pUid = p.clean("targetUserId").ifBlank { p.clean("user_id") }
            if (pUid.isNotBlank() && pUid !in myIds) continue

            val rt = p.clean("action_url").ifBlank { p.clean("route") }.ifBlank { "/notifications" }
            val tp = p.clean("type").lowercase(Locale.ROOT)
            // Keep OS push records stored locally; the shared Notification Center filter excludes message events.
            val title = p.clean("title").ifBlank { "BanterLore" }
            val msg = p.clean("message")
            if (NotificationsSyncHelpers.isRemovedLaughNotif(title, msg, tp)) continue
            if (NotificationsSyncHelpers.isRecoveryPhoneNotif(title, rt)) continue

            val tsIso = p.clean("created_at").ifBlank { Instant.now().toString() }
            val pTs = NotificationsSyncHelpers.parseIsoMillis(tsIso)
            val pTitleLow = title.lowercase(Locale.ROOT).trim()
            val pPostId = NotificationsSyncHelpers.extractPostIdFromUrl(rt)
            val pCommentId = NotificationsSyncHelpers.extractCommentIdFromUrl(rt)
            val pActorId = NotificationsSyncHelpers.extractActorIdFromUrl(rt)
            val pStreamId = NotificationsSyncHelpers.extractStreamIdFromUrl(rt)
            val cid = pCommentId
            val cTxt = (cid?.let { commentById[it]?.content } ?: NotificationsSyncHelpers.extractQuotedComment(msg))
            val isRead = p.optBoolean("is_read", false) ||
                p.optBoolean("read", false) ||
                id in localRead ||
                (seenAtMs > 0L && pTs in 1L..seenAtMs)
            val candidate = RawAlertRecord(
                id = id,
                notificationId = p.clean("server_notification_id").ifBlank { p.clean("notification_id").ifBlank { id } },
                title = title,
                message = msg,
                actionUrl = rt,
                isRead = isRead,
                createdAt = tsIso,
                rawType = tp,
                actorId = pActorId,
                actorAvatarUrl = p.clean("actor_avatar_url")
                    .ifBlank { p.clean("imageUrl").ifBlank { p.clean("image_url") } }
                    .ifBlank { null },
                postId = pPostId,
                targetType = NotificationsSyncHelpers.extractTargetTypeFromUrl(rt),
                commentId = cid,
                commentText = cTxt,
                streamId = pStreamId,
                isFollow = tp.contains("follow"),
                previewImageUrl = p.clean("post_thumbnail_url").ifBlank { null }
            )
            val duplicate = existingAll.any { ex ->
                // Same follower via push + DB/synthetic row is one alert, even
                // when titles/types/routes differ between the two deliveries.
                val followDup = pActorId != null && ex.actorId == pActorId &&
                    (tp.contains("follow") || ex.isFollow ||
                        ex.title.contains("follow", ignoreCase = true))
                if (followDup) return@any true
                val eTitle = ex.title.lowercase(Locale.ROOT).trim()
                val eRoute = ex.actionUrl.orEmpty().trim()
                val eTs = NotificationsSyncHelpers.parseIsoMillis(ex.createdAt)
                val closeInTime = abs(eTs - pTs) < 300_000L
                val sameEvent = tp.isNotBlank() && ex.rawType.equals(tp, ignoreCase = true) && closeInTime && (
                    (pPostId != null && ex.postId == pPostId) ||
                        (pCommentId != null && ex.commentId == pCommentId) ||
                        (pActorId != null && ex.actorId == pActorId) ||
                        (pStreamId != null && ex.streamId == pStreamId)
                    )
                (eTitle == pTitleLow && closeInTime) ||
                    (rt.isNotBlank() && rt != "/notifications" && eRoute == rt && closeInTime) ||
                    sameEvent
            }
            if (NotificationsSyncHelpers.isDuplicatePushEvent(candidate, existingAll) || duplicate) continue
            out.add(candidate)
        }
        return out
    }

    private suspend fun fetchSelfProfiles(ids: List<String>): SelfProfileInfo {
        if (ids.isEmpty()) return SelfProfileInfo(emptySet(), emptyList(), false)
        val filter = ids.joinToString(",") { "user_id.eq.$it,id.eq.$it" }
        val res = api.get("profiles?select=id,user_id,display_name,username,is_verified&or=($filter)&limit=5")
        val collectedIds = linkedSetOf<String>()
        val names = mutableListOf<String>()
        var verified = false
        if (res.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(res.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                o.clean("id").takeIf { it.isNotBlank() }?.let(collectedIds::add)
                o.clean("user_id").takeIf { it.isNotBlank() }?.let(collectedIds::add)
                o.clean("display_name").takeIf { it.isNotBlank() }?.let(names::add)
                o.clean("username").takeIf { it.isNotBlank() }?.let {
                    names.add(it)
                    names.add("@$it")
                }
                if (o.optBoolean("is_verified", false)) verified = true
            }
        }
        if (collectedIds.size <= 1 && ids.isNotEmpty()) {
            val rpc = api.rpc("get_public_profile", JSONObject().put("_user_id", ids.first()))
            if (rpc.ok) {
                val obj = NativeSupabaseApi.parseJsonArray(rpc.body).optJSONObject(0)
                    ?: runCatching { JSONObject(rpc.body) }.getOrNull()
                if (obj != null) {
                    obj.clean("id").takeIf { it.isNotBlank() }?.let(collectedIds::add)
                    obj.clean("user_id").takeIf { it.isNotBlank() }?.let(collectedIds::add)
                    obj.clean("display_name").takeIf { it.isNotBlank() }?.let(names::add)
                    obj.clean("username").takeIf { it.isNotBlank() }?.let(names::add)
                    if (obj.optBoolean("is_verified", false)) verified = true
                }
            }
        }
        return SelfProfileInfo(collectedIds, names, verified)
    }

    private suspend fun fetchSelfVerificationRows(ids: List<String>): List<VerifRow> {
        if (ids.isEmpty()) return emptyList()
        val res = api.get("verification_badges?select=id,user_id,granted_at&user_id=in.(${ids.joinToString(",")})&limit=2")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            VerifRow(o.clean("user_id"), o.clean("granted_at"))
        }
    }

    private suspend fun fetchBurnedUserIds(): Set<String> {
        val res = api.get("burned_users?select=user_id&status=eq.burned&limit=200")
        if (!res.ok) return emptySet()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.clean("user_id")?.takeIf { it.isNotBlank() }
        }.toSet()
    }

    private suspend fun fetchUserNotifications(inClause: String, limit: Int = 60): List<RawAlertRecord> {
        val fullRes = api.get(
            "user_notifications?select=id,user_id,notification_id,is_read,personalized_message,created_at," +
                "notifications(id,title,message,action_url,event_type,event_id,sender_id)" +
                "&user_id=in.($inClause)&order=created_at.desc&limit=$limit"
        )
        val res = if (fullRes.ok) fullRes else api.get(
            "user_notifications?select=id,user_id,notification_id,is_read,personalized_message,created_at," +
                "notifications(id,title,message,action_url)" +
                "&user_id=in.($inClause)&order=created_at.desc&limit=$limit"
        )
        if (!res.ok) {
            android.util.Log.w("BanterLoreAlerts", "user_notifications fetch failed HTTP ${res.code}: ${res.body.take(240)}")
            return emptyList()
        }
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        val list = mutableListOf<RawAlertRecord>()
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

            val extractedPostId = NotificationsSyncHelpers.extractPostIdFromUrl(actionUrl)
                ?: if (eventType in setOf("like", "comment", "repost", "banter_share")) eventId else null
            val extractedStreamId = NotificationsSyncHelpers.extractStreamIdFromUrl(actionUrl)
                ?: if (eventType == "live_started" || eventType == "live") eventId else null

            list.add(
                RawAlertRecord(
                    id = id,
                    notificationId = notifId,
                    title = title,
                    message = msg,
                    actionUrl = actionUrl,
                    isRead = row.optBoolean("is_read", false),
                    createdAt = row.clean("created_at").ifBlank { Instant.now().toString() },
                    rawType = eventType,
                    actorId = senderId ?: NotificationsSyncHelpers.extractActorIdFromUrl(actionUrl),
                    postId = extractedPostId,
                    targetType = NotificationsSyncHelpers.extractTargetTypeFromUrl(actionUrl),
                    commentId = NotificationsSyncHelpers.extractCommentIdFromUrl(actionUrl),
                    streamId = extractedStreamId
                )
            )
        }
        return list
    }

    private suspend fun fetchRecentFollowers(inClause: String): List<FollowRow> {
        val res = api.get("follows?select=follower_id,created_at&following_id=in.($inClause)&order=created_at.desc&limit=100")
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
        val local = NotificationsSyncHelpers.parseLocalMutesJson(NotificationHelper.getNotificationMutesJson(context))
        val rpcRes = api.rpc("get_user_notification_mutes")
        val arr = if (rpcRes.ok) {
            NativeSupabaseApi.parseJsonArray(rpcRes.body)
        } else {
            val tbl = api.get("user_notification_mutes?select=mute_type,target_id,reason,created_at&user_id=eq.$uid&order=created_at.desc")
            if (tbl.ok) NativeSupabaseApi.parseJsonArray(tbl.body) else JSONArray()
        }

        val mergedMap = linkedMapOf<String, NotificationMuteItem>()
        for (m in local) {
            mergedMap["${m.muteType.lowercase()}:${m.targetId}"] = m
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val mType = o.clean("mute_type").lowercase(Locale.ROOT)
            val tId = o.clean("target_id")
            if (mType.isBlank() || tId.isBlank()) continue
            val item = NotificationMuteItem(
                muteType = mType,
                targetId = tId,
                reason = o.clean("reason").ifBlank { "$mType: $tId" },
                createdAt = o.clean("created_at")
            )
            mergedMap["$mType:$tId"] = item
        }
        val merged = mergedMap.values.toList()
        runCatching {
            NotificationHelper.setNotificationMutesJson(context, NotificationsSyncHelpers.mergeMutesJson(merged))
        }
        return merged
    }

    private suspend fun fetchMyPostsMap(inClause: String): Map<String, ContentPreview> {
        val res = api.get("user_posts?select=id,media_url,media_urls,post_type,caption,bg_color&user_id=in.($inClause)&order=created_at.desc&limit=60")
        if (!res.ok) return emptyMap()
        return parsePostPreviews(res.body)
    }

    private suspend fun fetchMySongsMap(inClause: String): Map<String, ContentPreview> {
        val res = api.get("posted_songs?select=id,title,caption,image_url,audio_url&user_id=in.($inClause)&order=created_at.desc&limit=40")
        if (!res.ok) return emptyMap()
        return parseSongPreviews(res.body)
    }

    private suspend fun fetchPostPreviews(ids: List<String>): Map<String, ContentPreview> {
        if (ids.isEmpty()) return emptyMap()
        val res = api.get("user_posts?select=id,media_url,media_urls,post_type,caption,bg_color&id=in.(${ids.joinToString(",")})")
        return if (res.ok) parsePostPreviews(res.body) else emptyMap()
    }

    private suspend fun fetchSongPreviews(ids: List<String>): Map<String, ContentPreview> {
        if (ids.isEmpty()) return emptyMap()
        val res = api.get("posted_songs?select=id,title,caption,image_url,audio_url&id=in.(${ids.joinToString(",")})")
        return if (res.ok) parseSongPreviews(res.body) else emptyMap()
    }

    private suspend fun fetchFreshLiveStatusMap(streamIds: List<String>, hostIds: List<String>): Map<String, Boolean> = coroutineScope {
        if (streamIds.isEmpty() && hostIds.isEmpty()) return@coroutineScope emptyMap()
        val out = mutableMapOf<String, Boolean>()
        val now = System.currentTimeMillis()
        fun ingest(body: String) {
            val arr = NativeSupabaseApi.parseJsonArray(body)
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (!r.optBoolean("is_live", false)) continue
                val ts = maxOf(
                    NotificationsSyncHelpers.parseIsoMillis(r.clean("updated_at")),
                    NotificationsSyncHelpers.parseIsoMillis(r.clean("created_at"))
                )
                if (ts > 0L && (now - ts) <= 180_000L) {
                    r.clean("id").takeIf { it.isNotBlank() }?.let { out["s:$it"] = true }
                    r.clean("stream_key").takeIf { it.isNotBlank() }?.let { out["s:$it"] = true }
                    r.clean("user_id").takeIf { it.isNotBlank() }?.let { out["u:$it"] = true }
                }
            }
        }
        val byStreamDef = async {
            if (streamIds.isEmpty()) null else {
                val inc = streamIds.distinct().take(40).joinToString(",")
                api.get("streams?select=id,stream_key,user_id,is_live,updated_at,created_at&id=in.($inc)")
            }
        }
        val byHostDef = async {
            if (hostIds.isEmpty()) null else {
                val inc = hostIds.distinct().take(40).joinToString(",")
                api.get("streams?select=id,stream_key,user_id,is_live,updated_at,created_at&is_live=eq.true&user_id=in.($inc)")
            }
        }
        byStreamDef.await()?.takeIf { it.ok }?.let { ingest(it.body) }
        byHostDef.await()?.takeIf { it.ok }?.let { ingest(it.body) }
        out
    }

    private suspend fun fetchProfilesByIds(ids: List<String>, burnedIds: Set<String>): List<MiniProfile> {
        if (ids.isEmpty()) return emptyList()
        val inc = ids.distinct().take(120).joinToString(",")
        val res = api.get("profiles?select=id,user_id,username,display_name,avatar_url,is_verified&or=(user_id.in.($inc),id.in.($inc))")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val uid = o.clean("user_id").ifBlank { o.clean("id") }
            if (uid.isBlank()) return@mapNotNull null
            val burned = uid in burnedIds
            MiniProfile(
                userId = uid,
                profileId = o.clean("id").ifBlank { null },
                displayName = if (burned) "User unavailable" else o.clean("display_name").ifBlank { null },
                username = if (burned) null else o.clean("username").ifBlank { null },
                avatarUrl = if (burned) null else o.clean("avatar_url").ifBlank { null },
                isVerified = !burned && o.optBoolean("is_verified", false),
                isBurned = burned
            )
        }
    }

    private suspend fun fetchProfilesByNames(names: List<String>, burnedIds: Set<String>): Map<String, MiniProfile> {
        val cleanNames = names.map { it.trim() }.filter { it.isNotBlank() && !NotificationsSyncHelpers.isBadPlaceholderName(it) }.distinct().take(40)
        if (cleanNames.isEmpty()) return emptyMap()
        val encodedIn = cleanNames.joinToString(",") { "\"${it.replace("\"", "")}\"" }
        val (byDisp, byUser) = coroutineScope {
            val dDef = async { api.get("profiles?select=id,user_id,username,display_name,avatar_url,is_verified&display_name=in.(${api.enc(encodedIn)})") }
            val uDef = async { api.get("profiles?select=id,user_id,username,display_name,avatar_url,is_verified&username=in.(${api.enc(encodedIn)})") }
            dDef.await() to uDef.await()
        }
        val out = mutableMapOf<String, MiniProfile>()
        fun ingest(body: String) {
            val arr = NativeSupabaseApi.parseJsonArray(body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uid = o.clean("user_id").ifBlank { o.clean("id") }
                if (uid.isBlank()) continue
                val burned = uid in burnedIds
                val p = MiniProfile(
                    userId = uid,
                    profileId = o.clean("id").ifBlank { null },
                    displayName = if (burned) "User unavailable" else o.clean("display_name").ifBlank { null },
                    username = if (burned) null else o.clean("username").ifBlank { null },
                    avatarUrl = if (burned) null else o.clean("avatar_url").ifBlank { null },
                    isVerified = !burned && o.optBoolean("is_verified", false),
                    isBurned = burned
                )
                p.displayName?.trim()?.lowercase(Locale.ROOT)?.let { out[it] = p }
                p.username?.trim()?.lowercase(Locale.ROOT)?.let { out[it] = p }
            }
        }
        if (byDisp.ok) ingest(byDisp.body)
        if (byUser.ok) ingest(byUser.body)
        return out
    }

    private suspend fun fetchVerifiedUserIds(userIds: List<String>): Set<String> {
        if (userIds.isEmpty()) return emptySet()
        val inc = userIds.distinct().take(120).joinToString(",")
        val res = api.get("verification_badges?select=user_id&user_id=in.($inc)")
        if (!res.ok) return emptySet()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.clean("user_id")?.takeIf { it.isNotBlank() }
        }.toSet()
    }

    private suspend fun fetchContentActivityRows(contentIds: List<String>): ActivityBundle = coroutineScope {
        val inc = contentIds.joinToString(",")
        val likesDef = async {
            api.get(
                "reactions?select=id,user_id,post_id,content_id,content_type,created_at" +
                    "&or=(content_id.in.($inc),post_id.in.($inc))&order=created_at.desc&limit=250"
            )
        }
        val commentsDef = async {
            val withSongId = api.get(
                "comments?select=id,user_id,post_id,media_id,song_id,content,created_at" +
                    "&or=(post_id.in.($inc),media_id.in.($inc),song_id.in.($inc))&order=created_at.desc&limit=200"
            )
            if (withSongId.ok) withSongId else {
                api.get(
                    "comments?select=id,user_id,post_id,media_id,content,created_at" +
                        "&or=(post_id.in.($inc),media_id.in.($inc))&order=created_at.desc&limit=200"
                )
            }
        }
        val repostsDef = async {
            api.get("reposts?select=id,user_id,post_id,created_at&post_id=in.($inc)&order=created_at.desc&limit=150")
        }

        val reactions = mutableListOf<ReactionRow>()
        val likesRes = likesDef.await()
        if (likesRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(likesRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pid = o.clean("post_id").ifBlank { o.clean("content_id") }
                val actor = o.clean("user_id")
                if (pid.isNotBlank() && actor.isNotBlank()) {
                    reactions.add(ReactionRow(actor, pid, o.clean("content_type"), o.clean("created_at")))
                }
            }
        }

        val comments = mutableListOf<CommentRow>()
        val cmtRes = commentsDef.await()
        if (cmtRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(cmtRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val songId = o.clean("song_id")
                val mediaId = o.clean("media_id")
                val postId = o.clean("post_id")
                val pid = postId.ifBlank { songId }.ifBlank { mediaId }
                val actor = o.clean("user_id")
                if (pid.isNotBlank() && actor.isNotBlank()) {
                    comments.add(
                        CommentRow(
                            id = o.clean("id"),
                            userId = actor,
                            targetId = pid,
                            isSong = songId.isNotBlank() || (postId.isBlank() && mediaId.isNotBlank()),
                            content = o.clean("content"),
                            createdAt = o.clean("created_at")
                        )
                    )
                }
            }
        }

        val reposts = mutableListOf<RepostRow>()
        val repRes = repostsDef.await()
        if (repRes.ok) {
            val arr = NativeSupabaseApi.parseJsonArray(repRes.body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pid = o.clean("post_id")
                val actor = o.clean("user_id")
                if (pid.isNotBlank() && actor.isNotBlank()) {
                    reposts.add(RepostRow(actor, pid, o.clean("created_at")))
                }
            }
        }
        ActivityBundle(reactions, comments, reposts)
    }

    private suspend fun fetchExtraCommentsById(commentIds: List<String>): List<CommentSnippet> {
        if (commentIds.isEmpty()) return emptyList()
        val res = api.get("comments?select=id,content,user_id,post_id,media_id&id=in.(${commentIds.joinToString(",")})")
        if (!res.ok) return emptyList()
        val arr = NativeSupabaseApi.parseJsonArray(res.body)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val cid = o.clean("id")
            val txt = o.clean("content")
            if (cid.isBlank() || txt.isBlank()) null else {
                CommentSnippet(cid, o.clean("user_id"), o.clean("post_id").ifBlank { o.clean("media_id") }, txt)
            }
        }
    }

    private fun parsePostPreviews(body: String): Map<String, ContentPreview> {
        val arr = NativeSupabaseApi.parseJsonArray(body)
        val out = mutableMapOf<String, ContentPreview>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.clean("id")
            if (id.isBlank()) continue
            val firstMediaUrl = o.clean("media_url").ifBlank {
                o.optJSONArray("media_urls")?.optString(0)?.takeIf { it != "null" && it.isNotBlank() }.orEmpty()
            }.takeIf { it.isNotBlank() && !it.startsWith("data:", true) }
            val postType = o.clean("post_type")
            val caption = o.clean("caption").ifBlank { null }
            out[id] = ContentPreview(
                id = id,
                mediaUrl = firstMediaUrl,
                isVideo = postType.equals("video", ignoreCase = true),
                caption = caption,
                isSong = false
            )
        }
        return out
    }

    private fun parseSongPreviews(body: String): Map<String, ContentPreview> {
        val arr = NativeSupabaseApi.parseJsonArray(body)
        val out = mutableMapOf<String, ContentPreview>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.clean("id")
            if (id.isBlank()) continue
            val mediaUrl = o.clean("image_url").takeIf { it.isNotBlank() && !it.startsWith("data:", true) }
            val caption = o.clean("title").ifBlank { o.clean("caption") }.ifBlank { null }
            out[id] = ContentPreview(
                id = id,
                mediaUrl = mediaUrl,
                isVideo = false,
                caption = caption,
                isSong = true
            )
        }
        return out
    }

    private fun JSONObject.clean(key: String): String {
        val v = optString(key, "")
        return if (v == "null") "" else v.trim()
    }

    private data class SelfProfileInfo(val allIds: Set<String>, val names: List<String>, val isVerified: Boolean)
    private data class VerifRow(val userId: String, val grantedAt: String)
    private data class FollowRow(val followerId: String, val createdAt: String)
    private data class ReactionRow(val userId: String, val contentId: String, val contentType: String, val createdAt: String)
    private data class CommentRow(val id: String, val userId: String, val targetId: String, val isSong: Boolean, val content: String, val createdAt: String)
    private data class RepostRow(val userId: String, val postId: String, val createdAt: String)
    private data class CommentSnippet(val id: String, val userId: String, val targetId: String, val content: String)
    private data class ActivityBundle(
        val reactions: List<ReactionRow> = emptyList(),
        val comments: List<CommentRow> = emptyList(),
        val reposts: List<RepostRow> = emptyList()
    )

    private class GroupAccumulator(
        val key: String,
        val category: NotificationCategory,
        val postId: String?,
        var commentId: String?,
        var commentText: String,
        val targetType: String,
        val actorIds: MutableList<String>,
        val actorNames: MutableList<String>,
        var totalCount: Int,
        val rawIds: MutableList<String>,
        var latestAt: String,
        var hasUnread: Boolean,
        val rawItems: MutableList<RawAlertRecord>
    )

    private data class Hex<A, B, C, D, E, F>(val a: A, val b: B, val c: C, val d: D, val e: E, val f: F)
}
