package com.banterlore.app.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.utils.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeSearchScreen(
    repository: SupabaseSearchRepository,
    initialQuery: String = "",
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenGroup: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val audioState by NativeAudioManager.state.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf(initialQuery) }
    var activeTab by remember { mutableStateOf(SearchTab.TOP) }
    var trending by remember { mutableStateOf<List<TrendingTopic>>(emptyList()) }
    var loadingTrending by remember { mutableStateOf(true) }
    var searching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(SearchResultsBundle()) }

    BackHandler(enabled = query.isNotBlank()) {
        query = ""
        results = SearchResultsBundle()
    }

    LaunchedEffect(Unit) {
        loadingTrending = true
        trending = repository.loadTrending()
        loadingTrending = false
    }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            results = SearchResultsBundle()
            errorMsg = null
            searching = false
            return@LaunchedEffect
        }
        delay(280)
        searching = true
        errorMsg = null
        repository.searchAll(clean).fold(
            onSuccess = { results = it },
            onFailure = { errorMsg = it.message ?: "Search failed" }
        )
        searching = false
    }

    Scaffold(
        containerColor = BanterBg,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("search_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(BanterSurface)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = BanterMuted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text("Search creators, videos, songs...", color = BanterMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(BanterRed),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_query_input")
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = BanterMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
        ) {
            if (query.isBlank()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.TrendingUp, contentDescription = "Trending", tint = BanterRed, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Trending on BanterLore", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                    if (loadingTrending) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = BanterRed, strokeWidth = 2.dp)
                            }
                        }
                    } else if (trending.isEmpty()) {
                        item {
                            EmptyStateBlock(
                                icon = Icons.Filled.Search,
                                title = "Discover creators & sounds",
                                subtitle = "Search usernames, captions, trending tags, or music tracks."
                            )
                        }
                    } else {
                        items(trending, key = { it.label }) { topic ->
                            Surface(
                                onClick = { query = topic.label },
                                color = BanterSurface,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 52.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = topic.label,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (topic.count > 0L) {
                                        Text(
                                            text = "${formatCompactCount(topic.count)} searches",
                                            color = BanterMuted,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SearchTab.entries) { tab ->
                        val selected = tab == activeTab
                        FilterChip(
                            selected = selected,
                            onClick = { activeTab = tab },
                            label = { Text(tab.label, fontWeight = FontWeight.SemiBold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BanterRed,
                                selectedLabelColor = Color.White,
                                containerColor = BanterSurface,
                                labelColor = BanterMuted
                            ),
                            border = null,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("search_tab_${tab.name.lowercase()}")
                        )
                    }
                }

                when {
                    searching -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = BanterRed)
                        }
                    }
                    errorMsg != null -> {
                        ErrorRetryBlock(message = errorMsg ?: "Search failed", onRetry = {
                            val q = query
                            query = ""
                            query = q
                        })
                    }
                    else -> {
                        val hasAny = results.people.isNotEmpty() || results.posts.isNotEmpty() ||
                            results.songs.isNotEmpty() || results.groups.isNotEmpty()
                        if (!hasAny) {
                            EmptyStateBlock(
                                icon = Icons.Filled.Search,
                                title = "No matches for \"$query\"",
                                subtitle = "Try another keyword, handle, or song title."
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (activeTab == SearchTab.TOP || activeTab == SearchTab.PEOPLE) {
                                    val peopleList = if (activeTab == SearchTab.TOP) results.people.take(5) else results.people
                                    if (peopleList.isNotEmpty()) {
                                        item { Text("People", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
                                        items(peopleList, key = { "p_${it.userId}" }) { person ->
                                            PersonResultRow(
                                                person = person,
                                                isSelf = person.userId == repository.currentUserId(),
                                                onOpen = { onOpenUser(person.userId) },
                                                onToggleFollow = {
                                                    scope.launch {
                                                        repository.toggleFollow(person.userId, person.isFollowing).onSuccess { nowFollowing ->
                                                            results = results.copy(
                                                                people = results.people.map {
                                                                    if (it.userId == person.userId) it.copy(isFollowing = nowFollowing) else it
                                                                }
                                                            )
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }

                                if (activeTab == SearchTab.TOP || activeTab == SearchTab.MUSIC) {
                                    val songList = if (activeTab == SearchTab.TOP) results.songs.take(5) else results.songs
                                    if (songList.isNotEmpty()) {
                                        item {
                                            Spacer(Modifier.height(4.dp))
                                            Text("Songs & Sounds", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        }
                                        items(songList, key = { "s_${it.id}" }) { song ->
                                            val isCurrent = audioState.trackId == song.id && audioState.isPlaying
                                            SongResultRow(
                                                song = song,
                                                isPlaying = isCurrent,
                                                onPlayToggle = {
                                                    if (isCurrent) {
                                                        NativeAudioManager.pause()
                                                    } else {
                                                        NativeAudioManager.play(
                                                            context = context,
                                                            audioUrl = song.audioUrl,
                                                            title = song.title,
                                                            artist = song.artistName,
                                                            artworkUrl = song.coverUrl.orEmpty(),
                                                            trackId = song.id
                                                        )
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }

                                if (activeTab == SearchTab.TOP || activeTab == SearchTab.POSTS) {
                                    val postList = if (activeTab == SearchTab.TOP) results.posts.take(10) else results.posts
                                    if (postList.isNotEmpty()) {
                                        item {
                                            Spacer(Modifier.height(4.dp))
                                            Text("Posts", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        }
                                        items(postList, key = { "post_${it.id}" }) { post ->
                                            PostResultRow(post = post, onClick = {
                                                NativeAudioManager.pause()
                                                onOpenPost(post.id)
                                            })
                                        }
                                    }
                                }

                                if (activeTab == SearchTab.TOP || activeTab == SearchTab.GROUPS) {
                                    val groupList = if (activeTab == SearchTab.TOP) results.groups.take(5) else results.groups
                                    if (groupList.isNotEmpty()) {
                                        item {
                                            Spacer(Modifier.height(4.dp))
                                            Text("Groups", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                        }
                                        items(groupList, key = { "grp_${it.id}" }) { grp ->
                                            Surface(
                                                onClick = { onOpenGroup(grp.id) },
                                                color = BanterSurface,
                                                shape = RoundedCornerShape(14.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    BanterLoreAvatar(grp.avatarUrl, grp.name, size = 44.dp)
                                                    Spacer(Modifier.width(12.dp))
                                                    Column(Modifier.weight(1f)) {
                                                        Text(grp.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        if (!grp.description.isNullOrBlank()) {
                                                            Text(grp.description, color = BanterMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        }
                                                    }
                                                    Icon(Icons.Filled.Group, contentDescription = "Group", tint = BanterMuted)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonResultRow(
    person: SearchPerson,
    isSelf: Boolean,
    onOpen: () -> Unit,
    onToggleFollow: () -> Unit
) {
    Surface(
        onClick = onOpen,
        color = BanterSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BanterLoreAvatar(person.avatarUrl, person.displayName, size = 46.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.displayName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (person.isVerified) {
                        Spacer(Modifier.width(4.dp))
                        VerifiedCheckIcon(size = 14.dp)
                    }
                }
                if (person.username.isNotBlank()) {
                    Text("@${person.username}", color = BanterMuted, fontSize = 12.sp)
                }
            }
            if (!isSelf) {
                Button(
                    onClick = onToggleFollow,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (person.isFollowing) BanterSurfaceVariant else BanterRed
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text(if (person.isFollowing) "Following" else "Follow", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SongResultRow(
    song: SearchSongItem,
    isPlaying: Boolean,
    onPlayToggle: () -> Unit
) {
    Surface(
        onClick = onPlayToggle,
        color = BanterSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(BanterSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = song.title, tint = BanterRed)
                if (!song.coverUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = song.coverUrl,
                        contentDescription = song.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(song.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${song.artistName} • ${formatCompactCount(song.playCount)} plays", color = BanterMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onPlayToggle) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause song" else "Play song",
                    tint = BanterRed
                )
            }
        }
    }
}

@Composable
private fun PostResultRow(post: SearchPostItem, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = BanterSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(BanterSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.VideoLibrary, contentDescription = "Post preview", tint = BanterMuted)
                if (!post.thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = post.thumbnailUrl,
                        contentDescription = post.caption.ifBlank { "Post thumbnail" },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = post.caption.ifBlank { "${post.postType.replaceFirstChar { it.uppercase() }} post" },
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${post.authorName} • ${formatCompactCount(post.viewsCount)} views • ${formatRelativeTime(post.createdAt)}",
                    color = BanterMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
