package com.banterlore.app.notifications

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

internal object NotificationsSyncHelpers {

    private val EMOJI_REGEX = Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]")
    private val QUOTED_COMMENT_REGEX = Regex(":\\s*[\"“](.+?)[\"”]\\s*$")
    private val ACTION_ACTOR_REGEX = Regex(
        "^(.+?)\\s+(?:reacted to|liked|commented on|replied to|started following|followed|subscribed to|sent you|poked you|shared|reposted|favorited|favourited)\\b",
        RegexOption.IGNORE_CASE
    )
    private val OTHERS_ACTOR_REGEX = Regex("^(?:(.+?)\\s+and\\s+)?(\\d+)\\s+others?$", RegexOption.IGNORE_CASE)
    private val LOADING_NAME_REGEX = Regex("^loading\\.{0,3}$", RegexOption.IGNORE_CASE)
    private val FOUNDER_PAREN_REGEX = Regex("\\s*\\([^)]*founder[^)]*\\)", RegexOption.IGNORE_CASE)
    private val FOUNDER_WORD_REGEX = Regex("\\bfounder\\b", RegexOption.IGNORE_CASE)
    private val LAUGH_REGEX = Regex(
        "time (?:for|to) a laugh|daily laugh|daily_highlight|banterlore laugh|laugh break",
        RegexOption.IGNORE_CASE
    )
    private val OFFICIAL_KEYWORDS_REGEX = Regex(
        "banterlore team|official|announcement|broadcast|admin_broadcast|admin_announcement|release approved|recommendations restored|monetiz|payout|policy|warning|suspension|copyright|strike|account status|community guideline",
        RegexOption.IGNORE_CASE
    )

    internal data class RawAlertRecord(
        val id: String,
        val notificationId: String,
        val title: String,
        val message: String,
        val actionUrl: String?,
        val isRead: Boolean,
        val createdAt: String,
        val rawType: String? = null,
        val actorId: String? = null,
        val actorName: String? = null,
        val actorAvatarUrl: String? = null,
        val parsedNames: List<String> = emptyList(),
        val parsedTotalCount: Int = 0,
        val postId: String? = null,
        val targetType: String? = null,
        val commentId: String? = null,
        val commentText: String = "",
        val streamId: String? = null,
        val isFollow: Boolean = false,
        val isContact: Boolean = false,
        val isSynthetic: Boolean = false,
        val previewImageUrl: String? = null
    )

    internal data class MiniProfile(
        val userId: String,
        val profileId: String?,
        val displayName: String?,
        val username: String?,
        val avatarUrl: String?,
        val isVerified: Boolean,
        val isBurned: Boolean = false
    )

    internal data class ContentPreview(
        val id: String,
        val mediaUrl: String?,
        val isVideo: Boolean,
        val caption: String?,
        val isSong: Boolean
    )

    internal data class ParsedActors(val names: List<String>, val totalCount: Int)

    internal data class FormattedHeader(
        val actorId: String?,
        val displayName: String,
        val primaryActorName: String,
        val avatarUrl: String?,
        val isVerified: Boolean,
        val suffix: String,
        val isOfficialBanterLore: Boolean,
        val isStillLive: Boolean
    )

    fun buildReadUpdateFilter(userIds: List<String>, notificationIds: List<String>): String? {
        val users = userIds.filter { it.isNotBlank() }.distinct()
        val ids = notificationIds.filter { it.isNotBlank() }.distinct()
        if (users.isEmpty() || ids.isEmpty()) return null
        return "user_id=in.(${users.joinToString(",")})&id=in.(${ids.joinToString(",")})"
    }

    fun isSongContent(contentType: String?, contentId: String?, songIds: Set<String>): Boolean =
        contentType.equals("song", ignoreCase = true) ||
            (!contentId.isNullOrBlank() && contentId in songIds)

    fun stripEmoji(text: String?): String =
        EMOJI_REGEX.replace(text.orEmpty(), "").replace(Regex("\\s+"), " ").trim()

    fun isBadPlaceholderName(name: String?): Boolean {
        val clean = name?.trim().orEmpty()
        return clean.isBlank() ||
            clean.equals("user", ignoreCase = true) ||
            clean.equals("users", ignoreCase = true) ||
            clean.equals("someone", ignoreCase = true) ||
            clean.equals("null", ignoreCase = true) ||
            LOADING_NAME_REGEX.matches(clean)
    }

    fun cleanContactText(text: String?): String =
        FOUNDER_WORD_REGEX.replace(FOUNDER_PAREN_REGEX.replace(text.orEmpty(), ""), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun isRemovedLaughNotif(title: String?, message: String?, type: String?): Boolean {
        val combined = "${title.orEmpty()} ${message.orEmpty()} ${type.orEmpty()}"
        return LAUGH_REGEX.containsMatchIn(combined) || type.orEmpty().equals("inspiration", ignoreCase = true)
    }

    fun isRecoveryPhoneNotif(title: String?, actionUrl: String?): Boolean {
        return actionUrl?.contains("#open-recovery-phone", ignoreCase = true) == true ||
            title.orEmpty().lowercase(Locale.ROOT).contains("recovery phone")
    }

    /**
     * Deduplicate a locally stored push only when it represents the same event.
     * Matching only title and time can incorrectly discard separate likes/follows
     * from different people that happen within the same five-minute window.
     */
    fun isDuplicatePushEvent(
        candidate: RawAlertRecord,
        existing: List<RawAlertRecord>,
        windowMs: Long = 5L * 60L * 1000L
    ): Boolean {
        val candidateMs = parseIsoMillis(candidate.createdAt)
        return existing.any { prior ->
            val sameStableId = candidate.id == prior.id ||
                (candidate.notificationId.isNotBlank() && candidate.notificationId == prior.notificationId)
            if (sameStableId) return@any true

            val priorMs = parseIsoMillis(prior.createdAt)
            val sameTime = candidateMs > 0L && priorMs > 0L &&
                kotlin.math.abs(candidateMs - priorMs) < windowMs
            val sameEventIdentity = candidate.rawType.orEmpty().equals(prior.rawType.orEmpty(), ignoreCase = true) &&
                candidate.actionUrl.orEmpty().trim() == prior.actionUrl.orEmpty().trim() &&
                candidate.actorId == prior.actorId &&
                candidate.postId == prior.postId &&
                candidate.commentId == prior.commentId &&
                (candidate.actorId != null || candidate.postId != null || candidate.commentId != null ||
                    (candidate.title == prior.title && candidate.message == prior.message))
            sameTime && sameEventIdentity
        }
    }

    fun isOfficialBanterLore(
        title: String?,
        actionUrl: String?,
        category: NotificationCategory,
        rawType: String?
    ): Boolean {
        val combined = "${title.orEmpty()} ${actionUrl.orEmpty()} ${rawType.orEmpty()}".lowercase(Locale.ROOT)
        if (combined.contains("verification") ||
            combined.contains("verified") ||
            combined.contains("#verification-badge-details")
        ) return true
        if (category == NotificationCategory.LIVE) return false
        if (category == NotificationCategory.SYSTEM || category == NotificationCategory.NEWS) return true
        return OFFICIAL_KEYWORDS_REGEX.containsMatchIn(combined)
    }

    fun extractActorIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        try {
            val uri = Uri.parse(if (url.startsWith("http")) url else "https://banterlore.app$url")
            val qActor = uri.getQueryParameter("actor")?.trim()
            if (!qActor.isNullOrBlank() && Regex("^[a-zA-Z0-9._-]+$").matches(qActor)) {
                return qActor
            }
        } catch (_: Exception) {}
        val match = Regex("/(?:user|messages)/([a-zA-Z0-9._-]+)", RegexOption.IGNORE_CASE).find(url)
        val seg = match?.groupValues?.getOrNull(1)?.trim()
        return if (!seg.isNullOrBlank() && !seg.equals("groups", true) && !seg.equals("group", true) && !seg.equals("settings", true)) {
            seg
        } else null
    }

    fun extractPostIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val match = Regex("/(?:post|song|story|comic|character)/([a-f0-9-]+)", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun extractCommentIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        try {
            val uri = Uri.parse(if (url.startsWith("http")) url else "https://banterlore.app$url")
            val q = uri.getQueryParameter("comment")?.trim()
            if (!q.isNullOrBlank() && Regex("^[a-f0-9-]+$", RegexOption.IGNORE_CASE).matches(q)) return q
        } catch (_: Exception) {}
        val match = Regex("[?&]comment=([a-f0-9-]+)", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun extractStreamIdFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        try {
            val uri = Uri.parse(if (url.startsWith("http")) url else "https://banterlore.app$url")
            val q = uri.getQueryParameter("stream")?.trim()
            if (!q.isNullOrBlank()) return q
        } catch (_: Exception) {}
        val match = Regex("/live/([^/?#]+)", RegexOption.IGNORE_CASE).find(url)
        return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun extractTargetTypeFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        try {
            val uri = Uri.parse(if (url.startsWith("http")) url else "https://banterlore.app$url")
            val t = uri.getQueryParameter("type")?.trim()?.lowercase(Locale.ROOT)
            if (t == "song" || t == "post") return t
        } catch (_: Exception) {}
        return when {
            Regex("/song/", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "song"
            Regex("/story/|/comic/", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "story"
            Regex("/character/", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "character"
            Regex("/post/", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "post"
            else -> null
        }
    }

    fun extractQuotedComment(text: String?): String {
        val m = QUOTED_COMMENT_REGEX.find(text.orEmpty().trim()) ?: return ""
        return m.groupValues.getOrNull(1)?.trim().orEmpty()
    }

    fun parseGroupedMessageActors(msg: String?): ParsedActors {
        if (msg.isNullOrBlank()) return ParsedActors(emptyList(), 0)
        val clean = stripEmoji(msg).replace(Regex("^Hi\\s+[^,]+,\\s*", RegexOption.IGNORE_CASE), "").trim()
        val m = ACTION_ACTOR_REGEX.find(clean) ?: return ParsedActors(emptyList(), 0)
        var subj = m.groupValues.getOrNull(1)?.trim().orEmpty()
        var extraOthers = 0
        val othersMatch = OTHERS_ACTOR_REGEX.find(subj)
        if (othersMatch != null) {
            extraOthers = othersMatch.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
            subj = othersMatch.groupValues.getOrNull(1)?.trim().orEmpty()
        }
        val rawParts = subj.split(Regex("\\s*,\\s*|\\s+and\\s+", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { part ->
                part.isNotBlank() &&
                    !part.equals("someone", ignoreCase = true) &&
                    !Regex("^users?$", RegexOption.IGNORE_CASE).matches(part) &&
                    !Regex("^\\d+\\s+others?$", RegexOption.IGNORE_CASE).matches(part)
            }
        val total = if (extraOthers > 0) rawParts.size + extraOthers else rawParts.size
        return ParsedActors(rawParts, total)
    }

    fun parseIsoMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso.trim()).toEpochMilli() }.getOrElse {
            runCatching { java.time.OffsetDateTime.parse(iso.trim()).toInstant().toEpochMilli() }.getOrDefault(0L)
        }
    }

    /**
     * Synthetic activity rows are only a fallback for events missing from the notification
     * table. Never turn old activity history into fresh alerts: after the user has viewed
     * notifications, only events newer than that read watermark qualify. On first use,
     * limit fallback alerts to the most recent 30 days.
     */
    fun shouldCreateSyntheticActivityNotification(
        createdAt: String?,
        seenAtMs: Long,
        nowMs: Long,
        maxAgeMs: Long = 30L * 24L * 60L * 60L * 1000L
    ): Boolean {
        val createdAtMs = parseIsoMillis(createdAt)
        if (createdAtMs <= 0L || createdAtMs > nowMs + 5L * 60L * 1000L) return false
        return if (seenAtMs > 0L) {
            createdAtMs > seenAtMs
        } else {
            maxAgeMs >= 0L && nowMs - createdAtMs <= maxAgeMs
        }
    }

    /** Normalised actor identity for follow dedupe/grouping (id or name). */
    fun followActorKey(actorId: String?, actorName: String?): String? {
        val id = actorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        if (id != null) return "follow:$id"
        val name = actorName?.trim()?.lowercase(Locale.ROOT)
            ?.removePrefix("@")?.replace(Regex("\\s+"), " ")
            ?.takeIf { it.isNotBlank() && !isBadPlaceholderName(it) }
        return name?.let { "follow:name:$it" }
    }

    /**
     * Timestamp for the synthetic "you are verified" row. Never "now": an old
     * grant must sort at its grant time (or first-seen time, persisted by the
     * caller), otherwise it re-pins itself to the top on every load.
     * Returns null when the grant is too old to surface as a fresh alert.
     */
    fun syntheticVerificationCreatedAt(
        grantedAt: String?,
        firstSeenMs: Long,
        nowMs: Long,
        maxAgeMs: Long = 30L * 24L * 3600L * 1000L
    ): String? {
        val grantedMs = parseIsoMillis(grantedAt)
        val effectiveMs = when {
            grantedMs > 0L -> grantedMs
            firstSeenMs > 0L -> firstSeenMs
            else -> nowMs
        }
        if (nowMs - effectiveMs > maxAgeMs) return null
        return java.time.Instant.ofEpochMilli(effectiveMs).toString()
    }

    /** Exact-delivery dedup keys shared by FCM and the poll worker. */
    fun exactDeliveryKeys(serverNotificationId: String?, userNotificationId: String?): List<String> =
        listOfNotNull(
            serverNotificationId?.trim()?.takeIf { it.isNotBlank() }?.let { "notif_$it" },
            userNotificationId?.trim()?.takeIf { it.isNotBlank() }?.let { "notif_$it" }
        ).distinct()

    fun actionVerbForCategory(category: NotificationCategory, targetType: String?): String {
        val thing = if (targetType == "song") "song" else "post"
        return when (category) {
            NotificationCategory.LIKE -> "liked your $thing"
            NotificationCategory.COMMENT -> "commented on your $thing"
            NotificationCategory.COMMENT_LIKE -> "liked your comment"
            NotificationCategory.COMMENT_REPLY -> "replied to your comment"
            NotificationCategory.SHARE -> "reposted your $thing"
            NotificationCategory.FAVORITE -> "favorited your $thing"
            NotificationCategory.GIFT -> "sent you a gift"
            NotificationCategory.FOLLOW -> "started following you"
            NotificationCategory.LIVE -> "was live"
            NotificationCategory.CONTACT -> "is on BanterLore, tap here to view them"
            else -> "interacted with you"
        }
    }

    fun formatGroupedHeader(
        category: NotificationCategory,
        rawTitle: String,
        rawMsg: String,
        actionUrl: String?,
        rawType: String?,
        actorIds: List<String>,
        actorNames: List<String>,
        totalCount: Int,
        targetType: String?,
        profilesMap: Map<String, MiniProfile>,
        verifiedIds: Set<String>,
        liveStatusMap: Map<String, Boolean>,
        rawAvatarUrl: String?
    ): FormattedHeader {
        val cleanTitle = stripEmoji(rawTitle.ifBlank { "BanterLore" })
        val cleanMsg = stripEmoji(rawMsg)

        if (category == NotificationCategory.LIVE) {
            val sid = extractStreamIdFromUrl(actionUrl)
            val hostId = actorIds.firstOrNull()
            val stillLive = (sid != null && liveStatusMap["s:$sid"] == true) ||
                (hostId != null && liveStatusMap["u:$hostId"] == true)
            val hostProf = hostId?.let { profilesMap[it] }
            val hostName = hostProf?.displayName?.takeIf { !isBadPlaceholderName(it) }
                ?: hostProf?.username?.takeIf { !isBadPlaceholderName(it) }
                ?: actorNames.firstOrNull { !isBadPlaceholderName(it) }
                ?: cleanTitle.replace(Regex("\\s+(is|was)\\s+live.*$", RegexOption.IGNORE_CASE), "").trim().ifBlank { "Creator" }
            val isVerified = hostId != null && (hostId in verifiedIds || hostProf?.isVerified == true)
            return FormattedHeader(
                actorId = hostId,
                displayName = hostName,
                primaryActorName = hostName,
                avatarUrl = hostProf?.avatarUrl ?: rawAvatarUrl,
                isVerified = isVerified,
                suffix = if (stillLive) " is live" else " was live",
                isOfficialBanterLore = false,
                isStillLive = stillLive
            )
        }

        if (isOfficialBanterLore(cleanTitle, actionUrl, category, rawType)) {
            return FormattedHeader(
                actorId = null,
                displayName = cleanTitle.ifBlank { "BanterLore Notice" },
                primaryActorName = "BanterLore",
                avatarUrl = null,
                isVerified = false,
                suffix = "",
                isOfficialBanterLore = true,
                isStillLive = false
            )
        }

        val primaryId = actorIds.firstOrNull()
        val firstRawName = actorNames.firstOrNull()
        val prof = primaryId?.let { profilesMap[it] }
            ?: firstRawName?.trim()?.lowercase(Locale.ROOT)?.let { profilesMap[it] }
        val isVerified = primaryId != null && (primaryId in verifiedIds || prof?.isVerified == true)
        val hasValidRawName = !isBadPlaceholderName(firstRawName)
        val fallbackPrimaryName = when {
            prof != null && !isBadPlaceholderName(prof.displayName) -> prof.displayName!!
            prof != null && !isBadPlaceholderName(prof.username) -> "@${prof.username}"
            hasValidRawName -> firstRawName!!.trim()
            else -> "Someone"
        }
        val avatar = prof?.avatarUrl ?: rawAvatarUrl?.takeIf { it.isNotBlank() && !it.contains("data:", true) }

        val resolvedNames = mutableListOf<String>()
        for (aid in actorIds) {
            val p = profilesMap[aid]
            val nm = p?.displayName?.takeIf { !isBadPlaceholderName(it) }
                ?: p?.username?.takeIf { !isBadPlaceholderName(it) }
            if (!nm.isNullOrBlank() && resolvedNames.none { it.equals(nm, ignoreCase = true) }) {
                resolvedNames.add(nm)
            }
        }
        for (anm in actorNames) {
            val cl = anm.trim()
            if (!isBadPlaceholderName(cl) && resolvedNames.none { it.equals(cl, ignoreCase = true) }) {
                resolvedNames.add(cl)
            }
        }
        if (resolvedNames.isEmpty()) resolvedNames.add(fallbackPrimaryName)

        val g = maxOf(totalCount, actorIds.size, actorNames.size, resolvedNames.size, 1)

        val systemLikeCategories = setOf(
            NotificationCategory.NEWS,
            NotificationCategory.TREND,
            NotificationCategory.SUGGEST,
            NotificationCategory.SYSTEM,
            NotificationCategory.OTHER,
            NotificationCategory.FRIEND,
            NotificationCategory.MESSAGE,
            NotificationCategory.MENTION,
            NotificationCategory.SUBSCRIBE
        )
        if (category in systemLikeCategories) {
            val hasActor = (primaryId != null || prof != null || hasValidRawName) &&
                category !in setOf(NotificationCategory.NEWS, NotificationCategory.SUGGEST, NotificationCategory.SYSTEM)
            if (hasActor && cleanMsg.isNotBlank()) {
                val lowerMsg = cleanMsg.lowercase(Locale.ROOT)
                val lowerName = fallbackPrimaryName.lowercase(Locale.ROOT)
                val suffix = if (lowerMsg.startsWith("$lowerName ")) {
                    " ${cleanMsg.substring(fallbackPrimaryName.length).trim()}"
                } else {
                    " — $cleanMsg"
                }
                return FormattedHeader(
                    actorId = primaryId,
                    displayName = fallbackPrimaryName,
                    primaryActorName = fallbackPrimaryName,
                    avatarUrl = avatar,
                    isVerified = isVerified,
                    suffix = suffix,
                    isOfficialBanterLore = false,
                    isStillLive = false
                )
            }
            return FormattedHeader(
                actorId = null,
                displayName = cleanTitle.ifBlank { "BanterLore Alert" },
                primaryActorName = cleanTitle.ifBlank { "BanterLore" },
                avatarUrl = avatar,
                isVerified = false,
                suffix = if (cleanMsg.isNotBlank()) " — $cleanMsg" else "",
                isOfficialBanterLore = false,
                isStillLive = false
            )
        }

        val verb = actionVerbForCategory(category, targetType)
        val trailingDot = if (category == NotificationCategory.CONTACT) "" else "."
        val headerNames: String
        val suffix: String
        when {
            g == 1 -> {
                headerNames = resolvedNames[0]
                suffix = " $verb$trailingDot"
            }
            g == 2 && resolvedNames.size >= 2 -> {
                headerNames = "${resolvedNames[0]} and ${resolvedNames[1]}"
                suffix = " $verb."
            }
            g == 3 && resolvedNames.size >= 3 -> {
                headerNames = "${resolvedNames[0]}, ${resolvedNames[1]} and ${resolvedNames[2]}"
                suffix = " $verb."
            }
            g >= 4 && resolvedNames.size >= 3 -> {
                val others = g - 3
                headerNames = "${resolvedNames[0]}, ${resolvedNames[1]}, ${resolvedNames[2]}"
                suffix = " and $others ${if (others == 1) "other" else "others"} $verb."
            }
            else -> {
                val topShown = resolvedNames.take(3)
                val others = maxOf(1, g - topShown.size)
                headerNames = topShown.joinToString(", ").ifBlank { fallbackPrimaryName }
                suffix = " and $others ${if (others == 1) "other" else "others"} $verb."
            }
        }

        return FormattedHeader(
            actorId = primaryId,
            displayName = headerNames,
            primaryActorName = resolvedNames[0],
            avatarUrl = avatar,
            isVerified = isVerified && primaryId != null && g == 1,
            suffix = suffix,
            isOfficialBanterLore = false,
            isStillLive = false
        )
    }

    fun isMutedByRules(
        category: NotificationCategory,
        postId: String?,
        commentId: String?,
        actorIds: List<String>,
        mutes: List<NotificationMuteItem>
    ): Boolean {
        if (mutes.isEmpty()) return false
        val cat = category.key.lowercase(Locale.ROOT)
        for (m in mutes) {
            val mt = m.muteType.lowercase(Locale.ROOT)
            val tid = m.targetId.trim()
            if (tid.isBlank()) continue
            when (mt) {
                "category" -> {
                    val t = tid.lowercase(Locale.ROOT)
                    if (t == cat || t == "all" ||
                        (t == "repost" && cat == "share") ||
                        (t == "share" && cat == "repost") ||
                        (t == "friend_post" && cat == "friend") ||
                        (t == "friend_activity" && cat == "friend") ||
                        (t == "trend_alert" && cat == "trend")
                    ) return true
                }
                "post" -> if (!postId.isNullOrBlank() && postId == tid) return true
                "comment" -> if (!commentId.isNullOrBlank() && commentId == tid) return true
                "user" -> if (actorIds.size == 1 && actorIds[0] == tid) return true
            }
        }
        return false
    }

    fun mergeMutesJson(mutes: List<NotificationMuteItem>): String {
        val arr = JSONArray()
        for (m in mutes) {
            arr.put(
                JSONObject()
                    .put("mute_type", m.muteType)
                    .put("target_id", m.targetId)
                    .put("reason", m.reason)
                    .put("created_at", m.createdAt)
            )
        }
        return arr.toString()
    }

    fun parseLocalMutesJson(rawJson: String?): List<NotificationMuteItem> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rawJson)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val mt = obj.optString("mute_type", "").trim()
                val tid = obj.optString("target_id", "").trim()
                if (mt.isBlank() || tid.isBlank()) return@mapNotNull null
                NotificationMuteItem(
                    muteType = mt,
                    targetId = tid,
                    reason = obj.optString("reason", "").ifBlank { "$mt: $tid" },
                    createdAt = obj.optString("created_at", "")
                )
            }
        }.getOrDefault(emptyList())
    }
}
