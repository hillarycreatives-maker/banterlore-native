package com.banterlore.app.admin

enum class AdminTab(val label: String) {
    OVERVIEW("Overview"),
    AI_COADMIN("AI Co-Admin"),
    SAFETY("Safety"),
    USERS("Users"),
    PAYOUTS("Payouts"),
    CONTENT("Content"),
    BADGES("Verification & Monetization"),
    CURRENCY("Currency & Exchange Rates"),
    ALGORITHM("Algorithm")
}

data class AdminReportRow(
    val id: String,
    val contentType: String,
    val targetId: String,
    val reason: String,
    val status: String,
    val createdAt: String,
    val previewCaption: String = "",
    val previewMediaUrl: String? = null
)

data class AdminUserRow(
    val userId: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val isVerified: Boolean,
    val isBurned: Boolean,
    val roles: List<String> = emptyList()
)

data class AdminBurnAppealRow(
    val id: String,
    val userId: String,
    val reason: String,
    val status: String,
    val createdAt: String
)

data class AdminVerificationRow(
    val id: String,
    val userId: String,
    val displayName: String,
    val reason: String,
    val status: String,
    val createdAt: String
)

data class AdminWithdrawalRow(
    val id: String,
    val userId: String,
    val amount: Double,
    val currencyCode: String,
    val payoutMethod: String,
    val destination: String,
    val status: String,
    val createdAt: String
)

data class AdminPostRow(
    val id: String,
    val userId: String,
    val postType: String,
    val caption: String,
    val mediaUrl: String?,
    val moderationStatus: String,
    val viewsCount: Long,
    val createdAt: String
)

data class AdminSongRow(
    val id: String,
    val userId: String,
    val title: String,
    val artistName: String,
    val audioUrl: String,
    val coverUrl: String?,
    val isActive: Boolean,
    val playCount: Long
)

data class AdminLiveRow(
    val id: String,
    val hostId: String,
    val title: String,
    val status: String,
    val viewerCount: Int,
    val startedAt: String
)

data class AdminTicketRow(
    val id: String,
    val userId: String,
    val subject: String,
    val status: String,
    val createdAt: String
)

data class AiProposedAction(
    val id: String,
    val label: String,
    val actionType: String,
    val targetId: String,
    val targetLabel: String,
    val riskLevel: String,
    val reason: String,
    val executed: Boolean = false
)

data class AiToolReport(
    val headline: String,
    val healthStatus: String,
    val summary: String,
    val keyFindings: List<String>,
    val organizationTips: List<String>,
    val recommendedActions: List<AiProposedAction>
)

data class AiChatMessage(
    val id: String,
    val isModel: Boolean,
    val text: String,
    val proposedActions: List<AiProposedAction> = emptyList()
)

data class AdminMetrics(
    val totalUsers: Long = 0,
    val newUsers7d: Long = 0,
    val totalPosts: Long = 0,
    val totalSongs: Long = 0,
    val activeLives: Long = 0,
    val pendingVerifications: Long = 0,
    val pendingPayouts: Long = 0,
    val burnedUsers: Long = 0,
    val flaggedPosts: Long = 0,
    val activeInviteCampaigns: Long = 0,
    val draftInviteCampaigns: Long = 0,
    val inviteAttributions: Long = 0,
    val creditedInvites: Long = 0,
    val pendingInviteRewards: Long = 0,
    val paidPermanentBadges: Long = 0,
    val pendingBadgeOrders: Long = 0,
    val activeBadgeSubscriptions: Long = 0,
    val pendingBadgeIdentityReviews: Long = 0,
    val permanentBadgeRevenueKes: Double = 0.0,
    val subscriptionBadgeRevenueKes: Double = 0.0,
    val inviteRewardsCreditedKes: Double = 0.0
)

data class AdminSnapshot(
    val reports: List<AdminReportRow> = emptyList(),
    val users: List<AdminUserRow> = emptyList(),
    val appeals: List<AdminBurnAppealRow> = emptyList(),
    val verifications: List<AdminVerificationRow> = emptyList(),
    val withdrawals: List<AdminWithdrawalRow> = emptyList(),
    val posts: List<AdminPostRow> = emptyList(),
    val songs: List<AdminSongRow> = emptyList(),
    val lives: List<AdminLiveRow> = emptyList(),
    val tickets: List<AdminTicketRow> = emptyList(),
    val blockedKeywords: List<String> = emptyList(),
    val metrics: AdminMetrics = AdminMetrics()
)
