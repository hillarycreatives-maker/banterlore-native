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
    val badgeExpiresAt: String? = null,
    // Badge application review state for the dashboard card, derived by
    // BadgeInviteUiState from the latest identity application + any order
    // already paid and awaiting review:
    // approved | under_review | identity_approved | needs_new_id |
    // rejected | none. Drives Under review / upload-a-new-ID / rejected
    // copy instead of a fresh purchase prompt.
    val badgeReviewState: String = "none",
    val badgeReviewPlan: String? = null,
    val badgeReviewNote: String? = null,
    // Withdrawal state from withdrawal_get_state(). Null means the
    // status could not be loaded, which the UI treats as locked
    // (every country is locked by default).
    val withdrawal: WithdrawalStatus? = null,
    val withdrawalError: String? = null,
    // Permanent-badge monetization countdown from
    // get_my_verification_badge_status().monetization. Only an active
    // permanent badge has a countdown; monthly/legacy stay on the
    // standard criteria and these stay at defaults.
    val monetizationPathway: String = "",
    val monetizationWaitDays: Int = 30,
    val monetizationDaysElapsed: Int? = null,
    val monetizationDaysRemaining: Int? = null,
    val monetizationEligibleAt: String? = null,
    val monetizationCountdownComplete: Boolean = false,
    val monetizationEligibleNow: Boolean = false
)

data class InviteWinSummary(
    val campaignStatus: String,
    val referralCount: Int,
    val rank: Int?,
    val rewards: List<InviteReward> = emptyList(),
    val leaderboard: List<InviteLeaderboardEntry> = emptyList(),
    val campaignEndsAt: String? = null,
    // Server monthly-leaderboard config (invite_win_get_dashboard).
    // Defaults keep older payloads working: minimum 5 counted invites
    // to qualify, total rewards derived from the Top 5 reward rows
    // (KSh 18,000 / 13,000 / 9,000 / 5,000 / 5,000). Reward-recipient
    // fields are display-only: a referral reward is credited to the
    // monetization balance, never withdrawn from Invite & Win itself.
    val targetInvites: Int = 5,
    val totalRewardKsh: Long? = null,
    val qualifiedCount: Int? = null,
    val campaignName: String = "",
    val campaignStartsAt: String? = null,
    val top5Leaderboard: List<InviteLeaderboardEntry> = emptyList(),
    val leaderboardState: String? = null,
    val rewardRecipients: List<InviteRewardRecipient> = emptyList(),
    val myRewardKsh: Long? = null,
    val myRewardStatus: String? = null
)

data class InviteRewardRecipient(
    val rank: Int,
    val displayName: String,
    val username: String,
    val amountKsh: Long,
    val status: String = ""
)

data class InviteReward(val rank: Int, val amountKsh: Long)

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
    val createdAt: String,
    // From withdrawal_list_my_requests() when available; the
    // withdrawal_requests table fallback leaves these at defaults.
    val amountKes: Double? = null,
    val currencySymbol: String = "",
    val phoneMasked: String? = null,
    val accountName: String? = null,
    val adminNote: String? = null,
    val updatedAt: String? = null
)

/**
 * Withdrawal state for the signed-in creator, from
 * `withdrawal_get_state()`. Amounts are server-computed: the balance
 * and the KSh 1,200 minimum already converted into the user's
 * currency, plus the KSh figures they were derived from. The client
 * never invents a conversion.
 */
data class WithdrawalStatus(
    val countryCode: String,
    val countryName: String,
    /** Per-country admin lock. False (locked) is the default everywhere. */
    val countryUnlocked: Boolean,
    /** Admin-written locked message for this country, when set. */
    val lockedMessage: String? = null,
    val currencyCode: String,
    val currencySymbol: String,
    val minorUnits: Int = 2,
    val balanceLocal: Double? = null,
    val balanceKes: Double? = null,
    val minAmountKes: Double = 1200.0,
    val minAmountLocal: Double? = null,
    val kesPerUsd: Double? = null,
    val ratePerUsd: Double? = null,
    /** Content-monetization amount waiting for the monthly dispatch. */
    val pendingMonthlyDispatchLocal: Double? = null,
    val monthlyDispatchRule: String? = null,
    val savedDetails: SavedWithdrawalDetails? = null,
    val requests: List<WithdrawalHistoryItem> = emptyList()
)

/**
 * Payout details saved from the last withdrawal request. The server
 * returns them masked only (masked phone, name, whether a date of
 * birth is set); full phone/DOB are re-entered on each form submit.
 */
data class SavedWithdrawalDetails(
    val phoneNumber: String = "",
    val phoneMasked: String = "",
    val accountName: String,
    /** ISO date when a contract returns it; normally blank (masked). */
    val dateOfBirth: String = "",
    val dateOfBirthSet: Boolean = false,
    val countryCode: String = ""
)

/** Result of withdrawal_submit_request(). */
data class WithdrawalSubmitResult(
    val requestId: String,
    val status: String,
    val amountLocal: Double? = null,
    val currencyCode: String = "",
    val amountKes: Double? = null,
    val message: String? = null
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
