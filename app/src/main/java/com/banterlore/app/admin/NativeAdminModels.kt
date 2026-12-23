package com.banterlore.app.admin

enum class AdminTab(val label: String) {
    OVERVIEW("Overview"),
    AI_COADMIN("AI Co-Admin"),
    SAFETY("Safety"),
    USERS("Users"),
    PAYOUTS("Payouts"),
    INVITE_WIN("Invite & Win"),
    BADGE_SALES("Badge Sales"),
    MUSIC_REPORTS("Music Reports"),
    CONTENT("Content")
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
    val amountCoins: Long,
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
    val blockedKeywords: List<String> = emptyList()
)
