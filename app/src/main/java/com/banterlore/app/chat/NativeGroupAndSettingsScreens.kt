package com.banterlore.app.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.util.UUID

// region 1. New Group Creation Screen (matches recording 0:35)

@Composable
fun NativeNewGroupScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit,
    onGroupCreated: (GroupItem) -> Unit
) {
    BackHandler { onBack() }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var subject by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showOverview by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        contacts = repository.loadFriendsWithTimestamps()
    }

    LaunchedEffect(search) {
        val q = search.trim()
        if (q.length >= 2) {
            delay(250L)
            val remote = repository.searchUsers(q)
            contacts = (contacts + remote).distinctBy { it.userId }
        }
    }

    val filtered = remember(contacts, search) {
        val q = search.trim()
        if (q.isEmpty()) contacts
        else contacts.filter { it.displayName.contains(q, true) || it.username.contains(q, true) }
    }

    Scaffold(
        containerColor = Color.White,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            SettingsTopBar(title = if (showOverview) "Group Overview" else "New Group", onBack = {
                if (showOverview) showOverview = false else onBack()
            })
        },
        bottomBar = {
            Surface(color = Color.White, shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        enabled = !creating,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ChatPalette.Divider),
                        modifier = Modifier
                            .height(50.dp)
                            .testTag("new_group_cancel_button")
                    ) {
                        Text(
                            text = "Cancel",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChatPalette.TextSecondary
                        )
                    }
                    Button(
                        onClick = {
                            if (subject.trim().isEmpty()) {
                                scope.launch { snackbarHostState.showSnackbar("Please enter a group name") }
                                return@Button
                            }
                            if (!showOverview) {
                                showOverview = true
                            } else {
                                creating = true
                                scope.launch {
                                    val res = repository.createGroup(subject, description, isPrivate, selectedIds.toList())
                                    creating = false
                                    if (res.isSuccess) onGroupCreated(res.getOrThrow())
                                    else snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Could not create group")
                                }
                            }
                        },
                        enabled = !creating,
                        colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("new_group_submit_button")
                    ) {
                        if (creating) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                        } else {
                            Text(
                                text = if (showOverview) "Create Group" else "Next: Group Overview",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            if (!showOverview) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(ChatPalette.CrimsonSoft)
                                .border(0.6.dp, ChatPalette.Crimson.copy(0.25f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.GroupAdd, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(26.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Group Subject *", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedBoxTextField(value = subject, onValueChange = { subject = it }, placeholder = "Enter group name...")
                        }
                    }
                }
                item {
                    Text("Group Description (Optional)", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedBoxTextField(value = description, onValueChange = { description = it }, placeholder = "What is this group about?")
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Group Visibility", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
                        Surface(
                            color = if (!isPrivate) ChatPalette.Emerald else ChatPalette.SurfaceVariant,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.minimumInteractiveComponentSize().clickable { isPrivate = false }
                        ) {
                            Text("Public", color = if (!isPrivate) Color.White else ChatPalette.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = if (isPrivate) ChatPalette.Emerald else ChatPalette.SurfaceVariant,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.minimumInteractiveComponentSize().clickable { isPrivate = true }
                        ) {
                            Text("Private", color = if (isPrivate) Color.White else ChatPalette.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
                        }
                    }
                }
                item {
                    HorizontalDivider(color = ChatPalette.Divider)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Add Participants", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                        Text("${selectedIds.size} selected", fontSize = 12.sp, color = ChatPalette.Emerald, fontWeight = FontWeight.Medium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedBoxTextField(value = search, onValueChange = { search = it }, placeholder = "Search members to add...")
                }
                items(filtered, key = { it.userId }) { user ->
                    val checked = user.userId in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                selectedIds = if (checked) selectedIds - user.userId else selectedIds + user.userId
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChatUserAvatar(user.displayName, user.avatarUrl, size = 42.dp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(user.displayName, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = ChatPalette.TextPrimary)
                                if (user.isVerified) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    VerifiedBlueBadge(13.dp)
                                }
                            }
                            if (user.username.isNotBlank()) {
                                Text("@${user.username}", fontSize = 12.sp, color = ChatPalette.TextSecondary)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (checked) ChatPalette.Emerald else Color.Transparent)
                                .border(0.6.dp, if (checked) ChatPalette.Emerald else ChatPalette.GroupBorder, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (checked) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            } else {
                item {
                    Surface(
                        color = ChatPalette.SurfaceMuted,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.6.dp, ChatPalette.Emerald),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(subject.trim(), fontSize = 20.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                description.trim().ifBlank { "No description added" },
                                fontSize = 14.sp,
                                color = ChatPalette.TextSecondary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(color = ChatPalette.EmeraldSoft, shape = RoundedCornerShape(12.dp)) {
                                    Text(if (isPrivate) "Private Group" else "Public Group", color = ChatPalette.Emerald, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                }
                                Surface(color = ChatPalette.CrimsonSoft, shape = RoundedCornerShape(12.dp)) {
                                    Text("${selectedIds.size + 1} members", color = ChatPalette.Crimson, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region 2. Native Group Chat Thread Screen

@Composable
fun NativeGroupThreadScreen(
    repository: SupabaseChatRepository,
    initialGroup: GroupItem,
    onBack: () -> Unit,
    onOpenGroupSettings: (GroupItem) -> Unit,
    focusMessageId: String? = null,
    verified: Boolean = true,
    inviteCode: String? = null
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }

    // Cached history renders only for a verified group. A push/deep-link
    // entry starts unverified: showing the cache before the server confirms
    // privacy/membership could leak a private group's history.
    val initialCached = remember(initialGroup.id, verified) {
        if (verified && initialGroup.id.isNotBlank()) {
            repository.localStore.getCachedMessages("grp_${initialGroup.id}")
        } else {
            emptyList()
        }
    }
    var isVerified by remember(initialGroup.id) { mutableStateOf(verified) }
    var loadFailed by remember(initialGroup.id) { mutableStateOf(false) }
    var reloadTick by remember(initialGroup.id) { mutableIntStateOf(0) }
    var group by remember(initialGroup.id) {
        val pendingLocally = initialGroup.id in repository.localStore.getPendingJoinRequestGroupIds()
        mutableStateOf(
            if (!initialGroup.isMember && pendingLocally) initialGroup.copy(hasPendingJoinRequest = true)
            else initialGroup
        )
    }
    var messages by remember(initialGroup.id) { mutableStateOf(initialCached) }
    var isLoading by remember(initialGroup.id) { mutableStateOf(initialCached.isEmpty()) }
    var inputText by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var uploadBusy by remember { mutableStateOf(false) }
    var joiningBusy by remember { mutableStateOf(false) }
    val recorder = remember { VoiceNoteRecorder(context) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var pendingCamUri by remember { mutableStateOf<Uri?>(null) }

    val isPrivateLocked = isVerified && group.isPrivate && !group.isMember

    fun sendGroupPayload(url: String?, mediaType: String?, text: String = "") {
        val tempId = "temp-${UUID.randomUUID()}"
        val optimistic = ChatMessage(
            id = tempId,
            senderId = repository.getCurrentUserId().orEmpty(),
            senderName = repository.getMyDisplayName(),
            receiverId = group.id,
            text = text,
            createdAt = Instant.now().toString(),
            isMine = true,
            mediaUrl = url,
            mediaType = mediaType,
            deliveryState = MessageDeliveryState.SENDING
        )
        messages = SupabaseChatRepository.dedupeMessagesById(messages + optimistic)
        repository.localStore.saveCachedMessages("grp_${group.id}", messages)
        scope.launch {
            runCatching {
                if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
            }
            val res = repository.sendGroupMessage(group.id, text, url, mediaType)
            messages = SupabaseChatRepository.reconcileSentMessage(messages, tempId, res)
            repository.localStore.saveCachedMessages("grp_${group.id}", messages)
            if (res.isFailure) {
                snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Could not send message")
            }
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                uploadBusy = true
                val up = repository.uploadMediaToBucket(uri, folder = "groups/${group.id}")
                uploadBusy = false
                if (up.isSuccess) sendGroupPayload(up.getOrThrow().first, up.getOrThrow().second)
                else snackbarHostState.showSnackbar("Upload failed")
            }
        }
    }

    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCamUri
        if (ok && uri != null) {
            scope.launch {
                uploadBusy = true
                val up = repository.uploadMediaToBucket(uri, folder = "groups/${group.id}")
                uploadBusy = false
                if (up.isSuccess) sendGroupPayload(up.getOrThrow().first, up.getOrThrow().second)
            }
        }
        pendingCamUri = null
    }

    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && recorder.start() != null) {
            isRecording = true; recordSeconds = 0
        }
    }

    // Keep cached group conversations anchored to the newest message on entry.
    LaunchedEffect(initialGroup.id, initialCached.size) {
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

    DisposableEffect(Unit) {
        onDispose {
            recorder.stopAndDelete()
            VoiceNotePlayer.stop()
        }
    }

    LaunchedEffect(initialGroup.id, reloadTick) {
        launch {
            delay(1_800L)
            if (isVerified) isLoading = false
        }
        // Resolve the group first. An invite-code entry has no group id yet;
        // a push/deep-link entry must verify privacy + membership before any
        // history (cached or fresh) is shown.
        val refreshed = when {
            initialGroup.id.isNotBlank() -> repository.loadGroupById(initialGroup.id)
            !inviteCode.isNullOrBlank() -> repository.loadGroupByInviteCode(inviteCode)
            else -> null
        }
        if (refreshed != null) {
            group = refreshed
            isVerified = true
            loadFailed = false
            if (refreshed.isPrivate && !refreshed.isMember) {
                // Private + non-member: no history, and drop any stale cache.
                messages = emptyList()
                repository.localStore.clearGroupThreadCache(refreshed.id)
            }
        } else if (!isVerified) {
            loadFailed = true
            isLoading = false
        }
        if (isVerified && GroupChatUiState.canReadHistory(group.isPrivate, group.isMember)) {
            val res = repository.loadGroupMessages(group.id)
            if (res.isSuccess) {
                messages = repository.mergeMessages(res.getOrThrow(), messages)
                val focusIdx = focusMessageId?.let { fid ->
                    messages.indexOfFirst { it.id == fid }
                } ?: -1
                if (focusIdx >= 0) {
                    listState.scrollToItem(focusIdx)
                } else if (messages.isNotEmpty()) {
                    listState.scrollToItem(messages.lastIndex)
                }
            }
        }
        isLoading = false
        while (true) {
            delay(6_000L)
            if (!isVerified) continue
            val freshGroup = repository.loadGroupById(group.id)
            if (freshGroup != null) {
                group = freshGroup
                if (freshGroup.isPrivate && !freshGroup.isMember) {
                    messages = emptyList()
                    repository.localStore.clearGroupThreadCache(freshGroup.id)
                    continue
                }
            }
            if (GroupChatUiState.canReadHistory(group.isPrivate, group.isMember)) {
                val poll = repository.loadGroupMessages(group.id)
                if (poll.isSuccess) {
                    val merged = repository.mergeMessages(poll.getOrThrow(), messages)
                    if (merged.size != messages.size || merged.lastOrNull()?.id != messages.lastOrNull()?.id) {
                        messages = merged
                    }
                }
            }
        }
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
                .imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("group_thread_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = ChatPalette.TextPrimary)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenGroupSettings(group) }
                        .padding(vertical = 2.dp)
                        .testTag("group_thread_header_settings"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChatUserAvatar(group.name, group.avatarUrl, size = 40.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            group.name,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChatPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${group.memberCount} members • ${if (group.isPrivate) "Private" else "Public"}",
                            fontSize = 11.sp,
                            color = ChatPalette.TextSecondary
                        )
                    }
                }
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("group_thread_menu_button")) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Group options", tint = ChatPalette.TextPrimary)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = Color.White) {
                        DropdownMenuItem(
                            text = { Text("Group settings") },
                            onClick = { menuOpen = false; onOpenGroupSettings(group) }
                        )
                    }
                }
            }
            HorizontalDivider(color = ChatPalette.Divider)
            if (uploadBusy) LinearProgressIndicator(color = ChatPalette.Emerald, modifier = Modifier.fillMaxWidth())

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFFFAFAFA))
            ) {
                when {
                    !isVerified && loadFailed -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Couldn't load this group. Check your connection and try again.",
                                fontSize = 14.sp,
                                color = ChatPalette.TextSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    loadFailed = false
                                    isLoading = true
                                    reloadTick++
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.height(48.dp).testTag("group_thread_retry_button")
                            ) {
                                Text("Retry", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    !isVerified -> CircularProgressIndicator(
                        color = ChatPalette.Emerald,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    isPrivateLocked -> {
                        // Private group lock gate: hide history & composer until admin approves
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                color = ChatPalette.CrimsonSoft,
                                shape = CircleShape,
                                modifier = Modifier.size(72.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Lock,
                                        contentDescription = "Private group",
                                        tint = ChatPalette.Crimson,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Private Group",
                                fontSize = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ChatPalette.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (group.hasPendingJoinRequest) {
                                    "Your join request has been sent. You will see messages once an admin approves your request."
                                } else {
                                    GroupChatUiState.PRIVATE_LOCKED_MESSAGE
                                },
                                fontSize = 13.5.sp,
                                color = ChatPalette.TextSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                lineHeight = 19.sp
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            if (group.hasPendingJoinRequest) {
                                Surface(
                                    color = ChatPalette.EmeraldSoft,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(0.8.dp, ChatPalette.EmeraldBorder),
                                    modifier = Modifier.testTag("join_request_sent_badge")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Outlined.Schedule, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Join request sent",
                                            color = ChatPalette.Emerald,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            } else {
                                Button(
                                    enabled = !joiningBusy,
                                    onClick = {
                                        joiningBusy = true
                                        scope.launch {
                                            // An admin-sent invite link/code joins
                                            // directly; without one, private groups
                                            // take a join request for admin approval.
                                            val code = inviteCode?.takeIf { it.isNotBlank() }
                                            val res = if (code != null) {
                                                repository.joinGroupWithInvite(code, group.id)
                                            } else {
                                                repository.requestToJoinGroup(group.id)
                                            }
                                            joiningBusy = false
                                            if (res.isSuccess && code != null) {
                                                val fresh = repository.loadGroupById(group.id)
                                                if (fresh != null && fresh.isMember) {
                                                    group = fresh
                                                    snackbarHostState.showSnackbar("Joined ${group.name}")
                                                    reloadTick++
                                                } else {
                                                    group = group.copy(hasPendingJoinRequest = true)
                                                    snackbarHostState.showSnackbar("Request sent")
                                                }
                                            } else if (res.isSuccess) {
                                                group = group.copy(hasPendingJoinRequest = true)
                                                snackbarHostState.showSnackbar("Request sent")
                                            } else {
                                                snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Could not send join request")
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.height(48.dp).testTag("request_to_join_group_button")
                                ) {
                                    Text(
                                        text = when {
                                            joiningBusy -> "Please wait..."
                                            !inviteCode.isNullOrBlank() -> "Join Group"
                                            else -> "Request to Join"
                                        },
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.5.sp
                                    )
                                }
                            }
                        }
                    }
                    isLoading -> CircularProgressIndicator(color = ChatPalette.Emerald, modifier = Modifier.align(Alignment.Center))
                    messages.isEmpty() -> {
                        Column(modifier = Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(group.name, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(group.description, fontSize = 13.sp, color = ChatPalette.TextSecondary)
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("Start the conversation!", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Emerald)
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(SupabaseChatRepository.dedupeMessagesById(messages), key = { it.id }) { msg ->
                                // Trust the repository's isMine (it checks all
                                // of my ids, auth + legacy profile). Recomputing
                                // against a single id put my own messages on
                                // the left when sender_id used the other id.
                                RichChatBubble(
                                    message = msg,
                                    showSenderName = true,
                                    highlighted = focusMessageId != null && msg.id == focusMessageId,
                                    onLongPress = {},
                                    onImageClick = {},
                                    onReactionTap = { em ->
                                        // Public history is read-only for non-members.
                                        if (group.isMember) {
                                            scope.launch { repository.toggleReaction(msg.id, em) }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (!isVerified || isPrivateLocked) {
                // Composer intentionally hidden until verified, and for
                // private non-members. Public non-members below get
                // read-only history plus a Join button, no composer.
            } else if (!group.isMember) {
                Surface(color = Color.White, shadowElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !joiningBusy && !group.hasPendingJoinRequest,
                        onClick = {
                            joiningBusy = true
                            scope.launch {
                                val result = if (group.requireAdminApproval) {
                                    repository.requestToJoinGroup(group.id)
                                } else {
                                    repository.joinGroupDetailed(group.id)
                                }
                                joiningBusy = false
                                if (result.isSuccess && group.requireAdminApproval) {
                                    group = group.copy(hasPendingJoinRequest = true)
                                    snackbarHostState.showSnackbar("Join request sent")
                                } else if (result.isSuccess) {
                                    group = group.copy(isMember = true, memberCount = group.memberCount + 1)
                                    snackbarHostState.showSnackbar("Joined ${group.name}")
                                } else {
                                    snackbarHostState.showSnackbar(
                                        result.exceptionOrNull()?.message ?: "Could not join group"
                                    )
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(14.dp).height(48.dp).testTag("join_public_group_button")
                    ) {
                        Text(
                            when {
                                joiningBusy -> "Please wait..."
                                group.hasPendingJoinRequest -> "Request Sent"
                                group.requireAdminApproval -> "Request to Join"
                                else -> "Join Group"
                            },
                            color = Color.White,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else {
                RichChatComposer(
                    text = inputText,
                    onTextChange = { inputText = it },
                    isRecording = isRecording,
                    recordSeconds = recordSeconds,
                    onTogglePicker = { showPicker = !showPicker },
                    onToggleAttach = { mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    onSendText = {
                        val b = inputText.trim()
                        if (b.isNotEmpty()) {
                            inputText = ""
                            sendGroupPayload(null, null, b)
                        }
                    },
                    onStartRecord = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            if (recorder.start() != null) { isRecording = true; recordSeconds = 0 }
                        } else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onCancelRecord = { recorder.stopAndDelete(); isRecording = false; recordSeconds = 0 },
                    onSendRecord = {
                        val f = recorder.stopAndKeep()
                        isRecording = false; recordSeconds = 0
                        if (f != null) {
                            scope.launch {
                                uploadBusy = true
                                val up = repository.uploadVoiceNote(f)
                                f.delete()
                                uploadBusy = false
                                if (up.isSuccess) sendGroupPayload(up.getOrThrow().first, up.getOrThrow().second)
                            }
                        }
                    }
                )
                AnimatedVisibility(visible = showPicker) {
                    EmojiGifStickerDrawer(
                        localStore = repository.localStore,
                        onInsertEmoji = { inputText += it },
                        onSelectGif = { g -> showPicker = false; sendGroupPayload(g.remoteUrl, "image/gif", "") },
                        onSelectSticker = { s -> showPicker = false; sendGroupPayload(s.remoteUrl, "sticker", "") },
                        onClose = { showPicker = false }
                    )
                }
            }
        }
    }
    // Keep unused launcher reference clean for future camera button hookup
    @Suppress("UNUSED_EXPRESSION")
    camLauncher
}

// endregion

// region 3. Messaging Settings, Story Settings & Group Settings (Exact Recording Layout)

@Composable
fun NativeMessagingSettingsScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit,
    onOpenGroupSettings: () -> Unit,
    onOpenStorySettings: () -> Unit
) {
    BackHandler { onBack() }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(repository.localStore.getMessagingSettings()) }
    var blockedUsers by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var showBlocked by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        blockedUsers = repository.loadBlockedUsers()
    }

    fun update(next: MessagingSettings) {
        settings = next
        repository.localStore.saveMessagingSettings(next)
    }

    Scaffold(
        containerColor = ChatPalette.Background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { SettingsTopBar("Message Settings", onBack) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item { SettingsSectionHeader("PERMISSIONS") }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    title = "Who Can Message You",
                    selected = settings.whoCanMessage,
                    options = listOf("Followers", "Following", "Friends", "Everyone", "No one except..."),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(whoCanMessage = it)) }
                )
            }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.Call,
                    title = "Who Can Call You",
                    selected = settings.whoCanCall,
                    options = listOf("Followers", "Following", "Friends", "Everyone", "No one except..."),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(whoCanCall = it)) }
                )
            }
            item {
                SettingsActionCard(
                    icon = Icons.Outlined.Groups,
                    title = "Group Settings",
                    subtitle = "Manage group invite permissions, alerts, media auto-download, and privacy",
                    buttonLabel = "Configure",
                    onClick = onOpenGroupSettings
                )
            }
            item {
                SettingsActionCard(
                    icon = Icons.Outlined.Visibility,
                    title = "Story Settings",
                    subtitle = "Default audience (Friends), hide list, reply permissions & phone media controls",
                    buttonLabel = "Configure",
                    onClick = onOpenStorySettings
                )
            }
            item { SettingsSectionHeader("INBOX FILTERING") }
            item {
                SettingsOnOffCard(
                    icon = Icons.Outlined.GroupAdd,
                    title = "Filter Message Requests",
                    isOn = settings.filterRequests,
                    onChange = { update(settings.copy(filterRequests = it)) }
                )
            }
            item { SettingsSectionHeader("PRIVACY & ALERTS") }
            item {
                SettingsOnOffCard(
                    icon = Icons.Outlined.Visibility,
                    title = "Read Receipts",
                    isOn = settings.readReceipts,
                    onChange = { update(settings.copy(readReceipts = it)) }
                )
            }
            item {
                SettingsOnOffCard(
                    icon = Icons.Outlined.Chat,
                    title = "Typing Indicators",
                    isOn = settings.typingIndicators,
                    onChange = { update(settings.copy(typingIndicators = it)) }
                )
            }
            item {
                SettingsOnOffCard(
                    icon = Icons.Outlined.Notifications,
                    title = "In-App Alert Sounds",
                    isOn = settings.alertSounds,
                    onChange = { update(settings.copy(alertSounds = it)) }
                )
            }
            item { SettingsSectionHeader("BLOCKED USERS") }
            item {
                Surface(
                    color = Color.White,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.6.dp, ChatPalette.Divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { showBlocked = !showBlocked }) {
                            Icon(Icons.Outlined.Block, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Blocked from Messaging", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
                            Surface(color = ChatPalette.SurfaceVariant, shape = CircleShape) {
                                Text("${blockedUsers.size}", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                            }
                        }
                        if (blockedUsers.isEmpty()) {
                            Text("No users blocked from messaging", fontSize = 12.sp, color = ChatPalette.TextSecondary, modifier = Modifier.padding(top = 10.dp))
                        } else if (showBlocked) {
                            Spacer(modifier = Modifier.height(8.dp))
                            blockedUsers.forEach { bu ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    ChatUserAvatar(bu.displayName, bu.avatarUrl, size = 34.dp)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(bu.displayName, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        scope.launch {
                                            if (repository.unblockUser(bu.userId)) {
                                                blockedUsers = blockedUsers.filterNot { it.userId == bu.userId }
                                            }
                                        }
                                    }) {
                                        Text("Unblock", color = ChatPalette.Emerald, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
fun NativeStorySettingsScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    var settings by remember { mutableStateOf(repository.localStore.getStorySettings()) }
    var hideExpanded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var contacts by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }

    LaunchedEffect(Unit) {
        contacts = repository.loadFriendsWithTimestamps()
    }

    fun update(next: StorySettings) {
        settings = next
        repository.localStore.saveStorySettings(next)
    }

    val filtered = remember(contacts, search) {
        contacts.filter { search.isBlank() || it.displayName.contains(search, true) || it.username.contains(search, true) }
    }

    Scaffold(
        containerColor = ChatPalette.Background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { SettingsTopBar("Story Settings", onBack) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.Group,
                    title = "Who can view your stories",
                    selected = settings.audience,
                    options = listOf("Friends", "Followers", "Following", "Everyone", "Close Friends"),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(audience = it)) }
                )
            }
            item {
                Surface(
                    color = Color.White,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.6.dp, ChatPalette.Divider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { hideExpanded = !hideExpanded }
                        ) {
                            Icon(Icons.Outlined.VisibilityOff, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Hide story from", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = ChatPalette.TextPrimary)
                                Text(
                                    if (settings.hiddenUserIds.isEmpty()) "No one hidden" else "${settings.hiddenUserIds.size} hidden",
                                    fontSize = 12.sp,
                                    color = ChatPalette.Crimson
                                )
                            }
                            Icon(if (hideExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = ChatPalette.TextSecondary)
                        }
                        AnimatedVisibility(visible = hideExpanded) {
                            Column(modifier = Modifier.padding(top = 10.dp)) {
                                Text("These specific people will not see photos or videos you add to your story.", fontSize = 12.sp, color = ChatPalette.TextSecondary)
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedBoxTextField(value = search, onValueChange = { search = it }, placeholder = "Search people to hide from...")
                                Spacer(modifier = Modifier.height(8.dp))
                                filtered.forEach { u ->
                                    val hidden = u.userId in settings.hiddenUserIds
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            val nextSet = if (hidden) settings.hiddenUserIds - u.userId else settings.hiddenUserIds + u.userId
                                            update(settings.copy(hiddenUserIds = nextSet))
                                        }.padding(vertical = 6.dp)
                                    ) {
                                        ChatUserAvatar(u.displayName, u.avatarUrl, size = 34.dp)
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(u.displayName, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = ChatPalette.TextPrimary)
                                            if (u.username.isNotBlank()) Text("@${u.username}", fontSize = 11.sp, color = ChatPalette.TextSecondary)
                                        }
                                        Checkbox(
                                            checked = hidden,
                                            onCheckedChange = {
                                                val nextSet = if (it) settings.hiddenUserIds + u.userId else settings.hiddenUserIds - u.userId
                                                update(settings.copy(hiddenUserIds = nextSet))
                                            },
                                            colors = CheckboxDefaults.colors(checkedColor = ChatPalette.Emerald)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { SettingsSectionHeader("VIEWER INTERACTION & PRIVACY") }
            item {
                SettingsSwitchCard(Icons.Outlined.ChatBubbleOutline, "Allow message replies", settings.allowReplies) {
                    update(settings.copy(allowReplies = it))
                }
            }
            item {
                SettingsSwitchCard(Icons.Outlined.Share, "Allow link sharing", settings.allowLinkSharing) {
                    update(settings.copy(allowLinkSharing = it))
                }
            }
            item {
                SettingsSwitchCard(Icons.Outlined.Visibility, "Show view counts", settings.showViewCounts) {
                    update(settings.copy(showViewCounts = it))
                }
            }
            item { SettingsSectionHeader("ARCHIVE & DEVICE STORAGE") }
            item {
                SettingsSwitchCard(Icons.Outlined.Inventory2, "Save to archive", settings.saveToArchive) {
                    update(settings.copy(saveToArchive = it))
                }
            }
        }
    }
}

@Composable
fun NativeGroupSettingsScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(repository.localStore.getGroupSettings()) }

    // Account group settings are server-backed (local store is the offline
    // cache and the on-device push opt-in enforcement point).
    LaunchedEffect(Unit) {
        settings = repository.loadAccountGroupSettings()
    }

    fun update(next: GroupSettings) {
        settings = next
        scope.launch { repository.saveAccountGroupSettings(next) }
    }

    Scaffold(
        containerColor = ChatPalette.Background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { SettingsTopBar("Group Settings", onBack) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item { SettingsSectionHeader("MEMBERSHIP & INVITATIONS") }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.Groups,
                    title = "Who Can Add You to Groups",
                    selected = settings.whoCanAdd,
                    options = listOf("Everyone", "Friends", "Following", "Followers", "No one except..."),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(whoCanAdd = it)) }
                )
            }
            item { SettingsSectionHeader("NOTIFICATIONS & ALERTS") }
            item {
                // Group push is opt-in and OFF by default. This account-level
                // toggle AND the per-group toggle must both be on.
                SettingsSwitchCard(
                    Icons.Outlined.NotificationsActive,
                    "Group Push Notifications",
                    settings.groupPushEnabled
                ) {
                    update(settings.copy(groupPushEnabled = it))
                }
            }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.Notifications,
                    title = "Group Alert Frequency",
                    selected = settings.alertFrequency,
                    options = listOf("All", "Mentions Only", "Mute All"),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(alertFrequency = it)) }
                )
            }
            item {
                SettingsSwitchCard(Icons.Outlined.PriorityHigh, "High Priority Alerts", settings.highPriorityAlerts) {
                    update(settings.copy(highPriorityAlerts = it))
                }
            }
            item { SettingsSectionHeader("PRIVACY & MENTIONS IN GROUPS") }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.AlternateEmail,
                    title = "Who Can Tag @You in Groups",
                    selected = settings.whoCanTag,
                    options = listOf("Everyone", "Friends Only", "Group Admins Only", "Nobody"),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(whoCanTag = it)) }
                )
            }
            item {
                SettingsSwitchCard(Icons.Outlined.DoneAll, "Read Receipts in Groups", settings.readReceiptsInGroups) {
                    update(settings.copy(readReceiptsInGroups = it))
                }
            }
            item {
                SettingsSwitchCard(Icons.Outlined.Chat, "Typing Indicators", settings.typingIndicators) {
                    update(settings.copy(typingIndicators = it))
                }
            }
            item { SettingsSectionHeader("DEFAULTS FOR GROUPS YOU CREATE") }
            item {
                ExpandableRadioCard(
                    icon = Icons.Outlined.Timer,
                    title = "Default Disappearing Messages",
                    selected = settings.disappearingDefault,
                    options = listOf("Off", "24 Hours", "7 Days", "30 Days", "90 Days"),
                    accentColor = ChatPalette.Emerald,
                    onSelect = { update(settings.copy(disappearingDefault = it)) }
                )
            }
            item { SettingsSectionHeader("STORAGE & DATA USAGE") }
            item {
                SettingsSwitchCard(Icons.Outlined.CleaningServices, "Auto-Clean Cached Media", settings.autoCleanMedia) {
                    update(settings.copy(autoCleanMedia = it))
                }
            }
            item {
                SettingsSwitchCard(Icons.Outlined.DataSaverOn, "Low Data Usage Mode", settings.lowDataUsage) {
                    update(settings.copy(lowDataUsage = it))
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
fun NativeStarredMessagesScreen(
    repository: SupabaseChatRepository,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    var items by remember { mutableStateOf(repository.localStore.getStarredMessages()) }

    Scaffold(
        containerColor = ChatPalette.Background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { SettingsTopBar("Starred Messages", onBack) }
    ) { innerPadding ->
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Icon(Icons.Outlined.StarOutline, contentDescription = null, tint = ChatPalette.TextMuted, modifier = Modifier.size(48.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("No starred messages yet", fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Long-press any message in a chat and tap Star to save it here.", fontSize = 13.sp, color = ChatPalette.TextSecondary)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                items(items, key = { it.messageId }) { r ->
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.6.dp, ChatPalette.Divider),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("${r.senderName} • ${r.threadTitle}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Emerald, modifier = Modifier.weight(1f))
                                Text(SupabaseChatRepository.formatInboxDate(r.createdAt), fontSize = 11.sp, color = ChatPalette.TextSecondary)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinkifiedChatText(
                                text = r.text.ifBlank { r.mediaType ?: "Attachment" },
                                textColor = ChatPalette.TextPrimary,
                                isMine = false,
                                fontSize = 14.sp
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    repository.localStore.toggleStarredMessage(r)
                                    items = repository.localStore.getStarredMessages()
                                }) {
                                    Text("Unstar", color = ChatPalette.Crimson, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region Shared Settings Building Blocks

@Composable
private fun SettingsTopBar(title: String, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = ChatPalette.TextPrimary)
            }
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
        }
        HorizontalDivider(color = ChatPalette.Divider)
    }
}

@Composable
private fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = ChatPalette.TextSecondary,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(top = 6.dp, start = 2.dp)
    )
}

@Composable
private fun ExpandableRadioCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    selected: String,
    options: List<String>,
    accentColor: Color,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
            ) {
                Icon(icon, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
                Surface(
                    color = ChatPalette.CrimsonSoft,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.6.dp, ChatPalette.Crimson.copy(alpha = 0.25f))
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(selected, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Crimson)
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(14.dp))
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    options.forEach { opt ->
                        val active = opt == selected
                        Surface(
                            color = if (active) ChatPalette.EmeraldSoft else Color.White,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.6.dp, if (active) accentColor else ChatPalette.Divider),
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(opt); expanded = false }
                        ) {
                            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(if (active) accentColor else Color.Transparent)
                                        .border(0.6.dp, if (active) accentColor else ChatPalette.GroupBorder, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (active) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(opt, fontSize = 13.sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Medium, color = ChatPalette.TextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsActionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    buttonLabel: String,
    onClick: () -> Unit
) {
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(subtitle, fontSize = 12.sp, color = ChatPalette.TextSecondary)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                color = ChatPalette.CrimsonSoft,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(0.6.dp, ChatPalette.Crimson.copy(alpha = 0.25f))
            ) {
                Text(buttonLabel, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Crimson, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
    }
}

@Composable
private fun SettingsOnOffCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    isOn: Boolean,
    onChange: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
            ) {
                Icon(icon, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
                Surface(
                    color = ChatPalette.CrimsonSoft,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.6.dp, ChatPalette.Crimson.copy(alpha = 0.25f))
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (isOn) "On" else "Off", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Crimson)
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(14.dp))
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf(true to "On", false to "Off").forEach { (value, label) ->
                        val active = isOn == value
                        Surface(
                            color = if (active) ChatPalette.EmeraldSoft else Color.White,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.6.dp, if (active) ChatPalette.Emerald else ChatPalette.Divider),
                            modifier = Modifier.weight(1f).clickable { onChange(value); expanded = false }
                        ) {
                            Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                Text(label, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = if (active) ChatPalette.Emerald else ChatPalette.TextSecondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = ChatPalette.Crimson, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary, modifier = Modifier.weight(1f))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = ChatPalette.Emerald,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = ChatPalette.GroupBorder
                )
            )
        }
    }
}

@Composable
private fun OutlinedBoxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ChatPalette.SurfaceVariant)
            .border(0.6.dp, ChatPalette.Divider, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 14.sp),
            cursorBrush = SolidColor(ChatPalette.Emerald),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, color = ChatPalette.TextMuted, fontSize = 14.sp)
                inner()
            }
        )
    }
}

// endregion
