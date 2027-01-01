package com.banterlore.app.admin

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.utils.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun NativeBadgeAdminTab(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val api = remember(context) { NativeSupabaseApi(context) }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf(JSONObject()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var permanentPrice by remember { mutableStateOf("500") }
    var permanentEnabled by remember { mutableStateOf(true) }
    var inventoryLimit by remember { mutableStateOf("1000") }
    var monthlyPrice by remember { mutableStateOf("200") }
    var monthlyEnabled by remember { mutableStateOf(true) }
    var notes by remember { mutableStateOf("") }
    var workingId by remember { mutableStateOf("") }
    // Holder awaiting remove-confirmation (null = no dialog).
    var pendingRemove by remember { mutableStateOf<JSONObject?>(null) }
    // Manual grant: profile search (same card style as the rest of the tab).
    var grantQuery by remember { mutableStateOf("") }
    var grantResults by remember { mutableStateOf(JSONArray()) }
    var grantSearching by remember { mutableStateOf(false) }
    var grantError by remember { mutableStateOf("") }
    // Monetization Criteria (live server values, not the old bundled web
    // defaults): loaded via get_monetization_criteria, saved via
    // admin_update_monetization_criteria (super-admin only, audited).
    var criteriaViews by remember { mutableStateOf("") }
    var criteriaFollowers by remember { mutableStateOf("") }
    var criteriaSubscribers by remember { mutableStateOf("") }
    var criteriaWaitDays by remember { mutableStateOf("") }
    var criteriaError by remember { mutableStateOf("") }
    var savingCriteria by remember { mutableStateOf(false) }
    // Verified holders come from admin_list_badge_holders; this only records
    // a failure of that call (the overview holders remain as fallback).
    var holdersError by remember { mutableStateOf("") }
    // Set by MainActivity when the bundled Admin "Verified" tab is tapped,
    // so this screen opens scrolled to the holders list.
    val focusSection = remember {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", android.content.Context.MODE_PRIVATE)
        val section = prefs.getString("admin_badges_focus", "") ?: ""
        if (section.isNotBlank()) prefs.edit().remove("admin_badges_focus").apply()
        section
    }
    val scrollState = rememberScrollState()
    var holdersOffsetY by remember { mutableStateOf(0) }

    fun applyCriteria(criteria: JSONObject) {
        criteriaViews = criteria.optLong("min_organic_views_90d").toString()
        criteriaFollowers = criteria.optLong("min_lifetime_followers").toString()
        criteriaSubscribers = criteria.optLong("min_subscribers_90d").toString()
        criteriaWaitDays = criteria.optLong("permanent_wait_days").toString()
    }

    fun refresh() {
        scope.launch {
            loading = true
            error = ""
            try {
                val response = api.rpc("badge_admin_get_sales_overview", JSONObject())
                if (!response.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(response.body, "Could not load verification management"))
                val root = JSONObject(response.body)
                val declarationResponse = api.rpc("badge_admin_get_recent_content_declarations", JSONObject())
                if (!declarationResponse.ok) throw IllegalStateException(NativeSupabaseApi.extractErrorMessage(declarationResponse.body, "Could not load content declarations"))
                root.put("content_declarations", JSONArray(declarationResponse.body))
                // Verified tab source of truth: every active holder
                // (purchased / admin-granted / manually verified).
                holdersError = ""
                try {
                    val holdersResponse = api.rpc(
                        "admin_list_badge_holders",
                        JSONObject().put("p_limit", 1000).put("p_offset", 0)
                    )
                    if (!holdersResponse.ok) throw IllegalStateException(
                        NativeSupabaseApi.extractErrorMessage(holdersResponse.body, "Could not load verified holders"))
                    val holdersPayload = JSONObject(holdersResponse.body)
                    root.put("holders", holdersPayload.optJSONArray("holders") ?: JSONArray())
                    root.put("holder_counts", holdersPayload.optJSONObject("counts") ?: JSONObject())
                } catch (e: Exception) {
                    holdersError = e.message ?: "Could not load verified holders"
                }
                // Current monetization criteria (100,000 organic views/90d +
                // 5,000 lifetime followers + 50 subscribers/90d, or a
                // permanent badge after the wait below, unless an admin has
                // changed them since).
                criteriaError = ""
                try {
                    val criteriaResponse = api.rpc("get_monetization_criteria", JSONObject())
                    if (!criteriaResponse.ok) throw IllegalStateException(
                        NativeSupabaseApi.extractErrorMessage(criteriaResponse.body, "Could not load monetization criteria"))
                    applyCriteria(JSONObject(criteriaResponse.body))
                } catch (e: Exception) {
                    criteriaError = e.message ?: "Could not load monetization criteria"
                }
                data = root
                val pricing = root.optJSONObject("pricing") ?: JSONObject()
                permanentPrice = pricing.optDouble("permanent_price_kes", 500.0).toString()
                permanentEnabled = pricing.optBoolean("permanent_enabled", true)
                inventoryLimit = pricing.optInt("permanent_inventory_limit", 1000).toString()
                monthlyPrice = pricing.optDouble("monthly_price_kes", 200.0).toString()
                monthlyEnabled = pricing.optBoolean("monthly_enabled", true)
            } catch (e: Exception) {
                error = e.message ?: "Could not load verification management"
            } finally {
                loading = false
            }
        }
    }

    fun runRpc(name: String, args: JSONObject, success: String, id: String = "", afterSuccess: () -> Unit = {}) {
        scope.launch {
            workingId = id.ifBlank { name }
            try {
                val response = api.rpc(name, args)
                val result = runCatching { JSONObject(response.body) }.getOrNull()
                if (!response.ok || result?.optBoolean("success", false) != true) {
                    throw IllegalStateException(result?.optString("error")?.takeIf { it.isNotBlank() }
                        ?: NativeSupabaseApi.extractErrorMessage(response.body, "$success failed"))
                }
                onMessage(success)
                afterSuccess()
                refresh()
            } catch (e: Exception) {
                onMessage(e.message ?: "$success failed")
            } finally {
                workingId = ""
            }
        }
    }

    fun saveCriteria() {
        val views = criteriaViews.toLongOrNull()
        val followers = criteriaFollowers.toLongOrNull()
        val subscribers = criteriaSubscribers.toLongOrNull()
        val waitDays = criteriaWaitDays.toLongOrNull()
        if (views == null || followers == null || subscribers == null || waitDays == null ||
            views < 0 || followers < 0 || subscribers < 0 || waitDays !in 0..365) {
            onMessage("Enter whole numbers: views, followers and subscribers at least 0, permanent wait 0-365 days.")
            return
        }
        scope.launch {
            savingCriteria = true
            try {
                // Returns the updated criteria object (no success flag).
                val response = api.rpc(
                    "admin_update_monetization_criteria",
                    JSONObject()
                        .put("p_min_organic_views_90d", views)
                        .put("p_min_lifetime_followers", followers)
                        .put("p_min_subscribers_90d", subscribers)
                        .put("p_permanent_wait_days", waitDays)
                        .put("p_reason", "Admin Center monetization criteria update")
                )
                if (!response.ok) throw IllegalStateException(
                    NativeSupabaseApi.extractErrorMessage(response.body, "Could not save monetization criteria"))
                applyCriteria(JSONObject(response.body))
                criteriaError = ""
                onMessage("Monetization criteria updated")
            } catch (e: Exception) {
                onMessage(e.message ?: "Could not save monetization criteria")
            } finally {
                savingCriteria = false
            }
        }
    }

    fun searchProfiles(query: String) {
        val q = query.trim().replace(Regex("[,()*%\\\\]"), "")
        if (q.length < 2) {
            grantResults = JSONArray()
            grantError = if (q.isEmpty()) "" else "Type at least 2 characters to search."
            return
        }
        scope.launch {
            grantSearching = true
            grantError = ""
            try {
                val encoded = api.enc("*$q*")
                val response = api.get(
                    "profiles?select=user_id,display_name,username,avatar_url,is_verified" +
                        "&or=(display_name.ilike.$encoded,username.ilike.$encoded)" +
                        "&order=display_name.asc&limit=20"
                )
                if (!response.ok) throw IllegalStateException(
                    NativeSupabaseApi.extractErrorMessage(response.body, "Profile search failed"))
                grantResults = NativeSupabaseApi.parseJsonArray(response.body)
            } catch (e: Exception) {
                grantResults = JSONArray()
                grantError = e.message ?: "Profile search failed"
            } finally {
                grantSearching = false
            }
        }
    }

    // Manual grant/remove go through the super-admin RPC (audited server-side;
    // a non-super-admin never gets past badge_admin_get_sales_overview, so
    // this tab renders only its error for them). p_badge_type "verified"
    // grants the standard (legacy) badge, matching web AdminVerification;
    // monthly/permanent are purchase tiers and are not granted from here.
    // Removing a purchased badge sends p_confirm_paid_revoke=true only after
    // the confirm dialog (which warns: no automatic refund).
    fun setVerificationBadge(userId: String, grant: Boolean, label: String) {
        if (userId.isBlank()) {
            onMessage("Missing user id — cannot ${if (grant) "grant" else "remove"} verification.")
            return
        }
        runRpc(
            "admin_set_verification_badge",
            JSONObject()
                .put("p_target_user_id", userId)
                .put("p_grant", grant)
                .put("p_badge_type", if (grant) "verified" else "none")
                .put("p_confirm_paid_revoke", !grant),
            if (grant) "Verification granted to $label" else "Verification removed from $label",
            id = (if (grant) "grant:" else "remove:") + userId,
            // Refresh profile state in the grant search too, so a granted
            // user flips to "Verified" (and a removed one back to "Grant")
            // without leaving the tab. refresh() reloads the holders list.
            afterSuccess = { if (grantQuery.trim().length >= 2) searchProfiles(grantQuery) }
        )
    }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(loading, holdersOffsetY) {
        if (!loading && focusSection == "verified" && holdersOffsetY > 0) {
            scrollState.animateScrollTo(holdersOffsetY)
        }
    }

    val applications = data.optJSONArray("applications") ?: JSONArray()
    val onboarding = data.optJSONArray("onboarding") ?: JSONArray()
    val monetization = data.optJSONArray("monetization") ?: JSONArray()
    val paymentIdentityReviews = data.optJSONArray("payment_identity_reviews") ?: JSONArray()
    val contentDeclarations = data.optJSONArray("content_declarations") ?: JSONArray()
    val payments = data.optJSONArray("payments") ?: JSONArray()
    val refunds = data.optJSONArray("refunds") ?: JSONArray()
    val orders = data.optJSONArray("orders") ?: JSONArray()
    // Screenshot fix C: overview now returns every holder (incl. manually
    // verified / legacy) and paid buyers by tier.
    val holders = data.optJSONArray("holders") ?: JSONArray()
    val buyers = data.optJSONArray("buyers") ?: JSONArray()
    val summary = data.optJSONObject("summary") ?: JSONObject()
    val holderUserIds = remember(holders) {
        (0 until holders.length()).mapNotNull {
            holders.optJSONObject(it)?.optString("user_id")?.takeIf(String::isNotBlank)
        }.toSet()
    }

    pendingRemove?.let { row ->
        val holderId = row.optString("user_id")
        val holderName = row.optString("display_name").ifBlank { row.optString("username", "Creator") }
        val entitlement = row.optString("entitlement_type", "legacy").lowercase()
        val purchased = row.optString("source") == "purchased" ||
            row.optString("purchase_order_id").isNotBlank()
        val paidTier = entitlement == "monthly" || entitlement == "permanent"
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            containerColor = BanterSurface,
            title = { Text("Remove verification?", color = BanterText, fontWeight = FontWeight.Medium) },
            text = {
                Text(
                    buildString {
                        append("Remove the verification badge from $holderName (@${row.optString("username")})?")
                        append(" Their profile will no longer show as verified.")
                        if (purchased || paidTier) {
                            append("\n\nWarning: this is a ${if (purchased) "purchased " else ""}$entitlement badge.")
                            append(" Removing it does not refund any payment, and the user loses the")
                            append(" $entitlement verification benefits immediately.")
                        }
                        if (holderId.isNotBlank() && holderId == api.currentUserId()) {
                            append("\n\nThis is your own account.")
                        }
                    },
                    color = BanterMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRemove = null
                        setVerificationBadge(holderId, grant = false, label = "@${row.optString("username")}")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("Remove verification") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Cancel", color = BanterMuted)
                }
            }
        )
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scrollState).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Verification Badge & Monetization", color = BanterText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text("Manage plan availability, pricing, inventory, private identity reviews and creator monetization decisions.", color = BanterMuted, fontSize = 12.sp)
        if (loading) {
            CircularProgressIndicator(color = BanterRed)
        } else if (error.isNotBlank()) {
            Text(error, color = BanterRed)
            OutlinedButton(onClick = { refresh() }) { Text("Retry") }
        } else {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Monetization Criteria", color = BanterText, fontWeight = FontWeight.SemiBold)
                    Text(
                        "A creator qualifies through the standard pathway by reaching all three thresholds below, " +
                            "or through the permanent pathway with a permanent verification badge after the waiting period. " +
                            "Saving here updates the app and the server eligibility check immediately.",
                        color = BanterMuted, fontSize = 12.sp
                    )
                    if (criteriaError.isNotBlank()) {
                        Text(criteriaError, color = BanterRed, fontSize = 12.sp)
                        OutlinedButton(onClick = { refresh() }) { Text("Retry") }
                    } else {
                        OutlinedTextField(
                            value = criteriaViews,
                            onValueChange = { criteriaViews = it.filter(Char::isDigit) },
                            label = { Text("Minimum Organic Views (90 days)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("Non-boosted views from signed-in viewers in the last 90 days", color = BanterMuted, fontSize = 11.sp)
                        OutlinedTextField(
                            value = criteriaFollowers,
                            onValueChange = { criteriaFollowers = it.filter(Char::isDigit) },
                            label = { Text("Minimum Lifetime Followers") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("Total followers, all time", color = BanterMuted, fontSize = 11.sp)
                        OutlinedTextField(
                            value = criteriaSubscribers,
                            onValueChange = { criteriaSubscribers = it.filter(Char::isDigit) },
                            label = { Text("Minimum Subscribers (90 days)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("New subscribers gained in the last 90 days", color = BanterMuted, fontSize = 11.sp)
                        OutlinedTextField(
                            value = criteriaWaitDays,
                            onValueChange = { criteriaWaitDays = it.filter(Char::isDigit) },
                            label = { Text("Permanent Badge Wait (days)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Text("Days after permanent verification before monetization unlocks", color = BanterMuted, fontSize = 11.sp)
                        Text(
                            "Permanent pathway: creators with an active permanent verification badge unlock " +
                                "monetization ${criteriaWaitDays.ifBlank { "30" }} days after the badge, payment and " +
                                "identity approval are all in place, without the standard thresholds.",
                            color = BanterMuted, fontSize = 12.sp
                        )
                        Button(
                            enabled = !savingCriteria && workingId.isBlank(),
                            onClick = { saveCriteria() },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text(if (savingCriteria) "Saving..." else "Save Criteria") }
                    }
                }
            }
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Plan configuration", color = BanterText, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(value = permanentPrice, onValueChange = { permanentPrice = it }, label = { Text("Permanent one-time price (KSh)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Permanent plan enabled", color = BanterText)
                        Switch(checked = permanentEnabled, onCheckedChange = { permanentEnabled = it })
                    }
                    OutlinedTextField(value = inventoryLimit, onValueChange = { inventoryLimit = it.filter(Char::isDigit) }, label = { Text("Permanent inventory limit") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = monthlyPrice, onValueChange = { monthlyPrice = it }, label = { Text("Monthly price (KSh)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Monthly plan enabled", color = BanterText)
                        Switch(checked = monthlyEnabled, onCheckedChange = { monthlyEnabled = it })
                    }
                    Button(
                        enabled = workingId.isBlank(),
                        onClick = {
                            val permanent = permanentPrice.toDoubleOrNull()
                            val monthly = monthlyPrice.toDoubleOrNull()
                            val cap = inventoryLimit.toIntOrNull()
                            if (permanent == null || cap == null || (monthlyEnabled && monthly == null)) {
                                onMessage("Enter valid prices and inventory limits.")
                            } else {
                                runRpc("badge_admin_configure_plans", JSONObject()
                                    .put("p_permanent_price_kes", permanent)
                                    .put("p_permanent_enabled", permanentEnabled)
                                    .put("p_permanent_inventory_limit", cap)
                                    .put("p_monthly_price_kes", monthly ?: JSONObject.NULL)
                                    .put("p_monthly_enabled", monthlyEnabled),
                                    "Verification plan settings saved")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save plan settings") }
                    val permanentSold = summary.optInt("permanent_sold").coerceAtLeast(0)
                    val permanentReserved = summary.optInt("permanent_reserved").coerceAtLeast(0)
                    val permanentRemaining = summary.optInt("permanent_remaining").coerceAtLeast(0)
                    val permanentTotal = inventoryLimit.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val permanentCommitted = (permanentSold + permanentReserved).coerceAtMost(permanentTotal)
                    val permanentProgress = if (permanentTotal > 0) permanentCommitted.toFloat() / permanentTotal.toFloat() else 0f
                    Text("Permanent badge inventory", color = BanterText, fontWeight = FontWeight.Medium)
                    LinearProgressIndicator(
                        progress = permanentProgress,
                        modifier = Modifier.fillMaxWidth().height(9.dp),
                        color = BanterRed,
                        trackColor = BanterMuted.copy(alpha = 0.2f)
                    )
                    Text("$permanentSold sold • $permanentReserved reserved • $permanentRemaining remaining of $permanentTotal",
                        color = BanterMuted, fontSize = 12.sp)
                    if (permanentRemaining == 0) {
                        Text("Inventory exhausted — new permanent badge purchases must remain unavailable.",
                            color = BanterRed, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Review notes / reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)

            Text("Identity document review", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (applications.length() == 0) Text("No identity applications awaiting review.", color = BanterMuted)
            for (i in 0 until applications.length()) {
                val row = applications.optJSONObject(i) ?: continue
                val id = row.optString("id")
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("requested_plan").uppercase()}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Legal name: ${row.optString("legal_name")}\nUsername: @${row.optString("username")}\nSubmitted as: ${row.optString("display_name_at_submission")} (@${row.optString("username_at_submission")})\nDate of birth: ${row.optString("date_of_birth")}\nDocument: ${row.optString("id_document_type")}\nPaystack payer: ${row.optString("payment_name").ifBlank { "Not received yet" }}\nPayment name match: ${if (row.optBoolean("payment_name_match")) "Matched" else if (row.optString("payment_name").isNotBlank()) "Mismatch — manual confirmation may be required" else "Not yet received"}\nStatus: ${row.optString("status")}", color = BanterMuted, fontSize = 12.sp)
                        // Handle/ID check: a permanent handle never changes
                        // (approved account transfer excepted), so flag any
                        // mismatch for the reviewer before approving.
                        val handleReview = row.optJSONObject("handle_review")
                        val reviewFlags = handleReview?.optJSONArray("review_flags")
                        val flagText = buildString {
                            if (row.optString("requested_plan") == "permanent" ||
                                handleReview?.optBoolean("permanent_handle_lock") == true) {
                                append("Permanent badge: check the handle matches the ID — it never changes after approval (account transfer excepted).")
                            }
                            if (handleReview?.optBoolean("handle_differs_from_legal_name") == true) {
                                append(" ⚠ Handle differs from the legal name.")
                            }
                            if (handleReview?.optBoolean("username_changed_since_submission") == true) {
                                append(" ⚠ Username changed since submission.")
                            }
                            if (handleReview?.optBoolean("display_name_changed_since_submission") == true) {
                                append(" ⚠ Display name changed since submission.")
                            }
                            if (handleReview?.optBoolean("payment_name_mismatch") == true) {
                                append(" ⚠ Payment name mismatch.")
                            }
                            if (reviewFlags != null && reviewFlags.length() > 0 && isEmpty()) {
                                append("Review flags: " + (0 until reviewFlags.length()).joinToString(", ") { reviewFlags.optString(it) })
                            }
                        }
                        if (flagText.isNotBlank()) {
                            Text(flagText, color = BanterRed, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                        OutlinedButton(
                            enabled = workingId.isBlank(),
                            onClick = {
                                scope.launch {
                                    workingId = id
                                    try {
                                        val response = api.invokeEdgeFunction("badge-identity-storage", JSONObject()
                                            .put("action", "sign-download").put("object_key", row.optString("id_document_key")))
                                        val result = JSONObject(response.body)
                                        val url = result.optString("download_url")
                                        if (!response.ok || url.isBlank()) throw IllegalStateException(result.optString("error", "Could not open private identity document"))
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    } catch (e: Exception) {
                                        onMessage(e.message ?: "Could not open private identity document")
                                    } finally {
                                        workingId = ""
                                    }
                                }
                            }
                        ) { Text("Open private ID document") }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                enabled = workingId.isBlank() && row.optString("status") != "resubmission_required",
                                onClick = { runRpc("badge_admin_review_identity", JSONObject()
                                    .put("p_application_id", id).put("p_decision", "approved").put("p_notes", notes),
                                    "Identity approved", id) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Approve") }
                            OutlinedButton(
                                enabled = workingId.isBlank() && row.optString("status") != "resubmission_required",
                                onClick = { runRpc("badge_admin_review_identity", JSONObject()
                                    .put("p_application_id", id).put("p_decision", "resubmission_required").put("p_notes", notes),
                                    "Resubmission requested", id) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Request new ID") }
                            OutlinedButton(
                                enabled = workingId.isBlank() && row.optString("status") != "resubmission_required",
                                onClick = {
                                    scope.launch {
                                        workingId = id
                                        try {
                                            val response = api.invokeEdgeFunction("paystack-badge-webhook", JSONObject()
                                                .put("action", "admin_reject_and_refund")
                                                .put("application_id", id)
                                                .put("reason", notes))
                                            val result = runCatching { JSONObject(response.body) }.getOrNull()
                                            if (!response.ok || result?.optBoolean("success", false) != true) {
                                                throw IllegalStateException(result?.optString("error")?.takeIf { it.isNotBlank() }
                                                    ?: NativeSupabaseApi.extractErrorMessage(response.body, "Identity rejection and refund failed"))
                                            }
                                            val refundStatus = result.optString("refund_status", "not_required")
                                            onMessage(if (refundStatus == "not_required") "Identity rejected."
                                                else "Identity rejected. Refund status: $refundStatus.")
                                            refresh()
                                        } catch (e: Exception) {
                                            onMessage(e.message ?: "Identity rejection and refund failed.")
                                        } finally {
                                            workingId = ""
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Reject & refund") }
                        }
                    }
                }
            }

            Text("Payment identity confirmation", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (paymentIdentityReviews.length() == 0) Text("No paid orders are waiting for manual payment-identity confirmation.", color = BanterMuted)
            for (i in 0 until paymentIdentityReviews.length()) {
                val row = paymentIdentityReviews.optJSONObject(i) ?: continue
                val applicationId = row.optString("application_id")
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("plan").uppercase()} • KSh ${row.optDouble("amount_kes").toLong()}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("ID legal name: ${row.optString("legal_name")}\nPaystack payer name: ${row.optString("payment_name").ifBlank { "Not supplied" }}\nPayment identity match: ${row.optBoolean("payment_name_match")}", color = BanterMuted, fontSize = 12.sp)
                        OutlinedButton(enabled = workingId.isBlank(), onClick = {
                            scope.launch {
                                workingId = applicationId
                                try {
                                    val response = api.invokeEdgeFunction("badge-identity-storage", JSONObject()
                                        .put("action", "sign-download").put("object_key", row.optString("id_document_key")))
                                    val result = JSONObject(response.body)
                                    val url = result.optString("download_url")
                                    if (!response.ok || url.isBlank()) throw IllegalStateException(result.optString("error", "Could not open private identity document"))
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                } catch (e: Exception) {
                                    onMessage(e.message ?: "Could not open private identity document")
                                } finally {
                                    workingId = ""
                                }
                            }
                        }) { Text("Review identity document") }
                        Button(enabled = workingId.isBlank() && notes.isNotBlank(), onClick = {
                            runRpc("badge_admin_confirm_payment_identity", JSONObject()
                                .put("p_application_id", applicationId).put("p_notes", notes),
                                "Payment identity confirmed and badge activated", applicationId)
                        }, modifier = Modifier.fillMaxWidth()) { Text("Confirm payment identity") }
                    }
                }
            }


            Text(
                "Verified badge holders (${holders.length()})",
                color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.onGloballyPositioned { holdersOffsetY = it.positionInParent().y.toInt() }
            )
            if (holdersError.isNotBlank()) Text(holdersError, color = BanterRed, fontSize = 12.sp)
            if (holders.length() == 0) Text("No verified users yet.", color = BanterMuted)
            for (i in 0 until holders.length()) {
                val row = holders.optJSONObject(i) ?: continue
                val holderId = row.optString("user_id")
                val sourceLabel = when (row.optString("source")) {
                    "purchased" -> "Purchased"
                    "admin_granted" -> "Admin-granted"
                    else -> "Manually verified"
                }
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${row.optString("display_name").takeIf { it.isNotBlank() && it != "null" } ?: row.optString("username", "Creator")} • ${row.optString("entitlement_type").uppercase()}", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Text("@${row.optString("username")} • $sourceLabel • Since ${row.optString("granted_at").take(10)}${if (row.optBoolean("is_active", true)) "" else " • Expired"}", color = BanterMuted, fontSize = 11.sp)
                        OutlinedButton(
                            enabled = workingId.isBlank() && holderId.isNotBlank(),
                            onClick = { pendingRemove = row },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(
                                if (workingId == "remove:$holderId") "Removing…" else "Remove verification",
                                color = BanterRed, fontSize = 12.sp, fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Text("Manually grant verification", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Search by name or username and grant the standard verified badge. Monthly and permanent badges are purchase tiers and are not granted here.", color = BanterMuted, fontSize = 12.sp)
                    OutlinedTextField(
                        value = grantQuery,
                        onValueChange = { grantQuery = it },
                        label = { Text("Search users") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = !grantSearching && workingId.isBlank(),
                        onClick = { searchProfiles(grantQuery) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(if (grantSearching) "Searching…" else "Search") }
                    if (grantError.isNotBlank()) Text(grantError, color = BanterRed, fontSize = 12.sp)
                    if (!grantSearching && grantQuery.trim().length >= 2 && grantResults.length() == 0 && grantError.isBlank()) {
                        Text("No users match that search.", color = BanterMuted, fontSize = 12.sp)
                    }
                    for (i in 0 until grantResults.length()) {
                        val row = grantResults.optJSONObject(i) ?: continue
                        val userId = row.optString("user_id")
                        val alreadyVerified = userId in holderUserIds || row.optBoolean("is_verified")
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(row.optString("display_name").ifBlank { row.optString("username", "Creator") }, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                Text("@${row.optString("username")}${if (alreadyVerified) " • Verified" else ""}", color = BanterMuted, fontSize = 11.sp)
                            }
                            OutlinedButton(
                                enabled = workingId.isBlank() && userId.isNotBlank() && !alreadyVerified,
                                onClick = { setVerificationBadge(userId, grant = true, label = "@${row.optString("username")}") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    when {
                                        workingId == "grant:$userId" -> "Granting…"
                                        alreadyVerified -> "Verified"
                                        else -> "Grant"
                                    },
                                    color = BanterText, fontSize = 12.sp, fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }

            Text("Badge buyers (${buyers.length()})", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (buyers.length() == 0) Text("No badge buyers yet. Paid permanent and monthly buyers will appear here.", color = BanterMuted)
            for (i in 0 until buyers.length()) {
                val row = buyers.optJSONObject(i) ?: continue
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("plan").uppercase()} • KSh ${row.optDouble("amount_kes").toLong()}", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Text("@${row.optString("username")} • ${row.optString("status")} • Paid ${row.optString("paid_at").take(10)} • ${if (row.optBoolean("badge_active")) "Badge active" else "Awaiting identity approval"}", color = BanterMuted, fontSize = 11.sp)
                    }
                }
            }

            Text("Recent badge payments", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (payments.length() == 0) Text("No badge payment records yet.", color = BanterMuted)
            for (i in 0 until payments.length()) {
                val row = payments.optJSONObject(i) ?: continue
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${row.optString("username", "Creator")} • KSh ${row.optDouble("amount_kes").toLong()} • ${row.optString("status")}", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Text("Paid: ${row.optString("paid_at")} • Reference: ${row.optString("paystack_reference")}", color = BanterMuted, fontSize = 11.sp)
                    }
                }
            }
            Text("Recent badge refunds", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (refunds.length() == 0) Text("No badge refund records.", color = BanterMuted)
            for (i in 0 until refunds.length()) {
                val row = refunds.optJSONObject(i) ?: continue
                Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${row.optString("username", "Creator")} • KSh ${row.optDouble("amount_kes").toLong()} • ${row.optString("status")}", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        Text("Reason: ${row.optString("reason")} • Reference: ${row.optString("paystack_refund_reference")}", color = BanterMuted, fontSize = 11.sp)
                    }
                }
            }

            Text("Permanent creator 30-day assessments", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (onboarding.length() == 0) Text("No submitted permanent creator assessments.", color = BanterMuted)
            for (i in 0 until onboarding.length()) {
                val row = onboarding.optJSONObject(i) ?: continue
                if (row.optString("status") !in listOf("submitted", "under_review")) continue
                val id = row.optString("id")
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("status").uppercase()}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Assessment ends: ${row.optString("ends_at")}\nOriginal content: ${row.optBoolean("original_content_declared")} • Watermark-free: ${row.optBoolean("watermark_free_declared")} • AI-generated declared: ${row.optBoolean("ai_generated_content_declared")}\nAI details: ${row.optString("ai_content_details")}", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = workingId.isBlank(), onClick = { runRpc("badge_admin_complete_onboarding", JSONObject()
                                .put("p_review_id", id).put("p_decision", "completed").put("p_notes", notes),
                                "Permanent creator assessment completed", id) }, modifier = Modifier.weight(1f)) { Text("Complete assessment") }
                            OutlinedButton(enabled = workingId.isBlank(), onClick = { runRpc("badge_admin_complete_onboarding", JSONObject()
                                .put("p_review_id", id).put("p_decision", "rejected").put("p_notes", notes),
                                "Assessment rejected", id) }, modifier = Modifier.weight(1f)) { Text("Reject") }
                        }
                    }
                }
            }

            Text("Monetization applications", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (monetization.length() == 0) Text("No monetization applications awaiting review.", color = BanterMuted)
            for (i in 0 until monetization.length()) {
                val row = monetization.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val metrics = row.optJSONObject("eligibility_snapshot") ?: JSONObject()
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("pathway")}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Organic views / 90d: ${metrics.optLong("organic_views_90d")}\nLifetime followers: ${metrics.optLong("lifetime_followers")}\nSubscribers / 90d: ${metrics.optLong("subscribers_90d")}\nStatus: ${row.optString("status")}", color = BanterMuted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = workingId.isBlank(), onClick = { runRpc("badge_admin_review_monetization_application", JSONObject()
                                .put("p_application_id", id).put("p_decision", "approved").put("p_notes", notes),
                                "Monetization approved", id) }, modifier = Modifier.weight(1f)) { Text("Approve") }
                            OutlinedButton(enabled = workingId.isBlank(), onClick = { runRpc("badge_admin_review_monetization_application", JSONObject()
                                .put("p_application_id", id).put("p_decision", "rejected").put("p_notes", notes),
                                "Monetization rejected", id) }, modifier = Modifier.weight(1f)) { Text("Reject") }
                        }
                    }
                }
            }

            Text("Recent creator content declarations", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (contentDeclarations.length() == 0) Text("No creator content declarations found.", color = BanterMuted)
            for (i in 0 until contentDeclarations.length()) {
                val row = contentDeclarations.optJSONObject(i) ?: continue
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${row.optString("display_name", row.optString("username", "Creator"))} • ${row.optString("post_type").uppercase()} • ${row.optString("content_origin").replace('_', ' ')}", color = BanterText, fontWeight = FontWeight.SemiBold)
                        Text("Rights: ${row.optString("rights_basis").replace('_', ' ')} • Ownership confirmed: ${row.optBoolean("ownership_confirmed")} • Watermark-free: ${row.optBoolean("watermark_free_confirmed")}\nAI details: ${row.optString("ai_details").ifBlank { "None declared" }}\nRights details: ${row.optString("rights_details").ifBlank { "Creator-owned" }}\nPost: ${row.optString("post_id")} • ${row.optString("declared_at")}", color = BanterMuted, fontSize = 11.sp)
                        if (row.optString("caption").isNotBlank()) Text(row.optString("caption"), color = BanterMuted, fontSize = 12.sp)
                    }
                }
            }

            Text("Orders: ${orders.length()} • Payments: ${payments.length()} • Refunds: ${refunds.length()}", color = BanterMuted, fontSize = 12.sp)
            Text("Pending identity: ${summary.optInt("pending_identity_reviews")} • Payment identity: ${summary.optInt("pending_payment_identity_reviews")} • Monetization: ${summary.optInt("pending_monetization_reviews")} • Refunds pending/failed: ${summary.optInt("refunds_pending")}/${summary.optInt("refunds_failed")}", color = BanterMuted, fontSize = 12.sp)
            OutlinedButton(onClick = { refresh() }, enabled = workingId.isBlank(), modifier = Modifier.fillMaxWidth()) { Text("Refresh verification management") }
        }
    }
}
