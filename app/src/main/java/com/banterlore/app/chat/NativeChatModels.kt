package com.banterlore.app.chat

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Exact visual palette matched directly to the original BanterLore Messages screen recording:
 * crisp pure white canvas, emerald green active tabs/ticks/status rings/public pill,
 * crimson red accents for member counts/dates/settings icons, and high-contrast group card borders.
 */
object ChatPalette {
    val Background = Color(0xFFFFFFFF)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceVariant = Color(0xFFF3F4F6)
    val SurfaceMuted = Color(0xFFF8FAFC)
    val Emerald = Color(0xFF059669)
    val EmeraldBright = Color(0xFF10B981)
    val EmeraldSoft = Color(0xFFECFDF5)
    val EmeraldBorder = Color(0xFF6EE7B7)
    val Crimson = Color(0xFFDC2626)
    val CrimsonRose = Color(0xFFE11D48)
    val CrimsonSoft = Color(0xFFFEF2F2)
    val VerifiedBlue = Color(0xFF2563EB)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val TextMuted = Color(0xFF94A3B8)
    val Divider = Color(0xFFE2E8F0)
    val GroupBorder = Color(0xFF94A3B8)
    val GroupHotBorder = Color(0xFF059669)
    val BubbleMine = Color(0xFF059669)
    val BubbleOther = Color(0xFFF1F5F9)
    val AvatarMint = Color(0xFFDCFCE7)
    val AvatarMintText = Color(0xFF065F46)
    val AvatarRose = Color(0xFFFFE4E6)
    val AvatarRoseText = Color(0xFF9F1239)
    val AvatarSky = Color(0xFFE0F2FE)
    val AvatarSkyText = Color(0xFF075985)
    val DarkPill = Color(0xFF0F172A)
}

enum class ChatInboxTab(val label: String) {
    CHATS("Chats"),
    GROUPS("Groups"),
    COMICS("Comics")
}

enum class GroupSubTab(val label: String) {
    PUBLIC("Public Groups"),
    PRIVATE("Private Groups"),
    MINE("My Groups")
}

@Immutable
data class ChatPartner(
    val userId: String,
    val altId: String? = null,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val isVerified: Boolean = false,
    val isOnline: Boolean = false,
    val lastSeenAt: String? = null,
    val isLive: Boolean = false,
    val liveStreamId: String? = null,
    val isFriend: Boolean = false,
    val friendSinceIso: String? = null
)

@Immutable
data class ChatConversation(
    val partner: ChatPartner,
    val lastMessage: String,
    val lastMessageAt: String,
    val lastMessageFromMe: Boolean,
    val lastMessageRead: Boolean = false,
    val lastMessageDeleted: Boolean = false,
    val unreadCount: Int = 0,
    val isPinned: Boolean = false
)

sealed interface InboxRow {
    val sortTimeIso: String
    val stableKey: String
    val partner: ChatPartner

    data class ConversationItem(
        val conversation: ChatConversation
    ) : InboxRow {
        override val sortTimeIso: String get() = conversation.lastMessageAt
        override val stableKey: String get() = "dm_${conversation.partner.userId}"
        override val partner: ChatPartner get() = conversation.partner
    }

    data class NewFriendItem(
        override val partner: ChatPartner,
        val connectedAtIso: String
    ) : InboxRow {
        override val sortTimeIso: String get() = connectedAtIso
        override val stableKey: String get() = "friend_${partner.userId}"
    }
}

@Immutable
data class StoryEntry(
    val id: String,
    val authorId: String,
    val title: String,
    val description: String,
    val imageUrl: String?,
    val createdAt: String
)

@Immutable
data class StoryRingGroup(
    val authorId: String,
    val displayName: String,
    val avatarUrl: String?,
    val isMine: Boolean = false,
    val hasUnread: Boolean = true,
    val isVerified: Boolean = false,
    val stories: List<StoryEntry> = emptyList()
)

@Immutable
data class MessageReaction(
    val emoji: String,
    val count: Int,
    val reactedByMe: Boolean
)

enum class MessageDeliveryState { SENT, SENDING, FAILED }

@Immutable
data class ChatMessage(
    val id: String,
    val senderId: String,
    val senderName: String = "",
    val senderAvatarUrl: String? = null,
    val isVerified: Boolean = false,
    val receiverId: String,
    val text: String,
    val createdAt: String,
    val isMine: Boolean,
    val isRead: Boolean = false,
    val isDeleted: Boolean = false,
    val mediaUrl: String? = null,
    val mediaType: String? = null,
    val fileName: String? = null,
    val replyToId: String? = null,
    val replyPreview: String? = null,
    val reactions: List<MessageReaction> = emptyList(),
    val isPinned: Boolean = false,
    val isStarred: Boolean = false,
    val deliveryState: MessageDeliveryState = MessageDeliveryState.SENT
)

@Immutable
data class StarredMessageRecord(
    val messageId: String,
    val threadId: String,
    val threadTitle: String,
    val isGroup: Boolean,
    val senderName: String,
    val text: String,
    val mediaUrl: String? = null,
    val mediaType: String? = null,
    val createdAt: String
)

@Immutable
data class GroupItem(
    val id: String,
    val name: String,
    val description: String = "",
    val avatarUrl: String? = null,
    val createdBy: String = "",
    val isPrivate: Boolean = false,
    val memberCount: Int = 1,
    val isMember: Boolean = false,
    val isHot: Boolean = false,
    val updatedAt: String = "",
    val requireAdminApproval: Boolean = false,
    val whoCanSendMessages: String = "all",
    val whoCanEditGroupInfo: String = "all",
    val whoCanAddMembers: String = "all",
    val slowModeSeconds: Int = 0,
    val inviteCode: String? = null,
    val hasPendingJoinRequest: Boolean = false,
    val isAdmin: Boolean = false,
    val isCreator: Boolean = false
)

@Immutable
data class GroupMemberItem(
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val role: String = "member",
    val isCreator: Boolean = false,
    val isMe: Boolean = false
)

@Immutable
data class DmConversationSettings(
    val muteMode: String = "Always On",
    val mutedUntilMs: Long = 0L,
    val allowCalls: Boolean = true
)

@Immutable
data class IndividualGroupSettings(
    // Group push is opt-in and OFF by default, per group.
    val pushEnabled: Boolean = false,
    val muteMode: String = "Unmuted",
    val mutedUntilMs: Long = 0L,
    val customTone: String = "default",
    val alertOnlyOnMentions: Boolean = false,
    val disappearingDuration: String = "off"
)

@Immutable
data class GroupJoinRequest(
    val id: String,
    val groupId: String,
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val status: String = "pending",
    val createdAt: String = ""
)

@Immutable
data class MessagingSettings(
    val whoCanMessage: String = "Everyone",
    val whoCanCall: String = "Friends",
    val filterRequests: Boolean = true,
    val readReceipts: Boolean = true,
    val typingIndicators: Boolean = true,
    val alertSounds: Boolean = true
)

@Immutable
data class StorySettings(
    val audience: String = "Friends",
    val hiddenUserIds: Set<String> = emptySet(),
    val allowReplies: Boolean = true,
    val allowLinkSharing: Boolean = true,
    val showViewCounts: Boolean = true,
    val saveToArchive: Boolean = true
)

@Immutable
data class GroupSettings(
    // Account-level group push opt-in. OFF by default; a group push is shown
    // only when this AND the per-group toggle are both on.
    val groupPushEnabled: Boolean = false,
    val whoCanAdd: String = "Friends",
    val alertFrequency: String = "All",
    val highPriorityAlerts: Boolean = true,
    val whoCanTag: String = "Everyone",
    val readReceiptsInGroups: Boolean = true,
    val typingIndicators: Boolean = true,
    val disappearingDefault: String = "Off",
    val autoCleanMedia: Boolean = true,
    val lowDataUsage: Boolean = false
)

@Immutable
data class InboxSnapshot(
    val rows: List<InboxRow> = emptyList(),
    val friends: List<ChatPartner> = emptyList(),
    val stories: List<StoryRingGroup> = emptyList(),
    val groups: List<GroupItem> = emptyList()
)

@Immutable
data class CuratedMediaItem(
    val id: String,
    val code: String,
    val name: String,
    val emoji: String = "",
    val tags: String = "",
    val isGif: Boolean = false
) {
    val assetUrl: String
        get() = if (isGif) {
            "file:///android_asset/web/media/live-gifs/$code.webp"
        } else {
            "file:///android_asset/web/media/live-emojis/$code.webp"
        }

    val remoteUrl: String
        get() = if (isGif) {
            "https://banterlore.app/media/live-gifs/$code.webp"
        } else {
            "https://banterlore.app/media/live-emojis/$code.webp"
        }
}

sealed interface ChatRoute {
    data object Inbox : ChatRoute
    data class DmThread(val partner: ChatPartner) : ChatRoute
    data class DmSettings(val partner: ChatPartner) : ChatRoute
    data class GroupThread(
        val group: GroupItem,
        val focusMessageId: String? = null,
        // False when the group came from a push/deep link and its privacy /
        // membership has not been verified against the server yet. Cached
        // history must not render until verification completes.
        val verified: Boolean = true,
        val inviteCode: String? = null
    ) : ChatRoute
    data class GroupSettingsDetail(val group: GroupItem) : ChatRoute
    data object NewGroup : ChatRoute
    data object MessagingSettings : ChatRoute
    data object StorySettings : ChatRoute
    data object GroupSettings : ChatRoute
    data object StarredMessages : ChatRoute
}

sealed interface ChatUiState<out T> {
    data object Loading : ChatUiState<Nothing>
    data class Success<T>(val data: T) : ChatUiState<T>
    data class Error(val message: String) : ChatUiState<Nothing>
}
