package com.banterlore.app.search

enum class SearchTab(val label: String) {
    TOP("Top"),
    PEOPLE("People"),
    POSTS("Posts"),
    MUSIC("Music"),
    GROUPS("Groups")
}

data class SearchPerson(
    val userId: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val bio: String?,
    val isVerified: Boolean = false,
    val isFollowing: Boolean = false
)

data class SearchPostItem(
    val id: String,
    val userId: String,
    val postType: String,
    val caption: String,
    val thumbnailUrl: String?,
    val mediaUrl: String?,
    val viewsCount: Long,
    val createdAt: String,
    val authorName: String,
    val authorHandle: String,
    val authorAvatar: String?
)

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

data class SearchResultsBundle(
    val people: List<SearchPerson> = emptyList(),
    val posts: List<SearchPostItem> = emptyList(),
    val songs: List<SearchSongItem> = emptyList(),
    val groups: List<SearchGroupItem> = emptyList()
)
