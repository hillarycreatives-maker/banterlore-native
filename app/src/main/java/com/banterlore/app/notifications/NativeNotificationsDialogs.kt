package com.banterlore.app.notifications

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.R
import com.banterlore.app.utils.BanterVerifiedBlue
import com.banterlore.app.utils.LocalBanterPalette
import com.banterlore.app.utils.PlusJakartaFontFamily
import com.banterlore.app.utils.VerifiedCheckIcon
import com.banterlore.app.utils.formatRelativeTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfficialNoticeDetailScreen(
    detail: OfficialNoticeDetail,
    onOpenCta: (String) -> Unit,
    onBackToAlerts: () -> Unit
) {
    val palette = LocalBanterPalette.current
    val ctaUrl = detail.actionUrl?.trim().orEmpty()
    val hasCta = ctaUrl.startsWith("/") &&
        !ctaUrl.startsWith("//") &&
        ctaUrl != "/notifications" &&
        !ctaUrl.contains("verification-badge", ignoreCase = true)

    Scaffold(
        containerColor = palette.bg,
        topBar = {
            Column(modifier = Modifier.background(palette.bg)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.bg),
                    navigationIcon = {
                        IconButton(
                            onClick = onBackToAlerts,
                            modifier = Modifier.testTag("official_notice_back_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to alerts",
                                tint = palette.text
                            )
                        }
                    },
                    title = {
                        Text(
                            text = "BANTERLORE",
                            color = palette.primary,
                            fontFamily = PlusJakartaFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 19.sp,
                            letterSpacing = 0.8.sp
                        )
                    }
                )
                HorizontalDivider(color = palette.border)
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(0.8.dp, palette.primary.copy(alpha = 0.25f)),
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, palette.primary.copy(alpha = 0.3f)),
                        color = palette.bg,
                        modifier = Modifier.size(76.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.banterlore_logo),
                            contentDescription = "BanterLore Official",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    Surface(
                        color = palette.primarySoft,
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = "OFFICIAL BANTERLORE",
                            color = palette.primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.7.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }

                    Text(
                        text = detail.title.ifBlank { "BanterLore Update" },
                        color = palette.text,
                        fontFamily = PlusJakartaFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 26.sp
                    )

                    if (detail.createdAt.isNotBlank()) {
                        Text(
                            text = formatRelativeTime(detail.createdAt).uppercase(),
                            color = palette.muted,
                            fontSize = 11.sp,
                            letterSpacing = 0.5.sp
                        )
                    }

                    Surface(
                        color = palette.bg,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(0.6.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (detail.isVerification) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Your account is now officially verified on BanterLore.",
                                    color = palette.text,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "• Your verified badge now appears on your profile, posts, comments, and chats.",
                                    color = palette.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                                Text(
                                    text = "• Helps people know your account is authentic.",
                                    color = palette.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                                Text(
                                    text = "• Protects your identity across BanterLore.",
                                    color = palette.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        } else {
                            Text(
                                text = detail.message.ifBlank { "Official notice from BanterLore." },
                                color = palette.text,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (hasCta) {
                            Button(
                                onClick = { onOpenCta(ctaUrl) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.primary,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("official_notice_open_button")
                            ) {
                                Text("OPEN", fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
                            }
                        }
                        if (hasCta) {
                            OutlinedButton(
                                onClick = onBackToAlerts,
                                border = BorderStroke(1.dp, palette.border),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("official_notice_close_button")
                            ) {
                                Text("BACK TO ALERTS", color = palette.text, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
                            }
                        } else {
                            Button(
                                onClick = onBackToAlerts,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.primary,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("official_notice_close_button")
                            ) {
                                Text("BACK TO ALERTS", fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationPreferencesSheet(
    item: NativeNotificationItem,
    onDismiss: () -> Unit,
    onMute: (muteType: String, targetId: String, reason: String) -> Unit,
    onRemove: () -> Unit
) {
    val palette = LocalBanterPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.bg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = palette.border) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Notification Preferences",
                color = palette.text,
                fontFamily = PlusJakartaFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp
            )
            Text(
                text = "Purpose: ${item.category.purpose}",
                color = palette.muted,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            HorizontalDivider(color = palette.border, modifier = Modifier.padding(vertical = 2.dp))

            if (!item.commentId.isNullOrBlank()) {
                PreferenceOptionRow(
                    icon = Icons.Filled.ChatBubbleOutline,
                    title = "Turn off notifications for this comment",
                    subtitle = "Stop receiving likes or replies on this specific comment.",
                    tag = "mute_this_comment",
                    onClick = { onMute("comment", item.commentId, "Notifications for this comment") }
                )
            }

            if (!item.postId.isNullOrBlank()) {
                PreferenceOptionRow(
                    icon = Icons.Filled.Article,
                    title = "Turn off notifications about this ${if (item.targetType == "song") "song" else "post"}",
                    subtitle = "Stop receiving likes, comments, or updates for this ${if (item.targetType == "song") "song" else "post"} only.",
                    tag = "mute_this_post",
                    onClick = { onMute("post", item.postId, "Notifications about this ${if (item.targetType == "song") "song" else "post"}") }
                )
            }

            if (!item.actorId.isNullOrBlank()) {
                val label = item.primaryActorName?.takeIf { it.isNotBlank() }
                    ?: item.actorName?.takeIf { it.isNotBlank() }
                    ?: "this creator"
                PreferenceOptionRow(
                    icon = Icons.Filled.PersonOff,
                    title = "Turn off notifications about $label",
                    subtitle = "Stop receiving alerts triggered by $label.",
                    tag = "mute_this_user",
                    onClick = { onMute("user", item.actorId, "Notifications from $label") }
                )
            }

            PreferenceOptionRow(
                icon = Icons.Filled.NotificationsOff,
                title = item.category.turnOffLabel,
                subtitle = "Only turns off ${item.category.label.lowercase()}, keeping all other BanterLore notifications active.",
                tag = "mute_this_category",
                onClick = { onMute("category", item.category.key, item.category.label) }
            )

            PreferenceOptionRow(
                icon = Icons.Filled.DeleteOutline,
                title = "Remove this notification",
                subtitle = "Hide from Alert Center.",
                tag = "remove_this_notification",
                accent = palette.primary,
                onClick = onRemove
            )

            OutlinedButton(
                onClick = onDismiss,
                border = BorderStroke(0.8.dp, palette.border),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("prefs_cancel_button")
            ) {
                Text("Cancel", color = palette.muted, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun PreferenceOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    accent: Color? = null,
    onClick: () -> Unit
) {
    val palette = LocalBanterPalette.current
    val effectiveAccent = accent ?: palette.text
    Surface(
        onClick = onClick,
        color = palette.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.6.dp, palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (accent == palette.primary) palette.primarySoft else palette.bg),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = effectiveAccent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = effectiveAccent, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = palette.muted, fontSize = 11.5.sp, lineHeight = 15.sp)
            }
        }
    }
}

@Composable
fun MutedNotificationsDialog(
    mutes: List<NotificationMuteItem>,
    onUnmute: (NotificationMuteItem) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalBanterPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bg,
        title = {
            Column {
                Text(
                    "Muted Notifications",
                    color = palette.text,
                    fontFamily = PlusJakartaFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Individual posts, comments, people, or notification types you turned off.",
                    color = palette.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp
                )
            }
        },
        text = {
            if (mutes.isEmpty()) {
                Surface(
                    color = palette.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.6.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "All notification categories, posts, and creators are currently active.",
                        color = palette.muted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 22.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(mutes, key = { "${it.muteType}:${it.targetId}" }) { mute ->
                        Surface(
                            color = palette.surface,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.6.dp, palette.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = mute.reason,
                                        color = palette.text,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 13.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Surface(
                                        color = palette.primarySoft,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = "Type: ${mute.muteType.uppercase()}",
                                            color = palette.primary,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { onUnmute(mute) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.primary,
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("unmute_${mute.muteType}_${mute.targetId}")
                                ) {
                                    Text("Turn On", fontWeight = FontWeight.Medium, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("mutes_done_button")
            ) {
                Text("Done", fontWeight = FontWeight.Medium)
            }
        }
    )
}

@Composable
fun VerificationCongratsDialog(onDismiss: () -> Unit) {
    val palette = LocalBanterPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bg,
        icon = {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(BanterVerifiedBlue.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                VerifiedCheckIcon(size = 32.dp)
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Congratulations on Your Verification!",
                    color = palette.text,
                    fontFamily = PlusJakartaFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "OFFICIAL BANTERLORE VERIFIED CREATOR",
                    color = palette.primary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.6.sp,
                    textAlign = TextAlign.Center
                )
            }
        },
        text = {
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.6.dp, palette.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Your account is officially recognized as an authentic, verified presence on BanterLore.",
                        color = palette.text,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Text(
                        "• Brand & Identity Protection: The verified badge certifies your authentic name and protects your creative brand from impersonation.",
                        color = palette.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        "• Direct Messages & Chats: The verified badge displays prominently beside your name in inbox lists and chat headers.",
                        color = palette.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        "• Feeds, Profile & Music: Stands out across community feeds, music discographies, comments, and creator leaderboards.",
                        color = palette.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("verification_got_it_button")
            ) {
                Text("Got It, Thanks!", fontWeight = FontWeight.Medium)
            }
        }
    )
}

@Composable
fun RecoveryPhoneDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalBanterPalette.current
    var phone by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bg,
        title = {
            Text(
                "Add Recovery Phone",
                color = palette.text,
                fontFamily = PlusJakartaFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Keep your BanterLore account recoverable if you ever lose access to your device.",
                    color = palette.muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    placeholder = { Text("+254 700 000 000") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("recovery_phone_input")
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel", color = palette.muted)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(phone) },
                enabled = phone.trim().length >= 7,
                colors = ButtonDefaults.buttonColors(containerColor = palette.primary, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("recovery_phone_save_button")
            ) {
                Text("Save", fontWeight = FontWeight.Medium)
            }
        }
    )
}
