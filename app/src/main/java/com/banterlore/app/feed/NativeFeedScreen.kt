package com.banterlore.app.feed
import android.os.SystemClock

import android.view.LayoutInflater
import android.view.TextureView
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.activity.compose.BackHandler
import coil.compose.AsyncImage
import com.banterlore.app.R
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.player.VideoPreloadManager
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.BanterRed
import com.banterlore.app.utils.LocalBanterPalette
import com.banterlore.app.utils.openWebRouteFallback
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NativeFeedScreen(
    repository: SupabaseFeedRepository,
    initialPostId: String? = null,
    initialPreviewPost: FeedPost? = null,
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val preloadManager = remember(context) { VideoPreloadManager(context.applicationContext) }
    var isAppResumed by remember { mutableStateOf(true) }
    // Elapsed-realtime moment the feed was last stopped (0 = not stopped).
    // Short navigation (notifications/search/chat/profile) must preserve
    // the post, position and audio; only a long background starts fresh.
    // The previous code reloaded + scrolled to page 0 and released the
    // player on EVERY return, then re-ranked onto the same deterministic
    // top post: sticky first post, lost place, full rebuffer.
    var stoppedAtElapsedMs by remember { mutableLongStateOf(0L) }
    var resumeEpoch by remember { mutableIntStateOf(0) }
    // Set by the resume observer when FeedSessionPolicy says fresh; the
    // LaunchedEffect below performs the reload once composition settles.
    var freshResumePending by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val stoppedAt = stoppedAtElapsedMs
                    stoppedAtElapsedMs = 0L
                    val decision = FeedSessionPolicy.decideResume(
                        backgroundedForMs = if (stoppedAt > 0L) {
                            SystemClock.elapsedRealtime() - stoppedAt
                        } else null,
                        coldStart = false,
                        paystackReturn = false,
                        accountChanged = false,
                        hasContent = true
                    )
                    if (decision == FeedSessionPolicy.ResumeDecision.FRESH_SESSION) {
                        // Long background / screen-off: drop the stale player
                        // and preloads, then reload a fresh ranked session.
                        preloadManager.releaseAll()
                        freshResumePending = true
                        resumeEpoch++
                    }
                    // Short return: keep posts, pager position and the warm
                    // pooled player; the surface play effect resumes the
                    // same post with its preserved mute/pause state.
                    isAppResumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    // Pause only. Releasing the player here forced a cold
                    // decoder + full rebuffer on every short return.
                    isAppResumed = false
                    preloadManager.pauseAll()
                    preloadManager.cancelPreloads()
                    FeedRotationManager.flushSyncAsync(context)
                }
                Lifecycle.Event.ON_STOP -> {
                    isAppResumed = false
                    if (stoppedAtElapsedMs == 0L) {
                        stoppedAtElapsedMs = SystemClock.elapsedRealtime()
                    }
                    preloadManager.pauseAll()
                    preloadManager.cancelPreloads()
                    FeedRotationManager.flushSyncAsync(context)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            preloadManager.releaseAll()
            FeedRotationManager.flushSyncAsync(context)
        }
    }

    var posts by remember(initialPreviewPost) {
        mutableStateOf(listOfNotNull(initialPreviewPost))
    }
    var isLoading by remember(initialPreviewPost) {
        mutableStateOf(initialPreviewPost == null)
    }
    var isLoadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var feedTab by remember { mutableStateOf(FeedTab.FOR_YOU) }
    var feedSessionSeed by remember { mutableLongStateOf(FeedRotationManager.getSessionSeed()) }
    var nextCursorScore by remember { mutableStateOf<Double?>(null) }
    var nextCursorId by remember { mutableStateOf<String?>(null) }
    var usedServerRanking by remember { mutableStateOf(false) }
    var hasResolvedFeedAccount by remember { mutableStateOf(false) }
    var feedAccountId by remember { mutableStateOf("anonymous") }
    val recordedViewKeys = remember(feedAccountId) { mutableSetOf<String>() }

    fun recordLoadedPostView(post: FeedPost) {
        if (post.id.isBlank()) return
        val viewKey = "${SupabaseFeedRepository.normalizeViewPostType(post.postType)}:${post.id}"
        if (!recordedViewKeys.add(viewKey)) return
        coroutineScope.launch {
            val updatedViews = repository.recordPostView(
                postId = post.id,
                postType = post.postType,
                ownerId = post.userId
            )
            if (updatedViews == null) {
                // A later successful load/revisit may retry after the repository's
                // bounded transient-network retry has also failed.
                recordedViewKeys.remove(viewKey)
                return@launch
            }
            if (updatedViews > 0) {
                posts = posts.map { current ->
                    if (current.id == post.id && updatedViews > current.viewsCount) {
                        current.copy(viewsCount = updatedViews)
                    } else current
                }
            }
        }
    }

    var stories by remember { mutableStateOf<List<Story>>(emptyList()) }
    var activeStory by remember { mutableStateOf<Story?>(null) }

    // User mute/pause choices survive navigating to a native screen
    // (notifications/search/chat/profile) and back: the resume reload can
    // dispose and recreate a post's surface, which used to reset
    // remember(post.id) state. Keyed by post id for this feed session.
    val userMutedByPostId = remember { mutableStateMapOf<String, Boolean>() }
    val userPausedByPostId = remember { mutableStateMapOf<String, Boolean>() }

    var activePhotoViewerPost by remember { mutableStateOf<FeedPost?>(null) }
    var activePhotoIndex by remember { mutableIntStateOf(0) }
    var activeCommentsPost by remember { mutableStateOf<FeedPost?>(null) }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { posts.size.coerceAtLeast(1) }
    )

    // Monotonic reload generation: concurrent reloads (initial, resume,
    // tab switch, account switch) previously raced and whichever finished
    // last won, resurrecting a stale first page. Only the newest reload
    // may publish results.
    var reloadGeneration by remember { mutableIntStateOf(0) }

    // var (not val) so the lambda can call itself when the account
    // changes mid-load; a val is unresolved inside its own initializer.
    var reloadFeed: () -> Unit = {}
    reloadFeed = {
        val generation = ++reloadGeneration
        coroutineScope.launch {
            val activeTab = feedTab
            FeedRotationManager.init(context)
            val activeAccountId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
            val accountChanged = hasResolvedFeedAccount && feedAccountId != activeAccountId
            if (accountChanged) {
                // Never leave the previous account's content visible while the new feed loads.
                posts = emptyList()
                stories = emptyList()
                userMutedByPostId.clear()
                userPausedByPostId.clear()
                hasMore = true
                isLoadingMore = false
                pagerState.scrollToPage(0)
                SupabaseFeedRepository.invalidateCachedPool()
                preloadManager.releaseAll()
            }
            feedAccountId = activeAccountId
            hasResolvedFeedAccount = true
            // Exactly one seed rotation per fresh load, after account scope
            // is resolved (init may itself rotate on account change). The
            // old code rotated twice, so the seed sent to get_ranked_feed
            // no longer matched FeedRotationManager's seed and the local
            // fallback pool keyed on a different session than pagination.
            // Pagination below reuses this seed so pages stay consistent.
            val loadSeed = FeedRotationManager.rotateSessionSeed()
            feedSessionSeed = loadSeed
            nextCursorScore = null
            nextCursorId = null
            if (posts.isEmpty()) isLoading = true
            loadError = null
            val targetDeferred = if (!initialPostId.isNullOrBlank()) {
                async { repository.getPostByIdFast(initialPostId) }
            } else {
                null
            }
            val feedDeferred = async {
                repository.getFeedPage(
                    tab = activeTab,
                    limit = 15,
                    cursorScore = null,
                    cursorId = null,
                    sessionSeed = loadSeed,
                    fallbackOffset = 0
                )
            }
            launch {
                val loadedStories = repository.getStories()
                if (generation == reloadGeneration && feedAccountId == activeAccountId) {
                    stories = loadedStories
                }
            }

            val rawTargetPost = targetDeferred?.await()
            val targetPost = if (rawTargetPost != null && initialPreviewPost != null && rawTargetPost.id == initialPreviewPost.id) {
                // Keep already-playing http video URL and video classification intact so page 0 never stutters or drops playback
                val previewHasHttpMedia = initialPreviewPost.mediaUrl.startsWith("http")
                val stableMediaUrl = when {
                    initialPreviewPost.isVideoPost && previewHasHttpMedia -> initialPreviewPost.mediaUrl
                    rawTargetPost.mediaUrl.startsWith("http") -> rawTargetPost.mediaUrl
                    previewHasHttpMedia -> initialPreviewPost.mediaUrl
                    else -> rawTargetPost.mediaUrl.ifBlank { initialPreviewPost.mediaUrl }
                }
                val preserveVideo = initialPreviewPost.isVideoPost || rawTargetPost.isVideoPost
                rawTargetPost.copy(
                    caption = rawTargetPost.caption.takeUnless { it.equals("null", true) || it.equals("undefined", true) }.orEmpty().ifBlank { initialPreviewPost.caption },
                    mediaUrl = stableMediaUrl,
                    mediaUrls = if (preserveVideo) emptyList() else rawTargetPost.mediaUrls.ifEmpty { initialPreviewPost.mediaUrls },
                    postType = if (preserveVideo) "video" else rawTargetPost.postType,
                    thumbnailUrl = rawTargetPost.thumbnailUrl ?: initialPreviewPost.thumbnailUrl,
                    likesCount = maxOf(rawTargetPost.likesCount, initialPreviewPost.likesCount),
                    commentsCount = maxOf(rawTargetPost.commentsCount, initialPreviewPost.commentsCount),
                    repostsCount = maxOf(rawTargetPost.repostsCount, initialPreviewPost.repostsCount),
                    viewsCount = maxOf(rawTargetPost.viewsCount, initialPreviewPost.viewsCount)
                )
            } else rawTargetPost

            // A newer reload (or an account switch mid-load) supersedes
            // this one: never publish its stale page over the fresh one.
            if (generation != reloadGeneration) return@launch
            val accountNow = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
            if (accountNow != activeAccountId) {
                // Account changed while loading: drop this account's page
                // and load the new account's feed instead of showing it.
                reloadFeed()
                return@launch
            }

            // Only push intermediate page 0 when no preview post was already on screen
            if (targetPost != null && initialPreviewPost == null) {
                val existingRest = posts.filterNot { it.id == targetPost.id }
                posts = listOf(targetPost) + existingRest
                isLoading = false
            }

            // Bounded wait: a hung ranked/fallback fetch must never leave
            // a blank feed or a stuck loading state; surface the existing
            // error/refresh UI instead.
            val res = withTimeoutOrNull(15_000L) { feedDeferred.await() }
                ?: FeedLoadResult(
                    posts = emptyList(),
                    hasMore = false,
                    errorMessage = "Feed took too long to load. Tap refresh to try again."
                )

            val pinnedTarget = when {
                targetPost != null -> targetPost
                !initialPostId.isNullOrBlank() -> initialPreviewPost ?: res.posts.firstOrNull { it.id == initialPostId }
                else -> null
            }

            val combined = if (pinnedTarget != null) {
                listOf(pinnedTarget) + res.posts.filterNot { it.id == pinnedTarget.id }
            } else {
                // Fresh session: demote everything this account/device saw
                // recently (not just the single previous first post). The
                // server seed jitter is only +0.05, so without this the
                // same deterministic top post wins every cold/long resume.
                FeedSessionPolicy.demoteRecentlySeen(
                    items = res.posts,
                    nowMs = System.currentTimeMillis(),
                    seed = loadSeed,
                    lastFirstId = FeedRotationManager.getLastFirstPostId(context),
                    getId = { it.id },
                    seenAtMs = { post ->
                        FeedRotationManager.getSeenEntry(context, post.postType, post.id)
                            ?.lastSeenAtMs ?: 0L
                    },
                    isPinned = { it.isPinned }
                )
            }
            if (generation != reloadGeneration) return@launch
            if (combined.isNotEmpty() || posts.isEmpty()) {
                posts = combined
                if (pagerState.pageCount > 0) {
                    pagerState.scrollToPage(0)
                }
            }
            hasMore = res.hasMore
            nextCursorScore = res.nextCursorScore
            nextCursorId = res.nextCursorId
            usedServerRanking = res.usedServerRanking
            if (posts.isEmpty()) {
                loadError = res.errorMessage
            }
            isLoading = false
        }
    }

    LaunchedEffect(initialPostId) {
        reloadFeed()
    }

    var tabSwitchCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(feedTab) {
        if (tabSwitchCount > 0) {
            posts = emptyList()
            isLoading = true
            hasMore = true
            pagerState.scrollToPage(0)
            reloadFeed()
        }
        tabSwitchCount++
    }

    // Only a long-background return (FeedSessionPolicy.FRESH_SESSION, set
    // by the lifecycle observer) starts a fresh recommendation session.
    // Short returns preserve post/position/audio and never reach here.
    // Explicit post links remain anchored to their requested post.
    LaunchedEffect(resumeEpoch, initialPostId) {
        if (resumeEpoch > 0 && freshResumePending && initialPostId.isNullOrBlank()) {
            freshResumePending = false
            reloadFeed()
        }
    }

    BackHandler(enabled = activeStory != null || activePhotoViewerPost != null || activeCommentsPost != null) {
        when {
            activeCommentsPost != null -> activeCommentsPost = null
            activePhotoViewerPost != null -> activePhotoViewerPost = null
            activeStory != null -> activeStory = null
        }
    }

    // Instantly pause and mute previous video if page changed away from the active video URL
    LaunchedEffect(pagerState.currentPage, posts) {
        val currentPost = posts.getOrNull(pagerState.currentPage)
        val activeVideoUrl = if (currentPost != null && !currentPost.isPhotoPost &&
            currentPost.postType != "audio" && currentPost.postType != "song" && currentPost.postType != "text"
        ) currentPost.mediaUrl else null
        preloadManager.pauseIfNotActive(activeVideoUrl)
    }

    // Pause background WebView/music audio whenever a video page becomes active,
    // and play attached native audio seamlessly for photo/text posts carrying audioUrl.
    LaunchedEffect(pagerState.currentPage, posts, isAppResumed, activeStory, activePhotoViewerPost, activeCommentsPost) {
        val current = posts.getOrNull(pagerState.currentPage)
        val isModalOpen = activeStory != null || activePhotoViewerPost != null || activeCommentsPost != null
        if (!isAppResumed || isModalOpen || current == null) {
            NativeAudioManager.stop()
        } else if (current.isPhotoPost || current.postType == "text" || current.postType == "audio" || current.postType == "song") {
            val soundUrl = current.audioUrl?.takeIf { it.startsWith("http") }
                ?: if (current.postType == "audio" || current.postType == "song") current.mediaUrl.takeIf { it.startsWith("http") } else null
            if (!soundUrl.isNullOrBlank()) {
                NativeAudioManager.play(
                    context = context,
                    audioUrl = soundUrl,
                    title = current.soundTitle,
                    artist = current.displayName,
                    artworkUrl = current.thumbnailUrl ?: current.userAvatar.orEmpty(),
                    trackId = current.id,
                    loop = true
                )
            } else {
                NativeAudioManager.stop()
            }
        } else {
            NativeAudioManager.stop()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            NativeAudioManager.pause()
        }
    }

    // Release inactive decoders once the pager settles so at most 1 hardware codec is held at rest.
    LaunchedEffect(pagerState.settledPage, posts, isAppResumed) {
        if (isAppResumed && posts.isNotEmpty()) {
            preloadManager.releaseInactivePlayers(pagerState.settledPage)
            val settledPost = posts.getOrNull(pagerState.settledPage)
            if (settledPost != null && settledPost.id.isNotBlank()) {
                FeedRotationManager.markSeen(context, settledPost.postType, settledPost.id)
                if (pagerState.settledPage == 0 && initialPostId.isNullOrBlank()) {
                    FeedRotationManager.setLastFirstPostId(context, settledPost.id)
                }
            }
        }
    }

    // Regular impressions do not require dwell time. Non-media items count as soon
    // as they become the active page; images/videos count only after successful load.
    LaunchedEffect(pagerState.currentPage, posts, isAppResumed, activeStory, activePhotoViewerPost, activeCommentsPost) {
        val currentPost = posts.getOrNull(pagerState.currentPage)
        val isModalOpen = activeStory != null || activePhotoViewerPost != null || activeCommentsPost != null
        if (!isAppResumed || isModalOpen || currentPost == null) return@LaunchedEffect
        val waitsForMediaLoad = currentPost.isPhotoPost ||
            (currentPost.postType != "audio" && currentPost.postType != "song" && currentPost.postType != "text")
        if (!waitsForMediaLoad) recordLoadedPostView(currentPost)
    }

    // Single coordinated preload pipeline (next 2 videos x 2 MB on one
    // lane, cancels out-of-window jobs) + automatic infinite pagination
    // near the end of the feed. No preloads while backgrounded.
    LaunchedEffect(pagerState.currentPage, posts, isAppResumed) {
        if (!isAppResumed) {
            preloadManager.cancelPreloads()
        } else if (posts.isNotEmpty()) {
            val videoUrlByIndex = posts.map {
                if (!it.isPhotoPost && it.postType != "audio" && it.postType != "song" && it.postType != "text") it.mediaUrl else ""
            }
            preloadManager.preloadUpcomingVideos(pagerState.currentPage, videoUrlByIndex)
            if (hasMore && !isLoadingMore && pagerState.currentPage >= posts.size - 3) {
                val paginationAccountId = feedAccountId
                val paginationGeneration = reloadGeneration
                isLoadingMore = true
                // Ranked keyset pagination; local fallback uses offset. A page
                // that dedupes to nothing still advances the cursor, so keep
                // fetching (bounded) instead of stalling at the end.
                var attempts = 0
                while (attempts < 3) {
                    attempts++
                    val existingIds = posts.mapTo(HashSet()) { it.id }
                    val next = repository.getFeedPage(
                        tab = feedTab,
                        limit = 20,
                        cursorScore = nextCursorScore,
                        cursorId = nextCursorId,
                        sessionSeed = feedSessionSeed,
                        fallbackOffset = posts.size,
                        existingIds = existingIds,
                        recentCreatorIds = posts.takeLast(2).map { it.userId }
                    )
                    // Account switch / fresh reload mid-pagination: drop
                    // this page instead of appending the old account's
                    // posts to the new feed.
                    if (paginationAccountId != feedAccountId ||
                        paginationGeneration != reloadGeneration
                    ) break
                    nextCursorScore = next.nextCursorScore
                    nextCursorId = next.nextCursorId
                    usedServerRanking = next.usedServerRanking
                    hasMore = next.hasMore
                    val unique = next.posts.filter { it.id !in existingIds }
                    if (unique.isNotEmpty()) {
                        posts = posts + unique
                        break
                    }
                    if (!next.hasMore || next.nextCursorId == null) break
                }
                isLoadingMore = false
            }
        }
    }

    var dwellPostId by remember { mutableStateOf<String?>(null) }
    var dwellStartedAtMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(pagerState.settledPage, posts, isAppResumed) {
        val settled = posts.getOrNull(pagerState.settledPage)
        val previousId = dwellPostId
        if (previousId != null && previousId != settled?.id && dwellStartedAtMs > 0L) {
            val dwellMs = SystemClock.elapsedRealtime() - dwellStartedAtMs
            val previous = posts.firstOrNull { it.id == previousId }
            val wasVideo = previous != null && !previous.isPhotoPost &&
                previous.postType != "audio" && previous.postType != "song" && previous.postType != "text"
            if (!wasVideo) {
                RankedFeedLogic.watchSignals(dwellMs, 0L, completed = false).forEach { signal ->
                    repository.recordFeedSignalAsync(previousId, signal, watchMs = dwellMs, durationMs = 0L)
                }
            }
        }
        if (settled != null && isAppResumed) {
            dwellPostId = settled.id
            dwellStartedAtMs = SystemClock.elapsedRealtime()
        }
    }

    val activePost = posts.getOrNull(pagerState.currentPage)
    val palette = LocalBanterPalette.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .testTag("native_feed_screen")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // =================================================================
            // 1. TOP NAVBAR: [← BACK]   Explore Feed   [Delete?] [X]
            // =================================================================
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.bg)
                    .statusBarsPadding()
                    .testTag("feed_top_navbar")
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    // Left: BACK pill button
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .minimumInteractiveComponentSize()
                            .clickable(onClick = onBack)
                            .testTag("native_feed_back_button"),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.surface)
                                .border(0.6.dp, palette.border, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = palette.text,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "BACK",
                                color = palette.text,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.8.sp
                            )
                        }
                    }

                    // Center: Explore title
                    Text(
                        text = "Explore Feed",
                        color = palette.text,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .testTag("feed_top_explore_title")
                    )

                    // Right: Optional Delete (own post) + Exit X button
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.align(Alignment.CenterEnd)
                    ) {
                        if (activePost != null && repository.isCurrentUser(activePost.userId)) {
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable {
                                        val targetId = activePost.id
                                        coroutineScope.launch {
                                            val ok = repository.deletePost(targetId)
                                            if (ok) {
                                                posts = posts.filterNot { it.id == targetId }
                                                Toast.makeText(context, "Post deleted", Toast.LENGTH_SHORT).show()
                                                if (posts.isEmpty()) onBack()
                                            } else {
                                                Toast.makeText(context, "Could not delete post", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    .testTag("native_feed_delete_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFFEF3154))
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete post",
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "DELETE",
                                        color = Color.White,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = 0.6.sp
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = reloadFeed,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("native_feed_refresh_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(palette.surface)
                                    .border(0.6.dp, palette.border, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh feed",
                                    tint = palette.text,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("native_feed_close_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(palette.surface)
                                    .border(0.6.dp, palette.border, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Exit",
                                    tint = palette.text,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = palette.border, thickness = 0.5.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("feed_tabs_row"),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FeedTab.entries.forEach { tab ->
                        val selected = feedTab == tab
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .background(if (selected) BanterRed else palette.surface)
                                .border(0.6.dp, if (selected) BanterRed else palette.border, CircleShape)
                                .clickable { if (feedTab != tab) feedTab = tab }
                                .padding(horizontal = 18.dp, vertical = 7.dp)
                                .testTag("feed_tab_${tab.rpcValue}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab.label,
                                color = if (selected) Color.White else palette.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                }
            }

            // =================================================================
            // 2. MIDDLE POST PANE (Clean full-bleed area between top bar and empty lower bar)
            // =================================================================
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black)
            ) {
                if (isLoading) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.bg),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = BanterRed)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "LOADING POST...",
                            color = palette.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.2.sp
                        )
                    }
                } else if (loadError != null && posts.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.bg)
                            .padding(32.dp)
                            .testTag("native_feed_error_state"),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = loadError ?: "Couldn't load feed",
                            color = palette.text,
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = reloadFeed,
                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("native_feed_retry_button")
                        ) {
                            Text("Try again", color = Color.White, fontWeight = FontWeight.Medium)
                        }
                    }
                } else if (posts.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(palette.bg)
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (feedTab == FeedTab.FOLLOWING) {
                                "Posts from people you follow will appear here. Follow creators to fill this feed."
                            } else {
                                "You're all caught up. No unseen posts are available right now."
                            },
                            color = palette.text,
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = reloadFeed,
                            border = BorderStroke(0.6.dp, palette.border),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("native_feed_empty_refresh_button")
                        ) {
                            Text(if (feedTab == FeedTab.FOLLOWING) "Check again" else "Check for new posts", color = palette.text)
                        }
                    }
                } else {
                    val snapFlingBehavior = PagerDefaults.flingBehavior(
                        state = pagerState,
                        pagerSnapDistance = PagerSnapDistance.atMost(1),
                        snapPositionalThreshold = 0.25f
                    )
                    VerticalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        key = { page -> posts.getOrNull(page)?.id ?: "page_$page" },
                        flingBehavior = snapFlingBehavior,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        val post = posts.getOrNull(page)
                        if (post != null) {
                            var photoMediaLoaded by remember(post.id) { mutableStateOf(false) }
                            LaunchedEffect(photoMediaLoaded, page, pagerState.currentPage, isAppResumed) {
                                if (post.isPhotoPost && photoMediaLoaded && isAppResumed &&
                                    pagerState.currentPage == page
                                ) {
                                    recordLoadedPostView(post)
                                }
                            }
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (post.isPhotoPost) {
                                    val photos = post.allPhotos
                                    if (photos.size <= 1) {
                                        val singlePhoto = photos.firstOrNull() ?: post.mediaUrl
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color(0xFF0E0F12))
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) {
                                                    activePhotoIndex = 0
                                                    activePhotoViewerPost = post
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (singlePhoto.isNotBlank()) {
                                                AsyncImage(
                                                    model = singlePhoto,
                                                    contentDescription = post.caption.ifBlank { "Photo post" },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    contentScale = ContentScale.FillWidth,
                                                    onSuccess = { photoMediaLoaded = true }
                                                )
                                            }
                                        }
                                    } else {
                                        val firstPhoto = photos.firstOrNull() ?: post.mediaUrl
                                        if (firstPhoto.isNotBlank()) {
                                            AsyncImage(
                                                model = firstPhoto,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                                onSuccess = { photoMediaLoaded = true }
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.Black.copy(alpha = 0.72f))
                                            )
                                        }

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .align(Alignment.Center)
                                                .padding(top = 56.dp, bottom = 56.dp)
                                        ) {
                                            FacebookPhotoGrid(
                                                photos = photos,
                                                cornerRadius = 0.dp,
                                                onPhotoClick = { clickedIndex ->
                                                    activePhotoIndex = clickedIndex
                                                    activePhotoViewerPost = post
                                                }
                                            )
                                        }
                                    }
                                } else if (post.postType == "audio" || post.postType == "song") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(Color(0xFF1F122B), Color(0xFF0E0E13), Color.Black)
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val cover = post.thumbnailUrl?.takeIf { it.isNotBlank() } ?: post.userAvatar
                                        if (!cover.isNullOrBlank()) {
                                            AsyncImage(
                                                model = cover,
                                                contentDescription = post.soundTitle,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                                alpha = 0.35f
                                            )
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 24.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(160.dp)
                                                    .clip(RoundedCornerShape(20.dp))
                                                    .background(Color(0xFF252530)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (!cover.isNullOrBlank()) {
                                                    AsyncImage(
                                                        model = cover,
                                                        contentDescription = post.soundTitle,
                                                        modifier = Modifier.fillMaxSize(),
                                                        contentScale = ContentScale.Crop
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = Icons.Default.MusicNote,
                                                        contentDescription = "Song artwork",
                                                        tint = Color(0xFFE11D48),
                                                        modifier = Modifier.size(64.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(14.dp))
                                            Text(
                                                text = post.caption.ifBlank { post.soundTitle },
                                                color = Color.White,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                } else if (post.postType == "text" && post.mediaUrl.isBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFF4C1D95), Color(0xFF9D174D), Color(0xFF0F172A))
                                                )
                                            )
                                            .padding(horizontal = 24.dp, vertical = 72.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = post.caption.ifBlank { "BanterLore" },
                                            color = Color.White,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Medium,
                                            lineHeight = 30.sp,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else {
                                    val isPageActive = isAppResumed &&
                                        pagerState.currentPage == page &&
                                        activeStory == null &&
                                        activePhotoViewerPost == null &&
                                        activeCommentsPost == null
                                    NativeVideoPlayerSurface(
                                        post = post,
                                        pageIndex = page,
                                        isActive = isPageActive,
                                        isAppResumed = isAppResumed,
                                        resumeEpoch = resumeEpoch,
                                        preloadManager = preloadManager,
                                        repository = repository,
                                        accountScope = feedAccountId,
                                        userMutedByPostId = userMutedByPostId,
                                        userPausedByPostId = userPausedByPostId,
                                        onContentLoaded = { recordLoadedPostView(post) }
                                    )
                                }

                                FeedOverlay(
                                    post = post,
                                    onPostUpdated = { updatedPost ->
                                        posts = posts.map { if (it.id == updatedPost.id) updatedPost else it }
                                    },
                                    onPostDeleted = { deletedPostId ->
                                        posts = posts.filterNot { it.id == deletedPostId }
                                    },
                                    onOpenProfile = { userId ->
                                        try {
                                            context.startActivity(
                                                com.banterlore.app.profile.NativeProfileActivity.createUserIntent(context, userId)
                                            )
                                        } catch (e: Exception) {
                                            Toast.makeText(context, "Unable to open profile", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    repository = repository,
                                    onSelectRecentPost = { recentPost ->
                                        val existingIndex = posts.indexOfFirst { it.id == recentPost.id }
                                        if (existingIndex != -1) {
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(existingIndex)
                                            }
                                        } else {
                                            val newPost = FeedPost(
                                                id = recentPost.id,
                                                userId = recentPost.userId,
                                                username = post.username,
                                                displayName = post.displayName,
                                                userAvatar = post.userAvatar,
                                                isVerified = post.isVerified,
                                                caption = "Creator post from gallery #banterlore",
                                                soundTitle = "Original Sound",
                                                soundArtist = post.displayName,
                                                mediaUrl = recentPost.mediaUrl,
                                                thumbnailUrl = recentPost.thumbnailUrl,
                                                postType = recentPost.postType,
                                                likesCount = recentPost.likesCount,
                                                isFollowing = post.isFollowing,
                                                isSubscribed = post.isSubscribed,
                                                createdAt = recentPost.createdAt
                                            )
                                            val updatedList = posts.toMutableList()
                                            val insertIndex = (pagerState.currentPage + 1).coerceAtMost(updatedList.size)
                                            updatedList.add(insertIndex, newPost)
                                            posts = updatedList
                                            coroutineScope.launch {
                                                pagerState.animateScrollToPage(insertIndex)
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // =================================================================
            // 3. COMPLETELY EMPTY LOWER NAV BAR (Zero icons, zero writings)
            // =================================================================
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.bg)
                    .navigationBarsPadding()
                    .testTag("feed_bottom_navbar")
            ) {
                HorizontalDivider(color = palette.border, thickness = 0.5.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                )
            }
        }

        // End-of-feed state: last ranked page reached.
        if (posts.isNotEmpty() && !hasMore && !isLoadingMore &&
            pagerState.currentPage >= posts.size - 1
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 118.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.62f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                    .clickable { reloadFeed() }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("feed_end_state")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "You're all caught up · Tap to refresh",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Story Fullscreen Viewer Dialog
        activeStory?.let { story ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AsyncImage(
                    model = story.coverUrl,
                    contentDescription = story.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(8.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        // Progress bar track
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Color.White.copy(alpha = 0.35f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.72f)
                                    .fillMaxHeight()
                                    .background(Color.White, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = story.creator,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = story.tag,
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 12.sp
                                )
                            }
                            IconButton(
                                onClick = { activeStory = null },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("native_feed_close_story_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color.Black.copy(alpha = 0.4f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Close story",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "A BANTERLORE MOMENT",
                            color = Color(0xFFF4AE53),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.2.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = story.title,
                            color = Color.White,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = { activeStory = null },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.4f)),
                            border = androidx.compose.foundation.BorderStroke(0.6.dp, Color.White.copy(alpha = 0.4f)),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
                        ) {
                            Text("Back to the feed", color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        // Fullscreen Facebook-style Vertical Photo Viewer
        activePhotoViewerPost?.let { photoPost ->
            FacebookPhotoViewerDialog(
                post = photoPost,
                initialPhotoIndex = activePhotoIndex,
                repository = repository,
                onDismiss = { activePhotoViewerPost = null },
                onOpenComments = {
                    activeCommentsPost = photoPost
                },
                onPostUpdated = { updatedPost ->
                    posts = posts.map { if (it.id == updatedPost.id) updatedPost else it }
                }
            )
        }

        // Standalone Comments sheet when triggered from Photo Viewer
        activeCommentsPost?.let { commentPost ->
            PostCommentHubSheet(
                post = commentPost,
                isOpen = true,
                onDismiss = { activeCommentsPost = null },
                onLikePost = {
                    val willLike = !commentPost.isLiked
                    val updated = commentPost.copy(
                        isLiked = willLike,
                        likesCount = (commentPost.likesCount + if (willLike) 1 else -1).coerceAtLeast(0)
                    )
                    posts = posts.map { if (it.id == updated.id) updated else it }
                    val isSongPost = commentPost.postType == "song" || commentPost.postType == "song_clip"
                    coroutineScope.launch {
                        val saved = repository.toggleLike(commentPost.id, willLike, isSong = isSongPost, ownerId = commentPost.userId)
                        if (saved && willLike) repository.recordFeedSignalAsync(commentPost.id, RankedFeedLogic.SIGNAL_LIKE)
                        if (!saved) {
                            posts = posts.map { post ->
                                if (post.id == commentPost.id) post.copy(
                                    isLiked = commentPost.isLiked,
                                    likesCount = commentPost.likesCount
                                ) else post
                            }
                            activeCommentsPost = activeCommentsPost?.copy(
                                isLiked = commentPost.isLiked,
                                likesCount = commentPost.likesCount
                            )
                            android.widget.Toast.makeText(context, "Could not update like. Please try again.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRepostPost = {
                    if (SupabaseClient.currentUserToken.isNullOrBlank()) {
                        openWebRouteFallback(context, "/auth")
                    } else {
                        val willRepost = !commentPost.isReposted
                        val updated = commentPost.copy(
                            isReposted = willRepost,
                            repostsCount = (commentPost.repostsCount + if (willRepost) 1 else -1).coerceAtLeast(0)
                        )
                        posts = posts.map { if (it.id == updated.id) updated else it }
                        val isSongPost = commentPost.postType == "song" || commentPost.postType == "song_clip"
                        coroutineScope.launch {
                            val saved = repository.toggleRepost(commentPost.id, willRepost, isSong = isSongPost, ownerId = commentPost.userId)
                            if (!saved) {
                                posts = posts.map { post ->
                                    if (post.id == commentPost.id) post.copy(
                                        isReposted = commentPost.isReposted,
                                        repostsCount = commentPost.repostsCount
                                    ) else post
                                }
                                activeCommentsPost = activeCommentsPost?.copy(
                                    isReposted = commentPost.isReposted,
                                    repostsCount = commentPost.repostsCount
                                )
                                android.widget.Toast.makeText(context, "Could not update repost. Please try again.", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                onSelectRecentPost = { recentPost ->
                    val existingIndex = posts.indexOfFirst { it.id == recentPost.id }
                    if (existingIndex != -1) {
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(existingIndex)
                        }
                    }
                },
                repository = repository
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun NativeVideoPlayerSurface(
    post: FeedPost,
    pageIndex: Int,
    isActive: Boolean,
    isAppResumed: Boolean,
    resumeEpoch: Int,
    preloadManager: VideoPreloadManager,
    repository: SupabaseFeedRepository,
    accountScope: String,
    userMutedByPostId: MutableMap<String, Boolean>,
    userPausedByPostId: MutableMap<String, Boolean>,
    onContentLoaded: () -> Unit
) {
    val context = LocalContext.current
    val videoUrl = post.mediaUrl.trim()
    var isUserPaused by remember(post.id) { mutableStateOf(userPausedByPostId[post.id] ?: false) }
    var isMuted by remember(post.id) { mutableStateOf(userMutedByPostId[post.id] ?: false) }
    var isLandscapeVideo by remember(post.id, videoUrl) { mutableStateOf(false) }
    var firstFrameRendered by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(false) }
    var isBuffering by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(true) }
    val thumb = post.thumbnailUrl?.takeIf { it.isNotBlank() }
    val currentOnContentLoaded by rememberUpdatedState(onContentLoaded)

    LaunchedEffect(firstFrameRendered, isActive, isAppResumed) {
        if (firstFrameRendered && isActive && isAppResumed) currentOnContentLoaded()
    }

    LaunchedEffect(isActive) {
        if (!isActive) {
            isUserPaused = false
            userPausedByPostId[post.id] = false
        }
    }

    if (videoUrl.isBlank() || !isAppResumed || !isActive) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF14161D), Color(0xFF0A0B0E), Color.Black)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            if (thumb != null) {
                AsyncImage(
                    model = thumb,
                    contentDescription = "Post media",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = if (isLandscapeVideo) ContentScale.Fit else ContentScale.Crop,
                    onSuccess = { if (isActive && isAppResumed) currentOnContentLoaded() }
                )
            }
        }
        return
    }

    val retryScope = rememberCoroutineScope()
    var cacheRetried by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(false) }
    var decoderRetries by remember(post.id, videoUrl, resumeEpoch) { mutableIntStateOf(0) }
    var playbackFailed by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(false) }
    var retryEpoch by remember(post.id, videoUrl, resumeEpoch) { mutableIntStateOf(0) }
    val currentIsActive by rememberUpdatedState(isActive)
    val currentIsUserPaused by rememberUpdatedState(isUserPaused)
    val currentIsMuted by rememberUpdatedState(isMuted)
    val currentIsAppResumed by rememberUpdatedState(isAppResumed)

    val exoPlayer = remember(videoUrl, resumeEpoch, retryEpoch) {
        preloadManager.getOrCreatePlayer(pageIndex, videoUrl)
    }

    var monetizablePlaybackRecorded by remember(post.id) { mutableStateOf(false) }
    var accumulatedPlaybackMs by remember(post.id) { mutableStateOf(0L) }
    var mediaDurationMs by remember(post.id, videoUrl) { mutableLongStateOf(0L) }
    var completedPlayback by remember(post.id, videoUrl) { mutableStateOf(false) }
    val currentWatchedMs by rememberUpdatedState(accumulatedPlaybackMs)
    val feedbackWatchedMs by rememberUpdatedState(accumulatedPlaybackMs)
    val feedbackDurationMs by rememberUpdatedState(maxOf(mediaDurationMs, exoPlayer.duration.takeIf { it > 0L } ?: 0L))
    val feedbackCompleted by rememberUpdatedState(completedPlayback)

    DisposableEffect(post.id, videoUrl, accountScope) {
        onDispose {
            RankedFeedLogic.watchSignals(
                watchedMs = feedbackWatchedMs,
                durationMs = feedbackDurationMs,
                completed = feedbackCompleted
            ).forEach { signal ->
                repository.recordFeedSignalAsync(
                    post.id, signal,
                    watchMs = feedbackWatchedMs,
                    durationMs = feedbackDurationMs
                )
            }
            FeedRotationManager.recordPlaybackFeedback(
                context = context,
                postId = post.id,
                creatorId = post.userId,
                caption = post.caption,
                watchedMs = feedbackWatchedMs,
                durationMs = feedbackDurationMs,
                completed = feedbackCompleted,
                expectedAccountId = accountScope,
                itemType = post.postType
            )
        }
    }

    LaunchedEffect(exoPlayer, post.id) {
        var lastTick = SystemClock.elapsedRealtime()
        while (true) {
            delay(250L)
            val now = SystemClock.elapsedRealtime()
            val delta = (now - lastTick).coerceAtLeast(0L)
            lastTick = now
            if (exoPlayer.duration > 0L) mediaDurationMs = exoPlayer.duration
            if (currentIsActive && currentIsAppResumed && !currentIsUserPaused &&
                exoPlayer.isPlaying && exoPlayer.playbackState == Player.STATE_READY
            ) {
                accumulatedPlaybackMs += delta
            }
            if (accumulatedPlaybackMs >= 30_000L && !monetizablePlaybackRecorded) {
                monetizablePlaybackRecorded = true
                repository.recordQualifiedVideoPlayback(post.id, post.postType, post.userId)
            }
        }
    }

    // Sync initial state cleanly in case the pooled player is already ready/playing when composed
    LaunchedEffect(exoPlayer, retryEpoch) {
        val sz = exoPlayer.videoSize
        if (sz.width > 0 && sz.height > 0) {
            isLandscapeVideo = sz.width > sz.height
        }
        val alreadyReadyPlaying = exoPlayer.playbackState == Player.STATE_READY && exoPlayer.isPlaying
        firstFrameRendered = alreadyReadyPlaying
        isBuffering = !alreadyReadyPlaying && exoPlayer.playerError == null
    }

    // Watchdog: if SimpleCache stalls or Search->Fullscreen codec handoff
    // delays first frame, bypass disk cache to direct HTTP, and only
    // surface Retry if stream truly cannot play. The old 1.8s trigger
    // fired on merely slow networks, released the player and restarted
    // the download from zero via direct HTTP - a self-inflicted
    // stop-continue loop. Now it waits longer and only restarts when
    // literally nothing has buffered.
    LaunchedEffect(exoPlayer, isActive, isUserPaused, firstFrameRendered, playbackFailed, retryEpoch) {
        if (!isActive || isUserPaused || firstFrameRendered || playbackFailed) return@LaunchedEffect
        if (!cacheRetried) {
            delay(4_000L)
            if (currentIsActive && !currentIsUserPaused && currentIsAppResumed &&
                !firstFrameRendered && !exoPlayer.isPlaying && !playbackFailed &&
                exoPlayer.bufferedPosition <= 0L && exoPlayer.currentPosition <= 0L
            ) {
                cacheRetried = true
                isBuffering = true
                preloadManager.markCacheBypassed(videoUrl)
                preloadManager.releasePlayer(videoUrl)
                retryEpoch++
            } else if (exoPlayer.isPlaying && exoPlayer.playbackState == Player.STATE_READY) {
                firstFrameRendered = true
                isBuffering = false
            }
        } else {
            delay(6_500L)
            if (currentIsActive && !currentIsUserPaused && currentIsAppResumed &&
                !firstFrameRendered && !exoPlayer.isPlaying && !playbackFailed
            ) {
                isBuffering = false
                playbackFailed = true
            }
        }
    }

    DisposableEffect(exoPlayer, post.id, videoUrl) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
                isBuffering = false
                playbackFailed = false
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    isBuffering = false
                    playbackFailed = false
                    if (exoPlayer.videoSize.width > 0 && exoPlayer.videoSize.height > 0) {
                        isLandscapeVideo = exoPlayer.videoSize.width > exoPlayer.videoSize.height
                        firstFrameRendered = true
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    isLandscapeVideo = videoSize.width > videoSize.height
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (!firstFrameRendered) isBuffering = true
                    }
                    Player.STATE_READY -> {
                        playbackFailed = false
                        isBuffering = false
                        if (exoPlayer.duration > 0L) mediaDurationMs = exoPlayer.duration
                        if (exoPlayer.videoSize.width > 0 && exoPlayer.videoSize.height > 0) {
                            isLandscapeVideo = exoPlayer.videoSize.width > exoPlayer.videoSize.height
                        }
                        if (currentIsActive && !currentIsUserPaused && !exoPlayer.isPlaying) {
                            exoPlayer.volume = if (currentIsMuted) 0f else 1f
                            exoPlayer.playWhenReady = true
                            exoPlayer.play()
                        }
                    }
                    Player.STATE_ENDED -> {
                        val actualDuration = exoPlayer.duration
                        val reachedNaturalEnd = actualDuration > 0L &&
                            exoPlayer.currentPosition >= (actualDuration - maxOf(1_000L, actualDuration / 20L))
                        if (currentWatchedMs >= 1_000L && reachedNaturalEnd) completedPlayback = true
                        exoPlayer.seekTo(0L)
                        if (currentIsActive && !currentIsUserPaused) {
                            exoPlayer.volume = if (currentIsMuted) 0f else 1f
                            exoPlayer.play()
                        }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val isDecoderReclaimOrFail =
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                    (error.message?.contains("resource", ignoreCase = true) == true) ||
                    (error.message?.contains("released", ignoreCase = true) == true)
                if (!currentIsActive || !currentIsAppResumed) {
                    isBuffering = false
                    return
                }
                if (!cacheRetried) {
                    cacheRetried = true
                    isBuffering = true
                    playbackFailed = false
                    preloadManager.markCacheBypassed(videoUrl)
                    preloadManager.releasePlayer(videoUrl)
                    retryScope.launch {
                        if (isDecoderReclaimOrFail) delay(160L)
                        if (currentIsActive && currentIsAppResumed) {
                            retryEpoch++
                        }
                    }
                } else if (isDecoderReclaimOrFail && decoderRetries < 2) {
                    decoderRetries++
                    isBuffering = true
                    playbackFailed = false
                    preloadManager.releasePlayer(videoUrl)
                    retryScope.launch {
                        delay(180L * decoderRetries)
                        if (currentIsActive && currentIsAppResumed) {
                            retryEpoch++
                        }
                    }
                } else {
                    isBuffering = false
                    playbackFailed = true
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Keyed on resumeEpoch/isActive/videoUrl as well as isMuted/player:
    // returning from a native screen reloads the feed and can hand this
    // surface the same pooled player instance with an unchanged isMuted,
    // which previously skipped the volume write entirely and left the
    // video playing at whatever volume backgrounding had set (0).
    LaunchedEffect(isMuted, exoPlayer, videoUrl, resumeEpoch, isActive, isAppResumed) {
        if (isActive && isAppResumed) {
            exoPlayer.volume = if (isMuted) 0f else 1f
        }
    }

    LaunchedEffect(isActive, isUserPaused, exoPlayer, videoUrl, resumeEpoch, isAppResumed) {
        // Single-active-player rule (FeedSessionPolicy): only the active,
        // foreground, not user-paused page plays; an offscreen surface
        // pauses the shared player only if it still owns it.
        val action = FeedSessionPolicy.playerAction(
            isActivePage = isActive,
            isAppResumed = isAppResumed,
            isUserPaused = isUserPaused,
            ownsPlayer = preloadManager.getPlayerOrNull(videoUrl) === exoPlayer
        )
        if (action == FeedSessionPolicy.PlayerAction.PLAY) {
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.playbackParameters = androidx.media3.common.PlaybackParameters.DEFAULT
            // Restore the user's mute state (audible unless they muted)
            // before play() re-requests audio focus on return.
            exoPlayer.volume = if (isMuted) 0f else 1f
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        } else if (action == FeedSessionPolicy.PlayerAction.PAUSE) {
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF14161D), Color(0xFF0A0B0E), Color.Black)
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (playbackFailed) {
                    playbackFailed = false
                    cacheRetried = false
                    decoderRetries = 0
                    firstFrameRendered = false
                    isBuffering = true
                    preloadManager.markCacheBypassed(videoUrl)
                    preloadManager.releasePlayer(videoUrl)
                    retryEpoch++
                } else {
                    isUserPaused = !isUserPaused
                    userPausedByPostId[post.id] = isUserPaused
                }
            }
    ) {
        // Poster thumbnail stays behind transparent TextureView-backed PlayerView until first video frame renders
        if (thumb != null) {
            AsyncImage(
                model = thumb,
                contentDescription = "Video poster",
                modifier = Modifier.fillMaxSize(),
                contentScale = if (isLandscapeVideo) ContentScale.Fit else ContentScale.Crop
            )
        }

        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.feed_player_view, null, false) as PlayerView).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    setKeepContentOnPlayerReset(true)
                    resizeMode = if (isLandscapeVideo) {
                        AspectRatioFrameLayout.RESIZE_MODE_FIT
                    } else {
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    }
                    (videoSurfaceView as? TextureView)?.isOpaque = false
                    player = exoPlayer
                }
            },
            update = { playerView ->
                val targetResize = if (isLandscapeVideo) {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                }
                if (playerView.resizeMode != targetResize) {
                    playerView.resizeMode = targetResize
                }
                (playerView.videoSurfaceView as? TextureView)?.let { tv ->
                    if (tv.isOpaque) tv.isOpaque = false
                }
                if (playerView.player !== exoPlayer) {
                    playerView.player = exoPlayer
                }
            },
            onRelease = { playerView ->
                playerView.player = null
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (firstFrameRendered || thumb == null) 1f else 0f
                }
        )

        if (isBuffering && !firstFrameRendered && !isUserPaused && !playbackFailed) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.85f),
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .size(38.dp)
                    .align(Alignment.Center)
            )
        }

        if (playbackFailed) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp)
                    .testTag("native_feed_video_retry")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Retry video",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Tap to retry video",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        } else if (isUserPaused) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f))
                    .align(Alignment.Center),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Resume video",
                    tint = Color.White,
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        IconButton(
            onClick = {
                isMuted = !isMuted
                userMutedByPostId[post.id] = isMuted
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 64.dp, end = 8.dp)
                .size(48.dp)
                .testTag("native_feed_mute_button")
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = if (isMuted) "Unmute video" else "Mute video",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
