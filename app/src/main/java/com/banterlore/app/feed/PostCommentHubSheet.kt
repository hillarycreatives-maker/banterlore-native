package com.banterlore.app.feed

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostCommentHubSheet(
    post: FeedPost,
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onLikePost: () -> Unit,
    onRepostPost: () -> Unit,
    onSelectRecentPost: (CreatorRecentPost) -> Unit,
    repository: SupabaseFeedRepository
) {
    if (!isOpen) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) } // 0: Comments, 1: Recent Posts
    var comments by remember { mutableStateOf<List<PostComment>>(emptyList()) }
    var recentPosts by remember { mutableStateOf<List<CreatorRecentPost>>(emptyList()) }
    var isAccordionExpanded by remember { mutableStateOf(false) }
    var commentInputText by remember { mutableStateOf("") }
    var isSubmittingComment by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(post.id) {
        comments = repository.getComments(post.id)
        recentPosts = repository.getRecentPostsByCreator(post.userId, post.id)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF16161D),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = Color.White.copy(alpha = 0.25f)
            )
        },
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
        ) {
            // =========================================================================
            // A. PERSISTENT TOP STATS STRIP
            // [ ♥ {likes} Likes ] | [ 💬 {comments} Comments ] | [ 🔁 {reposts} Reposts ] | [ ✕ Close ]
            // =========================================================================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .background(Color(0xFF20202B), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("persistent_top_stats_strip"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Likes button/metric
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onLikePost() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = if (post.isLiked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Likes",
                        tint = if (post.isLiked) Color(0xFFFE2C55) else Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${post.likesCount}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Likes",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp
                    )
                }

                Text(text = "•", color = Color.White.copy(alpha = 0.25f))

                // Comments metric
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { selectedTab = 0 }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = "Comments",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${comments.size.coerceAtLeast(post.commentsCount)}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Comments",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp
                    )
                }

                Text(text = "•", color = Color.White.copy(alpha = 0.25f))

                // Reposts button/metric
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onRepostPost() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Repeat,
                        contentDescription = "Reposts",
                        tint = if (post.isReposted) Color(0xFF25F4EE) else Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${post.repostsCount}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Reposts",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp
                    )
                }

                // Close button
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // =========================================================================
            // B. CAPTION ACCORDION (Top of Sheet)
            // =========================================================================
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                    .background(Color(0xFF1E1E28), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("caption_accordion")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "@${post.username}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        if (post.isVerified) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Verified",
                                tint = Color(0xFF25F4EE),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    Text(
                        text = if (isAccordionExpanded) "less ▲" else "more ▼",
                        color = Color(0xFFFE2C55),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { isAccordionExpanded = !isAccordionExpanded }
                            .padding(4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                val formattedCaption = buildAnnotatedCaption(post.caption)
                if (isAccordionExpanded) {
                    Text(
                        text = formattedCaption,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                } else {
                    Text(
                        text = formattedCaption,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // =========================================================================
            // C. THE TWO MAIN TABS
            // Tab 1: Comments ({count}), Tab 2: Recent Posts
            // =========================================================================
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color(0xFF16161D),
                contentColor = Color.White,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                        height = 2.5.dp,
                        color = Color(0xFFFE2C55)
                    )
                },
                divider = {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        Text(
                            text = "Comments (${comments.size})",
                            fontSize = 13.sp,
                            fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal,
                            color = if (selectedTab == 0) Color.White else Color.White.copy(alpha = 0.6f)
                        )
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        Text(
                            text = "Recent Posts",
                            fontSize = 13.sp,
                            fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal,
                            color = if (selectedTab == 1) Color.White else Color.White.copy(alpha = 0.6f)
                        )
                    }
                )
            }

            // Tab Content
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (selectedTab == 0) {
                    // TAB 1: Comments List
                    if (comments.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No comments yet. Be the first to banter!",
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            contentPadding = PaddingValues(top = 10.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(comments, key = { it.id }) { comment ->
                                CommentItemRow(
                                    comment = comment,
                                    onLikeComment = {
                                        comments = comments.map { c ->
                                            if (c.id == comment.id) {
                                                val nextLiked = !c.isLiked
                                                val delta = if (nextLiked) 1 else -1
                                                c.copy(isLiked = nextLiked, likesCount = (c.likesCount + delta).coerceAtLeast(0))
                                            } else c
                                        }
                                    }
                                )
                            }
                        }
                    }
                } else {
                    // TAB 2: Recent Posts (3-column media grid)
                    if (recentPosts.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No other recent posts found for this creator.",
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(recentPosts, key = { it.id }) { recentItem ->
                                RecentPostGridCard(
                                    item = recentItem,
                                    onClick = {
                                        onSelectRecentPost(recentItem)
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STICKY BOTTOM INPUT BAR (Only visible on Comments Tab)
            // [ Current User Avatar ] + [ OutlinedTextField: "Add a comment..." ] + [ Send Icon Button ]
            // =========================================================================
            if (selectedTab == 0) {
                Surface(
                    color = Color(0xFF1B1B24),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Current User Avatar
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFE2C55).copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "U",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        // Outlined Text Field
                        OutlinedTextField(
                            value = commentInputText,
                            onValueChange = { commentInputText = it },
                            placeholder = {
                                Text(
                                    text = "Add a comment...",
                                    color = Color.White.copy(alpha = 0.45f),
                                    fontSize = 13.sp
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("comment_input_field"),
                            shape = RoundedCornerShape(20.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = Color(0xFF272734),
                                unfocusedContainerColor = Color(0xFF272734),
                                focusedBorderColor = Color(0xFFFE2C55),
                                unfocusedBorderColor = Color.Transparent,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (commentInputText.isNotBlank() && !isSubmittingComment) {
                                        val text = commentInputText.trim()
                                        commentInputText = ""
                                        focusManager.clearFocus()
                                        // Optimistic submission
                                        val optimistic = PostComment(
                                            id = "local-${System.currentTimeMillis()}",
                                            postId = post.id,
                                            userId = "current_user",
                                            username = "you",
                                            displayName = "You",
                                            text = text,
                                            timeAgo = "just now"
                                        )
                                        comments = listOf(optimistic) + comments
                                    }
                                }
                            )
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        // Send Icon Button
                        IconButton(
                            onClick = {
                                if (commentInputText.isNotBlank() && !isSubmittingComment) {
                                    val text = commentInputText.trim()
                                    commentInputText = ""
                                    focusManager.clearFocus()
                                    // Optimistic add
                                    val optimistic = PostComment(
                                        id = "local-${System.currentTimeMillis()}",
                                        postId = post.id,
                                        userId = "current_user",
                                        username = "you",
                                        displayName = "You",
                                        text = text,
                                        timeAgo = "just now"
                                    )
                                    comments = listOf(optimistic) + comments
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (commentInputText.isNotBlank()) Color(0xFFFE2C55)
                                    else Color.White.copy(alpha = 0.1f)
                                )
                                .testTag("send_comment_button"),
                            enabled = commentInputText.isNotBlank()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Send,
                                contentDescription = "Send Comment",
                                tint = if (commentInputText.isNotBlank()) Color.White else Color.White.copy(alpha = 0.35f),
                                modifier = Modifier.size(18.dp)
                            )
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
                    .background(Color(0xFF333342)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = comment.username.take(1).uppercase(),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Comment content
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "@${comment.username}",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = comment.timeAgo,
                    color = Color.White.copy(alpha = 0.4f),
                    fontSize = 10.5.sp
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = comment.text,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.5.sp,
                lineHeight = 17.sp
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
                tint = if (comment.isLiked) Color(0xFFFE2C55) else Color.White.copy(alpha = 0.5f),
                modifier = Modifier.size(16.dp)
            )
            if (comment.likesCount > 0) {
                Text(
                    text = "${comment.likesCount}",
                    color = Color.White.copy(alpha = 0.6f),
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
            .aspectRatio(0.78f)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF22222E))
            .clickable { onClick() }
            .testTag("recent_post_card_${item.id}")
    ) {
        AsyncImage(
            model = item.thumbnailUrl ?: item.mediaUrl,
            contentDescription = "Recent post preview",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )

        // Top-Right media type badge
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .padding(3.dp)
        ) {
            val icon = when (item.postType.lowercase()) {
                "photo", "image" -> Icons.Default.PhotoLibrary
                "audio" -> Icons.Default.Audiotrack
                else -> Icons.Default.PlayArrow
            }
            Icon(
                imageVector = icon,
                contentDescription = item.postType,
                tint = Color.White,
                modifier = Modifier.size(12.dp)
            )
        }

        // Bottom-Left stat overlay: Heart icon + like count
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 5.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Favorite,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(11.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = "${item.likesCount}",
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun buildAnnotatedCaption(text: String): AnnotatedString {
    return buildAnnotatedString {
        val words = text.split(" ")
        for ((index, word) in words.withIndex()) {
            if (word.startsWith("#") || word.startsWith("@")) {
                pushStyle(SpanStyle(color = Color(0xFF25F4EE), fontWeight = FontWeight.Bold))
                append(word)
                pop()
            } else {
                append(word)
            }
            if (index < words.size - 1) append(" ")
        }
    }
}
