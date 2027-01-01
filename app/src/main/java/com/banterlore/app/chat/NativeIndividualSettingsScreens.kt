package com.banterlore.app.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// region 1. Individual DM Settings Screen (Restored ConversationSettingsModal)

@Composable
fun NativeIndividualDmSettingsScreen(
    repository: SupabaseChatRepository,
    partner: ChatPartner,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onChatsDeleted: () -> Unit
) {
    BackHandler { onBack() }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var settings by remember(partner.userId) {
        mutableStateOf(repository.localStore.getDmSettings(partner.userId))
    }
    var isBlocked by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(partner.userId) {
        val blocked = repository.loadBlockedUsers()
        isBlocked = blocked.any { it.userId == partner.userId || (partner.altId != null && it.userId == partner.altId) }
    }

    fun updateSettings(next: DmConversationSettings) {
        settings = next
        repository.localStore.saveDmSettings(partner.userId, next)
    }

    Scaffold(
        containerColor = ChatPalette.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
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
                    IconButton(onClick = onBack, modifier = Modifier.testTag("dm_settings_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = ChatPalette.TextPrimary)
                    }
                    Text(
                        text = "Chat Settings",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ChatPalette.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onBack, modifier = Modifier.testTag("dm_settings_done_button")) {
                        Text("Done", color = ChatPalette.Emerald, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                HorizontalDivider(color = ChatPalette.Divider)
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            // Partner identity card
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ChatUserAvatar(
                        displayName = partner.displayName,
                        avatarUrl = partner.avatarUrl,
                        size = 76.dp,
                        showOnlineDot = true,
                        isOnline = partner.isOnline,
                        isLive = partner.isLive
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = partner.displayName,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ChatPalette.TextPrimary
                        )
                        if (partner.isVerified) {
                            Spacer(modifier = Modifier.width(5.dp))
                            VerifiedBlueBadge(16.dp)
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Direct conversation settings",
                        fontSize = 13.sp,
                        color = ChatPalette.TextSecondary
                    )
                }
            }

            item { IndividualSectionLabel("CONVERSATION PREFERENCES") }

            // Mute Notifications (Always On, 1 Hour, 1 Day, 1 Week, Always Off)
            item {
                IndividualDropdownCard(
                    icon = if (settings.muteMode == "Always On") Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff,
                    title = "Mute Notifications",
                    subtitle = "Choose how long alerts stay silenced",
                    selectedLabel = settings.muteMode,
                    options = listOf("Always On", "1 Hour", "1 Day", "1 Week", "Always Off"),
                    onSelect = { opt ->
                        val now = System.currentTimeMillis()
                        val until = when (opt) {
                            "1 Hour" -> now + 3_600_000L
                            "1 Day" -> now + 86_400_000L
                            "1 Week" -> now + 7L * 86_400_000L
                            "Always Off" -> Long.MAX_VALUE
                            else -> 0L
                        }
                        updateSettings(settings.copy(muteMode = opt, mutedUntilMs = until))
                    }
                )
            }

            // Voice & Video Calls toggle
            item {
                IndividualToggleCard(
                    icon = Icons.Outlined.Call,
                    title = "Voice & Video Calls",
                    subtitle = if (settings.allowCalls) "Calls allowed in this chat" else "Calls muted for this chat",
                    checked = settings.allowCalls,
                    onCheckedChange = { updateSettings(settings.copy(allowCalls = it)) }
                )
            }

            // View Full Profile
            item {
                IndividualActionCard(
                    icon = Icons.Outlined.PersonOutline,
                    title = "View Full Profile",
                    subtitle = if (partner.username.isNotBlank()) "@${partner.username}" else "Open creator profile",
                    tint = ChatPalette.Emerald,
                    onClick = { onOpenProfile(partner.userId) }
                )
            }

            item { IndividualSectionLabel("SAFETY & ACTIONS") }

            // Delete Chats
            item {
                IndividualActionCard(
                    icon = Icons.Outlined.DeleteOutline,
                    title = "Delete Chats",
                    subtitle = "Clear conversation messages on this device",
                    tint = ChatPalette.Crimson,
                    onClick = { showDeleteDialog = true }
                )
            }

            // Block / Unblock
            item {
                IndividualActionCard(
                    icon = Icons.Outlined.Block,
                    title = if (isBlocked) "Unblock ${partner.displayName}" else "Block ${partner.displayName}",
                    subtitle = if (isBlocked) "Allow messages and calls again" else "Stop messages and calls from this user",
                    tint = ChatPalette.Crimson,
                    onClick = { showBlockDialog = true }
                )
            }

            // Report Conversation
            item {
                IndividualActionCard(
                    icon = Icons.Outlined.Flag,
                    title = "Report Conversation",
                    subtitle = "Flag harassment, spam, or unsafe content",
                    tint = ChatPalette.Crimson,
                    onClick = { showReportDialog = true }
                )
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = Color.White,
            title = { Text("Delete Chats?", fontWeight = FontWeight.SemiBold, color = ChatPalette.TextPrimary) },
            text = { Text("This clears cached chat messages with ${partner.displayName} from this device.", color = ChatPalette.TextSecondary) },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel", color = ChatPalette.TextSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    repository.localStore.clearDmThreadCache(partner.userId)
                    onChatsDeleted()
                }) {
                    Text("Delete Chats", color = ChatPalette.Crimson, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showBlockDialog) {
        AlertDialog(
            onDismissRequest = { showBlockDialog = false },
            containerColor = Color.White,
            title = {
                Text(
                    if (isBlocked) "Unblock ${partner.displayName}?" else "Block ${partner.displayName}?",
                    fontWeight = FontWeight.SemiBold,
                    color = ChatPalette.TextPrimary
                )
            },
            text = {
                Text(
                    if (isBlocked) "They will be able to message and call you again."
                    else "They will no longer be able to send you messages or call you.",
                    color = ChatPalette.TextSecondary
                )
            },
            dismissButton = {
                TextButton(onClick = { showBlockDialog = false }) {
                    Text("Cancel", color = ChatPalette.TextSecondary)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        showBlockDialog = false
                        isBusy = true
                        scope.launch {
                            val ok = if (isBlocked) repository.unblockUser(partner.userId) else repository.blockUser(partner.userId)
                            isBusy = false
                            if (ok) {
                                isBlocked = !isBlocked
                                snackbarHostState.showSnackbar(
                                    if (isBlocked) "${partner.displayName} blocked" else "${partner.displayName} unblocked"
                                )
                            } else {
                                snackbarHostState.showSnackbar("Action failed. Please try again.")
                            }
                        }
                    }
                ) {
                    Text(
                        if (isBlocked) "Unblock" else "Block",
                        color = ChatPalette.Crimson,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
    }

    if (showReportDialog) {
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            containerColor = Color.White,
            title = { Text("Report Conversation", fontWeight = FontWeight.SemiBold, color = ChatPalette.TextPrimary) },
            text = { Text("Submit a report for moderation review regarding your conversation with ${partner.displayName}?", color = ChatPalette.TextSecondary) },
            dismissButton = {
                TextButton(onClick = { showReportDialog = false }) {
                    Text("Cancel", color = ChatPalette.TextSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showReportDialog = false
                    scope.launch {
                        repository.reportConversation(partner.userId)
                        snackbarHostState.showSnackbar("Conversation reported. Thank you.")
                    }
                }) {
                    Text("Report", color = ChatPalette.Crimson, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

// endregion

// region 2. Individual Group Settings Screen (Restored IndividualGroupSettings + Admin Governance)

@Composable
fun NativeIndividualGroupSettingsScreen(
    repository: SupabaseChatRepository,
    initialGroup: GroupItem,
    onBack: () -> Unit,
    onGroupUpdated: (GroupItem) -> Unit,
    onGroupDeleted: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var group by remember(initialGroup.id) { mutableStateOf(initialGroup) }
    var localSettings by remember(initialGroup.id) {
        mutableStateOf(repository.localStore.getIndividualGroupSettings(initialGroup.id))
    }
    var joinRequests by remember(initialGroup.id) { mutableStateOf<List<GroupJoinRequest>>(emptyList()) }
    var members by remember(initialGroup.id) { mutableStateOf<List<GroupMemberItem>>(emptyList()) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var isSavingGov by remember { mutableStateOf(false) }
    var editName by remember(initialGroup.id) { mutableStateOf(initialGroup.name) }
    var editDescription by remember(initialGroup.id) { mutableStateOf(initialGroup.description) }

    LaunchedEffect(initialGroup.id) {
        val fresh = repository.loadGroupById(initialGroup.id)
        if (fresh != null) {
            group = fresh
            editName = fresh.name
            editDescription = fresh.description
            onGroupUpdated(fresh)
        }
        localSettings = repository.loadMemberGroupSettings(group.id)
        if (group.isMember) {
            members = repository.loadGroupMembers(group)
        }
        if (group.isAdmin || group.isCreator) {
            joinRequests = repository.loadGroupJoinRequests(group.id)
        }
    }

    fun updateLocal(next: IndividualGroupSettings) {
        localSettings = next
        scope.launch { repository.saveMemberGroupSettings(group.id, next) }
    }

    fun saveGovernance(next: GroupItem) {
        val previous = group
        group = next
        onGroupUpdated(next)
        isSavingGov = true
        scope.launch {
            val res = repository.updateGroupGovernance(
                groupId = next.id,
                isPrivate = next.isPrivate,
                requireAdminApproval = next.requireAdminApproval,
                whoCanSendMessages = next.whoCanSendMessages,
                whoCanEditGroupInfo = next.whoCanEditGroupInfo,
                whoCanAddMembers = next.whoCanAddMembers,
                slowModeSeconds = next.slowModeSeconds
            )
            isSavingGov = false
            if (res.isFailure) {
                // Roll back the optimistic change so the screen never shows
                // governance the server rejected.
                group = previous
                onGroupUpdated(previous)
                snackbarHostState.showSnackbar(res.exceptionOrNull()?.message ?: "Could not save group settings")
            }
        }
    }

    // Creator/admin state comes from the repository, which checks all of my
    // ids (auth + legacy profile); a single-id compare here lost creator
    // controls when created_by held the other id form.
    val isAdmin = group.isAdmin || group.isCreator
    val canEditInfo = isAdmin || (group.isMember && group.whoCanEditGroupInfo != "admins")

    val toneOptions = listOf("default", "chime", "chord", "echo", "pop", "silent")
    val disappearingLabels = mapOf(
        "off" to "Off",
        "24h" to "24 Hours",
        "7d" to "7 Days",
        "30d" to "30 Days",
        "90d" to "90 Days"
    )
    val slowModeLabels = mapOf(
        0 to "Off",
        10 to "10 Seconds",
        30 to "30 Seconds",
        60 to "1 Minute",
        300 to "5 Minutes"
    )

    Scaffold(
        containerColor = ChatPalette.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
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
                    IconButton(onClick = onBack, modifier = Modifier.testTag("group_settings_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = ChatPalette.TextPrimary)
                    }
                    ChatUserAvatar(group.name, group.avatarUrl, size = 36.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${group.name} Settings",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ChatPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${group.memberCount} members • ${if (group.isPrivate) "Private" else "Public"}",
                            fontSize = 12.sp,
                            color = ChatPalette.TextSecondary
                        )
                    }
                    if (isSavingGov) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 12.dp).size(18.dp),
                            strokeWidth = 2.dp,
                            color = ChatPalette.Emerald
                        )
                    }
                }
                HorizontalDivider(color = ChatPalette.Divider)
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 14.dp)
        ) {
            // Section 1: Notifications & Alerts
            item { IndividualSectionLabel("NOTIFICATIONS & ALERTS") }
            if (group.isMember) {
                item {
                    // Per-group push opt-in, OFF by default. The account-level
                    // Group Push toggle must also be on.
                    IndividualToggleCard(
                        icon = Icons.Outlined.NotificationsActive,
                        title = "Group Push Notifications",
                        subtitle = "Off by default. Turn on to get push alerts for this group",
                        checked = localSettings.pushEnabled,
                        onCheckedChange = { updateLocal(localSettings.copy(pushEnabled = it)) }
                    )
                }
            }
            item {
                IndividualDropdownCard(
                    icon = if (localSettings.muteMode == "Unmuted") Icons.Outlined.Notifications else Icons.Outlined.NotificationsOff,
                    title = "Mute Notifications",
                    subtitle = "Silence alerts for this group",
                    selectedLabel = localSettings.muteMode,
                    options = listOf("Unmuted", "8 Hours", "1 Week", "Always"),
                    onSelect = { opt ->
                        val now = System.currentTimeMillis()
                        val until = when (opt) {
                            "8 Hours" -> now + 8L * 3_600_000L
                            "1 Week" -> now + 7L * 86_400_000L
                            "Always" -> Long.MAX_VALUE
                            else -> 0L
                        }
                        updateLocal(localSettings.copy(muteMode = opt, mutedUntilMs = until))
                    }
                )
            }
            item {
                IndividualDropdownCard(
                    icon = Icons.Outlined.MusicNote,
                    title = "Custom Notification Tone",
                    subtitle = "Choose alert sound for this group",
                    selectedLabel = localSettings.customTone.replaceFirstChar { it.uppercase() },
                    options = toneOptions.map { it.replaceFirstChar { ch -> ch.uppercase() } },
                    onSelect = { label ->
                        updateLocal(localSettings.copy(customTone = label.lowercase()))
                    }
                )
            }
            item {
                IndividualToggleCard(
                    icon = Icons.Outlined.AlternateEmail,
                    title = "Alert Only on Mentions",
                    subtitle = "Only notify when someone @mentions you",
                    checked = localSettings.alertOnlyOnMentions,
                    onCheckedChange = { updateLocal(localSettings.copy(alertOnlyOnMentions = it)) }
                )
            }

            // Section 2: Privacy
            item { IndividualSectionLabel("PRIVACY") }
            item {
                val curLabel = disappearingLabels[localSettings.disappearingDuration] ?: "Off"
                IndividualDropdownCard(
                    icon = Icons.Outlined.Timer,
                    title = "Disappearing Messages",
                    subtitle = "Auto-remove older messages after timer expires",
                    selectedLabel = curLabel,
                    options = disappearingLabels.values.toList(),
                    onSelect = { picked ->
                        val key = disappearingLabels.entries.firstOrNull { it.value == picked }?.key ?: "off"
                        updateLocal(localSettings.copy(disappearingDuration = key))
                    }
                )
            }

            // Section 3: Admin Controls & Governance (admins / creator only)
            if (isAdmin) {
                item { IndividualSectionLabel("ADMIN CONTROLS & GOVERNANCE") }

                // Group Privacy & Discoverability
                item {
                    IndividualDropdownCard(
                        icon = if (group.isPrivate) Icons.Outlined.Lock else Icons.Outlined.Public,
                        title = "Group Privacy & Discoverability",
                        subtitle = if (group.isPrivate) "Only approved members can view and chat" else "Anyone on BanterLore can view and join",
                        selectedLabel = if (group.isPrivate) "Private" else "Public",
                        options = listOf("Public", "Private"),
                        onSelect = { picked ->
                            val nowPrivate = picked == "Private"
                            // Switching to Private automatically enables Require Admin Approval
                            val nextApproval = if (nowPrivate) true else group.requireAdminApproval
                            saveGovernance(group.copy(isPrivate = nowPrivate, requireAdminApproval = nextApproval))
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    if (nowPrivate) "Group set to Private (admin approval enabled)"
                                    else "Group set to Public"
                                )
                            }
                        }
                    )
                }

                // Require Admin Approval
                item {
                    IndividualToggleCard(
                        icon = Icons.Outlined.AdminPanelSettings,
                        title = "Require Admin Approval",
                        subtitle = "New members must be approved by an admin",
                        checked = group.requireAdminApproval,
                        onCheckedChange = { saveGovernance(group.copy(requireAdminApproval = it)) }
                    )
                }

                // Pending Join Requests list
                item {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.8.dp, if (joinRequests.isNotEmpty()) ChatPalette.EmeraldBorder else ChatPalette.Divider),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Outlined.PersonAdd, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Pending Join Requests (${joinRequests.size})",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ChatPalette.TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (joinRequests.isEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "No pending requests right now.",
                                    fontSize = 12.5.sp,
                                    color = ChatPalette.TextSecondary
                                )
                            } else {
                                Spacer(modifier = Modifier.height(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    joinRequests.forEach { req ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            ChatUserAvatar(req.displayName, req.avatarUrl, size = 38.dp)
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    req.displayName,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = ChatPalette.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (req.username.isNotBlank()) {
                                                    Text("@${req.username}", fontSize = 11.5.sp, color = ChatPalette.TextSecondary)
                                                }
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        val res = repository.declineJoinRequest(req.id)
                                                        if (res.isSuccess) {
                                                            joinRequests = joinRequests.filterNot { it.id == req.id }
                                                            snackbarHostState.showSnackbar("Request declined")
                                                        } else {
                                                            snackbarHostState.showSnackbar("Could not decline request")
                                                        }
                                                    }
                                                }
                                            ) {
                                                Text("Decline", color = ChatPalette.Crimson, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                            }
                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        val res = repository.approveJoinRequest(req.id, req.groupId, req.userId)
                                                        if (res.isSuccess) {
                                                            joinRequests = joinRequests.filterNot { it.id == req.id }
                                                            val updated = group.copy(memberCount = group.memberCount + 1)
                                                            group = updated
                                                            onGroupUpdated(updated)
                                                            snackbarHostState.showSnackbar("${req.displayName} approved!")
                                                        } else {
                                                            snackbarHostState.showSnackbar("Could not approve request")
                                                        }
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Approve", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Send Messages permission
                item {
                    IndividualDropdownCard(
                        icon = Icons.Outlined.ChatBubbleOutline,
                        title = "Send Messages",
                        subtitle = "Who can post messages in this group",
                        selectedLabel = if (group.whoCanSendMessages == "admins") "Only Admins" else "All Members",
                        options = listOf("All Members", "Only Admins"),
                        onSelect = { picked ->
                            saveGovernance(group.copy(whoCanSendMessages = if (picked == "Only Admins") "admins" else "all"))
                        }
                    )
                }

                // Edit Group Info permission
                item {
                    IndividualDropdownCard(
                        icon = Icons.Outlined.Edit,
                        title = "Edit Group Info",
                        subtitle = "Who can change group name, photo & description",
                        selectedLabel = if (group.whoCanEditGroupInfo == "admins") "Only Admins" else "All Members",
                        options = listOf("All Members", "Only Admins"),
                        onSelect = { picked ->
                            saveGovernance(group.copy(whoCanEditGroupInfo = if (picked == "Only Admins") "admins" else "all"))
                        }
                    )
                }

                // Add Other Members permission
                item {
                    IndividualDropdownCard(
                        icon = Icons.Outlined.GroupAdd,
                        title = "Add Other Members",
                        subtitle = "Who can invite new participants",
                        selectedLabel = if (group.whoCanAddMembers == "admins") "Only Admins" else "All Members",
                        options = listOf("All Members", "Only Admins"),
                        onSelect = { picked ->
                            saveGovernance(group.copy(whoCanAddMembers = if (picked == "Only Admins") "admins" else "all"))
                        }
                    )
                }

                // Slow Mode (Message Cooldown)
                item {
                    val curSlow = slowModeLabels[group.slowModeSeconds] ?: "Off"
                    IndividualDropdownCard(
                        icon = Icons.Outlined.Speed,
                        title = "Slow Mode (Message Cooldown)",
                        subtitle = "Limit how frequently members can send messages",
                        selectedLabel = curSlow,
                        options = slowModeLabels.values.toList(),
                        onSelect = { picked ->
                            val secs = slowModeLabels.entries.firstOrNull { it.value == picked }?.key ?: 0
                            saveGovernance(group.copy(slowModeSeconds = secs))
                        }
                    )
                }
            }

            // Members (members only; private membership stays hidden otherwise)
            if (group.isMember && members.isNotEmpty()) {
                item { IndividualSectionLabel("MEMBERS (${members.size})") }
                item {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.8.dp, ChatPalette.Divider),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                members.forEach { member ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        ChatUserAvatar(member.displayName, member.avatarUrl, size = 38.dp)
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                if (member.isMe) "${member.displayName} (You)" else member.displayName,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = ChatPalette.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (member.username.isNotBlank()) {
                                                Text("@${member.username}", fontSize = 11.5.sp, color = ChatPalette.TextSecondary)
                                            }
                                        }
                                        val roleLabel = when {
                                            member.isCreator -> "Creator"
                                            member.role == "admin" || member.role == "owner" -> "Admin"
                                            else -> ""
                                        }
                                        if (roleLabel.isNotEmpty()) {
                                            Text(roleLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Emerald)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Edit group info (creator/admin, or members when allowed)
            if (canEditInfo) {
                item { IndividualSectionLabel("GROUP INFO") }
                item {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.8.dp, ChatPalette.Divider),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = editName,
                                onValueChange = { editName = it },
                                label = { Text("Group name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("group_edit_name")
                            )
                            OutlinedTextField(
                                value = editDescription,
                                onValueChange = { editDescription = it },
                                label = { Text("Description") },
                                modifier = Modifier.fillMaxWidth().testTag("group_edit_description")
                            )
                            Button(
                                enabled = editName.isNotBlank() &&
                                    (editName.trim() != group.name || editDescription.trim() != group.description),
                                onClick = {
                                    scope.launch {
                                        val res = repository.updateGroupInfo(
                                            group.id, editName, editDescription
                                        )
                                        if (res.isSuccess) {
                                            val updated = group.copy(
                                                name = editName.trim(),
                                                description = editDescription.trim()
                                            )
                                            group = updated
                                            onGroupUpdated(updated)
                                            snackbarHostState.showSnackbar("Group info saved")
                                        } else {
                                            snackbarHostState.showSnackbar(
                                                res.exceptionOrNull()?.message ?: "Could not save group info"
                                            )
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ChatPalette.Emerald),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text("Save Group Info", color = Color.White, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }

            // Section 4: Group Management & Chat
            item { IndividualSectionLabel("GROUP MANAGEMENT & CHAT") }

            // Only a group admin may send/share the invite. Members never see
            // the invite link, so a private group stays findable only through
            // an admin-sent exact link/code.
            if (GroupChatUiState.canSendInvite(isAdmin, group.isCreator)) {
                item {
                    IndividualActionCard(
                        icon = Icons.Outlined.PersonAdd,
                        title = "Copy Group Invite Link",
                        subtitle = "Only admins can send this invite",
                        tint = ChatPalette.Emerald,
                        onClick = {
                            scope.launch {
                                // Reuse this device's created code, or create
                                // one (create_group_invite, admin-only). Copy
                                // must not revoke other admins' invites.
                                val code = group.inviteCode?.takeIf { it.isNotBlank() }
                                    ?: repository.createGroupInviteCode(group.id)
                                if (code.isBlank()) {
                                    snackbarHostState.showSnackbar("Only a group admin can create an invite")
                                } else {
                                    val updated = group.copy(inviteCode = code)
                                    group = updated
                                    onGroupUpdated(updated)
                                    val link = "https://banterlore.app/groups/invite/$code"
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("Group invite link", link))
                                    snackbarHostState.showSnackbar("Invite link copied")
                                }
                            }
                        }
                    )
                }
                item {
                    IndividualActionCard(
                        icon = Icons.Outlined.Link,
                        title = "Reset Group Invite Link",
                        subtitle = "Revoke old link & copy new invite URL",
                        tint = ChatPalette.Emerald,
                        onClick = {
                            scope.launch {
                                // Reset revokes all invites, then creates one.
                                val code = repository.resetGroupInviteCode(group.id)
                                if (code.isBlank()) {
                                    snackbarHostState.showSnackbar("Only a group admin can reset the invite")
                                } else {
                                    val updated = group.copy(inviteCode = code)
                                    group = updated
                                    onGroupUpdated(updated)
                                    val link = "https://banterlore.app/groups/invite/$code"
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("Group invite link", link))
                                    snackbarHostState.showSnackbar("Invite link reset & copied")
                                }
                            }
                        }
                    )
                }
            }

            if (group.isCreator) {
                item {
                    IndividualActionCard(
                        icon = Icons.Outlined.DeleteOutline,
                        title = "Delete Group",
                        subtitle = "Delete this group for everyone",
                        tint = ChatPalette.Crimson,
                        onClick = { showDeleteDialog = true }
                    )
                }
            } else if (group.isMember) {
                item {
                    IndividualActionCard(
                        icon = Icons.Outlined.ExitToApp,
                        title = "Leave Group",
                        subtitle = "Leave this group conversation",
                        tint = ChatPalette.Crimson,
                        onClick = { showDeleteDialog = true }
                    )
                }
            }
            // Non-members get no leave/delete action; joining happens from
            // the group thread (public) or an admin invite (private).

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = Color.White,
            title = {
                Text(
                    if (group.isCreator) "Delete Group?" else "Leave Group?",
                    fontWeight = FontWeight.SemiBold,
                    color = ChatPalette.TextPrimary
                )
            },
            text = {
                Text(
                    if (group.isCreator) "Are you sure you want to delete ${group.name} for everyone?"
                    else "Are you sure you want to leave ${group.name}?",
                    color = ChatPalette.TextSecondary
                )
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Cancel", color = ChatPalette.TextSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    scope.launch {
                        val res = if (group.isCreator) {
                            repository.deleteGroup(group.id)
                        } else {
                            repository.leaveGroup(group.id)
                        }
                        if (res.isSuccess) {
                            onGroupDeleted()
                        } else {
                            snackbarHostState.showSnackbar(
                                res.exceptionOrNull()?.message ?: "Could not complete that action"
                            )
                        }
                    }
                }) {
                    Text(
                        if (group.isCreator) "Delete Group" else "Leave Group",
                        color = ChatPalette.Crimson,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
    }
}

// endregion

// region Shared Compact Components

@Composable
private fun IndividualSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = ChatPalette.TextSecondary,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(top = 6.dp, start = 2.dp)
    )
}

@Composable
private fun IndividualDropdownCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selectedLabel: String,
    options: List<String>,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.8.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
            ) {
                Icon(icon, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(21.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                    Text(subtitle, fontSize = 11.5.sp, color = ChatPalette.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = ChatPalette.EmeraldSoft,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.7.dp, ChatPalette.EmeraldBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(selectedLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = ChatPalette.Emerald)
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = ChatPalette.Emerald,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    options.forEach { opt ->
                        val isSelected = opt == selectedLabel
                        Surface(
                            color = if (isSelected) ChatPalette.EmeraldSoft else ChatPalette.SurfaceMuted,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.7.dp, if (isSelected) ChatPalette.Emerald else ChatPalette.Divider),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    onSelect(opt)
                                    expanded = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    opt,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) ChatPalette.Emerald else ChatPalette.TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(17.dp))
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
private fun IndividualToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.8.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = ChatPalette.Emerald, modifier = Modifier.size(21.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ChatPalette.TextPrimary)
                Text(subtitle, fontSize = 11.5.sp, color = ChatPalette.TextSecondary)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = ChatPalette.Emerald
                )
            )
        }
    }
}

@Composable
private fun IndividualActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.White,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.8.dp, ChatPalette.Divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(14.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = tint)
                Text(subtitle, fontSize = 11.5.sp, color = ChatPalette.TextSecondary)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = ChatPalette.TextMuted, modifier = Modifier.size(20.dp))
        }
    }
}

// endregion
