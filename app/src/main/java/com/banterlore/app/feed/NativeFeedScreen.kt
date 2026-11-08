package com.banterlore.app.feed

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NativeFeedScreen(
    repository: SupabaseFeedRepository,
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var posts by remember { mutableStateOf<List<FeedPost>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        posts = repository.getFeedPosts()
        isLoading = false
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { posts.size.coerceAtLeast(1) }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("native_feed_screen")
    ) {
        if (isLoading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color(0xFFFE2C55))
            }
        } else if (posts.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "No feed posts available right now.",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 14.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                isLoading = true
                                posts = repository.getFeedPosts()
                                isLoading = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFE2C55))
                    ) {
                        Text("Refresh Feed")
                    }
                }
            }
        } else {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val post = posts.getOrNull(page)
                if (post != null) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Background media preview / thumbnail
                        AsyncImage(
                            model = post.mediaUrl.ifEmpty { post.thumbnailUrl },
                            contentDescription = "Post video background",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )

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
                                // Immediately find or inject post and switch pager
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

        // Top Navigation Header (Back + Feed Tabs)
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
                    .background(Color.Black.copy(alpha = 0.4f), androidx.compose.foundation.shape.CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    text = "Following",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "For You",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }

            IconButton(
                onClick = {
                    coroutineScope.launch {
                        isLoading = true
                        posts = repository.getFeedPosts()
                        isLoading = false
                    }
                },
                modifier = Modifier
                    .size(38.dp)
                    .background(Color.Black.copy(alpha = 0.4f), androidx.compose.foundation.shape.CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refresh",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
