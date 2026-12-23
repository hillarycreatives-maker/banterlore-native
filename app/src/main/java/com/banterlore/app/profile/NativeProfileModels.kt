package com.banterlore.app.profile

enum class ProfileTab(val label: String) {
    POSTS("Posts"),
    MUSIC("Music"),
    FAVORITES("Favorites")
}

enum class SettingsSubPage {
    MAIN,
    BLOCKED_USERS,
    TRANSACTIONS
}

data class ProfileSummary(
    val id: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val coverPhotoUrl: String?,
    val bio: String,
    val country: String,
    val niche: String,
    val isPublic: Boolean,
    val isVerified: Boolean,
    val isOnline: Boolean,
    val showEmail: Boolean,
    val showPhone: Boolean,
    val showFavorites: Boolean,
    val subscriptionPriceKsh: Int,
    val subscribersFreeAllContent: Boolean,
    val followersCount: Long,
    val followingCount: Long,
    val totalViewsCount: Long,
    val isFollowing: Boolean,
    val isBlocked: Boolean,
    val isOwnProfile: Boolean,
    val isAdmin: Boolean,
    val socialLinks: List<SocialLinkItem> = emptyList(),
    val dateOfBirth: String? = null,
    val phoneNumber: String? = null,
    val primaryDomain: String = "",
    val selectedDomains: List<String> = emptyList(),
    val specializations: List<String> = emptyList(),
    val isLive: Boolean = false
)

data class SocialLinkItem(
    val platform: String,
    val url: String
)

data class ProfilePostCard(
    val id: String,
    val postType: String,
    val caption: String,
    val thumbnailUrl: String?,
    val viewsCount: Long,
    val createdAt: String
)

data class ProfileSongCard(
    val id: String,
    val title: String,
    val artistName: String,
    val coverUrl: String?,
    val audioUrl: String,
    val playCount: Long
)

data class BlockedUserItem(
    val id: String,
    val blockedUserId: String,
    val displayName: String,
    val avatarUrl: String?,
    val createdAt: String
)

data class CoinTransactionItem(
    val id: String,
    val amount: Long,
    val type: String,
    val description: String,
    val status: String,
    val createdAt: String
)

data class ProfileBundle(
    val profile: ProfileSummary,
    val posts: List<ProfilePostCard> = emptyList(),
    val songs: List<ProfileSongCard> = emptyList(),
    val favorites: List<ProfilePostCard> = emptyList()
)
