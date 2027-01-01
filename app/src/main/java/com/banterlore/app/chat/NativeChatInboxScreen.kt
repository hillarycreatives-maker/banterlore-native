package com.banterlore.app.chat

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeChatInboxScreen(
    repository: SupabaseChatRepository,
    activeTab: ChatInboxTab = ChatInboxTab.CHATS,
    onTabChange: (ChatInboxTab) -> Unit = {},
    groupSubTab: GroupSubTab = GroupSubTab.PUBLIC,
    onGroupSubTabChange: (GroupSubTab) -> Unit = {},
    onBack: () -> Unit,
    onOpenDmThread: (ChatPartner) -> Unit,
    onOpenGroupThread: (GroupItem) -> Unit,
    onOpenNewGroup: () -> Unit,
    onOpenMessagingSettings: () -> Unit,
    onOpenStorySettings: () -> Unit,
    onOpenGroupSettings: () -> Unit,
    onOpenStarredMessages: () -> Unit,
    onOpenLinkedDevices: () -> Unit,
    onOpenProfile: (String?) -> Unit,
    onOpenLive: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var overflowExpanded by remember { mutableStateOf(false) }

    val cachedSnapshot = remember { repository.localStore.getCachedInboxSnapshot() }
    var snapshot by remember { mutableStateOf(cachedSnapshot ?: InboxSnapshot()) }
    var isLoading by remember { mutableStateOf(cachedSnapshot == null && !repository.localStore.hasLoadedInboxOnce()) }
    var isRefreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var searchPeopleResults by remember { mutableStateOf<List<ChatPartner>>(emptyList()) }
    var activeStoryRing by remember { mutableStateOf<StoryRingGroup?>(null) }
    var pinnedChatIds by remember { mutableStateOf(repository.localStore.getPinnedChatIds()) }
    var mutedChatIds by remember { mutableStateOf(repository.localStore.getMutedChatIds()) }
    val snackbarHostState = remember { SnackbarHostState() }

    androidx.activity.compose.BackHandler {
        when {
            activeStoryRing != null -> activeStoryRing = null
            overflowExpanded -> overflowExpanded = false
            else -> onBack()
        }
    }

    val statusPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = repository.publishStory(uri, "")
                if (res.isSuccess) {
                    snackbarHostState.showSnackbar("Status shared")
                    val fresh = repository.loadInboxSnapshot()
                    if (fresh.isSuccess) snapshot = fresh.getOrThrow()
                } else {
                    snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Couldn't post status")
                }
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current

    fun broadcastUnreadChatsBadge(snap: InboxSnapshot) {
        try {
            val unreadTotal = snap.rows.sumOf { row ->
                (row as? InboxRow.ConversationItem)?.conversation?.unreadCount ?: 0
            }.coerceAtLeast(0)
            val activeUid = repository.getCurrentUserId().orEmpty()
            context.getSharedPreferences("banterlore_native_chats_v2", android.content.Context.MODE_PRIVATE)
                .edit()
                .putInt("last_chats_unread_count_$activeUid", unreadTotal)
                .apply()
            context.sendBroadcast(
                android.content.Intent("com.banterlore.app.CHATS_BADGE_UPDATED")
                    .setPackage(context.packageName)
                    .putExtra("count", unreadTotal)
                    .putExtra("user_id", activeUid)
            )
        } catch (_: Exception) {}
    }

    fun reload(showPullPill: Boolean = false) {
        scope.launch {
            if (showPullPill) {
                isRefreshing = true
            } else if (snapshot.rows.isEmpty() && snapshot.groups.isEmpty() && !repository.localStore.hasLoadedInboxOnce()) {
                isLoading = true
            }
            errorMsg = null
            val res = repository.loadInboxSnapshot()
            if (res.isSuccess) {
                snapshot = res.getOrThrow()
                pinnedChatIds = repository.localStore.getPinnedChatIds()
                mutedChatIds = repository.localStore.getMutedChatIds()
                broadcastUnreadChatsBadge(snapshot)
            } else if (snapshot.rows.isEmpty() && snapshot.groups.isEmpty()) {
                errorMsg = res.exceptionOrNull()?.message ?: "Couldn't load messages"
            }
            isLoading = false
            isRefreshing = false
        }
    }

    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                repository.localStore.getCachedInboxSnapshot()?.let { cached ->
                    snapshot = cached
                    pinnedChatIds = repository.localStore.getPinnedChatIds()
                    mutedChatIds = repository.localStore.getMutedChatIds()
                }
                reload(showPullPill = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(Unit) {
        repository.touchOnlinePresence()
        reload(showPullPill = false)
        while (true) {
            delay(18_000L)
            val res = repository.loadInboxSnapshot()
            if (res.isSuccess) {
                snapshot = res.getOrThrow()
                pinnedChatIds = repository.localStore.getPinnedChatIds()
                mutedChatIds = repository.localStore.getMutedChatIds()
                broadcastUnreadChatsBadge(snapshot)
            }
        }
    }

    LaunchedEffect(searchQuery) {
        val q = searchQuery.trim()
        if (q.length >= 2) {
            delay(280L)
            searchPeopleResults = repository.searchUsers(q)
        } else {
            searchPeopleResults = emptyList()
        }
    }

    val filteredRows = remember(snapshot.rows, searchQuery, pinnedChatIds) {
        val q = searchQuery.trim()
        val base = snapshot.rows.filter { row ->
            if (q.isEmpty()) true
            else {
                row.partner.displayName.contains(q, true) ||
                    row.partner.username.contains(q, true) ||
                    (row is InboxRow.ConversationItem && row.conversation.lastMessage.contains(q, true))
            }
        }
        ChatLocalStore.sortInboxRows(base, pinnedChatIds)
    }

    val myGroupsCount = remember(snapshot.groups) { snapshot.groups.count { it.isMember } }
    // Exact invite link/code search: the only way a non-member can find a
    // private group. Ordinary text search never matches private groups.
    var inviteMatch by remember { mutableStateOf<GroupItem?>(null) }
    LaunchedEffect(searchQuery, activeTab) {
        inviteMatch = null
        if (activeTab != ChatInboxTab.GROUPS) return@LaunchedEffect
        val code = GroupChatUiState.extractInviteCode(searchQuery) ?: return@LaunchedEffect
        delay(280L)
        inviteMatch = repository.loadGroupByInviteCode(code)
    }
    val filteredGroups = remember(snapshot.groups, groupSubTab, searchQuery) {
        val q = searchQuery.trim()
        snapshot.groups.filter { g ->
            // Private groups never list for non-members (discover, Private
            // Groups page, or text search).
            GroupChatUiState.isVisibleInList(g.isPrivate, g.isMember) &&
                GroupChatUiState.matchesSubTab(groupSubTab, g.isPrivate, g.isMember) &&
                (q.isEmpty() || g.name.contains(q, true) || g.description.contains(q, true))
        }
    }

    Scaffold(
        containerColor = ChatPalette.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ChatPalette.Background)
                .padding(innerPadding)
        ) {
            // 1. Original header: ←  [ 🔍 Search chats, groups, or messages... ]  ⋮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("chat_inbox_back_button")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = ChatPalette.TextPrimary
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(ChatPalette.SurfaceVariant)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = ChatPalette.TextSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = ChatPalette.TextPrimary, fontSize = 14.sp),
                        cursorBrush = SolidColor(ChatPalette.Emerald),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_inbox_search_input"),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Search chats, groups, or messages...",
                                    color = ChatPalette.TextSecondary,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            inner()
                        }
                    )
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Clear search",
                                tint = ChatPalette.TextSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier = Modifier.testTag("chat_inbox_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "More options",
                            tint = ChatPalette.TextPrimary
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = Color.White,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.6.dp, ChatPalette.Divider)
                    ) {
                        OverflowMenuRow(Icons.Outlined.GroupAdd, "New Group") {
                            overflowExpanded = false; onOpenNewGroup()
                        }
                        OverflowMenuRow(Icons.Outlined.Settings, "Messaging Settings") {
                            overflowExpanded = false; onOpenMessagingSettings()
                        }
                        OverflowMenuRow(Icons.Outlined.Visibility, "Story Settings") {
                            overflowExpanded = false; onOpenStorySettings()
                        }
                        OverflowMenuRow(Icons.Outlined.Groups, "Group Settings") {
                            overflowExpanded = false; onOpenGroupSettings()
                        }
                        OverflowMenuRow(Icons.Outlined.Devices, "Linked Devices") {
                            overflowExpanded = false; onOpenLinkedDevices()
                        }
                        OverflowMenuRow(Icons.Outlined.StarOutline, "Starred Messages") {
                            overflowExpanded = false; onOpenStarredMessages()
                        }
                    }
                }
            }

            // 2. Exact 3-tab underline bar: Chats | Groups | Comics
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ChatPalette.Background)
            ) {
                ChatInboxTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    val indicatorColor = if (tab == ChatInboxTab.COMICS && selected) ChatPalette.CrimsonRose else ChatPalette.Emerald
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clickable { onTabChange(tab) }
                            .testTag("chat_tab_${tab.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tab.label,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Medium,
                            color = if (selected) ChatPalette.TextPrimary else ChatPalette.TextSecondary
                        )
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .background(indicatorColor)
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = ChatPalette.Divider, thickness = 1.dp)

            // 3. Strictly Stories/Status bar ONLY (never non-story friends)
            if (activeTab != ChatInboxTab.COMICS) {
                StoriesOnlyStatusRow(
                    stories = snapshot.stories,
                    myInitials = repository.getMyInitials(),
                    myAvatar = repository.getMyAvatarUrl(),
                    onAddStatus = {
                        statusPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onOpenStory = { ring ->
                        if (ring.stories.isEmpty() && ring.isMine) {
                            statusPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        } else {
                            activeStoryRing = ring
                            ring.stories.forEach { repository.localStore.markStoryViewed(it.id) }
                        }
                    }
                )
            }

            // Refresh pill banner matching the screen recording
            AnimatedVisibility(visible = isRefreshing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = ChatPalette.DarkPill,
                        shape = RoundedCornerShape(22.dp),
                        shadowElevation = 3.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = ChatPalette.EmeraldBright,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Refreshing chats...",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // 4. Tab content
            when (activeTab) {
                ChatInboxTab.CHATS -> {
                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = { reload(showPullPill = true) },
                        modifier = Modifier.weight(1f)
                    ) {
                        when {
                            isLoading -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = ChatPalette.Emerald)
                                }
                            }
                            errorMsg != null && filteredRows.isEmpty() -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(errorMsg.orEmpty(), color = ChatPalette.TextSecondary, textAlign = TextAlign.Center)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Button(
                                        onClick = { reload(false) },
                                        colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald)
                                    ) {
                                        Text("Retry", color = Color.White)
                                    }
                                }
                            }
                            else -> {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    if (searchPeopleResults.isNotEmpty() && searchQuery.trim().length >= 2) {
                                        item(key = "people_header") {
                                            Text(
                                                "PEOPLE",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = ChatPalette.TextSecondary,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                            )
                                        }
                                        items(searchPeopleResults, key = { "sp_${it.userId}" }) { person ->
                                            NewFriendInboxRow(
                                                partner = person,
                                                subtitle = if (person.username.isNotBlank()) "@${person.username}" else "Tap to start chat",
                                                dateLabel = "",
                                                onClick = { onOpenDmThread(person) }
                                            )
                                        }
                                        item(key = "chats_header") {
                                            Text(
                                                "CHATS & FRIENDS",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = ChatPalette.TextSecondary,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                            )
                                        }
                                    }

                                    if (filteredRows.isEmpty()) {
                                        item(key = "empty_chats") {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(48.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Icon(
                                                    Icons.Outlined.ChatBubbleOutline,
                                                    contentDescription = null,
                                                    tint = ChatPalette.TextMuted,
                                                    modifier = Modifier.size(44.dp)
                                                )
                                                Spacer(modifier = Modifier.height(10.dp))
                                                Text(
                                                    text = if (searchQuery.isBlank()) "No chats yet" else "No matching chats",
                                                    fontWeight = FontWeight.Medium,
                                                    color = ChatPalette.TextPrimary
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = "Mutual friends and conversations appear here in chronological order.",
                                                    fontSize = 13.sp,
                                                    color = ChatPalette.TextSecondary,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        }
                                    } else {
                                        items(filteredRows, key = { it.stableKey }) { row ->
                                            when (row) {
                                                is InboxRow.ConversationItem -> {
                                                    val conv = row.conversation
                                                    val isPinned = conv.partner.userId in pinnedChatIds
                                                    val isMuted = conv.partner.userId in mutedChatIds
                                                    OriginalConversationRow(
                                                        conv = conv.copy(isPinned = isPinned),
                                                        isMuted = isMuted,
                                                        onClick = { onOpenDmThread(conv.partner) },
                                                        onTogglePin = {
                                                            repository.localStore.togglePinnedChat(conv.partner.userId)
                                                            pinnedChatIds = repository.localStore.getPinnedChatIds()
                                                        },
                                                        onToggleMute = {
                                                            repository.localStore.toggleMutedChat(conv.partner.userId)
                                                            mutedChatIds = repository.localStore.getMutedChatIds()
                                                        },
                                                        onOpenProfile = { onOpenProfile(conv.partner.userId) },
                                                        onOpenLive = {
                                                            conv.partner.liveStreamId?.let(onOpenLive)
                                                        }
                                                    )
                                                }
                                                is InboxRow.NewFriendItem -> {
                                                    NewFriendInboxRow(
                                                        partner = row.partner,
                                                        subtitle = "You are now friends — say hi",
                                                        dateLabel = SupabaseChatRepository.formatInboxDate(row.connectedAtIso),
                                                        onClick = { onOpenDmThread(row.partner) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    item { Spacer(modifier = Modifier.height(24.dp)) }
                                }
                            }
                        }
                    }
                }

                ChatInboxTab.GROUPS -> {
                    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        // Pill sub-tabs matching recording: Public Groups | Private Groups | My Groups N
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GroupSubTab.entries.forEach { st ->
                                val active = groupSubTab == st
                                val label = if (st == GroupSubTab.MINE) "${st.label}  $myGroupsCount" else st.label
                                Surface(
                                    color = if (active) ChatPalette.Emerald else ChatPalette.SurfaceVariant,
                                    shape = RoundedCornerShape(20.dp),
                                    border = if (active) null else BorderStroke(0.6.dp, ChatPalette.Divider),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable { onGroupSubTabChange(st) }
                                        .testTag("group_subtab_${st.name.lowercase()}")
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Medium else FontWeight.Medium,
                                        color = if (active) Color.White else ChatPalette.TextPrimary,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }

                        val exactInvite = inviteMatch
                        if (exactInvite != null) {
                            // Exact invite match: show that one group (join UI
                            // opens on tap), even if it is private.
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item(key = "invite_${exactInvite.id}") {
                                    BorderedGroupGridCard(
                                        group = exactInvite,
                                        onClick = { onOpenGroupThread(exactInvite) }
                                    )
                                }
                            }
                        } else if (isLoading) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = ChatPalette.Emerald)
                            }
                        } else if (filteredGroups.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Outlined.Groups, contentDescription = null, tint = ChatPalette.TextMuted, modifier = Modifier.size(48.dp))
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = when (groupSubTab) {
                                        GroupSubTab.PUBLIC -> "No public groups found"
                                        GroupSubTab.PRIVATE -> GroupChatUiState.PRIVATE_GROUPS_EMPTY_MESSAGE
                                        GroupSubTab.MINE -> "You haven't joined any groups yet"
                                    },
                                    fontWeight = FontWeight.Medium,
                                    color = ChatPalette.TextPrimary,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = onOpenNewGroup,
                                    colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                                    shape = RoundedCornerShape(20.dp)
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Create Group", color = Color.White)
                                }
                            }
                        } else {
                            // 2-column rounded square group cards with CRISP, unmistakably visible borders!
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(filteredGroups, key = { it.id }) { group ->
                                    BorderedGroupGridCard(
                                        group = group,
                                        onClick = { onOpenGroupThread(group) }
                                    )
                                }
                                item { Spacer(modifier = Modifier.height(16.dp)) }
                            }
                        }
                    }
                }

                ChatInboxTab.COMICS -> {
                    // Exact Comics tab matching screen recording at 0:21
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(ChatPalette.Background)
                            .testTag("chat_comics_screen"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(32.dp)
                        ) {
                            Surface(
                                color = Color.White,
                                shape = RoundedCornerShape(18.dp),
                                border = BorderStroke(0.6.dp, ChatPalette.Divider),
                                modifier = Modifier.size(72.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.AutoStories,
                                        contentDescription = "Comics coming soon",
                                        tint = ChatPalette.TextMuted,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Comics",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = ChatPalette.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Coming soon",
                                fontSize = 14.sp,
                                color = ChatPalette.TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    // Fullscreen story viewer overlay
    activeStoryRing?.let { ring ->
        NativeStoryViewerDialog(
            ring = ring,
            onClose = { activeStoryRing = null },
            onReply = { replyText ->
                scope.launch {
                    activeStoryRing = null
                    val partner = ChatPartner(
                        userId = ring.authorId,
                        displayName = ring.displayName,
                        avatarUrl = ring.avatarUrl
                    )
                    repository.sendMessage(
                        partnerId = ring.authorId,
                        text = "Replied to story: $replyText"
                    )
                    onOpenDmThread(partner)
                }
            }
        )
    }
}

@Composable
private fun OverflowMenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = ChatPalette.TextSecondary, modifier = Modifier.size(19.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(label, fontSize = 14.sp, color = ChatPalette.TextPrimary)
            }
        },
        onClick = onClick
    )
}

@Composable
private fun StoriesOnlyStatusRow(
    stories: List<StoryRingGroup>,
    myInitials: String,
    myAvatar: String?,
    onAddStatus: () -> Unit,
    onOpenStory: (StoryRingGroup) -> Unit
) {
    val displayList = remember(stories, myInitials, myAvatar) {
        if (stories.isNotEmpty()) stories
        else listOf(StoryRingGroup(authorId = "", displayName = "Add Status", avatarUrl = myAvatar, isMine = true))
    }

    LazyRow(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(ChatPalette.Background)
    ) {
        items(displayList, key = { if (it.isMine) "my_status" else "st_${it.authorId}" }) { ring ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(68.dp)
                    .clickable {
                        if (ring.isMine && ring.stories.isEmpty()) onAddStatus()
                        else onOpenStory(ring)
                    }
                    .testTag(if (ring.isMine) "story_add_status" else "story_ring_${ring.authorId}")
            ) {
                Box(modifier = Modifier.size(60.dp)) {
                    val ringStroke = when {
                        ring.isMine && ring.stories.isEmpty() -> ChatPalette.EmeraldBright
                        ring.hasUnread -> ChatPalette.Emerald
                        else -> ChatPalette.TextMuted
                    }
                    ChatUserAvatar(
                        displayName = if (ring.isMine) myInitials else ring.displayName,
                        avatarUrl = ring.avatarUrl,
                        size = 58.dp,
                        ringColor = ringStroke
                    )
                    if (ring.isMine) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .padding(2.dp)
                                .clip(CircleShape)
                                .background(ChatPalette.EmeraldBright)
                                .clickable { onAddStatus() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "Add status", tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = ring.displayName,
                        fontSize = 11.sp,
                        fontWeight = if (ring.isMine) FontWeight.Medium else FontWeight.Normal,
                        color = ChatPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (ring.isVerified) {
                        Spacer(modifier = Modifier.width(3.dp))
                        VerifiedBlueBadge(size = 11.dp)
                    }
                }
            }
        }
    }
    HorizontalDivider(color = ChatPalette.Divider.copy(alpha = 0.7f), thickness = 1.dp)
}

@Composable
private fun OriginalConversationRow(
    conv: ChatConversation,
    isMuted: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenLive: () -> Unit
) {
    var rowMenuOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
            .testTag("chat_row_${conv.partner.userId}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChatUserAvatar(
            displayName = conv.partner.displayName,
            avatarUrl = conv.partner.avatarUrl,
            size = 50.dp,
            showOnlineDot = true,
            isOnline = conv.partner.isOnline,
            isLive = conv.partner.isLive,
            modifier = Modifier.clickable {
                if (conv.partner.isLive) onOpenLive() else onClick()
            }
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (conv.isPinned) {
                    Icon(Icons.Filled.PushPin, contentDescription = "Pinned", tint = ChatPalette.Emerald, modifier = Modifier.size(13.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = conv.partner.displayName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = ChatPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (conv.partner.isVerified) {
                    Spacer(modifier = Modifier.width(4.dp))
                    VerifiedBlueBadge(size = 14.dp)
                }
                if (isMuted) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.Filled.VolumeOff, contentDescription = "Muted", tint = ChatPalette.TextMuted, modifier = Modifier.size(14.dp))
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (conv.lastMessageFromMe && !conv.lastMessageDeleted) {
                    EmeraldReadTick(isRead = conv.lastMessageRead, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = conv.lastMessage,
                    fontSize = 13.sp,
                    color = if (conv.lastMessageDeleted) ChatPalette.TextMuted else ChatPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = SupabaseChatRepository.formatInboxDate(conv.lastMessageAt),
                fontSize = 11.sp,
                color = if (conv.unreadCount > 0) ChatPalette.Emerald else ChatPalette.TextSecondary,
                fontWeight = if (conv.unreadCount > 0) FontWeight.Medium else FontWeight.Normal
            )
            if (conv.unreadCount > 0) {
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 20.dp, minHeight = 20.dp)
                        .clip(CircleShape)
                        .background(ChatPalette.Emerald)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (conv.unreadCount > 99) "99+" else conv.unreadCount.toString(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }
            }
        }
        Box {
            IconButton(onClick = { rowMenuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Chat actions", tint = ChatPalette.TextMuted, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(
                expanded = rowMenuOpen,
                onDismissRequest = { rowMenuOpen = false },
                containerColor = Color.White
            ) {
                DropdownMenuItem(
                    text = { Text(if (conv.isPinned) "Unpin chat" else "Pin chat") },
                    onClick = { rowMenuOpen = false; onTogglePin() }
                )
                DropdownMenuItem(
                    text = { Text(if (isMuted) "Unmute notifications" else "Mute notifications") },
                    onClick = { rowMenuOpen = false; onToggleMute() }
                )
                DropdownMenuItem(
                    text = { Text("View profile") },
                    onClick = { rowMenuOpen = false; onOpenProfile() }
                )
            }
        }
    }
}

@Composable
private fun NewFriendInboxRow(
    partner: ChatPartner,
    subtitle: String,
    dateLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChatUserAvatar(
            displayName = partner.displayName,
            avatarUrl = partner.avatarUrl,
            size = 50.dp,
            showOnlineDot = true,
            isOnline = partner.isOnline,
            isLive = partner.isLive
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = partner.displayName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = ChatPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (partner.isVerified) {
                    Spacer(modifier = Modifier.width(4.dp))
                    VerifiedBlueBadge(size = 14.dp)
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.PersonAddAlt, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    color = ChatPalette.Emerald,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (dateLabel.isNotBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(dateLabel, fontSize = 11.sp, color = ChatPalette.TextSecondary)
        }
    }
}

/**
 * 2-column square rounded Group Card matching the screen recording with high-contrast
 * 1.5.dp borders so the start and end of every group card is unmistakably visible.
 */
@Composable
private fun BorderedGroupGridCard(
    group: GroupItem,
    onClick: () -> Unit
) {
    val borderStrokeColor = if (group.isHot) ChatPalette.GroupHotBorder else ChatPalette.GroupBorder
    val initial = remember(group.name) {
        group.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "G"
    }
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.6.dp, borderStrokeColor),
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("group_card_${group.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Top square preview box (mint tint letter OR image) + optional Hot badge
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (group.isHot) ChatPalette.EmeraldSoft else ChatPalette.SurfaceVariant)
                    .border(0.6.dp, if (group.isHot) ChatPalette.EmeraldBorder else ChatPalette.Divider, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (!group.avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = group.avatarUrl,
                        contentDescription = group.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = initial,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Medium,
                        color = ChatPalette.Emerald
                    )
                }
                if (group.isHot) {
                    Surface(
                        color = ChatPalette.DarkPill,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.LocalFireDepartment,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text("Hot", fontSize = 10.sp, fontWeight = FontWeight.Medium, color = Color.White)
                        }
                    }
                }
            }
            // Bottom title, description, red member count & red date
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .padding(bottom = 4.dp)
            ) {
                Text(
                    text = group.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = ChatPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = group.description,
                    fontSize = 12.sp,
                    color = ChatPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Group,
                            contentDescription = "Members",
                            tint = ChatPalette.Crimson,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = group.memberCount.toString(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = ChatPalette.Crimson
                        )
                    }
                    Text(
                        text = SupabaseChatRepository.formatGroupDate(group.updatedAt),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = ChatPalette.Crimson
                    )
                }
            }
        }
    }
}

@Composable
private fun NativeStoryViewerDialog(
    ring: StoryRingGroup,
    onClose: () -> Unit,
    onReply: (String) -> Unit
) {
    var index by remember { mutableIntStateOf(0) }
    var replyText by remember { mutableStateOf("") }
    val story = ring.stories.getOrNull(index) ?: return
    val context = LocalContext.current
    val mediaUrl = story.imageUrl?.takeIf { it.startsWith("http", true) }
    val isVideo = mediaUrl?.substringBefore('?')?.substringBefore('#')?.lowercase()
        ?.let { it.endsWith(".mp4") || it.endsWith(".m4v") || it.endsWith(".mov") || it.endsWith(".webm") || it.endsWith(".m3u8") } == true
    val storyPlayer = remember(story.id, mediaUrl) {
        if (isVideo && mediaUrl != null) {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
                setMediaItem(MediaItem.fromUri(mediaUrl))
            }
        } else null
    }
    var storyProgress by remember(story.id) { mutableFloatStateOf(0f) }
    var imageLoading by remember(story.id) { mutableStateOf(mediaUrl != null && !isVideo) }

    DisposableEffect(storyPlayer) {
        onDispose { storyPlayer?.release() }
    }

    LaunchedEffect(story.id, storyPlayer) {
        storyProgress = 0f
        if (storyPlayer == null) {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            while (true) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                storyProgress = (elapsed.toFloat() / 30_000f).coerceIn(0f, 1f)
                if (elapsed >= 30_000L) break
                delay(50L)
            }
            if (index < ring.stories.lastIndex) index++ else onClose()
        } else {
            storyPlayer.prepare()
            storyPlayer.playWhenReady = true
            while (true) {
                val duration = storyPlayer.duration
                if (duration > 0L && duration < Long.MAX_VALUE) {
                    storyProgress = (storyPlayer.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                }
                if (storyPlayer.playbackState == Player.STATE_ENDED) {
                    storyProgress = 1f
                    if (index < ring.stories.lastIndex) index++ else onClose()
                    break
                }
                delay(50L)
            }
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (storyPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            player = storyPlayer
                        }
                    },
                    update = { it.player = storyPlayer },
                    modifier = Modifier.fillMaxSize()
                )
                if (storyPlayer.playbackState == Player.STATE_BUFFERING) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = Color.White
                    )
                }
            } else if (!mediaUrl.isNullOrBlank()) {
                AsyncImage(
                    model = mediaUrl,
                    contentDescription = story.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { imageLoading = false },
                    onError = { imageLoading = false }
                )
                if (imageLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = Color.White
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(story.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, textAlign = TextAlign.Center)
                    if (story.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(story.description, color = Color.White, fontSize = 17.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            // Top progress bars + author header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 12.dp, vertical = 18.dp)
                    .statusBarsPadding()
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    ring.stories.forEachIndexed { idx, _ ->
                        Box(
                            modifier = Modifier.weight(1f).height(3.dp).clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.35f))
                        ) {
                            val fraction = when {
                                idx < index -> 1f
                                idx > index -> 0f
                                else -> storyProgress
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth(fraction).fillMaxHeight()
                                    .background(Color.White)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    ChatUserAvatar(ring.displayName, ring.avatarUrl, size = 36.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(ring.displayName, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text(SupabaseChatRepository.formatClockTime(story.createdAt), color = Color.White.copy(0.75f), fontSize = 11.sp)
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close story", tint = Color.White)
                    }
                }
            }
            // Tap left / right to navigate stories
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 110.dp)
            ) {
                Box(modifier = Modifier.weight(1f).fillMaxHeight().clickable { if (index > 0) index-- else onClose() })
                Box(modifier = Modifier.weight(1f).fillMaxHeight().clickable { if (index < ring.stories.lastIndex) index++ else onClose() })
            }
            // Bottom caption + quick reply bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(14.dp)
            ) {
                if (story.description.isNotBlank()) {
                    Text(
                        story.description,
                        color = Color.White,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }
                if (!ring.isMine) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
                            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = replyText,
                            onValueChange = { replyText = it },
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(ChatPalette.EmeraldBright),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (replyText.isEmpty()) Text("Reply to status...", color = Color.White.copy(0.7f), fontSize = 14.sp)
                                inner()
                            }
                        )
                        IconButton(
                            onClick = { if (replyText.isNotBlank()) onReply(replyText.trim()) },
                            enabled = replyText.isNotBlank()
                        ) {
                            Icon(Icons.Filled.Send, contentDescription = "Send reply", tint = ChatPalette.EmeraldBright)
                        }
                    }
                }
            }
        }
    }
}
