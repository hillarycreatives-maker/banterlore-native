package com.banterlore.app.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.banterlore.app.player.NativeAudioManager
import com.banterlore.app.utils.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeProfileScreen(
    bundle: ProfileBundle?,
    loading: Boolean,
    errorMessage: String?,
    repository: SupabaseProfileRepository,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBlockedUsers: () -> Unit,
    onOpenTransactions: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenAdmin: () -> Unit,
    onOpenMessage: (userId: String, name: String, avatar: String?) -> Unit,
    onOpenPost: (postId: String) -> Unit,
    onProfileMutated: (ProfileBundle) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioState by NativeAudioManager.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var activeTab by remember { mutableStateOf(ProfileTab.POSTS) }
    var showMenu by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var reportReason by remember { mutableStateOf("") }

    BackHandler(enabled = showReportDialog) { showReportDialog = false }

    if (showReportDialog && bundle != null) {
        AlertDialog(
            onDismissRequest = { showReportDialog = false },
            containerColor = BanterSurface,
            title = { Text("Report ${bundle.profile.displayName}", color = BanterText, fontWeight = FontWeight.Medium) },
            text = {
                OutlinedTextField(
                    value = reportReason,
                    onValueChange = { reportReason = it },
                    label = { Text("Reason") },
                    placeholder = { Text("Spam, harassment, impersonation...") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val r = reportReason
                        showReportDialog = false
                        reportReason = ""
                        scope.launch {
                            repository.reportUser(bundle.profile.userId, r).fold(
                                onSuccess = { snackbarHostState.showSnackbar("Report submitted to moderation.") },
                                onFailure = { snackbarHostState.showSnackbar(it.message ?: "Could not report") }
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Submit") }
            },
            dismissButton = {
                TextButton(onClick = { showReportDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) {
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
                    IconButton(onClick = onBack, modifier = Modifier.testTag("profile_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                title = {
                    Text(
                        text = bundle?.profile?.let {
                            if (it.username.isNotBlank()) "@${it.username}" else it.displayName
                        } ?: "Profile",
                        color = BanterText,
                        fontWeight = FontWeight.Medium,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    val prof = bundle?.profile
                    IconButton(
                        onClick = onRetry,
                        enabled = !loading,
                        modifier = Modifier.testTag("profile_refresh_button")
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = BanterRed,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = "Refresh profile and view counts",
                                tint = BanterText
                            )
                        }
                    }
                    if (prof != null && prof.isOwnProfile) {
                        if (prof.isAdmin) {
                            IconButton(onClick = onOpenAdmin, modifier = Modifier.testTag("profile_admin_button")) {
                                Icon(Icons.Filled.AdminPanelSettings, contentDescription = "Admin Center", tint = BanterRed)
                            }
                        }
                        IconButton(onClick = onOpenDashboard, modifier = Modifier.testTag("profile_dashboard_button")) {
                            Icon(Icons.Filled.Analytics, contentDescription = "Creator Dashboard", tint = BanterText)
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }, modifier = Modifier.testTag("profile_more_button")) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Profile menu", tint = BanterText)
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Edit Profile") },
                                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        onOpenSettings()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Blocked Users") },
                                    leadingIcon = { Icon(Icons.Filled.Block, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        onOpenBlockedUsers()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Transactions") },
                                    leadingIcon = { Icon(Icons.Filled.ReceiptLong, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        onOpenTransactions()
                                    }
                                )
                            }
                        }
                    } else if (prof != null) {
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Profile options", tint = BanterText)
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (prof.isBlocked) "Unblock user" else "Block user") },
                                    leadingIcon = { Icon(Icons.Filled.Block, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        scope.launch {
                                            repository.toggleBlock(prof.userId, prof.isBlocked).onSuccess { nowBlocked ->
                                                onProfileMutated(bundle.copy(profile = prof.copy(isBlocked = nowBlocked)))
                                                snackbarHostState.showSnackbar(if (nowBlocked) "User blocked" else "User unblocked")
                                            }
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Report user") },
                                    leadingIcon = { Icon(Icons.Filled.Flag, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        showReportDialog = true
                                    }
                                )
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        when {
            loading -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BanterRed)
                }
            }
            errorMessage != null || bundle == null -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    ErrorRetryBlock(message = errorMessage ?: "Unable to load profile", onRetry = onRetry)
                }
            }
            else -> {
                val p = bundle.profile
                val activePosts = if (activeTab == ProfileTab.FAVORITES) bundle.favorites else bundle.posts

                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    item(span = { GridItemSpan(3) }) {
                        ProfileHeaderSection(
                            p = p,
                            onEditSettings = onOpenSettings,
                            onDashboard = onOpenDashboard,
                            onAdmin = onOpenAdmin,
                            onMessage = { onOpenMessage(p.userId, p.displayName, p.avatarUrl) },
                            onToggleFollow = {
                                scope.launch {
                                    repository.toggleFollow(p.userId, p.isFollowing).fold(
                                        onSuccess = { nowFollowing ->
                                            val delta = if (nowFollowing) 1L else -1L
                                            onProfileMutated(
                                                bundle.copy(
                                                    profile = p.copy(
                                                        isFollowing = nowFollowing,
                                                        followersCount = (p.followersCount + delta).coerceAtLeast(0L)
                                                    )
                                                )
                                            )
                                        },
                                        onFailure = { snackbarHostState.showSnackbar(it.message ?: "Action failed") }
                                    )
                                }
                            }
                        )
                    }

                    item(span = { GridItemSpan(3) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProfileTab.entries.forEach { tab ->
                                val count = when (tab) {
                                    ProfileTab.POSTS -> bundle.posts.size
                                    ProfileTab.MUSIC -> bundle.songs.size
                                    ProfileTab.FAVORITES -> bundle.favorites.size
                                }
                                FilterChip(
                                    selected = tab == activeTab,
                                    onClick = { activeTab = tab },
                                    label = { Text("${tab.label} ($count)", fontWeight = FontWeight.Medium) },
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
                    }

                    if (activeTab == ProfileTab.MUSIC) {
                        if (bundle.songs.isEmpty()) {
                            item(span = { GridItemSpan(3) }) {
                                EmptyStateBlock(
                                    icon = Icons.Filled.MusicNote,
                                    title = "No published tracks",
                                    subtitle = "Songs uploaded by ${p.displayName} appear here."
                                )
                            }
                        } else {
                            items(bundle.songs, key = { "song_${it.id}" }, span = { GridItemSpan(3) }) { song ->
                                val isPlaying = audioState.trackId == song.id && audioState.isPlaying
                                Surface(
                                    onClick = {
                                        if (isPlaying) NativeAudioManager.pause()
                                        else NativeAudioManager.play(context, song.audioUrl, song.title, song.artistName, song.coverUrl.orEmpty(), song.id)
                                    },
                                    color = BanterSurface,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(BanterSurfaceVariant),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.MusicNote, contentDescription = song.title, tint = BanterRed)
                                            if (!song.coverUrl.isNullOrBlank()) {
                                                AsyncImage(model = song.coverUrl, contentDescription = song.title, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                                            }
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(song.title, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${formatCompactCount(song.playCount)} plays", color = BanterMuted, fontSize = 12.sp)
                                        }
                                        IconButton(onClick = {
                                            if (isPlaying) NativeAudioManager.pause()
                                            else NativeAudioManager.play(context, song.audioUrl, song.title, song.artistName, song.coverUrl.orEmpty(), song.id)
                                        }) {
                                            Icon(
                                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                                contentDescription = if (isPlaying) "Pause" else "Play",
                                                tint = BanterRed
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (activePosts.isEmpty()) {
                            item(span = { GridItemSpan(3) }) {
                                EmptyStateBlock(
                                    icon = Icons.Filled.VideoLibrary,
                                    title = if (activeTab == ProfileTab.FAVORITES) "No favorites yet" else "No posts yet",
                                    subtitle = if (activeTab == ProfileTab.FAVORITES) "Saved posts appear here." else "Videos and posts shared by ${p.displayName} appear here."
                                )
                            }
                        } else {
                            items(activePosts, key = { "${activeTab.name}_${it.id}" }) { post ->
                                Box(
                                    modifier = Modifier
                                        .aspectRatio(0.75f)
                                        .background(BanterSurface)
                                        .clickable {
                                            NativeAudioManager.pause()
                                            onOpenPost(post.id)
                                        }
                                ) {
                                    if (!post.thumbnailUrl.isNullOrBlank()) {
                                        AsyncImage(
                                            model = post.thumbnailUrl,
                                            contentDescription = post.caption.ifBlank { "Post" },
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                                            Text(post.caption.take(40), color = BanterText, fontSize = 11.sp, maxLines = 3)
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))))
                                            .padding(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                        Spacer(Modifier.width(2.dp))
                                        Text(formatCompactCount(post.viewsCount), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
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
private fun ProfileHeaderSection(
    p: ProfileSummary,
    onEditSettings: () -> Unit,
    onDashboard: () -> Unit,
    onAdmin: () -> Unit,
    onMessage: () -> Unit,
    onToggleFollow: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp)
                .background(Brush.horizontalGradient(listOf(BanterSurfaceVariant, BanterSurface)))
        ) {
            if (!p.coverPhotoUrl.isNullOrBlank()) {
                AsyncImage(
                    model = p.coverPhotoUrl,
                    contentDescription = "Cover photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().offset(y = (-28).dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box {
                    BanterLoreAvatar(p.avatarUrl, p.displayName, size = 84.dp, showRing = p.isOnline)
                    if (p.isLive) {
                        Surface(
                            modifier = Modifier.align(Alignment.BottomCenter).offset(y = 7.dp),
                            color = BanterRed,
                            shape = RoundedCornerShape(6.dp),
                            border = androidx.compose.foundation.BorderStroke(2.dp, BanterBg)
                        ) {
                            Text(
                                "LIVE",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else if (p.isOnline) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF22C55E))
                                .border(3.dp, BanterBg, CircleShape)
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (p.isOwnProfile) {
                        Button(
                            onClick = onEditSettings,
                            colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(48.dp).testTag("profile_edit_button")
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = null, tint = BanterText, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Edit & Settings", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        }
                    } else {
                        Button(
                            onClick = onToggleFollow,
                            colors = ButtonDefaults.buttonColors(containerColor = if (p.isFollowing) BanterSurfaceVariant else BanterRed),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(48.dp).testTag("profile_follow_button")
                        ) {
                            Text(
                                if (p.isFollowing) "Following" else "Follow",
                                color = if (p.isFollowing) BanterText else Color.White,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        FilledTonalButton(
                            onClick = onMessage,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = BanterSurfaceVariant),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.height(48.dp).testTag("profile_message_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Message, contentDescription = "Message", tint = BanterText, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            Column(Modifier.offset(y = (-14).dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.displayName, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 20.sp)
                    if (p.isVerified) {
                        Spacer(Modifier.width(6.dp))
                        VerifiedCheckIcon(size = 18.dp)
                    }
                }
                if (p.username.isNotBlank()) {
                    Text("@${p.username}", color = BanterMuted, fontSize = 13.sp)
                }
                if (p.bio.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(p.bio, color = BanterText, fontSize = 13.sp, lineHeight = 18.sp)
                }
                Spacer(Modifier.height(14.dp))
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        StatCell("Followers", formatCompactCount(p.followersCount))
                        StatCell("Following", formatCompactCount(p.followingCount))
                        StatCell("Total Views", formatCompactCount(p.totalViewsCount))
                    }
                }
                if (p.isOwnProfile) {
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onDashboard,
                            colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(Icons.Filled.Analytics, contentDescription = null, tint = BanterRed, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Dashboard", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        }
                        if (p.isAdmin) {
                            Button(
                                onClick = onAdmin,
                                colors = ButtonDefaults.buttonColors(containerColor = BanterRed.copy(alpha = 0.14f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).height(48.dp)
                            ) {
                                Icon(Icons.Filled.AdminPanelSettings, contentDescription = null, tint = BanterRed, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Admin Center", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 16.sp)
        Text(label, color = BanterMuted, fontSize = 11.sp)
    }
}
