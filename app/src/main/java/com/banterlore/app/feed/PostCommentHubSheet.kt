package com.banterlore.app.feed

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) } // 0: Comments, 1: Recent Posts
    var comments by remember { mutableStateOf<List<PostComment>>(emptyList()) }
    var recentPosts by remember { mutableStateOf<List<CreatorRecentPost>>(emptyList()) }
    var commentInputText by remember { mutableStateOf("") }
    var isSubmittingComment by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    fun submitComment() {
        val text = commentInputText.trim()
        if (text.isEmpty() || isSubmittingComment) return
        val hasToken = !com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()
        if (!hasToken) {
            android.widget.Toast.makeText(context, "Please sign in to post a comment.", android.widget.Toast.LENGTH_SHORT).show()
            com.banterlore.app.utils.openWebRouteFallback(context, "/auth")
            return
        }
        commentInputText = ""
        focusManager.clearFocus()
        isSubmittingComment = true
        val optimisticId = "local-${System.currentTimeMillis()}"
        val optimistic = PostComment(
            id = optimisticId,
            postId = post.id,
            userId = com.banterlore.app.upload.SupabaseClient.currentUserId ?: "current_user",
            username = com.banterlore.app.upload.SupabaseClient.currentUserHandle ?: "you",
            displayName = com.banterlore.app.upload.SupabaseClient.currentUserName ?: "You",
            text = text,
            timeAgo = "just now"
        )
        comments = listOf(optimistic) + comments
        onCommentAdded()
        val isSongPost = post.postType == "song" || post.postType == "song_clip"
        coroutineScope.launch {
            val saved = repository.addComment(post.id, text, isSong = isSongPost)
            comments = comments.map { if (it.id == optimisticId) saved else it }
            isSubmittingComment = false
        }
    }

    LaunchedEffect(post.id) {
        val isSongPost = post.postType == "song" || post.postType == "song_clip"
        comments = repository.getComments(post.id, isSong = isSongPost)
        recentPosts = repository.getRecentPostsByCreator(post.userId, post.id)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = Color.White,
        dragHandle = null,
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.78f)
            .testTag("post_comment_hub_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .background(Color.White)
        ) {
            // =========================================================================
            // 1. TOP STATS HEADER STRIP
            // Left: [ ♥ 0 • 💬 0 • 🔁 0 ] | Right: [ ✕ Close Button ]
            // =========================================================================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 10.dp)
                    .testTag("persistent_top_stats_strip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left Metrics: Like • Comment • Repost
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Filled Red Heart
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onLikePost() }
                            .padding(vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Favorite,
                            contentDescription = "Likes",
                            tint = Color(0xFFE11D48),
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.likesCount}",
                            color = Color(0xFF0F172A),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Text(text = "•", color = Color(0xFFCBD5E1), fontSize = 14.sp)

                    // Cyan/Blue Speech Bubble
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { selectedTab = 0 }
                            .padding(vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "Comments",
                            tint = Color(0xFF0284C7),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${comments.size.coerceAtLeast(post.commentsCount)}",
                            color = Color(0xFF0F172A),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Text(text = "•", color = Color(0xFFCBD5E1), fontSize = 14.sp)

                    // Red/Pink Repost Double Arrow
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRepostPost() }
                            .padding(vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Repeat,
                            contentDescription = "Reposts",
                            tint = Color(0xFFE11D48),
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "${post.repostsCount}",
                            color = Color(0xFF0F172A),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Text(text = "•", color = Color(0xFFCBD5E1), fontSize = 14.sp)

                    // Views Count
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .testTag("comments_views_count")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = "Views",
                            tint = Color(0xFF64748B),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = formatCompactStat(post.viewsCount),
                            color = Color(0xFF0F172A),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Right: Circular Close Button
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFF1F5F9))
                        .clickable { onDismiss() }
                        .testTag("close_sheet_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color(0xFF475569),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // =========================================================================
            // 2. POST DESCRIPTION AT TOP
            // As shown in screenshots, post description appears directly at the top of the sheet
            // =========================================================================
            val captionText = post.caption.ifEmpty { "Check out my new video on BanterLore! 🔥" }
            Text(
                text = captionText,
                color = Color(0xFF1E293B),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Normal,
                lineHeight = 20.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
                    .testTag("modal_post_caption")
            )

            Spacer(modifier = Modifier.height(6.dp))

            // =========================================================================
            // 3. TABS: [ Comments (count) ] | [ Recent Posts ]
            // Red underline indicator on active tab
            // =========================================================================
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.White,
                contentColor = Color(0xFF0F172A),
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                        height = 2.5.dp,
                        color = Color(0xFFE11D48)
                    )
                },
                divider = {
                    HorizontalDivider(color = Color(0xFFF1F5F9), thickness = 1.dp)
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.padding(vertical = 10.dp),
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = null,
                                tint = if (selectedTab == 0) Color(0xFFE11D48) else Color(0xFF64748B),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Comments",
                                fontSize = 13.5.sp,
                                fontWeight = if (selectedTab == 0) FontWeight.Medium else FontWeight.Medium,
                                color = if (selectedTab == 0) Color(0xFF0F172A) else Color(0xFF64748B)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .background(Color(0xFFF1F5F9), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "${comments.size.coerceAtLeast(post.commentsCount)}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF64748B)
                                )
                            }
                        }
                    }
                )

                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.padding(vertical = 10.dp),
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = if (selectedTab == 1) Color(0xFFE11D48) else Color(0xFF64748B),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Recent Posts",
                                fontSize = 13.5.sp,
                                fontWeight = if (selectedTab == 1) FontWeight.Medium else FontWeight.Medium,
                                color = if (selectedTab == 1) Color(0xFF0F172A) else Color(0xFF64748B)
                            )
                        }
                    }
                )
            }

            // =========================================================================
            // 4. TAB CONTENT
            // =========================================================================
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White)
            ) {
                if (selectedTab == 0) {
                    // -------------------------------------------------------------
                    // TAB 1: COMMENTS VIEW
                    // -------------------------------------------------------------
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Sub-header: Top comments | {count} comments
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Sort,
                                    contentDescription = "Sort",
                                    tint = Color(0xFF475569),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Top comments",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF334155)
                                )
                            }
                            Text(
                                text = "${comments.size} comments",
                                fontSize = 12.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }

                        // Comment Input Capsule with Avatar & Action Pill
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // User Avatar Initials
                            val userInitials = remember {
                                val name = com.banterlore.app.upload.SupabaseClient.currentUserName
                                    ?: com.banterlore.app.upload.SupabaseClient.currentUserHandle
                                    ?: "GU"
                                if (name.length >= 2) name.take(2).uppercase() else name.uppercase()
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF0D9488)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = userInitials,
                                    color = Color.White,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            // Rounded Input Capsule
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.foundation.text.BasicTextField(
                                    value = commentInputText,
                                    onValueChange = { commentInputText = it },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("comment_input_field"),
                                    singleLine = true,
                                    textStyle = androidx.compose.ui.text.TextStyle(
                                        color = Color(0xFF0F172A),
                                        fontSize = 13.5.sp
                                    ),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(
                                        onSend = { submitComment() }
                                    ),
                                    decorationBox = { innerTextField ->
                                        if (commentInputText.isEmpty()) {
                                            Text(
                                                text = "Add a comment...",
                                                color = Color(0xFF94A3B8),
                                                fontSize = 13.5.sp
                                            )
                                        }
                                        innerTextField()
                                    }
                                )

                                Spacer(modifier = Modifier.width(8.dp))

                                val isSignedIn = !com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()
                                val actionLabel = if (commentInputText.isNotBlank() || isSignedIn) "Send" else "Sign in"
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xFFFEE2E2))
                                        .clickable {
                                            if (commentInputText.isNotBlank()) {
                                                submitComment()
                                            } else if (!isSignedIn) {
                                                try {
                                                    val authIntent = android.content.Intent(
                                                        context,
                                                        com.banterlore.app.MainActivity::class.java
                                                    ).apply {
                                                        action = android.content.Intent.ACTION_VIEW
                                                        data = android.net.Uri.parse("banterlore://open?route=/auth")
                                                        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                                                    }
                                                    context.startActivity(authIntent)
                                                } catch (_: Exception) {}
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                        .testTag("comment_action_pill"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = actionLabel,
                                        color = Color(0xFFE11D48),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Comments List or Empty State
                        if (comments.isEmpty()) {
                            // Centered Empty State
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(68.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFF1F5F9)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ChatBubbleOutline,
                                            contentDescription = null,
                                            tint = Color(0xFF94A3B8),
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))

                                    Text(
                                        text = "No comments yet",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF0F172A)
                                    )

                                    Spacer(modifier = Modifier.height(4.dp))

                                    Text(
                                        text = "Be the first to share your thoughts and start the conversation!",
                                        fontSize = 13.sp,
                                        color = Color(0xFF64748B),
                                        textAlign = TextAlign.Center,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 18.dp),
                                contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(comments, key = { it.id }) { comment ->
                                    CommentItemRow(
                                        comment = comment,
                                        onLikeComment = {
                                            val updated = comments.map { c ->
                                                if (c.id == comment.id) {
                                                    val nextLiked = !c.isLiked
                                                    val nextCount = if (nextLiked) c.likesCount + 1 else (c.likesCount - 1).coerceAtLeast(0)
                                                    c.copy(isLiked = nextLiked, likesCount = nextCount)
                                                } else c
                                            }
                                            comments = updated
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // -------------------------------------------------------------
                    // TAB 2: RECENT POSTS VIEW
                    // Exactly matching Screenshot_20261109-124008_72969f5c.jpg
                    // -------------------------------------------------------------
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                    ) {
                        // Sub-header: [Sparkles icon] Recent uploads (2) | Tap to play
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = Color(0xFFE11D48),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Recent uploads (${recentPosts.size})",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF0F172A)
                                )
                            }
                            Text(
                                text = "Tap to play",
                                fontSize = 12.sp,
                                color = Color(0xFF64748B)
                            )
                        }

                        // Adaptive Grid of Recent Videos
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 160.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(bottom = 20.dp),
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
        // Commenter Avatar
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
                    text = comment.username.take(1).uppercase(),
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Comment content
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val authorLabel = if (comment.displayName.isNotBlank() && !comment.displayName.equals("user", ignoreCase = true)) {
                    comment.displayName
                } else "@${comment.username}"

                Text(
                    text = authorLabel,
                    color = Color(0xFF0F172A),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = comment.timeAgo,
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = comment.text,
                color = Color(0xFF334155),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Comment like button
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onLikeComment() }
                .padding(4.dp)
        ) {
            Icon(
                imageVector = if (comment.isLiked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = "Like comment",
                tint = if (comment.isLiked) Color(0xFFE11D48) else Color(0xFF94A3B8),
                modifier = Modifier.size(16.dp)
            )
            if (comment.likesCount > 0) {
                Text(
                    text = "${comment.likesCount}",
                    color = Color(0xFF64748B),
                    fontSize = 10.sp
                )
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

        // Top-Left VIDEO badge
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

        // Center Play Circle Button
        Box(
            modifier = Modifier
                .size(46.dp)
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

        // Bottom Stats Overlay over dark gradient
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
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(11.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "0",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Text(
                text = "3d ago",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 10.5.sp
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
