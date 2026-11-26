package com.banterlore.app.live

/** Thread-safe generation and end gate for one native live-screen session. */
internal class LiveSessionGuard {
    private var generation = 0L
    private var ended = true

    @Synchronized
    fun begin(): Long {
        generation += 1L
        ended = false
        return generation
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = !ended && generation == token

    @Synchronized
    fun current(): Long = generation

    @Synchronized
    fun end(): Boolean {
        if (ended) return false
        ended = true
        generation += 1L
        return true
    }
}

internal fun canAdmitTogetherGuest(
    activeGuestCount: Int,
    pendingInviteCount: Int,
    guestLimit: Int,
    alreadyReserved: Boolean = false
): Boolean {
    val reservedForOthers = (pendingInviteCount - if (alreadyReserved) 1 else 0).coerceAtLeast(0)
    return activeGuestCount.coerceAtLeast(0) + reservedForOthers < guestLimit.coerceAtLeast(0)
}

internal fun reserveTogetherSeat(
    activeGuestIds: Set<String>,
    pendingInviteUserIds: Set<String>,
    guestLimit: Int,
    userId: String
): Set<String>? {
    if (userId.isBlank() || activeGuestIds.contains(userId) || pendingInviteUserIds.contains(userId)) return null
    if (!canAdmitTogetherGuest(activeGuestIds.size, pendingInviteUserIds.size, guestLimit)) return null
    return pendingInviteUserIds + userId
}

internal fun canPromoteTogetherGuest(invitationAccepted: Boolean, mediaPermissionsGranted: Boolean): Boolean =
    invitationAccepted && mediaPermissionsGranted

internal fun streamEndRowFilter(streamId: String): String = "id=eq.$streamId"
