package com.banterlore.app.search

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import coil.compose.AsyncImage
import com.banterlore.app.utils.*

@Composable
fun SearchSuggestionDropdown(
    suggestions: List<SearchSuggestionItem>,
    onSelectSuggestion: (SearchSuggestionItem) -> Unit,
    onFillSuggestion: (SearchSuggestionItem) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("search_suggestions_dropdown"),
        color = BanterBg,
        shadowElevation = 10.dp,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BanterBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BanterSurface)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SUGGESTIONS",
                    color = BanterMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
                Text(
                    text = "Tap to search",
                    color = BanterMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            HorizontalDivider(color = BanterBorder, thickness = 0.5.dp)
            suggestions.forEachIndexed { index, item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clickable { onSelectSuggestion(item) }
                        .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                        .testTag("suggestion_item_$index"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when {
                        item.kind == SuggestionKind.USER -> {
                            BanterLoreAvatar(item.avatarUrl, item.title, size = 34.dp)
                        }
                        item.kind == SuggestionKind.SONG && !item.avatarUrl.isNullOrBlank() -> {
                            AsyncImage(
                                model = item.avatarUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(BanterSurfaceVariant)
                            )
                        }
                        else -> {
                            val icon = when (item.kind) {
                                SuggestionKind.RECENT -> Icons.Filled.History
                                SuggestionKind.TRENDING -> Icons.Filled.TrendingUp
                                SuggestionKind.HASHTAG -> Icons.Filled.Tag
                                SuggestionKind.SONG -> Icons.Filled.MusicNote
                                SuggestionKind.USER -> Icons.Filled.TrendingUp
                            }
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(BanterSurfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = item.subtitle,
                                    tint = if (item.kind == SuggestionKind.TRENDING || item.kind == SuggestionKind.HASHTAG) BanterRed else BanterMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            color = BanterText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (item.subtitle.isNotBlank()) {
                            Text(
                                text = item.subtitle,
                                color = BanterMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(
                        onClick = { onFillSuggestion(item) },
                        modifier = Modifier.testTag("suggestion_fill_$index")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NorthWest,
                            contentDescription = "Fill search query",
                            tint = BanterMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (index < suggestions.lastIndex) {
                    HorizontalDivider(color = BanterBorder, thickness = 0.5.dp)
                }
            }
        }
    }
}

@Composable
fun FacebookPersonCard(
    person: SearchPerson,
    isSelf: Boolean,
    onOpenProfile: () -> Unit,
    onToggleFollow: () -> Unit,
    onSubscribe: () -> Unit,
    onMessage: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenProfile)
            .testTag("person_card_${person.userId}"),
        color = BanterBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BanterLoreAvatar(person.avatarUrl, person.displayName, size = 50.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = person.displayName,
                            color = BanterText,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (person.isVerified) {
                            Spacer(Modifier.width(4.dp))
                            VerifiedCheckIcon(size = 15.dp)
                        }
                    }
                    if (person.username.isNotBlank()) {
                        Text(
                            text = "@${person.username}",
                            color = BanterMuted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!isSelf) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onToggleFollow,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (person.isFollowing) BanterSurfaceVariant else BanterRed,
                            contentColor = if (person.isFollowing) BanterText else Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("person_follow_${person.userId}")
                    ) {
                        if (!person.isFollowing) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(3.dp))
                        }
                        Text(
                            text = if (person.isFollowing) "Following" else "Follow",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onSubscribe,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BanterSurfaceVariant,
                            contentColor = BanterText
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(1.05f)
                            .height(48.dp)
                            .testTag("person_subscribe_${person.userId}")
                    ) {
                        Text(
                            text = "Subscribe",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onMessage,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BanterBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = BanterText),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(0.95f)
                            .height(48.dp)
                            .testTag("person_message_${person.userId}")
                    ) {
                        Text(
                            text = "Message",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CountStatInline(count = person.followingCount, label = "Following")
                CountStatInline(count = person.followersCount, label = "Followers")
                CountStatInline(count = person.subscribersCount, label = "Subscribers")
            }
        }
    }
    HorizontalDivider(color = BanterBorder, thickness = 0.5.dp)
}

@Composable
private fun CountStatInline(count: Long, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = formatCompactCount(count),
            color = BanterText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = BanterMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
fun TrendingGroupCard(
    group: SearchGroupItem,
    onOpenGroup: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .width(216.dp)
            .clickable(onClick = onOpenGroup)
            .testTag("group_card_${group.id}"),
        color = BanterBg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BanterBorder)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BanterSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Group, contentDescription = group.name, tint = BanterRed, modifier = Modifier.size(22.dp))
                    if (!group.avatarUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = group.avatarUrl,
                            contentDescription = group.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = group.name,
                    color = BanterText,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = group.description?.takeIf { it.isNotBlank() } ?: "Join the conversation on BanterLore.",
                color = BanterMuted,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp,
                modifier = Modifier.heightIn(min = 32.dp)
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onOpenGroup,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BanterRed,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = "Join Group",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun SearchSongCard(
    song: SearchSongItem,
    isPlaying: Boolean,
    onPlayToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onPlayToggle,
        color = BanterBg,
        modifier = modifier
            .fillMaxWidth()
            .testTag("song_card_${song.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(BanterSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = song.title, tint = BanterRed)
                if (!song.coverUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = song.coverUrl,
                        contentDescription = song.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    color = BanterText,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${song.artistName} • ${formatCompactCount(song.playCount)} plays",
                    color = BanterMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onPlayToggle,
                modifier = Modifier.testTag("song_play_${song.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) BanterRed else BanterSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause song" else "Play song",
                        tint = if (isPlaying) Color.White else BanterRed,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
    HorizontalDivider(color = BanterBorder, thickness = 0.5.dp)
}

@Composable
fun FacebookPostCard(
    post: SearchPostItem,
    isSelf: Boolean,
    videoPool: NativeSearchVideoPool,
    isActiveVideo: Boolean,
    firstFrameRendered: Boolean,
    isVideoBuffering: Boolean,
    isVideoPlaying: Boolean,
    isMuted: Boolean,
    onOpenAuthor: () -> Unit,
    onOpenPost: () -> Unit,
    onToggleFollow: () -> Unit,
    onSubscribe: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleRepost: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.bg)
            .testTag("search_post_card_${post.id}")
    ) {
        // Post header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenAuthor),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BanterLoreAvatar(post.authorAvatar, post.authorName, size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = post.authorName,
                            color = palette.text,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (post.isAuthorVerified) {
                            Spacer(Modifier.width(4.dp))
                            VerifiedCheckIcon(size = 14.dp)
                        }
                    }
                    val timeStr = formatRelativeTime(post.createdAt)
                    if (timeStr.isNotBlank()) {
                        Text(
                            text = timeStr,
                            color = palette.muted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            if (!isSelf && post.userId.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (post.isAuthorFollowing) palette.surfaceVariant else BanterRed)
                        .clickable(onClick = onToggleFollow)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!post.isAuthorFollowing) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    Text(
                        text = if (post.isAuthorFollowing) "Following" else "Follow",
                        color = if (post.isAuthorFollowing) palette.text else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                        .clickable(onClick = onSubscribe)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Subscribe",
                        color = palette.text,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        val hasVisualMedia = (post.isVideo && !post.videoUrl.isNullOrBlank()) || post.imageUrls.isNotEmpty()

        // Caption (above media for video/photo posts; inside colored card for text-only posts)
        if (hasVisualMedia && post.caption.isNotBlank()) {
            Text(
                text = post.caption,
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenPost)
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
            Spacer(Modifier.height(6.dp))
        }

        // Media body
        when {
            post.isVideo && !post.videoUrl.isNullOrBlank() -> {
                InlineVideoPostMedia(
                    post = post,
                    videoPool = videoPool,
                    isActiveVideo = isActiveVideo,
                    firstFrameRendered = firstFrameRendered,
                    isBuffering = isVideoBuffering,
                    isPlaying = isVideoPlaying,
                    isMuted = isMuted,
                    onOpenPost = onOpenPost
                )
            }
            post.imageUrls.isNotEmpty() -> {
                PhotoCarouselMedia(
                    images = post.imageUrls,
                    caption = post.caption,
                    onClick = onOpenPost
                )
            }
            else -> {
                ColoredTextPostCard(
                    text = post.caption.ifBlank { "Shared a post" },
                    bgColorRaw = post.bgColor,
                    onClick = onOpenPost
                )
            }
        }

        // Action bar (Like | Comment | Repost | Share)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PostActionItem(
                icon = if (post.isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                label = if (post.likesCount > 0) formatCompactCount(post.likesCount) else "Like",
                tint = if (post.isLiked) BanterRed else palette.muted,
                onClick = onToggleLike,
                testTag = "post_like_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.ChatBubbleOutline,
                label = if (post.commentsCount > 0) formatCompactCount(post.commentsCount) else "Comment",
                tint = palette.muted,
                onClick = onOpenPost,
                testTag = "post_comment_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.Repeat,
                label = if (post.repostsCount > 0) formatCompactCount(post.repostsCount) else "Repost",
                tint = if (post.isReposted) BanterRed else palette.muted,
                onClick = onToggleRepost,
                testTag = "post_repost_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.Share,
                label = "Share",
                tint = palette.muted,
                onClick = onShare,
                testTag = "post_share_${post.id}",
                modifier = Modifier.weight(1f)
            )
        }

        // Subtle Facebook-style section divider between posts
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(palette.surface)
        )
    }
}

@Composable
private fun PostActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxHeight()
            .clickable(onClick = onClick)
            .testTag(testTag),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun InlineVideoPostMedia(
    post: SearchPostItem,
    videoPool: NativeSearchVideoPool,
    isActiveVideo: Boolean,
    firstFrameRendered: Boolean,
    isBuffering: Boolean,
    isPlaying: Boolean,
    isMuted: Boolean,
    onOpenPost: () -> Unit
) {
    val videoUrl = post.videoUrl.orEmpty()
    val videoAlpha by animateFloatAsState(
        targetValue = if (isActiveVideo && firstFrameRendered) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "video_reveal_alpha"
    )
    var videoSize by remember { mutableStateOf(VideoSize.UNKNOWN) }

    if (isActiveVideo) {
        val activePlayer = videoPool.getPlayerOrNull()
        DisposableEffect(activePlayer) {
            if (activePlayer == null) return@DisposableEffect onDispose {}
            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(size: VideoSize) {
                    videoSize = size
                }
            }
            activePlayer.addListener(listener)
            videoSize = activePlayer.videoSize
            onDispose {
                activePlayer.removeListener(listener)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(320.dp)
            .background(Color.Black)
            .clickable(onClick = onOpenPost),
        contentAlignment = Alignment.Center
    ) {
        // Instant thumbnail poster behind video so there is never a black flash
        if (!post.posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = post.posterUrl,
                contentDescription = post.caption.ifBlank { "Video thumbnail" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Single TextureView bound ONLY when this card is the active visible video (prevents SurfaceView bleed)
        if (isActiveVideo) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                videoPool.getPlayerOrNull()?.setVideoTextureView(this@apply)
                                applyCenterCropMatrix(this@apply, videoSize)
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                applyCenterCropMatrix(this@apply, videoSize)
                            }
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                runCatching { videoPool.getPlayerOrNull()?.clearVideoTextureView(this@apply) }
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                update = { tv ->
                    if (tv.isAvailable) {
                        videoPool.getPlayerOrNull()?.setVideoTextureView(tv)
                    }
                    applyCenterCropMatrix(tv, videoSize)
                },
                onRelease = { tv ->
                    runCatching { videoPool.getPlayerOrNull()?.clearVideoTextureView(tv) }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = videoAlpha }
            )
        }

        // Buffering spinner only while actively preparing this video
        if (isActiveVideo && isBuffering && !firstFrameRendered) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(32.dp)
            )
        }

        // Play indicator when scrolled off or paused
        if (!isActiveVideo || (!isPlaying && !isBuffering)) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play video",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        // Bottom-left Play/Pause toggle
        IconButton(
            onClick = { videoPool.togglePlayPause(post.id, videoUrl) },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp)
                .testTag("video_play_toggle_${post.id}")
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isActiveVideo && isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isActiveVideo && isPlaying) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Bottom-right Mute/Unmute toggle
        IconButton(
            onClick = { videoPool.toggleMute() },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .testTag("video_mute_toggle_${post.id}")
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private fun applyCenterCropMatrix(textureView: TextureView, videoSize: VideoSize) {
    val vw = videoSize.width.toFloat()
    val vh = videoSize.height.toFloat()
    val tw = textureView.width.toFloat()
    val th = textureView.height.toFloat()
    if (vw <= 0f || vh <= 0f || tw <= 0f || th <= 0f) return

    val scaleX = tw / vw
    val scaleY = th / vh
    val scale = maxOf(scaleX, scaleY)
    val scaledW = vw * scale
    val scaledH = vh * scale

    val matrix = Matrix().apply {
        setScale(scaledW / tw, scaledH / th, tw / 2f, th / 2f)
    }
    textureView.setTransform(matrix)
}

@Composable
private fun PhotoCarouselMedia(
    images: List<String>,
    caption: String,
    onClick: () -> Unit
) {
    if (images.size == 1) {
        AsyncImage(
            model = images.first(),
            contentDescription = caption.ifBlank { "Photo post" },
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 240.dp, max = 380.dp)
                .background(BanterSurfaceVariant)
                .clickable(onClick = onClick)
        )
        return
    }

    val pagerState = rememberPagerState(pageCount = { images.size })
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(340.dp)
            .background(BanterSurfaceVariant)
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            AsyncImage(
                model = images[page],
                contentDescription = caption.ifBlank { "Photo ${page + 1} of ${images.size}" },
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(onClick = onClick)
            )
        }

        // Top-right 1/N badge
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "${pagerState.currentPage + 1}/${images.size}",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Bottom dots indicator
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            repeat(images.size.coerceAtMost(8)) { idx ->
                val active = idx == pagerState.currentPage
                Box(
                    modifier = Modifier
                        .size(if (active) 7.dp else 6.dp)
                        .clip(CircleShape)
                        .background(if (active) Color.White else Color.White.copy(alpha = 0.5f))
                )
            }
        }
    }
}

@Composable
private fun ColoredTextPostCard(
    text: String,
    bgColorRaw: String?,
    onClick: () -> Unit
) {
    val brush = remember(bgColorRaw) { resolvePostBackgroundBrush(bgColorRaw) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 210.dp)
            .background(brush)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            lineHeight = 29.sp,
            maxLines = 8,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun resolvePostBackgroundBrush(raw: String?): Brush {
    if (!raw.isNullOrBlank()) {
        val hexMatches = Regex("#([0-9a-fA-F]{6})").findAll(raw).map { it.value }.toList()
        if (hexMatches.size >= 2) {
            val c1 = runCatching { Color(android.graphics.Color.parseColor(hexMatches[0])) }.getOrNull()
            val c2 = runCatching { Color(android.graphics.Color.parseColor(hexMatches[1])) }.getOrNull()
            if (c1 != null && c2 != null) {
                return Brush.linearGradient(listOf(c1, c2))
            }
        } else if (hexMatches.size == 1) {
            val c = runCatching { Color(android.graphics.Color.parseColor(hexMatches[0])) }.getOrNull()
            if (c != null) return Brush.linearGradient(listOf(c, c.copy(alpha = 0.85f)))
        }
    }
    return Brush.linearGradient(listOf(Color(0xFFE11D48), Color(0xFFBE123C)))
}
