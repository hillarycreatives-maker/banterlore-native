package com.banterlore.app.admin

import java.util.Locale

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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeAdminScreen(
    repository: SupabaseAdminRepository,
    initialTab: AdminTab = AdminTab.OVERVIEW,
    onBack: () -> Unit,
    onOpenUser: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioState by NativeAudioManager.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val embeddedAdminSection = initialTab == AdminTab.BADGES || initialTab == AdminTab.CURRENCY
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var snapshot by remember { mutableStateOf<AdminSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var userSearch by remember { mutableStateOf("") }
    var aiScanResults by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var confirmMessage by remember { mutableStateOf<String?>(null) }
    var confirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun reload() {
        scope.launch {
            if (embeddedAdminSection) {
                // Do not flip loading: the spinner branch unmounts the embedded
                // tab and wipes its editor/search state. It reloads itself.
                snapshot = AdminSnapshot()
                errorMsg = null
                loading = false
                return@launch
            }
            loading = true
            errorMsg = null
            repository.loadSnapshot().fold(
                onSuccess = { snapshot = it },
                onFailure = { errorMsg = it.message ?: "Admin access required" }
            )
            loading = false
        }
    }

    fun askForConfirmation(message: String, action: () -> Unit) {
        confirmMessage = message
        confirmAction = action
    }

    fun runAdminAction(successMessage: String, action: suspend () -> Result<*>) {
        scope.launch {
            action().fold(
                onSuccess = {
                    snackbarHostState.showSnackbar(successMessage)
                    reload()
                },
                onFailure = { error ->
                    snackbarHostState.showSnackbar(error.message ?: "Admin action failed")
                }
            )
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                snapshot = null
                errorMsg = null
                loading = true
                reload()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            snapshot = null
            errorMsg = null
            loading = true
            reload()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (confirmMessage != null) {
        AlertDialog(
            onDismissRequest = { confirmMessage = null; confirmAction = null },
            containerColor = BanterSurface,
            title = { Text("Confirm admin action", color = BanterText, fontWeight = FontWeight.Medium) },
            text = { Text(confirmMessage.orEmpty(), color = BanterMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        val action = confirmAction
                        confirmMessage = null
                        confirmAction = null
                        action?.invoke()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Confirm") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMessage = null; confirmAction = null }, modifier = Modifier.heightIn(min = 48.dp)) {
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
                        Text(
                            if (embeddedAdminSection) activeTab.label else "Admin Center",
                            color = BanterText,
                            fontWeight = FontWeight.Medium,
                            fontSize = 18.sp
                        )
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
            if (!embeddedAdminSection) {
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
                                        AdminStatTile("Total Users", s.metrics.totalUsers.toString(), Modifier.weight(1f))
                                        AdminStatTile("New This Week", s.metrics.newUsers7d.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Total Posts", s.metrics.totalPosts.toString(), Modifier.weight(1f))
                                        AdminStatTile("Music Releases", s.metrics.totalSongs.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Active Lives", s.metrics.activeLives.toString(), Modifier.weight(1f))
                                        AdminStatTile("Flagged Content", s.metrics.flaggedPosts.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Verifications", s.metrics.pendingVerifications.toString(), Modifier.weight(1f))
                                        AdminStatTile("Payouts Queue", s.metrics.pendingPayouts.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    AdminStatTile("Suspended Accounts", s.metrics.burnedUsers.toString(), Modifier.fillMaxWidth())
                                }
                                item { Text("Invite & Win", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Active Monthly Leaderboards", s.metrics.activeInviteCampaigns.toString(), Modifier.weight(1f))
                                        AdminStatTile("Draft Monthly Leaderboards", s.metrics.draftInviteCampaigns.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Credited Invites", s.metrics.creditedInvites.toString(), Modifier.weight(1f))
                                        AdminStatTile("Pending Top 5 Rewards", s.metrics.pendingInviteRewards.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    AdminStatTile("Invite Rewards Credited", "KSh ${s.metrics.inviteRewardsCreditedKes.toLong()}", Modifier.fillMaxWidth())
                                }
                                item { Text("Verification Badges", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Permanent Badges Sold", s.metrics.paidPermanentBadges.toString(), Modifier.weight(1f))
                                        AdminStatTile("Pending Badge Orders", s.metrics.pendingBadgeOrders.toString(), Modifier.weight(1f))
                                    }
                                }
                                item {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AdminStatTile("Pending ID Reviews", s.metrics.pendingBadgeIdentityReviews.toString(), Modifier.weight(1f))
                                        AdminStatTile("Permanent Revenue", "KSh ${s.metrics.permanentBadgeRevenueKes.toLong()}", Modifier.weight(1f))
                                    }
                                }
                                item {
                                    AdminStatTile("Subscription Revenue", "KSh ${s.metrics.subscriptionBadgeRevenueKes.toLong()}", Modifier.fillMaxWidth())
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

                        AdminTab.BADGES -> {
                            NativeBadgeAdminTab(
                                onMessage = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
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
                                        EmptyStateBlock(Icons.Filled.Check, "No flagged content", "Posts flagged by the safety system appear here.")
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
                                                                runAdminAction("Safety flag cleared") { repository.clearSafetyFlag(rep.targetId) }
                                                            }
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                                                        modifier = Modifier.height(48.dp)
                                                    ) { Text("Clear Flag", color = BanterText, fontSize = 12.sp) }
                                                    if (rep.contentType == "post" && rep.targetId.isNotBlank()) {
                                                        Button(
                                                            onClick = {
                                                                askForConfirmation("Permanently delete this flagged post and its associated media?") {
                                                                runAdminAction("Flagged post deleted") { repository.moderatePost(rep.targetId, "delete") }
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
                                                        runAdminAction(if (u.isVerified) "Verification removed" else "Verification granted") { repository.setVerificationBadge(u.userId, !u.isVerified) }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(if (u.isVerified) "Unverify" else "Verify", color = BanterText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                            }
                                            TextButton(
                                                onClick = {
                                                    askForConfirmation(
                                                        if (u.isBurned) "Restore this account and remove its 90-day suspension?" else "Suspend this account for 90 days. Permanent deletion is not automatic yet and requires a separate review."
                                                    ) {
                                                        runAdminAction(if (u.isBurned) "Account restored" else "Account suspended") {
                                                            repository.setBurnStatus(u.userId, !u.isBurned, "Admin review")
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(if (u.isBurned) "Restore" else "Suspend", color = BanterRed, fontSize = 12.sp)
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
                                                IconButton(onClick = { runAdminAction("Verification approved") { repository.setVerificationBadge(vr.userId, true, vr.id) } }) {
                                                    Icon(Icons.Filled.Check, contentDescription = "Approve", tint = Color(0xFF16A34A))
                                                }
                                                IconButton(onClick = { runAdminAction("Verification rejected") { repository.setVerificationBadge(vr.userId, false, vr.id) } }) {
                                                    Icon(Icons.Filled.Close, contentDescription = "Reject", tint = BanterRed)
                                                }
                                            }
                                        }
                                    }
                                }

                                item {
                                    Spacer(Modifier.height(6.dp))
                                    Text("Creator Payout Requests", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                }
                                if (s.withdrawals.isEmpty()) {
                                    item { Text("No creator payout requests yet.", color = BanterMuted, fontSize = 13.sp) }
                                } else {
                                    items(s.withdrawals, key = { "w_${it.id}" }) { w ->
                                        Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("${w.currencyCode} ${String.format(Locale.US, "%,.2f", w.amount)} • ${w.payoutMethod.uppercase()}", color = BanterText, fontWeight = FontWeight.Medium)
                                                    Text("${w.destination.ifBlank { w.userId.take(8) }} • ${w.status.uppercase()}", color = BanterMuted, fontSize = 12.sp)
                                                }
                                                Text(
                                                    if (w.status == "pending" || w.status == "processing") "Provider confirmation required" else "Provider status recorded",
                                                    color = BanterMuted, fontSize = 10.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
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
                                                onClick = {
                                                    askForConfirmation("This will immediately end every currently active BanterLore livestream. Continue?") {
                                                        runAdminAction("All active livestreams ended") { repository.endAllLiveStreams() }
                                                    }
                                                },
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
                                                    onClick = { runAdminAction("Livestream ended") { repository.endLiveStream(live.id) } },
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
                                                        runAdminAction(if (song.isActive) "Release placed on hold" else "Release approved") { repository.moderateSong(song.id, if (song.isActive) "hold" else "approve") }
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text(if (song.isActive) "Hold" else "Approve", color = BanterText, fontSize = 12.sp) }
                                            IconButton(onClick = {
                                                askForConfirmation("Permanently delete the release ‘${song.title}’ and its stored media?") {
                                                    runAdminAction("Release deleted") { repository.moderateSong(song.id, "delete") }
                                                }
                                            }) {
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
                                                    runAdminAction(if (next == "restore") "Post restored" else "Post blurred") { repository.moderatePost(post.id, next) }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text(if (post.moderationStatus == "blurred") "Restore" else "Blur", color = BanterRed, fontSize = 12.sp) }
                                            IconButton(onClick = {
                                                askForConfirmation("Permanently delete this post and its associated media?") {
                                                    runAdminAction("Post deleted") { repository.moderatePost(post.id, "delete") }
                                                }
                                            }) {
                                                Icon(Icons.Filled.Delete, contentDescription = "Delete post", tint = BanterRed)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        AdminTab.ALGORITHM -> {
                            NativeAlgorithmAdminTab(
                                repository = repository,
                                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                        }

                        AdminTab.CURRENCY -> {
                            NativeCurrencyAdminTab(
                                repository = repository,
                                // Snackbar only: reload() here unmounted the currency tab
                                // and wiped the loaded editor. The tab reloads itself.
                                onMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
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
