package com.banterlore.app.notifications

enum class NotificationTab(val label: String) {
    ALERTS("Alerts"),
    FOLLOWERS("Followers")
}

enum class NotificationCategory(
    val key: String,
    val label: String,
    val purpose: String,
    val turnOffLabel: String
) {
    LIVE("live", "Live", "Livestream updates when creators go live", "Turn off live alerts"),
    LIKE("like", "Post Likes", "Likes & reactions on your posts and songs", "Turn off post like notifications"),
    COMMENT("comment", "Post Comments", "New comments on your posts and songs", "Turn off post comment notifications"),
    COMMENT_LIKE("comment_like", "Comment Likes", "Likes on your comments", "Turn off comment like notifications"),
    COMMENT_REPLY("comment_reply", "Comment Replies", "Replies to your comments", "Turn off comment reply notifications"),
    SHARE("share", "Reposts & Shares", "Reposts and shares of your posts and songs", "Turn off repost & share notifications"),
    FAVORITE("favorite", "Favorites", "Saves & favorites on your posts", "Turn off favorite notifications"),
    FOLLOW("follow", "New Followers", "People who start following you", "Turn off new follower notifications"),
    FRIEND("friend", "Friend Activity", "Updates when people you follow post or react", "Turn off friend activity notifications"),
    TREND("trend", "Trending Alerts", "Unwatched posts & topics trending on BanterLore", "Turn off trending alerts"),
    SUGGEST("suggest", "Suggestions & Highlights", "Public group suggestions & daily BanterLore highlights", "Turn off suggestions & daily highlights"),
    MESSAGE("message", "Direct Messages", "Direct message alerts in Alert Center", "Turn off message alerts in Alert Center"),
    MENTION("mention", "Mentions & Tags", "When someone mentions or tags you", "Turn off mention & tag notifications"),
    CONTACT("contact", "Contacts on BanterLore", "Friends from your contacts joining BanterLore", "Turn off contact match notifications"),
    GIFT("gift", "Gifts", "Virtual gifts sent to you", "Turn off gift notifications"),
    ACTIVITY("activity", "General Activity", "Verification, account & official BanterLore updates", "Turn off these activity notifications");

    companion object {
        fun fromMeta(eventType: String?, title: String, message: String, actionUrl: String?): NotificationCategory {
            val ev = eventType.orEmpty().lowercase()
            val text = "$title $message".lowercase()
            val url = actionUrl.orEmpty().lowercase()
            return when {
                ev == "live_started" || ev == "live" || url.startsWith("/live") || text.contains("going live") || text.contains("was live") || text.contains("is live") -> LIVE
                ev == "follow" || ev == "friend_connection" || text.contains("started following") || text.contains("new follower") -> FOLLOW
                ev == "comment_reply" || text.contains("replied to your comment") || text.contains("replied to:") -> COMMENT_REPLY
                ev == "comment_like" || text.contains("liked your comment") || text.contains("reacted to your comment") -> COMMENT_LIKE
                ev == "comment" || text.contains("commented on") -> COMMENT
                ev == "repost" || ev == "banter_share" || ev == "share" || text.contains("reposted") || text.contains("shared your") -> SHARE
                ev == "gift" || text.contains("sent you a gift") -> GIFT
                ev == "direct_message" || ev == "group_message" || ev == "message" || url.startsWith("/messages") -> MESSAGE
                ev == "like" || text.contains("liked your") -> LIKE
                ev == "favorite" || text.contains("favorited") || text.contains("saved your") -> FAVORITE
                ev == "friend_post" || ev == "friend_activity" -> FRIEND
                ev == "mention" || text.contains("mentioned you") || text.contains("tagged you") -> MENTION
                ev == "contact_match" || text.contains("from your contacts") -> CONTACT
                ev == "trend_alert" || text.contains("trending") -> TREND
                ev == "suggestion" || ev == "daily_highlight" -> SUGGEST
                else -> ACTIVITY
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
    val category: NotificationCategory = NotificationCategory.ACTIVITY,
    val actorId: String? = null,
    val actorName: String? = null,
    val actorHandle: String? = null,
    val actorAvatarUrl: String? = null,
    val actorVerified: Boolean = false,
    val postId: String? = null,
    val targetType: String = "post", // "post" or "song"
    val commentId: String? = null,
    val previewImageUrl: String? = null,
    val streamId: String? = null,
    val isLiveNow: Boolean = false,
    val isSynthetic: Boolean = false,
    val canReplyInline: Boolean = false,
    val repliedOnce: Boolean = false,
    val isFollowingBack: Boolean = false,
    val groupedCount: Int = 1,
    val rawIds: List<String> = listOf(id)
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
        val alerts: List<NativeNotificationItem>,
        val followers: List<NativeNotificationItem>,
        val mutes: List<NotificationMuteItem>
    ) : NotificationsUiState
}
