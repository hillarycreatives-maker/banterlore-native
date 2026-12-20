package com.banterlore.app.feed

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

/**
 * Fullscreen Facebook-style vertical Photo Viewer Dialog.
 * Allows users to scroll UP and DOWN through photos 1 by 1.
 * Each photo features individual interaction controls (Like, Comment, Repost),
 * where the Repost action shares the entire post to user feeds.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FacebookPhotoViewerDialog(
    post: FeedPost,
    initialPhotoIndex: Int = 0,
    repository: SupabaseFeedRepository,
    onDismiss: () -> Unit,
    onOpenComments: () -> Unit = {},
    onPostUpdated: (FeedPost) -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val photos = remember(post) { post.allPhotos }
    if (photos.isEmpty()) {
        onDismiss()
        return
    }

    val safeInitial = initialPhotoIndex.coerceIn(0, photos.size - 1)
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { photos.size }
    )

    // Interaction states synced to the post
    var isLiked by remember(post.id) { mutableStateOf(post.isLiked) }
    var likesCount by remember(post.id) { mutableStateOf(post.likesCount) }
    var isReposted by remember(post.id) { mutableStateOf(post.isReposted) }
    var repostsCount by remember(post.id) { mutableStateOf(post.repostsCount) }
    var captionExpanded by remember { mutableStateOf(false) }

    // Animations
    val heartScale = remember { Animatable(1f) }
    val repostRotation = remember { Animatable(0f) }

    fun triggerLike() {
        val willLike = !isLiked
        isLiked = willLike
        likesCount = (likesCount + (if (willLike) 1 else -1)).coerceAtLeast(0)

        coroutineScope.launch {
            heartScale.animateTo(
                1.4f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
            )
            heartScale.animateTo(1f)
        }

        coroutineScope.launch {
            val isSongPost = post.postType == "song" || post.postType == "song_clip"
            repository.toggleLike(post.id, willLike, isSong = isSongPost)
            onPostUpdated(post.copy(isLiked = willLike, likesCount = likesCount))
        }
    }

    fun triggerRepost() {
        val willRepost = !isReposted
        isReposted = willRepost
        repostsCount = (repostsCount + (if (willRepost) 1 else -1)).coerceAtLeast(0)

        coroutineScope.launch {
            repostRotation.snapTo(0f)
            repostRotation.animateTo(
                360f,
                animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing)
            )
        }

        Toast.makeText(
            context,
            if (willRepost) "Reposted post to your followers' feeds!" else "Removed repost",
            Toast.LENGTH_SHORT
        ).show()

        coroutineScope.launch {
            val isSongPost = post.postType == "song" || post.postType == "song_clip"
            repository.toggleRepost(post.id, willRepost, isSong = isSongPost)
            onPostUpdated(post.copy(isReposted = willRepost, repostsCount = repostsCount))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BackHandler {
            onDismiss()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("facebook_fullscreen_photo_viewer")
        ) {
            // Vertical Pager: scroll UP and DOWN through photos 1 by 1
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                val photoUrl = photos[pageIndex]

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = {
                                    triggerLike()
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = photoUrl,
                        contentDescription = "Full photo ${pageIndex + 1} of ${photos.size}",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 56.dp),
                        contentScale = ContentScale.Fit
                    )
                }
            }

            // Top Header: Back/Close + Photo Count + Creator Tag
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(38.dp)
                        .background(Color.White.copy(alpha = 0.15f), CircleShape)
                        .testTag("photo_viewer_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close photo viewer",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = post.displayName,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp
                        )
                        if (post.isVerified) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Verified,
                                contentDescription = "Verified creator",
                                tint = Color(0xFF3897F0),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    Text(
                        text = "@${post.username}",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp
                    )
                }

                // Counter indicator (e.g. 2 / 5)
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(0.6.dp, Color.White.copy(alpha = 0.2f))
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${photos.size}",
                        color = Color.White,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Bottom Overlay: Caption + Interactive Action Bar (Like, Comment, Repost)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                // Post caption (expandable)
                if (post.caption.isNotBlank()) {
                    Text(
                        text = post.caption,
                        color = Color.White,
                        fontSize = 13.sp,
                        maxLines = if (captionExpanded) 6 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { captionExpanded = !captionExpanded }
                            .padding(bottom = 12.dp)
                    )
                }

                // Action Bar: Like, Comment, Repost
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Group: Like, Comment, Repost
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Like Button
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable { triggerLike() }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("photo_viewer_like_button")
                        ) {
                            Icon(
                                imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (isLiked) Color(0xFFFE2C55) else Color.White,
                                modifier = Modifier
                                    .size(20.dp)
                                    .scale(heartScale.value)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = likesCount.toString(),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        // Comment Button
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.White.copy(alpha = 0.12f))
                                .clickable {
                                    onDismiss()
                                    onOpenComments()
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("photo_viewer_comment_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = "Comment",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = post.commentsCount.toString(),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        // Repost Button: Reposts the WHOLE post
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(
                                    if (isReposted) Color(0xFF00BA7C).copy(alpha = 0.25f)
                                    else Color.White.copy(alpha = 0.12f)
                                )
                                .clickable { triggerRepost() }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("photo_viewer_repost_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Repeat,
                                contentDescription = "Repost whole post",
                                tint = if (isReposted) Color(0xFF00BA7C) else Color.White,
                                modifier = Modifier
                                    .size(20.dp)
                                    .rotate(repostRotation.value)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = repostsCount.toString(),
                                color = if (isReposted) Color(0xFF00BA7C) else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Right: Quick Share
                    IconButton(
                        onClick = {
                            val shareUrl = com.banterlore.app.utils.ExternalShareAttributionManager.appendRefParam(
                                "https://banterlore.app/post/${post.id}",
                                context
                            )
                            val sendIntent = android.content.Intent().apply {
                                action = android.content.Intent.ACTION_SEND
                                putExtra(android.content.Intent.EXTRA_TEXT, "Check out this photo by @${post.username} on BanterLore! $shareUrl")
                                type = "text/plain"
                            }
                            context.startActivity(android.content.Intent.createChooser(sendIntent, "Share photo"))
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color.White.copy(alpha = 0.12f), CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
