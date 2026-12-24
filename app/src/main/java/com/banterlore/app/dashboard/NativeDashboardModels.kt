package com.banterlore.app.dashboard

data class DashboardBundle(
    val walletCoins: Long,
    val coinRateKsh: Double,
    val minWithdrawalCoins: Long,
    val followersCount: Long,
    val subscribersCount: Long,
    val views90d: Long,
    val organicViews90d: Long,
    val subscribers30d: Long,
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
    val inviteWin: InviteWinSummary? = null,
    val dailyAnalytics: List<CreatorDailyMetric> = emptyList()
)

data class InviteWinSummary(
    val campaignStatus: String,
    val referralCount: Int,
    val rank: Int?
)

data class DashboardPostMetric(
    val id: String,
    val caption: String,
    val postType: String,
    val viewsCount: Long,
    val createdAt: String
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
    val newSubscribers: Long
)
