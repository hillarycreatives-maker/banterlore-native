package com.banterlore.app;

/** Pure notification routing rules with no Android runtime dependency. */
object NotificationChannelRouter {
    const val CHANNEL_MESSAGES = "banterlore_messages_channel_v2"
    const val CHANNEL_SOCIAL = "banterlore_social_channel_v2"
    const val CHANNEL_FRIENDS = "banterlore_friends_v2"
    const val CHANNEL_COLLABORATIONS = "banterlore_collaborations_v2"
    const val CHANNEL_RECOMMENDATIONS = "banterlore_recommendations_silent_v3"
    const val CHANNEL_CENTER = "banterlore_center_channel"
    const val CHANNEL_INSPIRATION = "banterlore_inspiration_silent_v2"
    const val CHANNEL_LIVE = "banterlore_live_channel_v2"

    @JvmStatic
    fun determineChannel(type: String?, title: String?, route: String?): String {
        val t = type.orEmpty().lowercase()
        val titleLower = title.orEmpty().lowercase()
        val routeLower = route.orEmpty().lowercase()

        if (t.contains("live") || routeLower.startsWith("/live") ||
            titleLower.contains("going live") || titleLower.contains("livestream")
        ) return CHANNEL_LIVE

        if (t.contains("recommend") || t.contains("contact") || t.contains("suggest") || t.contains("trend") ||
            t.contains("group_recommend") || t.contains("group_suggest") ||
            titleLower.contains("contacts") || titleLower.contains("may know") ||
            titleLower.contains("profile you may know") || titleLower.contains("recommended for you") ||
            titleLower.contains("trending") || titleLower.contains("groups you may like") ||
            titleLower.contains("suggested groups") || titleLower.contains("recommended group") ||
            titleLower.contains("creators to follow")
        ) return CHANNEL_RECOMMENDATIONS

        if (t.contains("message") || t.contains("chat") || t.contains("dm") ||
            routeLower.startsWith("/messages")
        ) return CHANNEL_MESSAGES

        if (t.contains("tag") || t.contains("collab") || t.contains("mention") || t.contains("invite") ||
            titleLower.contains("tagged") || titleLower.contains("collaborat") ||
            titleLower.contains("invited you as") || titleLower.contains("added you as")
        ) return CHANNEL_COLLABORATIONS

        if (t.contains("friend") || t.contains("interact") ||
            titleLower.contains("just shared") || titleLower.contains("just posted") ||
            titleLower.contains("new post") || titleLower.contains("friend") ||
            (titleLower.contains("liked") && (t.contains("friend") || routeLower.contains("post")))
        ) return CHANNEL_FRIENDS

        if (t.contains("like") || t.contains("comment") || t.contains("repost") ||
            t.contains("react") || t.contains("share") || t.contains("follow") || t.contains("social") ||
            titleLower.contains("liked") || titleLower.contains("commented") || titleLower.contains("replied") ||
            titleLower.contains("reposted") || titleLower.contains("shared") ||
            titleLower.contains("started following") || routeLower.startsWith("/post/") ||
            routeLower.startsWith("/song/")
        ) return CHANNEL_SOCIAL

        if (t.contains("inspiration") || t.contains("daily") || t.contains("encourage") ||
            t.contains("joke") || titleLower.contains("laugh") || titleLower.contains("daily banter")
        ) return CHANNEL_INSPIRATION

        return CHANNEL_CENTER
    }
}
