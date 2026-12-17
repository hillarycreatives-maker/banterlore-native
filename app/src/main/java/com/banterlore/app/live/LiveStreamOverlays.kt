package com.banterlore.app.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

private val BrandRed = Color(0xFFE11D48)
private val SurfaceDark = Color(0xFF141418)
private val SurfaceElevated = Color(0xFF1F1F26)
private val BorderSubtle = Color(0x1FFFFFFF)
private val TextSecondary = Color(0xFF9CA3AF)
private val TextSoft = Color(0xFFE5E7EB)

fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "%02d:%02d".format(m, s)
}

@Composable
fun LiveTopHud(
    ui: LiveUiState,
    agora: AgoraStatusState,
    onNextPartner: () -> Unit,
    onEndOrLeave: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenShare: () -> Unit,
    onToggleHalfMode: () -> Unit,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Return button (viewer) + LIVE pill + Host badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (ui.role == LiveRole.VIEWER) {
                    IconButton(
                        onClick = onEndOrLeave,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f))
                            .testTag("live_return_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Return",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(BrandRed)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black)
                    }
                    if (ui.role == LiveRole.HOST) {
                        Text(
                            formatDuration(ui.elapsedSeconds),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                        .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp)
                ) {
                    if (!ui.hostAvatarUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = ui.hostAvatarUrl,
                            contentDescription = ui.hostDisplayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                        )
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(SurfaceElevated)
                        ) {
                            Text(
                                ui.hostDisplayName.take(1).uppercase(),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        ui.hostDisplayName,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 105.dp)
                    )
                }
            }

            // Right: Rooms Next, Half-Mode (viewer only), End/Close, 3-dots
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (ui.role == LiveRole.HOST && ui.mode == LiveMode.ROOMS) {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .testTag("rooms_next_button")
                            .clickable(onClick = onNextPartner)
                    ) {
                        Text(
                            "Next >",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                if (ui.role == LiveRole.VIEWER && ui.mode != LiveMode.TOGETHER) {
                    IconButton(
                        onClick = onToggleHalfMode,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f))
                            .testTag("viewer_half_mode_button")
                    ) {
                        Icon(
                            if (ui.viewerHalfMode) Icons.Filled.Fullscreen else Icons.Filled.ViewAgenda,
                            contentDescription = if (ui.viewerHalfMode) "Fullscreen" else "Half mode recommendations",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Surface(
                    color = if (ui.role == LiveRole.HOST) BrandRed else Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .testTag("end_or_leave_live_button")
                        .clickable(onClick = onEndOrLeave)
                ) {
                    Text(
                        if (ui.role == LiveRole.HOST) "End" else "Leave",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                IconButton(
                    onClick = onOpenShare,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .testTag("live_top_share_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share livestream", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onOpenMenu,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .testTag("live_more_menu_button")
                ) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        }

        // Stats strip: viewers, likes, coins, connection badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.54f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Filled.Visibility, contentDescription = "Viewers", tint = Color.White, modifier = Modifier.size(13.dp))
                    Text("${ui.viewerCount}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Filled.Favorite, contentDescription = "Likes", tint = Color.White, modifier = Modifier.size(13.dp))
                    Text("${ui.likesCount}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Filled.MonetizationOn, contentDescription = "Coins", tint = Color.White, modifier = Modifier.size(13.dp))
                    Text("${ui.coinsReceived}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (agora.channelJoined) Color(0xFF22C55E) else Color.White.copy(alpha = 0.45f))
                )
            }
        }

        if (ui.title.isNotBlank()) {
            Text(
                text = ui.title,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }

        // Visible diagnostic banner whenever Agora or Token Server reports an issue (never silent!)
        val banner = agora.errorMessage ?: ui.statusBanner
        if (!banner.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEB1C1418))
                    .border(1.dp, BrandRed.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    banner,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Retry",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(BrandRed)
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
fun LiveBottomChatAndControls(
    ui: LiveUiState,
    agora: AgoraStatusState,
    onSendChat: (String) -> Unit,
    onSendLike: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleMic: () -> Unit,
    onToggleCamera: () -> Unit,
    onToggleRemoteAudio: () -> Unit,
    onOpenGifts: () -> Unit,
    onOpenShare: () -> Unit,
    onRequestSeat: () -> Unit,
    onVotePoll: (Int) -> Unit,
    onClosePoll: () -> Unit
) {
    var draft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f), Color.Black.copy(alpha = 0.88f))
                )
            )
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Active Live Poll Card
        ui.activePoll?.let { poll ->
            Surface(
                color = SurfaceDark.copy(alpha = 0.94f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp))
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("POLL: ${poll.question}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (ui.role == LiveRole.HOST) {
                            Text(
                                "Close",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable(onClick = onClosePoll).padding(4.dp)
                            )
                        }
                    }
                    val totalVotes = poll.votes.values.sum().coerceAtLeast(1)
                    poll.options.forEachIndexed { idx, opt ->
                        val count = poll.votes[idx] ?: 0
                        val pct = if (poll.votes.isEmpty()) 0 else (count * 100) / totalVotes
                        val chosen = poll.myVoteIndex == idx
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (chosen) Color.White else Color.White.copy(alpha = 0.08f))
                                .clickable(enabled = poll.myVoteIndex == null) { onVotePoll(idx) }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(opt, color = if (chosen) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            if (poll.myVoteIndex != null || ui.role == LiveRole.HOST) {
                                Text("$pct% ($count)", color = if (chosen) Color.Black else TextSoft, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // Scrollable chat list + Welcome message
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = if (ui.viewerHalfMode || ui.mode == LiveMode.TOGETHER) 96.dp else 155.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            item(key = "welcome_banner") {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    ) {
                        Text("B", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Black)
                    }
                    Column {
                        Text("BanterLore Live", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(
                            ui.welcomeMessage.ifBlank { "Welcome! Keep live fun, respectful, and interactive." },
                            color = TextSoft,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            items(ui.chatMessages, key = { it.id }) { msg ->
                val isGift = !msg.giftName.isNullOrBlank()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isGift) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.56f)
                        )
                        .border(
                            1.dp,
                            if (isGift) Color.White.copy(alpha = 0.35f) else BorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        "${msg.displayName}:",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (isGift) "${msg.text} ${msg.giftEmoji.orEmpty()}" else msg.text,
                        color = TextSoft,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Quick action pills (Host: Flip / Mic / Cam; Viewer: Gift / Sound / Join Together)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (ui.role == LiveRole.HOST || ui.viewerJoinedSeat) {
                QuickControlPill(Icons.Filled.Cameraswitch, "Flip", false, onFlipCamera)
                QuickControlPill(
                    if (agora.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                    if (agora.isMicMuted) "Muted" else "Mic",
                    agora.isMicMuted,
                    onToggleMic
                )
                QuickControlPill(
                    if (agora.isCameraMuted) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                    if (agora.isCameraMuted) "Cam Off" else "Cam",
                    agora.isCameraMuted,
                    onToggleCamera
                )
            } else {
                QuickControlPill(
                    if (agora.isRemoteAudioMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    if (agora.isRemoteAudioMuted) "Muted" else "Sound",
                    agora.isRemoteAudioMuted,
                    onToggleRemoteAudio
                )
                QuickControlPill(Icons.Filled.CardGiftcard, "Gift", false, onOpenGifts)
                if (ui.mode == LiveMode.TOGETHER && !ui.viewerJoinedSeat) {
                    QuickControlPill(Icons.Filled.PersonAdd, "Join Seat", false, onRequestSeat)
                }
            }
            QuickControlPill(Icons.Filled.Share, "Share", false, onOpenShare)
        }

        // Comment Input + Heart Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(140) },
                placeholder = { Text("Write a comment...", color = Color.Gray, fontSize = 13.sp) },
                singleLine = true,
                shape = RoundedCornerShape(999.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color.White,
                    focusedTextColor = Color.Black,
                    unfocusedTextColor = Color.Black,
                    focusedBorderColor = Color.White,
                    unfocusedBorderColor = Color.White
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("live_chat_input")
            )
            if (draft.isNotBlank()) {
                IconButton(
                    onClick = {
                        onSendChat(draft)
                        draft = ""
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .testTag("live_chat_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send comment", tint = Color.Black)
                }
            }
            IconButton(
                onClick = onSendLike,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(BrandRed)
                    .testTag("live_heart_button")
            ) {
                Icon(Icons.Filled.Favorite, contentDescription = "Like stream", tint = Color.White)
            }
        }
    }
}

@Composable
private fun QuickControlPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    activeAlert: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (activeAlert) BrandRed else Color.Black.copy(alpha = 0.64f))
            .border(1.dp, BorderSubtle, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(15.dp))
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveOptionsSheet(
    ui: LiveUiState,
    agora: AgoraStatusState,
    onDismiss: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleMic: () -> Unit,
    onToggleCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onOpenEditDetails: () -> Unit,
    onOpenCreatePoll: () -> Unit,
    onOpenQa: () -> Unit,
    onOpenGuests: () -> Unit,
    onOpenShare: () -> Unit,
    onRefreshStream: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                if (ui.role == LiveRole.HOST) "Broadcast Controls" else "Stream Options",
                fontSize = 16.sp,
                fontWeight = FontWeight.Black,
                color = Color.White
            )
            Spacer(Modifier.height(4.dp))
            SheetRowItem(Icons.Filled.Share, "Share Livestream") {
                onDismiss(); onOpenShare()
            }
            if (ui.role == LiveRole.HOST) {
                SheetRowItem(Icons.Filled.Cameraswitch, "Flip Camera (${if (agora.isFrontCamera) "Front" else "Back"})") {
                    onDismiss(); onFlipCamera()
                }
                SheetRowItem(if (agora.isMicMuted) Icons.Filled.MicOff else Icons.Filled.Mic, if (agora.isMicMuted) "Unmute Microphone" else "Mute Microphone") {
                    onDismiss(); onToggleMic()
                }
                SheetRowItem(if (agora.isCameraMuted) Icons.Filled.VideocamOff else Icons.Filled.Videocam, if (agora.isCameraMuted) "Turn Camera On" else "Turn Camera Off") {
                    onDismiss(); onToggleCamera()
                }
                if (!agora.isFrontCamera) {
                    SheetRowItem(Icons.Filled.FlashOn, if (agora.isTorchOn) "Turn Flashlight Off" else "Turn Flashlight On") {
                        onDismiss(); onToggleTorch()
                    }
                }
                SheetRowItem(Icons.Filled.Edit, "Edit Title & Welcome Message") {
                    onDismiss(); onOpenEditDetails()
                }
                SheetRowItem(Icons.Filled.Poll, "Create Live Poll") {
                    onDismiss(); onOpenCreatePoll()
                }
                SheetRowItem(Icons.Filled.QuestionAnswer, "Questions & Answers (${ui.questions.size})") {
                    onDismiss(); onOpenQa()
                }
                if (ui.mode == LiveMode.TOGETHER) {
                    SheetRowItem(Icons.Filled.Groups, "Guests & Join Requests (${ui.togetherRequests.size})") {
                        onDismiss(); onOpenGuests()
                    }
                }
            } else {
                SheetRowItem(Icons.Filled.QuestionAnswer, "Ask a Question (${ui.questions.size})") {
                    onDismiss(); onOpenQa()
                }
            }
            SheetRowItem(Icons.Filled.Refresh, "Refresh Live Connection") {
                onDismiss(); onRefreshStream()
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SheetRowItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
    ) {
        Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun EndStreamConfirmDialog(
    onDismiss: () -> Unit,
    onConfirmEnd: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        title = { Text("End Livestream?", fontWeight = FontWeight.Black) },
        text = { Text("Are you sure you want to end your live broadcast?") },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("No", color = Color.White) }
        },
        confirmButton = {
            Button(
                onClick = onConfirmEnd,
                colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                modifier = Modifier.testTag("confirm_end_stream_button")
            ) {
                Text("Yes, End", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun LeaveStreamConfirmDialog(
    onDismiss: () -> Unit,
    onConfirmLeave: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        title = { Text("Exit Livestream?", fontWeight = FontWeight.Black) },
        text = { Text("Are you sure you want to exit this livestream?") },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("No", color = Color.White) }
        },
        confirmButton = {
            Button(
                onClick = onConfirmLeave,
                colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                modifier = Modifier.testTag("confirm_leave_stream_button")
            ) {
                Text("Yes, Exit", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun EditDetailsDialog(
    initialTitle: String,
    initialWelcome: String,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    var welcome by remember { mutableStateOf(initialWelcome) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        titleContentColor = Color.White,
        title = { Text("Edit Stream Details", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(75) },
                    label = { Text("Stream Title") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = welcome,
                    onValueChange = { welcome = it.take(160) },
                    label = { Text("Welcome Message") },
                    maxLines = 3
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) } },
        confirmButton = {
            Button(
                onClick = { onSave(title, welcome); onDismiss() },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
            ) { Text("Save", fontWeight = FontWeight.Bold) }
        }
    )
}

@Composable
fun CreatePollDialog(
    onDismiss: () -> Unit,
    onCreate: (String, List<String>) -> Unit
) {
    var question by remember { mutableStateOf("") }
    var opt1 by remember { mutableStateOf("") }
    var opt2 by remember { mutableStateOf("") }
    var opt3 by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        titleContentColor = Color.White,
        title = { Text("Create Live Poll", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = question, onValueChange = { question = it }, label = { Text("Question") }, singleLine = true)
                OutlinedTextField(value = opt1, onValueChange = { opt1 = it }, label = { Text("Option 1") }, singleLine = true)
                OutlinedTextField(value = opt2, onValueChange = { opt2 = it }, label = { Text("Option 2") }, singleLine = true)
                OutlinedTextField(value = opt3, onValueChange = { opt3 = it }, label = { Text("Option 3 (Optional)") }, singleLine = true)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) } },
        confirmButton = {
            Button(
                onClick = {
                    val opts = listOf(opt1, opt2, opt3).filter { it.isNotBlank() }
                    if (question.isNotBlank() && opts.size >= 2) {
                        onCreate(question, opts)
                        onDismiss()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
            ) { Text("Launch Poll", fontWeight = FontWeight.Bold) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaBottomSheet(
    ui: LiveUiState,
    onDismiss: () -> Unit,
    onSubmitQuestion: (String) -> Unit
) {
    var qDraft by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SurfaceDark, contentColor = Color.White) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Questions & Answers", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            LazyColumn(modifier = Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.questions.isEmpty()) {
                    item { Text("No questions yet. Ask something below!", color = TextSecondary, fontSize = 13.sp) }
                }
                items(ui.questions, key = { it.id }) { q ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SurfaceElevated)
                            .padding(10.dp)
                    ) {
                        Text(q.displayName, color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text(q.question, color = Color.White, fontSize = 13.sp)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = qDraft,
                    onValueChange = { qDraft = it.take(140) },
                    placeholder = { Text("Ask a question...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        if (qDraft.isNotBlank()) {
                            onSubmitQuestion(qDraft)
                            qDraft = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                ) { Text("Ask", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TogetherGuestsSheet(
    ui: LiveUiState,
    onDismiss: () -> Unit,
    onAccept: (TogetherJoinRequest) -> Unit,
    onDecline: (String) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SurfaceDark, contentColor = Color.White) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Together Guests (${ui.togetherGuests.size}/${ui.togetherSlots})", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (ui.togetherRequests.isEmpty()) {
                Text("No pending join requests right now. Viewers can tap 'Join Seat' to request a spot.", color = TextSecondary, fontSize = 13.sp)
            } else {
                ui.togetherRequests.forEach { req ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceElevated)
                            .padding(12.dp)
                    ) {
                        Text(req.displayName, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onDecline(req.userId) }) { Text("Decline", color = Color.White, fontSize = 12.sp) }
                            Button(
                                onClick = { onAccept(req) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                            ) { Text("Accept", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GiftPickerSheet(
    walletBalance: Double,
    walletLoaded: Boolean,
    sendingGift: Boolean,
    onDismiss: () -> Unit,
    onSendGift: (LiveGiftItem) -> Unit,
    onTopUpCoins: () -> Unit
) {
    val balDisplay = if (walletBalance == walletBalance.toLong().toDouble()) {
        "${walletBalance.toLong()}"
    } else {
        String.format(java.util.Locale.US, "%.2f", walletBalance)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = SurfaceDark, contentColor = Color.White) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("Send a BanterLore Gift", fontSize = 16.sp, fontWeight = FontWeight.Black)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(
                            Icons.Filled.MonetizationOn,
                            contentDescription = "Your coins",
                            tint = Color(0xFFFBBF24),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            if (walletLoaded) "Balance: $balDisplay coins" else "Checking balance...",
                            color = if (walletLoaded && walletBalance <= 0.0) Color(0xFFF87171) else Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Button(
                    onClick = {
                        onDismiss()
                        onTopUpCoins()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("gift_sheet_topup_button")
                ) {
                    Text("Top Up", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (walletLoaded && walletBalance < 1.0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(BrandRed.copy(alpha = 0.16f))
                        .border(1.dp, BrandRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = Color(0xFFFCA5A5), modifier = Modifier.size(16.dp))
                    Text(
                        "You have 0 coins. Top up coins to send gifts to creators.",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(290.dp)
            ) {
                items(BanterLiveGifts.catalog, key = { it.id }) { gift ->
                    val canAfford = !walletLoaded || walletBalance >= gift.coins.toDouble()
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (canAfford) SurfaceElevated else Color(0xFF121216))
                            .border(
                                1.dp,
                                if (canAfford) Color.White.copy(alpha = 0.16f) else BorderSubtle,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable(enabled = !sendingGift) {
                                onSendGift(gift)
                                onDismiss()
                            }
                            .padding(10.dp)
                            .testTag("gift_item_${gift.id}")
                    ) {
                        Text(gift.emoji, fontSize = 26.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            gift.name,
                            color = if (canAfford) Color.White else TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${gift.coins} coins",
                            color = if (canAfford) Color(0xFFFBBF24) else Color(0xFFF87171),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun InsufficientCoinsDialog(
    currentBalance: Double,
    requiredCoins: Int,
    onDismiss: () -> Unit,
    onTopUp: () -> Unit
) {
    val balText = if (currentBalance == currentBalance.toLong().toDouble()) {
        "${currentBalance.toLong()}"
    } else {
        String.format(java.util.Locale.US, "%.2f", currentBalance)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.85f),
        title = { Text("Insufficient Coins", fontWeight = FontWeight.Black) },
        text = {
            Text(
                "You currently have $balText coins, but this gift requires $requiredCoins coins. Top up your wallet to send gifts."
            )
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close", color = Color.White) }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onTopUp()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                modifier = Modifier.testTag("insufficient_coins_topup_button")
            ) {
                Text("Top Up Coins", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun StreamEndedSummaryScreen(
    ui: LiveUiState,
    onDone: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0D))
            .padding(24.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(SurfaceDark)
                .border(1.dp, BorderSubtle, RoundedCornerShape(20.dp))
                .padding(24.dp)
        ) {
            Text("Livestream Ended", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(ui.title.ifBlank { "${ui.hostDisplayName}'s Live" }, color = TextSecondary, fontSize = 14.sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                SummaryStat("Duration", formatDuration(ui.elapsedSeconds))
                SummaryStat("Likes", "${ui.likesCount}")
                SummaryStat("Coins", "${ui.coinsReceived}")
            }
            Button(
                onClick = onDone,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("stream_summary_done_button")
            ) {
                Text("Back to BanterLore", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
        Text(label, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
    }
}
