package com.banterlore.app.search

import kotlin.math.ln

/**
 * Lightweight, explainable ranking for public group discovery.
 * Mutual-follow affinity is the strongest signal; recent participation is
 * weighted above raw membership so large dormant groups cannot dominate.
 */
object GroupRecommendationRanker {
    data class Signals(
        val friendMemberCount: Int = 0,
        val recentActivityCount: Int = 0,
        val memberCount: Int = 1,
        val ageHours: Double = 720.0
    )

    fun score(signals: Signals): Double {
        val friends = signals.friendMemberCount.coerceAtLeast(0)
        val activity = signals.recentActivityCount.coerceAtLeast(0)
        val members = signals.memberCount.coerceAtLeast(1)
        val ageHours = signals.ageHours.coerceAtLeast(0.0)
        val freshness = when {
            ageHours <= 24.0 -> 1.8
            ageHours <= 24.0 * 7.0 -> 1.2
            ageHours <= 24.0 * 30.0 -> 0.6
            else -> 0.0
        }
        val smallCommunityBoost = if (members <= 30) 1.0 else if (members <= 100) 0.5 else 0.0
        return friends * 12.0 + ln(1.0 + activity) * 4.0 +
            ln(1.0 + members) * 0.35 + freshness + smallCommunityBoost
    }

    /** A group is discoverable only when it is explicitly not private and public. */
    fun isPubliclyDiscoverable(isPrivate: Boolean, isPublic: Boolean): Boolean =
        !isPrivate && isPublic

    /**
     * Count distinct mutual friends in a group's membership rows. Legacy profile IDs
     * are mapped to auth user IDs before intersecting, preventing one person from
     * being counted twice when both identifiers appear in the same group.
     */
    fun countMutualFriendMembers(
        memberIds: Collection<String>,
        mutualFriendIds: Set<String>,
        canonicalByAlias: Map<String, String>
    ): Int {
        fun canonicalize(id: String): String {
            val clean = id.trim()
            if (clean.isBlank()) return ""
            return canonicalByAlias[clean]?.trim()?.takeIf { it.isNotBlank() } ?: clean
        }

        val canonicalMembers = memberIds.asSequence()
            .map(::canonicalize)
            .filter(String::isNotBlank)
            .toSet()
        val canonicalFriends = mutualFriendIds.asSequence()
            .map(::canonicalize)
            .filter(String::isNotBlank)
            .toSet()
        return canonicalMembers.intersect(canonicalFriends).size
    }

    fun reason(friendCount: Int, recentActivityCount: Int, memberCount: Int): String = when {
        friendCount > 0 -> "${friendCount} people you follow are here"
        recentActivityCount >= 5 -> "Active discussions this week"
        memberCount <= 30 -> "A growing community to explore"
        else -> "Community to explore"
    }
}
