package com.banterlore.app.live

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.net.Uri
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

private val ShareBg = Color(0xFF0A0A0D)
private val ShareCard = Color(0xFF141418)
private val ShareElevated = Color(0xFF1E1E25)
private val ShareRed = Color(0xFFE11D48)
private val ShareBorder = Color(0x26FFFFFF)
private val ShareMuted = Color(0xFF9CA3AF)

private data class ShareRecipient(
    val userId: String,
    val displayName: String,
    val username: String,
    val avatarUrl: String?
)

private data class ExternalShareTarget(
    val id: String,
    val label: String,
    val subtitle: String,
    val category: String,
    val order: Int,
    val packageName: String,
    val activityName: String,
    val action: String,
    val legacyKey: String
)

private data class InstalledShareApp(
    val packageName: String,
    val name: String,
    val icon: ImageBitmap?,
    val priority: Int,
    val targets: List<ExternalShareTarget>
)

@Composable
fun LiveShareOverlay(
    ui: LiveUiState,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val streamId = ui.activeStream?.id?.trim().orEmpty()
    val shareUrl = if (streamId.isNotBlank()) {
        "https://banterlore.app/s/live/$streamId"
    } else {
        "https://banterlore.app/live"
    }
    val hostName = ui.hostDisplayName.takeIf { it.isNotBlank() && !it.equals("Loading...", ignoreCase = true) && !it.equals("Creator", ignoreCase = true) }
        ?: ui.hostUsername.takeIf { it.isNotBlank() && !it.equals("creator", ignoreCase = true) }
        ?: "BanterLore"
    val streamTitle = ui.title.ifBlank { "$hostName is LIVE" }
    val shareText = "Watch $hostName live on BanterLore: $streamTitle"
    val fullShareMessage = "$shareText\n$shareUrl"

    var searchQuery by remember { mutableStateOf("") }
    var recipients by remember { mutableStateOf<List<ShareRecipient>>(emptyList()) }
    var loadingRecipients by remember { mutableStateOf(true) }
    var sendingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var sentIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastSendAtMs by remember { mutableStateOf(0L) }
    var copiedLink by remember { mutableStateOf(false) }

    var installedApps by remember { mutableStateOf<List<InstalledShareApp>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(true) }
    var selectedMultiApp by remember { mutableStateOf<InstalledShareApp?>(null) }

    val myUserId = remember(ui.myUserId) {
        ui.myUserId.ifBlank { SupabaseClient.currentUserId.orEmpty() }.trim()
    }

    // Load installed external apps once
    LaunchedEffect(Unit) {
        loadingApps = true
        installedApps = withContext(Dispatchers.IO) { queryInstalledShareApps(context) }
        loadingApps = false
    }

    // Load BanterLore friends/search recipients
    LaunchedEffect(myUserId, searchQuery) {
        val q = searchQuery.trim()
        if (q.isNotEmpty()) delay(220L)
        loadingRecipients = true
        recipients = withContext(Dispatchers.IO) {
            fetchShareRecipients(context, myUserId, q)
        }
        loadingRecipients = false
    }

    Dialog(
        onDismissRequest = {
            if (selectedMultiApp != null) {
                selectedMultiApp = null
            } else {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ShareBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Top bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(ShareElevated)
                        .testTag("live_share_back_button")
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to livestream",
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Share Livestream",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "Stream continues live in the background",
                        color = ShareMuted,
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(ShareRed)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("LIVE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }

            HorizontalDivider(color = ShareBorder, thickness = 1.dp)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Stream preview & Copy Link card
                item(key = "preview_card") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(ShareCard)
                            .border(0.6.dp, ShareBorder, RoundedCornerShape(16.dp))
                            .padding(12.dp)
                    ) {
                        if (!ui.hostAvatarUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = ui.hostAvatarUrl,
                                contentDescription = hostName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .border(0.6.dp, ShareRed, CircleShape)
                            )
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(ShareElevated)
                                    .border(0.6.dp, ShareRed, CircleShape)
                            ) {
                                Text(
                                    hostName.take(1).uppercase(),
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                streamTitle,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "@${ui.hostUsername.ifBlank { hostName.lowercase().replace(" ", "") }}",
                                color = ShareMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Button(
                            onClick = {
                                copyTextToClipboard(context, shareUrl)
                                copiedLink = true
                                Toast.makeText(context, "Livestream link copied!", Toast.LENGTH_SHORT).show()
                                scope.launch {
                                    delay(2000L)
                                    copiedLink = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (copiedLink) ShareElevated else ShareRed,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("live_share_copy_link_button")
                        ) {
                            Icon(
                                if (copiedLink) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = "Copy link",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (copiedLink) "Copied" else "Copy Link",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // External Apps section
                item(key = "external_apps") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "SHARE TO APPS",
                            color = ShareMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.8.sp
                        )
                        if (loadingApps) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = ShareRed,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        } else {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(installedApps, key = { it.packageName }) { app ->
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .width(72.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                if (app.targets.size > 1) {
                                                    selectedMultiApp = app
                                                } else {
                                                    val target = app.targets.firstOrNull()
                                                    if (target != null) {
                                                        launchExternalShareTarget(
                                                            context = context,
                                                            target = target,
                                                            text = shareText,
                                                            url = shareUrl
                                                        )
                                                    } else {
                                                        launchSystemShareChooser(context, fullShareMessage)
                                                    }
                                                }
                                            }
                                            .padding(vertical = 6.dp, horizontal = 4.dp)
                                            .testTag("live_share_app_${app.packageName}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(ShareCard)
                                                .border(0.6.dp, ShareBorder, RoundedCornerShape(14.dp))
                                        ) {
                                            if (app.icon != null) {
                                                Image(
                                                    bitmap = app.icon,
                                                    contentDescription = app.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(40.dp)
                                                        .clip(RoundedCornerShape(10.dp))
                                                )
                                            } else {
                                                Text(
                                                    app.name.take(1).uppercase(),
                                                    color = Color.White,
                                                    fontSize = 18.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            app.name,
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }

                                // System More Apps chooser
                                item(key = "more_apps") {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .width(72.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable {
                                                launchSystemShareChooser(context, fullShareMessage)
                                            }
                                            .padding(vertical = 6.dp, horizontal = 4.dp)
                                            .testTag("live_share_more_apps_button")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(ShareElevated)
                                                .border(0.6.dp, ShareBorder, RoundedCornerShape(14.dp))
                                        ) {
                                            Icon(
                                                Icons.Filled.MoreHoriz,
                                                contentDescription = "More apps",
                                                tint = Color.White,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            "More",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Send in BanterLore header & search bar
                item(key = "banter_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "SEND IN BANTERLORE",
                            color = ShareMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.8.sp
                        )
                        if (myUserId.isBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(ShareCard)
                                    .border(0.6.dp, ShareBorder, RoundedCornerShape(14.dp))
                                    .padding(14.dp)
                            ) {
                                Text(
                                    "Sign in to send this livestream directly to your BanterLore friends.",
                                    color = ShareMuted,
                                    fontSize = 13.sp
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it.take(60) },
                                placeholder = {
                                    Text("Search friends or @username...", color = ShareMuted, fontSize = 13.sp)
                                },
                                leadingIcon = {
                                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = ShareMuted)
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = ShareMuted)
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = ShareCard,
                                    unfocusedContainerColor = ShareCard,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = ShareRed,
                                    unfocusedBorderColor = ShareBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("live_share_search_input")
                            )
                        }
                    }
                }

                if (myUserId.isNotBlank()) {
                    if (loadingRecipients) {
                        item(key = "loading_users") {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = ShareRed,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    } else if (recipients.isEmpty()) {
                        item(key = "empty_users") {
                            Text(
                                if (searchQuery.isNotBlank()) "No matching BanterLore accounts found."
                                else "Search for any BanterLore friend above to send this livestream.",
                                color = ShareMuted,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 20.dp)
                            )
                        }
                    } else {
                        items(recipients, key = { it.userId }) { user ->
                            val isSent = sentIds.contains(user.userId)
                            val isSending = sendingIds.contains(user.userId)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(ShareCard)
                                    .border(0.6.dp, ShareBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                if (!user.avatarUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = user.avatarUrl,
                                        contentDescription = user.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                    )
                                } else {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(ShareElevated)
                                    ) {
                                        Text(
                                            user.displayName.take(1).uppercase(),
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        user.displayName,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (user.username.isNotBlank()) {
                                        Text(
                                            "@${user.username}",
                                            color = ShareMuted,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Button(
                                    enabled = !isSent && !isSending,
                                    onClick = {
                                        val now = System.currentTimeMillis()
                                        if (now - lastSendAtMs < 500L) return@Button
                                        lastSendAtMs = now
                                        sendingIds = sendingIds + user.userId
                                        scope.launch {
                                            val ok = withContext(Dispatchers.IO) {
                                                sendLivestreamBanterDm(
                                                    context = context,
                                                    senderId = myUserId,
                                                    receiverId = user.userId,
                                                    message = fullShareMessage,
                                                    streamId = streamId,
                                                    hostName = hostName
                                                )
                                            }
                                            sendingIds = sendingIds - user.userId
                                            if (ok) {
                                                sentIds = sentIds + user.userId
                                                Toast.makeText(
                                                    context,
                                                    "Bantered to ${user.displayName}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                Toast.makeText(
                                                    context,
                                                    "Could not send right now. Try again.",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSent) ShareElevated else ShareRed,
                                        contentColor = Color.White,
                                        disabledContainerColor = ShareElevated,
                                        disabledContentColor = ShareMuted
                                    ),
                                    shape = RoundedCornerShape(999.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("live_share_banter_button_${user.userId}")
                                ) {
                                    Text(
                                        when {
                                            isSent -> "Bantered"
                                            isSending -> "..."
                                            else -> "Banter"
                                        },
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Destination picker modal for multi-area apps (Stories -> Messages -> Posts)
        selectedMultiApp?.let { multiApp ->
            AlertDialog(
                onDismissRequest = { selectedMultiApp = null },
                containerColor = ShareCard,
                titleContentColor = Color.White,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (multiApp.icon != null) {
                            Image(
                                bitmap = multiApp.icon,
                                contentDescription = multiApp.name,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        }
                        Text(
                            "Share to ${multiApp.name}",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        multiApp.targets.forEach { target ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(ShareElevated)
                                    .border(0.6.dp, ShareBorder, RoundedCornerShape(14.dp))
                                    .clickable {
                                        selectedMultiApp = null
                                        launchExternalShareTarget(
                                            context = context,
                                            target = target,
                                            text = shareText,
                                            url = shareUrl
                                        )
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        target.label,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        target.subtitle,
                                        color = ShareMuted,
                                        fontSize = 12.sp
                                    )
                                }
                                Icon(
                                    Icons.Filled.ChevronRight,
                                    contentDescription = target.label,
                                    tint = Color.White
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { selectedMultiApp = null }) {
                        Text("Cancel", color = ShareMuted, fontWeight = FontWeight.Medium)
                    }
                }
            )
        }
    }
    }
}

private val shareHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

private fun isFakeOrPlaceholderProfile(name: String, handle: String): Boolean {
    val n = name.trim().lowercase(Locale.US)
    val h = handle.trim().lowercase(Locale.US)
    return n.isBlank() || n == "creator" || n == "user" || h.startsWith("demo_") || h.startsWith("test_")
}

private fun fetchShareRecipients(
    context: Context,
    myUserId: String,
    searchQuery: String
): List<ShareRecipient> {
    if (myUserId.isBlank()) return emptyList()
    SupabaseClient.init(context)
    val token = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: SupabaseClient.ANON_KEY

    fun executeGet(url: String): JSONArray {
        val req = Request.Builder()
            .url(url)
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $token")
            .build()
        return try {
            shareHttpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty().trim()
                if (resp.isSuccessful && body.startsWith("[")) JSONArray(body) else JSONArray()
            }
        } catch (_: Exception) {
            JSONArray()
        }
    }

    fun parseProfiles(arr: JSONArray): List<ShareRecipient> {
        val out = mutableListOf<ShareRecipient>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val uid = obj.optString("user_id", "").ifBlank { obj.optString("id", "") }.trim()
            if (uid.isBlank() || uid == myUserId || !seen.add(uid)) continue
            val username = obj.optString("username", "").trim()
            val displayName = obj.optString("display_name", "").trim().ifBlank { username }
            if (isFakeOrPlaceholderProfile(displayName, username)) continue
            val avatar = obj.optString("avatar_url", "").trim().takeIf { it.isNotBlank() && it != "null" }
            out.add(ShareRecipient(uid, displayName, username, avatar))
        }
        return out
    }

    val cleanSearch = searchQuery.trim().replace(",", " ").replace("(", "").replace(")", "")
    if (cleanSearch.isNotBlank()) {
        val encoded = URLEncoder.encode("*$cleanSearch*", "UTF-8")
        val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
            "?or=(display_name.ilike.$encoded,username.ilike.$encoded)" +
            "&select=user_id,display_name,username,avatar_url&limit=25"
        return parseProfiles(executeGet(url))
    }

    // Prioritize recent DM contacts + following
    val orderedIds = LinkedHashSet<String>()
    val dmArr = executeGet(
        "${SupabaseClient.SUPABASE_URL}/rest/v1/direct_messages" +
            "?or=(sender_id.eq.$myUserId,receiver_id.eq.$myUserId)" +
            "&select=sender_id,receiver_id&order=created_at.desc&limit=40"
    )
    for (i in 0 until dmArr.length()) {
        val row = dmArr.optJSONObject(i) ?: continue
        val s = row.optString("sender_id", "")
        val r = row.optString("receiver_id", "")
        val other = if (s == myUserId) r else s
        if (other.isNotBlank() && other != myUserId) orderedIds.add(other)
    }

    val followArr = executeGet(
        "${SupabaseClient.SUPABASE_URL}/rest/v1/follows" +
            "?follower_id=eq.$myUserId&select=following_id&limit=40"
    )
    for (i in 0 until followArr.length()) {
        val other = followArr.optJSONObject(i)?.optString("following_id", "").orEmpty()
        if (other.isNotBlank() && other != myUserId) orderedIds.add(other)
    }

    val results = mutableListOf<ShareRecipient>()
    val seen = HashSet<String>()
    if (orderedIds.isNotEmpty()) {
        val idCsv = orderedIds.take(30).joinToString(",")
        val profArr = executeGet(
            "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?user_id=in.($idCsv)&select=user_id,display_name,username,avatar_url&limit=30"
        )
        val byId = parseProfiles(profArr).associateBy { it.userId }
        for (id in orderedIds) {
            val u = byId[id]
            if (u != null && seen.add(u.userId)) results.add(u)
        }
    }

    if (results.size < 12) {
        val fallbackArr = executeGet(
            "${SupabaseClient.SUPABASE_URL}/rest/v1/profiles" +
                "?select=user_id,display_name,username,avatar_url&order=created_at.desc&limit=25"
        )
        for (u in parseProfiles(fallbackArr)) {
            if (seen.add(u.userId)) results.add(u)
            if (results.size >= 20) break
        }
    }
    return results
}

private suspend fun sendLivestreamBanterDm(
    context: Context,
    senderId: String,
    receiverId: String,
    message: String,
    streamId: String,
    hostName: String
): Boolean {
    if (senderId.isBlank() || receiverId.isBlank()) return false
    SupabaseClient.init(context)
    var token = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: SupabaseClient.ANON_KEY

    fun tryInsertDm(payload: JSONObject, authToken: String): Pair<Boolean, String> {
        val req = Request.Builder()
            .url("${SupabaseClient.SUPABASE_URL}/rest/v1/direct_messages")
            .addHeader("apikey", SupabaseClient.ANON_KEY)
            .addHeader("Authorization", "Bearer $authToken")
            .addHeader("Content-Type", "application/json")
            .addHeader("Prefer", "return=minimal")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            shareHttpClient.newCall(req).execute().use { resp ->
                resp.isSuccessful to (resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            false to (e.message ?: "")
        }
    }

    val fullPayload = JSONObject().apply {
        put("sender_id", senderId)
        put("receiver_id", receiverId)
        put("recipient_id", receiverId)
        put("message", message)
    }

    var (ok, errBody) = tryInsertDm(fullPayload, token)
    if (!ok && (errBody.contains("JWT", ignoreCase = true) || errBody.contains("401") || errBody.contains("42501"))) {
        val refreshed = SupabaseClient.refreshAccessToken(context, force = false)
        if (!refreshed.isNullOrBlank()) {
            token = refreshed
            val retry = tryInsertDm(fullPayload, token)
            ok = retry.first
            errBody = retry.second
        }
    }
    if (!ok && errBody.contains("recipient_id", ignoreCase = true)) {
        val minimalPayload = JSONObject().apply {
            put("sender_id", senderId)
            put("receiver_id", receiverId)
            put("message", message)
        }
        val retry = tryInsertDm(minimalPayload, token)
        ok = retry.first
    }

    if (ok) {
        // Best-effort notification insert
        try {
            val notif = JSONObject().apply {
                put("user_id", receiverId)
                put("actor_id", senderId)
                put("type", "message")
                put("title", "Shared a Livestream")
                put("body", "Invited you to watch $hostName live")
                if (streamId.isNotBlank()) {
                    put("data", JSONObject().apply {
                        put("stream_id", streamId)
                        put("kind", "live_share")
                    })
                }
            }
            val nReq = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/notifications")
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .post(notif.toString().toRequestBody("application/json".toMediaType()))
                .build()
            shareHttpClient.newCall(nReq).execute().close()
        } catch (_: Exception) {}
    }
    return ok
}

private fun drawableToImageBitmap(drawable: Drawable?): ImageBitmap? {
    if (drawable == null) return null
    return try {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

private fun firstInstalledPkg(pm: PackageManager, vararg pkgs: String): String? {
    for (p in pkgs) {
        try {
            pm.getPackageInfo(p, 0)
            return p
        } catch (_: Exception) {}
    }
    return null
}

private fun shareAppPriority(pkg: String): Int = when (pkg) {
    "com.whatsapp" -> 1
    "com.whatsapp.w4b" -> 2
    "com.facebook.katana" -> 3
    "com.facebook.lite" -> 4
    "com.instagram.android" -> 5
    "com.zhiliaoapp.musically" -> 6
    "com.ss.android.ugc.trill" -> 7
    "org.telegram.messenger" -> 8
    "org.telegram.plus" -> 9
    "com.twitter.android" -> 10
    "com.snapchat.android" -> 11
    "com.facebook.orca" -> 12
    "com.facebook.mlite" -> 13
    "com.google.android.apps.messaging" -> 14
    "com.android.mms" -> 15
    "com.google.android.gm" -> 16
    else -> 100
}

private fun classifyTargetOrder(label: String, activityName: String): Int {
    val c = "$label $activityName".lowercase(Locale.US)
    return when {
        c.contains("story") || c.contains("stories") || c.contains("status") -> 1
        c.contains("message") || c.contains("messenger") || c.contains("direct") ||
            c.contains("chat") || c.contains("inbox") || c.contains("dm") || c.contains("send") -> 2
        c.contains("feed") || c.contains("post") || c.contains("timeline") ||
            c.contains("news") || c.contains("reel") || c.contains("tweet") ||
            c.contains("compose") || c.contains("share") -> 3
        else -> 4
    }
}

private fun queryInstalledShareApps(context: Context): List<InstalledShareApp> {
    val pm = context.packageManager
    val myPkg = context.packageName
    val byPkg = LinkedHashMap<String, MutableList<ResolveInfo>>()

    for (mime in listOf("text/plain", "image/*")) {
        val q = Intent(Intent.ACTION_SEND).apply { type = mime }
        val infos = try {
            pm.queryIntentActivities(q, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (_: Exception) {
            emptyList()
        }
        for (ri in infos) {
            val ai = ri.activityInfo ?: continue
            if (!ai.exported) continue
            val pkg = ai.packageName.orEmpty()
            if (pkg.isBlank() || pkg == myPkg) continue
            if (pkg == "com.android.bluetooth" || pkg == "com.android.nfc" ||
                pkg == "com.google.android.gms" || pkg == "com.android.printspooler"
            ) continue
            val list = byPkg.getOrPut(pkg) { mutableListOf() }
            if (list.none { it.activityInfo?.name == ai.name }) {
                list.add(ri)
            }
        }
    }

    val knownSocials = listOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "com.facebook.katana", "com.facebook.lite",
        "com.facebook.orca", "com.facebook.mlite",
        "com.instagram.android",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "org.telegram.messenger", "com.twitter.android", "com.snapchat.android"
    )
    for (kp in knownSocials) {
        if (!byPkg.containsKey(kp) && firstInstalledPkg(pm, kp) != null) {
            byPkg[kp] = mutableListOf()
        }
    }

    val hasFacebookMain = byPkg.containsKey("com.facebook.katana") || byPkg.containsKey("com.facebook.lite")
    val messengerPkg = firstInstalledPkg(pm, "com.facebook.orca", "com.facebook.mlite")

    val apps = mutableListOf<InstalledShareApp>()
    for ((pkg, actList) in byPkg) {
        if (hasFacebookMain && (pkg == "com.facebook.orca" || pkg == "com.facebook.mlite")) {
            continue
        }
        val appLabel = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().trim()
        } catch (_: Exception) {
            ""
        }
        if (appLabel.isBlank()) continue

        val icon = try {
            drawableToImageBitmap(pm.getApplicationIcon(pkg))
        } catch (_: Exception) {
            null
        }

        val targets = mutableListOf<ExternalShareTarget>()
        when (pkg) {
            "com.facebook.katana", "com.facebook.lite" -> {
                targets.add(ExternalShareTarget("fb-story", "Stories", "Share to your Facebook Story", "stories", 1, pkg, "", "com.facebook.stories.ADD_TO_STORY", "fb-story"))
                if (messengerPkg != null) {
                    targets.add(ExternalShareTarget("fb-msg", "Messages", "Send via Facebook Messenger", "messages", 2, messengerPkg, "", Intent.ACTION_SEND, "fb-msg"))
                } else {
                    targets.add(ExternalShareTarget("fb-msg", "Messages", "Send in Facebook Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "fb-msg"))
                }
                targets.add(ExternalShareTarget("fb-feed", "Posts", "Share as a Facebook Post", "posts", 3, pkg, "", Intent.ACTION_SEND, "fb-feed"))
            }
            "com.instagram.android" -> {
                targets.add(ExternalShareTarget("ig-story", "Stories", "Share to your Instagram Story", "stories", 1, pkg, "", "com.instagram.share.ADD_TO_STORY", "ig-story"))
                targets.add(ExternalShareTarget("ig-dm", "Messages", "Send in Instagram Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "ig-dm"))
                targets.add(ExternalShareTarget("ig-feed", "Posts", "Share as an Instagram Post", "posts", 3, pkg, "", "com.instagram.share.ADD_TO_FEED", "ig-feed"))
            }
            "com.whatsapp", "com.whatsapp.w4b" -> {
                targets.add(ExternalShareTarget("wa-status", "Stories", "Share to WhatsApp Status", "stories", 1, pkg, "", Intent.ACTION_SEND, "wa-status"))
                targets.add(ExternalShareTarget("whatsapp", "Messages", "Send to a WhatsApp Chat", "messages", 2, pkg, "", Intent.ACTION_SEND, "whatsapp"))
            }
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> {
                targets.add(ExternalShareTarget("tiktok-msg", "Messages", "Send in TikTok Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "tiktok-msg"))
                targets.add(ExternalShareTarget("tiktok", "Posts", "Share as a TikTok Post", "posts", 3, pkg, "", Intent.ACTION_SEND, "tiktok"))
            }
            else -> {
                val dedup = LinkedHashMap<String, ExternalShareTarget>()
                if (actList.isNotEmpty()) {
                    for (ri in actList) {
                        val actName = ri.activityInfo?.name.orEmpty()
                        val rawLabel = try {
                            ri.loadLabel(pm).toString().trim()
                        } catch (_: Exception) {
                            appLabel
                        }.ifBlank { appLabel }
                        val order = classifyTargetOrder(rawLabel, actName)
                        val cat = when (order) {
                            1 -> "stories"
                            2 -> "messages"
                            3 -> "posts"
                            else -> "other"
                        }
                        val (displayLabel, sub) = when (order) {
                            1 -> "Stories" to "Share to $appLabel Stories"
                            2 -> "Messages" to "Send via $appLabel Messages"
                            3 -> "Posts" to "Share as a $appLabel Post"
                            else -> rawLabel to "Share via $appLabel"
                        }
                        val key = if (order <= 3) cat else "other:${displayLabel.lowercase(Locale.US)}"
                        if (!dedup.containsKey(key)) {
                            dedup[key] = ExternalShareTarget(
                                id = "$pkg:$key",
                                label = displayLabel,
                                subtitle = sub,
                                category = cat,
                                order = order,
                                packageName = pkg,
                                activityName = actName,
                                action = Intent.ACTION_SEND,
                                legacyKey = ""
                            )
                        }
                    }
                } else {
                    dedup["default"] = ExternalShareTarget(
                        id = "$pkg:default",
                        label = appLabel,
                        subtitle = "Share via $appLabel",
                        category = "messages",
                        order = 2,
                        packageName = pkg,
                        activityName = "",
                        action = Intent.ACTION_SEND,
                        legacyKey = ""
                    )
                }
                targets.addAll(dedup.values)
            }
        }

        targets.sortBy { it.order }
        apps.add(InstalledShareApp(pkg, appLabel, icon, shareAppPriority(pkg), targets))
    }

    apps.sortWith(compareBy<InstalledShareApp> { it.priority }.thenBy { it.name.lowercase(Locale.US) })
    return apps.take(24)
}

private fun copyTextToClipboard(context: Context, text: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("BanterLore Livestream", text))
    } catch (_: Exception) {}
}

private fun launchSystemShareChooser(context: Context, message: String) {
    try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
        }
        context.startActivity(Intent.createChooser(send, "Share Livestream"))
    } catch (_: Exception) {}
}

private fun launchExternalShareTarget(
    context: Context,
    target: ExternalShareTarget,
    text: String,
    url: String
) {
    val shareMessage = if (text.isBlank()) url else "$text\n$url"
    copyTextToClipboard(context, shareMessage)

    fun tryLaunch(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }

    // Try explicit component or action first
    if (target.packageName.isNotBlank()) {
        val primary = Intent(target.action.ifBlank { Intent.ACTION_SEND }).apply {
            if (target.activityName.isNotBlank()) {
                component = ComponentName(target.packageName, target.activityName)
            } else {
                setPackage(target.packageName)
            }
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareMessage)
        }
        if (tryLaunch(primary)) return

        // Package-level ACTION_SEND fallback
        val pkgFallback = Intent(Intent.ACTION_SEND).apply {
            setPackage(target.packageName)
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareMessage)
        }
        if (tryLaunch(pkgFallback)) return
    }

    // Web fallbacks for major social targets
    val webFallbackUrl = when (target.legacyKey) {
        "whatsapp", "wa-status" -> "https://api.whatsapp.com/send?text=${Uri.encode(shareMessage)}"
        "fb-feed", "fb-story" -> "https://www.facebook.com/sharer/sharer.php?u=${Uri.encode(url)}"
        "telegram" -> "https://t.me/share/url?url=${Uri.encode(url)}&text=${Uri.encode(text)}"
        "x" -> "https://twitter.com/intent/tweet?text=${Uri.encode(text)}&url=${Uri.encode(url)}"
        else -> null
    }
    if (webFallbackUrl != null && tryLaunch(Intent(Intent.ACTION_VIEW, Uri.parse(webFallbackUrl)))) {
        return
    }
    launchSystemShareChooser(context, shareMessage)
}
