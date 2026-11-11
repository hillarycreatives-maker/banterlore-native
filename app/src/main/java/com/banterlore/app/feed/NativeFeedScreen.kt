package com.banterlore.app.feed

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NativeFeedScreen(
    repository: SupabaseFeedRepository,
    initialPostId: String? = null,
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var posts by remember { mutableStateOf<List<FeedPost>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    var stories by remember { mutableStateOf<List<Story>>(emptyList()) }
    var activeStory by remember { mutableStateOf<Story?>(null) }

    var activePhotoViewerPost by remember { mutableStateOf<FeedPost?>(null) }
    var activePhotoIndex by remember { mutableIntStateOf(0) }
    var activeCommentsPost by remember { mutableStateOf<FeedPost?>(null) }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { posts.size.coerceAtLeast(1) }
    )

    LaunchedEffect(Unit) {
        val loaded = repository.getFeedPosts()
        posts = loaded
        stories = repository.getStories()
        isLoading = false
        if (!initialPostId.isNullOrEmpty()) {
            val idx = loaded.indexOfFirst { it.id == initialPostId }
            if (idx >= 0) {
                pagerState.scrollToPage(idx)
            }
        }
    }

    // Pre-cache the next 2 upcoming video/media posts in background for zero-buffer scroll
    LaunchedEffect(pagerState.currentPage, posts) {
        if (posts.isNotEmpty()) {
            val nextPosts = posts.drop(pagerState.currentPage + 1).take(2)
            val upcomingUrls = nextPosts.mapNotNull { post ->
                val url = post.mediaUrl.ifEmpty { post.thumbnailUrl ?: "" }
                url.takeIf { it.isNotEmpty() }
            }
            if (upcomingUrls.isNotEmpty()) {
                com.banterlore.app.cache.BanterLoreMediaCache.preCacheMedia(context, upcomingUrls)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121214))
            .testTag("native_feed_screen")
    ) {
        if (isLoading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color(0xFFEF3154))
            }
        } else if (posts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No posts yet",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            }
        } else {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val post = posts.getOrNull(page)
                if (post != null) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (post.isPhotoPost) {
                            // Darkened backdrop for photo post
                            val firstPhoto = post.allPhotos.firstOrNull() ?: post.mediaUrl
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

                            // Facebook-style multi-photo rectangular collage grid in center
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.Center)
                                    .padding(horizontal = 14.dp, vertical = 70.dp)
                            ) {
                                FacebookPhotoGrid(
                                    photos = post.allPhotos,
                                    onPhotoClick = { clickedIndex ->
                                        activePhotoIndex = clickedIndex
                                        activePhotoViewerPost = post
                                    }
                                )
                            }
                        } else {
                            // Background video preview / thumbnail
                            AsyncImage(
                                model = post.mediaUrl.ifEmpty { post.thumbnailUrl },
                                contentDescription = "Post video background",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }

                        // Feed interaction overlay
                        FeedOverlay(
                            post = post,
                            onPostUpdated = { updatedPost ->
                                posts = posts.map { if (it.id == updatedPost.id) updatedPost else it }
                            },
                            onOpenProfile = { userId ->
                                Toast.makeText(context, "Opening profile @$userId", Toast.LENGTH_SHORT).show()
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
                                        likesCount = recentPost.likesCount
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

        // Top Navigation Header (Back + Stories Pill + Refresh)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(38.dp)
                    .background(Color.Black.copy(alpha = 0.5f), androidx.compose.foundation.shape.CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Top Stories horizontal preview chip row
            if (stories.isNotEmpty()) {
                androidx.compose.foundation.lazy.LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                ) {
                    items(stories.size) { idx ->
                        val story = stories[idx]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clickable { activeStory = story }
                                .background(
                                    color = Color(0xFF1C1C20).copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .border(
                                    width = 1.5.dp,
                                    color = if (idx == 0) Color(0xFF33333A) else Color(0xFFEF3154),
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            AsyncImage(
                                model = story.coverUrl,
                                contentDescription = story.title,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = story.creator,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        text = "For You",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            IconButton(
                onClick = {
                    coroutineScope.launch {
                        isLoading = true
                        posts = repository.getFeedPosts()
                        stories = repository.getStories()
                        isLoading = false
                    }
                },
                modifier = Modifier
                    .size(38.dp)
                    .background(Color.Black.copy(alpha = 0.5f), androidx.compose.foundation.shape.CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refresh",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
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
                        .padding(16.dp),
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
                                    fontWeight = FontWeight.Bold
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
                                    .size(36.dp)
                                    .background(Color.Black.copy(alpha = 0.4f), androidx.compose.foundation.shape.CircleShape)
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

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "A BANTERLORE MOMENT",
                            color = Color(0xFFF4AE53),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = story.title,
                            color = Color.White,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Black,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = { activeStory = null },
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.4f)),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)),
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
                    coroutineScope.launch {
                        repository.toggleLike(commentPost.id, willLike)
                    }
                },
                onRepostPost = {
                    val willRepost = !commentPost.isReposted
                    val updated = commentPost.copy(
                        isReposted = willRepost,
                        repostsCount = (commentPost.repostsCount + if (willRepost) 1 else -1).coerceAtLeast(0)
                    )
                    posts = posts.map { if (it.id == updated.id) updated else it }
                    coroutineScope.launch {
                        repository.toggleRepost(commentPost.id, willRepost)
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
