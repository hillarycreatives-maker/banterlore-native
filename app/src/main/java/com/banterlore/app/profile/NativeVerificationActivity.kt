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
import androidx.compose.material.icons.filled.Verified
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
import com.banterlore.app.upload.SupabaseClient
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
    var paymentPrompt by remember { mutableStateOf("") }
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
                isVerified = badge.ok && runCatching { JSONArray(badge.body).length() > 0 }.getOrDefault(false)
                val profile = api.get("profiles?select=username&user_id=eq.$uid&limit=1")
                if (profile.ok) {
                    val username = runCatching { JSONArray(profile.body).optJSONObject(0)?.optString("username").orEmpty() }.getOrDefault("")
                    if (handle.isBlank()) handle = username
                }
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    suspend fun beginCheckout(plan: String, channel: String) {
        if (channel == "mpesa_manual" && phone.isBlank()) {
            message = "Enter the M-Pesa phone number first."
            return
        }
        working = true
        message = ""
        try {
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
                    paymentPrompt = result.optString("display_text", "Check your phone and approve the M-Pesa prompt.")
                    message = paymentPrompt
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
        if (legalName.isBlank() || dateOfBirth.isBlank() || handle.isBlank() || uri == null) {
            message = "Complete your legal name, date of birth, handle and identity document."
            return
        }
        working = true
        message = ""
        try {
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
                JSONObject().put("action", "sign-upload").put("content_type", mime).put("size_bytes", bytes.size))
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
                .put("document_type", documentType))
            val submittedJson = runCatching { JSONObject(submitted.body) }.getOrNull()
            if (!submitted.ok || submittedJson?.optBoolean("success", false) == false) {
                throw IllegalStateException(submittedJson?.optString("error") ?: "Identity application could not be submitted.")
            }
            documentUri = null
            documentName = ""
            message = "Identity application submitted securely. Your badge activates after administrator approval."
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
                            Icon(Icons.Filled.Verified, contentDescription = null, tint = BanterRed)
                            Text(if (isVerified) "Your account is verified" else "Get your BanterLore verification badge", color = BanterText, fontWeight = FontWeight.SemiBold)
                        }
                        Text("Permanent verification is a one-time purchase. Monthly verification renews automatically by card or manually by M-Pesa.", color = BanterMuted, fontSize = 12.sp)
                        Button(enabled = !working && !isVerified, onClick = { scope.launch { beginCheckout("permanent", "card") } }, modifier = Modifier.fillMaxWidth()) {
                            Text("Permanent • KSh ${permanentPrice.toLong()}")
                        }
                        if (monthlyEnabled) {
                            Button(enabled = !working && !isVerified, onClick = { scope.launch { beginCheckout("monthly", "card") } }, modifier = Modifier.fillMaxWidth()) {
                                Text("Monthly • KSh ${monthlyPrice.toLong()} / month")
                            }
                        }
                        OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text("M-Pesa phone number") }, placeholder = { Text("0712345678") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !working && !isVerified, onClick = { scope.launch { beginCheckout("permanent", "mpesa_manual") } }, modifier = Modifier.weight(1f)) { Text("Permanent M-Pesa") }
                            if (monthlyEnabled) OutlinedButton(enabled = !working && !isVerified, onClick = { scope.launch { beginCheckout("monthly", "mpesa_manual") } }, modifier = Modifier.weight(1f)) { Text("Monthly M-Pesa") }
                        }
                    }
                }
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Identity verification", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Submit your legal identity details and a JPG, PNG or PDF document (maximum 10 MB). Your document is stored privately and reviewed by BanterLore administrators.", color = BanterMuted, fontSize = 12.sp)
                        OutlinedTextField(value = legalName, onValueChange = { legalName = it }, label = { Text("Full legal name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = dateOfBirth, onValueChange = { dateOfBirth = it }, label = { Text("Date of birth (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = handle, onValueChange = { handle = it.removePrefix("@") }, label = { Text("BanterLore username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("Document type", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("national_id" to "National ID", "passport" to "Passport", "driving_license" to "Driving licence").forEach { (value, label) ->
                                FilterChip(selected = documentType == value, onClick = { documentType = value }, label = { Text(label) })
                            }
                        }
                        OutlinedButton(enabled = !working, onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "application/pdf")) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (documentName.isBlank()) "Choose identity document" else documentName)
                        }
                        Button(enabled = !working && !isVerified, onClick = { scope.launch { submitIdentity() } }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (working) "Please wait…" else "Submit identity for review")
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
