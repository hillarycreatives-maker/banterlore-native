package com.banterlore.app.profile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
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
    var permanentPrice by remember { mutableStateOf(500.0) }
    var monthlyPrice by remember { mutableStateOf(200.0) }
    var monthlyEnabled by remember { mutableStateOf(true) }
    var isVerified by remember { mutableStateOf(false) }
    var hasPermanentBadge by remember { mutableStateOf(false) }
    var monthlyRenewalAvailable by remember { mutableStateOf(false) }
    var monthlyBlocksPermanent by remember { mutableStateOf(false) }
    var monthlyAutoRenew by remember { mutableStateOf(false) }
    var monthlyPeriodEnd by remember { mutableStateOf("") }
    var hasPaidOrder by remember { mutableStateOf(false) }
    var identityPending by remember { mutableStateOf(false) }
    var identityApproved by remember { mutableStateOf(false) }
    var selectedPlan by remember { mutableStateOf("permanent") }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var legalName by remember { mutableStateOf("") }
    var dateOfBirth by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var documentType by remember { mutableStateOf("national_id") }
    var documentUri by remember { mutableStateOf<Uri?>(null) }
    var documentName by remember { mutableStateOf("") }
    var lastOrderReference by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            documentUri = uri
            documentName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected identity document"
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    fun refresh() {
        scope.launch {
            loading = true
            val uid = api.currentUserId()
            val pricing = api.get("badge_pricing_settings?select=permanent_price_kes,monthly_price_kes,monthly_enabled&id=eq.true")
            if (pricing.ok) {
                val rows = runCatching { JSONArray(pricing.body) }.getOrNull()
                val row = rows?.optJSONObject(0)
                if (row != null) {
                    permanentPrice = row.optDouble("permanent_price_kes", 500.0)
                    monthlyPrice = row.optDouble("monthly_price_kes", 200.0)
                    monthlyEnabled = row.optBoolean("monthly_enabled", false)
                }
            }
            if (!uid.isNullOrBlank()) {
                val badge = api.get("verification_badges?select=id,entitlement_type,expires_at&user_id=eq.$uid&limit=1")
                val badgeRow = if (badge.ok) runCatching { JSONArray(badge.body).optJSONObject(0) }.getOrNull() else null
                val badgeType = badgeRow?.optString("entitlement_type").orEmpty()
                val badgeExpiry = runCatching { java.time.Instant.parse(badgeRow?.optString("expires_at")).toEpochMilli() }.getOrNull()
                val badgeCurrentlyActive = badgeRow != null &&
                    (badgeType == "permanent" || (badgeExpiry != null && badgeExpiry > System.currentTimeMillis()))
                isVerified = badgeCurrentlyActive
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
                val applications = api.get("badge_identity_applications?select=id,status,requested_plan,submitted_at&user_id=eq.$uid&order=submitted_at.desc&limit=1")
                val applicationRow = if (applications.ok) runCatching { JSONArray(applications.body).optJSONObject(0) }.getOrNull() else null
                val applicationStatus = applicationRow?.optString("status").orEmpty()
                identityPending = applicationStatus in listOf("pending", "under_review")
                identityApproved = applicationStatus == "approved"
                applicationRow?.optString("requested_plan")?.takeIf { it in listOf("permanent", "monthly") }?.let { selectedPlan = it }
                hasPaidOrder = false
                val profile = api.rpc("get_own_private_profile", JSONObject())
                if (profile.ok) {
                    val profileRow = runCatching { JSONObject(profile.body) }.getOrNull()
                    val username = profileRow?.optString("username").orEmpty().takeUnless { it == "null" }.orEmpty()
                    val savedDob = profileRow?.optString("date_of_birth").orEmpty()
                    if (handle.isBlank() && username.isNotBlank()) handle = username
                    if (dateOfBirth.isBlank() && savedDob.isNotBlank() && savedDob != "null") dateOfBirth = savedDob
                }
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    suspend fun beginCheckout(plan: String, channel: String) {
        if (!identityApproved || plan != selectedPlan) {
            message = "Your identity documents must be approved for the selected plan before payment."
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
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        message = "Complete payment in the secure Paystack page. Return here after payment confirmation."
                    } else message = "Paystack did not return a checkout link."
                } else {
                    message = result.optString("display_text", "Check your phone and approve the M-Pesa prompt.")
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
        if (identityPending || identityApproved) {
            message = "Your identity application is already awaiting administrator review."
            return
        }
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
                .header("x-amz-meta-owner", uid)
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
            hasPaidOrder = false
            identityPending = true
            identityApproved = false
            message = "Identity documents submitted securely. BanterLore aims to review applications within 1 day. Payment becomes available only after identity approval."
        } catch (e: Exception) {
            message = e.message ?: "Identity submission failed."
        } finally {
            working = false
        }
    }

    Scaffold(
        containerColor = BanterBg,
        topBar = {
            TopAppBar(
                title = { Text("Verification Badge", color = BanterText, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = BanterText) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BanterBg)
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (loading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = BanterRed) }
            } else {
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = BanterRed)
                            Text(if (isVerified) "Your account is verified" else "Get your BanterLore verification badge", color = BanterText, fontWeight = FontWeight.SemiBold)
                        }
                        Text("Permanent verification is a one-time purchase. Monthly verification renews automatically by card or manually by M-Pesa.", color = BanterMuted, fontSize = 12.sp)
                        if (monthlyBlocksPermanent && !hasPermanentBadge) {
                            Text("Your monthly verification is still active or needs payment attention. Cancel card auto-renewal if applicable and wait until the paid period ends before buying permanent verification.", color = BanterMuted, fontSize = 11.sp)
                        }
                        if (monthlyAutoRenew) {
                            Text("Card auto-renewal is on. Your current paid period ends: $monthlyPeriodEnd", color = BanterMuted, fontSize = 11.sp)
                            OutlinedButton(enabled = !working, onClick = {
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
                                    } finally {
                                        working = false
                                    }
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Cancel monthly auto-renewal") }
                        }
                        if (identityApproved) {
                            Text("Your identity is approved. Complete the selected plan payment to activate the badge.", color = BanterMuted, fontSize = 12.sp)
                            if (selectedPlan == "permanent") {
                                Button(enabled = !working && !hasPermanentBadge && !monthlyBlocksPermanent, onClick = { scope.launch { beginCheckout("permanent", "card") } }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Pay KSh ${permanentPrice.toLong()} once for Permanent verification")
                                }
                            } else if (monthlyEnabled) {
                                Button(enabled = !working && !isVerified, onClick = { scope.launch { beginCheckout("monthly", "card") } }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Pay KSh ${monthlyPrice.toLong()} / month")
                                }
                            }
                            Text("Card checkout uses Paystack. For monthly M-Pesa renewal, enter your phone number below.", color = BanterMuted, fontSize = 11.sp)
                            if (selectedPlan == "monthly") {
                                OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("M-Pesa phone") }, placeholder = { Text("0712345678") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedButton(enabled = !working && monthlyEnabled && (!isVerified || monthlyRenewalAvailable), onClick = { scope.launch { beginCheckout("monthly", "mpesa_manual") } }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (monthlyRenewalAvailable) "Renew with M-Pesa" else "Pay monthly with M-Pesa")
                                }
                            }
                        } else {
                            Text(if (identityPending) "Your identity application is awaiting administrator review. We aim to complete review within 1 day." else "Payment is locked until your identity documents have been approved.", color = BanterMuted, fontSize = 11.sp)
                        }
                    }
                }
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Identity verification • documents first", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Choose your plan, submit your legal identity details and a JPG, PNG or PDF document (maximum 10 MB). Documents are stored privately. Administrators review identity before any payment is requested; review may take up to 1 day.", color = BanterMuted, fontSize = 12.sp)
                        Text("Choose verification plan", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = selectedPlan == "permanent", onClick = { if (!identityPending && !identityApproved) selectedPlan = "permanent" }, label = { Text("Permanent • KSh ${permanentPrice.toLong()}") }, enabled = !identityPending && !identityApproved && !hasPermanentBadge && !monthlyBlocksPermanent)
                            if (monthlyEnabled) FilterChip(selected = selectedPlan == "monthly", onClick = { if (!identityPending && !identityApproved) selectedPlan = "monthly" }, label = { Text("Monthly • KSh ${monthlyPrice.toLong()}/mo") }, enabled = !identityPending && !identityApproved && !isVerified)
                        }
                        Text(if (selectedPlan == "permanent") "Permanent: identity protection and a 30-day content assessment before monetization consideration. Assessment completion does not automatically activate monetization." else "Monthly: a temporary badge only. Monetization uses the standard eligibility requirements.", color = BanterMuted, fontSize = 11.sp)
                        if (identityPending) Text("Your identity application is awaiting administrator review.", color = BanterMuted, fontSize = 12.sp)
                        if (identityApproved) Text("Identity approved. Your selected plan is ready for payment.", color = BanterMuted, fontSize = 12.sp)
                        OutlinedTextField(value = legalName, onValueChange = { legalName = it }, label = { Text("Full legal name exactly as on ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = dateOfBirth, onValueChange = { dateOfBirth = it }, label = { Text("Date of birth (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = handle, onValueChange = { handle = it.removePrefix("@") }, label = { Text("Username matching your legal name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("The username must match the legal name on your ID (normalized for username characters). Once permanent identity verification is approved, it cannot be changed. Your display name remains freely editable.", color = BanterMuted, fontSize = 11.sp)
                        Text("Document type", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("national_id" to "National ID", "passport" to "Passport", "drivers_license" to "Driving licence").forEach { (value, label) ->
                                FilterChip(selected = documentType == value, onClick = { documentType = value }, label = { Text(label) })
                            }
                        }
                        OutlinedButton(enabled = !working, onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "application/pdf")) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (documentName.isBlank()) "Choose identity document" else documentName)
                        }
                        Button(enabled = !working && !identityPending && !identityApproved, onClick = { scope.launch { submitIdentity() } }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (working) "Please wait…" else "Submit documents for identity review")
                        }
                    }
                }
                if (message.isNotBlank()) {
                    Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(message, color = BanterText, modifier = Modifier.padding(12.dp), fontSize = 13.sp)
                    }
                }
                if (lastOrderReference.isNotBlank()) Text("Payment reference: $lastOrderReference", color = BanterMuted, fontSize = 11.sp)
                OutlinedButton(onClick = { refresh() }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("Refresh payment / badge status") }
            }
        }
    }
}
