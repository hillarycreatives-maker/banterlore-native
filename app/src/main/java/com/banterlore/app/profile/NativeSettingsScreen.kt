package com.banterlore.app.profile

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.utils.*
import org.json.JSONArray
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeSettingsScreen(
    initialProfile: ProfileSummary,
    initialSubPage: SettingsSubPage,
    repository: SupabaseProfileRepository,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenAdmin: () -> Unit,
    onOpenVerification: () -> Unit,
    onSignedOut: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var subPage by remember { mutableStateOf(initialSubPage) }
    var displayName by remember { mutableStateOf(initialProfile.displayName) }
    var username by remember { mutableStateOf(initialProfile.username) }
    var bio by remember { mutableStateOf(initialProfile.bio) }
    var country by remember { mutableStateOf(initialProfile.country) }
    var primaryDomain by remember { mutableStateOf(initialProfile.primaryDomain.ifBlank { initialProfile.niche }) }
    var selectedDomainsText by remember { mutableStateOf(initialProfile.selectedDomains.joinToString(", ")) }
    var specializationsText by remember { mutableStateOf(initialProfile.specializations.joinToString(", ")) }
    var avatarUrl by remember { mutableStateOf(initialProfile.avatarUrl) }
    var coverUrl by remember { mutableStateOf(initialProfile.coverPhotoUrl) }
    var isPublic by remember { mutableStateOf(initialProfile.isPublic) }
    var showEmail by remember { mutableStateOf(initialProfile.showEmail) }
    var showPhone by remember { mutableStateOf(initialProfile.showPhone) }
    var showFavorites by remember { mutableStateOf(initialProfile.showFavorites) }

    var usernameAvailable by remember { mutableStateOf(true) }
    var permanentUsernameLocked by remember { mutableStateOf(false) }
    var activeVerifiedBadge by remember { mutableStateOf(initialProfile.isVerified) }
    var checkingUsername by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var uploadingPhoto by remember { mutableStateOf(false) }
    var showSignOutConfirm by remember { mutableStateOf(false) }

    var blockedList by remember { mutableStateOf<List<BlockedUserItem>>(emptyList()) }
    var txList by remember { mutableStateOf<List<CoinTransactionItem>>(emptyList()) }
    var loadingSubList by remember { mutableStateOf(false) }

    BackHandler(enabled = subPage != SettingsSubPage.MAIN || showSignOutConfirm) {
        if (showSignOutConfirm) showSignOutConfirm = false else subPage = SettingsSubPage.MAIN
    }

    // The settings screen can remain composed while account data finishes loading.
    // Refresh form state whenever the repository supplies a newer profile snapshot.
    LaunchedEffect(initialProfile) {
        displayName = initialProfile.displayName
        username = initialProfile.username
        bio = initialProfile.bio
        country = initialProfile.country
        primaryDomain = initialProfile.primaryDomain.ifBlank { initialProfile.niche }
        selectedDomainsText = initialProfile.selectedDomains.joinToString(", ")
        specializationsText = initialProfile.specializations.joinToString(", ")
        avatarUrl = initialProfile.avatarUrl
        coverUrl = initialProfile.coverPhotoUrl
        isPublic = initialProfile.isPublic
        showEmail = initialProfile.showEmail
        showPhone = initialProfile.showPhone
        showFavorites = initialProfile.showFavorites
    }

    LaunchedEffect(initialProfile.userId, initialProfile.isVerified) {
        val api = NativeSupabaseApi(context)
        val response = api.get("badge_identity_applications?select=id&user_id=eq." + initialProfile.userId + "&requested_plan=eq.permanent&status=eq.approved&limit=1")
        if (response.ok) {
            permanentUsernameLocked = runCatching { JSONArray(response.body).length() > 0 }.getOrDefault(false)
            if (permanentUsernameLocked) username = initialProfile.username
        }
        val badgeResponse = api.get("verification_badges?select=id,entitlement_type,expires_at&user_id=eq." + initialProfile.userId + "&limit=20")
        val badgeRows = if (badgeResponse.ok) runCatching { JSONArray(badgeResponse.body) }.getOrNull() else null
        val hasActiveBadgeEntitlement = badgeRows?.let { rows ->
            (0 until rows.length()).any { index ->
                val badge = rows.optJSONObject(index) ?: return@any false
                val type = badge.optString("entitlement_type").orEmpty()
                val expiryText = badge.optString("expires_at").takeUnless { it.isBlank() || it == "null" }
                val expiry = expiryText?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
                type == "permanent" || expiryText == null || (expiry != null && expiry > System.currentTimeMillis())
            }
        } ?: false
        // The profile verification flag also covers badges granted directly by an administrator.
        // Keep the server-derived profile state if the badge table is temporarily unavailable.
        activeVerifiedBadge = initialProfile.isVerified || hasActiveBadgeEntitlement
    }

    LaunchedEffect(username) {
        val clean = username.trim().lowercase().removePrefix("@")
        if (clean.length < 3) {
            usernameAvailable = false
            return@LaunchedEffect
        }
        checkingUsername = true
        delay(350)
        usernameAvailable = repository.checkUsernameAvailable(clean, initialProfile.username)
        checkingUsername = false
    }

    LaunchedEffect(subPage) {
        when (subPage) {
            SettingsSubPage.BLOCKED_USERS -> {
                loadingSubList = true
                repository.loadBlockedUsers().onSuccess { blockedList = it }
                loadingSubList = false
            }
            SettingsSubPage.TRANSACTIONS -> {
                loadingSubList = true
                repository.loadCoinTransactions().onSuccess { txList = it }
                loadingSubList = false
            }
            SettingsSubPage.MAIN -> {}
        }
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                uploadingPhoto = true
                repository.uploadProfilePhoto(uri, isCover = false).fold(
                    onSuccess = { url ->
                        avatarUrl = url
                        snackbarHostState.showSnackbar("Avatar uploaded! Tap Save to keep changes.")
                    },
                    onFailure = { snackbarHostState.showSnackbar(it.message ?: "Upload failed") }
                )
                uploadingPhoto = false
            }
        }
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                uploadingPhoto = true
                repository.uploadProfilePhoto(uri, isCover = true).fold(
                    onSuccess = { url ->
                        coverUrl = url
                        snackbarHostState.showSnackbar("Cover photo uploaded! Tap Save.")
                    },
                    onFailure = { snackbarHostState.showSnackbar(it.message ?: "Upload failed") }
                )
                uploadingPhoto = false
            }
        }
    }

    if (showSignOutConfirm) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            containerColor = BanterSurface,
            title = { Text("Sign Out?", color = BanterText, fontWeight = FontWeight.Medium) },
            text = { Text("You can sign back in anytime to access your account.", color = BanterMuted) },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirm = false
                        repository.signOut()
                        onSignedOut()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Sign Out") }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }, modifier = Modifier.heightIn(min = 48.dp)) {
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
                    IconButton(
                        onClick = {
                            if (subPage != SettingsSubPage.MAIN) subPage = SettingsSubPage.MAIN else onBack()
                        },
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                title = {
                    Text(
                        text = when (subPage) {
                            SettingsSubPage.MAIN -> "Edit Profile & Settings"
                            SettingsSubPage.BLOCKED_USERS -> "Blocked Users"
                            SettingsSubPage.TRANSACTIONS -> "Coin Transactions"
                        },
                        color = BanterText,
                        fontWeight = FontWeight.Medium,
                        fontSize = 17.sp
                    )
                },
                actions = {
                    if (subPage == SettingsSubPage.MAIN) {
                        TextButton(
                            enabled = !saving && !uploadingPhoto && usernameAvailable,
                            onClick = {
                                scope.launch {
                                    saving = true
                                    repository.saveProfileSettings(
                                        displayName, username, bio, country,
                                        avatarUrl, coverUrl, isPublic, showEmail, showPhone, showFavorites,
                                        primaryDomain,
                                        selectedDomainsText.split(",").map { it.trim() }.filter { it.isNotBlank() },
                                        specializationsText.split(",").map { it.trim() }.filter { it.isNotBlank() }
                                    ).fold(
                                        onSuccess = {
                                            snackbarHostState.showSnackbar("Profile saved")
                                            onSaved()
                                        },
                                        onFailure = { snackbarHostState.showSnackbar(it.message ?: "Save failed") }
                                    )
                                    saving = false
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("settings_save_button")
                        ) {
                            if (saving) {
                                CircularProgressIndicator(color = BanterRed, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = BanterRed, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Save", color = BanterRed, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        when (subPage) {
            SettingsSubPage.BLOCKED_USERS -> {
                if (loadingSubList) {
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BanterRed)
                    }
                } else if (blockedList.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        EmptyStateBlock(Icons.Filled.Block, "No blocked users", "Accounts you block won't be able to message or interact with you.")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(blockedList, key = { it.blockedUserId }) { u ->
                            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    BanterLoreAvatar(u.avatarUrl, u.displayName, size = 44.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(u.displayName, color = BanterText, fontWeight = FontWeight.Medium)
                                        Text("Blocked ${formatRelativeTime(u.createdAt)}", color = BanterMuted, fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                repository.toggleBlock(u.blockedUserId, true).onSuccess {
                                                    blockedList = blockedList.filterNot { it.blockedUserId == u.blockedUserId }
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                                        modifier = Modifier.height(48.dp)
                                    ) { Text("Unblock", color = BanterText, fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                }
            }
            SettingsSubPage.TRANSACTIONS -> {
                if (loadingSubList) {
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BanterRed)
                    }
                } else if (txList.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                        EmptyStateBlock(Icons.Filled.ReceiptLong, "No coin transactions", "Coin top-ups, gifts, unlocks, and payouts appear here.")
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(txList, key = { it.id }) { tx ->
                            val isCredit = tx.amount >= 0
                            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = tx.description.ifBlank { tx.type.replace('_', ' ').replaceFirstChar { it.uppercase() } },
                                            color = BanterText,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text("${formatRelativeTime(tx.createdAt)} • ${tx.status}", color = BanterMuted, fontSize = 12.sp)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = "${if (isCredit) "+" else ""}${tx.amount} coins",
                                        color = if (isCredit) Color(0xFF16A34A) else BanterRed,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
            SettingsSubPage.MAIN -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        BanterLoreAvatar(avatarUrl, displayName, size = 72.dp, showRing = true)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !uploadingPhoto,
                                onClick = { avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                colors = ButtonDefaults.buttonColors(containerColor = BanterSurfaceVariant),
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Icon(Icons.Filled.CameraAlt, contentDescription = null, tint = BanterText, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (uploadingPhoto) "Uploading..." else "Change Avatar", color = BanterText, fontSize = 13.sp)
                            }
                            OutlinedButton(
                                enabled = !uploadingPhoto,
                                onClick = { coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                Text("Change Cover Photo", color = BanterText, fontSize = 13.sp)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Display Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_display_name")
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.lowercase().replace(" ", "") },
                        label = { Text("Username (@handle)") },
                        singleLine = true,
                        enabled = !permanentUsernameLocked,
                        isError = !usernameAvailable,
                        supportingText = {
                            Text(
                                when {
                                    permanentUsernameLocked -> "Permanently locked to your approved legal identity. Your display name remains editable."
                                    checkingUsername -> "Checking availability..."
                                    !usernameAvailable -> "Username unavailable or too short (min 3 chars)"
                                    else -> "Username is available"
                                },
                                color = if (permanentUsernameLocked) BanterMuted else if (!usernameAvailable) BanterRed else Color(0xFF16A34A)
                            )
                        },
                        modifier = Modifier.fillMaxWidth().testTag("settings_username")
                    )

                    OutlinedTextField(
                        value = bio,
                        onValueChange = { bio = it.take(240) },
                        label = { Text("Bio") },
                        minLines = 3,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = country,
                        onValueChange = { country = it },
                        label = { Text("Country / Region") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text("Creator Profile", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                    OutlinedTextField(
                        value = primaryDomain,
                        onValueChange = { primaryDomain = it },
                        label = { Text("Primary Creator Domain") },
                        placeholder = { Text("Music, Comedy, Gaming...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_primary_domain")
                    )
                    OutlinedTextField(
                        value = selectedDomainsText,
                        onValueChange = { selectedDomainsText = it },
                        label = { Text("Selected Domains") },
                        placeholder = { Text("Music, Comedy, Tech") },
                        supportingText = { Text("Separate multiple domains with commas") },
                        modifier = Modifier.fillMaxWidth().testTag("settings_selected_domains")
                    )
                    OutlinedTextField(
                        value = specializationsText,
                        onValueChange = { specializationsText = it },
                        label = { Text("Interests & Specializations") },
                        placeholder = { Text("Afrobeats, Hip Hop, Podcasts") },
                        supportingText = { Text("Separate multiple interests with commas") },
                        modifier = Modifier.fillMaxWidth().testTag("settings_specializations")
                    )

                    if (initialProfile.isOwnProfile) {
                        Text("Personal Account Details", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                        Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column {
                                    Text("Date of Birth", color = BanterMuted, fontSize = 12.sp)
                                    Text(initialProfile.dateOfBirth?.takeIf { it.isNotBlank() } ?: "Not available", color = BanterText, fontSize = 14.sp)
                                }
                                HorizontalDivider(color = BanterBorder)
                                Column {
                                    Text("Recovery Phone Number", color = BanterMuted, fontSize = 12.sp)
                                    Text(initialProfile.phoneNumber?.takeIf { it.isNotBlank() } ?: "Not available", color = BanterText, fontSize = 14.sp)
                                }
                                Text("These details are private to your account.", color = BanterMuted, fontSize = 11.sp)
                            }
                        }
                    }

                    Text("Privacy", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                            PrivacyToggleRow("Public Profile", "Allow anyone to discover your profile", isPublic) { isPublic = it }
                            HorizontalDivider(color = BanterBorder)
                            PrivacyToggleRow("Show Favorites Tab", "Let followers see your liked posts", showFavorites) { showFavorites = it }
                            HorizontalDivider(color = BanterBorder)
                            PrivacyToggleRow("Show Email", "Display email on public profile", showEmail) { showEmail = it }
                            HorizontalDivider(color = BanterBorder)
                            PrivacyToggleRow("Show Phone", "Display phone number on profile", showPhone) { showPhone = it }
                        }
                    }

                    Text("Tools & Account", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column {
                            SettingsActionRow("Creator Dashboard", "Earnings, 90-day analytics & payouts", Icons.Filled.Analytics, onClick = onOpenDashboard)
                            HorizontalDivider(color = BanterBorder)
                            if (initialProfile.isAdmin) {
                                SettingsActionRow("Admin Center & Gemini Co-Admin", "Moderation, reports, AI review", Icons.Filled.AdminPanelSettings, onClick = onOpenAdmin)
                                HorizontalDivider(color = BanterBorder)
                            }
                            if (activeVerifiedBadge) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("You are already verified", color = Color(0xFF2EAD68), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    VerifiedCheckIcon(size = 18.dp)
                                }
                                HorizontalDivider(color = BanterBorder)
                            }
                            SettingsActionRow("Verification Badge", if (activeVerifiedBadge) "Your account already has an active verification badge" else "Choose permanent or monthly verification", Icons.Filled.Check, onClick = onOpenVerification)
                            HorizontalDivider(color = BanterBorder)
                            SettingsActionRow("Groups", "Discover groups and see your groups", Icons.Filled.Groups) {
                                context.startActivity(
                                    com.banterlore.app.chat.NativeChatActivity.createGroupsIntent(context)
                                )
                            }
                            HorizontalDivider(color = BanterBorder)
                            SettingsActionRow("Group Settings", "Group push, invitations & alerts", Icons.Filled.Groups) {
                                context.startActivity(
                                    com.banterlore.app.chat.NativeChatActivity.createGroupSettingsIntent(context)
                                )
                            }
                            HorizontalDivider(color = BanterBorder)
                            SettingsActionRow("Coin Transactions", "Purchase, gift & earning history", Icons.Filled.ReceiptLong) {
                                subPage = SettingsSubPage.TRANSACTIONS
                            }
                            HorizontalDivider(color = BanterBorder)
                            SettingsActionRow("Blocked Users", "Manage accounts you blocked", Icons.Filled.Block) {
                                subPage = SettingsSubPage.BLOCKED_USERS
                            }
                            HorizontalDivider(color = BanterBorder)
                            SettingsActionRow("Sign Out", "Sign out of your BanterLore session", Icons.AutoMirrored.Filled.Logout, tint = BanterRed) {
                                showSignOutConfirm = true
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun PrivacyToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(subtitle, color = BanterMuted, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color = BanterText,
    onClick: () -> Unit
) {
    Surface(onClick = onClick, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(36.dp).background(BanterSurfaceVariant, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = tint, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text(subtitle, color = BanterMuted, fontSize = 12.sp)
            }
        }
    }
}
