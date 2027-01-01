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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.banterlore.app.utils.LocalBanterPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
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
    val preferenceAccountId = com.banterlore.app.upload.SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: "anonymous"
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
            val isSongPost = post.postType == "song" || post.postType == "song_clip"
            val persisted = repository.toggleLike(post.id, nextLiked, isSong = isSongPost, ownerId = post.userId)
            if (persisted) {
                if (nextLiked) repository.recordFeedSignalAsync(post.id, RankedFeedLogic.SIGNAL_LIKE)
                FeedRotationManager.recordPreferenceSignal(
                    context = context,
                    postId = post.id,
                    creatorId = post.userId,
                    caption = post.caption,
                    signal = if (nextLiked) FeedPreferenceSignal.LIKED else FeedPreferenceSignal.UNLIKED,
                    expectedAccountId = preferenceAccountId
                )
            }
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
        if (com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()) {
            com.banterlore.app.utils.openWebRouteFallback(context, "/auth")
        } else {
            val nextReposted = !post.isReposted
            val nextCount = if (nextReposted) post.repostsCount + 1 else (post.repostsCount - 1).coerceAtLeast(0)
            onPostUpdated(post.copy(isReposted = nextReposted, repostsCount = nextCount))

            coroutineScope.launch {
                repostRotation.animateTo(
                    targetValue = repostRotation.value + 360f,
                    animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing)
                )
            }

            coroutineScope.launch {
                val isSongPost = post.postType == "song" || post.postType == "song_clip"
                repository.toggleRepost(post.id, nextReposted, isSong = isSongPost, ownerId = post.userId)
            }
        }
    }

    var isSaveBusy by remember(post.id) { mutableStateOf(false) }

    // Save toggle: optimistic, reconciled with toggle_save / favorites fallback.
    val triggerSave: () -> Unit = {
        if (com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()) {
            com.banterlore.app.utils.openWebRouteFallback(context, "/auth")
        } else if (!isSaveBusy) {
            val wasSaved = post.isSaved
            isSaveBusy = true
            onPostUpdated(post.copy(
                isSaved = !wasSaved,
                savesCount = (post.savesCount + if (!wasSaved) 1 else -1).coerceAtLeast(0)
            ))
            coroutineScope.launch {
                val saved = repository.toggleSave(post.id, wasSaved)
                if (saved == null) {
                    onPostUpdated(post.copy(isSaved = wasSaved, savesCount = post.savesCount))
                    Toast.makeText(context, "Could not update save. Please try again.", Toast.LENGTH_SHORT).show()
                } else {
                    if (saved) {
                        FeedRotationManager.recordPreferenceSignal(
                            context, post.id, post.userId, post.caption,
                            FeedPreferenceSignal.FAVORITED, expectedAccountId = preferenceAccountId
                        )
                    }
                    Toast.makeText(context, if (saved) "Saved" else "Removed from saved", Toast.LENGTH_SHORT).show()
                }
                isSaveBusy = false
            }
        }
    }

    // A completed share action: count it and record the ranking signal.
    val recordShare: () -> Unit = {
        onPostUpdated(post.copy(sharesCount = post.sharesCount + 1))
        repository.recordFeedSignalAsync(post.id, RankedFeedLogic.SIGNAL_SHARE)
    }

    var isFollowBusy by remember(post.id) { mutableStateOf(false) }
    var isSubscribeBusy by remember(post.id) { mutableStateOf(false) }

    val triggerFollow: () -> Unit = {
        if (com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()) {
            com.banterlore.app.utils.openWebRouteFallback(context, "/auth")
        } else if (!isFollowBusy && post.userId.isNotBlank()) {
            val prevFollowing = post.isFollowing
            val optimistic = !prevFollowing
            isFollowBusy = true
            onPostUpdated(post.copy(isFollowing = optimistic))
            coroutineScope.launch {
                val persisted = repository.toggleFollow(post.userId, prevFollowing)
                onPostUpdated(post.copy(isFollowing = persisted))
                isFollowBusy = false
            }
        }
    }

    val triggerSubscribe: () -> Unit = {
        if (com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()) {
            com.banterlore.app.utils.openWebRouteFallback(context, "/auth")
        } else if (!isSubscribeBusy && post.userId.isNotBlank()) {
            val prevSubscribed = post.isSubscribed
            val optimistic = !prevSubscribed
            isSubscribeBusy = true
            onPostUpdated(post.copy(isSubscribed = optimistic))
            coroutineScope.launch {
                val persisted = repository.toggleSubscribe(post.userId, prevSubscribed)
                onPostUpdated(post.copy(isSubscribed = persisted))
                if (persisted != prevSubscribed) {
                    Toast.makeText(
                        context,
                        if (persisted) "Subscribed to creator" else "Subscription canceled",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                isSubscribeBusy = false
            }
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
                .fillMaxHeight(0.38f)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.45f),
                            Color.Black.copy(alpha = 0.80f)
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
        // 1. TOP AUTHOR HEADER BAR (BanterLore original style: Avatar, Name, Age, Follow, Subscribe)
        // =========================================================================
        val displayNameToShow = when {
            post.displayName.isNotBlank() && !post.displayName.equals("user", ignoreCase = true) && !post.displayName.equals("creator", ignoreCase = true) -> post.displayName
            post.username.isNotBlank() && !post.username.equals("user", ignoreCase = true) && !post.username.equals("creator", ignoreCase = true) -> post.username
            else -> "Member"
        }
        val compactAge = remember(post.createdAt) { formatCompactPostAge(post.createdAt) }
        val isOwnPost = repository.isCurrentUser(post.userId)

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.78f),
                            Color.Black.copy(alpha = 0.36f),
                            Color.Transparent
                        )
                    )
                )
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("post_author_header"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(enabled = post.userId.isNotBlank()) { onOpenProfile(post.userId) },
                contentAlignment = Alignment.CenterStart
            ) {
                if (!post.userAvatar.isNullOrBlank()) {
                    AsyncImage(
                        model = post.userAvatar,
                        contentDescription = displayNameToShow,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .border(0.6.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF282832))
                            .border(0.6.dp, Color.White.copy(alpha = 0.4f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = displayNameToShow.firstOrNull()?.uppercase() ?: "B",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = post.userId.isNotBlank()) { onOpenProfile(post.userId) }
                    .padding(vertical = 2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = displayNameToShow,
                        color = Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (post.isVerified) {
                        Spacer(modifier = Modifier.width(4.dp))
                        com.banterlore.app.utils.VerifiedCheckIcon(size = 14.dp)
                    }
                }
                if (compactAge.isNotBlank()) {
                    Text(
                        text = compactAge,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }

            if (!isOwnPost && post.userId.isNotBlank()) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { triggerFollow() }
                        .testTag("header_follow_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (post.isFollowing) Color.White.copy(alpha = 0.16f) else Color(0xFFEF3154),
                        border = if (post.isFollowing) BorderStroke(0.6.dp, Color.White.copy(alpha = 0.3f)) else null
                    ) {
                        Text(
                            text = if (post.isFollowing) "Following" else "+ Follow",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { triggerSubscribe() }
                        .testTag("header_subscribe_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (post.isSubscribed) Color(0xFF25252E) else Color.White,
                        border = if (post.isSubscribed) BorderStroke(0.6.dp, Color(0xFFEF3154)) else null
                    ) {
                        Text(
                            text = if (post.isSubscribed) "Subscribed" else "Subscribe",
                            color = if (post.isSubscribed) Color.White else Color(0xFF111115),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // =========================================================================
        // 2. BOTTOM-LEFT CAPTION & FROSTED PILL ACTION ROW (No creator name / No music marquee)
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, end = 88.dp, bottom = 14.dp)
                .testTag("post_caption_container"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (post.isBoosted || post.isPinned) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                        .testTag(if (post.isBoosted) "boosted_label" else "pinned_label")
                ) {
                    Icon(
                        imageVector = if (post.isBoosted) Icons.Default.TrendingUp else Icons.Default.PushPin,
                        contentDescription = null,
                        tint = Color(0xFFF4AE53),
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            post.isBoosted && post.isPinned -> "Boosted · Pinned"
                            post.isBoosted -> "Boosted · Paid promotion"
                            else -> "Pinned by BanterLore"
                        },
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            if (post.caption.isNotBlank() && post.postType != "text") {
                val isLongCaption = post.caption.length > 55 || post.caption.contains("\n")
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { isCommentSheetOpen = true }
                        .padding(vertical = 1.dp)
                ) {
                    Text(
                        text = post.caption,
                        color = Color.White.copy(alpha = 0.96f),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isLongCaption) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "more",
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(bottom = 1.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .testTag("horizontal_action_bar"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // a) LIKE PILL
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.wrapContentSize()
                ) {
                    particles.forEach { particle ->
                        FloatingParticleHeart(particle = particle)
                    }

                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .scale(likeScale.value)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { triggerLike() }
                            .testTag("like_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = if (post.isLiked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (post.isLiked) Color(0xFFFE2C55) else Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "${post.likesCount}",
                                color = if (post.isLiked) Color(0xFFFE2C55) else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // b) COMMENT PILL
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { isCommentSheetOpen = true }
                        .testTag("comment_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.50f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "Comment",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.commentsCount}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // c) REPOST PILL
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { triggerRepost() }
                        .testTag("repost_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.50f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Repeat,
                            contentDescription = "Repost",
                            tint = if (post.isReposted) Color(0xFFEF3154) else Color.White,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(repostRotation.value)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.repostsCount}",
                            color = if (post.isReposted) Color(0xFFEF3154) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                // d) SAVE PILL
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { triggerSave() }
                        .testTag("save_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.50f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = if (post.isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = if (post.isSaved) "Saved" else "Save",
                            tint = if (post.isSaved) Color(0xFFF4AE53) else Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.savesCount}",
                            color = if (post.isSaved) Color(0xFFF4AE53) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // e) SHARE PILL (opens the existing share sheet)
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { isMoreMenuOpen = true }
                        .testTag("share_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.50f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.sharesCount}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // =========================================================================
        // 3. VERTICAL RIGHT COLUMN (Bottom-Right: Gift + Options)
        // =========================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = 14.dp)
                .testTag("vertical_right_column"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // a) GIFT BUTTON (white icon matching original BanterLore viewer; hidden on text posts)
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
                        contentDescription = "Send Gift",
                        tint = Color.White,
                        modifier = Modifier.size(27.dp)
                    )
                    if (post.giftsCount > 0) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "${post.giftsCount}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // b) OPTIONS BUTTON WITH 3 HORIZONTAL DOTS & LABEL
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

    if (isMoreMenuOpen) {
        BackHandler(enabled = true) {
            isMoreMenuOpen = false
        }
        val shareUrl = com.banterlore.app.utils.ExternalShareAttributionManager.appendRefParam(
            "https://banterlore.app/post/${post.id}",
            context
        )
        val shareCaption = post.caption.ifBlank { "Watch this on BanterLore" }
        val isCreator = repository.isCurrentUser(post.userId)
        val showCreatorControlsHorizontally = fromProfile && isCreator
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val palette = LocalBanterPalette.current

        ModalBottomSheet(
            onDismissRequest = { isMoreMenuOpen = false },
            sheetState = sheetState,
            containerColor = palette.bg,
            contentColor = palette.text,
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
                            .background(palette.muted.copy(alpha = 0.35f))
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
                            tint = palette.text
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
                if (post.rankReasons.isNotEmpty() || post.isBoosted || post.isPinned) {
                    Text(
                        text = "Why you're seeing this: " + (
                            post.rankReasons.map { RankedFeedLogic.reasonLabel(it) }
                                .ifEmpty { listOf(if (post.isBoosted) "Boosted by the creator" else "Pinned by BanterLore") }
                                .joinToString(" · ")
                        ),
                        color = palette.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("rank_reasons_text")
                    )
                }
                Text(
                    text = "Share to Apps",
                    color = palette.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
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
                                    recordShare()
                                    isMoreMenuOpen = false
                                }
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                                    .border(0.6.dp, Color.White.copy(alpha = 0.2f), CircleShape),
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
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = label,
                                color = palette.text,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                HorizontalDivider(color = palette.border)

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
                                color = palette.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.Lock,
                                label = if (post.downloadsLocked) "Unlock Downloads" else "Lock Downloads",
                                tint = palette.text,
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
                                tint = palette.text,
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
                                color = palette.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            OverlaySheetActionTile(
                                icon = if (post.isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                label = if (post.isSaved) "Saved — tap to remove" else "Save",
                                tint = palette.text,
                                onClick = {
                                    triggerSave()
                                    isMoreMenuOpen = false
                                }
                            )
                            OverlaySheetActionTile(
                                icon = Icons.Default.ContentCopy,
                                label = "Copy Link",
                                tint = palette.text,
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(shareUrl))
                                    recordShare()
                                    Toast.makeText(context, "Link copied to clipboard", Toast.LENGTH_SHORT).show()
                                    isMoreMenuOpen = false
                                }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Media Controls",
                        color = palette.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OverlaySheetActionTile(
                            icon = if (post.isSaved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            label = if (post.isSaved) "Saved — tap to remove" else "Save",
                            tint = palette.text,
                            onClick = {
                                triggerSave()
                                isMoreMenuOpen = false
                            }
                        )
                        OverlaySheetActionTile(
                            icon = Icons.Default.VisibilityOff,
                            label = "Not Interested",
                            tint = palette.text,
                            onClick = {
                                repository.recordFeedSignalAsync(post.id, RankedFeedLogic.SIGNAL_NOT_INTERESTED)
                                FeedRotationManager.recordPreferenceSignal(
                                    context, post.id, post.userId, post.caption,
                                    FeedPreferenceSignal.NOT_INTERESTED, expectedAccountId = preferenceAccountId
                                )
                                coroutineScope.launch { repository.setContentInterest(post.id, "not_interested") }
                                onPostDeleted(post.id)
                                Toast.makeText(context, "We will show fewer posts like this.", Toast.LENGTH_SHORT).show()
                                isMoreMenuOpen = false
                            }
                        )
                        OverlaySheetActionTile(
                            icon = Icons.Default.HideSource,
                            label = "Hide this post",
                            tint = palette.text,
                            onClick = {
                                repository.recordFeedSignalAsync(post.id, RankedFeedLogic.SIGNAL_HIDE)
                                coroutineScope.launch { repository.setContentInterest(post.id, "hidden") }
                                onPostDeleted(post.id)
                                Toast.makeText(context, "Post hidden. You won't see it in your feed.", Toast.LENGTH_SHORT).show()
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
    val palette = LocalBanterPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .border(0.6.dp, palette.border, RoundedCornerShape(14.dp))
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

private fun formatCompactPostAge(iso: String): String {
    if (iso.isBlank()) return ""
    return try {
        val instant = try {
            OffsetDateTime.parse(iso).toInstant()
        } catch (_: Exception) {
            Instant.parse(iso)
        }
        val secs = Duration.between(instant, Instant.now()).seconds.coerceAtLeast(0)
        when {
            secs < 60 -> "just now"
            secs < 3600 -> "${secs / 60}m"
            secs < 86_400 -> "${secs / 3600}h"
            secs < 604_800 -> "${secs / 86_400}d"
            else -> "${secs / 604_800}w"
        }
    } catch (_: Exception) {
        ""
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
