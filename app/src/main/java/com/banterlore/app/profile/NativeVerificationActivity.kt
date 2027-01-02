package com.banterlore.app.profile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.banterlore.app.PaystackCheckout
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class NativeVerificationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val api = NativeSupabaseApi(this)
        setContent {
            BanterLoreTheme {
                VerificationPurchaseScreen(api = api, onBack = { finish() })
            }
        }
    }

    companion object {
        fun createIntent(context: Context): Intent = Intent(context, NativeVerificationActivity::class.java)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VerificationPurchaseScreen(api: NativeSupabaseApi, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Prices are server config only (badge_get_public_plan_settings).
    // Null until the server answers: no hardcoded price is ever shown or
    // charged from the client, and Purchase stays disabled without one.
    var permanentPrice by remember { mutableStateOf<Double?>(null) }
    var permanentEnabled by remember { mutableStateOf(false) }
    var permanentRemaining by remember { mutableStateOf(0) }
    var monthlyPrice by remember { mutableStateOf<Double?>(null) }
    var monthlyEnabled by remember { mutableStateOf(false) }
    var pricingLoaded by remember { mutableStateOf(false) }
    // Display currency from get_currency_display_config; charging is
    // always KES through Paystack. Null/missing rate -> KSh display.
    var displayCurrency by remember { mutableStateOf<BadgeInviteUiState.DisplayCurrency?>(null) }
    var showBadgeRead by remember { mutableStateOf(false) }
    var applicationStatus by remember { mutableStateOf("") }
    var reviewNote by remember { mutableStateOf("") }
    var routedReviewState by remember { mutableStateOf(false) }
    var isVerified by remember { mutableStateOf(false) }
    var badgeEntitlementType by remember { mutableStateOf("") }
    var badgeExpiresAt by remember { mutableStateOf("") }
    var hasPermanentBadge by remember { mutableStateOf(false) }
    var monthlyRenewalAvailable by remember { mutableStateOf(false) }
    var monthlyBlocksPermanent by remember { mutableStateOf(false) }
    var monthlyAutoRenew by remember { mutableStateOf(false) }
    var monthlyPeriodEnd by remember { mutableStateOf("") }
    var hasPaidOrder by remember { mutableStateOf(false) }
    // Details uploaded, payment still due (awaiting_payment).
    var identityPending by remember { mutableStateOf(false) }
    // Paid and with an administrator (under_review).
    var identityUnderReview by remember { mutableStateOf(false) }
    var identityApproved by remember { mutableStateOf(false) }
    var selectedPlan by remember { mutableStateOf("permanent") }
    var screen by remember { mutableStateOf("plans") }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    // Plan whose handle/ID warning the creator has seen and confirmed;
    // a mismatch warns before purchase instead of silently proceeding.
    var handleWarningConfirmedPlan by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var legalName by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var dateOfBirth by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var documentType by remember { mutableStateOf("national_id") }
    var documentUri by remember { mutableStateOf<Uri?>(null) }
    var documentName by remember { mutableStateOf("") }
    var lastOrderReference by remember { mutableStateOf("") }
    var onboardingStatus by remember { mutableStateOf("") }
    var onboardingEndsAt by remember { mutableStateOf("") }
    var onboardingOriginal by remember { mutableStateOf(false) }
    var onboardingWatermarkFree by remember { mutableStateOf(false) }
    var onboardingAiGenerated by remember { mutableStateOf(false) }
    var onboardingAiDetails by remember { mutableStateOf("") }
    var onboardingWorking by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            documentUri = uri
            documentName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected identity document"
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    var refreshing by remember { mutableStateOf(false) }

    fun refresh(silent: Boolean = false) {
        if (refreshing) return
        refreshing = true
        scope.launch {
            if (!silent) loading = true
            val uid = api.currentUserId()
            val pricing = api.rpc("badge_get_public_plan_settings", JSONObject())
            if (pricing.ok) {
                val row = runCatching { JSONObject(pricing.body) }.getOrNull()
                if (row != null) {
                    permanentPrice = row.takeIf { it.has("permanent_price_kes") && !it.isNull("permanent_price_kes") }
                        ?.optDouble("permanent_price_kes")?.takeIf { it.isFinite() && it > 0.0 }
                    permanentEnabled = row.optBoolean("permanent_enabled", false)
                    permanentRemaining = row.optInt("permanent_remaining", 0)
                    monthlyPrice = row.takeIf { it.has("monthly_price_kes") && !it.isNull("monthly_price_kes") }
                        ?.optDouble("monthly_price_kes")?.takeIf { it.isFinite() && it > 0.0 }
                    monthlyEnabled = row.optBoolean("monthly_enabled", false)
                    pricingLoaded = permanentPrice != null || monthlyPrice != null
                }
            }
            if (!uid.isNullOrBlank()) {
                // Held-badge truth, shared with the dashboard: an active,
                // unexpired row counts whatever its entitlement — the legacy
                // holders and admin-granted badges (entitlement 'legacy', no
                // expiry) included, not just purchased monthly/permanent.
                // Removed (status 'revoked') or expired badges stop counting,
                // so the purchase tiers return. The fallback query without
                // `status` keeps older backends working.
                // Same identity aliases as the dashboard (profiles.id vs auth id).
                val ownerFilter = "in.(${(api.getMyAllIds() + uid).filter { it.isNotBlank() }.distinct().joinToString(",")})"
                val badgeWithStatus = api.get("verification_badges?select=id,entitlement_type,status,expires_at&user_id=$ownerFilter&limit=10")
                val badge = if (badgeWithStatus.ok) badgeWithStatus
                    else api.get("verification_badges?select=id,entitlement_type,expires_at&user_id=$ownerFilter&limit=10")
                val badgeRows = if (badge.ok) runCatching { JSONArray(badge.body) }.getOrNull() else null
                val nowMs = System.currentTimeMillis()
                val badgeRow = badgeRows?.let { rows ->
                    (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.firstOrNull { row ->
                        VerificationBadgeState.isActive(
                            status = row.optString("status").takeIf { it.isNotBlank() && it != "null" },
                            expiresAtMs = VerificationBadgeState.parseExpiresAtMs(row.optString("expires_at")),
                            nowMs = nowMs
                        )
                    }
                }
                // Prefer the canonical own-badge status RPC when deployed;
                // the table read above remains the fallback.
                val badgeStatusRow = api.rpc("get_my_verification_badge_status", JSONObject()).let { response ->
                    if (!response.ok) null else runCatching {
                        val parsed = if (response.body.trim().startsWith("[")) {
                            JSONArray(response.body).optJSONObject(0)
                        } else JSONObject(response.body)
                        parsed?.takeIf { it.has("active") }
                    }.getOrNull()
                }
                val badgeType = badgeStatusRow?.optString("entitlement_type")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: badgeStatusRow?.optString("tier")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: badgeRow?.optString("entitlement_type").orEmpty()
                val badgeCurrentlyActive = badgeStatusRow?.optBoolean("active", false) ?: (badgeRow != null)
                isVerified = badgeCurrentlyActive
                badgeEntitlementType = badgeType
                badgeExpiresAt = badgeStatusRow?.optString("expires_at")?.takeUnless { it == "null" }
                    ?: badgeRow?.optString("expires_at").orEmpty().takeUnless { it == "null" }.orEmpty()
                hasPermanentBadge = badgeCurrentlyActive && badgeType == "permanent"
                val subscription = api.get("badge_subscriptions?select=status,renewal_channel,current_period_end,cancel_at_period_end&user_id=eq.$uid&order=created_at.desc&limit=1")
                val subscriptionRow = if (subscription.ok) runCatching { JSONArray(subscription.body).optJSONObject(0) }.getOrNull() else null
                val subscriptionStatus = subscriptionRow?.optString("status").orEmpty()
                val renewalChannel = subscriptionRow?.optString("renewal_channel").orEmpty()
                val endText = subscriptionRow?.optString("current_period_end").orEmpty()
                val endMs = runCatching { java.time.Instant.parse(endText).toEpochMilli() }.getOrNull()
                monthlyPeriodEnd = endText
                monthlyAutoRenew = renewalChannel == "card" &&
                    subscriptionStatus in listOf("active", "past_due") &&
                    !(subscriptionRow?.optBoolean("cancel_at_period_end", false) ?: false)
                monthlyBlocksPermanent = (badgeType == "monthly" && badgeCurrentlyActive) ||
                    subscriptionStatus in listOf("pending", "past_due") ||
                    (subscriptionStatus in listOf("active", "cancelled") && endMs != null && endMs > System.currentTimeMillis())
                val inFinalFiveDays = endMs != null && endMs > System.currentTimeMillis() && endMs <= System.currentTimeMillis() + 5L * 24L * 60L * 60L * 1000L
                monthlyRenewalAvailable = badgeType == "monthly" && badgeCurrentlyActive && inFinalFiveDays &&
                    (renewalChannel == "mpesa_manual" ||
                     subscriptionRow?.optBoolean("cancel_at_period_end", false) == true ||
                     subscriptionStatus == "cancelled")
                val applicationsWithNote = api.get("badge_identity_applications?select=id,status,requested_plan,submitted_at,reviewer_notes&user_id=eq.$uid&order=submitted_at.desc&limit=1")
                val applications = if (applicationsWithNote.ok) applicationsWithNote
                    else api.get("badge_identity_applications?select=id,status,requested_plan,submitted_at&user_id=eq.$uid&order=submitted_at.desc&limit=1")
                val applicationRow = if (applications.ok) runCatching { JSONArray(applications.body).optJSONObject(0) }.getOrNull() else null
                applicationStatus = applicationRow?.optString("status").orEmpty().takeUnless { it == "null" }.orEmpty()
                reviewNote = applicationRow?.optString("reviewer_notes").orEmpty().takeUnless { it == "null" }.orEmpty()
                identityPending = applicationStatus in listOf("awaiting_payment", "pending", "submitted", "in_review")
                identityUnderReview = applicationStatus == "under_review"
                identityApproved = applicationStatus == "approved"
                applicationRow?.optString("requested_plan")?.takeIf { it in listOf("permanent", "monthly") }?.let { selectedPlan = it }
                val orders = api.get("badge_purchase_orders?select=id,status&user_id=eq.$uid&status=eq.paid_pending_identity&limit=1")
                hasPaidOrder = orders.ok && runCatching { JSONArray(orders.body).length() > 0 }.getOrDefault(false)
                // Route once on entry: paid/awaiting-payment/approved ->
                // payment step (Under review only once paid, never a
                // second payment); needs-new-ID/rejected -> straight to
                // Upload your details so the dashboard action lands on
                // the fix, with the reason shown there.
                val reviewState = BadgeInviteUiState.badgeReviewState(badgeCurrentlyActive, applicationStatus, hasPaidOrder)
                if (!routedReviewState && !badgeCurrentlyActive) {
                    when (reviewState) {
                        "under_review", "identity_approved", "awaiting_payment" -> screen = "payment"
                        "needs_new_id", "rejected" -> screen = "identity"
                    }
                    routedReviewState = true
                } else if (identityPending || identityApproved || hasPaidOrder) {
                    if (screen == "plans") screen = "payment"
                }
                val profile = api.rpc("get_own_private_profile", JSONObject())
                if (profile.ok) {
                    val profileRow = runCatching { JSONObject(profile.body) }.getOrNull()
                    val username = profileRow?.optString("username").orEmpty().takeUnless { it == "null" }.orEmpty()
                    val savedDob = profileRow?.optString("date_of_birth").orEmpty()
                    val savedLegalName = profileRow?.optString("verified_legal_name").orEmpty().takeIf { it.isNotBlank() && it != "null" }
                        ?: profileRow?.optString("display_name").orEmpty().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    legalName = savedLegalName
                    displayName = profileRow?.optString("display_name").orEmpty()
                        .takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                    handle = username
                    dateOfBirth = savedDob.takeUnless { it == "null" }.orEmpty()
                    // Display currency for prices (charge stays KES).
                    // Country comes from the profile/settings when the
                    // server sends it; a missing rate fails closed to KSh.
                    val countryCode = profileRow?.optString("country_code").orEmpty()
                        .takeIf { it.isNotBlank() && it != "null" }
                        ?: profileRow?.optString("country").orEmpty().takeIf { it.length == 2 }
                    val currencyConfig = api.rpc(
                        "get_currency_display_config",
                        JSONObject().apply { if (countryCode != null) put("p_country_code", countryCode) }
                    )
                    if (currencyConfig.ok) {
                        val config = runCatching { JSONObject(currencyConfig.body) }.getOrNull()
                        val code = config?.optString("currency_code").orEmpty().uppercase()
                        val currencies = config?.optJSONArray("currencies")
                        val entry = (0 until (currencies?.length() ?: 0))
                            .mapNotNull { currencies?.optJSONObject(it) }
                            .firstOrNull { it.optString("code").uppercase() == code }
                        if (config != null && code.isNotBlank()) {
                            displayCurrency = BadgeInviteUiState.DisplayCurrency(
                                code = code,
                                symbol = entry?.optString("symbol").orEmpty().ifBlank { code },
                                minorUnits = entry?.optInt("minor_units", 2) ?: 2,
                                ratePerUsd = entry?.takeIf { it.has("rate_per_usd") && !it.isNull("rate_per_usd") }
                                    ?.optDouble("rate_per_usd")?.takeIf { it.isFinite() && it > 0.0 },
                                kesPerUsd = config.takeIf { it.has("kes_per_usd") && !it.isNull("kes_per_usd") }
                                    ?.optDouble("kes_per_usd")?.takeIf { it.isFinite() && it > 0.0 }
                            )
                        }
                    }
                }
                val onboarding = api.get("creator_onboarding_reviews?select=id,status,starts_at,ends_at,original_content_declared,watermark_free_declared,ai_generated_content_declared,ai_content_details&user_id=eq.$uid&order=created_at.desc&limit=1")
                val onboardingRow = if (onboarding.ok) runCatching { JSONArray(onboarding.body).optJSONObject(0) }.getOrNull() else null
                if (onboardingRow != null) {
                    onboardingStatus = onboardingRow.optString("status")
                    onboardingEndsAt = onboardingRow.optString("ends_at")
                    onboardingOriginal = onboardingRow.optBoolean("original_content_declared")
                    onboardingWatermarkFree = onboardingRow.optBoolean("watermark_free_declared")
                    onboardingAiGenerated = onboardingRow.optBoolean("ai_generated_content_declared")
                    onboardingAiDetails = onboardingRow.optString("ai_content_details")
                }

            }
            loading = false
            refreshing = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    // Re-check held-badge state when returning to this screen (e.g. after
    // paying in the external browser, or an admin grants/removes a badge
    // while the app was backgrounded), so holders stop seeing purchase
    // tiers and removed/expired holders see them again. Form screens are
    // left alone so an in-progress identity submission is never reset.
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentScreen by rememberUpdatedState(screen)
    var resumedOnce by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!resumedOnce) resumedOnce = true
                else if (currentScreen == "plans" || currentScreen == "payment") refresh(silent = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    suspend fun beginCheckout(plan: String, channel: String) {
        if (isVerified && !monthlyRenewalAvailable) {
            // Already holding a badge (legacy, admin-granted or purchased):
            // never start a second purchase. Monthly renewal inside its
            // renewal window is the one exception.
            message = VerificationBadgeState.alreadyHaveMessage(badgeEntitlementType)
            return
        }
        if (hasPaidOrder) {
            message = "Under review: your payment is already awaiting administrator review. Do not pay again."
            return
        }
        if (!(identityPending || identityApproved) || plan != selectedPlan) {
            message = "Submit your identity details and documents for the selected plan before payment."
            return
        }
        if (channel == "mpesa_manual" && phone.isBlank()) {
            message = "Enter the M-Pesa phone number first."
            return
        }
        if (dateOfBirth.isBlank()) {
            message = "Enter your date of birth first. Verification purchases are restricted to people aged 18 or older."
            return
        }
        working = true
        message = ""
        try {
            val dobResult = api.rpc("badge_update_own_date_of_birth", JSONObject().put("p_date_of_birth", dateOfBirth.trim()))
            if (!dobResult.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(dobResult.body, "Could not save your date of birth."))
            val body = JSONObject().put("plan", plan).put("renewal_channel", channel)
            if (channel == "mpesa_manual") body.put("phone", phone.trim())
            val response = api.invokeEdgeFunction("badge-checkout", body)
            val result = runCatching { JSONObject(response.body) }.getOrNull()
            if (!response.ok || result?.optBoolean("success", false) != true) {
                message = result?.optString("error")?.takeIf { it.isNotBlank() } ?: "Could not start badge checkout."
            } else {
                lastOrderReference = result.optString("reference")
                if (channel == "card") {
                    val url = result.optString("authorization_url")
                    if (url.isNotBlank()) {
                        // Hosted checkout in a same-task Custom Tab (like
                        // every other Paystack route): taps work
                        // immediately and Back returns to this payment
                        // screen, whose on-resume refresh then shows the
                        // Under-review state. Plain ACTION_VIEW stranded
                        // the user in the full browser's history instead.
                        val activity = context as? Activity
                        val opened = activity != null &&
                            PaystackCheckout.open(activity, Uri.parse(url))
                        if (!opened) {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                        message = "Complete payment in the secure Paystack page. When you return, your dashboard card will show Under review until an administrator approves your badge."
                    } else message = "Paystack did not return a checkout link."
                } else {
                    message = result.optString("display_text", "Check your phone and approve the M-Pesa prompt. Your dashboard card will then show Under review.")
                }
            }
        } catch (e: Exception) {
            message = e.message ?: "Checkout failed."
        } finally {
            working = false
        }
    }

    suspend fun submitIdentity() {
        val uri = documentUri
        val planAvailable = if (selectedPlan == "permanent") permanentEnabled && permanentRemaining > 0 else monthlyEnabled
        if (!planAvailable) {
            message = "The selected verification plan is not currently available."
            return
        }
        if (identityUnderReview || hasPaidOrder) {
            message = "Under review: your payment was received and your verification is already under review. Do not pay again."
            screen = "payment"
            return
        }
        if (identityApproved) {
            message = "Your identity is already approved. Continue to payment."
            screen = "payment"
            return
        }
        // awaiting_payment falls through: the ID may be replaced before
        // paying; it is not under review yet.
        // rejected / needs_new_id applications fall through: uploading a
        // new ID is exactly the fix the administrator asked for.
        if (legalName.isBlank() || dateOfBirth.isBlank() || handle.isBlank() || uri == null) {
            message = "Complete your legal name, date of birth, handle and identity document."
            return
        }
        val birthDate = runCatching { java.time.LocalDate.parse(dateOfBirth.trim()) }.getOrNull()
        if (birthDate == null || birthDate.isAfter(java.time.LocalDate.now())) {
            message = "Enter a valid date of birth."
            return
        }
        val today = java.time.LocalDate.now()
        val age = java.time.Period.between(birthDate, today).years
        if (age < 18) {
            message = "Verification is available only to people aged 18 or older."
            return
        }
        working = true
        message = ""
        try {
            val dobResult = api.rpc("badge_update_own_date_of_birth", JSONObject().put("p_date_of_birth", dateOfBirth.trim()))
            val dobJson = runCatching { JSONObject(dobResult.body) }.getOrNull()
            if (!dobResult.ok || dobJson?.optBoolean("success", false) == false) {
                throw IllegalStateException(dobJson?.optString("error")?.takeIf { it.isNotBlank() } ?: "Could not save your date of birth.")
            }
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            if (mime !in listOf("image/jpeg", "image/png", "application/pdf")) {
                message = "Choose a JPG, PNG or PDF identity document."
                return
            }
            val bytes = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not read the selected document.")
            }
            if (bytes.isEmpty() || bytes.size > 10 * 1024 * 1024) {
                message = "Identity document must be between 1 byte and 10 MB."
                return
            }
            val signed = api.invokeEdgeFunction("badge-identity-storage",
                JSONObject().put("action", "sign-upload").put("requested_plan", selectedPlan)
                    .put("content_type", mime).put("size_bytes", bytes.size))
            val signedJson = runCatching { JSONObject(signed.body) }.getOrNull()
            val uploadUrl = signedJson?.optString("upload_url").orEmpty()
            val objectKey = signedJson?.optString("object_key").orEmpty()
            if (!signed.ok || uploadUrl.isBlank() || objectKey.isBlank()) {
                throw IllegalStateException(signedJson?.optString("error") ?: "Could not prepare private identity upload.")
            }
            val uid = api.currentUserId() ?: throw IllegalStateException("Sign in required.")
            val uploadClient = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()
            val uploadRequest = Request.Builder().url(uploadUrl)
                .header("Content-Type", mime)
                .put(bytes.toRequestBody(mime.toMediaType()))
                .build()
            val uploadResponse = withContext(Dispatchers.IO) {
                uploadClient.newCall(uploadRequest).execute().use { it.isSuccessful to it.code }
            }
            if (!uploadResponse.first) throw IllegalStateException("Private document upload failed (HTTP ${uploadResponse.second}).")
            val submitted = api.invokeEdgeFunction("badge-identity-storage", JSONObject()
                .put("action", "submit-application")
                .put("object_key", objectKey)
                .put("legal_name", legalName.trim())
                .put("date_of_birth", dateOfBirth.trim())
                .put("handle", handle.trim().removePrefix("@"))
                .put("document_type", documentType)
                .put("requested_plan", selectedPlan))
            val submittedJson = runCatching { JSONObject(submitted.body) }.getOrNull()
            if (!submitted.ok || submittedJson?.optBoolean("success", false) == false) {
                throw IllegalStateException(submittedJson?.optString("error") ?: "Identity application could not be submitted.")
            }
            documentUri = null
            documentName = ""
            val submittedStatus = submittedJson?.optString("status").orEmpty()
                .ifBlank { "awaiting_payment" }
            applicationStatus = submittedStatus
            identityUnderReview = submittedStatus == "under_review"
            identityPending = submittedStatus == "awaiting_payment"
            identityApproved = submittedStatus == "approved"
            if (identityUnderReview) hasPaidOrder = true
            reviewNote = ""
            screen = "payment"
            message = if (identityUnderReview)
                "Under review: your payment was received and your verification is under review. Do not pay again."
            else
                "Details uploaded. Pay securely with Paystack to finish — your dashboard card will then show Under review."
        } catch (e: Exception) {
            message = e.message ?: "Identity submission failed."
        } finally {
            working = false
        }
    }

    fun saveOnboarding(submit: Boolean) {
        scope.launch {
            onboardingWorking = true
            try {
                val response = api.rpc("creator_onboarding_update_progress", JSONObject()
                    .put("p_original_content_declared", onboardingOriginal)
                    .put("p_watermark_free_declared", onboardingWatermarkFree)
                    .put("p_ai_generated_content_declared", onboardingAiGenerated)
                    .put("p_ai_content_details", onboardingAiDetails)
                    .put("p_portfolio_post_ids", JSONArray())
                    .put("p_submit", submit))
                val result = runCatching { JSONObject(response.body) }.getOrNull()
                if (!response.ok || result?.optBoolean("success", false) != true) {
                    message = result?.optString("error")?.takeIf { it.isNotBlank() } ?: "Could not save the assessment declarations."
                } else {
                    message = if (submit) "Assessment declarations submitted. Administrator review is available after the 30-day period." else "Assessment declarations saved."
                    refresh()
                }
            } catch (e: Exception) {
                message = e.message ?: "Could not save assessment declarations."
            } finally {
                onboardingWorking = false
            }
        }
    }


    if (showBadgeRead) {
        AlertDialog(
            onDismissRequest = { showBadgeRead = false },
            containerColor = BanterBg,
            shape = RoundedCornerShape(20.dp),
            title = { Text("Verification Badge", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = {
                Column(
                    Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BadgeInviteUiState.badgeReadInfo.forEach { paragraph ->
                        Text(paragraph, color = BanterMuted, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { showBadgeRead = false },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("Done", color = Color.White, fontWeight = FontWeight.SemiBold) }
            }
        )
    }

    // Purchase from a tier card goes straight to Upload your details for
    // that tier — there is no separate benefits-detail step. The
    // profile checks run here so a problem is explained before the upload.
    fun startPurchase(plan: String) {
        selectedPlan = plan
        // Handle should match the ID: a permanent handle never changes
        // (approved account transfer excepted). Warn and require a
        // second tap to continue; the admin review flags a mismatch.
        val handleMismatch = legalName.isNotBlank() && handle.isNotBlank() &&
            handle.trim().lowercase().replace(Regex("[^a-z0-9]+"), "") !=
                legalName.trim().lowercase().replace(Regex("[^a-z0-9]+"), "")
        when {
            legalName.isBlank() || dateOfBirth.isBlank() || handle.isBlank() ->
                message = "Complete your display name, username and date of birth in Settings before continuing. " +
                    BadgeInviteUiState.handleIdWarning(plan, handle)
            handleMismatch && handleWarningConfirmedPlan != plan -> {
                handleWarningConfirmedPlan = plan
                message = "Warning: your username @${handle.removePrefix("@")} does not look like the " +
                    "legal name on your ID ($legalName). " +
                    BadgeInviteUiState.handleIdWarning(plan, handle) +
                    " Tap Purchase again only if this handle is correct."
            }
            else -> {
                message = ""
                screen = "identity"
            }
        }
    }

    val reviewState = BadgeInviteUiState.badgeReviewState(isVerified, applicationStatus, hasPaidOrder)

    Scaffold(
        containerColor = BanterBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (screen) {
                            "identity" -> "Upload your details"
                            "payment" -> if (hasPaidOrder) "Under review" else "Payment"
                            else -> "Verification Badge"
                        },
                        color = BanterText, fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        when (screen) {
                            "identity" -> screen = "plans"
                            "payment" -> if (!identityPending && !identityApproved && !hasPaidOrder) screen = "identity" else onBack()
                            else -> onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText)
                    }
                },
                actions = {
                    OutlinedButton(
                        onClick = { showBadgeRead = true },
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.padding(end = 12.dp).heightIn(min = 40.dp).testTag("verification_read")
                    ) {
                        Icon(Icons.Filled.MenuBook, contentDescription = null, tint = BanterRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Read", color = BanterRed, fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BanterBg)
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (loading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BanterRed)
                }
            } else if (isVerified) {
                // Approved: already-have message, no purchase path.
                Surface(
                    color = BanterSurface, shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, BanterBorder), modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(48.dp).background(BanterRed, CircleShape), contentAlignment = Alignment.Center) {
                                VerifiedCheckIcon(size = 26.dp)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Verified", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                                Text(VerificationBadgeState.heldBadgeLabel(badgeEntitlementType), color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                        Text(VerificationBadgeState.alreadyHaveMessage(badgeEntitlementType), color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp)
                        if (!hasPermanentBadge) {
                            val activeUntil = monthlyPeriodEnd.ifBlank { badgeExpiresAt }
                            if (activeUntil.isNotBlank()) Text("Active until ${activeUntil.take(10)}", color = BanterMuted, fontSize = 12.sp)
                            if (monthlyAutoRenew) OutlinedButton(
                                enabled = !working,
                                onClick = {
                                    working = true
                                    scope.launch {
                                        try {
                                            val response = api.invokeEdgeFunction("badge-subscription-manage", JSONObject().put("action", "cancel"))
                                            val result = runCatching { JSONObject(response.body) }.getOrNull()
                                            if (!response.ok || result?.optBoolean("success", false) != true) {
                                                message = result?.optString("error")?.takeIf { it.isNotBlank() } ?: "Could not cancel monthly auto-renewal."
                                            } else {
                                                message = result.optString("message", "Automatic renewal cancelled. Your badge remains active until the paid period ends.")
                                                refresh()
                                            }
                                        } catch (e: Exception) {
                                            message = e.message ?: "Could not cancel monthly auto-renewal."
                                        } finally { working = false }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().height(50.dp)
                            ) { Text("Cancel monthly auto-renewal", color = BanterRed, fontWeight = FontWeight.SemiBold) }
                            if (monthlyRenewalAvailable) {
                                Button(
                                    enabled = !working && monthlyEnabled && monthlyPrice != null,
                                    onClick = { scope.launch { beginCheckout("monthly", "card") } },
                                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(52.dp)
                                ) {
                                    Text(
                                        "Renew with card" + (monthlyPrice?.let { " • " + BadgeInviteUiState.formatKesDisplay(it, displayCurrency) } ?: ""),
                                        color = Color.White, fontWeight = FontWeight.SemiBold
                                    )
                                }
                                monthlyPrice?.let {
                                    Text(BadgeInviteUiState.chargeNote(it), color = BanterMuted, fontSize = 11.sp)
                                }
                                OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("M-Pesa phone") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedButton(
                                    enabled = !working && monthlyEnabled,
                                    onClick = { scope.launch { beginCheckout("monthly", "mpesa_manual") } },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(50.dp)
                                ) { Text("Renew with M-Pesa", color = BanterRed, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }
                }
            } else {
                when (screen) {
                    "identity" -> {
                        // Upload your details: who the badge is for (from
                        // settings/profile), then the ID upload space
                        // below it, then payment.
                        if (reviewState == "needs_new_id" || reviewState == "rejected") {
                            Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(BadgeInviteUiState.badgeReviewTitle(reviewState), color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text(
                                        BadgeInviteUiState.badgeReviewMessage(reviewState, selectedPlan, reviewNote),
                                        color = BanterText, fontSize = 13.sp, lineHeight = 18.sp
                                    )
                                }
                            }
                        }
                        Text(
                            "Upload your details for ${if (selectedPlan == "permanent") "Permanent" else "Monthly"} Verification",
                            color = BanterText, fontWeight = FontWeight.Bold, fontSize = 18.sp
                        )
                        Text(
                            "Check these details from your profile, then upload a clear government ID below. " +
                                "Your ID is stored privately and only used to confirm your identity.",
                            color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp
                        )
                        Surface(
                            color = BanterSurface, shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, BanterBorder), modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(Modifier.size(48.dp).background(BanterRed, CircleShape), contentAlignment = Alignment.Center) {
                                        Text(
                                            displayName.ifBlank { legalName }.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "B",
                                            color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            displayName.ifBlank { legalName.ifBlank { "Display name not set" } },
                                            color = BanterText, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            if (handle.isBlank()) "Username not set" else "@${handle.removePrefix("@")}",
                                            color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    VerifiedCheckIcon(size = 22.dp)
                                }
                                HorizontalDivider(color = BanterBorder)
                                ReadOnlyIdentityRow("Display name", displayName)
                                ReadOnlyIdentityRow("Username", if (handle.isBlank()) "" else "@${handle.removePrefix("@")}")
                                ReadOnlyIdentityRow("Legal name", legalName)
                                ReadOnlyIdentityRow("Date of birth", dateOfBirth)
                                Text(
                                    "Display name and username come from your Settings/profile. " +
                                        "To change them, update Settings first, then come back.",
                                    color = BanterMuted, fontSize = 11.sp, lineHeight = 16.sp
                                )
                                Text(
                                    BadgeInviteUiState.handleIdWarning(selectedPlan, handle),
                                    color = BanterRed, fontWeight = FontWeight.Medium,
                                    fontSize = 12.sp, lineHeight = 17.sp
                                )
                            }
                        }
                        Text("Upload your ID", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("national_id" to "National ID", "passport" to "Passport", "drivers_license" to "Driving licence").forEach { (value, label) ->
                                FilterChip(selected = documentType == value, onClick = { documentType = value }, label = { Text(label) })
                            }
                        }
                        // ID upload space.
                        Surface(
                            color = BanterSurface, shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.5.dp, if (documentUri != null) BanterRed else BanterBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    Modifier.size(56.dp).background(LocalBanterPalette.current.primarySoft, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Filled.UploadFile, contentDescription = null, tint = BanterRed, modifier = Modifier.size(28.dp))
                                }
                                Text(
                                    if (documentName.isBlank()) "Add a photo or scan of your ID" else documentName,
                                    color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                                Text("JPG, PNG or PDF • Maximum 10 MB • Make sure every detail is readable", color = BanterMuted, fontSize = 11.sp)
                                OutlinedButton(
                                    enabled = !working,
                                    onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "application/pdf")) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(50.dp).testTag("verification_choose_id")
                                ) {
                                    Text(
                                        if (documentUri == null) "Choose ID document" else "Choose a different ID",
                                        color = BanterRed, fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Button(
                            enabled = !working && documentUri != null && legalName.isNotBlank() && dateOfBirth.isNotBlank() && handle.isNotBlank(),
                            onClick = { scope.launch { submitIdentity() } },
                            colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(54.dp).testTag("verification_submit_details")
                        ) {
                            Text(if (working) "Uploading…" else "Upload details and continue to payment", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    "payment" -> {
                        val planPrice = if (selectedPlan == "permanent") permanentPrice else monthlyPrice
                        Text(
                            if (selectedPlan == "permanent") "Permanent Verification" else "Monthly Verification",
                            color = BanterText, fontWeight = FontWeight.Bold, fontSize = 19.sp
                        )
                        Surface(
                            color = BanterSurface, shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, BanterBorder), modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(Modifier.size(44.dp).background(BanterRed, CircleShape), contentAlignment = Alignment.Center) {
                                        VerifiedCheckIcon(size = 24.dp)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            displayName.ifBlank { legalName.ifBlank { "Your profile" } },
                                            color = BanterText, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        if (handle.isNotBlank()) {
                                            Text("@${handle.removePrefix("@")}", color = BanterRed, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                        }
                                    }
                                }
                                HorizontalDivider(color = BanterBorder)
                                Text(
                                    planPrice?.let {
                                        BadgeInviteUiState.formatKesDisplay(it, displayCurrency) +
                                            if (selectedPlan == "permanent") " • one-time payment" else " / month"
                                    } ?: "Price unavailable — pull to refresh or try again shortly.",
                                    color = BanterText, fontWeight = FontWeight.Bold, fontSize = 21.sp
                                )
                                planPrice?.let {
                                    Text(BadgeInviteUiState.chargeNote(it), color = BanterMuted, fontSize = 12.sp)
                                }
                            }
                        }
                        when {
                            hasPaidOrder -> {
                                Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Under review", color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                        Text(
                                            "Payment received. Your verification badge application is under review — " +
                                                "your dashboard card shows Under review and will update when an administrator approves it. Do not pay again.",
                                            color = BanterText, fontSize = 13.sp, lineHeight = 18.sp
                                        )
                                    }
                                }
                                Button(
                                    onClick = onBack,
                                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(52.dp).testTag("verification_back_dashboard")
                                ) { Text("Back to dashboard", color = Color.White, fontWeight = FontWeight.SemiBold) }
                            }
                            identityPending || identityApproved -> {
                                Text(
                                    if (identityApproved) "Identity approved — complete payment to activate your badge."
                                    else "Details uploaded — pay securely with Paystack. Your dashboard card will then show Under review.",
                                    color = BanterMuted, fontSize = 13.sp, lineHeight = 18.sp
                                )
                                Button(
                                    enabled = !working && planPrice != null &&
                                        (selectedPlan == "monthly" || (permanentEnabled && permanentRemaining > 0 && !monthlyBlocksPermanent)),
                                    onClick = { scope.launch { beginCheckout(selectedPlan, "card") } },
                                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(54.dp).testTag("verification_pay_card")
                                ) { Text(if (working) "Please wait…" else if (selectedPlan == "permanent") "Pay with Paystack (M-Pesa or card)" else "Pay with Paystack (card)", color = Color.White, fontWeight = FontWeight.SemiBold) }
                                if (selectedPlan == "monthly") {
                                    OutlinedTextField(
                                        value = phone, onValueChange = { phone = it },
                                        label = { Text("M-Pesa phone number") }, placeholder = { Text("0712345678") },
                                        singleLine = true, modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedButton(
                                        enabled = !working && monthlyEnabled && monthlyPrice != null && phone.isNotBlank(),
                                        onClick = { scope.launch { beginCheckout("monthly", "mpesa_manual") } },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("verification_pay_mpesa")
                                    ) { Text("Pay with M-Pesa", color = BanterRed, fontWeight = FontWeight.SemiBold) }
                                }
                            }
                            else -> {
                                Text("Upload your details before payment.", color = BanterMuted, fontSize = 13.sp)
                                Button(
                                    onClick = { screen = "identity" },
                                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth().height(52.dp)
                                ) { Text("Upload your details", color = Color.White, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }
                    else -> {
                        // Plans: information behind Read (top bar); each
                        // tier lists its benefits and ends with its own
                        // Purchase button.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(48.dp).background(BanterRed, CircleShape), contentAlignment = Alignment.Center) {
                                VerifiedCheckIcon(size = 26.dp)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Choose your verification tier", color = BanterText, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                                Text("Tap Read for how verification works.", color = BanterMuted, fontSize = 12.sp)
                            }
                        }
                        if (reviewState == "needs_new_id" || reviewState == "rejected" || reviewState == "under_review") {
                            Surface(color = LocalBanterPalette.current.primarySoft, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(BadgeInviteUiState.badgeReviewTitle(reviewState), color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Text(
                                        BadgeInviteUiState.badgeReviewMessage(reviewState, selectedPlan, reviewNote),
                                        color = BanterText, fontSize = 13.sp, lineHeight = 18.sp
                                    )
                                }
                            }
                        }
                        if (!pricingLoaded) {
                            Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "Badge prices are temporarily unavailable. Purchase will be enabled when the current prices load.",
                                    color = BanterMuted, fontSize = 13.sp, modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                        Text(
                            BadgeInviteUiState.handleIdWarning("permanent", handle),
                            color = BanterRed, fontWeight = FontWeight.Medium,
                            fontSize = 12.sp, lineHeight = 17.sp
                        )
                        VerificationTierCard(
                            title = "Permanent Verification",
                            badge = "One-time",
                            priceText = permanentPrice?.let { BadgeInviteUiState.formatKesDisplay(it, displayCurrency) + " once" } ?: "Price unavailable",
                            chargeNote = permanentPrice?.let { BadgeInviteUiState.chargeNote(it) },
                            benefits = BadgeInviteUiState.badgeBenefits("permanent"),
                            purchaseLabel = "Purchase Permanent Verification",
                            enabled = permanentEnabled && permanentPrice != null && permanentRemaining > 0 && !monthlyBlocksPermanent,
                            disabledNote = when {
                                monthlyBlocksPermanent -> "Permanent verification becomes available after your current monthly entitlement ends."
                                permanentEnabled && permanentRemaining <= 0 -> "Permanent verification is sold out for now."
                                !permanentEnabled && pricingLoaded -> "Permanent verification is not available right now."
                                else -> null
                            },
                            testTag = "verification_purchase_permanent"
                        ) { startPurchase("permanent") }
                        VerificationTierCard(
                            title = "Monthly Verification",
                            badge = "Monthly",
                            priceText = monthlyPrice?.let { BadgeInviteUiState.formatKesDisplay(it, displayCurrency) + " / month" } ?: "Price unavailable",
                            chargeNote = monthlyPrice?.let { BadgeInviteUiState.chargeNote(it) },
                            benefits = BadgeInviteUiState.badgeBenefits("monthly"),
                            purchaseLabel = "Purchase Monthly Verification",
                            enabled = monthlyEnabled && monthlyPrice != null,
                            disabledNote = if (!monthlyEnabled && pricingLoaded) "Monthly verification is not available right now." else null,
                            testTag = "verification_purchase_monthly"
                        ) { startPurchase("monthly") }
                    }
                }
            }
            if(hasPermanentBadge && onboardingStatus.isNotBlank()) {
                Surface(color=BanterSurface,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text("Permanent badge — 30 days to monetization",color=BanterText,fontWeight=FontWeight.SemiBold)
                        Text("Your permanent badge boosts you straight into monetization after 30 days — no 100,000 views, 5,000 followers or 50 subscribers needed. The dashboard Monetization tab counts the days down.",color=BanterMuted,fontSize=12.sp)
                        Text("Assessment status: " + onboardingStatus.replace('_',' ').uppercase() + " • Ends: " + onboardingEndsAt,color=BanterMuted,fontSize=12.sp)
                        if(onboardingStatus in listOf("not_started","in_progress")){
                            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=onboardingOriginal,onCheckedChange={onboardingOriginal=it},enabled=!onboardingWorking);Text("I publish original content that I own or have permission to use.",color=BanterText,fontSize=12.sp)}
                            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=onboardingWatermarkFree,onCheckedChange={onboardingWatermarkFree=it},enabled=!onboardingWorking);Text("My submitted assessment content is free of third-party watermarks.",color=BanterText,fontSize=12.sp)}
                            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked=onboardingAiGenerated,onCheckedChange={onboardingAiGenerated=it},enabled=!onboardingWorking);Text("Some assessment content is AI-generated.",color=BanterText,fontSize=12.sp)}
                            if(onboardingAiGenerated) OutlinedTextField(value=onboardingAiDetails,onValueChange={onboardingAiDetails=it},label={Text("Describe AI-generated content and tools")},minLines=2,modifier=Modifier.fillMaxWidth())
                            OutlinedButton(enabled=!onboardingWorking,onClick={saveOnboarding(false)},modifier=Modifier.fillMaxWidth()){Text("Save assessment declarations")}
                            Button(enabled=!onboardingWorking && onboardingOriginal && onboardingWatermarkFree && !onboardingAiGenerated,onClick={saveOnboarding(true)},modifier=Modifier.fillMaxWidth()){Text("Submit assessment declarations")}
                        }
                    }
                }
            }
            if (message.isNotBlank()) {
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, BanterBorder), modifier = Modifier.fillMaxWidth()) {
                    Text(message, color = BanterText, modifier = Modifier.padding(14.dp), fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
            if (lastOrderReference.isNotBlank()) Text("Payment reference: $lastOrderReference", color = BanterMuted, fontSize = 11.sp)
        }
    }
}

/**
 * One verification tier: title, server price (display currency, KES
 * charge disclosed), every benefit, and — at the end of the card — the
 * Purchase button for this tier. No benefits-detail step.
 */
@Composable
private fun VerificationTierCard(
    title: String,
    badge: String,
    priceText: String,
    chargeNote: String?,
    benefits: List<String>,
    purchaseLabel: String,
    enabled: Boolean,
    disabledNote: String?,
    testTag: String,
    onPurchase: () -> Unit
) {
    Surface(
        color = BanterSurface, shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, BanterBorder), modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, color = BanterText, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(priceText, color = BanterRed, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    if (chargeNote != null) Text(chargeNote, color = BanterMuted, fontSize = 11.sp)
                }
                Surface(color = BanterRed, shape = RoundedCornerShape(999.dp)) {
                    Text(
                        badge, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            HorizontalDivider(color = BanterBorder)
            benefits.forEach { VerificationBenefitRow(it) }
            if (disabledNote != null) Text(disabledNote, color = BanterMuted, fontSize = 12.sp, lineHeight = 17.sp)
            Button(
                enabled = enabled,
                onClick = onPurchase,
                colors = ButtonDefaults.buttonColors(containerColor = BanterRed, disabledContainerColor = BanterSurfaceVariant),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp).testTag(testTag)
            ) {
                Text(
                    purchaseLabel,
                    color = if (enabled) Color.White else BanterMuted,
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp
                )
            }
        }
    }
}

@Composable
private fun VerificationBenefitRow(label: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(22.dp).background(LocalBanterPalette.current.primarySoft, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.Check, contentDescription = "Included", tint = BanterRed, modifier = Modifier.size(14.dp))
        }
        Text(label, color = BanterText, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ReadOnlyIdentityRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = BanterMuted, fontSize = 11.sp)
        Text(value.ifBlank { "Not available in profile" }, color = BanterText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
