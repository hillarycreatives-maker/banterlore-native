package com.banterlore.app.notifications

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.banterlore.app.utils.formatRelativeTime
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeNotificationsScreen(
    repository: SupabaseNotificationsRepository,
    initialShowVerificationModal: Boolean = false,
    initialShowRecoveryDialog: Boolean = false,
    onBack: () -> Unit,
    onOpenAction: (String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var uiState by remember { mutableStateOf<NotificationsUiState>(NotificationsUiState.Loading) }
    var activeTab by remember { mutableStateOf(NotificationTab.ALERTS) }
    var isRefreshing by remember { mutableStateOf(false) }

    var menuTarget by remember { mutableStateOf<NativeNotificationItem?>(null) }
    var showMutesDialog by remember { mutableStateOf(false) }
    var showVerifyModal by remember { mutableStateOf(initialShowVerificationModal) }
    var showRecoveryDialog by remember { mutableStateOf(initialShowRecoveryDialog) }

    var replyTargetId by remember { mutableStateOf<String?>(null) }
    var replyDraft by remember { mutableStateOf("") }
    var replySending by remember { mutableStateOf(false) }

    var notificationsEnabled by remember {
        mutableStateOf(
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsEnabled = granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (notificationsEnabled) {
            runCatching { com.banterlore.app.BanterLoreMessagingService.syncStoredTokenAsync(context) }
        }
    }

    fun refresh(silent: Boolean = false) {
        scope.launch {
            if (silent) isRefreshing = true else uiState = NotificationsUiState.Loading
            repository.loadAll().fold(
                onSuccess = { uiState = it },
                onFailure = {
                    if (silent) {
                        snackbarHostState.showSnackbar(it.message ?: "Could not sync alerts")
                    } else {
                        uiState = NotificationsUiState.Error(it.message ?: "Could not load alerts")
                    }
                }
            )
            isRefreshing = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val ready = uiState as? NotificationsUiState.Ready
    val alertsUnread = ready?.alerts?.count { !it.isRead } ?: 0
    val followersUnread = ready?.followers?.count { !it.isRead } ?: 0
    val totalUnread = alertsUnread + followersUnread

    val activeUid = remember(ready) {
        com.banterlore.app.upload.SupabaseClient.currentUserId?.trim().orEmpty()
    }

    LaunchedEffect(ready, totalUnread, activeUid) {
        if (ready != null && activeUid.isNotBlank()) {
            runCatching {
                context.getSharedPreferences("banterlore_native_alerts_v2", android.content.Context.MODE_PRIVATE)
                    .edit()
                    .putInt("last_alerts_unread_count_$activeUid", totalUnread)
                    .apply()
                context.sendBroadcast(
                    Intent("com.banterlore.app.ALERTS_BADGE_UPDATED")
                        .setPackage(context.packageName)
                        .putExtra("count", totalUnread)
                        .putExtra("user_id", activeUid)
                )
            }
        }
    }

    Scaffold(
        containerColor = AlertPalette.Canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.background(AlertPalette.Canvas)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AlertPalette.Canvas),
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("notifications_back_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Alerts",
                                tint = AlertPalette.TextPrimary
                            )
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "ALERTS",
                                color = AlertPalette.TextPrimary,
                                fontWeight = FontWeight.Medium,
                                fontSize = 18.sp,
                                letterSpacing = 0.6.sp
                            )
                            if (totalUnread > 0) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = AlertPalette.Red,
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("alerts_unread_counter")
                                ) {
                                    Text(
                                        text = if (totalUnread > 99) "99+" else totalUnread.toString(),
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showMutesDialog = true },
                            modifier = Modifier.testTag("manage_muted_button")
                        ) {
                            Icon(
                                Icons.Filled.NotificationsOff,
                                contentDescription = "Manage muted notifications",
                                tint = AlertPalette.TextPrimary
                            )
                        }
                        if (totalUnread > 0 && ready != null) {
                            IconButton(
                                onClick = {
                                    val all = ready.alerts + ready.followers
                                    uiState = ready.copy(
                                        alerts = ready.alerts.map { it.copy(isRead = true) },
                                        followers = ready.followers.map { it.copy(isRead = true) }
                                    )
                                    scope.launch {
                                        repository.markAllRead(all).fold(
                                            onSuccess = { snackbarHostState.showSnackbar("All notifications marked read") },
                                            onFailure = { snackbarHostState.showSnackbar(it.message ?: "Sync failed") }
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("notifications_mark_all_read")
                            ) {
                                Icon(
                                    Icons.Filled.DoneAll,
                                    contentDescription = "Mark all read",
                                    tint = AlertPalette.Red
                                )
                            }
                        }
                    }
                )

                // Separate Alerts & Followers Tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NotificationTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        val badge = if (tab == NotificationTab.ALERTS) alertsUnread else followersUnread
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clickable { activeTab = tab }
                                .testTag("notifications_tab_${tab.name.lowercase()}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = tab.label,
                                    color = if (selected) AlertPalette.TextPrimary else AlertPalette.TextSecondary,
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                                if (badge > 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Surface(color = AlertPalette.Red, shape = CircleShape) {
                                        Text(
                                            text = if (badge > 99) "99+" else badge.toString(),
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .background(if (selected) AlertPalette.Red else Color.Transparent)
                            )
                        }
                    }
                }
                HorizontalDivider(color = AlertPalette.Border)
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
        ) {
            if (!notificationsEnabled) {
                Surface(
                    color = AlertPalette.UnreadBg,
                    border = BorderStroke(0.6.dp, AlertPalette.Red.copy(alpha = 0.25f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = AlertPalette.Red,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Turn on push alerts",
                                color = AlertPalette.TextPrimary,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp
                            )
                            Text(
                                "Get DMs, follows & live alerts even when closed.",
                                color = AlertPalette.TextSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                        TextButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 33 &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    runCatching {
                                        val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        }
                                        context.startActivity(i)
                                    }
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("enable_push_notifications_button")
                        ) {
                            Text("Enable", color = AlertPalette.Red, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            when (val state = uiState) {
                is NotificationsUiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = AlertPalette.Red)
                            Spacer(Modifier.height(10.dp))
                            Text("Syncing your lore...", color = AlertPalette.TextSecondary, fontSize = 13.sp)
                        }
                    }
                }
                is NotificationsUiState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(Icons.Filled.CloudOff, contentDescription = null, tint = AlertPalette.Red, modifier = Modifier.size(40.dp))
                            Spacer(Modifier.height(10.dp))
                            Text(state.message, color = AlertPalette.TextPrimary, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { refresh() },
                                colors = ButtonDefaults.buttonColors(containerColor = AlertPalette.Red, contentColor = Color.White),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text("Retry") }
                        }
                    }
                }
                is NotificationsUiState.Ready -> {
                    val displayed = if (activeTab == NotificationTab.ALERTS) state.alerts else state.followers
                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = { refresh(silent = true) },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (displayed.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(
                                        modifier = Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .background(AlertPalette.ChipBg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            if (activeTab == NotificationTab.FOLLOWERS) Icons.Filled.PersonAdd else Icons.Filled.NotificationsNone,
                                            contentDescription = null,
                                            tint = AlertPalette.TextSecondary,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        "Silence in the realm",
                                        color = AlertPalette.TextPrimary,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 17.sp
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        if (activeTab == NotificationTab.FOLLOWERS)
                                            "New followers and friend connections will appear here."
                                        else
                                            "Likes, comments, replies, reposts, live alerts, and account updates appear here.",
                                        color = AlertPalette.TextSecondary,
                                        fontSize = 13.sp,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 6.dp)
                            ) {
                                items(displayed, key = { it.id }) { notif ->
                                    NotificationRowCard(
                                        item = notif,
                                        isReplyOpen = replyTargetId == notif.id,
                                        replyDraft = if (replyTargetId == notif.id) replyDraft else "",
                                        replySending = replySending,
                                        onTap = {
                                            if (!notif.isRead) {
                                                updateItemRead(uiState, notif.id) { uiState = it }
                                                scope.launch { repository.markSingleRead(notif) }
                                            }
                                            when {
                                                notif.actionUrl?.contains("verification-badge-details") == true -> showVerifyModal = true
                                                notif.actionUrl?.contains("open-recovery-phone") == true -> showRecoveryDialog = true
                                                else -> onOpenAction(notif.actionUrl)
                                            }
                                        },
                                        onOpenMenu = { menuTarget = notif },
                                        onToggleReply = {
                                            if (replyTargetId == notif.id) {
                                                replyTargetId = null
                                                replyDraft = ""
                                            } else {
                                                replyTargetId = notif.id
                                                replyDraft = ""
                                            }
                                        },
                                        onReplyDraftChange = { replyDraft = it },
                                        onSendReply = {
                                            if (replyDraft.isBlank()) {
                                                scope.launch { snackbarHostState.showSnackbar("Write a reply first") }
                                                return@NotificationRowCard
                                            }
                                            replySending = true
                                            val textToSend = replyDraft
                                            scope.launch {
                                                repository.replyToComment(notif, textToSend).fold(
                                                    onSuccess = {
                                                        replySending = false
                                                        replyTargetId = null
                                                        replyDraft = ""
                                                        markItemReplied(uiState, notif.id) { uiState = it }
                                                        snackbarHostState.showSnackbar("Reply sent")
                                                    },
                                                    onFailure = {
                                                        replySending = false
                                                        snackbarHostState.showSnackbar(it.message ?: "Could not post reply")
                                                    }
                                                )
                                            }
                                        },
                                        onToggleFollowBack = {
                                            val actor = notif.actorId ?: return@NotificationRowCard
                                            val wasFollowing = notif.isFollowingBack
                                            updateFollowState(uiState, actor, !wasFollowing) { uiState = it }
                                            scope.launch {
                                                repository.toggleFollowBack(actor, wasFollowing).fold(
                                                    onSuccess = { nowFollowing ->
                                                        snackbarHostState.showSnackbar(
                                                            if (nowFollowing) "Following back!" else "Unfollowed"
                                                        )
                                                    },
                                                    onFailure = {
                                                        updateFollowState(uiState, actor, wasFollowing) { uiState = it }
                                                        snackbarHostState.showSnackbar(it.message ?: "Action failed")
                                                    }
                                                )
                                            }
                                        }
                                    )
                                    HorizontalDivider(color = AlertPalette.Border.copy(alpha = 0.7f))
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }

    menuTarget?.let { target ->
        NotificationPreferencesSheet(
            item = target,
            onDismiss = { menuTarget = null },
            onMute = { muteType, targetId, reason ->
                menuTarget = null
                scope.launch {
                    repository.muteTarget(muteType, targetId, reason).fold(
                        onSuccess = {
                            snackbarHostState.showSnackbar("Muted $reason")
                            refresh(silent = true)
                        },
                        onFailure = { snackbarHostState.showSnackbar(it.message ?: "Could not mute") }
                    )
                }
            },
            onRemove = {
                menuTarget = null
                removeItemLocally(uiState, target.id) { uiState = it }
                scope.launch {
                    repository.hideNotification(target)
                    snackbarHostState.showSnackbar("Notification removed")
                }
            }
        )
    }

    if (showMutesDialog && ready != null) {
        MutedNotificationsDialog(
            mutes = ready.mutes,
            onUnmute = { mute ->
                scope.launch {
                    repository.unmuteTarget(mute.muteType, mute.targetId).fold(
                        onSuccess = {
                            snackbarHostState.showSnackbar("Notifications turned back on")
                            refresh(silent = true)
                        },
                        onFailure = { snackbarHostState.showSnackbar(it.message ?: "Could not unmute") }
                    )
                }
            },
            onDismiss = { showMutesDialog = false }
        )
    }

    if (showVerifyModal) {
        VerificationCongratsDialog(onDismiss = { showVerifyModal = false })
    }

    if (showRecoveryDialog) {
        RecoveryPhoneDialog(
            onSave = { phone ->
                scope.launch {
                    repository.saveRecoveryPhone(phone).fold(
                        onSuccess = {
                            showRecoveryDialog = false
                            snackbarHostState.showSnackbar("Recovery phone saved!")
                        },
                        onFailure = { snackbarHostState.showSnackbar(it.message ?: "Could not save phone") }
                    )
                }
            },
            onDismiss = { showRecoveryDialog = false }
        )
    }
}

@Composable
private fun NotificationRowCard(
    item: NativeNotificationItem,
    isReplyOpen: Boolean,
    replyDraft: String,
    replySending: Boolean,
    onTap: () -> Unit,
    onOpenMenu: () -> Unit,
    onToggleReply: () -> Unit,
    onReplyDraftChange: (String) -> Unit,
    onSendReply: () -> Unit,
    onToggleFollowBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (item.isRead) AlertPalette.Canvas else AlertPalette.UnreadBg)
            .clickable(onClick = onTap)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("notification_item_${item.id}")
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .padding(top = 18.dp, end = 6.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (item.isRead) Color.Transparent else AlertPalette.Red)
            )

            // Sender avatar with initials fallback
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (item.category == NotificationCategory.LIVE) AlertPalette.RedSoft else AlertPalette.ChipBg),
                contentAlignment = Alignment.Center
            ) {
                if (!item.actorAvatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.actorAvatarUrl,
                        contentDescription = item.actorName ?: item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val initials = (item.actorName ?: item.title).take(1).uppercase()
                    Text(
                        text = initials,
                        color = if (item.category == NotificationCategory.LIVE) AlertPalette.Red else AlertPalette.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.title,
                        color = AlertPalette.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (item.actorVerified) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Filled.Verified,
                            contentDescription = "Verified",
                            tint = AlertPalette.Verified,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    if (item.category == NotificationCategory.LIVE) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            color = if (item.isLiveNow) AlertPalette.Red else AlertPalette.ChipBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = if (item.isLiveNow) "LIVE NOW" else "was live",
                                color = if (item.isLiveNow) Color.White else AlertPalette.TextSecondary,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                if (item.message.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.message,
                        color = AlertPalette.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = formatRelativeTime(item.createdAt),
                        color = AlertPalette.TextSecondary,
                        fontSize = 11.5.sp
                    )
                    if (!item.isRead) {
                        Text(
                            text = "Tap to read",
                            color = AlertPalette.Red,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp
                        )
                    }
                    if (item.canReplyInline) {
                        TextButton(
                            onClick = onToggleReply,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 48.dp)
                                .testTag("reply_inline_button_${item.id}")
                        ) {
                            Text(
                                text = if (item.repliedOnce) "Reply again" else "Reply",
                                color = AlertPalette.Red,
                                fontWeight = FontWeight.Medium,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            if (item.category == NotificationCategory.FOLLOW && !item.actorId.isNullOrBlank()) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(onClick = onToggleFollowBack)
                        .testTag("follow_back_button_${item.actorId}"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = if (item.isFollowingBack) AlertPalette.ChipBg else AlertPalette.Red,
                        shape = RoundedCornerShape(15.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (item.isFollowingBack) "Following" else "Follow Back",
                                color = if (item.isFollowingBack) AlertPalette.TextPrimary else Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            } else if (!item.previewImageUrl.isNullOrBlank()) {
                Spacer(Modifier.width(8.dp))
                AsyncImage(
                    model = item.previewImageUrl,
                    contentDescription = "Post preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AlertPalette.ChipBg)
                )
            }

            IconButton(
                onClick = onOpenMenu,
                modifier = Modifier.testTag("notification_menu_${item.id}")
            ) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "Notification options for ${item.title}",
                    tint = AlertPalette.TextSecondary
                )
            }
        }

        AnimatedVisibility(
            visible = isReplyOpen,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 56.dp, top = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = replyDraft,
                    onValueChange = onReplyDraftChange,
                    placeholder = { Text("Write a reply...", fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlertPalette.Red,
                        unfocusedBorderColor = AlertPalette.Border,
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inline_reply_input_${item.id}")
                )
                IconButton(
                    onClick = onSendReply,
                    enabled = !replySending && replyDraft.isNotBlank(),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (replyDraft.isNotBlank()) AlertPalette.Red else AlertPalette.ChipBg)
                        .testTag("inline_reply_send_${item.id}")
                ) {
                    if (replySending) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                    } else {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send reply",
                            tint = if (replyDraft.isNotBlank()) Color.White else AlertPalette.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun updateItemRead(current: NotificationsUiState, id: String, apply: (NotificationsUiState) -> Unit) {
    val r = current as? NotificationsUiState.Ready ?: return
    apply(
        r.copy(
            alerts = r.alerts.map { if (it.id == id) it.copy(isRead = true) else it },
            followers = r.followers.map { if (it.id == id) it.copy(isRead = true) else it }
        )
    )
}

private fun markItemReplied(current: NotificationsUiState, id: String, apply: (NotificationsUiState) -> Unit) {
    val r = current as? NotificationsUiState.Ready ?: return
    apply(
        r.copy(
            alerts = r.alerts.map { if (it.id == id) it.copy(isRead = true, repliedOnce = true) else it }
        )
    )
}

private fun updateFollowState(current: NotificationsUiState, actorId: String, following: Boolean, apply: (NotificationsUiState) -> Unit) {
    val r = current as? NotificationsUiState.Ready ?: return
    apply(
        r.copy(
            followers = r.followers.map { if (it.actorId == actorId) it.copy(isFollowingBack = following) else it }
        )
    )
}

private fun removeItemLocally(current: NotificationsUiState, id: String, apply: (NotificationsUiState) -> Unit) {
    val r = current as? NotificationsUiState.Ready ?: return
    apply(
        r.copy(
            alerts = r.alerts.filterNot { it.id == id },
            followers = r.followers.filterNot { it.id == id }
        )
    )
}
