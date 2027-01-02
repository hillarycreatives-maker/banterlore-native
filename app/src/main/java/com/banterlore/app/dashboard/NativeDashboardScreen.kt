package com.banterlore.app.dashboard

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.banterlore.app.utils.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeDashboardScreen(
    repository: SupabaseDashboardRepository,
    onBack: () -> Unit,
    onOpenPost: (String) -> Unit,
    onOpenVerification: () -> Unit,
    initialTab: String = "account"
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var bundle by remember { mutableStateOf<DashboardBundle?>(null) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var showWithdrawalForm by remember { mutableStateOf(false) }
    var showWithdrawalLocked by remember { mutableStateOf(false) }
    var withdrawPhone by remember { mutableStateOf("") }
    var withdrawName by remember { mutableStateOf("") }
    var withdrawDob by remember { mutableStateOf("") }
    var withdrawAmount by remember { mutableStateOf("") }
    var withdrawalAttempted by remember { mutableStateOf(false) }
    var withdrawalSubmitting by remember { mutableStateOf(false) }
    var withdrawalIdempotencyKey by remember { mutableStateOf(java.util.UUID.randomUUID().toString()) }
    var submitting by remember { mutableStateOf(false) }

    var subPriceText by remember { mutableStateOf("0") }
    var subFreeAll by remember { mutableStateOf(false) }
    var showInviteLeaderboard by remember { mutableStateOf(false) }
    var showBadgeRead by remember { mutableStateOf(false) }
    var showInviteRead by remember { mutableStateOf(false) }
    var inviteLinkCopied by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(initialTab.takeIf { it in listOf("account", "content", "analytics", "monetization") } ?: "account") }
    var contentSubTab by remember { mutableStateOf("content") }
    var selectedMetric by remember { mutableStateOf("views") }
    var analyticsRange by remember { mutableStateOf("30D") }

    var reloading by remember { mutableStateOf(false) }

    // Creator supply prompt: gentle, dismissible for 7 days, no push.
    val supplyPrefs = remember(context) {
        context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
    }
    var supplyPromptDismissedAt by remember {
        mutableLongStateOf(supplyPrefs.getLong("creator_supply_prompt_dismissed_at", 0L))
    }

    fun reload(silent: Boolean = false) {
        if (reloading) return
        reloading = true
        scope.launch {
            // A silent refresh (returning to the dashboard) keeps the current
            // content on screen and only swaps in fresh state, so a badge
            // granted/removed/expired elsewhere is reflected without a
            // loading flicker or losing the user's place.
            if (!silent || bundle == null) loading = true
            if (!silent) errorMsg = null
            repository.loadDashboard().fold(
                onSuccess = {
                    bundle = it
                    subPriceText = it.subscriptionPriceKsh.toString()
                    subFreeAll = it.subscribersFreeAllContent
                    errorMsg = null
                },
                onFailure = {
                    if (bundle == null) errorMsg = it.message ?: "Unable to load Creator Dashboard"
                }
            )
            loading = false
            reloading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    // Refresh whenever the creator returns to the dashboard (e.g. back from
    // the verification screen after buying, or after an admin grants/removes
    // a badge while the app was in the background). The first ON_RESUME is
    // the initial load above, so it is skipped. Same lifecycle pattern as
    // the Admin Center screens.
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumedOnce by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (resumedOnce) reload(silent = true) else resumedOnce = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showBadgeRead) {
        DashboardReadDialog(
            title = "Verification Badge",
            paragraphs = BadgeInviteUiState.badgeReadInfo,
            onDismiss = { showBadgeRead = false }
        )
    }
    if (showInviteRead) {
        DashboardReadDialog(
            title = "Invite & Win",
            paragraphs = BadgeInviteUiState.inviteReadInfo(bundle?.inviteWin?.targetInvites ?: BadgeInviteUiState.FALLBACK_TARGET_INVITES),
            onDismiss = { showInviteRead = false }
        )
    }

    BackHandler(enabled = showInviteLeaderboard || showWithdrawalForm || showWithdrawalLocked) {
        when {
            showInviteLeaderboard -> showInviteLeaderboard = false
            showWithdrawalForm -> if (!withdrawalSubmitting) showWithdrawalForm = false
            else -> showWithdrawalLocked = false
        }
    }

    if (showInviteLeaderboard && bundle != null) {
        InviteLeaderboardPage(summary = bundle!!.inviteWin, onBack = { showInviteLeaderboard = false })
        return
    }

    if (showWithdrawalLocked && bundle != null) {
        val gate = withdrawalGate(bundle!!)
        WithdrawalLockedDialog(
            title = WithdrawalUiState.lockedTitle(gate, bundle!!.withdrawal?.countryName),
            message = WithdrawalUiState.lockedMessage(gate, bundle!!.withdrawal?.lockedMessage),
            minimumLabel = withdrawalMinimumLabel(bundle!!),
            onDismiss = { showWithdrawalLocked = false }
        )
    }

    if (showWithdrawalForm && bundle != null) {
        val b = bundle!!
        val currencyCode = withdrawalCurrencyCode(b)
        val currencySymbol = withdrawalCurrencySymbol(b)
        val minLocal = withdrawalMinLocal(b)
        val balanceLocal = withdrawalBalanceLocal(b)
        val errors = WithdrawalUiState.validateForm(
            phone = withdrawPhone,
            accountName = withdrawName,
            dateOfBirthInput = withdrawDob,
            amountLocal = withdrawAmount,
            minAmountLocal = minLocal,
            balanceLocal = balanceLocal,
            currencySymbol = currencySymbol,
            currencyCode = currencyCode
        )
        WithdrawalFormDialog(
            bundle = b,
            phone = withdrawPhone,
            onPhoneChange = { withdrawPhone = it },
            accountName = withdrawName,
            onAccountNameChange = { withdrawName = it },
            dateOfBirth = withdrawDob,
            onDateOfBirthChange = { withdrawDob = WithdrawalUiState.formatDobTyping(it) },
            amount = withdrawAmount,
            onAmountChange = { value ->
                withdrawAmount = value.filterIndexed { index, ch ->
                    ch.isDigit() || (ch == '.' && value.indexOf('.') == index)
                }
            },
            onUseSavedDetails = {
                b.withdrawal?.savedDetails?.let { saved ->
                    if (saved.phoneNumber.isNotBlank()) withdrawPhone = saved.phoneNumber
                    withdrawName = saved.accountName
                    if (saved.dateOfBirth.isNotBlank()) {
                        withdrawDob = WithdrawalUiState.dobForInput(saved.dateOfBirth)
                    }
                }
            },
            errors = if (withdrawalAttempted) errors else WithdrawalUiState.FormErrors(),
            submitting = withdrawalSubmitting,
            onDismiss = { if (!withdrawalSubmitting) showWithdrawalForm = false },
            onSubmit = {
                withdrawalAttempted = true
                if (errors.isValid) {
                    scope.launch {
                        withdrawalSubmitting = true
                        repository.submitWithdrawalRequest(
                            phoneNumber = withdrawPhone,
                            accountName = withdrawName,
                            dateOfBirthInput = withdrawDob,
                            amountLocal = withdrawAmount,
                            currencyCode = currencyCode,
                            idempotencyKey = withdrawalIdempotencyKey
                        ).fold(
                            onSuccess = { result ->
                                showWithdrawalForm = false
                                withdrawalAttempted = false
                                withdrawAmount = ""
                                withdrawalIdempotencyKey =
                                    java.util.UUID.randomUUID().toString()
                                snackbarHostState.showSnackbar(
                                    result.message
                                        ?: "Withdrawal request submitted. We will notify you when its status changes."
                                )
                                reload()
                            },
                            onFailure = {
                                snackbarHostState.showSnackbar(
                                    it.message ?: "Withdrawal request failed"
                                )
                            }
                        )
                        withdrawalSubmitting = false
                    }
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
                    IconButton(onClick = onBack, modifier = Modifier.testTag("dashboard_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                title = { Text("Creator Dashboard", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 18.sp) },
                actions = {
                    IconButton(onClick = { reload() }, modifier = Modifier.testTag("dashboard_refresh_button")) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh dashboard", tint = BanterText)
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
            errorMsg != null || bundle == null -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    ErrorRetryBlock(message = errorMsg ?: "Could not load dashboard", onRetry = { reload() })
                }
            }
            else -> {
                val b = bundle!!
                val estKsh = if (b.coinRateKsh > 0.0) String.format(Locale.US, "%.0f", b.walletCoins * b.coinRateKsh) else null

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        TabRow(selectedTabIndex = listOf("account", "content", "analytics", "monetization").indexOf(selectedTab).coerceAtLeast(0), containerColor = BanterBg, contentColor = BanterRed) {
                            listOf("account" to "Account", "content" to "Content", "analytics" to "Analytics", "monetization" to "Monetization").forEach { (key, label) ->
                                Tab(selected = selectedTab == key, onClick = { selectedTab = key }, text = { Text(label, maxLines = 1, fontSize = 10.sp) })
                            }
                        }
                    }
                    // Creator supply prompt: shown when the creator has not
                    // posted yet or their latest known post is over a week
                    // old. Dismissing hides it for 7 days.
                    val latestPostAtMs = b.topPosts.mapNotNull { post ->
                        runCatching { java.time.Instant.parse(post.createdAt).toEpochMilli() }.getOrNull()
                    }.maxOrNull()
                    val supplyPromptDue = b.publishedContentCount == 0L ||
                        (latestPostAtMs != null &&
                            System.currentTimeMillis() - latestPostAtMs > 7L * 24 * 60 * 60 * 1000)
                    val supplyPromptVisible = supplyPromptDue &&
                        System.currentTimeMillis() - supplyPromptDismissedAt > 7L * 24 * 60 * 60 * 1000
                    if (supplyPromptVisible) {
                        item {
                            Surface(
                                color = BanterSurface,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().testTag("creator_supply_prompt")
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (b.publishedContentCount == 0L) "Share your first post" else "Your audience is waiting",
                                            color = BanterText,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                supplyPromptDismissedAt = System.currentTimeMillis()
                                                supplyPrefs.edit()
                                                    .putLong("creator_supply_prompt_dismissed_at", supplyPromptDismissedAt)
                                                    .apply()
                                            },
                                            modifier = Modifier.size(48.dp).testTag("creator_supply_prompt_dismiss")
                                        ) {
                                            Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = BanterMuted)
                                        }
                                    }
                                    Text(
                                        if (b.publishedContentCount == 0L) {
                                            "New creators get a cold-start boost in For You, so your first post can reach people beyond your followers."
                                        } else {
                                            "It has been a while since your last post. A fresh post keeps you in your followers' Following feed and can pick up new viewers in For You."
                                        },
                                        color = BanterMuted,
                                        fontSize = 13.sp
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = { openWebRouteFallback(context, "/upload") },
                                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("creator_supply_prompt_create")
                                    ) {
                                        Text("Create a post", color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                    if (selectedTab == "monetization") {
                        item {
                            WithdrawalHeroCard(
                                bundle = b,
                                onWithdrawalClick = {
                                    if (withdrawalGate(b) == WithdrawalUiState.Gate.OPEN) {
                                        // Prefill the saved payout details so
                                        // a returning creator only checks the
                                        // amount; fields stay editable.
                                        b.withdrawal?.savedDetails?.let { saved ->
                                            // Saved details come back masked:
                                            // name prefills, full phone and
                                            // date of birth are re-entered.
                                            if (withdrawPhone.isBlank() &&
                                                saved.phoneNumber.isNotBlank()
                                            ) withdrawPhone = saved.phoneNumber
                                            if (withdrawName.isBlank()) withdrawName = saved.accountName
                                            if (withdrawDob.isBlank() &&
                                                saved.dateOfBirth.isNotBlank()
                                            ) {
                                                withdrawDob = WithdrawalUiState.dobForInput(saved.dateOfBirth)
                                            }
                                        }
                                        withdrawalAttempted = false
                                        showWithdrawalForm = true
                                    } else {
                                        showWithdrawalLocked = true
                                    }
                                }
                            )
                        }
                        item {
                            WithdrawalRequestsSection(bundle = b)
                        }
                        item {
                            val e = b.earnings
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Earnings summary", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    Text(e?.let { if (it.rateAvailable) String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.totalEarned) else "Currency rate review pending" } ?: "Earnings unavailable",
                                        color = BanterText, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                                    Text("Total accumulated earnings", color = BanterMuted, fontSize = 11.sp)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KpiCard("Locked", e?.let { if (it.rateAvailable) String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.lockedBalance) else "—" } ?: "—", Modifier.weight(1f))
                                        KpiCard("Withdrawable", e?.let { if (it.rateAvailable) String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.withdrawableBalance) else "—" } ?: "—", Modifier.weight(1f))
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KpiCard("Pending", e?.let { if (it.rateAvailable) String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.pendingWithdrawal) else "—" } ?: "—", Modifier.weight(1f))
                                        KpiCard("Paid out", e?.let { if (it.rateAvailable) String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.completedWithdrawals) else "—" } ?: "—", Modifier.weight(1f))
                                    }
                                    Text(if (e != null && !e.rateAvailable) "Display currency: ${e.currencyCode} · a verified exchange rate is required before amounts and payouts can be shown." else "Display currency: ${e?.currencyCode ?: "USD"} · amounts are converted from the immutable USD accounting ledger.",
                                        color = BanterMuted, fontSize = 10.sp)
                                }
                            }
                        }
                        item {
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Ways to earn", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    val e = b.earnings
                                    val activeColor = Color(0xFF2EAD68)
                                    val lockedColor = Color(0xFFE0A12B)
                                    val unavailableColor = BanterMuted
                                    MonetizationMethodRow("Post / Video Gifts", "ACTIVE", e?.let { String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.postVideoGifts) }, activeColor)
                                    MonetizationMethodRow("Livestream Gifts", "ACTIVE", e?.let { String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.livestreamGifts) }, activeColor)
                                    MonetizationMethodRow("Creator Subscriptions", "ACTIVE", e?.let { String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.creatorSubscriptions) }, activeColor)
                                    if (b.hasClaimedArtistProfile && e != null && e.artistProfileClaimed) {
                                        MonetizationMethodRow("Song Unlock Earnings", "ACTIVE", e.songUnlocks?.let { String.format(Locale.US, "%s %,.2f", e.currencySymbol, it) }, activeColor)
                                    }
                                    MonetizationMethodRow("Comics Earnings", "NOT AVAILABLE", null, unavailableColor)
                                    MonetizationMethodRow("Movie Share Earnings", "NOT AVAILABLE", null, unavailableColor)
                                    MonetizationMethodRow("Content Monetization", if (e?.monetizationUnlocked == true) "ACTIVE" else "LOCKED",
                                        e?.let { String.format(Locale.US, "%s %,.2f", it.currencySymbol, it.contentMonetization) },
                                        if (e?.monetizationUnlocked == true) activeColor else lockedColor)
                                    Text("Earnings continue accumulating while monetization is locked. Withdrawals remain unavailable until monetization unlocks.",
                                        color = BanterMuted, fontSize = 11.sp)
                                    if (b.monetizationPathway == "permanent_verification" && !b.monetizationEligibleNow) {
                                        Text(
                                            BadgeInviteUiState.permanentCountdownTitle(b.monetizationDaysRemaining, b.monetizationEligibleNow, b.monetizationCountdownComplete) +
                                                " — your permanent badge boosts you straight into monetization, no view/follower/subscriber thresholds needed.",
                                            color = lockedColor, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                        item {
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Content Monetization Eligibility", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    if (b.monetizationPathway == "permanent_verification" ||
                                        (b.badgeEntitlementType == "permanent" && b.isVerified)) {
                                        // Permanent badge: direct boost, counted down.
                                        Text(
                                            BadgeInviteUiState.permanentCountdownTitle(b.monetizationDaysRemaining, b.monetizationEligibleNow, b.monetizationCountdownComplete),
                                            color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                        GoalProgressBar(
                                            "Days with your permanent badge",
                                            (b.monetizationDaysElapsed ?: 0).toFloat(),
                                            b.monetizationWaitDays.toFloat())
                                        Text(
                                            BadgeInviteUiState.permanentCountdownMessage(
                                                b.monetizationDaysRemaining, b.monetizationWaitDays,
                                                b.monetizationEligibleAt, b.monetizationEligibleNow,
                                                b.monetizationCountdownComplete),
                                            color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp)
                                    } else {
                                        GoalProgressBar("Organic views (last 90 days)", b.organicViews90d.toFloat(), b.minOrganicViews.toFloat())
                                        GoalProgressBar("Lifetime followers", b.followersCount.toFloat(), b.minFollowers.toFloat())
                                        GoalProgressBar("Subscribers (last 90 days)", b.subscribers90d.toFloat(), b.minSubscribers.toFloat())
                                        if (b.isMonetizationEligible && b.monetizableViews != null) {
                                            Text("Monetizable views: ${formatCompactCount(b.monetizableViews ?: 0L)}", color = BanterRed, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                        } else {
                                            Text("Eligibility requires 100,000 organic views in 90 days, 5,000 lifetime followers, and 50 subscribers in 90 days. Boosted views do not count.", color = BanterMuted, fontSize = 12.sp)
                                        }
                                        Text(
                                            when (b.badgeEntitlementType) {
                                                "monthly" -> "Your monthly badge does not shortcut monetization — the milestones above still apply. A permanent badge boosts you in after 30 days instead."
                                                "legacy" -> "Your verification badge stays active, and the milestones above still apply for monetization. A permanent badge boosts you in after 30 days instead."
                                                else -> "Or boost straight in: a permanent verification badge makes you eligible for monetization after 30 days, with no view, follower or subscriber thresholds."
                                            },
                                            color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp)
                                    }
                                }
                            }
                        }
                    }
                    if (selectedTab == "monetization") {
                        item {
                            val monthlyPriceOptions = listOf(50, 100, 300, 600, 1200)
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Creator subscriptions", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    Text("Choose a fixed monthly price for people who subscribe to you.", color = BanterMuted, fontSize = 12.sp)
                                    Text(
                                        "Current price: KSh ${b.subscriptionPriceKsh} per month",
                                        color = BanterText,
                                        fontSize = 12.sp
                                    )
                                    if (b.subscriptionPriceKsh !in monthlyPriceOptions) {
                                        Text("Choose one of the fixed prices below to replace your current custom price.", color = BanterMuted, fontSize = 11.sp)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        monthlyPriceOptions.take(3).forEach { price ->
                                            FilterChip(
                                                selected = subPriceText.toIntOrNull() == price,
                                                onClick = { subPriceText = price.toString() },
                                                label = { Text("KSh $price", fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        monthlyPriceOptions.drop(3).forEach { price ->
                                            FilterChip(
                                                selected = subPriceText.toIntOrNull() == price,
                                                onClick = { subPriceText = price.toString() },
                                                label = { Text("KSh $price", fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Include all paid content", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                            Text("Subscribers can access your paid posts and music.", color = BanterMuted, fontSize = 11.sp)
                                        }
                                        Switch(checked = subFreeAll, onCheckedChange = { subFreeAll = it })
                                    }
                                    Button(
                                        enabled = !submitting && subPriceText.toIntOrNull()?.let { it in monthlyPriceOptions } == true,
                                        onClick = {
                                            val price = subPriceText.toIntOrNull() ?: 0
                                            scope.launch {
                                                submitting = true
                                                repository.updateSubscriptionPricing(price, subFreeAll).fold(
                                                    onSuccess = {
                                                        snackbarHostState.showSnackbar("Subscription settings saved")
                                                        reload()
                                                    },
                                                    onFailure = { snackbarHostState.showSnackbar(it.message ?: "Failed to save") }
                                                )
                                                submitting = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(if (submitting) "Saving…" else "Save subscription settings") }
                                }
                            }
                        }
                    }
                    if (selectedTab == "account") {
                    item {
                        Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Account overview", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                Text(b.accountDisplayName.ifBlank { "Banterlore creator" }, color = BanterMuted, fontSize = 12.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    KpiCard("Followers", formatCompactCount(b.followersCount), Modifier.weight(1f))
                                    KpiCard("Subscribers", formatCompactCount(b.subscribersCount), Modifier.weight(1f))
                                    KpiCard("Published", formatCompactCount(b.publishedContentCount), Modifier.weight(1f))
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    KpiCard("Total views", formatCompactCount(b.views90d), Modifier.weight(1f))
                                    Spacer(Modifier.weight(2f))
                                }
                            }
                        }
                    }
                    item {
                        // Verification Badge: red/white brand card. Long
                        // information lives behind Read; the card itself
                        // shows only the creator's current state and the
                        // one next action (Purchase / Manage / Upload a
                        // new ID / Under review with no second payment).
                        Surface(
                            color = BanterSurface,
                            shape = RoundedCornerShape(20.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BanterBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.size(44.dp).background(BanterRed, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) { VerifiedCheckIcon(size = 24.dp) }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Verification Badge", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                        Text(
                                            when {
                                                b.isVerified -> VerificationBadgeState.heldBadgeLabel(b.badgeEntitlementType)
                                                b.badgeReviewState == "under_review" -> "Application under review"
                                                b.badgeReviewState == "needs_new_id" -> "A new ID is needed"
                                                b.badgeReviewState == "rejected" -> "Application not approved"
                                                b.badgeReviewState == "identity_approved" -> "Identity approved"
                                                b.badgeReviewState == "awaiting_payment" -> "Complete your payment"
                                                else -> "Monthly or permanent"
                                            },
                                            color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { showBadgeRead = true },
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.heightIn(min = 40.dp).testTag("dashboard_badge_read")
                                    ) {
                                        Icon(Icons.Filled.MenuBook, contentDescription = null, tint = BanterRed, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Read", color = BanterRed, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                when {
                                    b.isVerified -> {
                                        // Approved: already-have message, no
                                        // purchase path offered again.
                                        Text(
                                            VerificationBadgeState.alreadyHaveMessage(b.badgeEntitlementType) +
                                                " Your creator profile has an active verification badge.",
                                            color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp
                                        )
                                        b.badgeExpiresAt?.takeIf { it.isNotBlank() }?.let {
                                            Text("Active until ${it.take(10)}", color = BanterMuted, fontSize = 12.sp)
                                        }
                                        if (b.monetizationPathway == "permanent_verification") {
                                            Text(
                                                BadgeInviteUiState.permanentCountdownTitle(b.monetizationDaysRemaining, b.monetizationEligibleNow, b.monetizationCountdownComplete) +
                                                    if (b.monetizationEligibleNow) "" else " — see Monetization for your countdown.",
                                                color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                        }
                                        Button(
                                            onClick = onOpenVerification,
                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_badge_manage")
                                        ) { Text("Manage Verification Badge", color = Color.White, fontWeight = FontWeight.SemiBold) }
                                    }
                                    b.badgeReviewState == "under_review" -> {
                                        Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("Under review", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                Text(
                                                    BadgeInviteUiState.badgeReviewMessage(b.badgeReviewState, b.badgeReviewPlan, b.badgeReviewNote),
                                                    color = BanterText, fontSize = 13.sp, lineHeight = 18.sp
                                                )
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = onOpenVerification,
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_badge_review_status")
                                        ) { Text("View application status", color = BanterRed, fontWeight = FontWeight.SemiBold) }
                                    }
                                    b.badgeReviewState == "needs_new_id" || b.badgeReviewState == "rejected" -> {
                                        Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(BadgeInviteUiState.badgeReviewTitle(b.badgeReviewState), color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                Text(
                                                    BadgeInviteUiState.badgeReviewMessage(b.badgeReviewState, b.badgeReviewPlan, b.badgeReviewNote),
                                                    color = BanterText, fontSize = 13.sp, lineHeight = 18.sp
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = onOpenVerification,
                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_badge_upload_new_id")
                                        ) {
                                            Text(
                                                if (b.badgeReviewState == "needs_new_id") "Upload a new ID" else "Apply again",
                                                color = Color.White, fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    b.badgeReviewState == "identity_approved" || b.badgeReviewState == "awaiting_payment" -> {
                                        Text(
                                            BadgeInviteUiState.badgeReviewMessage(b.badgeReviewState, b.badgeReviewPlan, b.badgeReviewNote),
                                            color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp
                                        )
                                        Button(
                                            onClick = onOpenVerification,
                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_badge_complete_payment")
                                        ) { Text("Complete payment", color = Color.White, fontWeight = FontWeight.SemiBold) }
                                    }
                                    else -> {
                                        Text(
                                            "Build trust with a verification badge on your creator profile. " +
                                                "Choose monthly or permanent, upload your details, and pay securely with Paystack.",
                                            color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp
                                        )
                                        Button(
                                            onClick = onOpenVerification,
                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_badge_purchase")
                                        ) { Text("Purchase Verification Badge", color = Color.White, fontWeight = FontWeight.SemiBold) }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        // Invite & Win: same red/white brand card. Rules
                        // live behind Read; the card shows counted-invite
                        // progress (minimum 5 to qualify), the monthly
                        // Top 5 referral rewards, the Top 5 leaderboard
                        // and a Top 100 button. Rewards credit the
                        // monetization balance (display only) — there is
                        // no Invite & Win withdrawal.
                        Surface(
                            color = BanterSurface,
                            shape = RoundedCornerShape(20.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BanterBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier.size(44.dp).background(BanterRed, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Filled.EmojiEvents, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Invite & Win", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                        Text(
                                            b.inviteWin?.totalRewardKsh?.let { "Monthly Top 5 referral rewards: ${BadgeInviteUiState.formatKes(it.toDouble())}" }
                                                ?: "Monthly Top 5 referral rewards",
                                            color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { showInviteRead = true },
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.heightIn(min = 40.dp).testTag("dashboard_invite_read")
                                    ) {
                                        Icon(Icons.Filled.MenuBook, contentDescription = null, tint = BanterRed, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Read", color = BanterRed, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                val invite = b.inviteWin
                                val referralUrl = "https://banterlore.app/join?ref=${b.accountUserId}"
                                when {
                                    invite == null -> {
                                        Text("Invite & Win details are temporarily unavailable. Try refreshing the dashboard.", color = BanterMuted, fontSize = 13.sp)
                                    }
                                    else -> {
                                        val campaignStatus = invite.campaignStatus.lowercase()
                                        val target = BadgeInviteUiState.inviteTarget(invite.targetInvites)
                                        val qualified = BadgeInviteUiState.inviteQualified(invite.referralCount, target)
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                BadgeInviteUiState.inviteProgressText(invite.referralCount, target),
                                                color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                                modifier = Modifier.weight(1f)
                                            )
                                            invite.rank?.let {
                                                Surface(color = BanterRed, shape = RoundedCornerShape(999.dp)) {
                                                    Text(
                                                        "Rank #$it", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                                    )
                                                }
                                            }
                                        }
                                        LinearProgressIndicator(
                                            progress = { BadgeInviteUiState.inviteProgressFraction(invite.referralCount, target) },
                                            color = BanterRed,
                                            trackColor = BanterSurfaceVariant,
                                            modifier = Modifier.fillMaxWidth().height(8.dp)
                                        )
                                        Text(
                                            when {
                                                qualified -> "You have qualified for this month's leaderboard. More counted invites can move you up the ranking."
                                                campaignStatus == "published" -> "Share your invite link — ${target - invite.referralCount} more counted invite${if (target - invite.referralCount == 1) "" else "s"} to reach the $target-invite minimum."
                                                campaignStatus == "paused" -> "This month's leaderboard is paused. Your counted invites are saved."
                                                campaignStatus == "completed" -> "This month has ended. Top 5 referral rewards are credited to monetization balances."
                                                else -> "This month's leaderboard has not started yet. Your invite link becomes active when it is published."
                                            },
                                            color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp
                                        )
                                        invite.campaignEndsAt?.takeIf { it.isNotBlank() }?.let {
                                            Text("Month ends ${it.take(10)}", color = BanterMuted, fontSize = 11.sp)
                                        }
                                        invite.myRewardKsh?.let { reward ->
                                            Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text("You earned ${BadgeInviteUiState.formatKes(reward.toDouble())} in referral rewards", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                    Text(
                                                        "Your referral reward is credited to your monetization balance" +
                                                            (invite.myRewardStatus?.let { " (status: ${it.replace('_', ' ')})" } ?: "") +
                                                            ". It is shown in Monetization — there is no separate Invite & Win withdrawal.",
                                                        color = BanterText, fontSize = 12.sp, lineHeight = 17.sp
                                                    )
                                                }
                                            }
                                        }
                                        val rewardRows = invite.rewards.ifEmpty {
                                            listOf(InviteReward(1, 18_000), InviteReward(2, 13_000), InviteReward(3, 9_000), InviteReward(4, 5_000), InviteReward(5, 5_000))
                                        }.sortedBy { it.rank }.take(5)
                                        Text("Monthly Top 5 referral rewards", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        rewardRows.forEach { reward ->
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Surface(color = LocalBanterPalette.current.primarySoft, shape = CircleShape) {
                                                    Text(
                                                        "#${reward.rank}", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 11.sp,
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                                    )
                                                }
                                                Spacer(Modifier.width(10.dp))
                                                Text("Rank ${reward.rank}", color = BanterMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                                Text(BadgeInviteUiState.formatKes(reward.amountKsh.toDouble()), color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            }
                                        }
                                        Text(
                                            "Referral rewards are credited to each Top 5 creator's monetization balance and shown there. There is no separate Invite & Win withdrawal.",
                                            color = BanterMuted, fontSize = 11.sp, lineHeight = 16.sp
                                        )
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Monthly Top 5 leaderboard", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                            invite.qualifiedCount?.let {
                                                Text("$it qualified", color = BanterMuted, fontSize = 11.sp)
                                            }
                                        }
                                        val top5Leaderboard = invite.top5Leaderboard.ifEmpty {
                                            invite.leaderboard.filter { it.rank <= 5 }
                                        }
                                        if (top5Leaderboard.isEmpty()) {
                                            Text(
                                                "No qualified creators yet. Creators with at least $target counted invites this month will appear here, ranked by counted invites.",
                                                color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp
                                            )
                                        } else {
                                            top5Leaderboard.forEach { entry ->
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                    Text("#${entry.rank}", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(40.dp))
                                                    Column(Modifier.weight(1f)) {
                                                        Text(
                                                            entry.displayName.ifBlank { entry.username.ifBlank { "Participant" } },
                                                            color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp,
                                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                                        )
                                                        if (entry.username.isNotBlank()) {
                                                            Text("@${entry.username.removePrefix("@")}", color = BanterMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        }
                                                    }
                                                    Text("${entry.referrals} invites", color = BanterMuted, fontSize = 11.sp)
                                                }
                                            }
                                        }
                                        if (invite.rewardRecipients.isNotEmpty()) {
                                            Text("Top 5 referral rewards credited", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            invite.rewardRecipients.take(5).forEach { recipient ->
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                    Text("#${recipient.rank}", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(40.dp))
                                                    Text(
                                                        recipient.displayName.ifBlank { recipient.username.ifBlank { "Creator" } },
                                                        color = BanterText, fontSize = 13.sp, modifier = Modifier.weight(1f),
                                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(BadgeInviteUiState.formatKes(recipient.amountKsh.toDouble()), color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                                }
                                            }
                                        }
                                        OutlinedButton(
                                            onClick = { showInviteLeaderboard = true },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dashboard_invite_top100")
                                        ) { Text("Top 100 leaderboard", color = BanterRed, fontWeight = FontWeight.SemiBold) }
                                        Surface(color = BanterSurfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                                            Text(
                                                referralUrl, color = BanterMuted, fontSize = 11.sp, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp)
                                            )
                                        }
                                        Button(
                                            enabled = campaignStatus == "published" && b.accountUserId.isNotBlank(),
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                clipboard.setPrimaryClip(ClipData.newPlainText("BanterLore invite link", referralUrl))
                                                inviteLinkCopied = true
                                                scope.launch {
                                                    snackbarHostState.showSnackbar("Invite link copied")
                                                    kotlinx.coroutines.delay(2000)
                                                    inviteLinkCopied = false
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("dashboard_invite_copy")
                                        ) {
                                            Icon(
                                                if (inviteLinkCopied) Icons.Filled.CheckCircle else Icons.Filled.ContentCopy,
                                                contentDescription = null, tint = Color.White,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                if (inviteLinkCopied) "Copied" else "Copy invite link",
                                                color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }


                        item {
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Account information", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                    Text(b.accountDisplayName.ifBlank { "Banterlore creator" }, color = BanterText, fontSize = 14.sp)
                                    if (b.accountUsername.isNotBlank()) Text("@${b.accountUsername}", color = BanterMuted, fontSize = 12.sp)
                                    if (b.accountCreatedAt.isNotBlank()) Text("Member since ${b.accountCreatedAt.take(10)}", color = BanterMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    if (selectedTab == "analytics") {
                    if (b.analyticsError != null) {
                        item {
                            Text("Some historical analytics could not be loaded: ${b.analyticsError}", color = BanterMuted, fontSize = 12.sp)
                        }
                    }
                    item {
                        val monthKey = java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(java.util.Date())
                        val monthPoints = b.dailyAnalytics.filter { it.day.startsWith(monthKey) }
                        val monthViews = monthPoints.sumOf { it.organicViews + it.boostedViews }
                        val monthOrganicViews = monthPoints.sumOf { it.organicViews }
                        val monthBoostedViews = monthPoints.sumOf { it.boostedViews }
                        val monthFollowers = monthPoints.sumOf { it.newFollowers }
                        val monthSubscribers = monthPoints.sumOf { it.newSubscribers }
                        val monthReactions = monthPoints.sumOf { it.reactions }
                        val monthComments = monthPoints.sumOf { it.comments }
                        val monthGifts = monthPoints.sumOf { it.gifts }
                        val monthEarnings = monthPoints.sumOf { it.earningsCoins }
                        val postRecords = b.topPosts.filter { it.postType != "song" }
                        val lifetimePostViews = postRecords.sumOf { it.viewsCount }
                        val lifetimeLikes = postRecords.sumOf { it.likesCount }
                        val lifetimeComments = postRecords.sumOf { it.commentsCount }
                        val lifetimeShares = postRecords.sumOf { it.sharesCount }
                        val engagementRate = if (lifetimePostViews > 0L) {
                            (lifetimeLikes + lifetimeComments + lifetimeShares) * 100.0 / lifetimePostViews
                        } else 0.0
                        Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Content performance", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                Text("Lifetime counters from your published posts", color = BanterMuted, fontSize = 11.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    KpiCard("Published", formatCompactCount(b.publishedContentCount), Modifier.weight(1f))
                                    KpiCard("Post views", formatCompactCount(lifetimePostViews), Modifier.weight(1f))
                                    KpiCard("Likes", formatCompactCount(lifetimeLikes), Modifier.weight(1f))
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    KpiCard("Comments", formatCompactCount(lifetimeComments), Modifier.weight(1f))
                                    KpiCard("Shares", formatCompactCount(lifetimeShares), Modifier.weight(1f))
                                    KpiCard("Engagement", String.format(Locale.US, "%.1f%%", engagementRate), Modifier.weight(1f))
                                }
                                Text("Engagement rate = post likes + comments + shares ÷ post views. Songs are excluded where post-level counters are unavailable.", color = BanterMuted, fontSize = 10.sp)
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("This month", color = BanterMuted, fontSize = 12.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KpiCard("Views", formatCompactCount(monthViews), Modifier.weight(1f), onClick = { selectedMetric = "views" })
                                KpiCard("Followers", formatCompactCount(monthFollowers), Modifier.weight(1f), onClick = { selectedMetric = "followers" })
                                KpiCard("Likes & reactions", formatCompactCount(monthReactions), Modifier.weight(1f), onClick = { selectedMetric = "reactions" })
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KpiCard("Comments", formatCompactCount(monthComments), Modifier.weight(1f), onClick = { selectedMetric = "comments" })
                                KpiCard("Gifts", formatCompactCount(monthGifts), Modifier.weight(1f), onClick = { selectedMetric = "gifts" })
                                KpiCard("Earnings", String.format(Locale.US, "%.1f", monthEarnings), Modifier.weight(1f), onClick = { selectedMetric = "earnings" })
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KpiCard("Subscribers", formatCompactCount(monthSubscribers), Modifier.weight(1f), onClick = { selectedMetric = "subscribers" })
                                KpiCard("Organic views", formatCompactCount(monthOrganicViews), Modifier.weight(1f), onClick = { selectedMetric = "organic" })
                                KpiCard("Boosted views", formatCompactCount(monthBoostedViews), Modifier.weight(1f), onClick = { selectedMetric = "boosted" })
                            }
                        }
                    }
                    item {
                        Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Creator Analytics", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                                Text("Explore daily reach and audience activity. Tap a statistic above to change the chart.", color = BanterMuted, fontSize = 12.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = analyticsRange == "30D", onClick = { analyticsRange = "30D" }, label = { Text("30 Days") })
                                    FilterChip(selected = analyticsRange == "1Y", onClick = { analyticsRange = "1Y" }, label = { Text("1 Year") })
                                }
                                DailyAnalyticsChart(if (analyticsRange == "1Y") b.dailyAnalytics.takeLast(365) else b.dailyAnalytics.takeLast(30), selectedMetric)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val netFollowers = b.dailyAnalytics.sumOf { it.newFollowers }
                                    val netSubscribers = b.dailyAnalytics.sumOf { it.newSubscribers }
                                    Column {
                                        Text("Organic views", color = BanterMuted, fontSize = 11.sp)
                                        Text(formatCompactCount(b.dailyAnalytics.sumOf { it.organicViews }), color = BanterText, fontWeight = FontWeight.Medium)
                                    }
                                    Column {
                                        Text("Boosted views", color = BanterMuted, fontSize = 11.sp)
                                        Text(formatCompactCount(b.dailyAnalytics.sumOf { it.boostedViews }), color = BanterText, fontWeight = FontWeight.Medium)
                                    }
                                    Column {
                                        Text("Followers / subs", color = BanterMuted, fontSize = 11.sp)
                                        Text("${formatCompactCount(netFollowers)} / ${formatCompactCount(netSubscribers)}", color = BanterText, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }

                    }
                    if (selectedTab == "content") {
                        item {
                            ScrollableTabRow(selectedTabIndex = if (contentSubTab == "content") 0 else 1, containerColor = BanterSurface, contentColor = BanterRed, edgePadding = 0.dp) {
                                Tab(selected = contentSubTab == "content", onClick = { contentSubTab = "content" }, text = { Text("Content") })
                                Tab(selected = contentSubTab == "boost", onClick = { contentSubTab = "boost" }, text = { Text("Boost") })
                            }
                        }
                        if (contentSubTab == "content") {
                    item {
                        Text("Your published content", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                    }
                    if (b.contentError != null) {
                        item {
                            Text("Your content could not be loaded: ${b.contentError}", color = BanterMuted, fontSize = 12.sp)
                        }
                    } else if (b.topPosts.isEmpty()) {
                        item {
                            Text("You have no published content to show yet.", color = BanterMuted, fontSize = 13.sp)
                        }
                    } else {
                        items(b.topPosts, key = { it.id }) { post ->
                            Surface(
                                onClick = { onOpenPost(post.id) },
                                color = BanterSurface,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = post.caption.ifBlank { "${post.postType} post" },
                                            color = BanterText,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(formatRelativeTime(post.createdAt), color = BanterMuted, fontSize = 12.sp)
                                    }
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = BanterRed, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("${formatCompactCount(post.viewsCount)} views", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                        } else {
                            if (b.boostsError != null) {
                                item {
                                    Text("Boost campaigns could not be loaded: ${b.boostsError}", color = BanterMuted, fontSize = 12.sp)
                                }
                            } else if (b.boostCampaigns.isEmpty()) {
                                item {
                                    Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("No boost campaigns yet", color = BanterText, fontWeight = FontWeight.Medium)
                                            Text("Campaigns you launch from your posts will appear here with their actual delivery and performance.", color = BanterMuted, fontSize = 12.sp)
                                        }
                                    }
                                }
                            } else {
                                item {
                                    val campaigns = b.boostCampaigns
                                    val spent = campaigns.sumOf { it.spentCoins }
                                    val gainedViews = campaigns.sumOf { it.viewsGained }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        KpiCard("Spent", formatCompactCount(spent), Modifier.weight(1f))
                                        KpiCard("Views gained", formatCompactCount(gainedViews), Modifier.weight(1f))
                                        KpiCard("Campaigns", campaigns.size.toString(), Modifier.weight(1f))
                                    }
                                }
                                items(b.boostCampaigns, key = { "boost-${it.id}" }) { campaign ->
                                    Surface(onClick = { if (campaign.postId.isNotBlank()) onOpenPost(campaign.postId) }, color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(campaign.postTitle, color = BanterText, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(listOf(campaign.goal, campaign.niche).filter { it.isNotBlank() }.joinToString(" • ").ifBlank { "Boost campaign" }, color = BanterMuted, fontSize = 11.sp)
                                                }
                                                Text(campaign.status.uppercase(), color = BanterRed, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("Spent: ${formatCompactCount(campaign.spentCoins)} coins", color = BanterMuted, fontSize = 11.sp)
                                                Text("Budget: ${formatCompactCount(campaign.budgetCoins)} coins", color = BanterMuted, fontSize = 11.sp)
                                            }
                                            LinearProgressIndicator(
                                                progress = { if (campaign.budgetCoins > 0) (campaign.spentCoins.toFloat() / campaign.budgetCoins).coerceIn(0f, 1f) else 0f },
                                                color = BanterRed, trackColor = BanterSurfaceVariant, modifier = Modifier.fillMaxWidth().height(6.dp)
                                            )
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("${formatCompactCount(campaign.viewsGained)} views", color = BanterText, fontSize = 12.sp)
                                                Text("+${formatCompactCount(campaign.followersGained)} followers", color = BanterText, fontSize = 12.sp)
                                                Text("${formatCompactCount(campaign.engagementGained)} engagement", color = BanterText, fontSize = 12.sp)
                                            }
                                            Text("Status dates: ${campaign.createdAt.take(10)}${campaign.completedAt.takeIf { it.isNotBlank() }?.let { " – ${it.take(10)}" } ?: ""}", color = BanterMuted, fontSize = 10.sp)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InviteLeaderboardPage(summary: InviteWinSummary?, onBack: () -> Unit) {
    val entries = summary?.leaderboard.orEmpty().take(100)
    val rewards = summary?.rewards?.ifEmpty {
        listOf(InviteReward(1, 18_000), InviteReward(2, 13_000), InviteReward(3, 9_000), InviteReward(4, 5_000), InviteReward(5, 5_000))
    }.orEmpty()
    Scaffold(
        containerColor = BanterBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BanterBg),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                title = { Text("Top 100 leaderboard", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 17.sp) }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Ranks 1–100", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("This is a monthly referral-rewards leaderboard. Creators qualify with at least ${BadgeInviteUiState.inviteTarget(summary?.targetInvites)} counted invites in the month and are ranked only by counted invites. If creators tie on counted invites, whoever reached that total first ranks higher, so exactly the Top 5 earn rewards. The Top 5 earn KSh 18,000, 13,000, 9,000, 5,000 and 5,000 by rank, credited to their monetization balance; there is no separate Invite & Win withdrawal.", color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp)
                        summary?.campaignEndsAt?.takeIf { it.isNotBlank() }?.let {
                            Text("Month ends: ${it.take(10)}", color = BanterMuted, fontSize = 11.sp)
                        }
                        rewards.sortedBy { it.rank }.forEach { reward ->
                            Text("#${reward.rank} referral reward: ${BadgeInviteUiState.formatKes(reward.amountKsh.toDouble())}", color = BanterText, fontSize = 12.sp)
                        }
                    }
                }
            }
            if (entries.isEmpty()) {
                item {
                    Text("No qualified creators are listed yet. Creators appear here once they reach at least ${BadgeInviteUiState.inviteTarget(summary?.targetInvites)} counted invites this month.", color = BanterMuted, fontSize = 13.sp)
                }
            } else {
                items(entries, key = { entry -> entry.userId.ifBlank { "invite-rank-${entry.rank}-${entry.username}" } }) { entry ->
                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("#${entry.rank}", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.width(48.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.displayName.ifBlank { entry.username.ifBlank { "Participant" } }, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (entry.username.isNotBlank()) Text("@${entry.username.removePrefix("@")}", color = BanterMuted, fontSize = 11.sp)
                            }
                            Text("${entry.referrals} invites", color = BanterMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyAnalyticsChart(points: List<CreatorDailyMetric>, metric: String = "organic") {
    if (points.isEmpty()) {
        Text("Analytics will appear as your views and audience activity are recorded.", color = BanterMuted, fontSize = 12.sp)
        return
    }
    val chartPoints = if (points.size > 60) points.chunked(12).map { group ->
        CreatorDailyMetric(
            day = group.last().day,
            organicViews = group.sumOf { it.organicViews },
            boostedViews = group.sumOf { it.boostedViews },
            newFollowers = group.sumOf { it.newFollowers },
            newSubscribers = group.sumOf { it.newSubscribers },
            reactions = group.sumOf { it.reactions },
            comments = group.sumOf { it.comments },
            gifts = group.sumOf { it.gifts },
            earningsCoins = group.sumOf { it.earningsCoins }
        )
    } else points
    fun metricValue(point: CreatorDailyMetric): Float = when (metric) {
        "views" -> (point.organicViews + point.boostedViews).toFloat()
        "boosted" -> point.boostedViews.toFloat()
        "followers" -> point.newFollowers.toFloat()
        "subscribers" -> point.newSubscribers.toFloat()
        "reactions" -> point.reactions.toFloat()
        "comments" -> point.comments.toFloat()
        "gifts" -> point.gifts.toFloat()
        "earnings" -> point.earningsCoins.toFloat()
        else -> point.organicViews.toFloat()
    }
    val maxValue = (chartPoints.maxOfOrNull {
        if (metric == "views") (it.organicViews + it.boostedViews).toFloat() else metricValue(it)
    } ?: 0f).coerceAtLeast(1f)
    val chartBorderColor = BanterBorder
    val chartMutedColor = BanterMuted
    Canvas(Modifier.fillMaxWidth().height(156.dp)) {
        val plotBottom = size.height - 8.dp.toPx()
        val plotHeight = plotBottom - 8.dp.toPx()
        val gridLines = 4
        for (i in 0..gridLines) {
            val y = 8.dp.toPx() + plotHeight * i / gridLines
            drawLine(chartBorderColor.copy(alpha = 0.65f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        if (metric == "views") {
            val gap = 3.dp.toPx()
            val barWidth = ((size.width - gap * (chartPoints.size - 1)) / chartPoints.size).coerceAtLeast(2.dp.toPx())
            chartPoints.forEachIndexed { index, point ->
                val x = index * (barWidth + gap)
                val organic = (point.organicViews.toFloat() / maxValue * plotHeight).coerceAtLeast(if (point.organicViews > 0) 2.dp.toPx() else 0f)
                val boosted = (point.boostedViews.toFloat() / maxValue * plotHeight).coerceAtLeast(if (point.boostedViews > 0) 2.dp.toPx() else 0f)
                if (organic > 0f) drawRoundRect(BanterRed, Offset(x, plotBottom - organic), Size(barWidth, organic), CornerRadius(4.dp.toPx()))
                if (boosted > 0f) drawRoundRect(chartMutedColor, Offset(x, plotBottom - organic - boosted), Size(barWidth, boosted), CornerRadius(4.dp.toPx()))
            }
        } else {
            val pointsOnChart = chartPoints.mapIndexed { index, point ->
                val x = if (chartPoints.size == 1) size.width / 2f else index * size.width / (chartPoints.size - 1)
                val y = plotBottom - (metricValue(point) / maxValue) * plotHeight
                Offset(x, y)
            }
            if (pointsOnChart.isNotEmpty()) {
                val linePath = androidx.compose.ui.graphics.Path().apply {
                    moveTo(pointsOnChart.first().x, pointsOnChart.first().y)
                    pointsOnChart.drop(1).forEach { lineTo(it.x, it.y) }
                }
                val areaPath = androidx.compose.ui.graphics.Path().apply {
                    addPath(linePath)
                    lineTo(pointsOnChart.last().x, plotBottom)
                    lineTo(pointsOnChart.first().x, plotBottom)
                    close()
                }
                drawPath(areaPath, androidx.compose.ui.graphics.Brush.verticalGradient(listOf(BanterRed.copy(alpha = 0.30f), BanterRed.copy(alpha = 0.01f)), 0f, plotBottom))
                drawPath(linePath, BanterRed, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx()))
                val radius = if (pointsOnChart.size <= 31) 2.5.dp.toPx() else 1.5.dp.toPx()
                pointsOnChart.forEach { drawCircle(BanterRed, radius, it) }
            }
        }
    }
    if (metric == "views") {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("● Organic", color = BanterRed, fontSize = 10.sp)
            Text("● Boosted", color = BanterMuted, fontSize = 10.sp)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(points.first().day.takeLast(5), color = BanterMuted, fontSize = 10.sp)
        Text(points.last().day.takeLast(5), color = BanterMuted, fontSize = 10.sp)
    }
}

@Composable
private fun KpiCard(title: String, value: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Surface(onClick = onClick ?: {}, enabled = onClick != null, color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(title, color = BanterMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(value, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 18.sp)
        }
    }
}

@Composable
private fun GoalProgressBar(label: String, current: Float, target: Float) {
    val progress = (current / target.coerceAtLeast(1f)).coerceIn(0f, 1f)
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = BanterText, fontSize = 13.sp)
            Text("${current.toInt()} / ${target.toInt()}", color = BanterMuted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { progress },
            color = if (progress >= 1f) Color(0xFF16A34A) else BanterRed,
            trackColor = BanterSurfaceVariant,
            modifier = Modifier.fillMaxWidth().height(7.dp)
        )
    }
}

@Composable
private fun MonetizationMethodRow(title: String, status: String, amount: String?, statusColor: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 12.sp)
            if (amount != null) Text(amount, color = BanterMuted, fontSize = 11.sp)
        }
        Text(status, color = statusColor, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
    }
}


/**
 * Long-form information behind a card's Read button, so the dashboard
 * cards themselves stay short: state + one next action.
 */
@Composable
private fun DashboardReadDialog(title: String, paragraphs: List<String>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BanterBg,
        shape = RoundedCornerShape(20.dp),
        title = { Text(title, color = BanterText, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                paragraphs.forEach { paragraph ->
                    Text(paragraph, color = BanterMuted, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                shape = RoundedCornerShape(12.dp)
            ) { Text("Done", color = Color.White, fontWeight = FontWeight.SemiBold) }
        }
    )
}

// ------------------------------------------------------------------
// Withdrawal (Monetization page)
//
// Balance + Withdrawal button first on the Monetization tab. Every
// country is locked by default: tapping Withdrawal while locked shows
// the locked message, never the form. When the admin unlocks the
// creator's country (and monetization criteria are finished), the
// form opens with saved payout details prefilled. Minimum is
// KSh 1,200, shown converted into the creator's currency by the
// server. Request status and history sit under the balance card, and
// status changes arrive as notifications (server-created).
// ------------------------------------------------------------------

private fun withdrawalCurrencyCode(b: DashboardBundle): String =
    b.withdrawal?.currencyCode?.takeIf { it.isNotBlank() }
        ?: b.earnings?.currencyCode?.takeIf { it.isNotBlank() }
        ?: "KES"

private fun withdrawalCurrencySymbol(b: DashboardBundle): String =
    b.withdrawal?.currencySymbol?.takeIf { it.isNotBlank() }
        ?: b.earnings?.currencySymbol?.takeIf { it.isNotBlank() }
        ?: "KSh"

private fun withdrawalMinKes(b: DashboardBundle): Double =
    b.withdrawal?.minAmountKes?.takeIf { it > 0.0 } ?: WithdrawalUiState.MIN_AMOUNT_KES

private fun withdrawalMinLocal(b: DashboardBundle): Double? {
    val status = b.withdrawal
    if (withdrawalCurrencyCode(b) == "KES") return withdrawalMinKes(b)
    return WithdrawalUiState.convertKes(
        amountKes = withdrawalMinKes(b),
        serverConverted = status?.minAmountLocal,
        kesPerUsd = status?.kesPerUsd,
        ratePerUsd = status?.ratePerUsd
    )
}

private fun withdrawalBalanceLocal(b: DashboardBundle): Double? =
    b.withdrawal?.balanceLocal
        ?: b.earnings?.takeIf { it.rateAvailable }?.withdrawableBalance

private fun withdrawalGate(b: DashboardBundle): WithdrawalUiState.Gate =
    WithdrawalUiState.gate(countryUnlocked = b.withdrawal?.countryUnlocked)

private fun withdrawalMinimumLabel(b: DashboardBundle): String =
    WithdrawalUiState.minimumLabel(
        minAmountKes = withdrawalMinKes(b),
        minAmountLocal = withdrawalMinLocal(b),
        currencySymbol = withdrawalCurrencySymbol(b),
        currencyCode = withdrawalCurrencyCode(b),
        minorUnits = b.withdrawal?.minorUnits ?: 2
    )

@Composable
private fun WithdrawalHeroCard(bundle: DashboardBundle, onWithdrawalClick: () -> Unit) {
    val gate = withdrawalGate(bundle)
    val unlocked = gate == WithdrawalUiState.Gate.OPEN
    val symbol = withdrawalCurrencySymbol(bundle)
    val code = withdrawalCurrencyCode(bundle)
    val balance = withdrawalBalanceLocal(bundle)
    val minLocal = withdrawalMinLocal(bundle)
    val country = bundle.withdrawal?.countryName?.takeIf { it.isNotBlank() }
        ?: bundle.withdrawal?.countryCode?.takeIf { it.isNotBlank() }
    val saved = bundle.withdrawal?.savedDetails

    Box(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.linearGradient(listOf(BanterRed, Color(0xFF9F1239))),
                RoundedCornerShape(24.dp)
            )
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).background(Color.White.copy(alpha = 0.18f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.AccountBalanceWallet,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Monetization balance",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        if (balance != null) {
                            WithdrawalUiState.formatMoney(
                                symbol, code, balance, bundle.withdrawal?.minorUnits ?: 2
                            )
                        } else {
                            "—"
                        },
                        color = Color.White,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (bundle.isVerified) VerifiedCheckIcon(size = 20.dp)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(color = Color.White.copy(alpha = 0.18f), shape = CircleShape) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (unlocked) Icons.Filled.LockOpen else Icons.Filled.Lock,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            when {
                                country != null && unlocked -> "$country · Withdrawals open"
                                country != null -> "$country · Locked"
                                unlocked -> "Withdrawals open"
                                else -> "Locked"
                            },
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Text(
                    withdrawalMinimumLabel(bundle),
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp
                )
            }

            if (balance != null && minLocal != null && minLocal > 0.0 && balance < minLocal) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    LinearProgressIndicator(
                        progress = { (balance / minLocal).toFloat().coerceIn(0f, 1f) },
                        color = Color.White,
                        trackColor = Color.White.copy(alpha = 0.30f),
                        modifier = Modifier.fillMaxWidth().height(7.dp)
                    )
                    Text(
                        WithdrawalUiState.formatMoney(symbol, code, minLocal - balance) +
                            " more to reach the minimum withdrawal.",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 11.sp
                    )
                }
            }

            Text(
                if (gate == WithdrawalUiState.Gate.OPEN) {
                    "Withdraw to your phone. Your saved details are kept for next time."
                } else {
                    WithdrawalUiState.lockedMessage(gate, bundle.withdrawal?.lockedMessage)
                },
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            if (saved != null && (saved.accountName.isNotBlank() ||
                    saved.phoneMasked.isNotBlank() || saved.phoneNumber.isNotBlank())
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Saved details: " + listOf(
                            saved.accountName,
                            saved.phoneMasked.ifBlank {
                                WithdrawalUiState.maskPhone(saved.phoneNumber)
                            }
                        ).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            val pendingDispatch = bundle.withdrawal?.pendingMonthlyDispatchLocal
            if (pendingDispatch != null && pendingDispatch > 0.0) {
                Text(
                    WithdrawalUiState.formatMoney(symbol, code, pendingDispatch) +
                        " of content monetization earnings is waiting for the " +
                        "monthly dispatch. Dispatched balance can be withdrawn " +
                        "any time once your country is unlocked.",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            if (bundle.withdrawals.any { WithdrawalUiState.isOpenStatus(it.status) }) {
                Text(
                    "You have a withdrawal request in progress — its status is " +
                        "shown below and we will notify you about every change.",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Button(
                onClick = onWithdrawalClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = BanterRed
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
                    .testTag("dashboard_withdraw_button")
            ) {
                Icon(
                    if (unlocked) Icons.Filled.AttachMoney else Icons.Filled.Lock,
                    contentDescription = null,
                    tint = BanterRed,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Withdrawal", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Notifications,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (unlocked) {
                        "We will notify you when your request status changes."
                    } else {
                        "We will notify you as soon as withdrawals unlock for your country."
                    },
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun WithdrawalLockedDialog(
    title: String,
    message: String,
    minimumLabel: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BanterBg,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Box(
                Modifier.size(52.dp).background(BanterRed, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }
        },
        title = {
            Text(title, color = BanterText, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message, color = BanterMuted, fontSize = 13.sp, lineHeight = 19.sp)
                Text(minimumLabel, color = BanterText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Notifications,
                        contentDescription = null,
                        tint = BanterRed,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "You will get a notification when withdrawals open for you.",
                        color = BanterMuted,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("Got it", color = Color.White, fontWeight = FontWeight.SemiBold) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WithdrawalFormDialog(
    bundle: DashboardBundle,
    phone: String,
    onPhoneChange: (String) -> Unit,
    accountName: String,
    onAccountNameChange: (String) -> Unit,
    dateOfBirth: String,
    onDateOfBirthChange: (String) -> Unit,
    amount: String,
    onAmountChange: (String) -> Unit,
    onUseSavedDetails: () -> Unit,
    errors: WithdrawalUiState.FormErrors,
    submitting: Boolean,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit
) {
    val symbol = withdrawalCurrencySymbol(bundle)
    val code = withdrawalCurrencyCode(bundle)
    val balance = withdrawalBalanceLocal(bundle)
    val minLocal = withdrawalMinLocal(bundle)
    val saved = bundle.withdrawal?.savedDetails

    Dialog(onDismissRequest = onDismiss) {
        Surface(color = BanterBg, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .heightIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(42.dp).background(BanterRed, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.AccountBalanceWallet,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Withdrawal",
                            color = BanterText,
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp
                        )
                        Text(
                            "Balance: " + (balance?.let {
                                WithdrawalUiState.formatMoney(symbol, code, it)
                            } ?: "—") + " · " + withdrawalMinimumLabel(bundle),
                            color = BanterMuted,
                            fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = onDismiss, enabled = !submitting) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = BanterMuted)
                    }
                }

                if (saved != null &&
                    (saved.accountName.isNotBlank() || saved.phoneMasked.isNotBlank() ||
                        saved.phoneNumber.isNotBlank())
                ) {
                    Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = BanterRed,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Saved details",
                                    color = BanterText,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = onUseSavedDetails, enabled = !submitting) {
                                    Text("Use saved details", color = BanterRed, fontSize = 12.sp)
                                }
                            }
                            if (saved.accountName.isNotBlank()) {
                                Text(saved.accountName, color = BanterText, fontSize = 13.sp)
                            }
                            Text(
                                saved.phoneMasked.ifBlank {
                                    WithdrawalUiState.maskPhone(saved.phoneNumber)
                                } + if (saved.dateOfBirthSet) {
                                    " · Date of birth saved"
                                } else {
                                    ""
                                },
                                color = BanterMuted,
                                fontSize = 12.sp
                            )
                            Text(
                                "For your safety the full phone number and date " +
                                    "of birth are never shown again — re-enter " +
                                    "them below to confirm this withdrawal. " +
                                    "Submitting saves them for next time.",
                                color = BanterMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = phone,
                    onValueChange = onPhoneChange,
                    label = { Text("Phone number") },
                    placeholder = { Text("+254…") },
                    singleLine = true,
                    isError = errors.phone != null,
                    supportingText = errors.phone?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth().testTag("withdrawal_phone")
                )
                OutlinedTextField(
                    value = accountName,
                    onValueChange = onAccountNameChange,
                    label = { Text("Name on phone") },
                    placeholder = { Text("Full name registered on the number") },
                    singleLine = true,
                    isError = errors.accountName != null,
                    supportingText = errors.accountName?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("withdrawal_name_on_phone")
                )
                OutlinedTextField(
                    value = dateOfBirth,
                    onValueChange = onDateOfBirthChange,
                    label = { Text("Date of birth") },
                    placeholder = { Text("DD/MM/YYYY") },
                    singleLine = true,
                    isError = errors.dateOfBirth != null,
                    supportingText = {
                        Text(errors.dateOfBirth ?: "Used to confirm the payout is yours.")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("withdrawal_date_of_birth")
                )
                OutlinedTextField(
                    value = amount,
                    onValueChange = onAmountChange,
                    label = { Text("Amount to withdraw ($code)") },
                    prefix = { Text("$symbol ") },
                    singleLine = true,
                    isError = errors.amount != null,
                    supportingText = {
                        Text(
                            errors.amount ?: (
                                withdrawalMinimumLabel(bundle) +
                                    (balance?.let {
                                        " · Balance " +
                                            WithdrawalUiState.formatMoney(symbol, code, it)
                                    } ?: "")
                                )
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("withdrawal_amount")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (minLocal != null) {
                        FilterChip(
                            selected = false,
                            onClick = {
                                onAmountChange(String.format(Locale.US, "%.2f", minLocal))
                            },
                            label = { Text("Minimum", fontSize = 11.sp) },
                            modifier = Modifier.heightIn(min = 40.dp)
                        )
                    }
                    if (balance != null && balance > 0.0) {
                        FilterChip(
                            selected = false,
                            onClick = {
                                onAmountChange(String.format(Locale.US, "%.2f", balance / 2.0))
                            },
                            label = { Text("Half balance", fontSize = 11.sp) },
                            modifier = Modifier.heightIn(min = 40.dp)
                        )
                        FilterChip(
                            selected = false,
                            onClick = {
                                onAmountChange(String.format(Locale.US, "%.2f", balance))
                            },
                            label = { Text("Full balance", fontSize = 11.sp) },
                            modifier = Modifier.heightIn(min = 40.dp)
                        )
                    }
                }

                Button(
                    onClick = onSubmit,
                    enabled = !submitting,
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                        .testTag("withdrawal_submit")
                ) {
                    if (submitting) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(19.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (submitting) "Submitting…" else "Submit withdrawal request",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
                Text(
                    "After you submit, your request appears under Withdrawal requests " +
                        "and we notify you when it is approved, rejected or paid.",
                    color = BanterMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                TextButton(
                    onClick = onDismiss,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                ) { Text("Cancel", color = BanterMuted) }
            }
        }
    }
}

@Composable
private fun WithdrawalStatusPill(status: String) {
    val label = WithdrawalUiState.statusLabel(status)
    val color = when (label) {
        "Paid" -> Color(0xFF16A34A)
        "Rejected", "Cancelled" -> BanterRed
        "Approved", "Processing" -> Color(0xFF2563EB)
        else -> Color(0xFFB45309)
    }
    Surface(color = color.copy(alpha = 0.12f), shape = CircleShape) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                when (label) {
                    "Paid", "Approved" -> Icons.Filled.CheckCircle
                    "Rejected", "Cancelled" -> Icons.Filled.Close
                    else -> Icons.Filled.Schedule
                },
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun WithdrawalRequestsSection(bundle: DashboardBundle) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Withdrawal requests",
                color = BanterText,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f)
            )
            if (bundle.withdrawals.isNotEmpty()) {
                Text(
                    bundle.withdrawals.size.toString(),
                    color = BanterMuted,
                    fontSize = 12.sp
                )
            }
        }
        when {
            bundle.withdrawals.isEmpty() && bundle.withdrawalsError != null -> Text(
                "Withdrawal requests could not be loaded. Your balance is safe; " +
                    "refresh to try again.",
                color = BanterMuted,
                fontSize = 12.sp
            )
            bundle.withdrawals.isEmpty() -> Surface(
                color = BanterSurface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "No withdrawal requests yet. When you submit one, its status " +
                        "will show here and we will notify you about every change.",
                    color = BanterMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }
            else -> bundle.withdrawals.take(10).forEachIndexed { index, request ->
                Surface(
                    color = BanterSurface,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                        .border(
                            if (index == 0 && WithdrawalUiState.isOpenStatus(request.status)) {
                                1.dp
                            } else {
                                0.dp
                            },
                            if (index == 0 && WithdrawalUiState.isOpenStatus(request.status)) {
                                BanterRed.copy(alpha = 0.45f)
                            } else {
                                Color.Transparent
                            },
                            RoundedCornerShape(16.dp)
                        )
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    WithdrawalUiState.formatMoney(
                                        request.currencySymbol.ifBlank {
                                            withdrawalCurrencySymbol(bundle)
                                        },
                                        request.currencyCode,
                                        request.amountLocal
                                    ) + (request.amountKes?.let {
                                        " · " + WithdrawalUiState.formatKes(it)
                                    } ?: ""),
                                    color = BanterText,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                )
                                Text(
                                    listOfNotNull(
                                        request.accountName?.takeIf { it.isNotBlank() },
                                        request.phoneMasked?.takeIf { it.isNotBlank() },
                                        formatRelativeTime(request.createdAt)
                                            .takeIf { it.isNotBlank() }
                                    ).joinToString(" · "),
                                    color = BanterMuted,
                                    fontSize = 11.sp
                                )
                            }
                            WithdrawalStatusPill(request.status)
                        }
                        if (index == 0) {
                            Text(
                                WithdrawalUiState.statusMessage(
                                    request.status, request.adminNote
                                ),
                                color = BanterMuted,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        } else if (!request.adminNote.isNullOrBlank()) {
                            Text(
                                "Note: ${request.adminNote}",
                                color = BanterMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }
    }
}
