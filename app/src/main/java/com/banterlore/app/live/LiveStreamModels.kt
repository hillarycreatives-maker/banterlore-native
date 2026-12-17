package com.banterlore.app.live

enum class LiveMode(val wireValue: String, val label: String) {
    SOLO("solo", "Single Stream"),
    ROOMS("rooms", "Rooms"),
    TOGETHER("together", "Together");

    companion object {
        fun fromWire(raw: String?): LiveMode = when (raw?.trim()?.lowercase()) {
            "rooms" -> ROOMS
            "together" -> TOGETHER
            else -> SOLO
        }
    }
}

enum class LiveRole {
    HOST,
    VIEWER
}

data class LiveGiftItem(
    val id: String,
    val name: String,
    val emoji: String,
    val coins: Int,
    val category: String
)

data class LiveGiftGoal(
    val gift: LiveGiftItem,
    val target: Int,
    val current: Int = 0
)

data class LiveChatMessage(
    val id: String,
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val text: String,
    val isSystem: Boolean = false,
    val giftEmoji: String? = null,
    val giftName: String? = null,
    val giftCoins: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class RoomsPartner(
    val streamId: String,
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val title: String = ""
)

data class TogetherGuest(
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val agoraUid: Int = 0,
    val camOn: Boolean = true,
    val micOn: Boolean = true
)

data class TogetherJoinRequest(
    val userId: String,
    val displayName: String,
    val username: String = "",
    val avatarUrl: String? = null,
    val requestedAtMs: Long = System.currentTimeMillis()
)

data class LivePoll(
    val id: String,
    val question: String,
    val options: List<String>,
    val votes: Map<Int, Int> = emptyMap(),
    val myVoteIndex: Int? = null
)

data class LiveQuestion(
    val id: String,
    val userId: String,
    val displayName: String,
    val question: String,
    val isPinned: Boolean = false
)

data class FloatingHeart(
    val id: Long,
    val xFraction: Float,
    val colorArgb: Long
)

data class LiveStreamRecord(
    val id: String,
    val userId: String,
    val title: String,
    val streamKey: String,
    val roomType: LiveMode,
    val hostDisplayName: String,
    val hostUsername: String = "",
    val hostAvatarUrl: String? = null,
    val thumbnailUrl: String? = null,
    val welcomeMessage: String? = null,
    val viewerCount: Int = 1,
    val likesCount: Int = 0,
    val togetherSlots: Int = 4,
    val partnerStreamId: String? = null,
    val partnerUserId: String? = null,
    val partnerDisplayName: String? = null,
    val partnerAvatarUrl: String? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

object LiveLikeMath {
    val heartColorsArgb: List<Long> = listOf(
        0xFFFF2D55L, 0xFFFF3B30L, 0xFFFF9500L, 0xFFFFD60AL, 0xFF30D158L,
        0xFF00E5FFL, 0xFF5E5CE6L, 0xFFBF5AF2L, 0xFFFF7EB6L, 0xFF00F5D4L
    )

    /**
     * BanterLore signature time-minute last-digit liking logic matching web `aS()`:
     * minute % 10 -> 0 maps to 10; 1..5 -> +1..+5; 6..10 -> +1..+5.
     */
    fun likesForCurrentMinute(minute: Int = java.util.Calendar.getInstance().get(java.util.Calendar.MINUTE)): Int {
        val lastDigit = ((minute % 10) + 10) % 10
        val r = if (lastDigit == 0) 10 else lastDigit
        return if (r <= 5) r else r - 5
    }
}

data class AgoraStatusState(
    val engineReady: Boolean = false,
    val previewActive: Boolean = false,
    val channelJoined: Boolean = false,
    val channelName: String = "",
    val localUid: Int = 0,
    val isBroadcaster: Boolean = false,
    val isFrontCamera: Boolean = true,
    val isMicMuted: Boolean = false,
    val isCameraMuted: Boolean = false,
    val isTorchOn: Boolean = false,
    val isRemoteAudioMuted: Boolean = false,
    val remotePrimaryUids: Set<Int> = emptySet(),
    val secondaryJoined: Boolean = false,
    val secondaryRemoteUid: Int = 0,
    val connectionStateText: String = "Loading...",
    val errorMessage: String? = null
)

object BanterLiveGifts {
    val catalog: List<LiveGiftItem> = listOf(
        LiveGiftItem("velvet_rose", "Velvet Rose", "\uD83C\uDF39", 1, "Vibes"),
        LiveGiftItem("hot_espresso", "Hot Espresso", "\u2615", 5, "Vibes"),
        LiveGiftItem("fire_heart", "Fire Heart", "\u2764\uFE0F\u200D\uD83D\uDD25", 10, "Love"),
        LiveGiftItem("spill_tea", "Spill the Tea", "\uD83E\uDED6", 15, "Vibes"),
        LiveGiftItem("mic_drop", "Mic Drop", "\uD83C\uDFA4", 25, "Celebrate"),
        LiveGiftItem("crying_laugh", "Crying Laugh", "\uD83D\uDE02", 30, "Vibes"),
        LiveGiftItem("sweet_kiss", "Sweet Kiss", "\uD83D\uDC8B", 50, "Love"),
        LiveGiftItem("hype_horn", "Hype Horn", "\uD83D\uDCE3", 75, "Celebrate"),
        LiveGiftItem("diamond_ring", "Diamond Ring", "\uD83D\uDC8D", 100, "Love"),
        LiveGiftItem("champagne", "Champagne", "\uD83C\uDF7E", 150, "Celebrate"),
        LiveGiftItem("luxury_box", "Luxury Gift Box", "\uD83C\uDF81", 200, "Grand"),
        LiveGiftItem("golden_crown", "Golden Crown", "\uD83D\uDC51", 500, "Grand"),
        LiveGiftItem("heartstorm", "Heartstorm", "\uD83D\uDC96", 750, "Grand"),
        LiveGiftItem("hypercar", "Hypercar Drift", "\uD83C\uDFCE\uFE0F", 1500, "Grand"),
        LiveGiftItem("gold_superjet", "Gold Superjet", "\u2708\uFE0F", 3000, "Grand")
    )
}

object AgoraChannelMath {
    const val AGORA_APP_ID = "a003618eaa434a408d60897ed33dfb61"

    /**
     * Exact deterministic FNV-1a 32-bit hash matching the web bundle's BL_userIdToAgoraUid
     * so native Android hosts/viewers and web clients derive the exact same numeric Agora UID.
     */
    fun userIdToAgoraUid(userId: String?): Int {
        val clean = userId?.trim().orEmpty()
        if (clean.isEmpty()) {
            return (100_000 + (System.currentTimeMillis() % 89_000_000L)).toInt()
        }
        var h: Int = 0x811C9DC5.toInt()
        for (i in clean.indices) {
            h = h xor clean[i].code
            h *= 16777619
        }
        val unsigned = h.toLong() and 0xFFFFFFFFL
        return ((unsigned % 2_147_483_000L) + 1L).toInt()
    }

    /**
     * Exact deterministic channel name matching the web bundle's BL_streamToAgoraChannel.
     */
    fun streamIdToChannel(streamId: String?): String {
        val clean = (streamId ?: "live")
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .take(52)
            .ifEmpty { "room" }
        return "bl_live_$clean"
    }
}
