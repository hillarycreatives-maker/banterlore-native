package com.banterlore.app.search

enum class SearchTab(val label: String) {
    ALL("All"),
    POSTS("Posts"),
    USERS("Users"),
    SONGS("Songs")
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
    val kind: SuggestionKind
)

data class SearchPerson(
    val userId: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val isVerified: Boolean = false,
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
    val mediaUrls: List<String> = emptyList(),
    val bgColor: String? = null,
    val viewsCount: Long = 0L,
    val likesCount: Long = 0L,
    val commentsCount: Long = 0L,
    val repostsCount: Long = 0L,
    val isLiked: Boolean = false,
    val isReposted: Boolean = false,
    val createdAt: String = "",
    val authorName: String = "Creator",
    val authorHandle: String = "",
    val authorAvatar: String? = null,
    val isAuthorVerified: Boolean = false,
    val isAuthorFollowing: Boolean = false
) {
    val isVideo: Boolean
        get() {
            val t = postType.lowercase()
            if (t == "video" || t == "reel" || t == "short" || t == "movie" || t == "clip") return true
            val u = (mediaUrl ?: mediaUrls.firstOrNull()).orEmpty().lowercase()
            return u.contains(".mp4") || u.contains(".m3u8") || u.contains(".webm") || u.contains(".mov")
        }

    val videoUrl: String?
        get() {
            if (!isVideo) return null
            return mediaUrl?.takeIf { it.startsWith("http") }
                ?: mediaUrls.firstOrNull { it.startsWith("http") }
        }

    val imageUrls: List<String>
        get() {
            if (isVideo) return emptyList()
            val list = mediaUrls.filter { it.startsWith("http") }
            if (list.isNotEmpty()) return list
            return mediaUrl?.takeIf { it.startsWith("http") }?.let { listOf(it) } ?: emptyList()
        }

    val posterUrl: String?
        get() = thumbnailUrl?.takeIf { it.startsWith("http") && !it.endsWith(".mp4", true) }
            ?: imageUrls.firstOrNull()
}

data class SearchSongItem(
    val id: String,
    val title: String,
    val artistName: String,
    val coverUrl: String?,
    val audioUrl: String,
    val playCount: Long,
    val isOfficial: Boolean = false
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
    val recentSearches: List<String> = emptyList()
)

data class SearchResultsBundle(
    val people: List<SearchPerson> = emptyList(),
    val posts: List<SearchPostItem> = emptyList(),
    val songs: List<SearchSongItem> = emptyList(),
    val groups: List<SearchGroupItem> = emptyList()
)
