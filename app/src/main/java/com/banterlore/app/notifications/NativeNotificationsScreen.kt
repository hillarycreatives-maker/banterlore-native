package com.banterlore.app.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.banterlore.app.NotificationHelper
import com.banterlore.app.R
import com.banterlore.app.utils.LocalBanterPalette
import com.banterlore.app.utils.PlusJakartaFontFamily
import com.banterlore.app.utils.VerifiedCheckIcon
import com.banterlore.app.utils.formatRelativeTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NativeNotificationsScreen(
    repository: SupabaseNotificationsRepository,
    initialDetailId: String? = null,
    initialDetailCta: String? = null,
    initialShowVerificationModal: Boolean = false,
    initialShowRecoveryDialog: Boolean = false,
    onBack: () -> Unit,
    onOpenAction: (String?) -> Unit,
    onOpenLiveItem: suspend (NativeNotificationItem) -> Unit = { item -> onOpenAction(item.actionUrl) }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val palette = LocalBanterPalette.current
    val snackbarHostState = remember { SnackbarHostState() }

    // Cache-first: reopening the center paints instantly, refresh runs behind it.
    var uiState by remember {
        mutableStateOf<NotificationsUiState>(
            repository.loadCached() ?: NotificationsUiState.Loading
        )
    }
    var pageLimit by remember { mutableStateOf(60) }
    var visibleCount by remember { mutableStateOf(30) }
    var activeTab by remember { mutableStateOf(NotificationTab.ACTIVITY) }
    var isRefreshing by remember { mutableStateOf(false) }

    var menuTarget by remember { mutableStateOf<NativeNotificationItem?>(null) }
    var showMutesDialog by remember { mutableStateOf(false) }
    var showVerifyModal by remember { mutableStateOf(initialShowVerificationModal) }
    var showRecoveryDialog by remember { mutableStateOf(initialShowRecoveryDialog) }
    var detailNotice by remember { mutableStateOf<OfficialNoticeDetail?>(null) }
    var handledInitialDetail by remember { mutableStateOf(false) }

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
            // Never blank a cached/ready list back to a loading screen.
            if (silent || uiState is NotificationsUiState.Ready) isRefreshing = true
            else uiState = NotificationsUiState.Loading
            repository.loadAll(pageLimit).fold(
                onSuccess = { loaded ->
                    uiState = loaded
                    if (!handledInitialDetail && !initialDetailId.isNullOrBlank()) {
                        handledInitialDetail = true
                        val found = repository.findOfficialNoticeById(
                            loaded.activity + loaded.followers,
                            initialDetailId,
                            initialDetailCta
                        )
                        if (found != null) detailNotice = found
                    }
                },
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

    LaunchedEffect(Unit) {
        if (!initialDetailId.isNullOrBlank()) {
            val quickFound = repository.findOfficialNoticeById(emptyList(), initialDetailId, initialDetailCta)
            if (quickFound != null) {
                handledInitialDetail = true
                detailNotice = quickFound
            }
        }
        refresh(silent = uiState is NotificationsUiState.Ready)
    }

    // Auto-refresh when returning to screen or when a new push notification is stored locally
    DisposableEffect(lifecycleOwner) {
        val notifPrefs = context.getSharedPreferences(NotificationHelper.PREFS_NOTIFICATIONS, Context.MODE_PRIVATE)
        var pendingDebounce = false
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == NotificationHelper.KEY_STORED_NOTIFS && !pendingDebounce) {
                pendingDebounce = true
                scope.launch {
                    delay(450L)
                    pendingDebounce = false
                    refresh(silent = true)
                }
            }
        }
        notifPrefs.registerOnSharedPreferenceChangeListener(prefListener)

        var lastResumeAt = System.currentTimeMillis()
        val lifecycleObs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                    (Build.VERSION.SDK_INT < 33 ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                val now = System.currentTimeMillis()
                if (now - lastResumeAt > 15_000L) {
                    lastResumeAt = now
                    refresh(silent = true)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObs)

        onDispose {
            notifPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObs)
        }
    }

    val ready = uiState as? NotificationsUiState.Ready
    val activityUnread = ready?.activity?.count { !it.isRead } ?: 0
    val followersUnread = ready?.followers?.count { !it.isRead } ?: 0
    val totalUnread = activityUnread + followersUnread
    val activeMuteCount = ready?.mutes?.size ?: 0

    val activeUid = remember(ready) {
        com.banterlore.app.upload.SupabaseClient.currentUserId?.trim().orEmpty()
    }

    fun broadcastUnreadBadge(count: Int) {
        if (activeUid.isBlank()) return
        runCatching {
            context.getSharedPreferences("banterlore_native_alerts_v2", Context.MODE_PRIVATE)
                .edit()
                .putInt("last_alerts_unread_count_$activeUid", count)
                .apply()
            context.sendBroadcast(
                Intent("com.banterlore.app.ALERTS_BADGE_UPDATED")
                    .setPackage(context.packageName)
                    .putExtra("count", count)
                    .putExtra("user_id", activeUid)
            )
        }
    }

    LaunchedEffect(ready, totalUnread, activeUid) {
        if (ready != null) {
            broadcastUnreadBadge(totalUnread)
        }
    }

    // Flush read state when leaving Notifications Center (matches Notifications-Dy8v7Rjy.js flushAllRead on exit)
    val latestReadyRef = rememberUpdatedState(ready)
    fun flushAndExit() {
        val current = latestReadyRef.value
        if (current != null) {
            val all = current.activity + current.followers
            if (all.any { !it.isRead }) {
                broadcastUnreadBadge(0)
                // Repository-owned scope: this screen is about to be disposed,
                // which would cancel a composition-scope launch mid-flush.
                repository.markAllReadAsync(all)
            }
        }
        onBack()
    }

    BackHandler(enabled = true) {
        if (detailNotice != null) {
            detailNotice = null
        } else {
            flushAndExit()
        }
    }

    val activeDetail = detailNotice
    if (activeDetail != null) {
        OfficialNoticeDetailScreen(
            detail = activeDetail,
            onOpenCta = { target ->
                detailNotice = null
                onOpenAction(target)
            },
            onBackToAlerts = { detailNotice = null }
        )
        return
    }

    Scaffold(
        containerColor = palette.bg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.background(palette.bg)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.bg),
                    navigationIcon = {
                        IconButton(
                            onClick = { flushAndExit() },
                            modifier = Modifier.testTag("notifications_back_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to feed",
                                tint = palette.text
                            )
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "ALERTS",
                                color = palette.primary,
                                fontFamily = PlusJakartaFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 18.sp,
                                letterSpacing = 0.6.sp
                            )
                            if (totalUnread > 0) {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = palette.primary,
                                    shape = CircleShape,
                                    modifier = Modifier.testTag("alerts_unread_counter")
                                ) {
                                    Text(
                                        text = if (totalUnread > 99) "99+" else totalUnread.toString(),
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        // Exact pre-native "Muted [count]" pill button with 48dp accessible touch target
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { showMutesDialog = true }
                                .padding(horizontal = 4.dp)
                                .testTag("manage_muted_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                color = Color.Transparent,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(0.8.dp, palette.border)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "MUTED",
                                        color = palette.muted,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.7.sp
                                    )
                                    if (activeMuteCount > 0) {
                                        Surface(
                                            color = palette.primarySoft,
                                            shape = CircleShape
                                        ) {
                                            Text(
                                                text = activeMuteCount.toString(),
                                                color = palette.primary,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (totalUnread > 0 && ready != null) {
                            IconButton(
                                onClick = {
                                    val all = ready.activity + ready.followers
                                    uiState = ready.copy(
                                        activity = ready.activity.map { it.copy(isRead = true) },
                                        followers = ready.followers.map { it.copy(isRead = true) }
                                    )
                                    broadcastUnreadBadge(0)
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
                                    tint = palette.primary
                                )
                            }
                        }
                    }
                )

                // Exact pre-native Activity & Followers tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NotificationTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        val badge = if (tab == NotificationTab.ACTIVITY) activityUnread else followersUnread
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clickable { activeTab = tab; visibleCount = 30 }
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
                                    text = tab.label.uppercase(),
                                    color = if (selected) palette.primary else palette.muted,
                                    fontFamily = PlusJakartaFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.5.sp,
                                    letterSpacing = 1.sp
                                )
                                if (badge > 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Surface(color = palette.primary, shape = CircleShape) {
                                        Text(
                                            text = if (badge > 99) "99+" else badge.toString(),
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .background(if (selected) palette.primary else Color.Transparent)
                            )
                        }
                    }
                }
                HorizontalDivider(color = palette.border)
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
                        color = palette.primarySoft,
                        border = BorderStroke(0.6.dp, palette.primary.copy(alpha = 0.28f)),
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
                                tint = palette.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Turn on push alerts",
                                    color = palette.text,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                                Text(
                                    "Get DMs, follows & live alerts even when closed.",
                                    color = palette.muted,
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
                                Text("Enable", color = palette.primary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                when (val state = uiState) {
                    is NotificationsUiState.Loading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = palette.primary)
                            }
                        }
                    }
                    is NotificationsUiState.Error -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Icon(Icons.Filled.CloudOff, contentDescription = null, tint = palette.primary, modifier = Modifier.size(34.dp))
                                Spacer(Modifier.height(10.dp))
                                Text(state.message, color = palette.text, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = { refresh() },
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = Color.White),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("Retry") }
                            }
                        }
                    }
                    is NotificationsUiState.Ready -> {
                        val displayed = if (activeTab == NotificationTab.ACTIVITY) state.activity else state.followers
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
                                                .background(palette.surface),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                if (activeTab == NotificationTab.FOLLOWERS) Icons.Filled.PersonAdd else Icons.Filled.NotificationsNone,
                                                contentDescription = null,
                                                tint = palette.muted,
                                                modifier = Modifier.size(30.dp)
                                            )
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        Text(
                                            text = "SILENCE IN THE REALM",
                                            color = palette.text,
                                            fontFamily = PlusJakartaFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            letterSpacing = 0.9.sp
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = if (activeTab == NotificationTab.FOLLOWERS)
                                                "No new followers yet. Your saga continues..."
                                            else
                                                "No recent scrolls to display. Your saga continues...",
                                            color = palette.muted,
                                            fontSize = 12.5.sp,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 18.sp
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(vertical = 4.dp)
                                ) {
                                    items(displayed.take(visibleCount), key = { it.id }) { notif ->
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
                                                    notif.isOfficialNotice -> {
                                                        detailNotice = OfficialNoticeDetail(
                                                            id = notif.id,
                                                            title = notif.title,
                                                            message = notif.message,
                                                            createdAt = notif.createdAt,
                                                            actionUrl = notif.actionUrl,
                                                            isVerification = notif.isVerificationNotice
                                                        )
                                                    }
                                                    notif.category == NotificationCategory.LIVE -> {
                                                        scope.launch { onOpenLiveItem(notif) }
                                                    }
                                                    notif.actionUrl?.contains("verification-badge-details") == true -> showVerifyModal = true
                                                    notif.actionUrl?.contains("open-recovery-phone") == true -> showRecoveryDialog = true
                                                    !notif.postId.isNullOrBlank() && notif.targetType == "story" -> {
                                                        onOpenAction("/comic/${notif.postId}")
                                                    }
                                                    !notif.postId.isNullOrBlank() && (notif.targetType == "post" || notif.targetType == "song") -> {
                                                        val isCmt = notif.category == NotificationCategory.COMMENT ||
                                                            notif.category == NotificationCategory.COMMENT_REPLY ||
                                                            notif.category == NotificationCategory.COMMENT_LIKE ||
                                                            !notif.commentId.isNullOrBlank()
                                                        val cidQs = notif.commentId?.let { "&comment=$it" }.orEmpty()
                                                        val openQs = if (isCmt) "&openComments=1" else ""
                                                        onOpenAction("/post/${notif.postId}?type=${notif.targetType}$cidQs$openQs")
                                                    }
                                                    (notif.category == NotificationCategory.FOLLOW || notif.category == NotificationCategory.CONTACT) &&
                                                        !notif.actorId.isNullOrBlank() -> {
                                                        onOpenAction("/user/${notif.actorId}")
                                                    }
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
                                                        onSuccess = { savedText ->
                                                            replySending = false
                                                            replyTargetId = null
                                                            replyDraft = ""
                                                            markItemReplied(uiState, notif.id, savedText) { uiState = it }
                                                            snackbarHostState.showSnackbar("Reply posted")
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
                                        HorizontalDivider(color = palette.border.copy(alpha = 0.65f))
                                    }
                                    if (visibleCount < displayed.size || (pageLimit < 200 && displayed.size >= 30)) {
                                        item(key = "notifications_load_more") {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(16.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                TextButton(
                                                    onClick = {
                                                        if (visibleCount < displayed.size) {
                                                            visibleCount += 30
                                                        }
                                                        if (visibleCount >= displayed.size && pageLimit < 200) {
                                                            pageLimit = (pageLimit + 60).coerceAtMost(200)
                                                            refresh(silent = true)
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("notifications_load_more")
                                                ) {
                                                    Text(
                                                        if (isRefreshing) "Loading..." else "Load more",
                                                        color = palette.primary,
                                                        fontWeight = FontWeight.SemiBold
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
    }

    menuTarget?.let { target ->
        NotificationPreferencesSheet(
            item = target,
            onDismiss = { menuTarget = null },
            onMute = { muteType, targetId, reason ->
                menuTarget = null
                removeItemLocally(uiState, target.id) { uiState = it }
                scope.launch {
                    repository.muteTarget(muteType, targetId, reason, itemToDismiss = target).fold(
                        onSuccess = {
                            snackbarHostState.showSnackbar("Turned off: $reason")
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
    val palette = LocalBanterPalette.current
    val infiniteTransition = rememberInfiniteTransition(label = "live_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(animation = tween(750), repeatMode = RepeatMode.Reverse),
        label = "pulse_alpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(if (item.isRead) palette.bg else palette.primarySoft)
            .clickable(onClick = onTap)
            .testTag("notification_item_${item.id}")
    ) {
        // Left 4dp crimson bar when unread (matching border-l-4 border-l-primary in Notifications-Dy8v7Rjy.js)
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(if (item.isRead) Color.Transparent else palette.primary)
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                // Avatar with BanterLore logo for official notices, network photo, or initial
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(40.dp)
                        .clip(CircleShape)
                        .border(1.dp, palette.primary.copy(alpha = 0.25f), CircleShape)
                        .background(if (item.category == NotificationCategory.LIVE) palette.primarySoft else palette.surface),
                    contentAlignment = Alignment.Center
                ) {
                    if (item.isOfficialNotice) {
                        Image(
                            painter = painterResource(id = R.drawable.banterlore_logo),
                            contentDescription = "BanterLore Official",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (!item.actorAvatarUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.actorAvatarUrl,
                            contentDescription = item.actorName ?: item.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        val initials = (item.primaryActorName ?: item.actorName ?: item.title).take(1).uppercase()
                        Text(
                            text = initials,
                            color = palette.primary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                Column(Modifier.weight(1f)) {
                    // Header line: Bold actor(s) + optional verified icon + action suffix
                    val inlineContent = mapOf(
                        "verified_badge" to InlineTextContent(
                            Placeholder(
                                width = 16.sp,
                                height = 16.sp,
                                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
                            )
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                VerifiedCheckIcon(size = 13.dp)
                            }
                        }
                    )
                    val annotatedHeader = buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = palette.text)) {
                            append(item.headerActorPart.ifBlank { item.title })
                        }
                        if (item.actorVerified) {
                            append(" ")
                            appendInlineContent("verified_badge", "[verified]")
                        }
                        if (!item.isOfficialNotice && item.suffixText.isNotBlank()) {
                            withStyle(
                                SpanStyle(
                                    fontWeight = if (item.isRead) FontWeight.Normal else FontWeight.Medium,
                                    color = if (item.isRead) palette.muted else palette.text
                                )
                            ) {
                                append(item.suffixText)
                            }
                        }
                    }

                    Text(
                        text = annotatedHeader,
                        inlineContent = inlineContent,
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp
                    )

                    if (item.isOfficialNotice) {
                        Text(
                            text = "Tap to read",
                            color = palette.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    // Quoted comment box for COMMENT / COMMENT_REPLY
                    if ((item.category == NotificationCategory.COMMENT || item.category == NotificationCategory.COMMENT_REPLY) &&
                        !item.commentText.isNullOrBlank()
                    ) {
                        Surface(
                            color = palette.surface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.6.dp, palette.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                        ) {
                            Text(
                                text = "\"${item.commentText}\"",
                                color = palette.text,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    // Metadata row: timestamp, category / LIVE NOW pill, Reply toggle, Replied badge, UNREAD / Read
                    Spacer(Modifier.height(6.dp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = formatRelativeTime(item.createdAt).uppercase(),
                            color = palette.muted,
                            fontSize = 10.sp,
                            letterSpacing = 0.4.sp,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )

                        val isLive = item.category == NotificationCategory.LIVE
                        Surface(
                            color = if (isLive && item.isLiveNow) Color(0xFFDC2626) else palette.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                            modifier = (if (isLive && item.isLiveNow) Modifier.alpha(pulseAlpha) else Modifier)
                                .align(Alignment.CenterVertically)
                        ) {
                            Text(
                                text = when {
                                    isLive && item.isLiveNow -> "LIVE NOW"
                                    isLive -> "ENDED"
                                    else -> item.category.label.uppercase()
                                },
                                color = if (isLive && item.isLiveNow) Color.White else palette.muted,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.4.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        if (item.canReplyInline) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = onToggleReply)
                                    .testTag("reply_inline_button_${item.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    color = palette.primarySoft,
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isReplyOpen -> "Cancel"
                                            item.repliedOnce -> "Reply again"
                                            else -> "Reply"
                                        },
                                        color = palette.primary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (!item.replyPreviewText.isNullOrBlank()) {
                            Text(
                                text = "Replied: \"${item.replyPreviewText.take(40)}\"",
                                color = Color(0xFF16A34A),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        }

                        if (!item.isRead) {
                            Surface(
                                color = palette.primary,
                                shape = RoundedCornerShape(5.dp),
                                modifier = Modifier.align(Alignment.CenterVertically)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(Color.White)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "UNREAD",
                                        color = Color.White,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 0.5.sp
                                    )
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            ) {
                                Icon(
                                    Icons.Filled.DoneAll,
                                    contentDescription = "Read",
                                    tint = palette.muted.copy(alpha = 0.7f),
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(2.dp))
                                Text(
                                    text = "READ",
                                    color = palette.muted.copy(alpha = 0.7f),
                                    fontSize = 9.sp,
                                    letterSpacing = 0.4.sp
                                )
                            }
                        }
                    }
                }

                // Right-side preview tile OR Follow Back button
                if (item.category == NotificationCategory.FOLLOW && !item.actorId.isNullOrBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = onToggleFollowBack)
                            .testTag("follow_back_button_${item.actorId}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = if (item.isFollowingBack) palette.surfaceVariant else palette.primary,
                            shape = RoundedCornerShape(15.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (item.isFollowingBack) "Following" else "Follow Back",
                                    color = if (item.isFollowingBack) palette.text else Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                } else if (!item.previewImageUrl.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.surfaceVariant)
                    ) {
                        AsyncImage(
                            model = item.previewImageUrl,
                            contentDescription = "Notification post preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (item.previewIsVideo) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(4.dp)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.6f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = "Video post",
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                } else if (!item.previewCaption.isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = palette.surface,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(0.6.dp, palette.border),
                        modifier = Modifier.size(56.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.previewCaption,
                                color = palette.text,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = onOpenMenu,
                        modifier = Modifier.testTag("notification_menu_${item.id}")
                    ) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "Notification options",
                            tint = palette.muted,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    if (!item.isRead) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(palette.primary)
                        )
                    }
                }
            }

            // Expandable inline reply composer
            AnimatedVisibility(
                visible = isReplyOpen,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 50.dp, top = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val replyPlaceholder = "Reply to ${item.primaryActorName ?: item.headerActorPart}..."
                    OutlinedTextField(
                        value = replyDraft,
                        onValueChange = onReplyDraftChange,
                        placeholder = {
                            Text(
                                text = replyPlaceholder,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        enabled = !replySending,
                        shape = RoundedCornerShape(999.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.primary,
                            unfocusedBorderColor = palette.border,
                            focusedContainerColor = palette.surface,
                            unfocusedContainerColor = palette.surface
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("inline_reply_input_${item.id}")
                    )
                    Button(
                        onClick = onSendReply,
                        enabled = !replySending && replyDraft.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primary,
                            contentColor = Color.White,
                            disabledContainerColor = palette.surfaceVariant,
                            disabledContentColor = palette.muted
                        ),
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("inline_reply_send_${item.id}")
                    ) {
                        Text(
                            text = if (replySending) "..." else "Send",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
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
            activity = r.activity.map { if (it.id == id) it.copy(isRead = true) else it },
            followers = r.followers.map { if (it.id == id) it.copy(isRead = true) else it }
        )
    )
}

private fun markItemReplied(current: NotificationsUiState, id: String, savedText: String, apply: (NotificationsUiState) -> Unit) {
    val r = current as? NotificationsUiState.Ready ?: return
    apply(
        r.copy(
            activity = r.activity.map {
                if (it.id == id) it.copy(isRead = true, repliedOnce = true, replyPreviewText = savedText) else it
            }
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
            activity = r.activity.filterNot { it.id == id },
            followers = r.followers.filterNot { it.id == id }
        )
    )
}
