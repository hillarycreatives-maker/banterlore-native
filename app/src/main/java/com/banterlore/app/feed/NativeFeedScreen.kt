package com.banterlore.app.feed

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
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
import androidx.activity.compose.BackHandler
import coil.compose.AsyncImage
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.player.VideoPreloadManager
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.BanterRed
import com.banterlore.app.utils.LocalBanterPalette
import com.banterlore.app.utils.openWebRouteFallback
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    var stoppedOnce by remember { mutableStateOf(false) }
    var resumeEpoch by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (stoppedOnce) {
                        stoppedOnce = false
                        resumeEpoch++
                    }
                    isAppResumed = true
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isAppResumed = false
                    stoppedOnce = true
                    preloadManager.releaseAll()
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

    var stories by remember { mutableStateOf<List<Story>>(emptyList()) }
    var activeStory by remember { mutableStateOf<Story?>(null) }

    var activePhotoViewerPost by remember { mutableStateOf<FeedPost?>(null) }
    var activePhotoIndex by remember { mutableIntStateOf(0) }
    var activeCommentsPost by remember { mutableStateOf<FeedPost?>(null) }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { posts.size.coerceAtLeast(1) }
    )

    val reloadFeed: () -> Unit = {
        coroutineScope.launch {
            if (posts.isEmpty()) isLoading = true
            else FeedRotationManager.rotateSessionSeed()
            loadError = null
            val targetDeferred = if (!initialPostId.isNullOrBlank()) {
                async { repository.getPostByIdFast(initialPostId) }
            } else {
                null
            }
            val feedDeferred = async { repository.getFeedPostsResult(limit = 15, offset = 0) }
            val storiesDeferred = async { repository.getStories() }

            val rawTargetPost = targetDeferred?.await()
            val targetPost = if (rawTargetPost != null && initialPreviewPost != null && rawTargetPost.id == initialPreviewPost.id) {
                rawTargetPost.copy(
                    caption = rawTargetPost.caption.takeUnless { it.equals("null", true) || it.equals("undefined", true) }.orEmpty().ifBlank { initialPreviewPost.caption },
                    mediaUrl = rawTargetPost.mediaUrl.ifBlank { initialPreviewPost.mediaUrl },
                    thumbnailUrl = rawTargetPost.thumbnailUrl ?: initialPreviewPost.thumbnailUrl,
                    likesCount = maxOf(rawTargetPost.likesCount, initialPreviewPost.likesCount),
                    commentsCount = maxOf(rawTargetPost.commentsCount, initialPreviewPost.commentsCount),
                    repostsCount = maxOf(rawTargetPost.repostsCount, initialPreviewPost.repostsCount),
                    viewsCount = maxOf(rawTargetPost.viewsCount, initialPreviewPost.viewsCount)
                )
            } else rawTargetPost
            if (targetPost != null) {
                val existingRest = posts.filterNot { it.id == targetPost.id }
                posts = listOf(targetPost) + existingRest
                isLoading = false
            }

            val res = feedDeferred.await()
            stories = storiesDeferred.await()

            val combined = when {
                targetPost != null -> listOf(targetPost) + res.posts.filterNot { it.id == targetPost.id }
                !initialPostId.isNullOrBlank() && initialPreviewPost != null && res.posts.none { it.id == initialPostId } -> {
                    listOf(initialPreviewPost) + res.posts
                }
                else -> res.posts
            }
            if (combined.isNotEmpty() || posts.isEmpty()) {
                posts = combined
            }
            hasMore = res.hasMore
            if (posts.isEmpty()) {
                loadError = res.errorMessage
            }
            isLoading = false

            if (!initialPostId.isNullOrBlank()) {
                val idx = posts.indexOfFirst { it.id == initialPostId }
                if (idx >= 0 && pagerState.currentPage != idx) {
                    pagerState.scrollToPage(idx)
                }
            }
        }
    }

    LaunchedEffect(initialPostId) {
        reloadFeed()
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
                delay(400L)
                FeedRotationManager.markSeen(context, settledPost.postType, settledPost.id)
                repository.recordPostView(settledPost.id, settledPost.postType)
            }
        }
    }

    // Single coordinated preload pipeline (next 3 videos x 2 MB, cancels out-of-window jobs)
    // + automatic infinite pagination near the end of the feed.
    LaunchedEffect(pagerState.currentPage, posts) {
        if (posts.isNotEmpty()) {
            val videoUrlByIndex = posts.map {
                if (!it.isPhotoPost && it.postType != "audio" && it.postType != "song" && it.postType != "text") it.mediaUrl else ""
            }
            preloadManager.preloadUpcomingVideos(pagerState.currentPage, videoUrlByIndex)
            if (hasMore && !isLoadingMore && pagerState.currentPage >= posts.size - 3) {
                isLoadingMore = true
                val next = repository.getFeedPostsResult(limit = 20, offset = posts.size)
                if (next.posts.isNotEmpty()) {
                    val existingIds = posts.mapTo(HashSet()) { it.id }
                    val unique = next.posts.filter { it.id !in existingIds }
                    if (unique.isNotEmpty()) {
                        posts = posts + unique
                    }
                }
                hasMore = next.hasMore
                isLoadingMore = false
            }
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
            // 1. TOP NAVBAR: [← BACK]      Explore      [Delete?] [X]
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
                        text = "Explore",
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
                            text = "No posts yet",
                            color = palette.text,
                            fontWeight = FontWeight.Medium,
                            fontSize = 18.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = reloadFeed,
                            border = BorderStroke(0.6.dp, palette.border),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("native_feed_empty_refresh_button")
                        ) {
                            Text("Refresh", color = palette.text)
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
                        flingBehavior = snapFlingBehavior,
                        modifier = Modifier.fillMaxSize()
                    ) { page ->
                        val post = posts.getOrNull(page)
                        if (post != null) {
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
                                                    contentScale = ContentScale.FillWidth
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
                                                contentScale = ContentScale.Crop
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
                                        preloadManager = preloadManager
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
                                            val profileIntent = android.content.Intent(
                                                context,
                                                com.banterlore.app.MainActivity::class.java
                                            ).apply {
                                                action = android.content.Intent.ACTION_VIEW
                                                data = android.net.Uri.parse("banterlore://profile/$userId")
                                                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                                            }
                                            context.startActivity(profileIntent)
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
                        repository.toggleLike(commentPost.id, willLike, isSong = isSongPost)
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
                            repository.toggleRepost(commentPost.id, willRepost, isSong = isSongPost)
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
    preloadManager: VideoPreloadManager
) {
    val videoUrl = post.mediaUrl
    var isUserPaused by remember(post.id) { mutableStateOf(false) }
    var isMuted by remember(post.id) { mutableStateOf(false) }
    var isLandscapeVideo by remember(post.id, videoUrl) { mutableStateOf(false) }
    var firstFrameRendered by remember(post.id, videoUrl, resumeEpoch, isActive) { mutableStateOf(false) }
    var isBuffering by remember(post.id, videoUrl, resumeEpoch, isActive) { mutableStateOf(true) }

    if (videoUrl.isBlank() || !isAppResumed || !isActive) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            post.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { thumb ->
                AsyncImage(
                    model = thumb,
                    contentDescription = "Post media",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }
        return
    }

    val retryScope = rememberCoroutineScope()
    var retriedOnce by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(false) }
    var playbackFailed by remember(post.id, videoUrl, resumeEpoch) { mutableStateOf(false) }
    var retryEpoch by remember(post.id, videoUrl, resumeEpoch) { mutableIntStateOf(0) }
    val currentIsActive by rememberUpdatedState(isActive)
    val currentIsUserPaused by rememberUpdatedState(isUserPaused)
    val currentIsAppResumed by rememberUpdatedState(isAppResumed)

    val exoPlayer = remember(videoUrl, resumeEpoch, retryEpoch) {
        preloadManager.getOrCreatePlayer(pageIndex, videoUrl)
    }

    var videoSizeState by remember(post.id, videoUrl) { mutableStateOf(VideoSize.UNKNOWN) }

    DisposableEffect(exoPlayer, post.id, videoUrl) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
                isBuffering = false
                playbackFailed = false
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoSizeState = videoSize
                    isLandscapeVideo = videoSize.width > videoSize.height
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playbackFailed = false
                    isBuffering = false
                    if (exoPlayer.videoSize.width > 0 && exoPlayer.videoSize.height > 0) {
                        videoSizeState = exoPlayer.videoSize
                        isLandscapeVideo = exoPlayer.videoSize.width > exoPlayer.videoSize.height
                        firstFrameRendered = true
                    }
                    if (currentIsActive && !currentIsUserPaused && !exoPlayer.isPlaying) {
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                    if (currentIsActive && !currentIsUserPaused) exoPlayer.play()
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
                // Never immediately re-allocate a codec while inactive or backgrounded
                if (!currentIsActive || !currentIsAppResumed) {
                    isBuffering = false
                    return
                }
                if (!retriedOnce) {
                    retriedOnce = true
                    isBuffering = true
                    playbackFailed = false
                    preloadManager.markCacheBypassed(videoUrl)
                    preloadManager.releasePlayer(videoUrl)
                    retryScope.launch {
                        if (isDecoderReclaimOrFail) delay(140L)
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

    LaunchedEffect(isMuted, exoPlayer) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    LaunchedEffect(isActive, isUserPaused, exoPlayer, videoUrl) {
        if (isActive && !isUserPaused) {
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.playbackParameters = androidx.media3.common.PlaybackParameters.DEFAULT
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        } else if (preloadManager.getPlayerOrNull(videoUrl) === exoPlayer) {
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        }
        if (!isActive) {
            isUserPaused = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (playbackFailed) {
                    playbackFailed = false
                    retriedOnce = false
                    isBuffering = true
                    preloadManager.releasePlayer(videoUrl)
                    retryEpoch++
                } else {
                    isUserPaused = !isUserPaused
                }
            }
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    tag = exoPlayer
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                            (tag as? Player)?.let { p ->
                                p.setVideoTextureView(this@apply)
                                applyFeedVideoMatrix(this@apply, p.videoSize, p.videoSize.width > p.videoSize.height)
                            }
                        }
                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                            (tag as? Player)?.let { p ->
                                applyFeedVideoMatrix(this@apply, p.videoSize, p.videoSize.width > p.videoSize.height)
                            }
                        }
                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            runCatching { (tag as? Player)?.clearVideoTextureView(this@apply) }
                            return true
                        }
                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                            if (!firstFrameRendered) firstFrameRendered = true
                        }
                    }
                }
            },
            update = { tv ->
                val prev = tv.tag as? Player
                if (prev !== exoPlayer) {
                    runCatching { prev?.clearVideoTextureView(tv) }
                    tv.tag = exoPlayer
                }
                if (tv.isAvailable) {
                    exoPlayer.setVideoTextureView(tv)
                }
                val sizeToUse = if (videoSizeState.width > 0) videoSizeState else exoPlayer.videoSize
                applyFeedVideoMatrix(tv, sizeToUse, isLandscapeVideo)
            },
            onRelease = { tv ->
                if (!currentIsActive) {
                    runCatching { (tv.tag as? Player)?.clearVideoTextureView(tv) }
                }
                tv.tag = null
            },
            modifier = Modifier.fillMaxSize()
        )

        val thumb = post.thumbnailUrl?.takeIf { it.isNotBlank() }
        if (!firstFrameRendered && thumb != null) {
            AsyncImage(
                model = thumb,
                contentDescription = "Video poster",
                modifier = Modifier.fillMaxSize(),
                contentScale = if (isLandscapeVideo) ContentScale.Fit else ContentScale.Crop
            )
        }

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
            onClick = { isMuted = !isMuted },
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

private fun applyFeedVideoMatrix(textureView: TextureView, videoSize: VideoSize, fitLandscape: Boolean) {
    val viewW = textureView.width.toFloat()
    val viewH = textureView.height.toFloat()
    val vidW = videoSize.width.toFloat()
    val vidH = videoSize.height.toFloat()
    if (viewW <= 0f || viewH <= 0f || vidW <= 0f || vidH <= 0f) return
    val scaleX = vidW / viewW
    val scaleY = vidH / viewH
    val matrix = Matrix()
    if (fitLandscape) {
        val ratio = maxOf(scaleX, scaleY)
        matrix.setScale(scaleX / ratio, scaleY / ratio, viewW / 2f, viewH / 2f)
    } else {
        val ratio = minOf(scaleX, scaleY)
        matrix.setScale(scaleX / ratio, scaleY / ratio, viewW / 2f, viewH / 2f)
    }
    textureView.setTransform(matrix)
}
