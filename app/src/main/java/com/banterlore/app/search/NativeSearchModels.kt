package com.banterlore.app.search

enum class SearchTab(val label: String) {
    ALL("All"),
    POSTS("Posts"),
    USERS("Users"),
    SONGS("Songs"),
    NOT_AVAILABLE("Not Available"),
    HASHTAGS("Hashtags"),
    SOUNDS("Sounds")
}

enum class SuggestionKind {
    RECENT,
    TRENDING,
    HASHTAG,
    USER,
    SONG
}

data class SearchSuggestionItem(
    val id: String,
    val query: String,
    val title: String,
    val subtitle: String = "",
    val avatarUrl: String? = null,
    val kind: SuggestionKind,
    val targetId: String? = null
)

data class SearchPerson(
    val userId: String,
    val profileId: String = "",
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val isVerified: Boolean = false,
    val isArtist: Boolean = false,
    val isFollowing: Boolean = false,
    val followersCount: Long = 0L,
    val followingCount: Long = 0L,
    val subscribersCount: Long = 0L
)

data class SearchPostItem(
    val id: String,
    val userId: String,
    val postType: String,
    val caption: String,
    val thumbnailUrl: String?,
    val mediaUrl: String?,
    val videoUrlRaw: String? = null,
    val mediaUrls: List<String> = emptyList(),
    val audioUrl: String? = null,
    val artistName: String? = null,
    val bgColor: String? = null,
    val viewsCount: Long = 0L,
    val likesCount: Long = 0L,
    val commentsCount: Long = 0L,
    val repostsCount: Long = 0L,
    val sharesCount: Long = 0L,
    val isLiked: Boolean = false,
    val isReposted: Boolean = false,
    val createdAt: String = "",
    val authorName: String = "BanterLore Member",
    val authorHandle: String = "",
    val authorAvatar: String? = null,
    val isAuthorVerified: Boolean = false,
    val isAuthorFollowing: Boolean = false,
    val discoveryBadge: String? = null
) {
    val isSong: Boolean
        get() = postType.equals("song", ignoreCase = true)

    val isVideo: Boolean
        get() {
            if (isSong) return false
            if (!videoUrlRaw.isNullOrBlank() && videoUrlRaw.startsWith("http")) return true
            val t = postType.lowercase()
            if (t == "video" || t == "reel" || t == "short" || t == "movie" || t == "clip") return true
            val u = (mediaUrl ?: mediaUrls.firstOrNull()).orEmpty().lowercase()
            return u.contains(".mp4") || u.contains(".m3u8") || u.contains(".webm") || u.contains(".mov")
        }

    val videoUrl: String?
        get() {
            if (!isVideo) return null
            return videoUrlRaw?.takeIf { it.startsWith("http") }
                ?: mediaUrl?.takeIf { it.startsWith("http") && !it.endsWith(".jpg", true) && !it.endsWith(".png", true) && !it.endsWith(".webp", true) }
                ?: mediaUrls.firstOrNull { it.startsWith("http") && !it.endsWith(".jpg", true) && !it.endsWith(".png", true) && !it.endsWith(".webp", true) }
                ?: mediaUrl?.takeIf { it.startsWith("http") }
        }

    val imageUrls: List<String>
        get() {
            if (isVideo || isSong) return emptyList()
            val list = mediaUrls.filter { it.startsWith("http") }
            if (list.isNotEmpty()) return list
            return mediaUrl?.takeIf { it.startsWith("http") }?.let { listOf(it) } ?: emptyList()
        }

    val posterUrl: String?
        get() = thumbnailUrl?.takeIf {
            it.startsWith("http") && !it.endsWith(".mp4", true) && !it.endsWith(".mov", true) && !it.endsWith(".webm", true)
        } ?: imageUrls.firstOrNull()

    fun toFeedPost(): com.banterlore.app.feed.FeedPost {
        val rawId = id.substringBefore("_c")
        val resolvedMedia = when {
            isVideo -> videoUrl.orEmpty()
            isSong -> audioUrl.orEmpty()
            imageUrls.isNotEmpty() -> imageUrls.first()
            else -> mediaUrl.orEmpty()
        }
        return com.banterlore.app.feed.FeedPost(
            id = rawId,
            userId = userId,
            username = authorHandle,
            displayName = authorName,
            userAvatar = authorAvatar,
            isVerified = isAuthorVerified,
            caption = caption,
            soundTitle = if (isSong) caption.ifBlank { "Song" } else "Original Sound",
            soundArtist = artistName ?: authorName,
            mediaUrl = resolvedMedia,
            mediaUrls = if (isVideo) emptyList() else imageUrls,
            thumbnailUrl = posterUrl,
            audioUrl = audioUrl,
            postType = postType,
            likesCount = likesCount.toInt().coerceAtLeast(0),
            commentsCount = commentsCount.toInt().coerceAtLeast(0),
            repostsCount = repostsCount.toInt().coerceAtLeast(0),
            viewsCount = viewsCount.toInt().coerceAtLeast(0),
            isLiked = isLiked,
            isReposted = isReposted,
            createdAt = createdAt
        )
    }
}

data class SearchSongItem(
    val id: String,
    val title: String,
    val artistName: String,
    val coverUrl: String?,
    val audioUrl: String,
    val playCount: Long = 0L,
    val style: String? = null,
    val artistUserId: String? = null,
    val isOfficial: Boolean = false,
    val isArtistVerified: Boolean = false
)

data class SearchCatalogSongItem(
    val id: String,
    val appleTrackId: String,
    val title: String,
    val artistName: String,
    val artistId: String?,
    val coverUrl: String?,
    val style: String?,
    val collectionName: String?,
    val artistOnBanterlore: Boolean = false,
    val artistUserId: String? = null
)

data class SearchHashtagItem(
    val id: String,
    val name: String,
    val useCount: Long = 0L
)

data class SearchSoundItem(
    val id: String,
    val title: String,
    val artist: String?,
    val playCount: Long = 0L
)

data class SearchLiveStreamItem(
    val id: String,
    val userId: String,
    val title: String,
    val displayName: String,
    val username: String,
    val avatarUrl: String?,
    val thumbnailUrl: String?,
    val viewerCount: Long = 1L,
    val modeLabel: String = "Single Stream"
)

data class SearchGroupItem(
    val id: String,
    val name: String,
    val description: String?,
    val avatarUrl: String?
)

data class TrendingTopic(
    val label: String,
    val count: Long = 0L,
    val isHashtag: Boolean = false
)

data class SearchDiscoveryBundle(
    val trendingWords: List<TrendingTopic> = emptyList(),
    val groups: List<SearchGroupItem> = emptyList(),
    val liveStreams: List<SearchLiveStreamItem> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val totalMemberCount: Long = 0L
)

data class SearchResultsBundle(
    val people: List<SearchPerson> = emptyList(),
    val posts: List<SearchPostItem> = emptyList(),
    val songs: List<SearchSongItem> = emptyList(),
    val catalogSongs: List<SearchCatalogSongItem> = emptyList(),
    val hashtags: List<SearchHashtagItem> = emptyList(),
    val sounds: List<SearchSoundItem> = emptyList(),
    val liveStreams: List<SearchLiveStreamItem> = emptyList(),
    val groups: List<SearchGroupItem> = emptyList()
)
