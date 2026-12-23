package com.banterlore.app.search

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.draw.shadow
import android.view.ViewGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.draw.clipToBounds
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
        border = BorderStroke(0.6.dp, BanterBorder)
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
                    fontWeight = FontWeight.Medium,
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
                            fontWeight = FontWeight.Medium,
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
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (person.isVerified || person.isArtist) {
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onToggleFollow)
                            .testTag("person_follow_${person.userId}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (person.isFollowing) BanterSurfaceVariant else BanterRed)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            if (!person.isFollowing) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(2.dp))
                            }
                            Text(
                                text = if (person.isFollowing) "Following" else "Follow",
                                color = if (person.isFollowing) BanterText else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1.05f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onSubscribe)
                            .testTag("person_subscribe_${person.userId}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(BanterSurfaceVariant)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Subscribe",
                                color = BanterText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(0.95f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onMessage)
                            .testTag("person_message_${person.userId}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(0.6.dp, BanterBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Message",
                                color = BanterText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
            fontWeight = FontWeight.Medium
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
            .clickable(onClick = onOpenGroup)
            .testTag("group_card_${group.id}"),
        color = BanterBg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.6.dp, BanterBorder),
        shadowElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(BanterRed.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.Group, contentDescription = group.name, tint = BanterRed, modifier = Modifier.size(34.dp))
                if (!group.avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = group.avatarUrl,
                        contentDescription = group.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = group.name,
                color = BanterText,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = group.description?.takeIf { it.isNotBlank() } ?: "Community group on BanterLore",
                color = BanterMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp,
                modifier = Modifier.heightIn(min = 28.dp)
            )
            group.recommendationReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Spacer(Modifier.height(5.dp))
                Text(
                    text = reason,
                    color = Color(0xFF059669),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onOpenGroup),
                contentAlignment = Alignment.CenterStart
            ) {
                val (pillLabel, pillBg, pillText) = when {
                    group.isMember -> Triple("Open Chat", Color(0xFFECFDF5), Color(0xFF059669))
                    group.isPrivate && group.hasPendingJoinRequest -> Triple("Request Sent", Color(0xFFFEF3C7), Color(0xFFB45309))
                    group.isPrivate -> Triple("Request to Join", BanterRed.copy(alpha = 0.12f), BanterRed)
                    else -> Triple("Join Group", BanterRed.copy(alpha = 0.12f), BanterRed)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(pillBg)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = pillLabel,
                        color = pillText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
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
    val palette = LocalBanterPalette.current
    val emerald = Color(0xFF10B981)
    Surface(
        onClick = onPlayToggle,
        color = palette.bg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, BanterRed.copy(alpha = 0.28f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .testTag("song_card_${song.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(BanterRed.copy(alpha = 0.12f))
                    .border(0.6.dp, BanterRed.copy(alpha = 0.30f), RoundedCornerShape(12.dp)),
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
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = if (isPlaying) 0.42f else 0.26f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause song" else "Play song",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = emerald.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(0.6.dp, emerald.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(emerald)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "AVAILABLE",
                                color = emerald,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }
                    if (!song.style.isNullOrBlank()) {
                        Text(
                            text = "• ${song.style.uppercase()}",
                            color = palette.muted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = song.title,
                    color = palette.text,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = song.artistName.ifBlank { "BanterLore Artist" },
                        color = palette.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (song.isArtistVerified) {
                        Spacer(Modifier.width(4.dp))
                        VerifiedCheckIcon(size = 13.dp)
                    }
                    if (song.playCount > 0L) {
                        Text(
                            text = " • ${formatCompactCount(song.playCount)} plays",
                            color = palette.muted,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }
            IconButton(
                onClick = onPlayToggle,
                modifier = Modifier.testTag("song_play_${song.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) BanterRed else palette.surfaceVariant),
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
    isVideoError: Boolean = false,
    suppressPauseOverlay: Boolean = false,
    onRetryVideo: () -> Unit = {},
    isSongPlaying: Boolean = false,
    onToggleSongPlay: () -> Unit = {},
    onOpenAuthor: () -> Unit,
    onOpenPost: () -> Unit,
    onToggleFollow: () -> Unit,
    onSubscribe: () -> Unit,
    onToggleLike: () -> Unit,
    onComment: () -> Unit,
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
        if (!post.discoveryBadge.isNullOrBlank()) {
            val isNewBadge = post.discoveryBadge.equals("NEW", ignoreCase = true)
            val badgeColor = if (isNewBadge) Color(0xFF10B981) else BanterRed
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 10.dp)
            ) {
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(0.6.dp, badgeColor.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(badgeColor)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (isNewBadge) "NEW" else "TRENDING",
                            color = badgeColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.6.sp
                        )
                    }
                }
            }
        }
        // Post header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenAuthor),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BanterLoreAvatar(post.authorAvatar, post.authorName, size = 36.dp)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = post.authorName,
                            color = palette.text,
                            fontWeight = FontWeight.Medium,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (post.isAuthorVerified) {
                            Spacer(Modifier.width(3.dp))
                            VerifiedCheckIcon(size = 13.dp)
                        }
                    }
                    val timeStr = formatRelativeTime(post.createdAt)
                    if (timeStr.isNotBlank()) {
                        Text(
                            text = timeStr,
                            color = palette.muted,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            if (!isSelf && post.userId.isNotBlank()) {
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onToggleFollow),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (post.isAuthorFollowing) palette.surfaceVariant else BanterRed)
                            .padding(horizontal = 8.dp, vertical = 3.5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!post.isAuthorFollowing) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(Modifier.width(1.dp))
                        }
                        Text(
                            text = if (post.isAuthorFollowing) "Following" else "Follow",
                            color = if (post.isAuthorFollowing) palette.text else Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onSubscribe),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .border(0.6.dp, palette.border, RoundedCornerShape(14.dp))
                            .padding(horizontal = 8.dp, vertical = 3.5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Subscribe",
                            color = palette.text,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        val hasVisualMedia = (post.isVideo && !post.videoUrl.isNullOrBlank()) ||
            post.imageUrls.isNotEmpty() ||
            (post.isSong && !post.audioUrl.isNullOrBlank())

        // Caption (above media for video/photo/song posts; inside colored card for text-only posts)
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
            post.isSong && !post.audioUrl.isNullOrBlank() -> {
                SongPostMedia(
                    post = post,
                    isPlaying = isSongPlaying,
                    onTogglePlay = onToggleSongPlay
                )
            }
            post.isVideo && !post.videoUrl.isNullOrBlank() -> {
                InlineVideoPostMedia(
                    post = post,
                    videoPool = videoPool,
                    isActiveVideo = isActiveVideo,
                    firstFrameRendered = firstFrameRendered,
                    isBuffering = isVideoBuffering,
                    isPlaying = isVideoPlaying,
                    isMuted = isMuted,
                    hasError = isVideoError,
                    suppressPauseOverlay = suppressPauseOverlay,
                    onRetry = onRetryVideo,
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

        // Action bar (Like | Comment | Repost | Share) with counts directly below each icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PostActionItem(
                icon = if (post.isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                label = "Like",
                count = post.likesCount,
                tint = if (post.isLiked) BanterRed else palette.muted,
                onClick = onToggleLike,
                testTag = "post_like_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.ChatBubbleOutline,
                label = "Comment",
                count = post.commentsCount,
                tint = palette.muted,
                onClick = onComment,
                testTag = "post_comment_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.Repeat,
                label = "Repost",
                count = post.repostsCount,
                tint = if (post.isReposted) BanterRed else palette.muted,
                onClick = onToggleRepost,
                testTag = "post_repost_${post.id}",
                modifier = Modifier.weight(1f)
            )
            PostActionItem(
                icon = Icons.Filled.Share,
                label = "Share",
                count = post.sharesCount,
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
    count: Long,
    tint: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(onClick = onClick)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = formatCompactCount(count.coerceAtLeast(0L)),
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 12.sp,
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
    hasError: Boolean,
    suppressPauseOverlay: Boolean = false,
    onRetry: () -> Unit,
    onOpenPost: () -> Unit
) {
    val videoUrl = post.videoUrl.orEmpty()
    val playerVersion by videoPool.playerVersion.collectAsStateWithLifecycle()
    val videoAlpha by animateFloatAsState(
        targetValue = if (isActiveVideo && firstFrameRendered && !hasError) 1f else 0f,
        animationSpec = tween(durationMillis = 150),
        label = "video_reveal_alpha"
    )
    var videoSize by remember(post.id) { mutableStateOf(VideoSize.UNKNOWN) }

    val activePlayer = if (isActiveVideo) videoPool.getPlayerOrNull() else null
    DisposableEffect(isActiveVideo, activePlayer, playerVersion) {
        if (!isActiveVideo || activePlayer == null) return@DisposableEffect onDispose {}
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize = size
            }
        }
        activePlayer.addListener(listener)
        if (activePlayer.videoSize.width > 0 && activePlayer.videoSize.height > 0) {
            videoSize = activePlayer.videoSize
        }
        onDispose {
            activePlayer.removeListener(listener)
        }
    }

    // Fixed height matching original Search's maxHeight: 42vh + objectFit: cover so scroll layout never jumps
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(320.dp)
            .clipToBounds()
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1F2430), Color(0xFF2B1C28), Color(0xFF18222F))
                )
            )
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
        } else {
            BanterLoreAvatar(
                imageUrl = post.authorAvatar,
                displayName = post.authorName.ifBlank { "BanterLore" },
                size = 76.dp,
                showRing = true
            )
        }

        // Single TextureView bound ONLY when this card is the active visible video
        if (isActiveVideo && !hasError) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                val player = videoPool.getPlayerOrNull()
                                if (player != null && tag !== player) {
                                    player.setVideoTextureView(this@apply)
                                    tag = player
                                }
                                applyCenterCropMatrix(this@apply, videoSize)
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                applyCenterCropMatrix(this@apply, videoSize)
                            }
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                runCatching { (tag as? Player)?.clearVideoTextureView(this@apply) }
                                tag = null
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                update = { tv ->
                    @Suppress("UNUSED_EXPRESSION")
                    playerVersion
                    val player = videoPool.getPlayerOrNull()
                    if (tv.isAvailable && player != null && tv.tag !== player) {
                        player.setVideoTextureView(tv)
                        tv.tag = player
                    }
                    applyCenterCropMatrix(tv, videoSize)
                },
                onRelease = { tv ->
                    runCatching { (tv.tag as? Player)?.clearVideoTextureView(tv) }
                    tv.tag = null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .graphicsLayer { alpha = videoAlpha }
            )
        }

        // Error & Retry overlay
        if (isActiveVideo && hasError) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 20.dp, vertical = 14.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("video_retry_${post.id}"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Retry video",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Couldn't load video",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "Tap to retry",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 12.sp
                )
            }
        } else if (isActiveVideo && isBuffering && !firstFrameRendered) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(32.dp)
            )
        } else if (!suppressPauseOverlay && (!isActiveVideo || (!isPlaying && !isBuffering))) {
            // Centered Play circle when idle or paused (tapping starts/resumes inline)
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.60f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable { videoPool.togglePlayPause(post.id, videoUrl) }
                    .testTag("video_play_center_${post.id}"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play video",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        // Bottom-right Mute/Unmute toggle matching old search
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
                    .background(Color.Black.copy(alpha = 0.62f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    contentDescription = if (isMuted) "Unmute video" else "Mute video",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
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
                .height(340.dp)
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
                fontWeight = FontWeight.Medium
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
            .height(220.dp)
            .background(brush)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Medium,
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

@Composable
private fun SongPostMedia(
    post: SearchPostItem,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit
) {
    val palette = LocalBanterPalette.current
    Surface(
        onClick = onTogglePlay,
        color = palette.surface,
        shape = RoundedCornerShape(0.dp),
        border = BorderStroke(0.5.dp, palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("song_post_media_${post.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.MusicNote,
                    contentDescription = post.caption.ifBlank { "Song artwork" },
                    tint = BanterRed,
                    modifier = Modifier.size(28.dp)
                )
                if (!post.posterUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = post.posterUrl,
                        contentDescription = post.caption.ifBlank { "Song artwork" },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = post.caption.ifBlank { "Untitled Song" },
                    color = palette.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = post.artistName?.takeIf { it.isNotBlank() } ?: post.authorName,
                    color = palette.muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Surface(
                    color = BanterRed.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (isPlaying) "NOW PLAYING" else "SONG",
                        color = BanterRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier.testTag("song_post_play_${post.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (isPlaying) BanterRed else palette.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                  @Composable
fun LiveStreamCarouselSection(
    title: String,
    streams: List<SearchLiveStreamItem>,
    onOpenLive: (SearchLiveStreamItem) -> Unit,
    onViewAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // One muted preview player follows the first visible live card; never allocate one decoder per card.
    val liveRowState = rememberLazyListState()
    val firstVisibleIndex by remember { derivedStateOf { liveRowState.firstVisibleItemIndex } }
    val previewStream = streams.drop(firstVisibleIndex).firstOrNull { !it.playbackUrl.isNullOrBlank() }
    val previewUrl = previewStream?.playbackUrl
    val previewPlayer = remember(previewUrl) {
        previewUrl?.let { url ->
            runCatching {
                ExoPlayer.Builder(context.applicationContext).build().apply {
                    setMediaItem(MediaItem.fromUri(url))
                    repeatMode = Player.REPEAT_MODE_ONE
                    volume = 0f
                    playWhenReady = true
                    prepare()
                }
            }.getOrNull()
        }
    }
    DisposableEffect(previewPlayer, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> previewPlayer?.pause()
                Lifecycle.Event.ON_RESUME -> previewPlayer?.play()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching {
                previewPlayer?.run {
                    playWhenReady = false
                    stop()
                    release()
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(BanterRed))
                Spacer(Modifier.width(6.dp))
                Text(title, color = palette.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.5.sp)
            }
            if (onViewAll != null) {
                TextButton(onClick = onViewAll, contentPadding = PaddingValues(horizontal = 10.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("View all", color = BanterRed, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        LazyRow(
            state = liveRowState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(streams, key = { "live_${it.id}" }) { stream ->
                Surface(
                    onClick = { onOpenLive(stream) },
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Black,
                    border = BorderStroke(0.6.dp, palette.border),
                    modifier = Modifier.width(168.dp).height(220.dp).testTag("live_stream_card_${stream.id}")
                ) {
                    Box(Modifier.fillMaxSize()) {
                        val cover = stream.thumbnailUrl ?: stream.avatarUrl
                        if (!cover.isNullOrBlank()) {
                            AsyncImage(
                                model = cover,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (stream.id == previewStream?.id && previewPlayer != null) {
                            AndroidView(
                                factory = { viewContext ->
                                    PlayerView(viewContext).apply {
                                        useController = false
                                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        player = previewPlayer
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    }
                                },
                                update = { it.player = previewPlayer },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.24f), Color.Transparent, Color.Black.copy(alpha = 0.88f))
                                )
                            )
                        )
                        Row(
                            modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.clip(RoundedCornerShape(6.dp)).background(BanterRed).padding(horizontal = 6.dp, vertical = 3.dp)) {
                                Text("LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(Modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.62f)).padding(horizontal = 6.dp, vertical = 3.dp)) {
                                Text(formatCompactCount(stream.viewerCount), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        // Prominent creator identity sits over the live video; the video remains visible around it.
                        Box(
                            modifier = Modifier.align(Alignment.Center).size(104.dp)
                                .shadow(18.dp, CircleShape)
                                .clip(CircleShape)
                                .background(BanterRed.copy(alpha = 0.22f))
                                .border(2.dp, BanterRed.copy(alpha = 0.9f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            BanterLoreAvatar(stream.avatarUrl, stream.displayName, size = 88.dp)
                        }
                        Column(
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                stream.displayName,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                stream.title.ifBlank { "Live on BanterLore" },
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(stream.modeLabel, color = Color.White.copy(alpha = 0.82f), fontSize = 9.sp, maxLines = 1)
                                Text("·", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                                Text("Tap to watch", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

 = Color.White.copy(alpha = 0.9f),
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CompactCatalogSongCard(
    song: SearchCatalogSongItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    Surface(
        onClick = onClick,
        color = palette.bg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, palette.border),
        modifier = modifier
            .width(236.dp)
            .defaultMinSize(minHeight = 76.dp)
            .testTag("compact_catalog_song_${song.appleTrackId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = song.title, tint = palette.muted)
                if (!song.coverUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = song.coverUrl,
                        contentDescription = song.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Surface(
                    color = BanterRed.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(0.6.dp, BanterRed.copy(alpha = 0.30f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = BanterRed,
                            modifier = Modifier.size(10.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "NOT AVAILABLE",
                            color = BanterRed,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.4.sp
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = song.title,
                    color = palette.text,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = song.artistName,
                        color = palette.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (song.artistOnBanterlore) {
                        Spacer(Modifier.width(4.dp))
                        VerifiedCheckIcon(size = 12.dp)
                    }
                }
            }
        }
    }
}

@Composable
fun CatalogSongCard(
    song: SearchCatalogSongItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    Surface(
        onClick = onClick,
        color = palette.bg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, palette.border),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .defaultMinSize(minHeight = 68.dp)
            .testTag("catalog_song_card_${song.appleTrackId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = song.title, tint = palette.muted)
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
                    color = palette.text,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = song.artistName,
                        color = palette.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (song.artistOnBanterlore) {
                        Spacer(Modifier.width(4.dp))
                        VerifiedCheckIcon(size = 13.dp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = BanterRed.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(0.6.dp, BanterRed.copy(alpha = 0.30f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Info, contentDescription = null, tint = BanterRed, modifier = Modifier.size(10.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "NOT AVAILABLE",
                                color = BanterRed,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    if (song.artistOnBanterlore) {
                        Text(
                            text = "Artist on BanterLore",
                            color = BanterRed,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HashtagResultCard(
    hashtag: SearchHashtagItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    Surface(
        onClick = onClick,
        color = palette.bg,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .testTag("hashtag_card_${hashtag.name}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(BanterRed.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Tag,
                    contentDescription = "#${hashtag.name}",
                    tint = BanterRed,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "#${hashtag.name.removePrefix("#")}",
                    color = palette.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (hashtag.useCount > 0L) {
                    Text(
                        text = "${formatCompactCount(hashtag.useCount)} posts",
                        color = palette.muted,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
    HorizontalDivider(color = palette.border, thickness = 0.5.dp)
}

@Composable
fun SoundResultCard(
    sound: SearchSoundItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalBanterPalette.current
    Surface(
        onClick = onClick,
        color = palette.bg,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .testTag("sound_card_${sound.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.GraphicEq,
                    contentDescription = sound.title,
                    tint = BanterRed,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sound.title.ifBlank { "Original Sound" },
                    color = palette.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    if (!sound.artist.isNullOrBlank()) add(sound.artist)
                    if (sound.playCount > 0L) add("${formatCompactCount(sound.playCount)} plays")
                }
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta.joinToString(" • "),
                        color = palette.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
    HorizontalDivider(color = palette.border, thickness = 0.5.dp)
}

