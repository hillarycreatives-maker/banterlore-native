package com.banterlore.app.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.utils.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NativeSearchScreen(
    repository: SupabaseSearchRepository,
    initialQuery: String = "",
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenGroup: (String) -> Unit,
    onOpenMessage: (userId: String, displayName: String, avatarUrl: String?) -> Unit,
    onOpenSubscribe: (String) -> Unit,
    onOpenGroupsDirectory: () -> Unit,
    onSharePost: (postId: String, caption: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val audioState by NativeAudioManager.state.collectAsStateWithLifecycle()

    // Single pooled fast-start ExoPlayer + SimpleCache preloader
    val videoPool = remember(context) { NativeSearchVideoPool(context) }
    val activeVideoPostId by videoPool.activePostId.collectAsStateWithLifecycle()
    val firstFrameRendered by videoPool.firstFrameRendered.collectAsStateWithLifecycle()
    val isVideoBuffering by videoPool.isBuffering.collectAsStateWithLifecycle()
    val isVideoPlaying by videoPool.isPlaying.collectAsStateWithLifecycle()
    val isMuted by videoPool.isMuted.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf(initialQuery) }
    var submittedQuery by remember { mutableStateOf(initialQuery.trim()) }
    var hasSubmittedQuery by remember { mutableStateOf(initialQuery.trim().isNotEmpty()) }
    var isInputFocused by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(SearchTab.ALL) }

    var discovery by remember { mutableStateOf(SearchDiscoveryBundle()) }
    var loadingDiscovery by remember { mutableStateOf(true) }
    var discoveryPosts by remember { mutableStateOf<List<SearchPostItem>>(emptyList()) }
    var discoveryOffset by remember { mutableIntStateOf(0) }
    var loadingMoreDiscovery by remember { mutableStateOf(false) }
    var feedLoopCounter by remember { mutableIntStateOf(0) }

    var suggestions by remember { mutableStateOf<List<SearchSuggestionItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(SearchResultsBundle()) }

    val discoveryListState = rememberLazyListState()
    val resultsListState = rememberLazyListState()
    val isShowingResults = submittedQuery.isNotBlank()
    val activeListState = if (isShowingResults) resultsListState else discoveryListState

    val showSuggestions = isInputFocused && !hasSubmittedQuery &&
        query.trim().isNotEmpty() && suggestions.isNotEmpty()

    fun dismissSuggestionsAndKeyboard() {
        isInputFocused = false
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun executeSearch(term: String) {
        val clean = term.trim()
        query = clean
        hasSubmittedQuery = true
        suggestions = emptyList()
        dismissSuggestionsAndKeyboard()
        if (clean.isEmpty()) {
            submittedQuery = ""
            results = SearchResultsBundle()
            errorMsg = null
            return
        }
        submittedQuery = clean
        activeTab = SearchTab.ALL
        val updatedRecent = repository.saveRecentSearch(clean)
        discovery = discovery.copy(recentSearches = updatedRecent)
        scope.launch {
            resultsListState.scrollToItem(0)
            searching = true
            errorMsg = null
            repository.searchAll(clean).fold(
                onSuccess = { results = it },
                onFailure = { errorMsg = it.message ?: "Search failed" }
            )
            searching = false
        }
    }

    fun clearSearchToDiscovery() {
        query = ""
        submittedQuery = ""
        hasSubmittedQuery = false
        suggestions = emptyList()
        results = SearchResultsBundle()
        errorMsg = null
        activeTab = SearchTab.ALL
        dismissSuggestionsAndKeyboard()
    }

    fun loadMoreDiscovery() {
        if (loadingMoreDiscovery) return
        loadingMoreDiscovery = true
        scope.launch {
            val pageSize = 10
            val nextPage = repository.loadDiscoveryFeedPage(discoveryOffset, pageSize)
            if (nextPage.isNotEmpty()) {
                val existingIds = discoveryPosts.asSequence().map { it.id }.toHashSet()
                val fresh = nextPage.filter { it.id !in existingIds }
                if (fresh.isNotEmpty()) {
                    discoveryPosts = discoveryPosts + fresh
                } else {
                    // Seamless infinite loop: append cycled items with stable unique IDs for endless scroll
                    val cycle = ++feedLoopCounter
                    discoveryPosts = discoveryPosts + nextPage.map { it.copy(id = "${it.id}_c$cycle") }
                }
                discoveryOffset += pageSize
            }
            loadingMoreDiscovery = false
        }
    }

    // Lifecycle hygiene: pause video on background/navigation and release on dispose
    DisposableEffect(lifecycleOwner, videoPool) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    videoPool.pause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    // Ensure stuck autocomplete dropdown never lingers on return from a post
                    if (hasSubmittedQuery) {
                        isInputFocused = false
                        suggestions = emptyList()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            videoPool.release()
        }
    }

    // Back gesture: dismiss dropdown -> clear results -> finish
    BackHandler(enabled = showSuggestions || isShowingResults) {
        when {
            showSuggestions -> dismissSuggestionsAndKeyboard()
            isShowingResults -> clearSearchToDiscovery()
        }
    }

    // Initial discovery load
    LaunchedEffect(Unit) {
        loadingDiscovery = true
        val bundle = repository.loadDiscovery()
        discovery = bundle
        val initialFeed = repository.loadDiscoveryFeedPage(offset = 0, limit = 10)
        discoveryPosts = initialFeed
        discoveryOffset = 10
        loadingDiscovery = false
    }

    // Initial query support if launched with EXTRA_QUERY
    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) {
            executeSearch(initialQuery)
        }
    }

    // Debounced live autocomplete suggestions ONLY while actively typing & unsubmitted
    LaunchedEffect(query, isInputFocused, hasSubmittedQuery) {
        if (!isInputFocused || hasSubmittedQuery) {
            if (!isInputFocused || hasSubmittedQuery) suggestions = emptyList()
            return@LaunchedEffect
        }
        val clean = query.trim()
        if (clean.isEmpty()) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(180)
        suggestions = repository.fetchSuggestions(
            rawQuery = clean,
            recentSearches = discovery.recentSearches,
            trendingWords = discovery.trendingWords
        )
    }

    // Auto-dismiss dropdown immediately when user scrolls
    LaunchedEffect(activeListState) {
        snapshotFlow { activeListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling && isInputFocused) {
                    dismissSuggestionsAndKeyboard()
                }
            }
    }

    // Endless scroll trigger for Discovery "TRENDING & NEW" feed
    var lastLoadMoreAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(discoveryListState, discoveryPosts.size, isShowingResults) {
        if (isShowingResults || discoveryPosts.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val info = discoveryListState.layoutInfo
            val lastIdx = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            Pair(lastIdx, info.totalItemsCount)
        }
            .distinctUntilChanged()
            .collect { (lastIdx, total) ->
                val now = System.currentTimeMillis()
                if (total > 0 && lastIdx >= total - 4 && !loadingDiscovery && !loadingMoreDiscovery && now - lastLoadMoreAt > 1_000L) {
                    lastLoadMoreAt = now
                    loadMoreDiscovery()
                }
            }
    }

    // Strict 50% visibility inline video autoplay + next 2-3 video preloading
    val visibleFeedPosts = remember(isShowingResults, discoveryPosts, results.posts, activeTab) {
        when {
            !isShowingResults -> discoveryPosts
            activeTab == SearchTab.POSTS -> results.posts
            activeTab == SearchTab.ALL -> results.posts
            else -> emptyList()
        }
    }

    val postsByKey = remember(visibleFeedPosts) {
        visibleFeedPosts.associateBy { "post_${it.id}" }
    }

    LaunchedEffect(activeListState, postsByKey, activeTab, isShowingResults) {
        if (isShowingResults && (activeTab == SearchTab.USERS || activeTab == SearchTab.SONGS)) {
            videoPool.setActiveVideo(null, null)
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = activeListState.layoutInfo
            val viewportStart = info.viewportStartOffset
            val viewportEnd = info.viewportEndOffset
            var bestPost: SearchPostItem? = null
            var bestFraction = 0f
            var bestListIndex = -1

            for (item in info.visibleItemsInfo) {
                val post = postsByKey[item.key] ?: continue
                if (!post.isVideo || post.videoUrl.isNullOrBlank()) continue
                val itemStart = item.offset
                val itemEnd = item.offset + item.size
                val visiblePx = (minOf(itemEnd, viewportEnd) - maxOf(itemStart, viewportStart)).coerceAtLeast(0)
                val fraction = visiblePx.toFloat() / item.size.coerceAtLeast(1)
                if (fraction >= 0.50f && fraction > bestFraction) {
                    bestFraction = fraction
                    bestPost = post
                    bestListIndex = item.index
                }
            }
            Triple(bestPost?.id, bestPost?.videoUrl, bestListIndex)
        }
            .distinctUntilChanged()
            .collect { (winnerId, winnerUrl, _) ->
                videoPool.setActiveVideo(winnerId, winnerUrl)

                // Preload head bytes of next 3 upcoming videos for instant scroll playback
                val startIdx = if (winnerId != null) {
                    visibleFeedPosts.indexOfFirst { it.id == winnerId }.takeIf { it >= 0 }?.plus(1) ?: 0
                } else {
                    0
                }
                val upcomingUrls = visibleFeedPosts
                    .drop(startIdx)
                    .mapNotNull { it.videoUrl }
                    .take(3)
                videoPool.preloadUpcoming(upcomingUrls)
            }
    }

    fun handleToggleFollowOnPost(post: SearchPostItem) {
        if (post.userId.isBlank()) return
        scope.launch {
            repository.toggleFollow(post.userId, post.isAuthorFollowing).onSuccess { nowFollowing ->
                discoveryPosts = discoveryPosts.map {
                    if (it.userId == post.userId) it.copy(isAuthorFollowing = nowFollowing) else it
                }
                results = results.copy(
                    posts = results.posts.map {
                        if (it.userId == post.userId) it.copy(isAuthorFollowing = nowFollowing) else it
                    },
                    people = results.people.map {
                        if (it.userId == post.userId) it.copy(isFollowing = nowFollowing) else it
                    }
                )
            }
        }
    }

    fun handleToggleLikeOnPost(post: SearchPostItem) {
        val rawPostId = post.id.substringBefore("_c")
        scope.launch {
            repository.toggleLike(rawPostId, post.postType, post.isLiked).onSuccess { nowLiked ->
                val delta = if (nowLiked) 1L else -1L
                discoveryPosts = discoveryPosts.map {
                    if (it.id == post.id) it.copy(isLiked = nowLiked, likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
                }
                results = results.copy(
                    posts = results.posts.map {
                        if (it.id == post.id) it.copy(isLiked = nowLiked, likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
                    }
                )
            }
        }
    }

    fun handleToggleRepostOnPost(post: SearchPostItem) {
        val rawPostId = post.id.substringBefore("_c")
        scope.launch {
            repository.toggleRepost(rawPostId, post.isReposted).onSuccess { nowReposted ->
                val delta = if (nowReposted) 1L else -1L
                discoveryPosts = discoveryPosts.map {
                    if (it.id == post.id) it.copy(isReposted = nowReposted, repostsCount = (it.repostsCount + delta).coerceAtLeast(0L)) else it
                }
                results = results.copy(
                    posts = results.posts.map {
                        if (it.id == post.id) it.copy(isReposted = nowReposted, repostsCount = (it.repostsCount + delta).coerceAtLeast(0L)) else it
                    }
                )
            }
        }
    }

    Scaffold(
        containerColor = BanterBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BanterBg)
                    .statusBarsPadding()
            ) {
                // Facebook-style top bar: Back | Pill Input | Solid Red Search button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            videoPool.pause()
                            onBack()
                        },
                        modifier = Modifier.testTag("search_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = BanterText
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(BanterSurface)
                            .padding(start = 14.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = BanterMuted,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Search people, songs",
                                    color = BanterMuted,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = {
                                    query = it
                                    hasSubmittedQuery = false
                                    if (it.isBlank()) {
                                        suggestions = emptyList()
                                    }
                                },
                                singleLine = true,
                                textStyle = TextStyle(color = BanterText, fontSize = 14.sp),
                                cursorBrush = SolidColor(BanterRed),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { executeSearch(query) }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { focusState ->
                                        isInputFocused = focusState.isFocused
                                    }
                                    .testTag("search_query_input")
                            )
                        }
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    query = ""
                                    hasSubmittedQuery = false
                                    suggestions = emptyList()
                                    if (isShowingResults) clearSearchToDiscovery()
                                },
                                modifier = Modifier.testTag("search_clear_button")
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Clear search",
                                    tint = BanterMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { executeSearch(query) },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BanterRed,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("search_submit_button")
                    ) {
                        Text(
                            text = "Search",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Facebook-style Filter chip row: All, Posts, Users, Songs
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SearchTab.entries) { tab ->
                        val selected = tab == activeTab
                        FilterChip(
                            selected = selected,
                            onClick = {
                                activeTab = tab
                                dismissSuggestionsAndKeyboard()
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            },
                            shape = RoundedCornerShape(20.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BanterRed,
                                selectedLabelColor = Color.White,
                                containerColor = BanterSurface,
                                labelColor = BanterText
                            ),
                            border = if (selected) null else BorderStroke(1.dp, BanterBorder),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("search_tab_${tab.name.lowercase()}")
                        )
                    }
                }
                HorizontalDivider(color = BanterBorder, thickness = 0.5.dp)
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
        ) {
            if (!isShowingResults) {
                // DISCOVERY VIEW: Recent Searches + Suggested For You + Trending Public Groups + Endless Trending & New
                LazyColumn(
                    state = discoveryListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 28.dp)
                ) {
                    // RECENT SEARCHES
                    if (discovery.recentSearches.isNotEmpty()) {
                        item(key = "recent_header") {
                            SectionHeaderRow(
                                title = "RECENT SEARCHES",
                                actionLabel = "Clear",
                                onAction = {
                                    repository.clearRecentSearches()
                                    discovery = discovery.copy(recentSearches = emptyList())
                                }
                            )
                        }
                        item(key = "recent_chips") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                discovery.recentSearches.forEach { term ->
                                    Surface(
                                        onClick = { executeSearch(term) },
                                        color = BanterSurface,
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(1.dp, BanterBorder),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Filled.History,
                                                contentDescription = null,
                                                tint = BanterMuted,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = term,
                                                color = BanterText,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // SUGGESTED FOR YOU (Trending clickable words & hashtags)
                    if (discovery.trendingWords.isNotEmpty()) {
                        item(key = "suggested_header") {
                            SectionHeaderRow(title = "SUGGESTED FOR YOU")
                        }
                        item(key = "suggested_chips") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                discovery.trendingWords.forEach { topic ->
                                    Surface(
                                        onClick = { executeSearch(topic.label) },
                                        color = BanterSurface,
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(1.dp, BanterBorder),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Filled.TrendingUp,
                                                contentDescription = null,
                                                tint = BanterRed,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = topic.label,
                                                color = BanterText,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TRENDING PUBLIC GROUPS
                    if (discovery.groups.isNotEmpty()) {
                        item(key = "groups_header") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeaderRow(
                                title = "TRENDING PUBLIC GROUPS",
                                actionLabel = "Explore all",
                                onAction = {
                                    videoPool.pause()
                                    onOpenGroupsDirectory()
                                }
                            )
                        }
                        item(key = "groups_row") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(discovery.groups, key = { "dg_${it.id}" }) { group ->
                                    TrendingGroupCard(
                                        group = group,
                                        onOpenGroup = {
                                            videoPool.pause()
                                            onOpenGroup(group.id)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // TRENDING & NEW ENDLESS FEED
                    item(key = "trending_feed_header") {
                        Spacer(Modifier.height(8.dp))
                        SectionHeaderRow(title = "TRENDING & NEW")
                    }

                    if (loadingDiscovery && discoveryPosts.isEmpty()) {
                        item(key = "discovery_loading") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = BanterRed, strokeWidth = 2.5.dp)
                            }
                        }
                    } else {
                        items(discoveryPosts, key = { "post_${it.id}" }) { post ->
                            val rawId = post.id.substringBefore("_c")
                            FacebookPostCard(
                                post = post,
                                isSelf = post.userId == repository.currentUserId(),
                                videoPool = videoPool,
                                isActiveVideo = activeVideoPostId == post.id,
                                firstFrameRendered = firstFrameRendered && activeVideoPostId == post.id,
                                isVideoBuffering = isVideoBuffering && activeVideoPostId == post.id,
                                isVideoPlaying = isVideoPlaying && activeVideoPostId == post.id,
                                isMuted = isMuted,
                                onOpenAuthor = {
                                    videoPool.pause()
                                    onOpenUser(post.userId)
                                },
                                onOpenPost = {
                                    videoPool.pause()
                                    NativeAudioManager.pause()
                                    onOpenPost(rawId)
                                },
                                onToggleFollow = { handleToggleFollowOnPost(post) },
                                onSubscribe = {
                                    videoPool.pause()
                                    onOpenSubscribe(post.userId)
                                },
                                onToggleLike = { handleToggleLikeOnPost(post) },
                                onToggleRepost = { handleToggleRepostOnPost(post) },
                                onShare = { onSharePost(rawId, post.caption) }
                            )
                        }

                        if (loadingMoreDiscovery) {
                            item(key = "discovery_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(20.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = BanterRed,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // RESULTS VIEW
                when {
                    searching -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = BanterRed)
                        }
                    }
                    errorMsg != null -> {
                        ErrorRetryBlock(
                            message = errorMsg ?: "Search failed",
                            onRetry = { executeSearch(submittedQuery) }
                        )
                    }
                    else -> {
                        val hasAny = when (activeTab) {
                            SearchTab.ALL -> results.people.isNotEmpty() || results.posts.isNotEmpty() ||
                                results.songs.isNotEmpty() || results.groups.isNotEmpty()
                            SearchTab.POSTS -> results.posts.isNotEmpty()
                            SearchTab.USERS -> results.people.isNotEmpty()
                            SearchTab.SONGS -> results.songs.isNotEmpty()
                        }

                        if (!hasAny) {
                            EmptyStateBlock(
                                icon = Icons.Filled.Search,
                                title = "No matches for \"$submittedQuery\"",
                                subtitle = "Try a different name, keyword, hashtag, or song title."
                            )
                        } else {
                            LazyColumn(
                                state = resultsListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 28.dp)
                            ) {
                                // PEOPLE
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.USERS) && results.people.isNotEmpty()) {
                                    val peopleSlice = if (activeTab == SearchTab.ALL) results.people.take(3) else results.people
                                    item(key = "res_people_header") {
                                        SectionHeaderRow(
                                            title = "PEOPLE",
                                            actionLabel = if (activeTab == SearchTab.ALL && results.people.size > 3) "View all (${results.people.size})" else null,
                                            onAction = { activeTab = SearchTab.USERS }
                                        )
                                    }
                                    items(peopleSlice, key = { "person_${it.userId}" }) { person ->
                                        FacebookPersonCard(
                                            person = person,
                                            isSelf = person.userId == repository.currentUserId(),
                                            onOpenProfile = {
                                                videoPool.pause()
                                                onOpenUser(person.userId)
                                            },
                                            onToggleFollow = {
                                                scope.launch {
                                                    repository.toggleFollow(person.userId, person.isFollowing).onSuccess { nowFollowing ->
                                                        val delta = if (nowFollowing) 1L else -1L
                                                        results = results.copy(
                                                            people = results.people.map {
                                                                if (it.userId == person.userId) {
                                                                    it.copy(
                                                                        isFollowing = nowFollowing,
                                                                        followersCount = (it.followersCount + delta).coerceAtLeast(0L)
                                                                    )
                                                                } else it
                                                            }
                                                        )
                                                    }
                                                }
                                            },
                                            onSubscribe = {
                                                videoPool.pause()
                                                onOpenSubscribe(person.userId)
                                            },
                                            onMessage = {
                                                videoPool.pause()
                                                onOpenMessage(person.userId, person.displayName, person.avatarUrl)
                                            }
                                        )
                                    }
                                }

                                // POSTS
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.POSTS) && results.posts.isNotEmpty()) {
                                    val postSlice = if (activeTab == SearchTab.ALL) results.posts.take(10) else results.posts
                                    item(key = "res_posts_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "POSTS",
                                            actionLabel = if (activeTab == SearchTab.ALL && results.posts.size > 10) "View all (${results.posts.size})" else null,
                                            onAction = { activeTab = SearchTab.POSTS }
                                        )
                                    }
                                    items(postSlice, key = { "post_${it.id}" }) { post ->
                                        val rawId = post.id.substringBefore("_c")
                                        FacebookPostCard(
                                            post = post,
                                            isSelf = post.userId == repository.currentUserId(),
                                            videoPool = videoPool,
                                            isActiveVideo = activeVideoPostId == post.id,
                                            firstFrameRendered = firstFrameRendered && activeVideoPostId == post.id,
                                            isVideoBuffering = isVideoBuffering && activeVideoPostId == post.id,
                                            isVideoPlaying = isVideoPlaying && activeVideoPostId == post.id,
                                            isMuted = isMuted,
                                            onOpenAuthor = {
                                                videoPool.pause()
                                                onOpenUser(post.userId)
                                            },
                                            onOpenPost = {
                                                videoPool.pause()
                                                NativeAudioManager.pause()
                                                onOpenPost(rawId)
                                            },
                                            onToggleFollow = { handleToggleFollowOnPost(post) },
                                            onSubscribe = {
                                                videoPool.pause()
                                                onOpenSubscribe(post.userId)
                                            },
                                            onToggleLike = { handleToggleLikeOnPost(post) },
                                            onToggleRepost = { handleToggleRepostOnPost(post) },
                                            onShare = { onSharePost(rawId, post.caption) }
                                        )
                                    }
                                }

                                // SONGS
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.SONGS) && results.songs.isNotEmpty()) {
                                    val songSlice = if (activeTab == SearchTab.ALL) results.songs.take(5) else results.songs
                                    item(key = "res_songs_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "SONGS",
                                            actionLabel = if (activeTab == SearchTab.ALL && results.songs.size > 5) "View all (${results.songs.size})" else null,
                                            onAction = { activeTab = SearchTab.SONGS }
                                        )
                                    }
                                    items(songSlice, key = { "song_${it.id}" }) { song ->
                                        val isCurrent = audioState.trackId == song.id && audioState.isPlaying
                                        SearchSongCard(
                                            song = song,
                                            isPlaying = isCurrent,
                                            onPlayToggle = {
                                                videoPool.pause()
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

                                // GROUPS (shown in All tab when matches exist)
                                if (activeTab == SearchTab.ALL && results.groups.isNotEmpty()) {
                                    item(key = "res_groups_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "GROUPS",
                                            actionLabel = "Explore all",
                                            onAction = {
                                                videoPool.pause()
                                                onOpenGroupsDirectory()
                                            }
                                        )
                                    }
                                    item(key = "res_groups_row") {
                                        LazyRow(
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            items(results.groups, key = { "rg_${it.id}" }) { group ->
                                                TrendingGroupCard(
                                                    group = group,
                                                    onOpenGroup = {
                                                        videoPool.pause()
                                                        onOpenGroup(group.id)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Floating Autocomplete Dropdown (NEVER stays stuck after submit, chip tap, scroll, or resume!)
            if (showSuggestions) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.18f))
                        .clickable { dismissSuggestionsAndKeyboard() }
                )
                SearchSuggestionDropdown(
                    suggestions = suggestions,
                    onSelectSuggestion = { item ->
                        if (item.kind == SuggestionKind.USER) {
                            executeSearch(item.title)
                        } else {
                            executeSearch(item.query)
                        }
                    },
                    onFillSuggestion = { item ->
                        query = item.query
                        hasSubmittedQuery = false
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = BanterMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = actionLabel,
                    color = BanterRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
