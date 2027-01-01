package com.banterlore.app.chat

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.util.UUID

@Composable
fun NativeChatThreadScreen(
    repository: SupabaseChatRepository,
    initialPartner: ChatPartner,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenDmSettings: (ChatPartner) -> Unit,
    onOpenStarred: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }

    val initialCached = remember(initialPartner.userId) {
        repository.localStore.getCachedMessages("dm_${initialPartner.userId}")
    }
    var partner by remember(initialPartner.userId) { mutableStateOf(initialPartner) }
    var messages by remember(initialPartner.userId) { mutableStateOf(initialCached) }
    var isLoading by remember(initialPartner.userId) { mutableStateOf(initialCached.isEmpty()) }
    var inputText by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var selectedMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var forwardingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var fullscreenImageUrl by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var uploadBusy by remember { mutableStateOf(false) }

    var forwardTargets by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var forwardGroups by remember { mutableStateOf<List<GroupItem>>(emptyList()) }

    val recorder = remember { VoiceNoteRecorder(context) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val pinnedMessage = remember(messages) { messages.firstOrNull { it.isPinned } }

    fun sendMediaPayload(url: String, mediaType: String, caption: String = "", fileName: String? = null) {
        val tempId = "temp-${UUID.randomUUID()}"
        val reply = replyTarget
        replyTarget = null
        val optimistic = ChatMessage(
            id = tempId,
            senderId = repository.getCurrentUserId().orEmpty(),
            receiverId = partner.userId,
            text = caption,
            createdAt = Instant.now().toString(),
            isMine = true,
            mediaUrl = url,
            mediaType = mediaType,
            fileName = fileName,
            replyToId = reply?.id,
            replyPreview = reply?.text?.take(60),
            deliveryState = MessageDeliveryState.SENDING
        )
        messages = SupabaseChatRepository.dedupeMessagesById(messages + optimistic)
        scope.launch {
            runCatching {
                val targetIdx = (messages.size - 1).coerceAtLeast(0)
                if (messages.isNotEmpty()) listState.animateScrollToItem(targetIdx)
            }
            val res = repository.sendMessage(
                partnerId = partner.userId,
                text = caption,
                mediaUrl = url,
                mediaType = mediaType,
                fileName = fileName,
                replyToId = reply?.id
            )
            messages = SupabaseChatRepository.reconcileSentMessage(messages, tempId, res)
            if (res.isFailure) {
                snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Failed to send")
            }
        }
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                uploadBusy = true
                val up = repository.uploadMediaToBucket(uri)
                uploadBusy = false
                if (up.isSuccess) {
                    val (url, mime) = up.getOrThrow()
                    sendMediaPayload(url, mime)
                } else {
                    snackbarHostState.showSnackbar(up.exceptionOrNull()?.message ?: "Upload failed")
                }
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            scope.launch {
                uploadBusy = true
                val up = repository.uploadMediaToBucket(uri)
                uploadBusy = false
                if (up.isSuccess) {
                    val (url, mime) = up.getOrThrow()
                    sendMediaPayload(url, mime)
                } else {
                    snackbarHostState.showSnackbar("Couldn't upload camera photo")
                }
            }
        }
        pendingCameraUri = null
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            try {
                val photoFile = File.createTempFile("bl_cam_", ".jpg", context.cacheDir)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
                pendingCameraUri = uri
                takePictureLauncher.launch(uri)
            } catch (_: Exception) {
                scope.launch { snackbarHostState.showSnackbar("Camera unavailable") }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("Camera permission is needed to take photos") }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val started = recorder.start()
            if (started != null) {
                isRecording = true
                recordSeconds = 0
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("Microphone permission is needed for voice notes") }
        }
    }

    // Cached conversations are already in chronological order; open at the newest
    // message instead of leaving the user at the very top of the conversation.
    LaunchedEffect(initialPartner.userId, initialCached.size) {
        if (initialCached.isNotEmpty()) {
            delay(32L)
            runCatching { listState.scrollToItem(initialCached.lastIndex) }
        }
    }

    LaunchedEffect(isRecording) {
        while (isRecording) {
            delay(500L)
            recordSeconds = recorder.elapsedSeconds()
        }
    }

    LaunchedEffect(VoiceNotePlayer.isPlaying) {
        while (VoiceNotePlayer.isPlaying) {
            VoiceNotePlayer.updateProgress()
            delay(180L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder.stopAndDelete()
            VoiceNotePlayer.stop()
        }
    }

    LaunchedEffect(initialPartner.userId) {
        // Load partner profile concurrently so it NEVER blocks displaying messages
        launch {
            val loadedPartner = repository.loadPartnerProfile(initialPartner.userId)
            partner = loadedPartner
            if (loadedPartner.altId != null && loadedPartner.altId != initialPartner.altId) {
                val resAlt = repository.loadThread(loadedPartner.userId, loadedPartner.altId)
                if (resAlt.isSuccess) {
                    messages = repository.mergeMessages(resAlt.getOrThrow(), messages)
                    repository.markThreadRead(loadedPartner.userId, loadedPartner.altId)
                }
            }
        }
        // Soft safety timer so thread NEVER stays stuck on a spinner
        launch {
            delay(1_800L)
            isLoading = false
        }
        val res = repository.loadThread(initialPartner.userId, initialPartner.altId)
        if (res.isSuccess) {
            val merged = repository.mergeMessages(res.getOrThrow(), messages)
            messages = merged
            repository.markThreadRead(initialPartner.userId, initialPartner.altId)
            if (messages.isNotEmpty()) {
                runCatching { listState.scrollToItem(messages.lastIndex) }
            }
        }
        isLoading = false
        while (true) {
            delay(5_500L)
            val poll = repository.loadThread(partner.userId, partner.altId)
            if (poll.isSuccess) {
                val fresh = poll.getOrThrow()
                val merged = repository.mergeMessages(fresh, messages)
                val changed = merged.size != messages.size ||
                    merged.zip(messages).any { (a, b) ->
                        a.id != b.id || a.isRead != b.isRead || a.isDeleted != b.isDeleted || a.text != b.text || a.deliveryState != b.deliveryState || a.reactions != b.reactions
                    }
                if (changed) {
                    val grew = merged.size > messages.size
                    val wasAtBottom = listState.firstVisibleItemIndex >= (messages.size - 4).coerceAtLeast(0)
                    messages = merged
                    repository.markThreadRead(partner.userId, partner.altId)
                    if (grew && wasAtBottom && messages.isNotEmpty()) {
                        runCatching { listState.animateScrollToItem(messages.lastIndex) }
                    }
                }
            }
        }
    }

    val visibleMessages = remember(messages, searchQuery) {
        val unique = SupabaseChatRepository.dedupeMessagesById(messages)
        val q = searchQuery.trim()
        if (q.isEmpty()) unique
        else unique.filter { it.text.contains(q, true) }
    }

    Scaffold(
        containerColor = Color.White,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .padding(innerPadding)
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("chat_thread_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = ChatPalette.TextPrimary)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenDmSettings(partner) }
                        .padding(vertical = 2.dp)
                        .testTag("chat_thread_header_settings"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChatUserAvatar(
                        displayName = partner.displayName,
                        avatarUrl = partner.avatarUrl,
                        size = 40.dp,
                        showOnlineDot = true,
                        isOnline = partner.isOnline,
                        isLive = partner.isLive
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = partner.displayName,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = ChatPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (partner.isVerified) {
                                Spacer(modifier = Modifier.width(4.dp))
                                VerifiedBlueBadge(14.dp)
                            }
                        }
                        Text(
                            text = when {
                                partner.isLive -> "Live now"
                                partner.isOnline -> "Online"
                                !partner.lastSeenAt.isNullOrBlank() -> "Last seen ${SupabaseChatRepository.formatInboxDate(partner.lastSeenAt)}"
                                partner.username.isNotBlank() -> "@${partner.username}"
                                else -> "BanterLore"
                            },
                            fontSize = 11.sp,
                            color = if (partner.isOnline) ChatPalette.Emerald else ChatPalette.TextSecondary
                        )
                    }
                }
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }) {
                    Icon(Icons.Filled.Search, contentDescription = "Search in chat", tint = ChatPalette.TextPrimary)
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Chat options", tint = ChatPalette.TextPrimary)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = Color.White) {
                        DropdownMenuItem(text = { Text("Chat settings") }, onClick = { menuOpen = false; onOpenDmSettings(partner) })
                        DropdownMenuItem(text = { Text("View profile") }, onClick = { menuOpen = false; onOpenProfile(partner.userId) })
                        DropdownMenuItem(text = { Text("Starred messages") }, onClick = { menuOpen = false; onOpenStarred() })
                        if (pinnedMessage != null) {
                            DropdownMenuItem(
                                text = { Text("Unpin message") },
                                onClick = {
                                    menuOpen = false
                                    repository.localStore.setPinnedMessageId("dm_${partner.userId}", null)
                                    messages = messages.map { it.copy(isPinned = false) }
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Block user", color = ChatPalette.Crimson) },
                            onClick = {
                                menuOpen = false
                                scope.launch {
                                    val ok = repository.blockUser(partner.userId)
                                    snackbarHostState.showSnackbar(if (ok) "User blocked" else "Could not block user")
                                }
                            }
                        )
                    }
                }
            }
            HorizontalDivider(color = ChatPalette.Divider)

            // Search in chat strip
            AnimatedVisibility(visible = searchOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ChatPalette.SurfaceMuted)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 14.sp),
                        cursorBrush = SolidColor(ChatPalette.Emerald),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) Text("Search messages...", color = ChatPalette.TextMuted, fontSize = 14.sp)
                            inner()
                        }
                    )
                    IconButton(onClick = { searchQuery = ""; searchOpen = false }) {
                        Icon(Icons.Filled.Close, contentDescription = "Close search", tint = ChatPalette.TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // Pinned message banner
            pinnedMessage?.let { pm ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ChatPalette.EmeraldSoft)
                        .clickable {
                            val idx = visibleMessages.indexOfFirst { it.id == pm.id }
                            if (idx >= 0) scope.launch { listState.animateScrollToItem(idx) }
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.PushPin, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = pm.text.ifBlank { "Pinned media" },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = ChatPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            repository.localStore.setPinnedMessageId("dm_${partner.userId}", null)
                            messages = messages.map { it.copy(isPinned = false) }
                        }
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Unpin", tint = ChatPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Upload progress strip
            if (uploadBusy) {
                LinearProgressIndicator(
                    color = ChatPalette.Emerald,
                    trackColor = ChatPalette.EmeraldSoft,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Message list
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFFFAFAFA))
            ) {
                when {
                    isLoading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = ChatPalette.Emerald)
                        }
                    }
                    visibleMessages.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ChatUserAvatar(partner.displayName, partner.avatarUrl, size = 64.dp)
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(partner.displayName, fontWeight = FontWeight.Medium, fontSize = 16.sp, color = ChatPalette.TextPrimary)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Say hello — send a message, GIF, sticker, or voice note.", fontSize = 13.sp, color = ChatPalette.TextSecondary)
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(visibleMessages, key = { it.id }) { msg ->
                                RichChatBubble(
                                    message = msg,
                                    showSenderName = false,
                                    onLongPress = { selectedMessage = msg },
                                    onImageClick = { url -> fullscreenImageUrl = url },
                                    onReactionTap = { emoji ->
                                        scope.launch {
                                            val added = repository.toggleReaction(msg.id, emoji)
                                            messages = messages.map { m ->
                                                if (m.id != msg.id) m else {
                                                    val cur = m.reactions.toMutableList()
                                                    val idx = cur.indexOfFirst { it.emoji == emoji }
                                                    if (added) {
                                                        if (idx >= 0) cur[idx] = cur[idx].copy(reactedByMe = true)
                                                        else cur.add(MessageReaction(emoji, 1, true))
                                                    } else if (idx >= 0) cur.removeAt(idx)
                                                    m.copy(reactions = cur)
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Reply preview bar
            replyTarget?.let { rep ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ChatPalette.EmeraldSoft)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.width(3.dp).height(30.dp).background(ChatPalette.Emerald, CircleShape))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (rep.isMine) "Replying to yourself" else "Replying to ${partner.displayName}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChatPalette.Emerald
                        )
                        Text(
                            text = rep.text.ifBlank { "Media attachment" },
                            fontSize = 12.sp,
                            color = ChatPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { replyTarget = null }) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel reply", tint = ChatPalette.TextSecondary, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // Attachment quick menu
            AnimatedVisibility(visible = showAttachMenu) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White)
                        .border(0.6.dp, ChatPalette.Divider)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    AttachOption(Icons.Outlined.PhotoLibrary, "Gallery", ChatPalette.Emerald) {
                        showAttachMenu = false
                        mediaPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                    AttachOption(Icons.Outlined.PhotoCamera, "Camera", ChatPalette.Crimson) {
                        showAttachMenu = false
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            try {
                                val photoFile = File.createTempFile("bl_cam_", ".jpg", context.cacheDir)
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
                                pendingCameraUri = uri
                                takePictureLauncher.launch(uri)
                            } catch (_: Exception) {
                                scope.launch { snackbarHostState.showSnackbar("Camera unavailable") }
                            }
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }
                    AttachOption(Icons.Outlined.GifBox, "GIFs", Color(0xFF2563EB)) {
                        showAttachMenu = false
                        showPicker = true
                    }
                }
            }

            // Composer bar
            RichChatComposer(
                text = inputText,
                onTextChange = { inputText = it },
                isRecording = isRecording,
                recordSeconds = recordSeconds,
                onTogglePicker = { showAttachMenu = false; showPicker = !showPicker },
                onToggleAttach = { showPicker = false; showAttachMenu = !showAttachMenu },
                onSendText = {
                    val body = inputText.trim()
                    if (body.isNotEmpty()) {
                        inputText = ""
                        val tempId = "temp-${UUID.randomUUID()}"
                        val rep = replyTarget
                        replyTarget = null
                        messages = SupabaseChatRepository.dedupeMessagesById(
                            messages + ChatMessage(
                                id = tempId,
                                senderId = repository.getCurrentUserId().orEmpty(),
                                receiverId = partner.userId,
                                text = body,
                                createdAt = Instant.now().toString(),
                                isMine = true,
                                replyToId = rep?.id,
                                replyPreview = rep?.text?.take(60),
                                deliveryState = MessageDeliveryState.SENDING
                            )
                        )
                        scope.launch {
                            runCatching {
                                if (messages.isNotEmpty()) listState.animateScrollToItem((messages.size - 1).coerceAtLeast(0))
                            }
                            val res = repository.sendMessage(
                                partnerId = partner.userId,
                                text = body,
                                replyToId = rep?.id
                            )
                            messages = SupabaseChatRepository.reconcileSentMessage(messages, tempId, res)
                            if (res.isFailure) {
                                snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Couldn't send message")
                            }
                        }
                    }
                },
                onStartRecord = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        if (recorder.start() != null) {
                            isRecording = true
                            recordSeconds = 0
                        }
                    } else {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onCancelRecord = {
                    recorder.stopAndDelete()
                    isRecording = false
                    recordSeconds = 0
                },
                onSendRecord = {
                    val f = recorder.stopAndKeep()
                    isRecording = false
                    recordSeconds = 0
                    if (f != null) {
                        scope.launch {
                            uploadBusy = true
                            val up = repository.uploadVoiceNote(f)
                            f.delete()
                            uploadBusy = false
                            if (up.isSuccess) {
                                val (url, mime) = up.getOrThrow()
                                sendMediaPayload(url, mime, fileName = "voice_note.m4a")
                            } else {
                                snackbarHostState.showSnackbar("Couldn't send voice note")
                            }
                        }
                    }
                }
            )

            // Emoji / GIF / Sticker drawer
            AnimatedVisibility(visible = showPicker) {
                EmojiGifStickerDrawer(
                    localStore = repository.localStore,
                    onInsertEmoji = { em -> inputText += em },
                    onSelectGif = { gif ->
                        showPicker = false
                        sendMediaPayload(gif.remoteUrl, "image/gif", fileName = gif.name)
                    },
                    onSelectSticker = { st ->
                        showPicker = false
                        sendMediaPayload(st.remoteUrl, "sticker", fileName = st.name)
                    },
                    onClose = { showPicker = false }
                )
            }
        }
    }

    // Long-press contextual action dialog (reactions + Reply, Copy, Forward, Pin, Star, Delete)
    selectedMessage?.let { msg ->
        MessageActionDialog(
            message = msg,
            onDismiss = { selectedMessage = null },
            onReact = { emoji ->
                selectedMessage = null
                scope.launch {
                    val added = repository.toggleReaction(msg.id, emoji)
                    messages = messages.map { m ->
                        if (m.id != msg.id) m else {
                            val cur = m.reactions.toMutableList()
                            val idx = cur.indexOfFirst { it.emoji == emoji }
                            if (added) {
                                if (idx >= 0) cur[idx] = cur[idx].copy(reactedByMe = true)
                                else cur.add(MessageReaction(emoji, 1, true))
                            } else if (idx >= 0) cur.removeAt(idx)
                            m.copy(reactions = cur)
                        }
                    }
                }
            },
            onReply = { replyTarget = msg; selectedMessage = null },
            onCopy = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Message", msg.text))
                selectedMessage = null
                scope.launch { snackbarHostState.showSnackbar("Copied") }
            },
            onForward = {
                selectedMessage = null
                forwardingMessage = msg
                scope.launch {
                    val snap = repository.loadInboxSnapshot().getOrNull()
                    if (snap != null) {
                        forwardTargets = (snap.rows.map { it.partner } + snap.friends).distinctBy { it.userId }
                        forwardGroups = snap.groups
                    }
                }
            },
            onTogglePin = {
                val newPin = if (msg.isPinned) null else msg.id
                repository.localStore.setPinnedMessageId("dm_${partner.userId}", newPin)
                messages = messages.map { it.copy(isPinned = it.id == newPin) }
                selectedMessage = null
            },
            onToggleStar = {
                val rec = StarredMessageRecord(
                    messageId = msg.id,
                    threadId = partner.userId,
                    threadTitle = partner.displayName,
                    isGroup = false,
                    senderName = if (msg.isMine) "You" else partner.displayName,
                    text = msg.text,
                    mediaUrl = msg.mediaUrl,
                    mediaType = msg.mediaType,
                    createdAt = msg.createdAt
                )
                val nowStarred = repository.localStore.toggleStarredMessage(rec)
                messages = messages.map { if (it.id == msg.id) it.copy(isStarred = nowStarred) else it }
                selectedMessage = null
                scope.launch { snackbarHostState.showSnackbar(if (nowStarred) "Starred" else "Removed star") }
            },
            onDelete = {
                selectedMessage = null
                scope.launch {
                    val ok = repository.deleteMessage(msg.id)
                    if (ok) {
                        messages = messages.map {
                            if (it.id == msg.id) it.copy(text = "[Message deleted]", isDeleted = true, mediaUrl = null, mediaType = null) else it
                        }
                    } else snackbarHostState.showSnackbar("Could not delete message")
                }
            }
        )
    }

    forwardingMessage?.let { fm ->
        ForwardMessageSheet(
            targets = forwardTargets,
            groups = forwardGroups,
            onForwardToUser = { target ->
                forwardingMessage = null
                scope.launch {
                    val res = repository.sendMessage(target.userId, fm.text, fm.mediaUrl, fm.mediaType, fm.fileName)
                    snackbarHostState.showSnackbar(if (res.isSuccess) "Forwarded to ${target.displayName}" else "Forward failed")
                }
            },
            onForwardToGroup = { grp ->
                forwardingMessage = null
                scope.launch {
                    val res = repository.sendGroupMessage(grp.id, fm.text, fm.mediaUrl, fm.mediaType)
                    snackbarHostState.showSnackbar(if (res.isSuccess) "Forwarded to ${grp.name}" else "Forward failed")
                }
            },
            onDismiss = { forwardingMessage = null }
        )
    }

    fullscreenImageUrl?.let { url ->
        Dialog(onDismissRequest = { fullscreenImageUrl = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { fullscreenImageUrl = null }) {
                AsyncImage(model = url, contentDescription = "Full image", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                IconButton(onClick = { fullscreenImageUrl = null }, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun AttachOption(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
    }
}

@Composable
fun RichChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    isRecording: Boolean,
    recordSeconds: Int,
    onTogglePicker: () -> Unit,
    onToggleAttach: () -> Unit,
    onSendText: () -> Unit,
    onStartRecord: () -> Unit,
    onCancelRecord: () -> Unit,
    onSendRecord: () -> Unit
) {
    Surface(
        color = Color.White,
        shadowElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(width = 0.6.dp, color = ChatPalette.Divider.copy(alpha = 0.6f))
    ) {
        if (isRecording) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onCancelRecord) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Cancel recording", tint = ChatPalette.Crimson)
                }
                Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(ChatPalette.Crimson))
                Spacer(modifier = Modifier.width(8.dp))
                val mm = (recordSeconds / 60).toString().padStart(2, '0')
                val ss = (recordSeconds % 60).toString().padStart(2, '0')
                Text("Recording  $mm:$ss", fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
                FilledIconButton(
                    onClick = onSendRecord,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = ChatPalette.Emerald)
                ) {
                    Icon(Icons.Filled.Send, contentDescription = "Send voice note", tint = Color.White)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                IconButton(onClick = onTogglePicker, modifier = Modifier.testTag("chat_emoji_gif_button")) {
                    Icon(Icons.Outlined.EmojiEmotions, contentDescription = "Emoji, GIF, Sticker", tint = ChatPalette.TextSecondary)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp, max = 120.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(ChatPalette.SurfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = onTextChange,
                        textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(ChatPalette.Emerald),
                        maxLines = 5,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_composer_input"),
                        decorationBox = { inner ->
                            if (text.isEmpty()) Text("Message...", color = ChatPalette.TextMuted, fontSize = 15.sp)
                            inner()
                        }
                    )
                }
                IconButton(onClick = onToggleAttach, modifier = Modifier.testTag("chat_attach_button")) {
                    Icon(Icons.Filled.AddCircleOutline, contentDescription = "Attach media", tint = ChatPalette.TextSecondary)
                }
                if (text.isNotBlank()) {
                    FilledIconButton(
                        onClick = onSendText,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = ChatPalette.Emerald),
                        modifier = Modifier.testTag("chat_send_button")
                    ) {
                        Icon(Icons.Filled.Send, contentDescription = "Send message", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                } else {
                    FilledIconButton(
                        onClick = onStartRecord,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = ChatPalette.Emerald),
                        modifier = Modifier.testTag("chat_mic_button")
                    ) {
                        Icon(Icons.Filled.Mic, contentDescription = "Record voice note", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RichChatBubble(
    message: ChatMessage,
    showSenderName: Boolean,
    onLongPress: () -> Unit,
    onImageClick: (String) -> Unit,
    onReactionTap: (String) -> Unit,
    highlighted: Boolean = false
) {
    val isMine = message.isMine
    val isSticker = message.mediaType == "sticker"
    val isGif = message.mediaType == "image/gif" || message.mediaType == "gif"
    val isAudio = message.mediaType?.startsWith("audio") == true
    val isVideo = message.mediaType?.startsWith("video") == true
    val isImage = message.mediaType?.startsWith("image") == true && !isGif

    // My messages align right; other people's align left with their
    // avatar and name (group threads).
    val showIdentity = GroupChatUiState.showSenderIdentity(isMine, showSenderName)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (GroupChatUiState.alignRight(isMine)) {
            Arrangement.End
        } else {
            Arrangement.Start
        },
        verticalAlignment = Alignment.Bottom
    ) {
        if (showIdentity) {
            ChatUserAvatar(
                displayName = message.senderName.ifBlank { "Member" },
                avatarUrl = message.senderAvatarUrl,
                size = 28.dp
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Column(
            horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
        ) {
        if (showIdentity && message.senderName.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp)
            ) {
                Text(
                    text = message.senderName,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = ChatPalette.Emerald
                )
                if (message.isVerified) {
                    Spacer(modifier = Modifier.width(4.dp))
                    VerifiedBlueBadge(size = 12.dp)
                }
            }
        }
        val bubbleShape = RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 16.dp,
            bottomStart = if (isMine) 16.dp else 4.dp,
            bottomEnd = if (isMine) 4.dp else 16.dp
        )
        Box(
            modifier = Modifier
                .widthIn(max = 285.dp)
                .clip(bubbleShape)
                .background(
                    when {
                        isSticker -> Color.Transparent
                        isMine -> ChatPalette.BubbleMine
                        else -> ChatPalette.BubbleOther
                    }
                )
                .then(
                    when {
                        highlighted -> Modifier.border(1.5.dp, ChatPalette.Emerald, bubbleShape)
                        !isMine && !isSticker -> Modifier.border(0.6.dp, ChatPalette.Divider, bubbleShape)
                        else -> Modifier
                    }
                )
                .combinedClickable(
                    onClick = {
                        if (isImage && !message.mediaUrl.isNullOrBlank()) onImageClick(message.mediaUrl)
                    },
                    onLongClick = onLongPress
                )
                .padding(horizontal = if (isSticker) 2.dp else 11.dp, vertical = if (isSticker) 2.dp else 8.dp)
        ) {
            Column {
                if (!message.replyPreview.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isMine) Color.White.copy(0.18f) else Color.White)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.width(3.dp).height(20.dp).background(if (isMine) Color.White else ChatPalette.Emerald, CircleShape))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = message.replyPreview,
                            fontSize = 11.sp,
                            color = if (isMine) Color.White.copy(0.9f) else ChatPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                when {
                    message.isDeleted -> {
                        Text(
                            text = "Message deleted",
                            fontSize = 13.sp,
                            fontStyle = FontStyle.Italic,
                            color = if (isMine) Color.White.copy(0.8f) else ChatPalette.TextMuted
                        )
                    }
                    isSticker && !message.mediaUrl.isNullOrBlank() -> {
                        AnimatedMediaUrlImage(
                            url = message.mediaUrl,
                            contentDescription = message.fileName ?: "Sticker",
                            modifier = Modifier.size(110.dp)
                        )
                    }
                    isGif && !message.mediaUrl.isNullOrBlank() -> {
                        AnimatedMediaUrlImage(
                            url = message.mediaUrl,
                            contentDescription = message.fileName ?: "GIF",
                            modifier = Modifier
                                .width(200.dp)
                                .height(150.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    }
                    isAudio && !message.mediaUrl.isNullOrBlank() -> {
                        val playingThis = VoiceNotePlayer.activeUrl == message.mediaUrl && VoiceNotePlayer.isPlaying
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .widthIn(min = 175.dp)
                                .clickable { VoiceNotePlayer.toggle(message.mediaUrl) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (isMine) Color.White else ChatPalette.Emerald),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (playingThis) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = "Play voice note",
                                    tint = if (isMine) ChatPalette.Emerald else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            LinearProgressIndicator(
                                progress = { if (VoiceNotePlayer.activeUrl == message.mediaUrl) VoiceNotePlayer.progress else 0f },
                                color = if (isMine) Color.White else ChatPalette.Emerald,
                                trackColor = if (isMine) Color.White.copy(0.35f) else ChatPalette.Divider,
                                modifier = Modifier.weight(1f).height(4.dp).clip(CircleShape)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Voice",
                                fontSize = 11.sp,
                                color = if (isMine) Color.White.copy(0.9f) else ChatPalette.TextSecondary
                            )
                        }
                    }
                    (isImage || isVideo) && !message.mediaUrl.isNullOrBlank() -> {
                        Box(
                            modifier = Modifier
                                .width(220.dp)
                                .height(180.dp)
                                .clip(RoundedCornerShape(12.dp))
                        ) {
                            AsyncImage(
                                model = message.mediaUrl,
                                contentDescription = "Attachment",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (isVideo) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(0.6f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = "Video", tint = Color.White)
                                }
                            }
                        }
                    }
                }

                if (!message.isDeleted && message.text.isNotBlank()) {
                    if (isImage || isGif || isVideo || isAudio) Spacer(modifier = Modifier.height(6.dp))
                    LinkifiedChatText(
                        text = message.text,
                        textColor = if (isMine) Color.White else ChatPalette.TextPrimary,
                        isMine = isMine,
                        fontSize = 14.sp
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    if (message.isPinned) {
                        Icon(
                            Icons.Filled.PushPin,
                            contentDescription = "Pinned",
                            tint = if (isMine && !isSticker) Color.White.copy(0.8f) else ChatPalette.Emerald,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                    }
                    if (message.isStarred) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = "Starred",
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                    }
                    Text(
                        text = SupabaseChatRepository.formatClockTime(message.createdAt),
                        fontSize = 10.sp,
                        color = if (isMine && !isSticker) Color.White.copy(0.8f) else ChatPalette.TextSecondary
                    )
                    if (isMine && !message.isDeleted) {
                        Spacer(modifier = Modifier.width(4.dp))
                        when (message.deliveryState) {
                            MessageDeliveryState.SENDING -> Icon(Icons.Filled.Schedule, contentDescription = "Sending", tint = Color.White.copy(0.7f), modifier = Modifier.size(12.dp))
                            MessageDeliveryState.FAILED -> Icon(Icons.Filled.ErrorOutline, contentDescription = "Failed", tint = ChatPalette.CrimsonSoft, modifier = Modifier.size(12.dp))
                            MessageDeliveryState.SENT -> Icon(
                                if (message.isRead) Icons.Filled.DoneAll else Icons.Filled.Done,
                                contentDescription = if (message.isRead) "Read" else "Sent",
                                tint = if (message.isRead) Color(0xFFA7F3D0) else Color.White.copy(0.75f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
        // Reaction pills under bubble
        if (message.reactions.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
            ) {
                message.reactions.forEach { rx ->
                    Surface(
                        color = if (rx.reactedByMe) ChatPalette.EmeraldSoft else Color.White,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.6.dp, if (rx.reactedByMe) ChatPalette.Emerald else ChatPalette.Divider),
                        modifier = Modifier.clickable { onReactionTap(rx.emoji) }
                    ) {
                        Text(
                            text = if (rx.count > 1) "${rx.emoji} ${rx.count}" else rx.emoji,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun MessageActionDialog(
    message: ChatMessage,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleStar: () -> Unit,
    onDelete: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(0.6.dp, ChatPalette.Divider),
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    ChatMediaCatalog.quickReactions.forEach { em ->
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(ChatPalette.SurfaceVariant)
                                .clickable { onReact(em) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(em, fontSize = 20.sp)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = ChatPalette.Divider)
                Spacer(modifier = Modifier.height(4.dp))
                if (!message.isDeleted) {
                    ActionDialogRow(Icons.Outlined.Reply, "Reply", onReply)
                    if (message.text.isNotBlank()) ActionDialogRow(Icons.Outlined.ContentCopy, "Copy", onCopy)
                    ActionDialogRow(Icons.Outlined.Forward, "Forward", onForward)
                    ActionDialogRow(Icons.Outlined.PushPin, if (message.isPinned) "Unpin" else "Pin", onTogglePin)
                    ActionDialogRow(Icons.Outlined.StarOutline, if (message.isStarred) "Unstar" else "Star", onToggleStar)
                    if (message.isMine) ActionDialogRow(Icons.Outlined.DeleteOutline, "Delete", onDelete, ChatPalette.Crimson)
                }
            }
        }
    }
}

@Composable
private fun ActionDialogRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = ChatPalette.TextPrimary
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}
