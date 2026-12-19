package com.banterlore.app.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.banterlore.app.utils.BanterBg
import com.banterlore.app.utils.BanterBorder
import com.banterlore.app.utils.BanterMuted
import com.banterlore.app.utils.BanterRed
import com.banterlore.app.utils.BanterSurface
import com.banterlore.app.utils.BanterSurfaceVariant
import com.banterlore.app.utils.BanterText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BlPrimary = BanterRed
private val BlAccent = BanterRed
private val BlBg: Color @Composable @ReadOnlyComposable get() = BanterBg
private val BlSurface: Color @Composable @ReadOnlyComposable get() = BanterSurface
private val BlSurfaceElevated: Color @Composable @ReadOnlyComposable get() = BanterSurfaceVariant
private val BlText: Color @Composable @ReadOnlyComposable get() = BanterText
private val BlTextMuted: Color @Composable @ReadOnlyComposable get() = BanterMuted
private val BlDivider: Color @Composable @ReadOnlyComposable get() = BanterBorder
private val BlOnlineGreen = Color(0xFF22C55E)

@Composable
fun NativeChatInboxScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit,
    onOpenThread: (ChatPartner) -> Unit,
    onOpenGroupsWeb: () -> Unit,
    onOpenLive: (String) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ChatUiState<List<ChatConversation>>>(ChatUiState.Loading) }
    var friends by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var liveFriendPrompt by remember { mutableStateOf<ChatPartner?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }

    val loadInbox: () -> Unit = {
        scope.launch {
            if (state !is ChatUiState.Success) state = ChatUiState.Loading
            launch { friends = repository.loadFriends() }
            val res = repository.loadConversations()
            state = res.fold(
                onSuccess = { ChatUiState.Success(it) },
                onFailure = { ChatUiState.Error(it.message ?: "Couldn't load messages.") }
            )
        }
    }

    LaunchedEffect(Unit) {
        loadInbox()
        repository.touchOnlinePresence()
        while (true) {
            delay(8_000L)
            launch { friends = repository.loadFriends() }
            repository.loadConversations().onSuccess { list ->
                state = ChatUiState.Success(list)
            }
        }
    }

    LaunchedEffect(searchQuery) {
        val q = searchQuery.trim()
        if (q.length >= 2) {
            isSearching = true
            delay(250L)
            searchResults = repository.searchUsers(q)
            isSearching = false
        } else {
            searchResults = emptyList()
            isSearching = false
        }
    }

    BackHandler(enabled = searchOpen) {
        searchOpen = false
        searchQuery = ""
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BlBg)
            .testTag("native_chat_inbox_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (searchOpen) {
                            searchOpen = false
                            searchQuery = ""
                        } else {
                            onBack()
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_inbox_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = BlText
                    )
                }

                Text(
                    text = "Messages",
                    color = BlText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f)
                )

                TextButton(
                    onClick = onOpenGroupsWeb,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chat_inbox_groups_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = null,
                        tint = BlAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Groups", color = BlAccent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }

                IconButton(
                    onClick = { searchOpen = !searchOpen },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_inbox_search_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search users",
                        tint = BlText
                    )
                }

                IconButton(
                    onClick = loadInbox,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_inbox_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh messages",
                        tint = BlText
                    )
                }
            }

            if (searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search people by name or @username", color = BlTextMuted, fontSize = 14.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = BlTextMuted) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search", tint = BlTextMuted)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = BlSurface,
                        unfocusedContainerColor = BlSurface,
                        focusedBorderColor = BlPrimary,
                        unfocusedBorderColor = BlDivider,
                        focusedTextColor = BlText,
                        unfocusedTextColor = BlText,
                        cursorColor = BlPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("chat_search_input")
                )
            }

            HorizontalDivider(color = BlDivider)

            if (searchOpen && searchQuery.trim().length >= 2) {
                if (isSearching) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BlPrimary)
                    }
                } else if (searchResults.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No users found matching \"$searchQuery\"", color = BlTextMuted, fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(searchResults, key = { it.userId }) { partner ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 68.dp)
                                    .clickable { onOpenThread(partner) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .testTag("chat_search_result_${partner.userId}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ChatAvatar(partner.avatarUrl, partner.displayName, partner.isOnline, 48.dp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = partner.displayName,
                                            color = BlText,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (partner.isVerified) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Icon(Icons.Default.CheckCircle, contentDescription = "Verified", tint = BlAccent, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                    if (partner.username.isNotBlank()) {
                                        Text("@${partner.username}", color = BlTextMuted, fontSize = 13.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                when (val s = state) {
                    is ChatUiState.Loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = BlPrimary)
                        }
                    }
                    is ChatUiState.Error -> {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(s.message, color = BlText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = loadInbox,
                                colors = ButtonDefaults.buttonColors(containerColor = BlPrimary),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("chat_inbox_retry_button")
                            ) {
                                Text("Try again", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    is ChatUiState.Success -> {
                        if (s.data.isEmpty() && friends.isEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = BlTextMuted, modifier = Modifier.size(48.dp))
                                Spacer(modifier = Modifier.height(12.dp))
                                Text("No messages yet", color = BlText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("Follow friends back or search someone to start chatting.", color = BlTextMuted, fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { searchOpen = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = BlPrimary),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("chat_start_new_button")
                                ) {
                                    Text("Start a chat", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize().testTag("chat_conversations_list")) {
                                if (friends.isNotEmpty()) {
                                    item(key = "friends_strip") {
                                        FriendsHorizontalStrip(
                                            friends = friends,
                                            onFriendClick = { friend ->
                                                if (friend.isLive && !friend.liveStreamId.isNullOrBlank()) {
                                                    liveFriendPrompt = friend
                                                } else {
                                                    onOpenThread(friend)
                                                }
                                            }
                                        )
                                        HorizontalDivider(color = BlDivider)
                                    }
                                }
                                if (s.data.isEmpty()) {
                                    item(key = "empty_chats_hint") {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 32.dp, vertical = 48.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = BlTextMuted, modifier = Modifier.size(40.dp))
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Text("No conversations yet", color = BlText, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text("Tap a friend above to start a chat.", color = BlTextMuted, fontSize = 13.sp)
                                        }
                                    }
                                } else {
                                    item(key = "chats_header") {
                                        Text(
                                            text = "Chats",
                                            color = BlTextMuted,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                                        )
                                    }
                                    items(s.data, key = { it.partner.userId }) { conv ->
                                        ConversationRow(
                                            conv = conv,
                                            onClick = { onOpenThread(conv.partner) }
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

    val liveTarget = liveFriendPrompt
    if (liveTarget != null) {
        AlertDialog(
            onDismissRequest = { liveFriendPrompt = null },
            containerColor = BlSurface,
            titleContentColor = BlText,
            textContentColor = BlTextMuted,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = liveTarget.displayName,
                        color = BlText,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(color = BlPrimary, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "LIVE",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            },
            text = {
                Text("Your friend is live right now. Would you like to watch their stream or send a message?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val sid = liveTarget.liveStreamId
                        liveFriendPrompt = null
                        if (!sid.isNullOrBlank()) onOpenLive(sid)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BlPrimary),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("friend_watch_live_button")
                ) {
                    Icon(Icons.Default.LiveTv, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Watch Live", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        liveFriendPrompt = null
                        onOpenThread(liveTarget)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("friend_send_message_button")
                ) {
                    Text("Message", color = BlText, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun FriendsHorizontalStrip(
    friends: List<ChatPartner>,
    onFriendClick: (ChatPartner) -> Unit
) {
    val liveCount = remember(friends) { friends.count { it.isLive } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 12.dp)
            .testTag("chat_friends_strip")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Friends (${friends.size})",
                color = BlText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            if (liveCount > 0) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(color = BlPrimary.copy(alpha = 0.14f), shape = RoundedCornerShape(999.dp)) {
                    Text(
                        text = "$liveCount Live",
                        color = BlPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(friends, key = { it.userId }) { friend ->
                val shortName = friend.displayName.trim().substringBefore(" ").ifBlank { friend.username.ifBlank { "Friend" } }
                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onFriendClick(friend) }
                        .padding(vertical = 4.dp)
                        .testTag("chat_friend_${friend.userId}"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ChatAvatar(
                        url = friend.avatarUrl,
                        name = friend.displayName,
                        isOnline = friend.isOnline,
                        size = 56.dp,
                        isLive = friend.isLive
                    )
                    Spacer(modifier = Modifier.height(5.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = shortName,
                            color = BlText,
                            fontSize = 11.5.sp,
                            fontWeight = if (friend.isLive) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (friend.isVerified) {
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = "Verified",
                                tint = BlAccent,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    Text(
                        text = when {
                            friend.isLive -> "Live now"
                            friend.isOnline -> "Active"
                            else -> "Friend"
                        },
                        color = when {
                            friend.isLive -> BlPrimary
                            friend.isOnline -> BlOnlineGreen
                            else -> BlTextMuted
                        },
                        fontSize = 10.sp,
                        fontWeight = if (friend.isLive) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(conv: ChatConversation, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("chat_conversation_${conv.partner.userId}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChatAvatar(
            url = conv.partner.avatarUrl,
            name = conv.partner.displayName,
            isOnline = conv.partner.isOnline,
            size = 52.dp,
            isLive = conv.partner.isLive
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = conv.partner.displayName,
                    color = BlText,
                    fontWeight = if (conv.unreadCount > 0) FontWeight.ExtraBold else FontWeight.SemiBold,
                    fontSize = 15.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (conv.partner.isVerified) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.Default.CheckCircle, contentDescription = "Verified", tint = BlAccent, modifier = Modifier.size(15.dp))
                }
                if (conv.partner.isLive) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(color = BlPrimary, shape = RoundedCornerShape(4.dp)) {
                        Text(
                            text = "LIVE",
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = if (conv.lastMessageFromMe) "You: ${conv.lastMessage}" else conv.lastMessage,
                color = if (conv.unreadCount > 0) BlText else BlTextMuted,
                fontWeight = if (conv.unreadCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = SupabaseChatRepository.formatRelativeTime(conv.lastMessageAt),
                color = if (conv.unreadCount > 0) BlPrimary else BlTextMuted,
                fontSize = 11.5.sp,
                fontWeight = if (conv.unreadCount > 0) FontWeight.Bold else FontWeight.Normal
            )
            if (conv.unreadCount > 0) {
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                        .clip(CircleShape)
                        .background(BlPrimary)
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (conv.unreadCount > 99) "99+" else conv.unreadCount.toString(),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NativeChatThreadScreen(
    repository: SupabaseChatRepository,
    initialPartner: ChatPartner,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var partner by remember { mutableStateOf(initialPartner) }
    var state by remember { mutableStateOf<ChatUiState<List<ChatMessage>>>(ChatUiState.Loading) }
    var draftText by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var selectedMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var fullscreenImageUrl by remember { mutableStateOf<String?>(null) }
    var isUploadingImage by remember { mutableStateOf(false) }

    val sendTextOrMedia: (String, String?, String?) -> Unit = { text, mediaUrl, mediaType ->
        val clean = text.trim()
        if (clean.isNotEmpty() || !mediaUrl.isNullOrBlank()) {
            val tempId = "temp-${System.currentTimeMillis()}"
            val myId = repository.getCurrentUserId().orEmpty()
            val optimistic = ChatMessage(
                id = tempId,
                senderId = myId,
                receiverId = partner.userId,
                text = clean,
                createdAt = java.time.Instant.now().toString(),
                isMine = true,
                isRead = false,
                mediaUrl = mediaUrl,
                mediaType = mediaType,
                replyToId = replyTarget?.id,
                deliveryState = MessageDeliveryState.SENDING
            )
            val currentList = (state as? ChatUiState.Success)?.data ?: emptyList()
            state = ChatUiState.Success(currentList + optimistic)
            val savedReplyId = replyTarget?.id
            draftText = ""
            replyTarget = null

            scope.launch {
                val idx = ((state as? ChatUiState.Success)?.data?.size ?: 1) - 1
                if (idx >= 0) listState.animateScrollToItem(idx)
                val res = repository.sendMessage(
                    partnerId = partner.userId,
                    text = clean,
                    mediaUrl = mediaUrl,
                    mediaType = mediaType,
                    replyToId = savedReplyId
                )
                val existing = (state as? ChatUiState.Success)?.data ?: emptyList()
                res.onSuccess { sent ->
                    state = ChatUiState.Success(existing.map { if (it.id == tempId) sent else it })
                }.onFailure { err ->
                    state = ChatUiState.Success(existing.map { if (it.id == tempId) it.copy(deliveryState = MessageDeliveryState.FAILED) else it })
                    Toast.makeText(context, err.message ?: "Failed to send message", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isUploadingImage = true
                val res = repository.uploadImageAttachment(uri)
                isUploadingImage = false
                res.onSuccess { (url, mime) ->
                    sendTextOrMedia(draftText, url, mime)
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "Couldn't upload image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val refreshThread: () -> Unit = {
        scope.launch {
            val res = repository.loadThread(partner.userId, partner.altId)
            res.onSuccess { list ->
                val prevFailed = (state as? ChatUiState.Success)?.data?.filter { it.deliveryState == MessageDeliveryState.FAILED }.orEmpty()
                state = ChatUiState.Success(list + prevFailed)
                if (list.any { !it.isMine && !it.isRead }) {
                    repository.markThreadRead(partner.userId, partner.altId)
                }
            }.onFailure { err ->
                if (state !is ChatUiState.Success) {
                    state = ChatUiState.Error(err.message ?: "Couldn't load chat.")
                }
            }
        }
    }

    LaunchedEffect(partner.userId) {
        partner = repository.loadPartnerProfile(partner.userId)
        refreshThread()
        repository.markThreadRead(partner.userId, partner.altId)
        while (true) {
            delay(4_000L)
            refreshThread()
        }
    }

    val loadedSize = (state as? ChatUiState.Success)?.data?.size ?: 0
    LaunchedEffect(loadedSize) {
        if (loadedSize > 0 && listState.firstVisibleItemIndex >= (loadedSize - 8).coerceAtLeast(0)) {
            listState.animateScrollToItem(loadedSize - 1)
        }
    }

    BackHandler(enabled = fullscreenImageUrl != null || selectedMessage != null) {
        when {
            fullscreenImageUrl != null -> fullscreenImageUrl = null
            selectedMessage != null -> selectedMessage = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BlBg)
            .testTag("native_chat_thread_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Thread Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BlSurface)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_thread_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BlText)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenProfile(partner.userId) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChatAvatar(partner.avatarUrl, partner.displayName, partner.isOnline, 40.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = partner.displayName,
                                color = BlText,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (partner.isVerified) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(Icons.Default.CheckCircle, contentDescription = "Verified", tint = BlAccent, modifier = Modifier.size(14.dp))
                            }
                        }
                        Text(
                            text = when {
                                partner.isOnline -> "Active now"
                                !partner.lastSeenAt.isNullOrBlank() -> "Seen ${SupabaseChatRepository.formatRelativeTime(partner.lastSeenAt)} ago"
                                partner.username.isNotBlank() -> "@${partner.username}"
                                else -> "Tap to view profile"
                            },
                            color = if (partner.isOnline) BlOnlineGreen else BlTextMuted,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            HorizontalDivider(color = BlDivider)

            // Message List
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (val s = state) {
                    is ChatUiState.Loading -> {
                        CircularProgressIndicator(color = BlPrimary, modifier = Modifier.align(Alignment.Center))
                    }
                    is ChatUiState.Error -> {
                        Column(
                            modifier = Modifier.align(Alignment.Center).padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(s.message, color = BlText, fontSize = 14.sp)
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = refreshThread,
                                colors = ButtonDefaults.buttonColors(containerColor = BlPrimary),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Retry", color = Color.White)
                            }
                        }
                    }
                    is ChatUiState.Success -> {
                        if (s.data.isEmpty()) {
                            Column(
                                modifier = Modifier.align(Alignment.Center).padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("Say hello to ${partner.displayName}", color = BlText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Messages are fast and native.", color = BlTextMuted, fontSize = 13.sp)
                            }
                        } else {
                            val messageById = remember(s.data) { s.data.associateBy { it.id } }
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize().testTag("chat_messages_list"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(s.data, key = { it.id }) { msg ->
                                    val repliedMsg = msg.replyToId?.let { messageById[it] }
                                    MessageBubble(
                                        msg = msg,
                                        repliedMsg = repliedMsg,
                                        onImageClick = { url -> fullscreenImageUrl = url },
                                        onLongPress = { selectedMessage = msg }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Reply preview banner
            replyTarget?.let { target ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BlSurfaceElevated)
                        .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.width(3.dp).height(30.dp).background(BlPrimary, RoundedCornerShape(2.dp)))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (target.isMine) "Replying to yourself" else "Replying to ${partner.displayName}",
                            color = BlAccent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = target.text.ifBlank { "Attachment" },
                            color = BlTextMuted,
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { replyTarget = null }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel reply", tint = BlTextMuted)
                    }
                }
            }

            // Composer Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BlSurface)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                IconButton(
                    onClick = {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    enabled = !isUploadingImage,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_attach_photo_button")
                ) {
                    if (isUploadingImage) {
                        CircularProgressIndicator(color = BlAccent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                    } else {
                        Icon(Icons.Default.Image, contentDescription = "Attach photo", tint = BlAccent)
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    placeholder = { Text("Message...", color = BlTextMuted, fontSize = 14.5.sp) },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = BlSurfaceElevated,
                        unfocusedContainerColor = BlSurfaceElevated,
                        focusedBorderColor = BlPrimary,
                        unfocusedBorderColor = BlDivider,
                        focusedTextColor = BlText,
                        unfocusedTextColor = BlText,
                        cursorColor = BlPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_message_input")
                )

                Spacer(modifier = Modifier.width(6.dp))

                IconButton(
                    onClick = { sendTextOrMedia(draftText, null, null) },
                    enabled = draftText.trim().isNotEmpty(),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_send_button")
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (draftText.trim().isNotEmpty()) BlPrimary else BlSurfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send message",
                            tint = if (draftText.trim().isNotEmpty()) Color.White else BlTextMuted,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }

    // Message Action Dialog
    selectedMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { selectedMessage = null },
            containerColor = BlSurface,
            title = { Text("Message options", color = BlText, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!msg.isDeleted) {
                        TextButton(
                            onClick = {
                                replyTarget = msg
                                selectedMessage = null
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Reply, contentDescription = null, tint = BlAccent)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Reply", color = BlText, modifier = Modifier.weight(1f))
                        }
                        if (msg.text.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(msg.text))
                                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                    selectedMessage = null
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = BlText)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Copy text", color = BlText, modifier = Modifier.weight(1f))
                            }
                        }
                        if (msg.isMine) {
                            TextButton(
                                onClick = {
                                    selectedMessage = null
                                    scope.launch {
                                        val ok = repository.deleteMessage(msg.id)
                                        if (ok) {
                                            val cur = (state as? ChatUiState.Success)?.data ?: emptyList()
                                            state = ChatUiState.Success(
                                                cur.map { if (it.id == msg.id) it.copy(isDeleted = true, text = "[Message deleted]", mediaUrl = null) else it }
                                            )
                                        } else {
                                            Toast.makeText(context, "Couldn't delete message", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = BlPrimary)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Delete", color = BlPrimary, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMessage = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Close", color = BlTextMuted)
                }
            }
        )
    }

    // Fullscreen image viewer
    fullscreenImageUrl?.let { imgUrl ->
        Dialog(
            onDismissRequest = { fullscreenImageUrl = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { fullscreenImageUrl = null }
            ) {
                AsyncImage(
                    model = imgUrl,
                    contentDescription = "Chat image",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().align(Alignment.Center)
                )
                IconButton(
                    onClick = { fullscreenImageUrl = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(8.dp)
                        .size(48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close image", tint = Color.White)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    msg: ChatMessage,
    repliedMsg: ChatMessage?,
    onImageClick: (String) -> Unit,
    onLongPress: () -> Unit
) {
    val alignment = if (msg.isMine) Alignment.End else Alignment.Start
    val bubbleBg = when {
        msg.isDeleted -> BlSurface
        msg.isMine -> BlPrimary
        else -> BlSurfaceElevated
    }
    val shape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (msg.isMine) 18.dp else 4.dp,
        bottomEnd = if (msg.isMine) 4.dp else 18.dp
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(bubbleBg)
                .combinedClickable(
                    onClick = {
                        if (!msg.isDeleted && msg.mediaUrl != null && (msg.mediaType == null || msg.mediaType.startsWith("image"))) {
                            onImageClick(msg.mediaUrl)
                        }
                    },
                    onLongClick = onLongPress
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            if (repliedMsg != null && !msg.isDeleted) {
                val replyBg = if (msg.isMine) Color.White.copy(alpha = 0.18f) else BlBg.copy(alpha = 0.65f)
                val replyBar = if (msg.isMine) Color.White else BlPrimary
                val replyText = if (msg.isMine) Color.White.copy(alpha = 0.92f) else BlText.copy(alpha = 0.85f)
                Row(
                    modifier = Modifier
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(replyBg)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.width(2.5.dp).height(20.dp).background(replyBar, RoundedCornerShape(2.dp)))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = repliedMsg.text.ifBlank { "Attachment" },
                        color = replyText,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!msg.isDeleted && !msg.mediaUrl.isNullOrBlank() && (msg.mediaType == null || msg.mediaType.startsWith("image"))) {
                AsyncImage(
                    model = msg.mediaUrl,
                    contentDescription = "Photo attachment",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 260.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onImageClick(msg.mediaUrl) }
                )
                if (msg.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
            }

            val bodyColor = if (msg.isMine) Color.White else BlText
            val metaColor = if (msg.isMine) Color.White.copy(alpha = 0.78f) else BlTextMuted
            if (msg.isDeleted) {
                Text(
                    text = "Message deleted",
                    color = BlTextMuted,
                    fontSize = 13.5.sp,
                    fontStyle = FontStyle.Italic
                )
            } else if (msg.text.isNotBlank()) {
                Text(
                    text = msg.text,
                    color = bodyColor,
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp
                )
            }

            Spacer(modifier = Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(
                    text = SupabaseChatRepository.formatClockTime(msg.createdAt),
                    color = metaColor,
                    fontSize = 10.5.sp
                )
                if (msg.isMine) {
                    Spacer(modifier = Modifier.width(4.dp))
                    val icon = when (msg.deliveryState) {
                        MessageDeliveryState.SENDING -> Icons.Default.Schedule
                        MessageDeliveryState.FAILED -> Icons.Default.ErrorOutline
                        MessageDeliveryState.SENT -> if (msg.isRead) Icons.Default.DoneAll else Icons.Default.Done
                    }
                    val tint = when {
                        msg.deliveryState == MessageDeliveryState.FAILED -> Color(0xFFFFD54F)
                        msg.isRead -> Color.White
                        else -> Color.White.copy(alpha = 0.72f)
                    }
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                }
            }
        }
    }
}

@Composable
private fun ChatAvatar(
    url: String?,
    name: String,
    isOnline: Boolean,
    size: androidx.compose.ui.unit.Dp,
    isLive: Boolean = false
) {
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        val innerModifier = if (isLive) {
            Modifier
                .fillMaxSize()
                .border(2.5.dp, BlPrimary, CircleShape)
                .padding(3.dp)
                .clip(CircleShape)
        } else {
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
        }

        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = innerModifier.background(BlSurfaceElevated)
            )
        } else {
            Box(
                modifier = innerModifier
                    .background(BlSurfaceElevated)
                    .then(if (isLive) Modifier else Modifier.border(1.dp, BlDivider, CircleShape)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = name.trim().firstOrNull()?.uppercase() ?: "?",
                    color = BlText,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
        }
        if (isLive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = 2.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(BlPrimary)
                    .border(1.dp, BlBg, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(
                    text = "LIVE",
                    color = Color.White,
                    fontSize = 7.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 9.sp
                )
            }
        } else if (isOnline) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(BlOnlineGreen)
                    .border(2.dp, BlBg, CircleShape)
            )
        }
    }
}
