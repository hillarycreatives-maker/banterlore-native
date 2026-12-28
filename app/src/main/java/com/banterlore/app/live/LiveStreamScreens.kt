package com.banterlore.app.live

import android.content.Context
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage

private val BgInk = Color(0xFF0A0A0D)
private val CardDark = Color(0xFF141418)
private val SurfaceElevated = Color(0xFF1F1F26)
private val BorderSubtle = Color(0x1FFFFFFF)
private val BrandRed = Color(0xFFE11D48)
private val TextSecondary = Color(0xFF9CA3AF)
private val TextSoft = Color(0xFFE5E7EB)

@Composable
fun HostSetupWizard(
    ui: LiveUiState,
    agora: AgoraStatusState,
    onClose: () -> Unit,
    onSelectMode: (LiveMode) -> Unit,
    onSetStep: (Int) -> Unit,
    onTitleChange: (String) -> Unit,
    onWelcomeChange: (String) -> Unit,
    onPickCoverPhoto: () -> Unit,
    onClearCoverPhoto: () -> Unit,
    onToggleCameraFacing: () -> Unit,
    onSetTogetherSlots: (Int) -> Unit,
    onToggleGiftGoal: (LiveGiftItem) -> Unit,
    onRemoveGiftGoal: (String) -> Unit,
    onSetGiftCategory: (String) -> Unit,
    onGoLive: (skipGoals: Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgInk)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = {
                    if (ui.setupStep > 1) onSetStep(ui.setupStep - 1) else onClose()
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .testTag("setup_back_or_close_button")
            ) {
                Icon(
                    if (ui.setupStep > 1) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                    contentDescription = if (ui.setupStep > 1) "Back" else "Close",
                    tint = Color.White
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    when (ui.setupStep) {
                        1 -> "Go Live"
                        2 -> "${ui.mode.label} Setup"
                        else -> if (ui.mode == LiveMode.TOGETHER) "Together Stage" else "Gift Targets"
                    },
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "Step ${ui.setupStep} of ${if (ui.mode == LiveMode.ROOMS) 2 else 3}",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            if (ui.setupStep >= 2) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.1f))
                        .clickable(onClick = onToggleCameraFacing)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("setup_flip_camera_button")
                ) {
                    Icon(Icons.Filled.Cameraswitch, contentDescription = "Switch camera", tint = Color.White, modifier = Modifier.size(16.dp))
                    Text(
                        if (agora.isFrontCamera) "Front" else "Back",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            } else {
                Spacer(Modifier.width(44.dp))
            }
        }

        if (!ui.isStarting && !ui.statusBanner.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(BrandRed.copy(alpha = 0.16f))
                    .border(0.6.dp, BrandRed.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("setup_error_banner")
            ) {
                Icon(
                    Icons.Filled.ErrorOutline,
                    contentDescription = "Error",
                    tint = BrandRed,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    ui.statusBanner,
                    color = Color.White,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        when (ui.setupStep) {
            1 -> SetupStep1ModePicker(onSelectMode = onSelectMode)
            2 -> SetupStep2Details(
                ui = ui,
                onTitleChange = onTitleChange,
                onWelcomeChange = onWelcomeChange,
                onPickCoverPhoto = onPickCoverPhoto,
                onClearCoverPhoto = onClearCoverPhoto,
                onNext = {
                    if (ui.mode == LiveMode.ROOMS) {
                        onGoLive(true)
                    } else {
                        onSetStep(3)
                    }
                },
                onQuickGoLive = { onGoLive(true) }
            )
            else -> {
                if (ui.mode == LiveMode.TOGETHER) {
                    SetupStep3TogetherSpots(
                        ui = ui,
                        onSetSlots = onSetTogetherSlots,
                        onGoLive = { onGoLive(true) }
                    )
                } else {
                    SetupStep3GiftGoals(
                        ui = ui,
                        onToggleGiftGoal = onToggleGiftGoal,
                        onRemoveGiftGoal = onRemoveGiftGoal,
                        onSetCategory = onSetGiftCategory,
                        onGoLive = onGoLive
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupStep1ModePicker(
    onSelectMode: (LiveMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Choose Your Livestream",
            color = Color.White,
            fontSize = 21.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(2.dp))

        ModeOptionCard(
            title = "Single Stream",
            subtitle = "Go live solo fullscreen with real-time chat, polls, and gift goals.",
            badge = "SOLO HD",
            icon = Icons.Filled.Videocam,
            tag = "mode_solo_card",
            onClick = { onSelectMode(LiveMode.SOLO) }
        )

        ModeOptionCard(
            title = "Rooms",
            subtitle = "Pair with another creator for a two-person live. Switch partners and layouts while live.",
            badge = "TWO-PERSON LIVE",
            icon = Icons.Filled.Groups,
            tag = "mode_rooms_card",
            onClick = { onSelectMode(LiveMode.ROOMS) }
        )

        ModeOptionCard(
            title = "Together (3–10 Spots)",
            subtitle = "This feature is currently locked and still in production. It will be available in a future update.",
            badge = "IN PRODUCTION · LOCKED",
            icon = Icons.Filled.Groups,
            tag = "mode_together_card",
            enabled = false,
            onClick = { onSelectMode(LiveMode.TOGETHER) }
        )
    }
}

@Composable
private fun ModeOptionCard(
    title: String,
    subtitle: String,
    badge: String,
    icon: ImageVector,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(CardDark.copy(alpha = if (enabled) 1f else 0.62f))
            .border(0.6.dp, BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(tag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(SurfaceElevated)
                .border(0.6.dp, BorderSubtle, RoundedCornerShape(12.dp))
        ) {
            Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                badge,
                color = TextSoft,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(SurfaceElevated)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Text(
                title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = TextSecondary)
    }
}

@Composable
private fun SetupStep2Details(
    ui: LiveUiState,
    onTitleChange: (String) -> Unit,
    onWelcomeChange: (String) -> Unit,
    onPickCoverPhoto: () -> Unit,
    onClearCoverPhoto: () -> Unit,
    onNext: () -> Unit,
    onQuickGoLive: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Host identity card
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(CardDark)
                .border(0.6.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(18.dp))
                .padding(14.dp)
        ) {
            HostAvatarCircle(ui.hostAvatarUrl, ui.hostDisplayName, 44.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(ui.hostDisplayName, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("@${ui.hostUsername} • ${ui.mode.label}", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(SurfaceElevated)
                    .border(0.6.dp, BorderSubtle, RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("HD CAMERA", color = TextSoft, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Optional Cover Photo Picker (Recommendations / Feed ONLY — never covers camera)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(CardDark)
                .border(0.6.dp, BorderSubtle, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Feed Cover Photo (Optional)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Shown only on Recommendations & Live feed. Never covers your camera.",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                if (ui.coverUri != null) {
                    TextButton(onClick = onClearCoverPhoto) {
                        Text("Remove", color = TextSoft, fontWeight = FontWeight.Medium)
                    }
                }
            }

            if (ui.coverUri != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onPickCoverPhoto)
                ) {
                    AsyncImage(
                        model = ui.coverUri,
                        contentDescription = "Selected feed cover photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Tap to change", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onPickCoverPhoto,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("pick_cover_photo_button")
                ) {
                    Icon(Icons.Filled.AddPhotoAlternate, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add Feed Cover Photo", color = Color.White, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Stream Title
        OutlinedTextField(
            value = ui.title,
            onValueChange = onTitleChange,
            label = { Text("Livestream Title") },
            placeholder = { Text("What are we talking about live?") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedContainerColor = CardDark,
                unfocusedContainerColor = CardDark,
                focusedBorderColor = Color.White.copy(alpha = 0.75f),
                unfocusedBorderColor = BorderSubtle,
                focusedLabelColor = Color.White,
                unfocusedLabelColor = TextSecondary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stream_title_input")
        )

        // Welcome Message
        OutlinedTextField(
            value = ui.welcomeMessage,
            onValueChange = onWelcomeChange,
            label = { Text("Welcome Message (Optional)") },
            placeholder = { Text("Say hello to everyone joining your live...") },
            minLines = 2,
            maxLines = 3,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedContainerColor = CardDark,
                unfocusedContainerColor = CardDark,
                focusedBorderColor = Color.White.copy(alpha = 0.75f),
                unfocusedBorderColor = BorderSubtle,
                focusedLabelColor = Color.White,
                unfocusedLabelColor = TextSecondary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("stream_welcome_input")
        )

        Spacer(Modifier.height(6.dp))

        Button(
            onClick = onNext,
            enabled = !ui.isStarting,
            colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("setup_step2_primary_button")
        ) {
            if (ui.isStarting) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Starting Camera...", fontWeight = FontWeight.Medium, fontSize = 15.sp)
            } else {
                Text(
                    when (ui.mode) {
                        LiveMode.ROOMS -> "Go Live in Rooms"
                        LiveMode.TOGETHER -> "Next: Choose Guest Spots"
                        LiveMode.SOLO -> "Next: Gift Targets"
                    },
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp
                )
            }
        }

        if (ui.mode == LiveMode.SOLO && !ui.isStarting) {
            TextButton(
                onClick = onQuickGoLive,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("setup_quick_golive_button")
            ) {
                Text("Skip Gift Targets & Go Live Now", color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.Medium)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun SetupStep3TogetherSpots(
    ui: LiveUiState,
    onSetSlots: (Int) -> Unit,
    onGoLive: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Choose Guest Spots (3–10)", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Text(
            "You appear in the top rounded box as Host. Viewers can request to join any open guest box.",
            color = Color.White.copy(alpha = 0.65f),
            fontSize = 12.sp
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            (3..10).forEach { count ->
                val selected = ui.togetherSlots == count
                Surface(
                    color = if (selected) Color.White else CardDark,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .border(0.6.dp,
                            if (selected) Color.White else BorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onSetSlots(count) }
                        .testTag("together_spots_$count")
                ) {
                    Text(
                        "$count Spots",
                        color = if (selected) Color.Black else Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Visual stage preview
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(CardDark)
                .border(0.6.dp, BorderSubtle, RoundedCornerShape(20.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceElevated)
                    .border(0.6.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            ) {
                Text("You (Host)", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (ui.togetherSlots <= 4) 2 else 3),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items((1..ui.togetherSlots).toList()) { idx ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .border(0.6.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    ) {
                        Text("+ Spot $idx", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        Button(
            onClick = onGoLive,
            enabled = !ui.isStarting,
            colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .testTag("start_together_live_button")
        ) {
            if (ui.isStarting) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Launching Together...", fontWeight = FontWeight.Medium)
            } else {
                Text("Go Live Together (${ui.togetherSlots} Spots)", fontWeight = FontWeight.Medium, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun SetupStep3GiftGoals(
    ui: LiveUiState,
    onToggleGiftGoal: (LiveGiftItem) -> Unit,
    onRemoveGiftGoal: (String) -> Unit,
    onSetCategory: (String) -> Unit,
    onGoLive: (skipGoals: Boolean) -> Unit
) {
    val categories = remember { listOf("All", "Vibes", "Love", "Celebrate", "Grand") }
    val filtered = remember(ui.selectedGiftCategory) {
        if (ui.selectedGiftCategory == "All") BanterLiveGifts.catalog
        else BanterLiveGifts.catalog.filter { it.category == ui.selectedGiftCategory }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Set Up to 3 Gift Goals (Optional)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)

        if (ui.giftGoals.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ui.giftGoals.forEach { g ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(SurfaceElevated)
                            .border(0.6.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("${g.gift.emoji} ${g.gift.name} x${g.target}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Remove goal",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { onRemoveGiftGoal(g.gift.id) }
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.forEach { cat ->
                val active = ui.selectedGiftCategory == cat
                Surface(
                    color = if (active) Color.White else CardDark,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .border(0.6.dp, if (active) Color.White else BorderSubtle, RoundedCornerShape(999.dp))
                        .clickable { onSetCategory(cat) }
                ) {
                    Text(
                        cat,
                        color = if (active) Color.Black else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(filtered, key = { it.id }) { gift ->
                val goal = ui.giftGoals.find { it.gift.id == gift.id }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (goal != null) SurfaceElevated else CardDark)
                        .border(0.6.dp,
                            if (goal != null) Color.White else BorderSubtle,
                            RoundedCornerShape(14.dp)
                        )
                        .clickable { onToggleGiftGoal(gift) }
                        .padding(10.dp)
                ) {
                    Text(gift.emoji, fontSize = 26.sp)
                    Spacer(Modifier.height(3.dp))
                    Text(gift.name, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (goal != null) "Target: ${goal.target}" else "${gift.coins} coins",
                        color = if (goal != null) Color.White else TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { onGoLive(true) },
                enabled = !ui.isStarting,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("skip_goals_golive_button")
            ) {
                Text("Skip", color = Color.White, fontWeight = FontWeight.Medium)
            }
            Button(
                onClick = { onGoLive(false) },
                enabled = !ui.isStarting,
                colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(2f)
                    .height(52.dp)
                    .testTag("confirm_golive_button")
            ) {
                if (ui.isStarting) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
                } else {
                    Text("Go Live Now", fontWeight = FontWeight.Medium, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
fun PermissionRequiredOverlay(
    onGrantClick: () -> Unit,
    onClose: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(BgInk)
            .padding(24.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(CardDark)
                .border(0.6.dp, BorderSubtle, RoundedCornerShape(20.dp))
                .padding(24.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(SurfaceElevated)
            ) {
                Icon(Icons.Filled.Videocam, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
            }
            Text("Camera & Mic Needed", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Medium)
            Text(
                "Allow Camera and Microphone access so BanterLore can open your phone's camera and stream live video.",
                color = TextSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp
            )
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("grant_live_permissions_button")
            ) {
                Text("Grant Camera & Mic", fontWeight = FontWeight.Medium)
            }
            TextButton(onClick = onClose) {
                Text("Not Now", color = TextSecondary)
            }
        }
    }
}

/**
 * Pure Native Android Agora Video Stage (Zero WebView compositing).
 * Renders Solo fullscreen SurfaceView, Rooms 50/50 split SurfaceViews,
 * or Together rounded TextureViews.
 */
@Composable
fun ActiveLiveStage(
    ui: LiveUiState,
    agora: AgoraStatusState,
    agoraController: NativeAgoraController,
    onRequestSeat: () -> Unit,
    onDoubleTapLike: (() -> Unit)? = null,
    onSingleTapStage: (() -> Unit)? = null,
    isHalfMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val gestureMod = if (onDoubleTapLike != null || onSingleTapStage != null) {
        modifier.pointerInput(onDoubleTapLike, onSingleTapStage) {
            detectTapGestures(
                onDoubleTap = { onDoubleTapLike?.invoke() },
                onTap = { onSingleTapStage?.invoke() }
            )
        }
    } else modifier
    Box(modifier = gestureMod.background(Color.Black)) {
        when (ui.mode) {
            LiveMode.SOLO -> key(isHalfMode) { SoloAgoraStage(ui, agora, agoraController) }
            LiveMode.ROOMS -> key(isHalfMode) { RoomsAgoraStage(ui, agora, agoraController, isHalfMode) }
            LiveMode.TOGETHER -> TogetherAgoraStage(ui, agora, agoraController, onRequestSeat)
        }
    }
}

@Composable
private fun SoloAgoraStage(
    ui: LiveUiState,
    agora: AgoraStatusState,
    agoraController: NativeAgoraController
) {
    val isHost = ui.role == LiveRole.HOST
    val targetRemoteUid = remember(agora.remotePrimaryUids, ui.activeStream?.userId) {
        val preferredHostUid = ui.activeStream?.userId?.takeIf { it.isNotBlank() }?.let { AgoraChannelMath.userIdToAgoraUid(it) } ?: 0
        when {
            preferredHostUid != 0 && agora.remotePrimaryUids.contains(preferredHostUid) -> preferredHostUid
            agora.remotePrimaryUids.isNotEmpty() -> agora.remotePrimaryUids.first()
            else -> 0
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (isHost && agora.isCameraMuted) {
            CameraMutedPlaceholder(ui.hostDisplayName, ui.hostAvatarUrl)
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx: Context ->
                    NativeAgoraController.createBoundSurfaceView(ctx) { sv ->
                        if (isHost) {
                            agoraController.attachLocalVideoView(sv)
                            sv.tag = "local"
                        } else if (targetRemoteUid != 0) {
                            agoraController.attachRemotePrimaryView(targetRemoteUid, sv)
                            sv.tag = targetRemoteUid
                        }
                    }
                },
                update = { sv: SurfaceView ->
                    if (!sv.holder.surface.isValid) return@AndroidView
                    if (isHost) {
                        if (sv.tag != "local") {
                            agoraController.attachLocalVideoView(sv)
                            sv.tag = "local"
                        }
                    } else if (targetRemoteUid != 0 && sv.tag != targetRemoteUid) {
                        agoraController.attachRemotePrimaryView(targetRemoteUid, sv)
                        sv.tag = targetRemoteUid
                    }
                }
            )

            if (!isHost && targetRemoteUid == 0) {
                ViewerWaitingOverlay(
                    hostName = ui.hostDisplayName,
                    hostAvatarUrl = ui.hostAvatarUrl,
                    endedNotice = ui.streamEndedByHostNotice
                )
            }
        }
    }
}

@Composable
private fun RoomsAgoraStage(
    ui: LiveUiState,
    agora: AgoraStatusState,
    agoraController: NativeAgoraController,
    isHalfMode: Boolean = false
) {
    val isHost = ui.role == LiveRole.HOST
    val hostRemoteUid = remember(agora.remotePrimaryUids, ui.activeStream?.userId) {
        val preferred = ui.activeStream?.userId?.takeIf { it.isNotBlank() }?.let { AgoraChannelMath.userIdToAgoraUid(it) } ?: 0
        when {
            preferred != 0 && agora.remotePrimaryUids.contains(preferred) -> preferred
            agora.remotePrimaryUids.isNotEmpty() -> agora.remotePrimaryUids.first()
            else -> 0
        }
    }
    val partnerRemoteUid = agora.secondaryRemoteUid

    val partnerPane: @Composable (Modifier) -> Unit = { paneMod ->
        Box(modifier = paneMod.background(Color(0xFF101018))) {
            val partner = ui.roomsPartner
            if (partner != null) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        NativeAgoraController.createBoundSurfaceView(ctx) { sv ->
                            if (partnerRemoteUid != 0) {
                                agoraController.attachRemoteSecondaryView(partnerRemoteUid, sv)
                                sv.tag = partnerRemoteUid
                            }
                        }
                    },
                    update = { sv ->
                        if (sv.holder.surface.isValid && partnerRemoteUid != 0 && sv.tag != partnerRemoteUid) {
                            agoraController.attachRemoteSecondaryView(partnerRemoteUid, sv)
                            sv.tag = partnerRemoteUid
                        }
                    }
                )
                if (partnerRemoteUid == 0) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().background(Color(0xAA0A0A0D))) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                            Text("Loading...", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(partner.displayName, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!isHalfMode) Modifier.statusBarsPadding().padding(top = 16.dp) else Modifier.padding(top = 28.dp))
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        Text(
                            if (isHalfMode) "Waiting for partner" else "Searching for a Rooms partner...",
                            color = Color.White,
                            fontSize = if (isHalfMode) 11.sp else 13.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                        if (!isHalfMode) {
                            Text(
                                "You'll auto-pair as soon as another creator goes live in Rooms.",
                                color = TextSecondary,
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    val hostPane: @Composable (Modifier) -> Unit = { paneMod ->
        Box(modifier = paneMod.background(Color.Black)) {
            if (isHost && agora.isCameraMuted) {
                CameraMutedPlaceholder("You", ui.hostAvatarUrl)
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        NativeAgoraController.createBoundSurfaceView(ctx) { sv ->
                            if (isHost) {
                                agoraController.attachLocalVideoView(sv)
                                sv.tag = "local"
                            } else if (hostRemoteUid != 0) {
                                agoraController.attachRemotePrimaryView(hostRemoteUid, sv)
                                sv.tag = hostRemoteUid
                            }
                        }
                    },
                    update = { sv ->
                        if (!sv.holder.surface.isValid) return@AndroidView
                        if (isHost) {
                            if (sv.tag != "local") {
                                agoraController.attachLocalVideoView(sv)
                                sv.tag = "local"
                            }
                        } else if (hostRemoteUid != 0 && sv.tag != hostRemoteUid) {
                            agoraController.attachRemotePrimaryView(hostRemoteUid, sv)
                            sv.tag = hostRemoteUid
                        }
                    }
                )
            }
            Box(
                modifier = Modifier
                    .align(if (isHalfMode) Alignment.BottomStart else Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(if (isHost) "You" else ui.hostDisplayName, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (isHalfMode) {
        // HALF-SCREEN 2-PERSON ROOMS: Side-by-side (Host LEFT, Partner RIGHT) so both streamers fit completely
        Row(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            hostPane(Modifier.fillMaxHeight().weight(1f))
            Box(modifier = Modifier.fillMaxHeight().width(2.dp).background(Color.White.copy(alpha = 0.35f)))
            partnerPane(Modifier.fillMaxHeight().weight(1f))
        }
    } else {
        // FULLSCREEN 2-PERSON ROOMS: Stacked (Partner TOP, Host BOTTOM)
        Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            partnerPane(Modifier.fillMaxWidth().weight(1f))
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.25f)))
            hostPane(Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun TogetherAgoraStage(
    ui: LiveUiState,
    agora: AgoraStatusState,
    agoraController: NativeAgoraController,
    onRequestSeat: () -> Unit
) {
    val isHost = ui.role == LiveRole.HOST
    val density = LocalDensity.current
    val cornerPx = remember(density) { with(density) { 16.dp.toPx() } }
    val hostRemoteUid = remember(agora.remotePrimaryUids, ui.activeStream?.userId) {
        val preferred = ui.activeStream?.userId?.takeIf { it.isNotBlank() }?.let { AgoraChannelMath.userIdToAgoraUid(it) } ?: 0
        when {
            preferred != 0 && agora.remotePrimaryUids.contains(preferred) -> preferred
            agora.remotePrimaryUids.isNotEmpty() -> agora.remotePrimaryUids.first()
            else -> 0
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(BgInk)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        val totalHeight = maxHeight
        val hostFraction = when {
            ui.togetherSlots <= 4 -> 0.44f
            ui.togetherSlots <= 6 -> 0.38f
            else -> 0.34f
        }
        val columns = if (ui.togetherSlots <= 4) 2 else 3
        val rows = (ui.togetherSlots + columns - 1) / columns
        val gridHeight = (totalHeight * (1f - hostFraction) - 8.dp).coerceAtLeast(120.dp)
        val cellHeight = ((gridHeight - (8.dp * (rows - 1).coerceAtLeast(0))) / rows.coerceAtLeast(1))
            .coerceIn(66.dp, 124.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // TOP ROUNDED HOST BOX
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(hostFraction)
                    .clip(RoundedCornerShape(16.dp))
                    .background(CardDark)
                    .border(0.6.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
            ) {
                if (isHost && agora.isCameraMuted) {
                    CameraMutedPlaceholder("You (Host)", ui.hostAvatarUrl)
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            NativeAgoraController.createBoundTextureView(ctx, cornerPx) { tv ->
                                if (isHost) {
                                    agoraController.attachLocalVideoView(tv)
                                    tv.tag = "local"
                                } else if (hostRemoteUid != 0) {
                                    agoraController.attachRemotePrimaryView(hostRemoteUid, tv)
                                    tv.tag = hostRemoteUid
                                }
                            }
                        },
                        update = { tv: TextureView ->
                            if (!tv.isAvailable) return@AndroidView
                            if (isHost) {
                                if (tv.tag != "local") {
                                    agoraController.attachLocalVideoView(tv)
                                    tv.tag = "local"
                                }
                            } else if (hostRemoteUid != 0 && tv.tag != hostRemoteUid) {
                                agoraController.attachRemotePrimaryView(hostRemoteUid, tv)
                                tv.tag = hostRemoteUid
                            }
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (isHost) "You (Host)" else "${ui.hostDisplayName} (Host)",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // RESPONSIVE 3..10 ROUNDED GUEST SPOTS GRID (fits cleanly above chat)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f - hostFraction)
            ) {
                items(ui.togetherSlots) { idx ->
                    val guest = ui.togetherGuests.getOrNull(idx)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cellHeight)
                            .clip(RoundedCornerShape(14.dp))
                            .background(CardDark)
                            .border(0.6.dp,
                                if (guest != null) Color.White.copy(alpha = 0.36f) else BorderSubtle,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable(enabled = guest == null && !isHost && !ui.viewerJoinedSeat) {
                                onRequestSeat()
                            }
                    ) {
                        if (guest != null) {
                            val isMeInSeat = !isHost && ui.viewerJoinedSeat && guest.userId == ui.myUserId
                            val guestUid = guest.agoraUid
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    NativeAgoraController.createBoundTextureView(ctx, cornerPx) { tv ->
                                        if (isMeInSeat) {
                                            agoraController.attachLocalVideoView(tv)
                                            tv.tag = "local_guest"
                                        } else if (guestUid != 0 && agora.remotePrimaryUids.contains(guestUid)) {
                                            agoraController.attachRemotePrimaryView(guestUid, tv)
                                            tv.tag = guestUid
                                        }
                                    }
                                },
                                update = { tv ->
                                    if (!tv.isAvailable) return@AndroidView
                                    if (isMeInSeat) {
                                        if (tv.tag != "local_guest") {
                                            agoraController.attachLocalVideoView(tv)
                                            tv.tag = "local_guest"
                                        }
                                    } else if (guestUid != 0 && agora.remotePrimaryUids.contains(guestUid) && tv.tag != guestUid) {
                                        agoraController.attachRemotePrimaryView(guestUid, tv)
                                        tv.tag = guestUid
                                    }
                                }
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.Black.copy(alpha = 0.72f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    if (isMeInSeat) "You" else guest.displayName,
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Icon(Icons.Filled.PersonAdd, contentDescription = null, tint = Color.White.copy(alpha = 0.45f), modifier = Modifier.size(18.dp))
                                Text(
                                    if (isHost) "Spot ${idx + 1}" else "Tap to Join",
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraMutedPlaceholder(name: String, avatarUrl: String?) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(BgInk)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HostAvatarCircle(avatarUrl, name, 76.dp)
            Text("Camera Off", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text("Audio is still broadcasting live", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
        }
    }
}

@Composable
private fun ViewerWaitingOverlay(
    hostName: String,
    hostAvatarUrl: String?,
    endedNotice: Boolean
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC09090D))
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HostAvatarCircle(hostAvatarUrl, hostName, 76.dp)
            if (endedNotice) {
                Text("$hostName ended the livestream", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text("Tap Leave or switch to another live stream.", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
            } else {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                Text("Loading...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

private val StreamCubePalettes: List<List<Color>> = listOf(
    listOf(Color(0xFF312E81), Color(0xFF9D174D), Color(0xFF18181B)), // Indigo -> Crimson
    listOf(Color(0xFF065F46), Color(0xFF0E7490), Color(0xFF0F172A)), // Emerald -> Cyan
    listOf(Color(0xFF581C87), Color(0xFFBE185D), Color(0xFF1E1B4B)), // Royal Purple -> Pink
    listOf(Color(0xFFB45309), Color(0xFFDC2626), Color(0xFF1C1917)), // Sunset Amber -> Red
    listOf(Color(0xFF1D4ED8), Color(0xFF0891B2), Color(0xFF0C1428)), // Ocean Blue -> Teal
    listOf(Color(0xFF9F1239), Color(0xFFEA580C), Color(0xFF1F1215)), // Ruby -> Coral
    listOf(Color(0xFF4C1D95), Color(0xFFD97706), Color(0xFF181424)), // Deep Violet -> Gold
    listOf(Color(0xFF15803D), Color(0xFF0D9488), Color(0xFF0B1F19))  // Forest -> Mint
)

private fun paletteForStream(streamId: String): List<Color> {
    var h = 0
    for (ch in streamId) h = (h * 31) + ch.code
    val idx = ((h % StreamCubePalettes.size) + StreamCubePalettes.size) % StreamCubePalettes.size
    return StreamCubePalettes[idx]
}

/**
 * Half-Mode Stream Details Bar placed directly beneath the half-screen video player:
 * Host avatar, name, Follow button, prominent Comments toggle button, Options button,
 * stream title, live stats strip, and quick Like/Gift triggers.
 */
@Composable
fun ViewerHalfModeStreamDetailsBar(
    ui: LiveUiState,
    onToggleFollow: () -> Unit,
    onToggleComments: () -> Unit,
    onOpenGifts: () -> Unit,
    onSendLike: () -> Unit,
    onOpenOptions: () -> Unit,
    onExpandFullscreen: () -> Unit,
    dragProgress: Float = 0f
) {
    val barBg = Color(0xFF232536) // Distinct slate-indigo band clearly separating stream from recommendations
    val barBorder = Color(0xFF3E4360)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(barBg)
            .border(width = 0.6.dp, color = barBorder)
            .padding(horizontal = 12.dp)
            .padding(bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Tactile Drag-Down Handle Strip (drag down or tap to restore fullscreen)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp)
                .minimumInteractiveComponentSize()
                .clickable(onClick = onExpandFullscreen)
                .testTag("half_mode_drag_handle")
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(if (dragProgress > 0.15f) 56.dp else 40.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (dragProgress > 0.35f) BrandRed
                            else Color.White.copy(alpha = 0.52f)
                        )
                )
                Text(
                    if (dragProgress > 0.5f) "Release for full screen" else "Drag down for full screen",
                    color = if (dragProgress > 0.35f) Color.White else Color(0xFFB4B9D2),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Row 1: Avatar + Name + Follow | Comments + 3-dots
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            HostAvatarCircle(ui.hostAvatarUrl, ui.hostDisplayName, 32.dp)
            Text(
                ui.hostDisplayName,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (ui.activeStream?.userId?.isNotBlank() == true && ui.activeStream.userId != ui.myUserId) {
                Surface(
                    color = if (ui.isFollowingHost) Color.White.copy(alpha = 0.14f) else BrandRed,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .clickable(enabled = !ui.followLoading, onClick = onToggleFollow)
                        .testTag("half_mode_follow_button")
                ) {
                    Text(
                        if (ui.isFollowingHost) "Following" else "Follow",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Surface(
                color = if (ui.viewerHalfCommentsOpen) BrandRed else Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .border(0.6.dp,
                        if (ui.viewerHalfCommentsOpen) BrandRed else Color.White.copy(alpha = 0.2f),
                        RoundedCornerShape(999.dp)
                    )
                    .clickable(onClick = onToggleComments)
                    .testTag("half_mode_comments_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(
                        Icons.Filled.ChatBubbleOutline,
                        contentDescription = "Comments",
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        if (ui.viewerHalfCommentsOpen) "Close Chat" else "Comments",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            IconButton(
                onClick = onOpenOptions,
                modifier = Modifier.testTag("half_mode_options_button")
            ) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = "Stream options",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Row 2: Slim title + compact stats + quick Like/Gift/Fullscreen
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (ui.title.isNotBlank()) {
                    Text(
                        ui.title,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Filled.Visibility, contentDescription = "Viewers", tint = TextSecondary, modifier = Modifier.size(12.dp))
                        Text("${ui.viewerCount}", color = TextSoft, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Filled.Favorite, contentDescription = "Likes", tint = BrandRed, modifier = Modifier.size(12.dp))
                        Text("${ui.likesCount}", color = TextSoft, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Filled.MonetizationOn, contentDescription = "Coins", tint = Color(0xFFFBBF24), modifier = Modifier.size(12.dp))
                        Text("${ui.coinsReceived}", color = TextSoft, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                IconButton(
                    onClick = onSendLike,
                    modifier = Modifier.testTag("half_mode_like_button")
                ) {
                    Icon(Icons.Filled.Favorite, contentDescription = "Like livestream", tint = BrandRed, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onOpenGifts,
                    modifier = Modifier.testTag("half_mode_gift_button")
                ) {
                    Icon(Icons.Filled.CardGiftcard, contentDescription = "Send gift", tint = Color(0xFFFBBF24), modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = onExpandFullscreen,
                    modifier = Modifier.testTag("half_mode_expand_button")
                ) {
                    Icon(Icons.Filled.Fullscreen, contentDescription = "Expand fullscreen", tint = Color.White, modifier = Modifier.size(19.dp))
                }
            }
        }
    }
}

/**
 * Clean top half-screen stage shown immediately when a host ends the livestream:
 * zero loading spinner, zero live buttons/HUD clutter, clear ended message.
 */
@Composable
fun ViewerStreamEndedStage(
    ui: LiveUiState,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF14141A), Color(0xFF0A0A0E))
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("viewer_stream_ended_stage")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HostAvatarCircle(ui.hostAvatarUrl, ui.hostDisplayName, 54.dp)
            Text(
                text = ui.hostDisplayName,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Surface(
                color = Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Text(
                    text = "Livestream has ended",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                )
            }
            Text(
                text = "Choose another livestream below or press Back to exit",
                color = TextSecondary,
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Half-Mode Comments Panel: displays the current livestream's full comments/chat,
 * welcome banner, comment composer, Like button, Gift button, and Share button.
 */
@Composable
fun ViewerHalfModeCommentsPanel(
    ui: LiveUiState,
    onSendChat: (String) -> Unit,
    onSendLike: () -> Unit,
    onOpenGifts: () -> Unit,
    onOpenShare: () -> Unit,
    onCloseComments: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by remember { mutableStateOf("") }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(BgInk)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.ChatBubble, contentDescription = null, tint = BrandRed, modifier = Modifier.size(15.dp))
                Text(
                    "Live Comments (${ui.chatMessages.size})",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            TextButton(
                onClick = onCloseComments,
                modifier = Modifier.testTag("half_mode_back_to_cubes_button")
            ) {
                Text("More Streams", color = Color(0xFFF43F5E), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "half_welcome") {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardDark)
                        .border(0.6.dp, BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(BrandRed)
                    ) {
                        Text("B", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                    Column {
                        Text("BanterLore Live", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(
                            ui.welcomeMessage.ifBlank { "Welcome! Say hello and join the conversation." },
                            color = TextSoft,
                            fontSize = 12.sp
                        )
                    }
                }
            }
            if (ui.chatMessages.isEmpty()) {
                item(key = "half_empty") {
                    Text(
                        "Be the first to drop a comment in this livestream!",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp)
                    )
                }
            }
            items(ui.chatMessages, key = { it.id }) { msg ->
                val isGift = !msg.giftName.isNullOrBlank()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isGift) BrandRed.copy(alpha = 0.2f) else CardDark)
                        .border(0.6.dp,
                            if (isGift) BrandRed.copy(alpha = 0.5f) else BorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text("${msg.displayName}:", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (isGift) "${msg.text} ${msg.giftEmoji.orEmpty()}" else msg.text,
                        color = TextSoft,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(140) },
                placeholder = { Text("Comment on this live...", color = Color.Gray, fontSize = 13.sp) },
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
                    .testTag("half_mode_chat_input")
            )
            if (draft.isNotBlank()) {
                IconButton(
                    onClick = {
                        onSendChat(draft)
                        draft = ""
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White)
                        .testTag("half_mode_chat_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send comment", tint = Color.Black)
                }
            } else {
                IconButton(
                    onClick = onOpenGifts,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(SurfaceElevated)
                        .testTag("half_mode_chat_gift_button")
                ) {
                    Icon(Icons.Filled.CardGiftcard, contentDescription = "Send gift", tint = Color(0xFFFBBF24))
                }
                IconButton(
                    onClick = onOpenShare,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(SurfaceElevated)
                        .testTag("half_mode_chat_share_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share stream", tint = Color.White)
                }
            }
            IconButton(
                onClick = onSendLike,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(BrandRed)
                    .testTag("half_mode_chat_heart_button")
            ) {
                Icon(Icons.Filled.Favorite, contentDescription = "Like stream", tint = Color.White)
            }
        }
    }
}

/**
 * Viewer-ONLY Half-Mode recommendations panel packed as a 2-column Square Cube Grid
 * where EACH livestream cube has its own unique vibrant color palette.
 */
@Composable
fun ViewerHalfModeRecommendations(
    recommended: List<LiveStreamRecord>,
    onSelectStream: (LiveStreamRecord) -> Unit,
    modifier: Modifier = Modifier,
    isStreamEnded: Boolean = false,
    onBackToFeeds: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF0A0B0F)) // Distinct deep dark background contrasting with #232536 info bar above
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(BrandRed)
                )
                Text("More Live Right Now", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Text("${recommended.size} live", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }

        if (recommended.isEmpty()) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 20.dp)
                ) {
                    Text(
                        "No other active livestreams right now.",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    if (isStreamEnded && onBackToFeeds != null) {
                        Button(
                            onClick = onBackToFeeds,
                            colors = ButtonDefaults.buttonColors(containerColor = BrandRed, contentColor = Color.White),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("ended_back_to_feeds_button")
                        ) {
                            Text("Back to Feeds", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("half_mode_square_cubes_grid")
            ) {
                items(recommended, key = { it.id }) { stream ->
                    val palette = remember(stream.id) { paletteForStream(stream.id) }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.linearGradient(palette))
                            .border(1.2.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                            .clickable { onSelectStream(stream) }
                            .testTag("live_cube_${stream.id}")
                    ) {
                        // Subtle blurred backdrop or cover tint keeping the unique cube color rich & visible
                        val cover = stream.thumbnailUrl ?: stream.hostAvatarUrl
                        if (!cover.isNullOrBlank()) {
                            AsyncImage(
                                model = cover,
                                contentDescription = stream.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(0.32f)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            palette[0].copy(alpha = 0.45f),
                                            palette[1].copy(alpha = 0.35f),
                                            Color.Black.copy(alpha = 0.82f)
                                        )
                                    )
                                )
                        )

                        // Top-left viewer count
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.Black.copy(alpha = 0.56f))
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(BrandRed)
                            )
                            Text("${stream.viewerCount}", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                        }

                        // Top-right LIVE / mode badge (shows accurate stream type & participant count)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                        ) {
                            if (stream.roomType != LiveMode.SOLO) {
                                val badgeLabel = if (stream.roomType == LiveMode.ROOMS) {
                                    "2P ROOMS"
                                } else {
                                    val liveCount = 1 + stream.togetherGuestCount
                                    if (stream.togetherGuestCount > 0) "TOGETHER • $liveCount" else "TOGETHER"
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            if (stream.roomType == LiveMode.ROOMS) Color(0xFFF59E0B) else Color(0xFF8B5CF6)
                                        )
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        badgeLabel,
                                        color = if (stream.roomType == LiveMode.ROOMS) Color.Black else Color.White,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(BrandRed)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("LIVE", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Medium)
                            }
                        }

                        // Center glowing avatar(s): dual for Rooms, stack for Together, single for Solo
                        if (stream.roomType == LiveMode.ROOMS) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy((-12).dp),
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(bottom = 16.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(BrandRed, Color(0xFFF59E0B))))
                                        .padding(2.dp)
                                ) {
                                    HostAvatarCircle(stream.hostAvatarUrl, stream.hostDisplayName, 44.dp)
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(Color(0xFFF59E0B), BrandRed)))
                                        .padding(2.dp)
                                ) {
                                    HostAvatarCircle(
                                        stream.partnerAvatarUrl,
                                        stream.partnerDisplayName ?: "Co-host",
                                        44.dp
                                    )
                                }
                            }
                        } else if (stream.roomType == LiveMode.TOGETHER && stream.guestAvatarUrls.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy((-10).dp),
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(bottom = 16.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(Color(0xFF8B5CF6), BrandRed)))
                                        .padding(2.dp)
                                ) {
                                    HostAvatarCircle(stream.hostAvatarUrl, stream.hostDisplayName, 44.dp)
                                }
                                stream.guestAvatarUrls.take(2).forEachIndexed { idx, gAv ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.85f))
                                            .padding(1.5.dp)
                                    ) {
                                        HostAvatarCircle(gAv, "Guest ${idx + 1}", 34.dp)
                                    }
                                }
                            }
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(bottom = 16.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(listOf(BrandRed, Color(0xFFF59E0B)))
                                    )
                                    .padding(2.5.dp)
                            ) {
                                HostAvatarCircle(stream.hostAvatarUrl, stream.hostDisplayName, 54.dp)
                            }
                        }

                        // Bottom creator name & title
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stream.hostDisplayName,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                stream.title.ifBlank { "${stream.hostDisplayName}'s Live" },
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FloatingHeartsLayer(
    hearts: List<FloatingHeart>,
    likeComboCount: Int = 0,
    likeComboVisible: Boolean = false,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val hDp = maxHeight
        val wDp = maxWidth
        hearts.forEach { heart ->
            key(heart.id) {
                val progress = remember { Animatable(0f) }
                LaunchedEffect(heart.id) {
                    progress.animateTo(1f, animationSpec = tween(durationMillis = 1650))
                }
                val yOffset = hDp * (0.78f - progress.value * 0.44f)
                val xOffset = wDp * heart.xFraction
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = null,
                    tint = Color(heart.colorArgb),
                    modifier = Modifier
                        .offset(x = xOffset, y = yOffset)
                        .size(28.dp)
                        .alpha(1f - progress.value)
                )
            }
        }
        if (likeComboVisible && likeComboCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 16.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Brush.horizontalGradient(listOf(BrandRed, Color(0xFFF97316))))
                    .border(0.6.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    "+$likeComboCount ❤️",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun HostAvatarCircle(avatarUrl: String?, displayName: String, size: androidx.compose.ui.unit.Dp) {
    if (!avatarUrl.isNullOrBlank()) {
        AsyncImage(
            model = avatarUrl,
            contentDescription = displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .border(0.6.dp, Color.White.copy(alpha = 0.25f), CircleShape)
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(SurfaceElevated)
                .border(0.6.dp, Color.White.copy(alpha = 0.25f), CircleShape)
        ) {
            Text(
                displayName.take(1).uppercase(),
                color = Color.White,
                fontSize = (size.value * 0.4f).sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
