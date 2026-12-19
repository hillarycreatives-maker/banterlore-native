package com.banterlore.app.feed

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedOverlay(
    post: FeedPost,
    onPostUpdated: (FeedPost) -> Unit,
    onPostDeleted: (String) -> Unit = {},
    onOpenProfile: (String) -> Unit,
    repository: SupabaseFeedRepository,
    onSelectRecentPost: (CreatorRecentPost) -> Unit,
    fromProfile: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    // Sheets & Dialog states
    var isCommentSheetOpen by remember { mutableStateOf(false) }
    var isGiftShopOpen by remember { mutableStateOf(false) }
    var isMoreMenuOpen by remember { mutableStateOf(false) }
    var isCaptionExpanded by remember { mutableStateOf(false) }

    // Big heart pop on double tap
    var showBigHeartPop by remember { mutableStateOf(false) }
    val bigHeartScale = remember { Animatable(0f) }
    val bigHeartAlpha = remember { Animatable(1f) }

    // Floating particles (5 hearts drifting upward)
    val particles = remember { mutableStateListOf<FloatingHeartParticle>() }

    // Like button bounce animation
    val likeScale = remember { Animatable(1f) }

    // Repost rotation animation
    val repostRotation = remember { Animatable(0f) }

    // Trigger like action
    val triggerLike: () -> Unit = {
        val nextLiked = !post.isLiked
        val nextCount = if (nextLiked) post.likesCount + 1 else (post.likesCount - 1).coerceAtLeast(0)
        onPostUpdated(post.copy(isLiked = nextLiked, likesCount = nextCount))

        coroutineScope.launch {
            // 0ms spring bounce: 1.0 -> 1.4 -> 1.0
            likeScale.animateTo(
                targetValue = 1.4f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioHighBouncy, stiffness = Spring.StiffnessMedium)
            )
            likeScale.animateTo(
                targetValue = 1.0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow)
            )
        }

        // Spawn 5 floating particles when liked
        if (nextLiked) {
            val baseTime = System.currentTimeMillis()
            for (i in 0 until 5) {
                particles.add(
                    FloatingHeartParticle(
                        id = baseTime + i,
                        offsetX = Random.nextFloat() * 60f - 30f,
                        startY = 0f,
                        scale = Random.nextFloat() * 0.4f + 0.8f,
                        rotation = Random.nextFloat() * 30f - 15f
                    )
                )
            }
            coroutineScope.launch {
                delay(1200)
                particles.clear()
            }
        }

        // Supabase persistence
        coroutineScope.launch {
            repository.toggleLike(post.id, nextLiked)
        }
    }

    // Trigger double-tap like with center heart explosion
    val triggerDoubleTapLike: () -> Unit = {
        if (!post.isLiked) {
            triggerLike()
        }
        coroutineScope.launch {
            showBigHeartPop = true
            bigHeartScale.snapTo(0.2f)
            bigHeartAlpha.snapTo(1f)
            bigHeartScale.animateTo(
                targetValue = 1.4f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium)
            )
            bigHeartAlpha.animateTo(0f, animationSpec = tween(300))
            showBigHeartPop = false
        }
    }

    // Trigger repost action
    val triggerRepost: () -> Unit = {
        val nextReposted = !post.isReposted
        val nextCount = if (nextReposted) post.repostsCount + 1 else (post.repostsCount - 1).coerceAtLeast(0)
        onPostUpdated(post.copy(isReposted = nextReposted, repostsCount = nextCount))

        coroutineScope.launch {
            repostRotation.animateTo(
                targetValue = repostRotation.value + 360f,
                animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing)
            )
        }

        Toast.makeText(context, "Reposted to your followers' feeds.", Toast.LENGTH_SHORT).show()

        coroutineScope.launch {
            repository.toggleRepost(post.id, nextReposted)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(post.id) {
                detectTapGestures(
                    onDoubleTap = { triggerDoubleTapLike() },
                    onTap = { /* single tap pause/play handled by video player */ }
                )
            }
            .testTag("feed_overlay_${post.id}")
    ) {
        // Subtle vertical gradient at the bottom for text readability
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.45f)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.5f),
                            Color.Black.copy(alpha = 0.85f)
                        )
                    )
                )
        )

        // Center big heart animation on double tap
        if (showBigHeartPop) {
            Icon(
                imageVector = Icons.Default.Favorite,
                contentDescription = null,
                tint = Color(0xFFFE2C55).copy(alpha = bigHeartAlpha.value),
                modifier = Modifier
                    .size(110.dp)
                    .align(Alignment.Center)
                    .scale(bigHeartScale.value)
            )
        }

        // =========================================================================
        // 1. POST DESCRIPTION / CAPTION (Bottom-Left, above buttons)
        // Alignment: Alignment.BottomStart
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 14.dp, end = 76.dp, bottom = 48.dp)
                .testTag("post_caption_container"),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Creator Name + @username + Verified Badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onOpenProfile(post.userId) }
                    .padding(vertical = 2.dp)
            ) {
                val displayNameToShow = when {
                    post.displayName.isNotBlank() && !post.displayName.equals("user", ignoreCase = true) && !post.displayName.equals("creator", ignoreCase = true) -> post.displayName
                    post.username.isNotBlank() && !post.username.equals("user", ignoreCase = true) && !post.username.equals("creator", ignoreCase = true) -> post.username
                    else -> "Loading..."
                }
                Text(
                    text = displayNameToShow,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
                if (post.username.isNotBlank() && !post.username.equals("user", ignoreCase = true) && !post.username.equals(displayNameToShow, ignoreCase = true)) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (post.username.startsWith("@")) post.username else "@${post.username}",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal
                    )
                }
                if (post.isVerified) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Verified Badge",
                        tint = Color(0xFF25F4EE),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Caption text clamped to 2 lines with "more" button that opens comment/description modal
            val isLongCaption = post.caption.length > 40 || post.caption.contains("\n")
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        if (isLongCaption) {
                            isCommentSheetOpen = true
                        }
                    }
                    .padding(vertical = 1.dp)
            ) {
                Text(
                    text = post.caption,
                    color = Color.White.copy(alpha = 0.95f),
                    fontSize = 13.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isLongCaption) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "more",
                        color = Color(0xFFFE2C55),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        modifier = Modifier
                            .clickable { isCommentSheetOpen = true }
                            .padding(2.dp)
                    )
                }
            }

            // Sound bar: Music icon + scrolling marquee title ("♫ Original Sound - Artist")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = "Music",
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                MarqueeSoundTitle(
                    title = "♫ ${post.soundTitle} - ${post.soundArtist}"
                )
            }
        }

        // =========================================================================
        // 2. HORIZONTAL ACTION BAR (Bottom-Left, under caption)
        // Alignment: Alignment.BottomStart
        // =========================================================================
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 14.dp, bottom = 6.dp)
                .testTag("horizontal_action_bar"),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // a) LIKE BUTTON
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.wrapContentSize()
            ) {
                // Floating particles
                particles.forEach { particle ->
                    FloatingParticleHeart(particle = particle)
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .scale(likeScale.value)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { triggerLike() }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .testTag("like_button")
                ) {
                    Icon(
                        imageVector = if (post.isLiked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Like",
                        tint = if (post.isLiked) Color(0xFFFE2C55) else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${post.likesCount}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.shadow(elevation = 2.dp, shape = CircleShape)
                    )
                }
            }

            // b) COMMENT BUTTON
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { isCommentSheetOpen = true }
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .testTag("comment_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = "Comment",
                    tint = Color.White,
                    modifier = Modifier.size(23.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "${post.commentsCount}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // c) REPOST BUTTON
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { triggerRepost() }
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .testTag("repost_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Repeat,
                    contentDescription = "Repost",
                    tint = if (post.isReposted) Color(0xFF25F4EE) else Color.White,
                    modifier = Modifier
                        .size(23.dp)
                        .rotate(repostRotation.value)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "${post.repostsCount}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // =========================================================================
        // 3. VERTICAL RIGHT COLUMN (Bottom-Right)
        // Alignment: Alignment.BottomEnd
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 12.dp, bottom = 6.dp)
                .testTag("vertical_right_column"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // a) GIFT BUTTON: only shown on media/video posts; hidden on text-only posts
            if (post.postType != "text") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { isGiftShopOpen = true }
                        .padding(4.dp)
                        .testTag("gift_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.CardGiftcard,
                        contentDescription = "Virtual Gift",
                        tint = Color(0xFFFFD700), // Gold gift
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Diamond,
                            contentDescription = null,
                            tint = Color(0xFF25F4EE),
                            modifier = Modifier.size(10.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = "${post.giftsCount}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // b) OPTIONS BUTTON WITH 3 HORIZONTAL DOTS & LABEL
            Box {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { isMoreMenuOpen = true }
                        .padding(4.dp)
                        .testTag("more_menu_button")
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreHoriz,
                            contentDescription = "Options",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Options",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

            }
        }
    }

    if (isMoreMenuOpen) {
        BackHandler(enabled = true) {
            isMoreMenuOpen = false
        }
        val shareUrl = "https://banterlore.app/post/${post.id}"
        val shareCaption = post.caption.ifBlank { "Watch this on BanterLore" }
        val isCreator = repository.isCurrentUser(post.userId)
        val showCreatorControlsHorizontally = fromProfile && isCreator
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

        ModalBottomSheet(
            onDismissRequest = { isMoreMenuOpen = false },
            sheetState = sheetState,
            containerColor = Color(0xFF14141B),
            contentColor = Color.White,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, start = 16.dp, end = 8.dp, bottom = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(42.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.25f))
                    )
                    IconButton(
                        onClick = { isMoreMenuOpen = false },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(48.dp)
                            .testTag("more_menu_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close options menu",
                            tint = Color.White
                        )
                    }
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Share to Apps",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )

                val destinations = listOf(
                    Triple("whatsapp", "WhatsApp", Color(0xFF25D366)),
                    Triple("wa-status", "WA Status", Color(0xFF128C7E)),
                    Triple("fb-feed", "FB Post", Color(0xFF1877F2)),
                    Triple("fb-story", "FB Story", Color(0xFF4267B2)),
                    Triple("fb-msg", "Messenger", Color(0xFF0084FF)),
                    Triple("ig-feed", "IG Post", Color(0xFFE1306C)),
                    Triple("ig-story", "IG Story", Color(0xFFC13584)),
                    Triple("ig-dm", "IG DM", Color(0xFF833AB4)),
                    Triple("tiktok", "TikTok", Color(0xFF111111)),
                    Triple("tiktok-msg", "TikTok DM", Color(0xFFFE2C55)),
                    Triple("x", "X", Color(0xFF222222)),
                    Triple("telegram", "Telegram", Color(0xFF26A5E4)),
                    Triple("snap", "Snapchat", Color(0xFFD4C900)),
                    Triple("copy", "Copy Link", Color(0xFF333344))
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(destinations) { (key, label, accent) ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .widthIn(min = 56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (key == "copy") {
                                        clipboardManager.setText(AnnotatedString(shareUrl))
                                        Toast.makeText(context, "Link copied to clipboard", Toast.LENGTH_SHORT).show()
                                    } else {
                                        openNativeSocialDestination(context, key, shareCaption, shareUrl)
                                    }
                                    isMoreMenuOpen = false
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = when (key) {
                                        "whatsapp" -> "WA"
                                        "wa-status" -> "ST"
                                        "fb-feed" -> "f"
                                        "fb-story" -> "fS"
                                        "fb-msg" -> "M"
                                        "ig-feed" -> "IG"
                                        "ig-story" -> "iS"
                                        "ig-dm" -> "DM"
                                        "tiktok" -> "TT"
                                        "tiktok-msg" -> "TM"
                                        "x" -> "X"
                                        "telegram" -> "TG"
                                        "snap" -> "SC"
                                        else -> "🔗"
                                    },
                                    color = if (key == "snap") Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = label,
                                color = Color.White,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.12f))

                if (showCreatorControlsHorizontally) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Creator Controls",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.Lock,
                                label = if (post.downloadsLocked) "Unlock Downloads" else "Lock Downloads",
                                tint = Color.White,
                                onClick = {
                                    val nextLocked = !post.downloadsLocked
                                    coroutineScope.launch {
                                        val ok = repository.toggleDownloadsLocked(post.id, nextLocked)
                                        if (ok) {
                                            onPostUpdated(post.copy(downloadsLocked = nextLocked))
                                        }
                                        Toast.makeText(
                                            context,
                                            if (ok) (if (nextLocked) "Downloads locked" else "Downloads unlocked") else "Could not update",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    isMoreMenuOpen = false
                                }
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.CommentsDisabled,
                                label = if (post.commentsDisabled) "Enable Comments" else "Disable Comments",
                                tint = Color.White,
                                onClick = {
                                    val nextDisabled = !post.commentsDisabled
                                    coroutineScope.launch {
                                        val ok = repository.toggleCommentsDisabled(post.id, nextDisabled)
                                        if (ok) {
                                            onPostUpdated(post.copy(commentsDisabled = nextDisabled))
                                        }
                                        Toast.makeText(
                                            context,
                                            if (ok) (if (nextDisabled) "Comments disabled" else "Comments enabled") else "Could not update",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    isMoreMenuOpen = false
                                }
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.Delete,
                                label = "Delete Post",
                                tint = Color(0xFFFF5252),
                                onClick = {
                                    coroutineScope.launch {
                                        val ok = repository.deletePost(post.id)
                                        if (ok) {
                                            onPostDeleted(post.id)
                                        }
                                        Toast.makeText(context, if (ok) "Post deleted" else "Could not delete post", Toast.LENGTH_SHORT).show()
                                    }
                                    isMoreMenuOpen = false
                                }
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Media Controls",
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.BookmarkBorder,
                                label = "Save Favorite",
                                tint = Color.White,
                                onClick = {
                                    coroutineScope.launch {
                                        val ok = repository.toggleFavorite(post.id, true)
                                        Toast.makeText(context, if (ok) "Added to Favorites" else "Could not save favorite", Toast.LENGTH_SHORT).show()
                                    }
                                    isMoreMenuOpen = false
                                }
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.ContentCopy,
                                label = "Copy Link",
                                tint = Color.White,
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(shareUrl))
                                    Toast.makeText(context, "Link copied to clipboard", Toast.LENGTH_SHORT).show()
                                    isMoreMenuOpen = false
                                }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Media Controls",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OverlaySheetActionTile(
                            icon = Icons.Default.BookmarkBorder,
                            label = "Save to Favorites",
                            tint = Color.White,
                            onClick = {
                                coroutineScope.launch {
                                    val ok = repository.toggleFavorite(post.id, true)
                                    Toast.makeText(context, if (ok) "Added to Favorites" else "Could not save favorite", Toast.LENGTH_SHORT).show()
                                }
                                isMoreMenuOpen = false
                            }
                        )
                        OverlaySheetActionTile(
                            icon = Icons.Default.VisibilityOff,
                            label = "Not Interested",
                            tint = Color.White.copy(alpha = 0.85f),
                            onClick = {
                                coroutineScope.launch {
                                    repository.setContentInterest(post.id, "not_interested")
                                    Toast.makeText(context, "We will show fewer posts like this.", Toast.LENGTH_SHORT).show()
                                }
                                isMoreMenuOpen = false
                            }
                        )
                        OverlaySheetActionTile(
                            icon = Icons.Default.Flag,
                            label = "Report Post",
                            tint = Color(0xFFFF5252),
                            onClick = {
                                coroutineScope.launch {
                                    val ok = repository.reportPost(post.id)
                                    Toast.makeText(context, if (ok) "Post reported for review." else "Report submitted.", Toast.LENGTH_SHORT).show()
                                }
                                isMoreMenuOpen = false
                            }
                        )
                        if (!isCreator) {
                            OverlaySheetActionTile(
                                icon = Icons.Default.Block,
                                label = "Block User",
                                tint = Color(0xFFFF5252),
                                onClick = {
                                    coroutineScope.launch {
                                        val ok = repository.blockUser(post.userId)
                                        Toast.makeText(context, if (ok) "User blocked." else "Could not block user.", Toast.LENGTH_SHORT).show()
                                    }
                                    isMoreMenuOpen = false
                                }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    // Modal Bottom Sheet: Comments & Creator Recent Posts
    PostCommentHubSheet(
        post = post,
        isOpen = isCommentSheetOpen,
        onDismiss = { isCommentSheetOpen = false },
        onLikePost = triggerLike,
        onRepostPost = triggerRepost,
        onCommentAdded = {
            onPostUpdated(post.copy(commentsCount = post.commentsCount + 1))
        },
        onSelectRecentPost = onSelectRecentPost,
        repository = repository
    )

    // Virtual Gift Shop Dialog
    VirtualGiftShopDialog(
        isOpen = isGiftShopOpen,
        onDismiss = { isGiftShopOpen = false },
        onSendGift = { _ ->
            onPostUpdated(post.copy(giftsCount = post.giftsCount + 1))
        }
    )
}

@Composable
private fun OverlaySheetActionTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF20202A))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun openNativeSocialDestination(context: Context, key: String, caption: String, url: String) {
    val message = if (caption.isNotBlank()) "$caption\n$url" else url
    val pm = context.packageManager
    fun firstInstalled(vararg pkgs: String): String? = pkgs.firstOrNull { pkg ->
        try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    }
    fun tryIntent(intent: Intent): Boolean = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(pm) != null) {
            context.startActivity(intent)
            true
        } else false
    } catch (_: Exception) { false }

    when (key) {
        "whatsapp", "wa-status" -> {
            val pkg = firstInstalled("com.whatsapp", "com.whatsapp.w4b")
            if (pkg != null && tryIntent(Intent(Intent.ACTION_SEND).apply {
                    setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                })) return
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?text=${Uri.encode(message)}")))
        }
        "fb-story", "fb-feed" -> {
            val pkg = firstInstalled("com.facebook.katana", "com.facebook.lite")
            if (pkg != null) {
                if (key == "fb-story" && tryIntent(Intent("com.facebook.stories.ADD_TO_STORY").apply {
                        setPackage(pkg); putExtra("com_facebook_story_content_url", url); type = "image/*"
                    })) return
                if (tryIntent(Intent(Intent.ACTION_SEND).apply {
                        setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url)
                    })) return
            }
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/sharer/sharer.php?u=${Uri.encode(url)}")))
        }
        "fb-msg" -> {
            val pkg = firstInstalled("com.facebook.orca", "com.facebook.mlite")
            if (pkg != null && tryIntent(Intent(Intent.ACTION_SEND).apply {
                    setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                })) return
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("fb-messenger://share?link=${Uri.encode(url)}")))
        }
        "ig-story", "ig-feed", "ig-dm" -> {
            val pkg = firstInstalled("com.instagram.android")
            if (pkg != null) {
                if (key == "ig-story" && tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("instagram://story-camera")).setPackage(pkg))) return
                if (key == "ig-dm" && tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("instagram://direct-inbox")).setPackage(pkg))) return
                if (tryIntent(Intent(Intent.ACTION_SEND).apply {
                        setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                    })) return
            }
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/")))
        }
        "tiktok", "tiktok-msg" -> {
            val pkg = firstInstalled("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
            if (pkg != null) {
                if (key == "tiktok-msg" && tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1233://chat")).setPackage(pkg))) return
                if (tryIntent(Intent(Intent.ACTION_SEND).apply {
                        setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                    })) return
            }
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse(if (key == "tiktok-msg") "https://www.tiktok.com/messages" else "https://www.tiktok.com/")))
        }
        "x" -> {
            val pkg = firstInstalled("com.twitter.android")
            if (pkg != null && tryIntent(Intent(Intent.ACTION_SEND).apply {
                    setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                })) return
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://twitter.com/intent/tweet?text=${Uri.encode(caption)}&url=${Uri.encode(url)}")))
        }
        "telegram" -> {
            val pkg = firstInstalled("org.telegram.messenger", "org.telegram.plus")
            if (pkg != null && tryIntent(Intent(Intent.ACTION_SEND).apply {
                    setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                })) return
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/share/url?url=${Uri.encode(url)}&text=${Uri.encode(caption)}")))
        }
        "snap" -> {
            val pkg = firstInstalled("com.snapchat.android")
            if (pkg != null && tryIntent(Intent(Intent.ACTION_SEND).apply {
                    setPackage(pkg); type = "text/plain"; putExtra(Intent.EXTRA_TEXT, message)
                })) return
            tryIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.snapchat.com/scan?attachmentUrl=${Uri.encode(url)}")))
        }
    }
}

@Composable
private fun MarqueeSoundTitle(title: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "marquee")
    val offsetX by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = -120f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "soundMarquee"
    )

    Box(
        modifier = Modifier
            .widthIn(max = 160.dp)
            .clipToBounds()
    ) {
        Row(modifier = Modifier.offset(x = offsetX.dp)) {
            Text(
                text = "$title    $title",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.5.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun FloatingParticleHeart(particle: FloatingHeartParticle) {
    val animOffsetY = remember { Animatable(0f) }
    val animAlpha = remember { Animatable(1f) }

    LaunchedEffect(particle.id) {
        launch {
            animOffsetY.animateTo(
                targetValue = -130f,
                animationSpec = tween(durationMillis = 950, easing = FastOutSlowInEasing)
            )
        }
        launch {
            delay(400)
            animAlpha.animateTo(0f, animationSpec = tween(durationMillis = 550))
        }
    }

    Icon(
        imageVector = Icons.Default.Favorite,
        contentDescription = null,
        tint = Color(0xFFFE2C55).copy(alpha = animAlpha.value),
        modifier = Modifier
            .offset(x = particle.offsetX.dp, y = animOffsetY.value.dp)
            .scale(particle.scale)
            .rotate(particle.rotation)
            .size(18.dp)
    )
}
