package com.banterlore.app.feed

import androidx.compose.runtime.Immutable

@Immutable
data class FeedPost(
    val id: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val userAvatar: String? = null,
    val isVerified: Boolean = false,
    val caption: String = "",
    val soundTitle: String = "Original Sound",
    val soundArtist: String = "BanterLore Artist",
    val mediaUrl: String = "",
    val mediaUrls: List<String> = emptyList(),
    val thumbnailUrl: String? = null,
    val audioUrl: String? = null,
    val postType: String = "video", // "video", "image", "photo", "audio", "text"
    val likesCount: Int = 0,
    val commentsCount: Int = 0,
    val repostsCount: Int = 0,
    val viewsCount: Int = 0,
    val giftsCount: Int = 0,
    val isLiked: Boolean = false,
    val isReposted: Boolean = false,
    val isFollowing: Boolean = false,
    val isSubscribed: Boolean = false,
    val downloadsLocked: Boolean = false,
    val commentsDisabled: Boolean = false,
    val createdAt: String = "",
    // Algorithm feed fields (server-ranked feed; defaults keep local ranking unchanged)
    val sharesCount: Int = 0,
    val savesCount: Int = 0,
    val isSaved: Boolean = false,
    val isBoosted: Boolean = false,
    val isPinned: Boolean = false,
    val rankScore: Double = 0.0,
    val rankReasons: List<String> = emptyList()
) {
    val isVideoPost: Boolean
        get() {
            val t = postType.trim().lowercase()
            if (t == "audio" || t == "song" || t == "song_clip") return false
            if (t == "video" || t == "reel" || t == "short" || t == "movie" || t == "clip") return true
            if (hasVideoExtension(mediaUrl)) return true
            return mediaUrls.any { hasVideoExtension(it) }
        }

    val allPhotos: List<String>
        get() {
            val t = postType.trim().lowercase()
            if (isVideoPost || t == "audio" || t == "song" || t == "song_clip" || t == "text") {
                return emptyList()
            }
            if (mediaUrls.isNotEmpty()) {
                val valid = mediaUrls.filter { it.isNotBlank() && !hasVideoExtension(it) }
                if (valid.isNotEmpty()) return valid
            }
            if (mediaUrl.isNotBlank() && !hasVideoExtension(mediaUrl) && (t == "image" || t == "photo")) {
                return listOf(mediaUrl)
            }
            return emptyList()
        }

    val isPhotoPost: Boolean
        get() {
            if (isVideoPost) return false
            val t = postType.trim().lowercase()
            return allPhotos.isNotEmpty() || t == "image" || t == "photo"
        }

    private fun hasVideoExtension(url: String?): Boolean {
        val clean = url?.trim()?.substringBefore("?")?.substringBefore("#")?.lowercase().orEmpty()
        return clean.endsWith(".mp4") ||
            clean.endsWith(".m3u8") ||
            clean.endsWith(".webm") ||
            clean.endsWith(".mov") ||
            clean.endsWith(".m4v") ||
            clean.endsWith(".mkv")
    }
}

@Immutable
data class PostComment(
    val id: String,
    val postId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val userAvatar: String? = null,
    val isVerified: Boolean = false,
    val text: String,
    val timeAgo: String = "just now",
    val likesCount: Int = 0,
    val isLiked: Boolean = false,
    val createdAt: String = ""
)

@Immutable
data class CreatorRecentPost(
    val id: String,
    val userId: String,
    val mediaUrl: String,
    val thumbnailUrl: String? = null,
    val postType: String = "video", // "video", "photo", "audio"
    val likesCount: Int = 0,
    val createdAt: String = ""
)

@Immutable
data class FloatingHeartParticle(
    val id: Long,
    val offsetX: Float, // relative lateral offset
    val startY: Float,
    val scale: Float,
    val rotation: Float
)

@Immutable
data class Story(
    val id: String,
    val title: String,
    val creator: String,
    val tag: String,
    val coverUrl: String,
    val avatarUrl: String? = null
)

@Immutable
data class PublishedSong(
    val id: String,
    val userId: String = "",
    val title: String,
    val artist: String,
    val handle: String,
    val avatarUrl: String? = null,
    val isVerified: Boolean = false,
    val style: String,
    val coverUrl: String,
    val audioUrl: String? = null,
    val createdAt: String = ""
)

@Immutable
data class FeedLoadResult(
    val posts: List<FeedPost>,
    val hasMore: Boolean = false,
    val errorMessage: String? = null,
    // Ranked pagination cursor (null when local fallback ranking served the page)
    val nextCursorScore: Double? = null,
    val nextCursorId: String? = null,
    val usedServerRanking: Boolean = false
)
