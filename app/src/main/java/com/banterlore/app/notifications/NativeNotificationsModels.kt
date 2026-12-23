package com.banterlore.app.notifications

enum class NotificationTab(val label: String) {
    ACTIVITY("Activity"),
    FOLLOWERS("Followers")
}

enum class NotificationCategory(
    val key: String,
    val label: String,
    val purpose: String,
    val turnOffLabel: String
) {
    LIVE("live", "Live", "Livestream updates", "Turn off live alerts"),
    LIKE("like", "Post Likes", "Likes & reactions on your posts", "Turn off post like notifications"),
    COMMENT("comment", "Post Comments", "New comments on your posts", "Turn off post comment notifications"),
    COMMENT_LIKE("comment_like", "Comment Likes", "Likes on your comments", "Turn off comment like notifications"),
    COMMENT_REPLY("comment_reply", "Comment Replies", "Replies to your comments", "Turn off comment reply notifications"),
    SHARE("share", "Reposts & Shares", "Reposts and shares of your posts", "Turn off repost & share notifications"),
    FAVORITE("favorite", "Favorites", "Saves & favorites on your posts", "Turn off favorite notifications"),
    FOLLOW("follow", "New Followers", "People who start following you", "Turn off new follower notifications"),
    FRIEND("friend", "Friend Activity", "Updates when people you follow post or react", "Turn off friend activity notifications"),
    TREND("trend", "Trending Alerts", "Unwatched posts & topics trending on BanterLore", "Turn off trending alerts"),
    SUGGEST("suggest", "Suggestions & Highlights", "Public group suggestions & daily BanterLore highlights", "Turn off suggestions & daily highlights"),
    MESSAGE("message", "Direct Messages", "Direct message alerts", "Turn off message alerts in Alert Center"),
    MENTION("mention", "Mentions & Tags", "When someone mentions or tags you", "Turn off mention & tag notifications"),
    CONTACT("contact", "Contacts on BanterLore", "Friends from your contacts joining BanterLore", "Turn off contact match notifications"),
    GIFT("gift", "Gifts", "Virtual gifts sent to you", "Turn off gift notifications"),
    SUBSCRIBE("subscribe", "Subscriptions", "New creator subscriptions", "Turn off subscription notifications"),
    NEWS("news", "BanterLore Updates", "Platform announcements & broadcasts", "Turn off general update alerts"),
    SYSTEM("system", "Account & Verification", "Account security & verification updates", "Turn off non-critical system alerts"),
    OTHER("other", "General Activity", "General interactions on BanterLore", "Turn off these activity notifications");

    companion object {
        /**
         * Direct and group messages use the messaging push channel and belong in Chat,
         * not in the social Notification Center. Keep them in the OS push store.
         */
        fun isVisibleInNotificationCenter(
            eventType: String?,
            title: String,
            message: String,
            actionUrl: String?
        ): Boolean {
            val normalizedType = eventType.orEmpty().trim().lowercase(java.util.Locale.ROOT)
            val isMessageEvent = normalizedType.contains("direct_message") ||
                normalizedType.contains("group_message") ||
                normalizedType == "message" ||
                (normalizedType.isBlank() && actionUrl.orEmpty().substringBefore("?").startsWith("/messages"))
            return !isMessageEvent && fromMeta(eventType, title, message, actionUrl) != MESSAGE
        }

        fun fromMeta(eventType: String?, title: String, message: String, actionUrl: String?): NotificationCategory {
            val ev = eventType.orEmpty().lowercase()
            val combined = "${title.lowercase()} ${actionUrl.orEmpty().lowercase()} ${message.lowercase()} $ev"
            return when {
                combined.contains("#verification-badge-details") || combined.contains("verification badge") -> SYSTEM
                combined.contains("liked your comment") || combined.contains("reacted to your comment") ||
                    combined.contains("comment likes") || ev == "comment_like" -> COMMENT_LIKE
                combined.contains("replied to your comment") || combined.contains("comment replies") ||
                    ev == "comment_reply" -> COMMENT_REPLY
                combined.contains("time for a laugh") || combined.contains("time to laugh") ||
                    combined.contains("daily highlight") || combined.contains("group_invite=") ||
                    combined.contains("trending public group") || combined.contains("suggested for you") ||
                    ev == "suggestion" || ev == "daily_highlight" -> SUGGEST
                combined.contains("trending on banterlore") || combined.contains("is trending") ||
                    combined.contains("/hashtag/") || ev == "trend_alert" -> TREND
                combined.contains("shared a new post") || combined.contains("released a new song") ||
                    combined.contains("liked a post") || combined.contains("posted on banterlore") ||
                    ev == "friend_post" || ev == "friend_activity" -> FRIEND
                combined.contains("news") || combined.contains("announce") ||
                    combined.contains("admin") || combined.contains("broadcast") -> NEWS
                combined.contains("contact") || combined.contains("is on banterlore") ||
                    combined.contains("profile you may know") || ev == "contact_match" -> CONTACT
                combined.contains("@") || combined.contains("mention") ||
                    combined.contains("tag") || combined.contains("collaborat") || ev == "mention" -> MENTION
                combined.contains("favorite") || combined.contains("favourite") ||
                    combined.contains("saved") || combined.contains("bookmark") || ev == "favorite" -> FAVORITE
                combined.contains("shared") || combined.contains("share") ||
                    combined.contains("repost") || combined.contains("bantered") ||
                    ev == "repost" || ev == "banter_share" || ev == "share" -> SHARE
                combined.contains("like") || combined.contains("react") || ev == "like" -> LIKE
                combined.contains("comment") || combined.contains("reply") || ev == "comment" -> COMMENT
                combined.contains("subscrib") || ev == "subscribe" -> SUBSCRIBE
                combined.contains("follow") || ev == "follow" || ev == "friend_connection" -> FOLLOW
                combined.contains("gift") || ev == "gift" -> GIFT
                combined.contains("livestream") || combined.contains("going live") ||
                    combined.contains("is live") || combined.contains("was live") ||
                    combined.contains("/live") || ev == "live_started" || ev == "live" -> LIVE
                combined.contains("message") || combined.contains("/messages") ||
                    ev == "direct_message" || ev == "group_message" || ev == "message" -> MESSAGE
                combined.contains("payout") || combined.contains("withdraw") ||
                    combined.contains("unlock") || combined.contains("verif") ||
                    combined.contains("warning") || combined.contains("approved") -> SYSTEM
                else -> OTHER
            }
        }
    }
}

data class NativeNotificationItem(
    val id: String,
    val notificationId: String,
    val title: String,
    val message: String,
    val actionUrl: String?,
    val isRead: Boolean,
    val createdAt: String,
    val category: NotificationCategory = NotificationCategory.OTHER,
    val headerActorPart: String = title,
    val suffixText: String = "",
    val commentText: String? = null,
    val replyPreviewText: String? = null,
    val actorId: String? = null,
    val actorIds: List<String> = emptyList(),
    val actorName: String? = null,
    val primaryActorName: String? = null,
    val actorHandle: String? = null,
    val actorAvatarUrl: String? = null,
    val actorVerified: Boolean = false,
    val postId: String? = null,
    val targetType: String = "post", // "post" | "song" | "story" | "character"
    val commentId: String? = null,
    val previewImageUrl: String? = null,
    val previewCaption: String? = null,
    val previewIsVideo: Boolean = false,
    val streamId: String? = null,
    val isLiveNow: Boolean = false,
    val isOfficialNotice: Boolean = false,
    val isVerificationNotice: Boolean = false,
    val isSynthetic: Boolean = false,
    val canReplyInline: Boolean = false,
    val repliedOnce: Boolean = false,
    val isFollowingBack: Boolean = false,
    val groupedCount: Int = 1,
    val rawIds: List<String> = listOf(id),
    val unreadRawCount: Int = if (isRead) 0 else 1
)

data class OfficialNoticeDetail(
    val id: String,
    val title: String,
    val message: String,
    val createdAt: String,
    val actionUrl: String?,
    val isVerification: Boolean
)

data class NotificationMuteItem(
    val muteType: String, // "comment" | "post" | "user" | "category"
    val targetId: String,
    val reason: String,
    val createdAt: String = ""
)

sealed interface NotificationsUiState {
    data object Loading : NotificationsUiState
    data class Error(val message: String) : NotificationsUiState
    data class Ready(
        val activity: List<NativeNotificationItem>,
        val followers: List<NativeNotificationItem>,
        val mutes: List<NotificationMuteItem>
    ) : NotificationsUiState
}
