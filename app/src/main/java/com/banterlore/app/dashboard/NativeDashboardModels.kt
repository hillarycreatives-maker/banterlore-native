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
    val withdrawalsError: String? = null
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
    val amountCoins: Long,
    val payoutMethod: String,
    val status: String,
    val createdAt: String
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
