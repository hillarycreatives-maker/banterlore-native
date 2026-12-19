package com.banterlore.app.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.utils.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeNotificationsScreen(
    repository: SupabaseNotificationsRepository,
    onBack: () -> Unit,
    onOpenAction: (String?) -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var items by remember { mutableStateOf<List<NativeNotificationItem>>(emptyList()) }
    var filter by remember { mutableStateOf(NotificationFilter.ALL) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            errorMsg = null
            repository.loadNotifications().fold(
                onSuccess = { items = it },
                onFailure = { errorMsg = it.message ?: "Failed to load alerts" }
            )
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    val displayed = remember(items, filter) {
        if (filter == NotificationFilter.UNREAD) items.filter { !it.isRead } else items
    }
    val unreadCount = remember(items) { items.count { !it.isRead } }

    Scaffold(
        containerColor = BanterBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BanterBg),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("notifications_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Alerts", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        if (unreadCount > 0) {
                            Spacer(Modifier.width(8.dp))
                            Surface(color = BanterRed, shape = CircleShape) {
                                Text(
                                    text = unreadCount.toString(),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (unreadCount > 0) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    repository.markAllRead().onSuccess {
                                        items = items.map { it.copy(isRead = true) }
                                        snackbarHostState.showSnackbar("All notifications marked read")
                                    }
                                }
                            },
                            modifier = Modifier.testTag("notifications_mark_all_read")
                        ) {
                            Icon(Icons.Filled.DoneAll, contentDescription = "Mark all read", tint = BanterCyan)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NotificationFilter.entries.forEach { tab ->
                    FilterChip(
                        selected = tab == filter,
                        onClick = { filter = tab },
                        label = {
                            val suffix = if (tab == NotificationFilter.UNREAD && unreadCount > 0) " ($unreadCount)" else ""
                            Text("${tab.label}$suffix", fontWeight = FontWeight.SemiBold)
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BanterRed,
                            selectedLabelColor = Color.White,
                            containerColor = BanterSurface,
                            labelColor = BanterMuted
                        ),
                        border = null,
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BanterRed)
                    }
                }
                errorMsg != null -> {
                    ErrorRetryBlock(message = errorMsg ?: "Could not load alerts", onRetry = { reload() })
                }
                displayed.isEmpty() -> {
                    EmptyStateBlock(
                        icon = Icons.Filled.Notifications,
                        title = if (filter == NotificationFilter.UNREAD) "You're all caught up" else "No notifications yet",
                        subtitle = "Likes, replies, gifts, follows, and account updates appear here."
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(displayed, key = { it.id }) { notif ->
                            Surface(
                                onClick = {
                                    if (!notif.isRead) {
                                        items = items.map { if (it.id == notif.id) it.copy(isRead = true) else it }
                                        scope.launch { repository.markSingleRead(notif.id) }
                                    }
                                    onOpenAction(notif.actionUrl)
                                },
                                color = if (notif.isRead) BanterSurface else BanterSurfaceVariant,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(if (notif.isRead) Color.Transparent else BanterRed)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = notif.title,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (notif.message.isNotBlank()) {
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                text = notif.message,
                                                color = Color(0xFFD1D5DB),
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.height(5.dp))
                                        Text(
                                            text = formatRelativeTime(notif.createdAt),
                                            color = BanterMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                repository.muteFromActionUrl(notif.actionUrl, notif.title)
                                                    .onSuccess {
                                                        snackbarHostState.showSnackbar("Muted notifications from this topic")
                                                    }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.NotificationsOff,
                                            contentDescription = "Mute notifications for ${notif.title}",
                                            tint = BanterMuted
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
