package com.banterlore.app.player

import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.banterlore.app.utils.HapticsHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class FeedPostItem(
    val id: String,
    val author: String,
    val avatarUrl: String,
    val mediaUrl: String,
    val thumbnailUrl: String,
    val caption: String,
    val musicTitle: String,
    val initialLikes: Int
)

class NativeFeedActivity : ComponentActivity() {

    private lateinit var preloadManager: VideoPreloadManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        preloadManager = VideoPreloadManager(this)

        val feedItems = parseFeedItemsFromIntent()

        setContent {
            MaterialTheme {
                FeedScreen(
                    items = feedItems,
                    onClose = { finish() }
                )
            }
        }
    }

    private fun parseFeedItemsFromIntent(): List<FeedPostItem> {
        val rawJson = intent.getStringExtra("feed_items_json")
        if (!rawJson.isNullOrEmpty()) {
            try {
                val array = JSONArray(rawJson)
                val list = mutableListOf<FeedPostItem>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val dName = obj.optString("display_name", "").trim()
                    val uName = obj.optString("username", "").trim()
                    val authorRaw = obj.optString("author", "").trim()
                    val artistRaw = obj.optString("artist_name", "").trim()
                    val creatorObj = obj.optJSONObject("creator")
                    val creatorName = creatorObj?.optString("display_name", "")?.trim() ?: ""
                    val creatorUser = creatorObj?.optString("username", "")?.trim() ?: ""

                    val resolvedAuthor = when {
                        dName.isNotEmpty() && !dName.equals("user", ignoreCase = true) && !dName.equals("anonymous", ignoreCase = true) -> dName
                        uName.isNotEmpty() && !uName.equals("user", ignoreCase = true) -> if (uName.startsWith("@")) uName else "@$uName"
                        creatorName.isNotEmpty() && !creatorName.equals("user", ignoreCase = true) -> creatorName
                        creatorUser.isNotEmpty() && !creatorUser.equals("user", ignoreCase = true) -> if (creatorUser.startsWith("@")) creatorUser else "@$creatorUser"
                        artistRaw.isNotEmpty() && !artistRaw.equals("user", ignoreCase = true) -> artistRaw
                        authorRaw.isNotEmpty() && !authorRaw.equals("user", ignoreCase = true) && !authorRaw.equals("@user", ignoreCase = true) -> authorRaw
                        else -> "@bantercreator"
                    }

                    list.add(
                        FeedPostItem(
                            id = obj.optString("id", "post_$i"),
                            author = resolvedAuthor,
                            avatarUrl = obj.optString("avatar_url", ""),
                            mediaUrl = obj.optString("media_url", ""),
                            thumbnailUrl = obj.optString("thumbnail_url", ""),
                            caption = obj.optString("caption", "Check out this BanterLore clip! 🎭"),
                            musicTitle = obj.optString("music_title", obj.optString("song_title", "Original Sound - BanterLore Official")),
                            initialLikes = obj.optInt("likes", 124)
                        )
                    )
                }
                if (list.isNotEmpty()) return list
            } catch (_: Exception) {}
        }

        // Fallback default sample items for native preview
        return listOf(
            FeedPostItem(
                id = "demo_1",
                author = "@hillarycreatives",
                avatarUrl = "https://banterlore.app/app-icon.png",
                mediaUrl = "https://assets.mixkit.co/videos/preview/mixkit-vertical-video-of-a-dj-performing-at-a-festival-43389-large.mp4",
                thumbnailUrl = "https://banterlore.app/favicon.png",
                caption = "Live from the studio! Welcome to the new high-performance native BanterLore player! 🚀🔥",
                musicTitle = "BanterLore Exclusive Beats • 48kHz",
                initialLikes = 3420
            ),
            FeedPostItem(
                id = "demo_2",
                author = "@banterlore_artist",
                avatarUrl = "https://banterlore.app/app-icon.png",
                mediaUrl = "https://assets.mixkit.co/videos/preview/mixkit-hands-holding-a-smartphone-vertical-39775-large.mp4",
                thumbnailUrl = "https://banterlore.app/favicon.png",
                caption = "Zero-buffering video playback with Media3 ExoPlayer disk cache! Swipe up for next! 🎶",
                musicTitle = "Afrobeats Summer Anthem • Hillary Werunga",
                initialLikes = 1890
            )
        )
    }

    @Composable
    private fun FeedScreen(
        items: List<FeedPostItem>,
        onClose: () -> Unit
    ) {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val pagerState = rememberPagerState(pageCount = { items.size })
        val likedPosts = remember { mutableStateMapOf<String, Boolean>() }
        var lastPage by remember { mutableIntStateOf(0) }

        // Windowed Preloading when page changes
        LaunchedEffect(pagerState.currentPage) {
            val currentPage = pagerState.currentPage
            val videoUrls = items.map { it.mediaUrl }
            preloadManager.preloadUpcomingVideos(currentPage, videoUrls)

            // Audio transition between old and new player
            val oldPlayer = if (lastPage != currentPage) preloadManager.getOrCreatePlayer(lastPage, items[lastPage].mediaUrl) else null
            val newPlayer = preloadManager.getOrCreatePlayer(currentPage, items[currentPage].mediaUrl)
            preloadManager.transitionAudioBetweenPlayers(oldPlayer, newPlayer, coroutineScope)
            lastPage = currentPage
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ComposeColor.Black)
        ) {
            VerticalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("native_video_vertical_pager")
            ) { page ->
                val item = items[page]
                val isCurrent = page == pagerState.currentPage

                FeedPageItem(
                    item = item,
                    isCurrentPage = isCurrent,
                    isLiked = likedPosts[item.id] == true,
                    onLikeToggle = {
                        val current = likedPosts[item.id] == true
                        likedPosts[item.id] = !current
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIKE)
                    }
                )
            }

            // Top Bar Overlay (Close, Title)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 44.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                        onClose()
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(ComposeColor.Black.copy(alpha = 0.5f))
                        .testTag("feed_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Feed",
                        tint = ComposeColor.White
                    )
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ComposeColor.Black.copy(alpha = 0.4f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = ComposeColor.Red,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Live BanterLore Feed",
                            color = ComposeColor.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.size(40.dp))
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                preloadManager.releaseAll()
            }
        }
    }

    @Composable
    private fun FeedPageItem(
        item: FeedPostItem,
        isCurrentPage: Boolean,
        isLiked: Boolean,
        onLikeToggle: () -> Unit
    ) {
        val context = LocalContext.current
        var showHeartAnim by remember { mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize()) {
            // Video Surface using ExoPlayer + SimpleCache
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { playerView ->
                    val player = preloadManager.getOrCreatePlayer(
                        // Obtain hardware player for this page
                        item.hashCode(),
                        item.mediaUrl
                    )
                    playerView.player = player
                    if (isCurrentPage) {
                        player.play()
                    } else {
                        player.pause()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (!isLiked) onLikeToggle()
                                showHeartAnim = true
                            }
                        )
                    }
            )

            // Double-tap Floating Heart Animation
            AnimatedVisibility(
                visible = showHeartAnim,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(300)),
                modifier = Modifier.align(Alignment.Center)
            ) {
                LaunchedEffect(Unit) {
                    delay(700)
                    showHeartAnim = false
                }
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = ComposeColor.Red,
                    modifier = Modifier
                        .size(110.dp)
                        .scale(1.2f)
                )
            }

            // Right-Side Action Bar (Like, Share, Music Vinyl)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // Like Button
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onLikeToggle,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(ComposeColor.Black.copy(alpha = 0.4f))
                            .testTag("feed_like_button_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Favorite,
                            contentDescription = "Like Post",
                            tint = if (isLiked) ComposeColor.Red else ComposeColor.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Text(
                        text = "${item.initialLikes + if (isLiked) 1 else 0}",
                        color = ComposeColor.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                // Share Button
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = {
                            HapticsHelper.trigger(context, HapticsHelper.HapticType.LIGHT_TICK)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(ComposeColor.Black.copy(alpha = 0.4f))
                            .testTag("feed_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share",
                            tint = ComposeColor.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Text(
                        text = "Share",
                        color = ComposeColor.White,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                // Animated Spinning Audio Disc Icon
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(ComposeColor.DarkGray)
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = "Song",
                        tint = ComposeColor.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Bottom-Left Info Overlay (Author, Caption, Audio Tag)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(0.78f)
                    .padding(start = 16.dp, bottom = 48.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(item.avatarUrl.ifEmpty { "https://banterlore.app/app-icon.png" })
                            .crossfade(150)
                            .build(),
                        contentDescription = "Avatar",
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = item.author,
                        color = ComposeColor.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = item.caption,
                    color = ComposeColor.White,
                    fontSize = 13.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = ComposeColor.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = item.musicTitle,
                        color = ComposeColor.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
