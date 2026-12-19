package com.banterlore.app.chat

import androidx.compose.runtime.Immutable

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
    val isFriend: Boolean = false
)

@Immutable
data class ChatConversation(
    val partner: ChatPartner,
    val lastMessage: String,
    val lastMessageAt: String,
    val lastMessageFromMe: Boolean,
    val unreadCount: Int = 0
)

enum class MessageDeliveryState { SENT, SENDING, FAILED }

@Immutable
data class ChatMessage(
    val id: String,
    val senderId: String,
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
    val deliveryState: MessageDeliveryState = MessageDeliveryState.SENT
)

sealed interface ChatUiState<out T> {
    data object Loading : ChatUiState<Nothing>
    data class Success<T>(val data: T) : ChatUiState<T>
    data class Error(val message: String) : ChatUiState<Nothing>
}
