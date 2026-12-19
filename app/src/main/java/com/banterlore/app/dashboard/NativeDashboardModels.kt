package com.banterlore.app.dashboard

data class DashboardBundle(
    val walletCoins: Long,
    val coinRateKsh: Double,
    val minWithdrawalCoins: Long,
    val followersCount: Long,
    val subscribersCount: Long,
    val views90d: Long,
    val watchHours90d: Double,
    val giftEarningsCoins: Long,
    val songEarningsCoins: Long,
    val minFollowers: Long,
    val minSubscribers: Long,
    val minWatchHours: Double,
    val isVerified: Boolean,
    val verificationStatus: String,
    val subscriptionPriceKsh: Int,
    val subscribersFreeAllContent: Boolean,
    val topPosts: List<DashboardPostMetric>,
    val withdrawals: List<WithdrawalHistoryItem>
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
