package com.banterlore.app.search

import androidx.activity.compose.BackHandler
import androidx.media3.common.Player
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tag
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
import kotlinx.coroutines.Job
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
    onOpenPost: (SearchPostItem) -> Unit,
    onOpenGroup: (String) -> Unit,
    onOpenGroupItem: ((SearchGroupItem) -> Unit)? = null,
    onOpenMessage: (userId: String, displayName: String, avatarUrl: String?) -> Unit,
    onOpenSubscribe: (String) -> Unit,
    onOpenGroupsDirectory: () -> Unit,
    onOpenLiveStream: (SearchLiveStreamItem) -> Unit = {},
    onOpenHashtag: (String) -> Unit = {},
    onOpenSound: (String) -> Unit = {},
    onOpenCatalogSong: (SearchCatalogSongItem) -> Unit = {},
    onRequireAuth: () -> Unit = {},
    onSharePost: (postId: String, caption: String) -> Unit
) {
    val context = LocalContext.current
    val preferenceAccountId = com.banterlore.app.upload.SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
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
    val hasVideoError by videoPool.hasError.collectAsStateWithLifecycle()
    val isMuted by videoPool.isMuted.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf(initialQuery) }
    var submittedQuery by remember { mutableStateOf(initialQuery.trim()) }
    var hasSubmittedQuery by remember { mutableStateOf(initialQuery.trim().isNotEmpty()) }
    var isInputFocused by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(SearchTab.ALL) }
    var activeCommentPost by remember { mutableStateOf<SearchPostItem?>(null) }
    var activeSharePost by remember { mutableStateOf<SearchPostItem?>(null) }
    var transitioningPostId by remember { mutableStateOf<String?>(null) }
    val feedRepoForComments = remember(context) { com.banterlore.app.feed.SupabaseFeedRepository(context) }

    val initialCached = remember { repository.getCachedDiscovery() }
    val initialCachedPosts = remember { repository.getCachedDiscoveryPosts() }
    var discovery by remember { mutableStateOf(initialCached ?: SearchDiscoveryBundle()) }
    var loadingDiscovery by remember { mutableStateOf(initialCached == null && initialCachedPosts.isEmpty()) }
    var discoveryPosts by remember { mutableStateOf(initialCachedPosts) }
    var discoveryOffset by remember { mutableIntStateOf(if (initialCachedPosts.isNotEmpty()) initialCachedPosts.size else 0) }
    var loadingMoreDiscovery by remember { mutableStateOf(false) }
    var feedLoopCounter by remember { mutableIntStateOf(0) }

    var suggestions by remember { mutableStateOf<List<SearchSuggestionItem>>(emptyList()) }
    var suggestionsDismissedByScroll by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(SearchResultsBundle()) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var searchRunId by remember { mutableIntStateOf(0) }

    val discoveryListState = rememberLazyListState()
    val resultsListState = remember(searchRunId) { LazyListState() }
    val isShowingResults = submittedQuery.isNotBlank()
    val activeListState = if (isShowingResults) resultsListState else discoveryListState

    val showSuggestions = isInputFocused && !hasSubmittedQuery && !suggestionsDismissedByScroll &&
        query.trim().isNotEmpty() && suggestions.isNotEmpty()

    fun dismissSuggestionsAndKeyboard() {
        isInputFocused = false
        suggestionsDismissedByScroll = true
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun executeSearch(term: String) {
        val clean = term.trim()
        searchJob?.cancel()
        query = clean
        hasSubmittedQuery = true
        suggestions = emptyList()
        dismissSuggestionsAndKeyboard()
        if (clean.isEmpty()) {
            submittedQuery = ""
            NativeSearchActivity.activeSearchQuery = ""
            results = SearchResultsBundle()
            searching = false
            errorMsg = null
            return
        }
        submittedQuery = clean
        NativeSearchActivity.activeSearchQuery = clean
        activeTab = SearchTab.ALL
        searchRunId += 1
        results = SearchResultsBundle()
        searching = true
        errorMsg = null
        val updatedRecent = repository.saveRecentSearch(clean)
        discovery = discovery.copy(recentSearches = updatedRecent)
        searchJob = scope.launch {
            repository.searchAll(clean).fold(
                onSuccess = { results = it },
                onFailure = { errorMsg = it.message ?: "Search failed" }
            )
            searching = false
        }
    }

    fun clearSearchToDiscovery() {
        searchJob?.cancel()
        query = ""
        submittedQuery = ""
        NativeSearchActivity.activeSearchQuery = ""
        hasSubmittedQuery = false
        suggestions = emptyList()
        results = SearchResultsBundle()
        searching = false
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
                    videoPool.releaseDecoder()
                    com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(context)
                }
                Lifecycle.Event.ON_RESUME -> {
                    // Returning from a profile/post is not a new Search session.
                    // Keep the current discovery list and its exact LazyListState position.
                    transitioningPostId = null
                    // Ensure stuck autocomplete dropdown never lingers on return from a post
                    if (hasSubmittedQuery) {
                        isInputFocused = false
                        suggestions = emptyList()
                    }
                    videoPool.resumeIfNeeded()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            videoPool.release()
            com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(context)
        }
    }

    // Back gesture: dismiss sheet -> dropdown -> clear results -> finish
    BackHandler(enabled = activeSharePost != null || activeCommentPost != null || showSuggestions || isShowingResults) {
        when {
            activeSharePost != null -> activeSharePost = null
            activeCommentPost != null -> activeCommentPost = null
            showSuggestions -> dismissSuggestionsAndKeyboard()
            isShowingResults -> clearSearchToDiscovery()
        }
    }

    // Initial discovery load (fresh session rotation every time Search opens)
    LaunchedEffect(Unit) {
        com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed()
        loadingDiscovery = true
        val bundle = repository.loadDiscovery()
        discovery = bundle
        val initialFeed = repository.loadDiscoveryFeedPage(offset = 0, limit = 10)
        if (initialFeed.isNotEmpty() || discoveryPosts.isEmpty()) {
            discoveryPosts = initialFeed
            discoveryOffset = initialFeed.size.coerceAtLeast(10)
        }
        loadingDiscovery = false
    }

    // Search refreshes only when a genuinely new Search screen session is created.
    // Child Activities (profiles/posts/messages) must never rotate or replace this feed.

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

    // Auto-hide suggestion dropdown on scroll WITHOUT hiding keyboard mid-fling (prevents viewport jump)
    LaunchedEffect(activeListState) {
        snapshotFlow { activeListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling && isInputFocused) {
                    suggestionsDismissedByScroll = true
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
    val activeSearchVideoPost = visibleFeedPosts.firstOrNull { it.id == activeVideoPostId && it.isVideo }

    // Search playback contributes the same watch/completion/rewatch signals as Explore.
    // Only time reported by the active ExoPlayer while it is actually playing is accumulated.
    LaunchedEffect(activeVideoPostId, preferenceAccountId) {
        val post = activeSearchVideoPost ?: return@LaunchedEffect
        val rawPostId = post.id.substringBefore("_c")
        var hasMarkedSeen = false
        var watchedMs = 0L
        var durationMs = 0L
        var completed = false
        var lastTickMs = System.currentTimeMillis()
        try {
            while (true) {
                delay(250L)
                val now = System.currentTimeMillis()
                val delta = (now - lastTickMs).coerceAtLeast(0L)
                lastTickMs = now
                val player = videoPool.getPlayerOrNull()
                if (player != null) {
                    if (player.duration > 0L) durationMs = player.duration
                    if (player.isPlaying && player.playbackState == Player.STATE_READY) {
                        watchedMs += delta
                        if (!hasMarkedSeen && watchedMs >= 1_500L) {
                            com.banterlore.app.feed.FeedRotationManager.markSeen(context, post.postType, rawPostId)
                            hasMarkedSeen = true
                        }
                    }
                    if (durationMs > 0L && player.isPlaying &&
                        player.currentPosition >= (durationMs - maxOf(1_000L, durationMs / 20L))
                    ) completed = true
                }
            }
        } finally {
            com.banterlore.app.feed.FeedRotationManager.recordPlaybackFeedback(
                context = context,
                postId = rawPostId,
                creatorId = post.userId,
                caption = post.caption,
                watchedMs = watchedMs,
                durationMs = durationMs,
                completed = completed,
                expectedAccountId = preferenceAccountId,
                itemType = post.postType
            )
        }
    }

    LaunchedEffect(activeListState, postsByKey, activeTab, isShowingResults) {
        if (isShowingResults && activeTab != SearchTab.ALL && activeTab != SearchTab.POSTS) {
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

    // Mark visible discovery recommendation posts as seen after 400ms so re-opening Search rotates them out
    LaunchedEffect(discoveryListState, discoveryPosts, isShowingResults) {
        if (isShowingResults || discoveryPosts.isEmpty()) return@LaunchedEffect
        val seenThisVisit = HashSet<String>()
        snapshotFlow {
            val info = discoveryListState.layoutInfo
            val vStart = info.viewportStartOffset
            val vEnd = info.viewportEndOffset
            info.visibleItemsInfo.mapNotNull { item ->
                val post = postsByKey[item.key] ?: return@mapNotNull null
                val start = item.offset
                val end = item.offset + item.size
                val vis = (minOf(end, vEnd) - maxOf(start, vStart)).coerceAtLeast(0)
                if (vis.toFloat() / item.size.coerceAtLeast(1) >= 0.40f) post else null
            }
        }
            .distinctUntilChanged()
            .collect { visible ->
                if (visible.isEmpty()) return@collect
                delay(400L)
                visible.forEach { post ->
                    val rawId = post.id.substringBefore("_c")
                    if (seenThisVisit.add(rawId)) {
                        com.banterlore.app.feed.FeedRotationManager.markSeen(context, post.postType, rawId)
                    }
                }
            }
    }

    fun handleToggleFollowOnPost(post: SearchPostItem) {
        if (!repository.isAuthenticated()) {
            videoPool.pause()
            onRequireAuth()
            return
        }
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
        if (!repository.isAuthenticated()) {
            videoPool.pause()
            onRequireAuth()
            return
        }
        val rawPostId = post.id.substringBefore("_c")
        val targetLiked = !post.isLiked
        val preferenceAccountId = com.banterlore.app.upload.SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
        val optDelta = if (targetLiked) 1L else -1L
        // Optimistic immediate UI feedback
        fun applyLikeState(liked: Boolean, delta: Long) {
            discoveryPosts = discoveryPosts.map {
                if (it.id == post.id) it.copy(isLiked = liked, likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
            }
            results = results.copy(
                posts = results.posts.map {
                    if (it.id == post.id) it.copy(isLiked = liked, likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
                }
            )
            activeCommentPost = activeCommentPost?.let { ap ->
                if (ap.id == post.id) ap.copy(isLiked = liked, likesCount = (ap.likesCount + delta).coerceAtLeast(0L)) else ap
            }
        }
        applyLikeState(targetLiked, optDelta)
        scope.launch {
            repository.toggleLike(rawPostId, post.postType, post.isLiked).fold(
                onSuccess = { nowLiked ->
                    com.banterlore.app.feed.FeedRotationManager.recordPreferenceSignal(
                        context = context,
                        postId = rawPostId,
                        creatorId = post.userId,
                        caption = post.caption,
                        signal = if (nowLiked) com.banterlore.app.feed.FeedPreferenceSignal.LIKED else com.banterlore.app.feed.FeedPreferenceSignal.UNLIKED,
                        expectedAccountId = preferenceAccountId
                    )
                    if (nowLiked != targetLiked) {
                        applyLikeState(nowLiked, if (nowLiked) 1L else -1L)
                    }
                },
                onFailure = { err ->
                    applyLikeState(post.isLiked, -optDelta)
                    android.widget.Toast.makeText(
                        context,
                        err.message ?: "Could not update like",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    fun handleToggleRepostOnPost(post: SearchPostItem) {
        if (!repository.isAuthenticated()) {
            videoPool.pause()
            onRequireAuth()
            return
        }
        val rawPostId = post.id.substringBefore("_c")
        val targetReposted = !post.isReposted
        val optDelta = if (targetReposted) 1L else -1L
        // Optimistic immediate UI feedback
        fun applyRepostState(reposted: Boolean, delta: Long) {
            discoveryPosts = discoveryPosts.map {
                if (it.id == post.id) it.copy(isReposted = reposted, repostsCount = (it.repostsCount + delta).coerceAtLeast(0L)) else it
            }
            results = results.copy(
                posts = results.posts.map {
                    if (it.id == post.id) it.copy(isReposted = reposted, repostsCount = (it.repostsCount + delta).coerceAtLeast(0L)) else it
                }
            )
            activeCommentPost = activeCommentPost?.let { ap ->
                if (ap.id == post.id) ap.copy(isReposted = reposted, repostsCount = (ap.repostsCount + delta).coerceAtLeast(0L)) else ap
            }
        }
        applyRepostState(targetReposted, optDelta)
        scope.launch {
            repository.toggleRepost(rawPostId, post.isReposted, post.postType).fold(
                onSuccess = { nowReposted ->
                    if (nowReposted != targetReposted) {
                        applyRepostState(nowReposted, if (nowReposted) 1L else -1L)
                    }
                },
                onFailure = { err ->
                    applyRepostState(post.isReposted, -optDelta)
                    android.widget.Toast.makeText(
                        context,
                        err.message ?: "Could not update repost",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    fun handleShareOnPost(post: SearchPostItem) {
        activeSharePost = post
    }

    fun confirmShareOnPost(post: SearchPostItem) {
        val rawId = post.id.substringBefore("_c")
        val currentCount = (discoveryPosts.firstOrNull { it.id == post.id }
            ?: results.posts.firstOrNull { it.id == post.id }
            ?: post).sharesCount
        discoveryPosts = discoveryPosts.map {
            if (it.id == post.id) it.copy(sharesCount = it.sharesCount + 1L) else it
        }
        results = results.copy(
            posts = results.posts.map {
                if (it.id == post.id) it.copy(sharesCount = it.sharesCount + 1L) else it
            }
        )
        scope.launch {
            repository.recordShare(rawId, currentCount)
        }
    }

    fun incrementCommentCountOnPost(post: SearchPostItem) {
        discoveryPosts = discoveryPosts.map {
            if (it.id == post.id) it.copy(commentsCount = it.commentsCount + 1L) else it
        }
        results = results.copy(
            posts = results.posts.map {
                if (it.id == post.id) it.copy(commentsCount = it.commentsCount + 1L) else it
            }
        )
        activeCommentPost = activeCommentPost?.let { ap ->
            if (ap.id == post.id) ap.copy(commentsCount = ap.commentsCount + 1L) else ap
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
                                    text = "Search people, posts, songs",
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
                                    suggestionsDismissedByScroll = false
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
                                        if (focusState.isFocused) {
                                            suggestionsDismissedByScroll = false
                                        }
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
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { executeSearch(query) }
                            .testTag("search_submit_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(BanterRed)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Search",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Filter chip row: sleek slim pills inside 48.dp touch targets
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(SearchTab.entries) { tab ->
                        val selected = tab == activeTab
                        val tabIcon = when (tab) {
                            SearchTab.ALL -> Icons.Filled.Search
                            SearchTab.POSTS -> Icons.Filled.Newspaper
                            SearchTab.USERS -> Icons.Filled.Group
                            SearchTab.SONGS -> Icons.Filled.MusicNote
                            SearchTab.NOT_AVAILABLE -> Icons.Filled.LibraryMusic
                            SearchTab.HASHTAGS -> Icons.Filled.Tag
                            SearchTab.SOUNDS -> Icons.Filled.GraphicEq
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable {
                                    activeTab = tab
                                    dismissSuggestionsAndKeyboard()
                                }
                                .testTag("search_tab_${tab.name.lowercase()}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                color = if (selected) BanterRed else BanterSurface,
                                shape = RoundedCornerShape(15.dp),
                                border = if (selected) null else BorderStroke(BanterHairlineBorderWidth, BanterBorder),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = tabIcon,
                                        contentDescription = null,
                                        tint = if (selected) Color.White else BanterMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = tab.label,
                                        color = if (selected) Color.White else BanterText,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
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
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clickable { executeSearch(term) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Surface(
                                            color = BanterSurface,
                                            shape = RoundedCornerShape(14.dp),
                                            border = BorderStroke(BanterHairlineBorderWidth, BanterBorder),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    Icons.Filled.History,
                                                    contentDescription = null,
                                                    tint = BanterMuted,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    text = term,
                                                    color = BanterText,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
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
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                discovery.trendingWords.forEach { topic ->
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clickable { executeSearch(topic.label) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Surface(
                                            color = BanterSurface,
                                            shape = RoundedCornerShape(14.dp),
                                            border = BorderStroke(BanterHairlineBorderWidth, BanterBorder),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    Icons.Filled.TrendingUp,
                                                    contentDescription = null,
                                                    tint = BanterRed,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    text = topic.label,
                                                    color = BanterText,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Normal,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // LIVE STREAMS
                    if (discovery.liveStreams.isNotEmpty()) {
                        item(key = "discovery_live_section") {
                            Spacer(Modifier.height(6.dp))
                            LiveStreamCarouselSection(
                                title = "LIVE NOW",
                                streams = discovery.liveStreams,
                                onOpenLive = { stream ->
                                    videoPool.pause()
                                    onOpenLiveStream(stream)
                                }
                            )
                        }
                    }

                    // TRENDING PUBLIC GROUPS (horizontal left/right scrollable LazyRow)
                    if (discovery.groups.isNotEmpty()) {
                        item(key = "groups_header") {
                            Spacer(Modifier.height(6.dp))
                            SectionHeaderRow(
                                title = "TRENDING PUBLIC GROUPS",
                                icon = Icons.Filled.Group,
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
                                            if (onOpenGroupItem != null) onOpenGroupItem(group) else onOpenGroup(group.id)
                                        },
                                        modifier = Modifier.width(188.dp)
                                    )
                                }
                            }
                        }
                    }

                    // TRENDING ON BANTERLORE + Live across X members (no truncation)
                    item(key = "trending_feed_header") {
                        Spacer(Modifier.height(8.dp))
                        val membersText = if (discovery.totalMemberCount > 0L) {
                            val n = discovery.totalMemberCount
                            "Live across $n ${if (n == 1L) "member" else "members"}"
                        } else null
                        SectionHeaderRow(
                            title = "TRENDING",
                            icon = Icons.Filled.TrendingUp,
                            trailingMutedText = membersText
                        )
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
                            val isSongPlaying = post.isSong && audioState.trackId == rawId && audioState.isPlaying
                            val toggleSong: () -> Unit = {
                                val audioUrl = post.audioUrl.orEmpty()
                                if (audioUrl.isNotBlank()) {
                                    videoPool.pause()
                                    if (isSongPlaying) {
                                        NativeAudioManager.pause()
                                    } else {
                                        NativeAudioManager.play(
                                            context = context,
                                            audioUrl = audioUrl,
                                            title = post.caption.ifBlank { "Untitled Song" },
                                            artist = post.artistName?.takeIf { it.isNotBlank() } ?: post.authorName,
                                            artworkUrl = post.posterUrl.orEmpty(),
                                            trackId = rawId
                                        )
                                    }
                                }
                            }
                            FacebookPostCard(
                                post = post,
                                isSelf = post.userId == repository.currentUserId(),
                                videoPool = videoPool,
                                isActiveVideo = activeVideoPostId == post.id,
                                firstFrameRendered = firstFrameRendered && activeVideoPostId == post.id,
                                isVideoBuffering = isVideoBuffering && activeVideoPostId == post.id,
                                isVideoPlaying = isVideoPlaying && activeVideoPostId == post.id,
                                isMuted = isMuted,
                                isVideoError = hasVideoError && activeVideoPostId == post.id,
                                onRetryVideo = { videoPool.retryActiveVideo(post.id, post.videoUrl.orEmpty()) },
                                isSongPlaying = isSongPlaying,
                                onToggleSongPlay = toggleSong,
                                suppressPauseOverlay = transitioningPostId == post.id,
                                onOpenAuthor = {
                                    videoPool.pause()
                                    onOpenUser(post.userId)
                                },
                                onOpenPost = {
                                    val rawId = post.id.substringBefore("_c")
                                    com.banterlore.app.feed.FeedRotationManager.markSeen(context, post.postType, rawId)
                                    if (post.isSong && !post.audioUrl.isNullOrBlank()) {
                                        toggleSong()
                                    } else {
                                        transitioningPostId = post.id
                                        videoPool.releaseDecoder()
                                        NativeAudioManager.pause()
                                        onOpenPost(post)
                                    }
                                },
                                onToggleFollow = { handleToggleFollowOnPost(post) },
                                onSubscribe = {
                                    videoPool.pause()
                                    onOpenSubscribe(post.userId)
                                },
                                onToggleLike = { handleToggleLikeOnPost(post) },
                                onComment = {
                                    videoPool.pause()
                                    activeCommentPost = post
                                },
                                onToggleRepost = { handleToggleRepostOnPost(post) },
                                onShare = { handleShareOnPost(post) }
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
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(24.dp)
                            ) {
                                CircularProgressIndicator(color = BanterRed, strokeWidth = 2.5.dp)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "Searching across BanterLore & music catalog...",
                                    color = BanterMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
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
                            SearchTab.ALL -> results.liveStreams.isNotEmpty() ||
                                results.people.isNotEmpty() || results.posts.isNotEmpty() ||
                                results.songs.isNotEmpty() || results.catalogSongs.isNotEmpty() ||
                                results.hashtags.isNotEmpty() || results.sounds.isNotEmpty() ||
                                results.groups.isNotEmpty()
                            SearchTab.POSTS -> results.posts.isNotEmpty()
                            SearchTab.USERS -> results.people.isNotEmpty()
                            SearchTab.SONGS -> results.songs.isNotEmpty()
                            SearchTab.NOT_AVAILABLE -> results.catalogSongs.isNotEmpty()
                            SearchTab.HASHTAGS -> results.hashtags.isNotEmpty()
                            SearchTab.SOUNDS -> results.sounds.isNotEmpty()
                        }

                        if (!hasAny) {
                            EmptyStateBlock(
                                icon = Icons.Filled.Search,
                                title = "No matches for \"$submittedQuery\"",
                                subtitle = when (activeTab) {
                                    SearchTab.NOT_AVAILABLE -> "No catalog tracks matched this search."
                                    SearchTab.HASHTAGS -> "No matching hashtags found."
                                    SearchTab.SOUNDS -> "No matching sounds found."
                                    else -> "Try a different name, keyword, hashtag, or song title."
                                }
                            )
                        } else {
                            LazyColumn(
                                state = resultsListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 28.dp)
                            ) {
                                // LIVE STREAMS (shown in All tab when matches exist)
                                if (activeTab == SearchTab.ALL && results.liveStreams.isNotEmpty()) {
                                    item(key = "res_live_section") {
                                        LiveStreamCarouselSection(
                                            title = "LIVE NOW",
                                            streams = results.liveStreams,
                                            onOpenLive = { stream ->
                                                videoPool.pause()
                                                onOpenLiveStream(stream)
                                            }
                                        )
                                    }
                                }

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
                                                if (!repository.isAuthenticated()) {
                                                    videoPool.pause()
                                                    onRequireAuth()
                                                } else {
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
                                        val isSongPlaying = post.isSong && audioState.trackId == rawId && audioState.isPlaying
                                        val toggleSong: () -> Unit = {
                                            val audioUrl = post.audioUrl.orEmpty()
                                            if (audioUrl.isNotBlank()) {
                                                videoPool.pause()
                                                if (isSongPlaying) {
                                                    NativeAudioManager.pause()
                                                } else {
                                                    NativeAudioManager.play(
                                                        context = context,
                                                        audioUrl = audioUrl,
                                                        title = post.caption.ifBlank { "Untitled Song" },
                                                        artist = post.artistName?.takeIf { it.isNotBlank() } ?: post.authorName,
                                                        artworkUrl = post.posterUrl.orEmpty(),
                                                        trackId = rawId
                                                    )
                                                }
                                            }
                                        }
                                        FacebookPostCard(
                                            post = post,
                                            isSelf = post.userId == repository.currentUserId(),
                                            videoPool = videoPool,
                                            isActiveVideo = activeVideoPostId == post.id,
                                            firstFrameRendered = firstFrameRendered && activeVideoPostId == post.id,
                                            isVideoBuffering = isVideoBuffering && activeVideoPostId == post.id,
                                            isVideoPlaying = isVideoPlaying && activeVideoPostId == post.id,
                                            isMuted = isMuted,
                                            isVideoError = hasVideoError && activeVideoPostId == post.id,
                                            onRetryVideo = { videoPool.retryActiveVideo(post.id, post.videoUrl.orEmpty()) },
                                            isSongPlaying = isSongPlaying,
                                            onToggleSongPlay = toggleSong,
                                            suppressPauseOverlay = transitioningPostId == post.id,
                                            onOpenAuthor = {
                                                videoPool.pause()
                                                onOpenUser(post.userId)
                                            },
                                            onOpenPost = {
                                                val rawId = post.id.substringBefore("_c")
                                                com.banterlore.app.feed.FeedRotationManager.markSeen(context, post.postType, rawId)
                                                if (post.isSong && !post.audioUrl.isNullOrBlank()) {
                                                    toggleSong()
                                                } else {
                                                    transitioningPostId = post.id
                                                    videoPool.releaseDecoder()
                                                    NativeAudioManager.pause()
                                                    onOpenPost(post)
                                                }
                                            },
                                            onToggleFollow = { handleToggleFollowOnPost(post) },
                                            onSubscribe = {
                                                videoPool.pause()
                                                onOpenSubscribe(post.userId)
                                            },
                                            onToggleLike = { handleToggleLikeOnPost(post) },
                                            onComment = {
                                                videoPool.pause()
                                                activeCommentPost = post
                                            },
                                            onToggleRepost = { handleToggleRepostOnPost(post) },
                                            onShare = { handleShareOnPost(post) }
                                        )
                                    }
                                }

                                // SONGS ("AVAILABLE SONGS" header matching old search)
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.SONGS) && results.songs.isNotEmpty()) {
                                    val songSlice = if (activeTab == SearchTab.ALL) results.songs.take(4) else results.songs
                                    item(key = "res_songs_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "AVAILABLE SONGS",
                                            icon = Icons.Filled.MusicNote,
                                            actionLabel = if (activeTab == SearchTab.ALL && results.songs.size > 4) "View all (${results.songs.size})" else null,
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

                                // HASHTAGS
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.HASHTAGS) && results.hashtags.isNotEmpty()) {
                                    val tagSlice = if (activeTab == SearchTab.ALL) results.hashtags.take(5) else results.hashtags
                                    item(key = "res_hashtags_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "HASHTAGS",
                                            actionLabel = if (activeTab == SearchTab.ALL && results.hashtags.size > 5) "View all (${results.hashtags.size})" else null,
                                            onAction = { activeTab = SearchTab.HASHTAGS }
                                        )
                                    }
                                    items(tagSlice, key = { "tag_${it.id}" }) { hashtag ->
                                        HashtagResultCard(
                                            hashtag = hashtag,
                                            onClick = {
                                                videoPool.pause()
                                                onOpenHashtag(hashtag.name)
                                            }
                                        )
                                    }
                                }

                                // SOUNDS
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.SOUNDS) && results.sounds.isNotEmpty()) {
                                    val soundSlice = if (activeTab == SearchTab.ALL) results.sounds.take(5) else results.sounds
                                    item(key = "res_sounds_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "SOUNDS",
                                            actionLabel = if (activeTab == SearchTab.ALL && results.sounds.size > 5) "View all (${results.sounds.size})" else null,
                                            onAction = { activeTab = SearchTab.SOUNDS }
                                        )
                                    }
                                    items(soundSlice, key = { "sound_${it.id}" }) { sound ->
                                        SoundResultCard(
                                            sound = sound,
                                            onClick = {
                                                videoPool.pause()
                                                onOpenSound(sound.id)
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
                                            icon = Icons.Filled.Group,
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
                                                        if (onOpenGroupItem != null) onOpenGroupItem(group) else onOpenGroup(group.id)
                                                    },
                                                    modifier = Modifier.width(196.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                // MUSIC CATALOG (horizontal compact carousel in All tab, full vertical list in Catalog tab)
                                if ((activeTab == SearchTab.ALL || activeTab == SearchTab.NOT_AVAILABLE) && results.catalogSongs.isNotEmpty()) {
                                    item(key = "res_catalog_header") {
                                        Spacer(Modifier.height(6.dp))
                                        SectionHeaderRow(
                                            title = "MUSIC CATALOG",
                                            icon = Icons.Filled.LibraryMusic,
                                            actionLabel = if (activeTab == SearchTab.ALL && results.catalogSongs.size > 1) {
                                                "View all (${results.catalogSongs.size})"
                                            } else null,
                                            onAction = { activeTab = SearchTab.NOT_AVAILABLE },
                                            trailingMutedText = if (activeTab == SearchTab.NOT_AVAILABLE) {
                                                "${results.catalogSongs.size} ${if (results.catalogSongs.size == 1) "song" else "songs"}"
                                            } else null
                                        )
                                    }
                                    if (activeTab == SearchTab.ALL) {
                                        item(key = "res_catalog_row") {
                                            LazyRow(
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                items(results.catalogSongs, key = { "cat_${it.id}" }) { cat ->
                                                    CompactCatalogSongCard(
                                                        song = cat,
                                                        onClick = {
                                                            videoPool.pause()
                                                            onOpenCatalogSong(cat)
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        items(results.catalogSongs, key = { "cat_${it.id}" }) { cat ->
                                            CatalogSongCard(
                                                song = cat,
                                                onClick = {
                                                    videoPool.pause()
                                                    onOpenCatalogSong(cat)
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
                        executeSearch(item.query)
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
            // Inline Comments Bottom Sheet (comment directly without leaving Search)
            activeCommentPost?.let { commentSearchPost ->
                val feedPost = remember(commentSearchPost) { commentSearchPost.toFeedPost() }
                com.banterlore.app.feed.PostCommentHubSheet(
                    post = feedPost,
                    isOpen = true,
                    onDismiss = { activeCommentPost = null },
                    onLikePost = { handleToggleLikeOnPost(commentSearchPost) },
                    onRepostPost = { handleToggleRepostOnPost(commentSearchPost) },
                    onCommentAdded = { incrementCommentCountOnPost(commentSearchPost) },
                    onSelectRecentPost = { recent ->
                        activeCommentPost = null
                        videoPool.pause()
                        onOpenPost(
                            SearchPostItem(
                                id = recent.id,
                                userId = recent.userId,
                                postType = recent.postType,
                                caption = "",
                                thumbnailUrl = recent.thumbnailUrl,
                                mediaUrl = recent.mediaUrl,
                                videoUrlRaw = if (recent.postType.equals("video", true)) recent.mediaUrl else null,
                                likesCount = recent.likesCount.toLong(),
                                authorName = commentSearchPost.authorName,
                                authorHandle = commentSearchPost.authorHandle,
                                authorAvatar = commentSearchPost.authorAvatar,
                                isAuthorVerified = commentSearchPost.isAuthorVerified,
                                createdAt = recent.createdAt
                            )
                        )
                    },
                    repository = feedRepoForComments
                )
            }

            // In-app BanterShareSheet (only increments share count on Banter send or selected app target)
            activeSharePost?.let { sharePost ->
                NativeBanterShareSheet(
                    post = sharePost,
                    onDismiss = { activeSharePost = null },
                    onShareCompleted = { confirmShareOnPost(sharePost) },
                    onRequireAuth = {
                        videoPool.pause()
                        onRequireAuth()
                    }
                )
            }
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    trailingMutedText: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = BanterRed,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = title,
                color = BanterMuted,
                fontFamily = PlusJakartaFontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        when {
            !actionLabel.isNullOrBlank() && onAction != null -> {
                TextButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = actionLabel,
                        color = BanterRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
            !trailingMutedText.isNullOrBlank() -> {
                Text(
                    text = trailingMutedText,
                    color = BanterMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}
