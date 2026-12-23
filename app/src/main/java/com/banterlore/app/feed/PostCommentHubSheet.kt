package com.banterlore.app.feed

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.openWebRouteFallback
import kotlinx.coroutines.launch

private enum class CommentSortMode(val label: String, val description: String) {
    MOST_RELEVANT("Most relevant", "Top likes and recent engagement first"),
    NEWEST("Newest", "Most recent comments at the top"),
    ALL_COMMENTS("All comments", "Every comment on this post")
}

private enum class MediaDrawerTab(val label: String) {
    EMOJI("Emoji"),
    STICKERS("Stickers"),
    REACTIONS("Quick")
}

private val QuickEmojiList = listOf(
    "😂", "❤️", "🔥", "😍", "👏", "💯", "🙌", "😭",
    "🤣", "✨", "🎉", "😎", "🤩", "🥰", "👍", "🙏",
    "😮", "😢", "😡", "🤯", "💪", "🫶", "🎶", "👀",
    "💥", "🚀", "👑", "🌟", "💫", "😁", "😅", "🤝"
)

private val StickerList = listOf(
    "🔥 FIRE!" to Color(0xFFFFEDD5),
    "😂 SO FUNNY" to Color(0xFFFEF9C3),
    "❤️ LOVE THIS" to Color(0xFFFFE4E6),
    "💯 100%" to Color(0xFFDCFCE7),
    "👏 BRAVO" to Color(0xFFE0F2FE),
    "👑 LEGEND" to Color(0xFFF3E8FF),
    "🚀 TO THE TOP" to Color(0xFFE0E7FF),
    "😍 AMAZING" to Color(0xFFFCE7F3)
)

private val QuickReactionPhrases = listOf(
    "Love this! ❤️",
    "This is fire 🔥",
    "So good 😂",
    "Facts 💯",
    "Respect 🙌",
    "Needed this today ✨"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostCommentHubSheet(
    post: FeedPost,
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onLikePost: () -> Unit,
    onRepostPost: () -> Unit,
    onCommentAdded: () -> Unit = {},
    onSelectRecentPost: (CreatorRecentPost) -> Unit,
    repository: SupabaseFeedRepository
) {
    if (!isOpen) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    // Partial lower-half start so the post/video remains visible above the sheet (Facebook style)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    var comments by remember { mutableStateOf<List<PostComment>>(emptyList()) }
    var recentPosts by remember { mutableStateOf<List<CreatorRecentPost>>(emptyList()) }
    var isLoadingComments by remember { mutableStateOf(true) }
    var commentInputText by remember { mutableStateOf("") }
    var isSubmittingComment by remember { mutableStateOf(false) }

    var sortMode by remember { mutableStateOf(CommentSortMode.MOST_RELEVANT) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showRecentPosts by remember { mutableStateOf(false) }

    var activeDrawerTab by remember { mutableStateOf<MediaDrawerTab?>(null) }
    var liveViewsCount by remember(post.id, post.viewsCount) { mutableStateOf(post.viewsCount) }

    val currentUserDisplayName = remember {
        val raw = SupabaseClient.currentUserName?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserHandle?.takeIf { it.isNotBlank() }
            ?: "you"
        raw.substringBefore(" ").ifBlank { raw }
    }

    val userInitials = remember(currentUserDisplayName) {
        val n = currentUserDisplayName.trim()
        if (n.length >= 2) n.take(2).uppercase() else n.uppercase().ifEmpty { "U" }
    }

    val displayedComments = remember(comments, sortMode) {
        when (sortMode) {
            CommentSortMode.MOST_RELEVANT -> comments.sortedWith(
                compareByDescending<PostComment> { it.likesCount }
                    .thenByDescending { it.id.startsWith("local-") }
            )
            CommentSortMode.NEWEST -> comments
            CommentSortMode.ALL_COMMENTS -> comments
        }
    }

    fun postCommentText(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || isSubmittingComment) return
        val hasToken = !SupabaseClient.currentUserToken.isNullOrBlank()
        if (!hasToken) {
            Toast.makeText(context, "Please sign in to post a comment.", Toast.LENGTH_SHORT).show()
            openWebRouteFallback(context, "/auth")
            return
        }
        commentInputText = ""
        activeDrawerTab = null
        focusManager.clearFocus()
        isSubmittingComment = true
        val optimisticId = "local-${System.currentTimeMillis()}"
        val optimistic = PostComment(
            id = optimisticId,
            postId = post.id,
            userId = SupabaseClient.currentUserId ?: "current_user",
            username = SupabaseClient.currentUserHandle ?: "you",
            displayName = SupabaseClient.currentUserName ?: "You",
            text = text,
            timeAgo = "just now"
        )
        comments = listOf(optimistic) + comments
        onCommentAdded()
        val isSongPost = post.postType == "song" || post.postType == "song_clip"
        coroutineScope.launch {
            try {
                val saved = repository.addComment(post.id, text, isSong = isSongPost, ownerId = post.userId)
                comments = comments.map { if (it.id == optimisticId) saved else it }
            } catch (error: Exception) {
                comments = comments.filterNot { it.id == optimisticId }
                Toast.makeText(context, error.message ?: "Comment could not be sent. Try again.", Toast.LENGTH_LONG).show()
            } finally {
                isSubmittingComment = false
            }
        }
    }

    fun sharePost() {
        val url = "https://banterlore.app/post/${post.id}"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "${post.caption.take(120)}\n$url".trim())
        }
        try {
            context.startActivity(Intent.createChooser(shareIntent, "Share post"))
        } catch (_: Exception) {}
    }

    LaunchedEffect(post.id) {
        isLoadingComments = true
        val isSongPost = post.postType == "song" || post.postType == "song_clip"
        comments = repository.getComments(post.id, isSong = isSongPost)
        isLoadingComments = false
        val refreshedViews = repository.fetchAccurateViewCount(post.id, post.postType)
        if (refreshedViews > liveViewsCount) {
            liveViewsCount = refreshedViews
        }
        recentPosts = repository.getRecentPostsByCreator(post.userId, post.id)
    }

    BackHandler(enabled = activeDrawerTab != null || showRecentPosts) {
        if (activeDrawerTab != null) {
            activeDrawerTab = null
        } else if (showRecentPosts) {
            showRecentPosts = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        containerColor = Color.White,
        scrimColor = Color.Black.copy(alpha = 0.28f),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFFCBD5E1))
                )
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("post_comment_hub_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp, max = 640.dp)
                .navigationBarsPadding()
                .imePadding()
                .background(Color.White)
        ) {
            // 1. Facebook-style reaction summary + Like / Share / Close row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .testTag("persistent_top_stats_strip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Overlapping reaction icons + engagement summary
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onLikePost() }
                        .padding(vertical = 4.dp, horizontal = 2.dp)
                ) {
                    Box(modifier = Modifier.width(34.dp).height(20.dp)) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1877F2))
                                .align(Alignment.CenterStart),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ThumbUp,
                                contentDescription = "Likes",
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFE11D48))
                                .align(Alignment.CenterEnd),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Favorite,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    Text(
                        text = formatCompactStat(post.likesCount),
                        color = Color(0xFF0F172A),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(text = "•", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    Text(
                        text = "${comments.size.coerceAtLeast(post.commentsCount)} comments",
                        color = Color(0xFF475569),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (liveViewsCount > 0) {
                        Text(text = "•", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("comments_views_count")
                        ) {
                            Text(
                                text = "${formatCompactStat(liveViewsCount)} views",
                                color = Color(0xFF64748B),
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                // Right actions: Share + Close (48dp touch targets)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onRepostPost() },
                        modifier = Modifier.testTag("comments_repost_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Repeat,
                            contentDescription = "Repost",
                            tint = Color(0xFF475569),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { sharePost() },
                        modifier = Modifier.testTag("comments_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share post",
                            tint = Color(0xFF475569),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_sheet_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close comments",
                            tint = Color(0xFF475569),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = Color(0xFFF1F5F9), thickness = 1.dp)

            // 2. Sort dropdown ("Most relevant ▾") + optional "More from creator" pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box {
                    Row(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showSortMenu = true }
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                            .testTag("comments_sort_dropdown"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (showRecentPosts) "Recent uploads (${recentPosts.size})" else sortMode.label,
                            color = Color(0xFF0F172A),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (!showRecentPosts) {
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Change comment sort order",
                                tint = Color(0xFF0F172A),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                        containerColor = Color.White
                    ) {
                        CommentSortMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = mode.label,
                                            fontWeight = if (mode == sortMode) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (mode == sortMode) Color(0xFF1877F2) else Color(0xFF0F172A),
                                            fontSize = 14.sp
                                        )
                                        Text(
                                            text = mode.description,
                                            color = Color(0xFF64748B),
                                            fontSize = 11.5.sp
                                        )
                                    }
                                },
                                leadingIcon = {
                                    if (mode == sortMode) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = Color(0xFF1877F2),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    sortMode = mode
                                    showRecentPosts = false
                                    showSortMenu = false
                                }
                            )
                        }
                    }
                }

                if (recentPosts.isNotEmpty()) {
                    TextButton(
                        onClick = { showRecentPosts = !showRecentPosts },
                        modifier = Modifier.testTag("toggle_recent_posts_button")
                    ) {
                        Text(
                            text = if (showRecentPosts) "Comments" else "More (${recentPosts.size})",
                            color = Color(0xFF1877F2),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // 3. Scrollable comments list (or Recent Posts grid)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White)
            ) {
                if (showRecentPosts) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 140.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(recentPosts, key = { it.id }) { item ->
                            RecentPostGridCard(
                                item = item,
                                onClick = {
                                    onSelectRecentPost(item)
                                    onDismiss()
                                }
                            )
                        }
                    }
                } else if (isLoadingComments) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp,
                            color = Color(0xFF1877F2)
                        )
                    }
                } else if (displayedComments.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFF0F2F5)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = Color(0xFF65676B),
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "No comments yet",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF0F172A)
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "Be the first to comment.",
                                fontSize = 13.5.sp,
                                color = Color(0xFF65676B),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(displayedComments, key = { it.id }) { comment ->
                            CommentItemRow(
                                comment = comment,
                                onLikeComment = {
                                    comments = comments.map { c ->
                                        if (c.id == comment.id) {
                                            val nextLiked = !c.isLiked
                                            val nextCount = if (nextLiked) c.likesCount + 1 else (c.likesCount - 1).coerceAtLeast(0)
                                            c.copy(isLiked = nextLiked, likesCount = nextCount)
                                        } else c
                                    }
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFFE4E6EB), thickness = 1.dp)

            // 4. Sticky bottom Facebook-style comment composer pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Box(
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0D9488)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = userInitials,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Rounded multiline pill
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFFF0F2F5))
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp, max = 104.dp)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = commentInputText,
                            onValueChange = { commentInputText = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("comment_input_field"),
                            maxLines = 4,
                            textStyle = TextStyle(
                                color = Color(0xFF050505),
                                fontSize = 15.sp,
                                lineHeight = 20.sp
                            ),
                            cursorBrush = SolidColor(Color(0xFF1877F2)),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Sentences
                            ),
                            decorationBox = { innerTextField ->
                                if (commentInputText.isEmpty()) {
                                    Text(
                                        text = "Comment as $currentUserDisplayName",
                                        color = Color(0xFF65676B),
                                        fontSize = 14.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                innerTextField()
                            }
                        )
                    }

                    // Inline Emoji drawer toggle
                    IconButton(
                        onClick = {
                            focusManager.clearFocus()
                            activeDrawerTab = if (activeDrawerTab == MediaDrawerTab.EMOJI) null else MediaDrawerTab.EMOJI
                        },
                        modifier = Modifier.testTag("comment_emoji_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SentimentSatisfied,
                            contentDescription = "Add emoji",
                            tint = if (activeDrawerTab == MediaDrawerTab.EMOJI) Color(0xFF1877F2) else Color(0xFF65676B),
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    // Inline Stickers / Reactions drawer toggle
                    IconButton(
                        onClick = {
                            focusManager.clearFocus()
                            activeDrawerTab = if (activeDrawerTab == MediaDrawerTab.STICKERS) null else MediaDrawerTab.STICKERS
                        },
                        modifier = Modifier.testTag("comment_sticker_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.GifBox,
                            contentDescription = "Add sticker or quick reply",
                            tint = if (activeDrawerTab == MediaDrawerTab.STICKERS) Color(0xFF1877F2) else Color(0xFF65676B),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                // Send arrow button
                val canSend = commentInputText.isNotBlank() && !isSubmittingComment
                IconButton(
                    onClick = { postCommentText(commentInputText) },
                    enabled = canSend,
                    modifier = Modifier.testTag("comment_action_pill")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send comment",
                        tint = if (canSend) Color(0xFF1877F2) else Color(0xFFBCC0C4),
                        modifier = Modifier.size(23.dp)
                    )
                }

                // Dedicated lower-right send affordance, matching the chat send control.
                FilledIconButton(
                    onClick = { postCommentText(commentInputText) },
                    enabled = canSend,
                    modifier = Modifier
                        .padding(start = 2.dp)
                        .size(42.dp)
                        .testTag("comment_floating_send_button"),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Color(0xFF0D9488),
                        disabledContainerColor = Color(0xFFE2E8F0)
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send comment",
                        tint = if (canSend) Color.White else Color(0xFF94A3B8),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            // 5. Inline Emoji / Sticker / Quick-reply drawer anchored cleanly beneath composer
            AnimatedVisibility(
                visible = activeDrawerTab != null,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                val tab = activeDrawerTab ?: MediaDrawerTab.EMOJI
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .background(Color(0xFFF8FAFC))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MediaDrawerTab.entries.forEach { entry ->
                            FilterChip(
                                selected = tab == entry,
                                onClick = { activeDrawerTab = entry },
                                label = {
                                    Text(
                                        entry.label,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(onClick = { activeDrawerTab = null }) {
                            Icon(
                                Icons.Default.KeyboardHide,
                                contentDescription = "Hide panel",
                                tint = Color(0xFF64748B),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    when (tab) {
                        MediaDrawerTab.EMOJI -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(8),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(QuickEmojiList) { emoji ->
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { commentInputText += emoji },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(text = emoji, fontSize = 23.sp)
                                    }
                                }
                            }
                        }
                        MediaDrawerTab.STICKERS -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(StickerList) { (label, bg) ->
                                    Box(
                                        modifier = Modifier
                                            .height(48.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(bg)
                                            .clickable { postCommentText(label) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF0F172A)
                                        )
                                    }
                                }
                            }
                        }
                        MediaDrawerTab.REACTIONS -> {
                            LazyColumn(
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(QuickReactionPhrases) { phrase ->
                                    Surface(
                                        onClick = { postCommentText(phrase) },
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color.White,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(
                                                text = phrase,
                                                fontSize = 14.sp,
                                                color = Color(0xFF0F172A),
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentItemRow(
    comment: PostComment,
    onLikeComment: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        if (!comment.userAvatar.isNullOrEmpty()) {
            AsyncImage(
                model = comment.userAvatar,
                contentDescription = comment.username,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0D9488)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = comment.username.take(1).uppercase().ifEmpty { "U" },
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Column(modifier = Modifier.weight(1f)) {
            val authorLabel = if (comment.displayName.isNotBlank() && !comment.displayName.equals("user", ignoreCase = true)) {
                comment.displayName
            } else "@${comment.username}"

            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFFF0F2F5))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = authorLabel,
                    color = Color(0xFF050505),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = comment.text,
                    color = Color(0xFF050505),
                    fontSize = 14.sp,
                    lineHeight = 19.sp
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(start = 10.dp, top = 3.dp)
            ) {
                Text(
                    text = comment.timeAgo,
                    color = Color(0xFF65676B),
                    fontSize = 11.5.sp
                )
                Text(
                    text = if (comment.isLiked) "Liked" else "Like",
                    color = if (comment.isLiked) Color(0xFF1877F2) else Color(0xFF65676B),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onLikeComment() }
                )
                if (comment.likesCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.ThumbUp,
                            contentDescription = null,
                            tint = Color(0xFF1877F2),
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "${comment.likesCount}",
                            color = Color(0xFF65676B),
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentPostGridCard(
    item: CreatorRecentPost,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(0.82f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF1E1E24))
            .clickable { onClick() }
            .testTag("recent_post_card_${item.id}")
    ) {
        AsyncImage(
            model = item.thumbnailUrl ?: item.mediaUrl,
            contentDescription = "Recent upload",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Videocam,
                contentDescription = null,
                tint = Color(0xFFE11D48),
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "VIDEO",
                color = Color.White,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium
            )
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.5f))
                .align(Alignment.Center),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Play",
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                    )
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Color(0xFFE11D48),
                    modifier = Modifier.size(11.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "${item.likesCount}",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                text = "Tap to play",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 10.sp
            )
        }
    }
}

private fun formatCompactStat(count: Int): String {
    return when {
        count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", count / 1_000.0)
        else -> count.coerceAtLeast(0).toString()
    }
}
