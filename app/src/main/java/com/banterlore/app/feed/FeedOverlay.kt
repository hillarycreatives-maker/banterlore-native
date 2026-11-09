package com.banterlore.app.feed

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

@Composable
fun FeedOverlay(
    post: FeedPost,
    onPostUpdated: (FeedPost) -> Unit,
    onOpenProfile: (String) -> Unit,
    repository: SupabaseFeedRepository,
    onSelectRecentPost: (CreatorRecentPost) -> Unit,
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
        // 2. GESTURE IMMUNITY CONTAINER (Bottom 22% container `data-lower-side`)
        // All pointer inputs inside this lower zone consume click events and block swiping
        // =========================================================================
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.25f)
                .pointerInput(Unit) {
                    // Consume pointer down / touch events to shield swipe gestures
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
                .testTag("data-lower-side")
        )

        // =========================================================================
        // 1. POST DESCRIPTION / CAPTION (Bottom-Left, above buttons)
        // Alignment: Alignment.BottomStart
        // Padding: start = 14.dp, end = 76.dp, bottom = 54.dp
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, end = 76.dp, bottom = 54.dp)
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
                    post.displayName.isNotBlank() && !post.displayName.equals("user", ignoreCase = true) -> post.displayName
                    post.username.isNotBlank() && !post.username.equals("user", ignoreCase = true) -> post.username
                    else -> "BanterLore Creator"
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
        // Padding: start = 14.dp, bottom = 12.dp
        // Layout: Horizontal Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically)
        // =========================================================================
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, bottom = 12.dp)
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
                        .scale(likeScale.value)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { triggerLike() }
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
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { isCommentSheetOpen = true }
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
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { triggerRepost() }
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
        // Padding: end = 12.dp, bottom = 14.dp
        // Layout: Vertical Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally)
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = 14.dp)
                .testTag("vertical_right_column"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // a) GIFT BUTTON: only shown on media/video posts; hidden on text-only posts
            if (post.postType != "text") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { isGiftShopOpen = true }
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
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { isMoreMenuOpen = true }
                        .padding(2.dp)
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

                DropdownMenu(
                    expanded = isMoreMenuOpen,
                    onDismissRequest = { isMoreMenuOpen = false },
                    modifier = Modifier
                        .background(Color(0xFF22222E))
                        .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(12.dp))
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy Link", color = Color.White) },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null, tint = Color.White) },
                        onClick = {
                            clipboardManager.setText(AnnotatedString("https://banterlore.app/post/${post.id}"))
                            Toast.makeText(context, "Link copied to clipboard", Toast.LENGTH_SHORT).show()
                            isMoreMenuOpen = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Share to WhatsApp", color = Color.White) },
                        leadingIcon = { Icon(Icons.Default.Share, null, tint = Color(0xFF25D366)) },
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                data = Uri.parse("https://api.whatsapp.com/send?text=${Uri.encode("Check this on BanterLore: https://banterlore.app/post/${post.id}")}")
                            }
                            try {
                                context.startActivity(intent)
                            } catch (e: Exception) {
                                Toast.makeText(context, "WhatsApp not installed", Toast.LENGTH_SHORT).show()
                            }
                            isMoreMenuOpen = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Report", color = Color(0xFFFF5252)) },
                        leadingIcon = { Icon(Icons.Default.Flag, null, tint = Color(0xFFFF5252)) },
                        onClick = {
                            Toast.makeText(context, "Post reported for review.", Toast.LENGTH_SHORT).show()
                            isMoreMenuOpen = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Block Creator", color = Color(0xFFFF5252)) },
                        leadingIcon = { Icon(Icons.Default.Block, null, tint = Color(0xFFFF5252)) },
                        onClick = {
                            Toast.makeText(context, "Creator blocked.", Toast.LENGTH_SHORT).show()
                            isMoreMenuOpen = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Not Interested", color = Color.White.copy(alpha = 0.7f)) },
                        leadingIcon = { Icon(Icons.Default.VisibilityOff, null, tint = Color.White.copy(alpha = 0.7f)) },
                        onClick = {
                            Toast.makeText(context, "We will show fewer posts like this.", Toast.LENGTH_SHORT).show()
                            isMoreMenuOpen = false
                        }
                    )
                }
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
        onSelectRecentPost = onSelectRecentPost,
        repository = repository
    )

    // Virtual Gift Shop Dialog
    VirtualGiftShopDialog(
        isOpen = isGiftShopOpen,
        onDismiss = { isGiftShopOpen = false },
        onSendGift = { gift ->
            onPostUpdated(post.copy(giftsCount = post.giftsCount + 1))
        }
    )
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
