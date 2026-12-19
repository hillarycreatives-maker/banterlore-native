package com.banterlore.app.notifications

data class NativeNotificationItem(
    val id: String,
    val notificationId: String,
    val title: String,
    val message: String,
    val actionUrl: String?,
    val isRead: Boolean,
    val createdAt: String
)

enum class NotificationFilter(val label: String) {
    ALL("All"),
    UNREAD("Unread")
}
