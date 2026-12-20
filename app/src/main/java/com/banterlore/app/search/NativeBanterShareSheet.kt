package com.banterlore.app.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class ShareUserRow(
    val userId: String,
    val displayName: String,
    val username: String,
    val avatarUrl: String?
)

private data class ShareTargetApp(
    val label: String,
    val packageName: String,
    val activityName: String,
    val icon: Drawable
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeBanterShareSheet(
    post: SearchPostItem,
    onDismiss: () -> Unit,
    onShareCompleted: () -> Unit,
    onRequireAuth: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(context) { NativeSupabaseApi(context) }
    val palette = LocalBanterPalette.current

    val rawId = remember(post.id) { post.id.substringBefore("_c") }
    val contentType = remember(post.postType) { if (post.isSong) "song" else "post" }
    val shareUrl = remember(rawId, contentType) {
        ExternalShareAttributionManager.appendRefParam(
            "https://banterlore.app/s/$contentType/$rawId",
            context
        )
    }
    val shareText = remember(post.caption, post.authorName, shareUrl) {
        val cap = post.caption.trim().take(120)
        if (cap.isNotEmpty()) "$cap\n$shareUrl"
        else "Check out ${post.authorName}'s post on BanterLore!\n$shareUrl"
    }

    var searchQuery by remember { mutableStateOf("") }
    var users by remember { mutableStateOf<List<ShareUserRow>>(emptyList()) }
    var loadingUsers by remember { mutableStateOf(true) }
    var banteredIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var sendingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var externalApps by remember { mutableStateOf<List<ShareTargetApp>>(emptyList()) }

    LaunchedEffect(Unit) {
        externalApps = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                val probe = Intent(Intent.ACTION_SEND).apply { type = "text/plain" }
                val resolved = pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
                val myPkg = context.packageName
                val seen = HashSet<String>()
                resolved
                    .filter { it.activityInfo.packageName != myPkg }
                    .mapNotNull { info ->
                        val pkg = info.activityInfo.packageName
                        val act = info.activityInfo.name
                        if (!seen.add(pkg)) return@mapNotNull null
                        val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                        val icon = info.loadIcon(pm)
                        ShareTargetApp(label, pkg, act, icon)
                    }
                    .sortedWith(
                        compareByDescending<ShareTargetApp> {
                            val l = it.packageName.lowercase()
                            l.contains("whatsapp") || l.contains("telegram") ||
                                l.contains("instagram") || l.contains("facebook") ||
                                l.contains("orca") || l.contains("mms") || l.contains("messaging")
                        }.thenBy { it.label.lowercase() }
                    )
                    .take(18)
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) {
        loadingUsers = true
        users = withContext(Dispatchers.IO) {
            val myUid = api.currentUserId().orEmpty()
            var res = api.get("public_profiles?select=user_id,display_name,username,avatar_url&limit=40")
            if (!res.ok) {
                res = api.get("profiles?select=user_id,display_name,username,avatar_url&limit=40")
            }
            if (!res.ok) return@withContext emptyList()
            val arr = NativeSupabaseApi.parseJsonArray(res.body)
            val seen = HashSet<String>()
            val list = mutableListOf<ShareUserRow>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uid = o.optString("user_id", "").trim()
                if (uid.isBlank() || uid == myUid || !seen.add(uid)) continue
                val un = o.optString("username", "").trim().trimStart('@')
                val dn = o.optString("display_name", "").trim().ifBlank { un.ifBlank { "BanterLore Member" } }
                val av = o.optString("avatar_url", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                list.add(ShareUserRow(uid, dn, un, av))
            }
            list
        }
        loadingUsers = false
    }

    val filteredUsers = remember(users, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) users
        else users.filter {
            it.displayName.lowercase().contains(q) || it.username.lowercase().contains(q)
        }
    }

    fun sendBanter(target: ShareUserRow) {
        if (!api.isAuthenticated()) {
            onDismiss()
            onRequireAuth()
            return
        }
        val senderId = api.currentUserId().orEmpty()
        if (senderId.isBlank() || target.userId in banteredIds || target.userId in sendingIds) return
        sendingIds = sendingIds + target.userId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val payload = JSONObject()
                    .put("sender_id", senderId)
                    .put("receiver_id", target.userId)
                    .put("message", shareText)
                var res = api.post("direct_messages", payload)
                if (!res.ok) {
                    val alt = JSONObject()
                        .put("sender_id", senderId)
                        .put("receiver_id", target.userId)
                        .put("content", shareText)
                    res = api.post("direct_messages", alt)
                }
                if (res.ok) {
                    // Best-effort notification to recipient
                    runCatching {
                        api.invokeEdgeFunction(
                            "send-notification",
                            JSONObject()
                                .put("title", "New Banter")
                                .put("message", "Shared a post with you on BanterLore")
                                .put("targetType", "specific")
                                .put("targetUserIds", JSONArray().put(target.userId))
                                .put("actionUrl", "/messages/$senderId")
                                .put("eventType", "direct_message")
                                .put("dispatchFcm", true)
                        )
                    }
                    Result.success(Unit)
                } else {
                    Result.failure(
                        IllegalStateException(
                            NativeSupabaseApi.extractErrorMessage(res.body, "Could not send Banter")
                        )
                    )
                }
            }
            sendingIds = sendingIds - target.userId
            result.fold(
                onSuccess = {
                    banteredIds = banteredIds + target.userId
                    onShareCompleted()
                    Toast.makeText(context, "Bantered to ${target.displayName}", Toast.LENGTH_SHORT).show()
                },
                onFailure = {
                    Toast.makeText(context, it.message ?: "Failed to send Banter", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.bg,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
                .testTag("banter_share_sheet")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Share & Banter",
                    color = palette.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close share sheet", tint = palette.muted)
                }
            }

            // Search people bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.surface)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = palette.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        Text("Search people to Banter...", color = palette.muted, fontSize = 13.sp)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = palette.text, fontSize = 13.sp),
                        cursorBrush = SolidColor(BanterRed),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // In-app users with "Banter" button next to each name
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 260.dp)
            ) {
                when {
                    loadingUsers -> {
                        Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = BanterRed, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                        }
                    }
                    filteredUsers.isEmpty() -> {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text("No users found", color = palette.muted, fontSize = 13.sp)
                        }
                    }
                    else -> {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(filteredUsers, key = { it.userId }) { target ->
                                val isSent = target.userId in banteredIds
                                val isSending = target.userId in sendingIds
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BanterLoreAvatar(target.avatarUrl, target.displayName, size = 38.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = target.displayName,
                                            color = palette.text,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (target.username.isNotBlank()) {
                                            Text(
                                                text = "@${target.username}",
                                                color = palette.muted,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clickable(enabled = !isSent && !isSending) { sendBanter(target) }
                                            .testTag("banter_send_${target.userId}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(if (isSent) palette.surfaceVariant else BanterRed)
                                                .padding(horizontal = 12.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (isSending) {
                                                CircularProgressIndicator(
                                                    color = Color.White,
                                                    strokeWidth = 1.5.dp,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            } else if (isSent) {
                                                Icon(Icons.Filled.Check, contentDescription = null, tint = palette.text, modifier = Modifier.size(13.dp))
                                                Spacer(Modifier.width(3.dp))
                                                Text("Sent", color = palette.text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                            } else {
                                                Text("Banter", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = palette.border, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 8.dp))

            // External apps + Copy Link
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "copy_link") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(62.dp)
                            .clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("BanterLore link", shareUrl))
                                Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                                onDismiss()
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(palette.surfaceVariant)
                                .border(0.6.dp, palette.border, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy link", tint = palette.text, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Copy link", color = palette.text, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
                items(externalApps, key = { it.packageName }) { app ->
                    val bmp = remember(app.packageName) {
                        runCatching { app.icon.toBitmap(96, 96).asImageBitmap() }.getOrNull()
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(62.dp)
                            .clickable {
                                val launch = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, shareText)
                                    setClassName(app.packageName, app.activityName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching {
                                    context.startActivity(launch)
                                    onShareCompleted()
                                }.onFailure {
                                    Toast.makeText(context, "Could not open ${app.label}", Toast.LENGTH_SHORT).show()
                                }
                                onDismiss()
                            }
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = app.label,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.surfaceVariant)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = app.label,
                            color = palette.text,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
