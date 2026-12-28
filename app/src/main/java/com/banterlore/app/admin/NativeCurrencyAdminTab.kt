package com.banterlore.app.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.banterlore.app.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

@Composable
fun NativeCurrencyAdminTab(
    repository: SupabaseAdminRepository,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(JSONObject()) }
    var loading by remember { mutableStateOf(true) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var pendingAction by remember { mutableStateOf<(suspend () -> Result<JSONObject>)?>(null) }
    var currencyCode by remember { mutableStateOf("KES") }
    var referenceRate by remember { mutableStateOf("130.020044") }
    var configuredRate by remember { mutableStateOf("131") }
    var source by remember { mutableStateOf("ExchangeRate-API open.er-api.com/v6/latest/USD") }
    var effectiveAt by remember { mutableStateOf(Instant.now().toString()) }
    var reason by remember { mutableStateOf("") }
    var countryCode by remember { mutableStateOf("KE") }
    var minimumCurrency by remember { mutableStateOf("KES") }
    var minimumAmount by remember { mutableStateOf("1300") }
    var payoutEnabled by remember { mutableStateOf(false) }
    var minimumReason by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            loading = true
            repository.loadCurrencyConfiguration().fold(
                onSuccess = { snapshot = it },
                onFailure = { onMessage(it.message ?: "Currency configuration unavailable") }
            )
            loading = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    if (confirmation != null) {
        AlertDialog(
            onDismissRequest = { confirmation = null; pendingAction = null },
            title = { Text("Confirm finance change") },
            text = { Text(confirmation.orEmpty()) },
            confirmButton = {
                Button(onClick = {
                    val action = pendingAction
                    confirmation = null
                    pendingAction = null
                    if (action != null) scope.launch {
                        action().fold(
                            onSuccess = { onMessage("Financial configuration updated"); reason = ""; minimumReason = ""; reload() },
                            onFailure = { onMessage(it.message ?: "Financial change failed") }
                        )
                    }
                }) { Text("Confirm change") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null; pendingAction = null }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Currency & Exchange Rates", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text("USD is the accounting reference. Historical rate versions are retained; new rates apply only from their effective time.", color = BanterMuted, fontSize = 12.sp)
                    Text("Rates requiring review: ${snapshot.optInt("rates_requiring_review", 0)}", color = Color(0xFFE0A12B), fontWeight = FontWeight.Medium)
                    OutlinedButton(onClick = { reload() }, modifier = Modifier.fillMaxWidth()) { Text(if (loading) "Refreshing…" else "Refresh currency data") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Create or schedule an exchange-rate version", color = BanterText, fontWeight = FontWeight.Medium)
                    OutlinedTextField(currencyCode, { currencyCode = it.uppercase().take(3) }, label = { Text("ISO currency code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(referenceRate, { referenceRate = it }, label = { Text("Verified reference rate (1 USD =)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(configuredRate, { configuredRate = it }, label = { Text("Banterlore configured rate") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(source, { source = it }, label = { Text("Rate source") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(effectiveAt, { effectiveAt = it }, label = { Text("Effective timestamp (ISO 8601)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(reason, { reason = it }, label = { Text("Mandatory change reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(
                        enabled = !loading && currencyCode.length == 3 && referenceRate.toBigDecimalOrNull() != null &&
                            configuredRate.toBigDecimalOrNull() != null && source.isNotBlank() && reason.trim().length >= 8,
                        onClick = {
                            pendingAction = {
                                repository.updateExchangeRate(currencyCode, referenceRate, configuredRate, source, effectiveAt, reason)
                            }
                            confirmation = "Create a new immutable $currencyCode rate version? This change will be audited and take effect at the timestamp shown."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Confirm exchange-rate change") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Country withdrawal minimum", color = BanterText, fontWeight = FontWeight.Medium)
                    OutlinedTextField(countryCode, { countryCode = it.uppercase().take(2) }, label = { Text("Country ISO code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(minimumCurrency, { minimumCurrency = it.uppercase().take(3) }, label = { Text("Payout currency") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(minimumAmount, { minimumAmount = it }, label = { Text("Minimum withdrawal in local currency") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Payouts enabled for this country", color = BanterText, modifier = Modifier.weight(1f), fontSize = 12.sp)
                        Switch(checked = payoutEnabled, onCheckedChange = { payoutEnabled = it })
                    }
                    OutlinedTextField(minimumReason, { minimumReason = it }, label = { Text("Mandatory change reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(
                        enabled = countryCode.length == 2 && minimumCurrency.length == 3 &&
                            minimumAmount.toBigDecimalOrNull() != null && minimumReason.trim().length >= 8,
                        onClick = {
                            pendingAction = {
                                repository.updateWithdrawalMinimum(countryCode, minimumCurrency, minimumAmount, payoutEnabled, minimumReason)
                            }
                            confirmation = "Update the minimum withdrawal and payout availability for $countryCode? This is a financial setting and will be audited."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Confirm country payout settings") }
                }
            }
        }
        item { Text("Supported currency rates", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(currencyRows(snapshot), key = { it.optString("currency_code") }) { row ->
            val code = row.optString("currency_code")
            Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row {
                        Text("$code · ${row.optString("symbol")}", color = BanterText, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text(if (row.optBoolean("active")) "ACTIVE" else "INACTIVE",
                            color = if (row.optBoolean("active")) Color(0xFF2EAD68) else BanterMuted, fontSize = 10.sp)
                    }
                    Text("Reference: ${row.optString("reference_rate", "Rate pending")}  |  Configured: ${row.optString("configured_rate", "—")}", color = BanterMuted, fontSize = 11.sp)
                    Text("Adjustment: ${row.optString("adjustment_percent", "—")}% · ${row.optString("rate_status")}", color = BanterMuted, fontSize = 10.sp)
                    Text("Effective: ${row.optString("effective_at", "Not configured")}", color = BanterMuted, fontSize = 10.sp)
                    Text("Source: ${row.optString("source", "Needs review")}", color = BanterMuted, fontSize = 10.sp)
                    TextButton(onClick = {
                        currencyCode = code
                        referenceRate = row.optString("reference_rate", "")
                        configuredRate = row.optString("configured_rate", "")
                        source = row.optString("source", source)
                    }) { Text("Load into editor") }
                }
            }
        }
        item { Text("Historical exchange-rate versions", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(rateHistory(snapshot), key = { it.optString("id") }) { row ->
            Text(
                "${row.optString("currency_code")} · ${row.optString("configured_rate")} (reference ${row.optString("reference_rate")}) · ${row.optString("effective_at")} · ${row.optString("change_reason")}",
                color = BanterMuted, fontSize = 11.sp
            )
        }
    }
}

private fun currencyRows(snapshot: JSONObject): List<JSONObject> {
    val array = snapshot.optJSONArray("currencies") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
private fun rateHistory(snapshot: JSONObject): List<JSONObject> {
    val array = snapshot.optJSONArray("rate_history") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
