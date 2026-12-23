package com.banterlore.app.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.utils.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeAdminScreen(
    repository: SupabaseAdminRepository,
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioState by NativeAudioManager.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var activeTab by remember { mutableStateOf(AdminTab.OVERVIEW) }
    var snapshot by remember { mutableStateOf<AdminSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var userSearch by remember { mutableStateOf("") }
    var aiScanResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var replyTicket by remember { mutableStateOf<AdminTicketRow?>(null) }
    var replyText by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            loading = true
            errorMsg = null
            repository.loadSnapshot().fold(
                onSuccess = { snapshot = it },
                onFailure = { errorMsg = it.message ?: "Admin access required" }
            )
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    BackHandler(enabled = replyTicket != null) { replyTicket = null }

    if (replyTicket != null) {
        val ticket = replyTicket!!
        AlertDialog(
            onDismissRequest = { replyTicket = null },
            containerColor = BanterSurface,
            title = { Text(ticket.subject, color = BanterText, fontWeight = FontWeight.Medium) },
            text = {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = { replyText = it },
                    label = { Text("Admin reply") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val txt = replyText
                        replyTicket = null
                        replyText = ""
                        scope.launch {
                            repository.replyAndUpdateTicket(ticket.id, txt, closeTicket = true).fold(
                                onSuccess = {
                                    snackbarHostState.showSnackbar("Ticket replied & closed")
                                    reload()
                                },
                                onFailure = { snackbarHostState.showSnackbar(it.message ?: "Failed") }
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Send & Close") }
            },
            dismissButton = {
                TextButton(onClick = { replyTicket = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Cancel", color = BanterMuted)
                }
            }
        )
    }

    Scaffold(
        containerColor = BanterBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BanterBg),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("admin_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.AdminPanelSettings, contentDescription = null, tint = BanterRed, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Admin Center", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 18.sp)
                    }
                },
                actions = {
                    IconButton(onClick = { reload() }, modifier = Modifier.testTag("admin_refresh_button")) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh Admin", tint = BanterText)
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
                .imePadding()
        ) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(AdminTab.entries) { tab ->
                    FilterChip(
                        selected = tab == activeTab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.label, fontWeight = FontWeight.Medium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BanterRed,
                            selectedLabelColor = Color.White,
                            containerColor = BanterSurface,
                            labelColor = BanterMuted
                        ),
                        border = null,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("admin_tab_${tab.name.lowercase()}")
                    )
                }
            }

            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BanterRed)
                    }
                }
                errorMsg != null || snapshot == null -> {
                    ErrorRetryBlock(message = errorMsg ?: "Admin access denied", onRetry = { reload() })
                }
                else -> {
                    val s = snapshot!!
                    when (activeTab) {
                        AdminTab.OVERVIEW -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Pending Reports", s.reports.count { it.status == "pending" }.toString(), Modifier.weight(1f))
                                        AdminStatTile("Verifications", s.verifications.count { it.status == "pending" }.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Payouts Queue", s.withdrawals.count { it.status == "pending" }.toString(), Modifier.weight(1f))
                                        AdminStatTile("Open Tickets", s.tickets.count { it.status != "closed" }.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Active Lives", s.lives.count { it.status == "live" }.toString(), Modifier.weight(1f))
                                        AdminStatTile("Burn Appeals", s.appeals.count { it.status == "pending" }.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Button(
                                        onClick = { activeTab = AdminTab.AI_COADMIN },
                                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth().height(50.dp)
                                    ) {
                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Open Gemini AI Co-Admin", fontWeight = FontWeight.Medium)
                                    }
                                }
                                if (s.tickets.isNotEmpty()) {
                                    item { Text("Support Tickets", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
                                    items(s.tickets.take(10), key = { it.id }) { ticket ->
                                        Surface(
                                            onClick = { replyTicket = ticket },
                                            color = BanterSurface,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Filled.SupportAgent, contentDescription = null, tint = BanterRed)
                                                Spacer(Modifier.width(10.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(ticket.subject, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("${ticket.status.uppercase()} • ${formatRelativeTime(ticket.createdAt)}", color = BanterMuted, fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.AI_COADMIN -> {
                            NativeAdminAiCoAdminTab(
                                snapshot = s,
                                repository = repository,
                                onActionExecuted = { msg ->
                                    scope.launch {
                                        snackbarHostState.showSnackbar(msg)
                                        reload()
                                    }
                                }
                            )
                        }

                        AdminTab.SAFETY -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (s.reports.isEmpty()) {
                                    item {
                                        EmptyStateBlock(Icons.Filled.Check, "No reports in queue", "Community reports and flags appear here.")
                                    }
                                } else {
                                    items(s.reports, key = { it.id }) { rep ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("${rep.contentType.uppercase()} • ${rep.status.uppercase()}", color = BanterRed, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                                Text(rep.reason, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                                if (rep.previewCaption.isNotBlank()) {
                                                    Text(rep.previewCaption, color = BanterMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                }
                                                aiScanResults[rep.id]?.let { scanOut ->
                                                    Text("AI Verdict: $scanOut", color = Color(0xFFD97706), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                                }
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            scope.launch {
                                                                requestAiContentScan(rep.previewMediaUrl, "${rep.reason} ${rep.previewCaption}", rep.contentType).fold(
                                                                    onSuccess = { res -> aiScanResults = aiScanResults + (rep.id to res) },
                                                                    onFailure = { snackbarHostState.showSnackbar(it.message ?: "Scan error") }
                                                                )
                                                            }
                                                        },
                                                        modifier = Modifier.height(48.dp)
                                                    ) {
                                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = BanterRed, modifier = Modifier.size(15.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("AI Scan", color = BanterText, fontSize = 12.sp)
                                                    }
                                                    Button(
                                                        onClick = {
                                                            scope.launch {
                                                                repository.dismissReport(rep.id).onSuccess { reload() }
                                                            }
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                                                        modifier = Modifier.height(48.dp)
                                                    ) { Text("Dismiss", color = BanterText, fontSize = 12.sp) }
                                                    if (rep.contentType == "post" && rep.targetId.isNotBlank()) {
                                                        Button(
                                                            onClick = {
                                                                scope.launch {
                                                                    repository.moderatePost(rep.targetId, "delete").onSuccess {
                                                                        repository.dismissReport(rep.id)
                                                                        reload()
                                                                    }
                                                                }
                                                            },
                                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                                            modifier = Modifier.height(48.dp)
                                                        ) { Text("Delete", fontSize = 12.sp) }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.USERS -> {
                            val filtered = remember(s.users, userSearch) {
                                val q = userSearch.trim().lowercase()
                                if (q.isEmpty()) s.users else s.users.filter {
                                    it.displayName.lowercase().contains(q) || it.username.lowercase().contains(q)
                                }
                            }
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item {
                                    OutlinedTextField(
                                        value = userSearch,
                                        onValueChange = { userSearch = it },
                                        label = { Text("Search users") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (s.appeals.any { it.status == "pending" }) {
                                    item { Text("Pending Burn Appeals", color = BanterRed, fontWeight = FontWeight.Medium, fontSize = 14.sp) }
                                    items(s.appeals.filter { it.status == "pending" }, key = { "app_${it.id}" }) { app ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(app.reason.ifBlank { "Appeal from ${app.userId.take(8)}" }, color = BanterText, fontSize = 13.sp)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Button(
                                                        onClick = { scope.launch { repository.resolveAppeal(app.id, app.userId, true).onSuccess { reload() } } },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                                                        modifier = Modifier.height(48.dp)
                                                    ) { Text("Unburn", fontSize = 12.sp) }
                                                    OutlinedButton(
                                                        onClick = { scope.launch { repository.resolveAppeal(app.id, app.userId, false).onSuccess { reload() } } },
                                                        modifier = Modifier.height(48.dp)
                                                    ) { Text("Reject", color = BanterMuted, fontSize = 12.sp) }
                                                }
                                            }
                                        }
                                    }
                                }
                                items(filtered, key = { it.userId }) { u ->
                                    Surface(
                                        onClick = { onOpenUser(u.userId) },
                                        color = BanterSurface,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            BanterLoreAvatar(u.avatarUrl, u.displayName, size = 44.dp)
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(u.displayName, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    if (u.isVerified) {
                                                        Spacer(Modifier.width(4.dp))
                                                        VerifiedCheckIcon(size = 14.dp)
                                                    }
                                                }
                                                val statusLine = buildString {
                                                    if (u.username.isNotBlank()) append("@${u.username}")
                                                    if (u.isBurned) append(" • BURNED")
                                                    if (u.roles.isNotEmpty()) append(" • ${u.roles.joinToString()}")
                                                }
                                                if (statusLine.isNotBlank()) Text(statusLine, color = if (u.isBurned) BanterRed else BanterMuted, fontSize = 11.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        repository.setVerificationBadge(u.userId, !u.isVerified).onSuccess { reload() }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(if (u.isVerified) "Unverify" else "Verify", color = BanterText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        repository.setBurnStatus(u.userId, !u.isBurned, "Admin review").onSuccess { reload() }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(if (u.isBurned) "Unburn" else "Burn", color = BanterRed, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.PAYOUTS -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                item { Text("Verification Requests", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
                                val pendingVer = s.verifications.filter { it.status == "pending" }
                                if (pendingVer.isEmpty()) {
                                    item { Text("No pending verification requests.", color = BanterMuted, fontSize = 13.sp) }
                                } else {
                                    items(pendingVer, key = { "v_${it.id}" }) { vr ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(vr.displayName, color = BanterText, fontWeight = FontWeight.Medium)
                                                    if (vr.reason.isNotBlank()) Text(vr.reason, color = BanterMuted, fontSize = 12.sp)
                                                }
                                                IconButton(onClick = { scope.launch { repository.setVerificationBadge(vr.userId, true, vr.id).onSuccess { reload() } } }) {
                                                    Icon(Icons.Filled.Check, contentDescription = "Approve", tint = Color(0xFF16A34A))
                                                }
                                                IconButton(onClick = { scope.launch { repository.setVerificationBadge(vr.userId, false, vr.id).onSuccess { reload() } } }) {
                                                    Icon(Icons.Filled.Close, contentDescription = "Reject", tint = BanterRed)
                                                }
                                            }
                                        }
                                    }
                                }

                                item {
                                    Spacer(Modifier.height(6.dp))
                                    Text("Creator Withdrawals", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                }
                                if (s.withdrawals.isEmpty()) {
                                    item { Text("No withdrawal requests yet.", color = BanterMuted, fontSize = 13.sp) }
                                } else {
                                    items(s.withdrawals, key = { "w_${it.id}" }) { w ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("${w.amountCoins} coins • ${w.payoutMethod.uppercase()}", color = BanterText, fontWeight = FontWeight.Medium)
                                                    Text("${w.destination.ifBlank { w.userId.take(8) }} • ${w.status.uppercase()}", color = BanterMuted, fontSize = 12.sp)
                                                }
                                                if (w.status == "pending") {
                                                    IconButton(onClick = { scope.launch { repository.updateWithdrawal(w.id, true).onSuccess { reload() } } }) {
                                                        Icon(Icons.Filled.Check, contentDescription = "Approve payout", tint = Color(0xFF16A34A))
                                                    }
                                                    IconButton(onClick = { scope.launch { repository.updateWithdrawal(w.id, false).onSuccess { reload() } } }) {
                                                        Icon(Icons.Filled.Close, contentDescription = "Reject payout", tint = BanterRed)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.INVITE_WIN -> {
                            InviteWinAdminPanel(repository = repository, onMessage = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg); reload() }
                            })
                        }

                        AdminTab.BADGE_SALES -> {
                            BadgeSalesAdminPanel(repository = repository, onMessage = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg); reload() }
                            })
                        }

                        AdminTab.MUSIC_REPORTS -> {
                            MusicDistributionAdminPanel(repository = repository, onMessage = { msg ->
                                scope.launch { snackbarHostState.showSnackbar(msg) }
                            })
                        }

                        AdminTab.CONTENT -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (s.lives.any { it.status == "live" }) {
                                    item {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Live Streams", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                            TextButton(
                                                onClick = { scope.launch { repository.endAllStaleStreams().onSuccess { reload() } } },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text("End All Live", color = BanterRed, fontSize = 12.sp) }
                                        }
                                    }
                                    items(s.lives.filter { it.status == "live" }, key = { "live_${it.id}" }) { live ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(live.title, color = BanterText, fontWeight = FontWeight.Medium)
                                                    Text("${live.viewerCount} viewers", color = BanterRed, fontSize = 12.sp)
                                                }
                                                Button(
                                                    onClick = { scope.launch { repository.endLiveStream(live.id).onSuccess { reload() } } },
                                                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                                    modifier = Modifier.height(48.dp)
                                                ) { Text("End", fontSize = 12.sp) }
                                            }
                                        }
                                    }
                                }

                                item { Text("Recent Music & Sounds", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
                                items(s.songs.take(15), key = { "m_${it.id}" }) { song ->
                                    val isPlaying = audioState.trackId == song.id && audioState.isPlaying
                                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = {
                                                if (isPlaying) NativeAudioManager.pause()
                                                else if (song.audioUrl.isNotBlank()) {
                                                    NativeAudioManager.play(context, song.audioUrl, song.title, song.artistName, song.coverUrl.orEmpty(), song.id)
                                                }
                                            }) {
                                                Icon(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = "Preview", tint = BanterRed)
                                            }
                                            Column(Modifier.weight(1f)) {
                                                Text(song.title, color = BanterText, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${song.artistName} • ${if (song.isActive) "Active" else "On Hold"}", color = BanterMuted, fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        repository.moderateSong(song.id, if (song.isActive) "hold" else "approve").onSuccess { reload() }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text(if (song.isActive) "Hold" else "Approve", color = BanterText, fontSize = 12.sp) }
                                            IconButton(onClick = { scope.launch { repository.moderateSong(song.id, "delete").onSuccess { reload() } } }) {
                                                Icon(Icons.Filled.Delete, contentDescription = "Delete song", tint = BanterRed)
                                            }
                                        }
                                    }
                                }

                                item { Text("Recent Posts", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp) }
                                items(s.posts.take(15), key = { "p_${it.id}" }) { post ->
                                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(post.caption.ifBlank { "${post.postType} post" }, color = BanterText, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${post.moderationStatus.uppercase()} • ${formatCompactCount(post.viewsCount)} views", color = BanterMuted, fontSize = 12.sp)
                                            }
                                            TextButton(
                                                onClick = {
                                                    val next = if (post.moderationStatus == "blurred") "restore" else "blur"
                                                    scope.launch { repository.moderatePost(post.id, next).onSuccess { reload() } }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text(if (post.moderationStatus == "blurred") "Restore" else "Blur", color = BanterRed, fontSize = 12.sp) }
                                            IconButton(onClick = { scope.launch { repository.moderatePost(post.id, "delete").onSuccess { reload() } } }) {
                                                Icon(Icons.Filled.Delete, contentDescription = "Delete post", tint = BanterRed)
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

@Composable
private fun AdminStatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(label, color = BanterMuted, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text(value, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 22.sp)
        }
    }
}


@Composable
private fun InviteWinAdminPanel(
    repository: SupabaseAdminRepository,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var overview by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmStart by remember { mutableStateOf(false) }
    var confirmFinalize by remember { mutableStateOf(false) }
    var payoutWinner by remember { mutableStateOf<JSONObject?>(null) }
    var payoutReference by remember { mutableStateOf("") }

    fun refresh() {
        scope.launch {
            loading = true
            error = null
            repository.loadInviteWinOverview().fold(
                onSuccess = { overview = it },
                onFailure = { error = it.message ?: "Could not load campaign." }
            )
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val campaign = overview?.optJSONObject("campaign")
    val campaignId = campaign?.optString("id", "").orEmpty()
    val status = campaign?.optString("status", "unknown") ?: "No campaign"
    val prizes = campaign?.optJSONArray("prizes")
    val prizeLines = buildList {
        if (prizes != null) for (i in 0 until prizes.length()) {
            val prize = prizes.optJSONObject(i) ?: continue
            add("Place ${prize.optInt("rank")}: KSh ${prize.optDouble("amount_kes", 0.0).toLong()}")
        }
    }
    val referrals = campaign?.optInt("referral_target", 5) ?: 5
    val duration = campaign?.optInt("duration_days", 60) ?: 60
    val pool = campaign?.optDouble("prize_pool_kes", 50000.0) ?: 50000.0
    val canStart = campaign != null && status == "draft" && campaignId.isNotBlank()
    val canResume = campaign != null && status == "paused" && campaignId.isNotBlank()
    val canPause = campaign != null && status == "published" && campaignId.isNotBlank()
    val attributionsForReview = overview?.optJSONArray("attributions")
    val unresolvedReviewCount = if (attributionsForReview == null) 0 else
        (0 until attributionsForReview.length()).count { attributionsForReview.optJSONObject(it)?.optString("status") == "under_review" }
    val canFinalize = campaign != null && status == "completed" && unresolvedReviewCount == 0 &&
        campaign.optString("finalized_at").let { it.isBlank() || it == "null" } && campaignId.isNotBlank()

    if (payoutWinner != null) {
        AlertDialog(
            onDismissRequest = { if (!working) payoutWinner = null },
            containerColor = BanterSurface,
            title = { Text("Record prize payment", color = BanterText) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Only mark this prize paid after the transfer has actually been completed.", color = BanterMuted)
                    OutlinedTextField(value = payoutReference, onValueChange = { payoutReference = it }, label = { Text("Payment reference") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(enabled = !working && payoutReference.isNotBlank(), onClick = {
                    val winnerId = payoutWinner?.optString("id").orEmpty()
                    working = true
                    scope.launch {
                        repository.setInviteWinPayout(winnerId, "paid", payoutReference.trim()).fold(
                            onSuccess = { payoutWinner = null; payoutReference = ""; onMessage("Prize payment recorded."); refresh() },
                            onFailure = { onMessage(it.message ?: "Could not record prize payment.") }
                        )
                        working = false
                    }
                }) { Text(if (working) "Saving…" else "Confirm paid") }
            },
            dismissButton = { TextButton(enabled = !working, onClick = { payoutWinner = null }) { Text("Cancel") } }
        )
    }

    if (confirmFinalize) {
        AlertDialog(
            onDismissRequest = { if (!working) confirmFinalize = false },
            containerColor = BanterSurface,
            title = { Text("Finalize Invite & Win winners?", color = BanterText, fontWeight = FontWeight.SemiBold) },
            text = { Text("This permanently locks referral decisions and creates the prize ledger. Only continue after all held referrals have been reviewed.", color = BanterMuted) },
            confirmButton = {
                Button(enabled = !working, onClick = {
                    working = true
                    scope.launch {
                        repository.finalizeInviteWinCampaign(campaignId).fold(
                            onSuccess = { confirmFinalize = false; onMessage("Campaign winners finalized and referral decisions locked."); refresh() },
                            onFailure = { onMessage(it.message ?: "Winner finalization failed.") }
                        )
                        working = false
                    }
                }, colors = ButtonDefaults.buttonColors(containerColor = BanterRed)) { Text(if (working) "Finalizing…" else "Finalize winners") }
            },
            dismissButton = { TextButton(enabled = !working, onClick = { confirmFinalize = false }) { Text("Cancel") } }
        )
    }

    if (confirmStart) {
        AlertDialog(
            onDismissRequest = { if (!working) confirmStart = false },
            containerColor = BanterSurface,
            title = { Text("Start Invite & Win?", color = BanterText, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "This publishes the campaign immediately and starts its $duration-day countdown. The leaderboard and referral eligibility window will begin now.",
                    color = BanterMuted
                )
            },
            confirmButton = {
                Button(
                    enabled = !working,
                    onClick = {
                        working = true
                        scope.launch {
                            repository.startInviteWinCampaign(campaignId).fold(
                                onSuccess = {
                                    confirmStart = false
                                    onMessage("Invite & Win campaign started.")
                                    refresh()
                                },
                                onFailure = { onMessage(it.message ?: "Campaign could not be started.") }
                            )
                            working = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed)
                ) { Text(if (working) "Starting…" else "Start competition") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStart = false }, enabled = !working) {
                    Text("Cancel", color = BanterMuted)
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("INVITE & WIN CONTROL", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("Review the global competition and control when its 60-day clock begins.", color = BanterMuted, fontSize = 12.sp)
                }
                IconButton(onClick = { refresh() }, enabled = !loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh campaign", tint = BanterText)
                }
            }
        }
        if (loading) {
            item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = BanterRed) } }
        } else if (error != null) {
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error.orEmpty(), color = BanterRed)
                        OutlinedButton(onClick = { refresh() }) { Text("Retry") }
                    }
                }
            }
        } else if (campaign == null) {
            item { Text("No Invite & Win campaign is configured.", color = BanterMuted) }
        } else {
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text(campaign.optString("name", "Invite & Win campaign"), color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text("STATUS: ${status.uppercase()}", color = if (status == "published") Color(0xFF16A34A) else BanterRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Text("$duration days • $referrals genuine registered referrals to qualify", color = BanterMuted, fontSize = 13.sp)
                        Text("Prize pool: KSh ${pool.toLong()}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text("Prize breakdown", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        prizeLines.forEach { line -> Text(line, color = BanterMuted, fontSize = 13.sp) }
                        val starts = campaign.optString("starts_at", "").takeIf { it.isNotBlank() && it != "null" }
                        val ends = campaign.optString("ends_at", "").takeIf { it.isNotBlank() && it != "null" }
                        Text("Starts: ${starts ?: "Not started"}", color = BanterMuted, fontSize = 11.sp)
                        Text("Ends: ${ends ?: "Not scheduled"}", color = BanterMuted, fontSize = 11.sp)
                    }
                }
            }
            item {
                if (canStart) {
                    Button(
                        onClick = { confirmStart = true },
                        enabled = !working,
                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Start 60-Day Competition", fontWeight = FontWeight.SemiBold)
                    }
                    Text("Only an admin can start it. The start action is immediate and is recorded in the admin audit log.", color = BanterMuted, fontSize = 11.sp)
                } else if (canResume) {
                    Button(
                        enabled = !working,
                        onClick = {
                            working = true
                            scope.launch {
                                repository.setInviteWinPaused(campaignId, false).fold(
                                    onSuccess = { onMessage("Invite & Win campaign resumed without resetting its dates."); refresh() },
                                    onFailure = { onMessage(it.message ?: "Campaign could not be resumed.") }
                                )
                                working = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) { Text("Resume competition") }
                    Text("Resuming preserves the original start and end dates.", color = BanterMuted, fontSize = 11.sp)
                } else if (canPause) {
                    OutlinedButton(
                        enabled = !working,
                        onClick = {
                            working = true
                            scope.launch {
                                repository.setInviteWinPaused(campaignId, true).fold(
                                    onSuccess = { onMessage("Invite & Win campaign paused."); refresh() },
                                    onFailure = { onMessage(it.message ?: "Campaign could not be paused.") }
                                )
                                working = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) { Text("Pause competition") }
                    Text("Pausing does not extend the scheduled end date.", color = BanterMuted, fontSize = 11.sp)
                } else if (canFinalize) {
                    Button(
                        enabled = !working,
                        onClick = { confirmFinalize = true },
                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) { Text("Finalize winners") }
                    Text("This locks referral decisions and creates the final prize ledger.", color = BanterMuted, fontSize = 11.sp)
                } else if (status == "published") {
                    Text("Competition is live. Its countdown is already running.", color = Color(0xFF16A34A), fontWeight = FontWeight.Medium)
                } else if (status == "completed" && unresolvedReviewCount > 0) {
                    Text("Resolve $unresolvedReviewCount referrals under review before finalizing winners.", color = BanterRed, fontSize = 12.sp)
                } else if (campaign?.optString("finalized_at").let { !it.isNullOrBlank() && it != "null" }) {
                    Text("Winner results are finalized and locked.", color = Color(0xFF16A34A), fontWeight = FontWeight.Medium)
                } else {
                    Text("This campaign cannot be started from its current status.", color = BanterMuted, fontSize = 12.sp)
                }
            }
        }

        item {
            Text("REFERRAL INTEGRITY REVIEW", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("Review held referrals before winner finalization. Finalized results are locked by the database.", color = BanterMuted, fontSize = 12.sp)
        }
        val attributionRows = overview?.optJSONArray("attributions")
        items(attributionRows?.length() ?: 0) { index ->
            val row = attributionRows?.optJSONObject(index)
            if (row != null) {
                val attributionId = row.optString("id")
                val rowStatus = row.optString("status")
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${row.optString("inviter_handle", row.optString("inviter_user_id", "Inviter"))} → ${row.optString("invitee_handle", row.optString("invitee_user_id", "Invitee"))}", color = BanterText, fontWeight = FontWeight.Medium)
                        Text("Status: ${rowStatus.uppercase()} • Risk: ${row.optInt("risk_score", 0)} • ${row.optString("risk_flags", "")}", color = BanterMuted, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (rowStatus == "under_review") {
                                TextButton(enabled = !working, onClick = {
                                    working = true
                                    scope.launch { repository.restoreInviteWinAttribution(attributionId).fold(onSuccess = { onMessage("Referral restored."); refresh() }, onFailure = { onMessage(it.message ?: "Restore failed.") }); working = false }
                                }) { Text("Restore") }
                            } else if (rowStatus == "installed" || rowStatus == "registered") {
                                TextButton(enabled = !working, onClick = {
                                    working = true
                                    scope.launch { repository.reviewInviteWinAttribution(attributionId, "under_review", "Flagged for manual integrity review").fold(onSuccess = { onMessage("Referral placed under review."); refresh() }, onFailure = { onMessage(it.message ?: "Review failed.") }); working = false }
                                }) { Text("Hold") }
                            }
                            if (rowStatus in listOf("installed", "registered", "under_review")) {
                                TextButton(enabled = !working, onClick = {
                                    working = true
                                    scope.launch { repository.reviewInviteWinAttribution(attributionId, "rejected", "Rejected by platform administrator").fold(onSuccess = { onMessage("Referral rejected."); refresh() }, onFailure = { onMessage(it.message ?: "Rejection failed.") }); working = false }
                                }) { Text("Reject", color = BanterRed) }
                            }
                        }
                    }
                }
            }
        }
        item {
            Text("WINNERS & PRIZE PAYOUTS", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("Payout records are administrative records; transfers must be completed separately.", color = BanterMuted, fontSize = 12.sp)
        }
        val winnerRows = overview?.optJSONArray("winners")
        items(winnerRows?.length() ?: 0) { index ->
            val row = winnerRows?.optJSONObject(index)
            if (row != null) {
                val winnerId = row.optString("id")
                val payoutStatus = row.optString("payout_status", "pending")
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("#${row.optInt("rank")} ${row.optString("username", row.optString("user_id"))}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("${row.optInt("referrals")} referrals • KSh ${row.optDouble("prize_kes").toLong()} • ${payoutStatus.uppercase()}", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (payoutStatus !in listOf("paid", "cancelled")) {
                                TextButton(enabled = !working, onClick = {
                                    working = true
                                    scope.launch { repository.setInviteWinPayout(winnerId, "approved").fold(onSuccess = { onMessage("Prize approved for payment."); refresh() }, onFailure = { onMessage(it.message ?: "Approval failed.") }); working = false }
                                }) { Text("Approve") }
                                TextButton(enabled = !working, onClick = { payoutWinner = row; payoutReference = "" }) { Text("Record paid") }
                                TextButton(enabled = !working, onClick = {
                                    working = true
                                    scope.launch { repository.setInviteWinPayout(winnerId, "held").fold(onSuccess = { onMessage("Prize payout held."); refresh() }, onFailure = { onMessage(it.message ?: "Could not hold payout.") }); working = false }
                                }) { Text("Hold", color = BanterRed) }
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun BadgeSalesAdminPanel(
    repository: SupabaseAdminRepository,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var overview by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var permanentPrice by remember { mutableStateOf("500") }
    var monthlyPrice by remember { mutableStateOf("200") }
    var monthlyEnabled by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf<JSONObject?>(null) }
    var healthChecking by remember { mutableStateOf(false) }
    var reviewApp by remember { mutableStateOf<JSONObject?>(null) }
    var reviewDecision by remember { mutableStateOf("approved") }
    var reviewNotes by remember { mutableStateOf("") }

    fun refresh() {
        scope.launch {
            loading = true
            error = null
            repository.loadBadgeAdminOverview().fold(
                onSuccess = { data ->
                    overview = data
                    val pricing = data.optJSONArray("pricing")?.optJSONObject(0)
                    if (pricing != null) {
                        permanentPrice = pricing.optString("permanent_price_kes", "500")
                        monthlyPrice = pricing.optString("monthly_price_kes", "200").takeIf { it != "null" } ?: "200"
                        monthlyEnabled = pricing.optBoolean("monthly_enabled", false)
                    }
                },
                onFailure = { error = it.message ?: "Could not load badge sales." }
            )
            loading = false
        }
    }

    fun checkHealth() {
        scope.launch {
            healthChecking = true
            repository.checkBadgeSystemHealth().fold(
                onSuccess = { health = it; onMessage("Badge system configuration check completed.") },
                onFailure = { onMessage(it.message ?: "Could not check badge system configuration.") }
            )
            healthChecking = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    if (reviewApp != null) {
        AlertDialog(
            onDismissRequest = { if (!working) reviewApp = null },
            containerColor = BanterSurface,
            title = { Text(
                when (reviewDecision) {
                    "approved" -> "Approve paid identity"
                    "rejected" -> "Reject identity application"
                    else -> "Request new documents"
                },
                color = BanterText,
                fontWeight = FontWeight.SemiBold
            ) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Review the submitted identity document before making this decision. If the payer name is missing or does not match, record the manual payment-identity check in these notes.",
                        color = BanterMuted,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = reviewNotes,
                        onValueChange = { reviewNotes = it },
                        label = { Text("Reviewer notes") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !working && (reviewDecision != "approved" || reviewNotes.isNotBlank() ||
                        (reviewApp?.optBoolean("payment_name_match", false) == true)),
                    onClick = {
                        val appId = reviewApp?.optString("id").orEmpty()
                        val decision = reviewDecision
                        val notes = reviewNotes.trim()
                        working = true
                        scope.launch {
                            val reviewResult = if (decision == "rejected") {
                                repository.rejectBadgeIdentityAndRefund(appId, notes.ifBlank { "Identity application rejected by administrator" })
                            } else {
                                repository.reviewBadgeIdentity(appId, decision, notes)
                            }
                            reviewResult.fold(
                                onSuccess = { result ->
                                    reviewApp = null
                                    reviewNotes = ""
                                    val refundStatus = result.optString("refund_status")
                                    onMessage(when (decision) {
                                        "approved" -> "Identity approved. The paid verification badge has been activated where eligible."
                                        "rejected" -> when (refundStatus) {
                                            "success" -> "Identity rejected and Paystack refund processed."
                                            "pending" -> "Identity rejected. Paystack refund has been queued and will update when processed."
                                            "failed" -> "Identity rejected, but the refund failed. Support must resolve the refund ledger."
                                            else -> "Identity application rejected."
                                        }
                                        else -> "New identity documents requested."
                                    })
                                    refresh()
                                },
                                onFailure = { onMessage(it.message ?: "Identity review failed.") }
                            )
                            working = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (reviewDecision == "approved") BanterRed else BanterSurface)
                ) { Text(if (working) "Saving…" else "Confirm decision") }
            },
            dismissButton = {
                TextButton(enabled = !working, onClick = { reviewApp = null }) { Text("Cancel", color = BanterMuted) }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Verification badge sales", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { checkHealth() }, enabled = !healthChecking) {
                    Text(if (healthChecking) "Checking…" else "Check integrations", color = BanterRed, fontSize = 11.sp)
                }
                IconButton(onClick = { refresh() }, enabled = !loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh badge sales", tint = BanterText)
                }
            }
            Text("Manage purchase prices and review identity applications after confirmed payment.", color = BanterMuted, fontSize = 12.sp)
        }
        if (health != null) {
            val integrations = health?.optJSONObject("integrations")
            val play = integrations?.optJSONObject("play_integrity")
            val storage = integrations?.optJSONObject("identity_storage")
            val storageReady = storage?.optBoolean("configured") == true &&
                storage?.optBoolean("endpoint_is_eu") == true &&
                storage?.optBoolean("bucket_accessible") == true
            val storageError = storage?.optString("bucket_access_error")?.takeIf { it.isNotBlank() && it != "null" }
            val paystack = integrations?.optJSONObject("paystack")
            val pricingHealth = integrations?.optJSONObject("verification_pricing")
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("Badge system configuration", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Play Integrity: ${if (play?.optBoolean("credentials_valid") == true) "Google credentials valid" else if (play?.optBoolean("configured") == true) "Credentials rejected or unavailable" else "Needs configuration"}", color = if (play?.optBoolean("credentials_valid") == true) Color(0xFF16A34A) else BanterRed, fontSize = 12.sp)
                        play?.optString("check_error")?.takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = BanterRed, fontSize = 10.sp) }
                        Text("Private EU identity storage: ${if (storageReady) "Configured and reachable" else "Needs attention"}", color = if (storageReady) Color(0xFF16A34A) else BanterRed, fontSize = 12.sp)
                        Text("Identity bucket: ${storage?.optString("bucket") ?: "Unknown"}", color = BanterMuted, fontSize = 11.sp)
                        if (!storageReady && storageError != null) Text("Storage access check: $storageError", color = BanterRed, fontSize = 10.sp)
                        Text("Paystack: ${if (paystack?.optBoolean("credentials_valid") == true) "API key valid" else if (paystack?.optBoolean("configured") == true) "Secret rejected or unavailable" else "Missing secret"}", color = if (paystack?.optBoolean("credentials_valid") == true) Color(0xFF16A34A) else BanterRed, fontSize = 12.sp)
                        paystack?.optString("check_error")?.takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = BanterRed, fontSize = 10.sp) }
                        Text("Permanent price: KSh ${pricingHealth?.optString("permanent_price_kes") ?: "—"}", color = BanterMuted, fontSize = 11.sp)
                        Text("Monthly price: ${if (pricingHealth?.optBoolean("monthly_enabled") == true) "KSh " + (pricingHealth?.optString("monthly_price_kes") ?: "—") else "Disabled"}", color = BanterMuted, fontSize = 11.sp)
                        if (pricingHealth?.optBoolean("monthly_enabled") == true && pricingHealth?.optBoolean("monthly_plan_ready") != true) {
                            Text("Paystack monthly plan is created automatically at the first monthly card checkout.", color = BanterMuted, fontSize = 10.sp)
                        }
                        Text("Checked: ${health?.optString("checked_at") ?: "—"}", color = BanterMuted, fontSize = 10.sp)
                    }
                }
            }
        }
        if (loading) {
            item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = BanterRed) } }
        } else if (error != null) {
            item { ErrorRetryBlock(message = error ?: "Could not load badge sales.", onRetry = { refresh() }) }
        } else {
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Purchase pricing", color = BanterText, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = permanentPrice,
                            onValueChange = { permanentPrice = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Permanent badge price (KSh)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(enabled = !working && permanentPrice.toDoubleOrNull()?.let { it > 0.0 } == true, onClick = {
                            working = true
                            scope.launch {
                                repository.setBadgePermanentPrice(permanentPrice.toDouble()).fold(
                                    onSuccess = { onMessage("Permanent badge price updated."); refresh() },
                                    onFailure = { onMessage(it.message ?: "Could not update permanent price.") }
                                )
                                working = false
                            }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Save permanent price") }
                        HorizontalDivider(color = BanterBorder)
                        OutlinedTextField(
                            value = monthlyPrice,
                            onValueChange = { monthlyPrice = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Monthly badge price (KSh)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Monthly verification available", color = BanterText, fontWeight = FontWeight.Medium)
                                Text("Enables or disables new monthly checkouts.", color = BanterMuted, fontSize = 11.sp)
                            }
                            Switch(checked = monthlyEnabled, onCheckedChange = { monthlyEnabled = it }, enabled = !working)
                        }
                        Button(enabled = !working && (!monthlyEnabled || monthlyPrice.toDoubleOrNull()?.let { it > 0.0 } == true), onClick = {
                            working = true
                            scope.launch {
                                repository.setBadgeMonthlyPrice(monthlyPrice.toDoubleOrNull() ?: 0.0, monthlyEnabled).fold(
                                    onSuccess = { onMessage(if (monthlyEnabled) "Monthly badge pricing updated. The Paystack plan will be recreated on next checkout if needed." else "Monthly badge purchases disabled."); refresh() },
                                    onFailure = { onMessage(it.message ?: "Could not update monthly price.") }
                                )
                                working = false
                            }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Save monthly pricing") }
                    }
                }
            }
            val orders = overview?.optJSONArray("orders")
            item { Text("Purchase orders • ${orders?.length() ?: 0}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
            if (orders == null || orders.length() == 0) {
                item { Text("No verification badge purchases recorded.", color = BanterMuted, fontSize = 13.sp) }
            } else {
                items((0 until orders.length()).mapNotNull { orders.optJSONObject(it) }, key = { it.optString("id") }) { order ->
                    val handle = order.optString("username").takeIf { it.isNotBlank() && it != "null" } ?: order.optString("user_id").take(8)
                    val status = order.optString("status", "unknown").replace('_', ' ').uppercase()
                    val plan = order.optString("plan", "unknown").replace('_', ' ').uppercase()
                    val channel = order.optString("renewal_channel").takeIf { it.isNotBlank() && it != "null" } ?: "one-time"
                    val reference = order.optString("paystack_reference").takeIf { it.isNotBlank() && it != "null" } ?: "No Paystack reference"
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("@$handle • $plan", color = BanterText, fontWeight = FontWeight.SemiBold)
                            Text("KSh ${order.optString("amount_kes", "0")} • $status • $channel", color = BanterMuted, fontSize = 12.sp)
                            Text("Created: ${order.optString("created_at")} • Paid: ${order.optString("paid_at").takeIf { it.isNotBlank() && it != "null" } ?: "Not paid"}", color = BanterMuted, fontSize = 10.sp)
                            Text("Reference: $reference", color = BanterMuted, fontSize = 10.sp)
                        }
                    }
                }
            }

            val subscriptions = overview?.optJSONArray("subscriptions")
            item { Text("Monthly subscriptions • ${subscriptions?.length() ?: 0}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
            if (subscriptions == null || subscriptions.length() == 0) {
                item { Text("No monthly subscriptions recorded.", color = BanterMuted, fontSize = 13.sp) }
            } else {
                items((0 until subscriptions.length()).mapNotNull { subscriptions.optJSONObject(it) }, key = { it.optString("id") }) { subscription ->
                    val handle = subscription.optString("username").takeIf { it.isNotBlank() && it != "null" } ?: subscription.optString("user_id").take(8)
                    val status = subscription.optString("status", "unknown").replace('_', ' ').uppercase()
                    val channel = subscription.optString("renewal_channel").takeIf { it.isNotBlank() && it != "null" }?.replace('_', ' ') ?: "unknown"
                    val end = subscription.optString("current_period_end").takeIf { it.isNotBlank() && it != "null" } ?: "Unknown"
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("@$handle • $status", color = BanterText, fontWeight = FontWeight.SemiBold)
                            Text("Renewal: $channel • Current period ends: $end", color = BanterMuted, fontSize = 11.sp)
                            Text(if (subscription.optBoolean("cancel_at_period_end")) "Automatic renewal cancelled; paid access continues to period end." else "Next payment: ${subscription.optString("next_payment_at").takeIf { it.isNotBlank() && it != "null" } ?: "Not scheduled"}", color = BanterMuted, fontSize = 10.sp)
                        }
                    }
                }
            }

            val payments = overview?.optJSONArray("payments")
            item { Text("Subscription payment history • ${payments?.length() ?: 0}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
            if (payments == null || payments.length() == 0) {
                item { Text("No recurring subscription payments recorded.", color = BanterMuted, fontSize = 13.sp) }
            } else {
                items((0 until payments.length()).mapNotNull { payments.optJSONObject(it) }, key = { it.optString("id") }) { payment ->
                    val handle = payment.optString("username").takeIf { it.isNotBlank() && it != "null" } ?: payment.optString("user_id").take(8)
                    val paidAt = payment.optString("paid_at").takeIf { it.isNotBlank() && it != "null" } ?: "Not paid"
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("@$handle • KSh ${payment.optString("amount_kes", "0")}", color = BanterText, fontWeight = FontWeight.SemiBold)
                            Text("${payment.optString("status").replace('_', ' ').uppercase()} • ${payment.optString("currency")} • $paidAt", color = BanterMuted, fontSize = 11.sp)
                            Text("Reference: ${payment.optString("paystack_reference").takeIf { it.isNotBlank() && it != "null" } ?: "No reference"}", color = BanterMuted, fontSize = 10.sp)
                        }
                    }
                }
            }

            val apps = overview?.optJSONArray("applications")
            item {
                Text("Identity applications • ${apps?.length() ?: 0}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
            if (apps == null || apps.length() == 0) {
                item { Text("No identity applications awaiting review.", color = BanterMuted, fontSize = 13.sp) }
            } else {
                items((0 until apps.length()).mapNotNull { apps.optJSONObject(it) }, key = { it.optString("id") }) { app ->
                    val appId = app.optString("id")
                    val paymentName = app.optString("payment_name").takeIf { it.isNotBlank() && it != "null" } ?: "Not supplied by payment provider"
                    val match = app.optBoolean("payment_name_match", false) || app.optBoolean("payment_identity_verified_by_admin", false)
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(app.optString("legal_name"), color = BanterText, fontWeight = FontWeight.SemiBold)
                            Text("@${app.optString("handle_at_submission")} • DOB ${app.optString("date_of_birth")}", color = BanterMuted, fontSize = 12.sp)
                            Text("Document: ${app.optString("id_document_type").replace('_', ' ')} • ${app.optString("status").replace('_', ' ').uppercase()}", color = BanterMuted, fontSize = 12.sp)
                            Text("Payment name: $paymentName", color = BanterMuted, fontSize = 12.sp)
                            Text(if (match) "Payment identity matched / manually verified" else "Payment identity needs manual review", color = if (match) Color(0xFF16A34A) else BanterRed, fontSize = 12.sp)
                            OutlinedButton(enabled = !working, onClick = {
                                val key = app.optString("id_document_key")
                                working = true
                                scope.launch {
                                    repository.getBadgeIdentityDocumentUrl(key).fold(
                                        onSuccess = { url ->
                                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                                .onFailure { onMessage("Could not open the private identity document.") }
                                        },
                                        onFailure = { onMessage(it.message ?: "Could not open identity document.") }
                                    )
                                    working = false
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("View private identity document") }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(enabled = !working, onClick = {
                                    reviewApp = app
                                    reviewDecision = "approved"
                                    reviewNotes = ""
                                }, modifier = Modifier.weight(1f)) { Text("Approve") }
                                TextButton(enabled = !working, onClick = {
                                    reviewApp = app
                                    reviewDecision = "resubmission_required"
                                    reviewNotes = ""
                                }, modifier = Modifier.weight(1f)) { Text("Request resubmission") }
                                TextButton(enabled = !working, onClick = {
                                    reviewApp = app
                                    reviewDecision = "rejected"
                                    reviewNotes = ""
                                }, modifier = Modifier.weight(1f)) { Text("Reject", color = BanterRed) }
                            }
                        }
                    }
                }
            }
            val refunds = overview?.optJSONArray("refunds")
            item {
                Text("Paystack refund ledger • ${refunds?.length() ?: 0}", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text("Track pending, processed and failed badge-payment refunds. Duplicate-charge refunds do not revoke the original paid entitlement.", color = BanterMuted, fontSize = 11.sp)
            }
            if (refunds == null || refunds.length() == 0) {
                item { Text("No badge refunds recorded.", color = BanterMuted, fontSize = 13.sp) }
            } else {
                items((0 until refunds.length()).mapNotNull { refunds.optJSONObject(it) }, key = { it.optString("id") }) { refund ->
                    val refundStatus = refund.optString("status", "pending").replace('_', ' ').uppercase()
                    val amount = refund.optString("amount_kes", "0")
                    val reference = refund.optString("paystack_reference").takeIf { it.isNotBlank() && it != "null" } ?: "No reference"
                    val refundReference = refund.optString("paystack_refund_reference").takeIf { it.isNotBlank() && it != "null" } ?: "Awaiting provider reference"
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("KSh $amount", color = BanterText, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(refundStatus, color = if (refund.optString("status") == "success") Color(0xFF16A34A) else if (refund.optString("status") == "failed") BanterRed else BanterMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text("Charge: $reference", color = BanterMuted, fontSize = 11.sp)
                            Text("Refund: $refundReference", color = BanterMuted, fontSize = 11.sp)
                            Text(refund.optString("reason"), color = BanterMuted, fontSize = 12.sp)
                            Text("Updated: ${refund.optString("updated_at")}", color = BanterMuted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicDistributionAdminPanel(
    repository: SupabaseAdminRepository,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            loading = true
            error = null
            repository.loadMusicDistributionAdminReport().fold(
                onSuccess = { report = it },
                onFailure = {
                    error = it.message ?: "Could not load music distribution report."
                    onMessage(error!!)
                }
            )
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val songs = report?.optJSONObject("songs")
    val videos = report?.optJSONObject("music_videos")
    val audit = report?.optJSONObject("audit")
    val recent = audit?.optJSONArray("recent")
    val recentRows = (0 until (recent?.length() ?: 0)).mapNotNull { recent?.optJSONObject(it) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Music distribution health", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text(
                        "Protected catalogue, moderation, linked videos and unlock activity.",
                        color = BanterMuted,
                        fontSize = 11.sp
                    )
                    report?.optString("generated_at")?.takeIf { it.isNotBlank() && it != "null" }?.let {
                        Text("Generated: $it", color = BanterMuted, fontSize = 10.sp)
                    }
                }
                TextButton(onClick = { refresh() }, enabled = !loading, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = BanterRed)
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh", color = BanterRed)
                }
            }
        }

        if (loading && report == null) {
            item { Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = BanterRed) } }
        }
        if (error != null && report == null) {
            item { ErrorRetryBlock(message = error ?: "Report unavailable", onRetry = { refresh() }) }
        }

        if (report != null) {
            item { Text("Audio releases", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Total", (songs?.optInt("total") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Approved", (songs?.optInt("approved") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Pending", (songs?.optInt("pending") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Held", (songs?.optInt("held") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Rejected", (songs?.optInt("rejected") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Preview only", (songs?.optInt("preview_only") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Private masters", (songs?.optInt("private_masters") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Unprotected", (songs?.optInt("unprotected_masters") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("With video", (songs?.optInt("with_music_video") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            if ((songs?.optInt("unprotected_masters") ?: 0) > 0) {
                item {
                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Attention: some audio masters are not stored behind the private:// master path. Review these releases before enabling paid playback.",
                            color = BanterRed,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item { Text("Official music videos", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Total", (videos?.optInt("total") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Published", (videos?.optInt("published") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Pending", (videos?.optInt("pending") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Held", (videos?.optInt("held") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Rejected", (videos?.optInt("rejected") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Linked releases", (videos?.optInt("linked_releases") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Private masters", (videos?.optInt("private_masters") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Unprotected", (videos?.optInt("unprotected_masters") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            if ((videos?.optInt("unprotected_masters") ?: 0) > 0) {
                item {
                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Attention: some music-video masters are not using the private:// storage path.",
                            color = BanterRed,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item { Text("Unlock activity", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Song unlocks", (report?.optInt("song_unlocks") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Video unlocks", (report?.optInt("video_unlocks") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Audit events", (audit?.optInt("total") ?: 0).toString(), Modifier.weight(1f))
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminStatTile("Audio events", (audit?.optInt("audio") ?: 0).toString(), Modifier.weight(1f))
                    AdminStatTile("Video events", (audit?.optInt("video") ?: 0).toString(), Modifier.weight(1f))
                }
            }

            item {
                Text("Recent distribution audit", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(
                    "Latest audio/video moderation and distribution changes. Private storage keys are intentionally not displayed.",
                    color = BanterMuted,
                    fontSize = 11.sp
                )
            }
            if (recentRows.isEmpty()) {
                item { Text("No recent music distribution audit events.", color = BanterMuted, fontSize = 12.sp) }
            } else {
                items(recentRows, key = { it.optString("media_type") + "_" + it.optString("media_id") + "_" + it.optString("created_at") }) { row ->
                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    row.optString("action").replace('_', ' ').uppercase(),
                                    color = BanterText,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(row.optString("media_type").uppercase(), color = BanterRed, fontSize = 10.sp)
                            }
                            Text("Media: " + row.optString("media_id").take(16), color = BanterMuted, fontSize = 11.sp)
                            Text(
                                "Moderation: " + row.optString("old_status", "—") + " → " + row.optString("new_status", "—"),
                                color = BanterMuted,
                                fontSize = 11.sp
                            )
                            Text(
                                "Active: " + row.optString("old_published", "—") + " → " + row.optString("new_published", "—"),
                                color = BanterMuted,
                                fontSize = 11.sp
                            )
                            Text(row.optString("created_at"), color = BanterMuted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}
