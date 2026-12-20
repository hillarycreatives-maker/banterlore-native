package com.banterlore.app.notifications

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AlertPalette {
    val Canvas = Color(0xFFFFFFFF)
    val UnreadBg = Color(0xFFFEF2F2)
    val Red = Color(0xFFDC2626)
    val RedSoft = Color(0xFFFEE2E2)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val Border = Color(0xFFE2E8F0)
    val ChipBg = Color(0xFFF1F5F9)
    val Verified = Color(0xFF2563EB)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationPreferencesSheet(
    item: NativeNotificationItem,
    onDismiss: () -> Unit,
    onMute: (muteType: String, targetId: String, reason: String) -> Unit,
    onRemove: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AlertPalette.Canvas,
        dragHandle = { BottomSheetDefaults.DragHandle(color = AlertPalette.Border) }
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
                color = AlertPalette.TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 17.sp
            )
            Text(
                text = "${item.category.label}: ${item.category.purpose}",
                color = AlertPalette.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            HorizontalDivider(color = AlertPalette.Border, modifier = Modifier.padding(vertical = 2.dp))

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
                    subtitle = "Stop receiving likes, comments, or updates for this item only.",
                    tag = "mute_this_post",
                    onClick = { onMute("post", item.postId, "Notifications about this ${item.targetType}") }
                )
            }

            if (!item.actorId.isNullOrBlank()) {
                val label = item.actorName?.takeIf { it.isNotBlank() } ?: "this creator"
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
                subtitle = "Mute ${item.category.label.lowercase()} while keeping other alerts active.",
                tag = "mute_this_category",
                onClick = { onMute("category", item.category.key, item.category.label) }
            )

            PreferenceOptionRow(
                icon = Icons.Filled.DeleteOutline,
                title = "Remove this notification",
                subtitle = "Hide from Alert Center.",
                tag = "remove_this_notification",
                accent = AlertPalette.Red,
                onClick = onRemove
            )

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("prefs_cancel_button")
            ) {
                Text("Cancel", color = AlertPalette.TextSecondary, fontWeight = FontWeight.Medium)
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
    accent: Color = AlertPalette.TextPrimary,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = AlertPalette.ChipBg.copy(alpha = 0.7f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.6.dp, AlertPalette.Border),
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
                    .background(if (accent == AlertPalette.Red) AlertPalette.RedSoft else Color.White),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = accent, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = AlertPalette.TextSecondary, fontSize = 11.5.sp, lineHeight = 15.sp)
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlertPalette.Canvas,
        title = {
            Column {
                Text(
                    "Muted Notifications",
                    color = AlertPalette.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 18.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Individual posts, comments, people, or notification types you turned off.",
                    color = AlertPalette.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp
                )
            }
        },
        text = {
            if (mutes.isEmpty()) {
                Surface(
                    color = AlertPalette.ChipBg,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "All notification categories, posts, and creators are currently active.",
                        color = AlertPalette.TextSecondary,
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
                            color = AlertPalette.ChipBg.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.6.dp, AlertPalette.Border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = mute.reason,
                                        color = AlertPalette.TextPrimary,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 13.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Surface(
                                        color = AlertPalette.RedSoft,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = mute.muteType.uppercase(),
                                            color = AlertPalette.Red,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    onClick = { onUnmute(mute) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("unmute_${mute.muteType}_${mute.targetId}")
                                ) {
                                    Text("Turn On", color = AlertPalette.Red, fontWeight = FontWeight.Medium, fontSize = 12.5.sp)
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
                colors = ButtonDefaults.buttonColors(containerColor = AlertPalette.Red, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlertPalette.Canvas,
        icon = {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(AlertPalette.Verified.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Verified,
                    contentDescription = "Verified badge",
                    tint = AlertPalette.Verified,
                    modifier = Modifier.size(32.dp)
                )
            }
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Congratulations on Your Verification!",
                    color = AlertPalette.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 19.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "OFFICIAL BANTERLORE VERIFIED CREATOR",
                    color = AlertPalette.Red,
                    fontWeight = FontWeight.Medium,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.6.sp,
                    textAlign = TextAlign.Center
                )
            }
        },
        text = {
            Surface(
                color = AlertPalette.ChipBg.copy(alpha = 0.7f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.6.dp, AlertPalette.Border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Your account is officially recognized as an authentic, verified presence on BanterLore.",
                        color = AlertPalette.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Text(
                        "Your verified badge now appears on your profile, posts, comments, and chats—and stands out across community feeds, music discographies, and creator leaderboards.",
                        color = AlertPalette.TextSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = AlertPalette.Red, contentColor = Color.White),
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
    var phone by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlertPalette.Canvas,
        title = {
            Text(
                "Add Recovery Phone",
                color = AlertPalette.TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Keep your BanterLore account recoverable if you ever lose access to your device.",
                    color = AlertPalette.TextSecondary,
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
                Text("Cancel", color = AlertPalette.TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(phone) },
                enabled = phone.trim().length >= 7,
                colors = ButtonDefaults.buttonColors(containerColor = AlertPalette.Red, contentColor = Color.White),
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
