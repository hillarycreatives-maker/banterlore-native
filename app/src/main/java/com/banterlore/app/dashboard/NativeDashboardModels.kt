package com.banterlore.app.dashboard

data class DashboardBundle(
    val walletCoins: Long,
    val coinRateKsh: Double,
    val minWithdrawalCoins: Long,
    val followersCount: Long,
    val subscribersCount: Long,
    val views90d: Long,
    val organicViews90d: Long,
    val subscribers90d: Long,
    val monetizableViews: Long?,
    val isMonetizationEligible: Boolean,
    val giftEarningsCoins: Long,
    val songEarningsCoins: Long,
    val minOrganicViews: Long,
    val minFollowers: Long,
    val minSubscribers: Long,
    val isVerified: Boolean,
    val verificationStatus: String,
    val subscriptionPriceKsh: Int,
    val subscribersFreeAllContent: Boolean,
    val topPosts: List<DashboardPostMetric>,
    val withdrawals: List<WithdrawalHistoryItem>,
    val publishedContentCount: Long = 0L,
    val inviteWin: InviteWinSummary? = null,
    val dailyAnalytics: List<CreatorDailyMetric> = emptyList(),
    val accountDisplayName: String = "",
    val accountUsername: String = "",
    val accountCreatedAt: String = "",
    val accountUserId: String = "",
    val boostCampaigns: List<DashboardBoostCampaign> = emptyList(),
    val analyticsError: String? = null,
    val boostsError: String? = null,
    val contentError: String? = null,
    val withdrawalsError: String? = null,
    val earnings: CreatorEarningsSummary? = null,
    val hasClaimedArtistProfile: Boolean = false,
    // Entitlement of the currently held badge (legacy | monthly | permanent),
    // null when no active badge is held. Drives the already-have-a-badge
    // message instead of the purchase prompt.
    val badgeEntitlementType: String? = null,
    val badgeExpiresAt: String? = null
)

data class InviteWinSummary(
    val campaignStatus: String,
    val referralCount: Int,
    val rank: Int?,
    val prizes: List<InvitePrize> = emptyList(),
    val leaderboard: List<InviteLeaderboardEntry> = emptyList(),
    val campaignEndsAt: String? = null
)

data class InvitePrize(val rank: Int, val amountKsh: Long)

data class InviteLeaderboardEntry(
    val userId: String,
    val rank: Int,
    val displayName: String,
    val username: String,
    val referrals: Int
)

data class DashboardPostMetric(
    val id: String,
    val caption: String,
    val postType: String,
    val viewsCount: Long,
    val createdAt: String,
    val likesCount: Long = 0L,
    val commentsCount: Long = 0L,
    val sharesCount: Long = 0L
)

data class WithdrawalHistoryItem(
    val id: String,
    val amountLocal: Double,
    val currencyCode: String,
    val payoutMethod: String,
    val status: String,
    val createdAt: String
)

data class CreatorEarningsSummary(
    val currencyCode: String,
    val currencySymbol: String,
    val totalEarned: Double,
    val lockedBalance: Double,
    val withdrawableBalance: Double,
    val pendingWithdrawal: Double,
    val completedWithdrawals: Double,
    val postVideoGifts: Double,
    val livestreamGifts: Double,
    val creatorSubscriptions: Double,
    val songUnlocks: Double?,
    val contentMonetization: Double,
    val minimumWithdrawal: Double,
    val rateAvailable: Boolean,
    val monetizationUnlocked: Boolean,
    val withdrawalsLocked: Boolean,
    val artistProfileClaimed: Boolean,
    val entitlementPathway: String,
    val entitlementStatus: String,
    val unlocksAt: String?
)

data class CreatorDailyMetric(
    val day: String,
    val organicViews: Long,
    val boostedViews: Long,
    val newFollowers: Long,
    val newSubscribers: Long,
    val reactions: Long = 0L,
    val comments: Long = 0L,
    val gifts: Long = 0L,
    val earningsCoins: Double = 0.0
)

data class DashboardBoostCampaign(
    val id: String,
    val postId: String,
    val postTitle: String,
    val status: String,
    val goal: String,
    val niche: String,
    val budgetCoins: Long,
    val spentCoins: Long,
    val viewsGained: Long,
    val followersGained: Long,
    val engagementGained: Long,
    val createdAt: String,
    val completedAt: String
)
