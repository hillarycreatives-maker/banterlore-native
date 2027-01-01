package com.banterlore.app.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
    // Editor code is separate from the add-currency code: sharing one state
    // meant Load / typing in one card silently rewrote the other.
    var editorCurrencyCode by remember { mutableStateOf("KES") }
    var newCurrencyCode by remember { mutableStateOf("") }
    var adjustmentPercent by remember { mutableStateOf("0.7536961") }
    var search by remember { mutableStateOf("") }
    var selectedCountryName by remember { mutableStateOf("Kenya") }
    var selectedCurrencyName by remember { mutableStateOf("Kenyan Shilling") }
    var editorNotice by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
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
    var currencyName by remember { mutableStateOf("") }
    var currencySymbol by remember { mutableStateOf("") }
    var minorUnits by remember { mutableStateOf("2") }
    var addCurrencyReason by remember { mutableStateOf("") }
    var mappingCountry by remember { mutableStateOf("KE") }
    var mappingCurrency by remember { mutableStateOf("KES") }
    var mappingReason by remember { mutableStateOf("") }
    var statusReason by remember { mutableStateOf("") }
    var policyLock by remember { mutableStateOf(true) }
    var policyMinimumUsd by remember { mutableStateOf("10") }
    var policyReason by remember { mutableStateOf("") }

    fun reload() {
        scope.launch {
            loading = true
            repository.loadCurrencyConfiguration().fold(
                onSuccess = {
                    snapshot = it
                    val policy = it.optJSONObject("financial_policy")
                    if (policy != null) {
                        policyLock = policy.optBoolean("universal_withdrawal_lock", true)
                        policyMinimumUsd = policy.optString("minimum_withdrawal_usd", "10")
                    }
                },
                onFailure = { onMessage(it.message ?: "Currency configuration unavailable") }
            )
            loading = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    // Fixed item order above the lists: 0 header, 1 policy, 2 add currency,
    // 3 country mapping, 4 rate editor, 5 withdrawal minimum, 6 country search.
    fun scrollToItem(index: Int) { scope.launch { listState.animateScrollToItem(index) } }

    fun loadIntoEditor(country: JSONObject?, currency: JSONObject?) {
        val code = currency?.optString("currency_code")?.takeIf { it.isNotBlank() }
            ?: country?.optString("currency_code").orEmpty()
        if (code.isBlank()) {
            onMessage("No currency is configured for this country yet")
            return
        }
        editorCurrencyCode = code.uppercase()
        referenceRate = cleanValue(currency?.optString("reference_rate")) ?: referenceRate
        configuredRate = cleanValue(currency?.optString("configured_rate")) ?: configuredRate
        adjustmentPercent = cleanValue(currency?.optString("adjustment_percent")) ?: "0"
        source = cleanValue(currency?.optString("source")) ?: source
        effectiveAt = Instant.now().toString()
        selectedCountryName = country?.let { displayCountryName(it) }.orEmpty()
        selectedCurrencyName = displayCurrencyName(code, currency?.optString("currency_name").orEmpty())
        if (country != null) {
            val cc = country.optString("country_code").uppercase()
            mappingCountry = cc
            mappingCurrency = editorCurrencyCode
            countryCode = cc
            minimumCurrency = editorCurrencyCode
            minimumAmount = cleanValue(country.optString("minimum_withdrawal")) ?: "0"
            payoutEnabled = country.optBoolean("payout_enabled")
        }
        val label = listOf(selectedCountryName, "$selectedCurrencyName ($editorCurrencyCode)")
            .filter { it.isNotBlank() }.joinToString(" · ")
        editorNotice = "Loaded $label into the editor — rate $configuredRate per USD, adjustment $adjustmentPercent%."
        onMessage(editorNotice.orEmpty())
        scrollToItem(4)
    }

    val currencies = remember(snapshot) { currencyRows(snapshot) }
    val currencyByCode = remember(currencies) {
        currencies.associateBy { it.optString("currency_code").uppercase() }
    }
    val allCountries = remember(snapshot) { allCountryRows(snapshot) }
    val visibleCountries = remember(allCountries, search, currencyByCode) {
        val q = search.trim().lowercase()
        if (q.isBlank()) allCountries else allCountries.filter { row ->
            val code = row.optString("currency_code")
            listOf(
                displayCountryName(row), row.optString("country_code"),
                displayCurrencyName(code, currencyByCode[code.uppercase()]?.optString("currency_name").orEmpty()),
                code
            ).any { it.lowercase().contains(q) }
        }
    }
    val referenceValue = referenceRate.toDoubleOrNull()
    val configuredValue = configuredRate.toDoubleOrNull()
    val adjustmentValue = adjustmentPercent.toDoubleOrNull()
    val adjustmentValid = adjustmentValue != null && adjustmentValue in -50.0..50.0
    val adjustedPreview = if (referenceValue != null && referenceValue > 0 && adjustmentValid)
        referenceValue * (1 + adjustmentValue!! / 100.0) else null
    val editorActive = currencyByCode[editorCurrencyCode.uppercase()]?.optBoolean("active") ?: false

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
                            onSuccess = { onMessage("Financial configuration updated"); reason = ""; minimumReason = ""; statusReason = ""; editorNotice = "Saved. Reloaded the latest rates — your loaded editor values are kept."; reload() },
                            onFailure = { onMessage(it.message ?: "Financial change failed") }
                        )
                    }
                }) { Text("Confirm change") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null; pendingAction = null }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        state = listState,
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
                    Text("Enabled payout countries: ${snapshot.optInt("supported_payout_countries", 0)}", color = BanterMuted, fontSize = 11.sp)
                    OutlinedButton(onClick = { reload() }, modifier = Modifier.fillMaxWidth()) { Text(if (loading) "Refreshing…" else "Refresh currency data") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Global financial policy", color = BanterText, fontWeight = FontWeight.Medium)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Hold all creator earnings until monetization unlocks", color = BanterText, modifier = Modifier.weight(1f), fontSize = 12.sp)
                        Switch(checked = policyLock, onCheckedChange = { policyLock = it })
                    }
                    OutlinedTextField(policyMinimumUsd, { policyMinimumUsd = it }, label = { Text("Global minimum (USD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(policyReason, { policyReason = it }, label = { Text("Mandatory policy change reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(enabled = (policyMinimumUsd.toDoubleOrNull()?.let { it > 0 } == true) && policyReason.trim().length >= 8,
                        onClick = {
                            pendingAction = { repository.updateFinancialPolicy(policyLock, policyMinimumUsd, policyReason) }
                            confirmation = "Apply the global withdrawal lock and USD minimum policy? This affects all creator withdrawals."
                        }, modifier = Modifier.fillMaxWidth()) { Text("Confirm global financial policy") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add supported currency", color = BanterText, fontWeight = FontWeight.Medium)
                    OutlinedTextField(newCurrencyCode, { newCurrencyCode = it.uppercase().take(3) }, label = { Text("ISO 4217 code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(currencyName, { currencyName = it }, label = { Text("Currency name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(currencySymbol, { currencySymbol = it }, label = { Text("Currency symbol") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(minorUnits, { minorUnits = it.filter(Char::isDigit).take(1) }, label = { Text("Minor units (0–4)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(addCurrencyReason, { addCurrencyReason = it }, label = { Text("Mandatory reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(enabled = newCurrencyCode.length == 3 && currencyName.trim().length >= 2 && currencySymbol.isNotBlank() &&
                        minorUnits.toIntOrNull()?.let { it in 0..4 } == true && addCurrencyReason.trim().length >= 8,
                        onClick = {
                            pendingAction = { repository.addSupportedCurrency(newCurrencyCode, currencyName, currencySymbol, minorUnits.toInt(), addCurrencyReason) }
                            confirmation = "Add or update $newCurrencyCode in the supported currency catalog? A verified exchange rate will still be required before it can be used for payouts."
                        }, modifier = Modifier.fillMaxWidth()) { Text("Confirm currency catalog change") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add supported country mapping", color = BanterText, fontWeight = FontWeight.Medium)
                    OutlinedTextField(mappingCountry, { mappingCountry = it.uppercase().take(2) }, label = { Text("ISO country code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(mappingCurrency, { mappingCurrency = it.uppercase().take(3) }, label = { Text("Existing active currency code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(mappingReason, { mappingReason = it }, label = { Text("Mandatory reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(enabled = mappingCountry.length == 2 && mappingCurrency.length == 3 && mappingReason.trim().length >= 8,
                        onClick = {
                            pendingAction = { repository.addSupportedCountry(mappingCountry, mappingCurrency, mappingReason) }
                            confirmation = "Add or update the $mappingCountry country-to-currency mapping? This does not enable payouts automatically."
                        }, modifier = Modifier.fillMaxWidth()) { Text("Confirm country mapping") }
                }
            }
        }
        item {
            Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Create or schedule an exchange-rate version", color = BanterText, fontWeight = FontWeight.Medium)
                    Text(
                        listOf(selectedCountryName, "$selectedCurrencyName ($editorCurrencyCode)")
                            .filter { it.isNotBlank() }.joinToString(" · ") +
                            if (editorActive) " · ACTIVE" else " · INACTIVE",
                        color = BanterMuted, fontSize = 12.sp
                    )
                    editorNotice?.let { Text(it, color = Color(0xFF2EAD68), fontSize = 12.sp) }
                    OutlinedTextField(editorCurrencyCode, {
                        editorCurrencyCode = it.uppercase().take(3)
                        selectedCurrencyName = displayCurrencyName(editorCurrencyCode,
                            currencyByCode[editorCurrencyCode]?.optString("currency_name").orEmpty())
                    }, label = { Text("ISO currency code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(referenceRate, { referenceRate = it }, label = { Text("Verified reference rate (1 USD =)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(configuredRate, { configuredRate = it }, label = { Text("Banterlore configured rate") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(adjustmentPercent, { adjustmentPercent = it }, label = { Text("Adjustment % (-50 to 50, super admin)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    Text(
                        when {
                            adjustmentValue == null -> "Adjustment must be a number between -50 and 50."
                            !adjustmentValid -> "Adjustment is out of bounds: enter -50 to 50."
                            adjustedPreview != null -> "Saving the adjustment sets the configured rate to ${formatRate(adjustedPreview)} $editorCurrencyCode per USD (reference × (1 + adjustment/100)) and survives daily auto-refresh."
                            else -> "Enter a valid reference rate above 0 to preview the adjusted rate."
                        },
                        color = if (adjustmentValid) BanterMuted else Color(0xFFE0A12B), fontSize = 11.sp
                    )
                    OutlinedTextField(source, { source = it }, label = { Text("Rate source") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(effectiveAt, { effectiveAt = it }, label = { Text("Effective timestamp (ISO 8601)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(reason, { reason = it }, label = { Text("Mandatory change reason") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Button(
                        enabled = !loading && editorCurrencyCode.length == 3 &&
                            referenceValue != null && referenceValue > 0 &&
                            configuredValue != null && configuredValue > 0 &&
                            source.isNotBlank() && reason.trim().length >= 8,
                        onClick = {
                            pendingAction = {
                                repository.updateExchangeRate(editorCurrencyCode, referenceRate, configuredRate, source, effectiveAt, reason)
                            }
                            confirmation = "Create a new immutable $editorCurrencyCode rate version at $configuredRate per USD? This change will be audited and take effect at the timestamp shown."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Confirm exchange-rate change") }
                    OutlinedButton(
                        enabled = !loading && editorCurrencyCode.length == 3 && adjustmentValid && reason.trim().length >= 8,
                        onClick = {
                            pendingAction = { repository.adjustExchangeRate(editorCurrencyCode, adjustmentPercent, reason) }
                            confirmation = "Save a $adjustmentPercent% adjustment for $selectedCurrencyName ($editorCurrencyCode)? Configured rate becomes ${adjustedPreview?.let { formatRate(it) } ?: "—"} per USD. Super-admin only; audited and preserved across auto-refresh."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save adjustment %") }
                    OutlinedTextField(statusReason, { statusReason = it }, label = { Text("Reason for currency activation changes") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2)
                    OutlinedButton(
                        enabled = !loading && editorCurrencyCode.length == 3 && statusReason.trim().length >= 8 &&
                            !(editorActive && editorCurrencyCode in setOf("USD", "KES")),
                        onClick = {
                            val activate = !editorActive
                            pendingAction = { repository.setCurrencyActive(editorCurrencyCode, activate, statusReason) }
                            confirmation = "${if (activate) "Activate" else "Deactivate"} $selectedCurrencyName ($editorCurrencyCode)? Existing historical rate records will be retained."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (editorActive) "Deactivate $editorCurrencyCode" else "Activate $editorCurrencyCode") }
                    if (editorActive && editorCurrencyCode in setOf("USD", "KES")) {
                        Text("USD (accounting reference) and KES (source conversion currency) cannot be deactivated.", color = BanterMuted, fontSize = 11.sp)
                    }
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
                            (minimumAmount.toDoubleOrNull()?.let { it >= 0 } == true) && minimumReason.trim().length >= 8,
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
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Countries, currencies and exchange rates", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                OutlinedTextField(search, { search = it }, label = { Text("Search country or currency") },
                    placeholder = { Text("e.g. Kenya, Shilling, KES") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("${visibleCountries.size} of ${allCountries.size} countries · Load scrolls to the editor with the rate and adjustment prefilled.",
                    color = BanterMuted, fontSize = 11.sp)
            }
        }
        if (visibleCountries.isEmpty()) {
            item { Text("No country or currency matches \"$search\".", color = BanterMuted, fontSize = 12.sp) }
        }
        items(visibleCountries, key = { it.optString("country_code") }) { row ->
            val countryCodeRow = row.optString("country_code").uppercase()
            val code = row.optString("currency_code").uppercase()
            val currency = currencyByCode[code]
            val countryLabel = displayCountryName(row)
            val currencyLabel = displayCurrencyName(code, currency?.optString("currency_name").orEmpty())
            val symbol = currency?.optString("symbol").orEmpty()
            val configured = cleanValue(currency?.optString("configured_rate"))
            val reference = cleanValue(currency?.optString("reference_rate"))
            val adjustment = cleanValue(currency?.optString("adjustment_percent"))
            val active = currency?.optBoolean("active") ?: false
            Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("${countryFlag(countryCodeRow)}  $countryLabel", color = BanterText, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text(
                            when { currency == null -> "NOT CONFIGURED"; active -> "ACTIVE"; else -> "INACTIVE" },
                            color = if (active) Color(0xFF2EAD68) else BanterMuted, fontSize = 10.sp
                        )
                    }
                    Text(
                        if (code.isBlank()) "Currency: Not configured"
                        else "$currencyLabel · $code" + if (symbol.isNotBlank() && symbol != code) " · $symbol" else "",
                        color = BanterMuted, fontSize = 12.sp
                    )
                    Text(
                        "Exchange rate: ${configured ?: "Rate not configured"}${if (configured != null) " $code per USD" else ""}" +
                            " · Reference: ${reference ?: "—"} · Adjustment: ${adjustment ?: "—"}%",
                        color = BanterMuted, fontSize = 11.sp
                    )
                    Text(
                        "${if (row.optBoolean("supported")) "Supported" else "Not supported"} · Payouts ${if (row.optBoolean("payout_enabled")) "enabled" else "disabled"}" +
                            " · ${currency?.optString("rate_status").orEmpty()}",
                        color = BanterMuted, fontSize = 10.sp
                    )
                    Row {
                        TextButton(onClick = { loadIntoEditor(row, currency) }) { Text("Load into editor") }
                        TextButton(onClick = {
                            loadIntoEditor(row, currency)
                            editorNotice = "Loaded $countryLabel into the country payout settings."
                            onMessage(editorNotice.orEmpty())
                            scrollToItem(5)
                        }) { Text("Edit country") }
                        TextButton(
                            enabled = currency != null && !(active && code in setOf("USD", "KES")),
                            onClick = {
                                if (statusReason.trim().length < 8) {
                                    loadIntoEditor(row, currency)
                                    editorNotice = "Enter a reason for the activation change in the editor, then tap ${if (active) "Deactivate" else "Activate"} $code."
                                    onMessage(editorNotice.orEmpty())
                                } else {
                                    val activate = !active
                                    pendingAction = { repository.setCurrencyActive(code, activate, statusReason) }
                                    confirmation = "${if (activate) "Activate" else "Deactivate"} $currencyLabel ($code) for $countryLabel and every country using it? Existing historical rate records will be retained."
                                }
                            }
                        ) { Text(if (active) "Deactivate" else "Activate") }
                    }
                }
            }
        }
        item { Text("Supported currency rates", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(currencies, key = { it.optString("currency_code") }) { row ->
            val code = row.optString("currency_code")
            Surface(color = BanterSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row {
                        Text(
                            "${displayCurrencyName(code, row.optString("currency_name"))} · $code" +
                                row.optString("symbol").takeIf { it.isNotBlank() && it != code }?.let { " · $it" }.orEmpty(),
                            color = BanterText, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
                        )
                        Text(if (row.optBoolean("active")) "ACTIVE" else "INACTIVE",
                            color = if (row.optBoolean("active")) Color(0xFF2EAD68) else BanterMuted, fontSize = 10.sp)
                    }
                    Text("Reference: ${row.optString("reference_rate", "Rate pending")}  |  Configured: ${row.optString("configured_rate", "—")}", color = BanterMuted, fontSize = 11.sp)
                    Text("Adjustment: ${row.optString("adjustment_percent", "—")}% · ${row.optString("rate_status")}", color = BanterMuted, fontSize = 10.sp)
                    Text("Effective: ${row.optString("effective_at", "Not configured")}", color = BanterMuted, fontSize = 10.sp)
                    Text("Source: ${row.optString("source", "Needs review")}", color = BanterMuted, fontSize = 10.sp)
                    Text("Last changed by: ${row.optString("updated_by", "System / initial preload")}", color = BanterMuted, fontSize = 10.sp)
                    Row {
                        TextButton(onClick = { loadIntoEditor(null, row) }) { Text("Load into editor") }
                        TextButton(enabled = code !in setOf("USD", "KES") || !row.optBoolean("active"),
                            onClick = {
                                if (statusReason.trim().length < 8) {
                                    loadIntoEditor(null, row)
                                    editorNotice = "Enter a reason for the activation change in the editor, then tap ${if (row.optBoolean("active")) "Deactivate" else "Activate"} $code."
                                    onMessage(editorNotice.orEmpty())
                                } else {
                                    val activate = !row.optBoolean("active")
                                    pendingAction = { repository.setCurrencyActive(code, activate, statusReason) }
                                    confirmation = "${if (activate) "Activate" else "Deactivate"} ${displayCurrencyName(code, row.optString("currency_name"))} ($code)? Existing historical rate records will be retained."
                                }
                            }) { Text(if (row.optBoolean("active")) "Deactivate" else "Activate") }
                    }
                }
            }
        }
        item { Text("Historical exchange-rate versions", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(rateHistory(snapshot), key = { it.optString("id") }) { row ->
            Text(
                "${row.optString("currency_code")} · ${row.optString("configured_rate")} (reference ${row.optString("reference_rate")}) · ${row.optString("effective_at")} · ${row.optString("change_reason")} · by ${row.optString("created_by", "system")}",
                color = BanterMuted, fontSize = 11.sp
            )
        }
        item { Text("Currency conversion activity", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(conversionRows(snapshot), key = { it.optString("currency_code") }) { row ->
            Text("${row.optString("currency_code")} · ${row.optString("transaction_count")} ledger conversions · last ${row.optString("last_conversion_at", "—")}",
                color = BanterMuted, fontSize = 11.sp)
        }
        item { Text("Withdrawal activity", color = BanterText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        items(withdrawalRows(snapshot), key = { it.optString("currency_code") }) { row ->
            Text("${row.optString("currency_code")} · ${row.optString("request_count")} requests · pending ${row.optString("pending_amount")} · last ${row.optString("last_request_at", "—")}",
                color = BanterMuted, fontSize = 11.sp)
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
private fun countryRows(snapshot: JSONObject): List<JSONObject> {
    val array = snapshot.optJSONArray("country_mappings") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
private fun allCountryRows(snapshot: JSONObject): List<JSONObject> {
    val mapped = countryRows(snapshot).associateBy { it.optString("country_code").uppercase() }
    return Locale.getISOCountries().map { code ->
        mapped[code] ?: JSONObject().put("country_code", code)
            .put("currency_code", runCatching { java.util.Currency.getInstance(Locale("", code)).currencyCode }.getOrDefault(""))
            .put("supported", false).put("payout_enabled", false)
    }.sortedBy { displayCountryName(it) }
}
private fun countryName(code: String): String = Locale("", code).getDisplayCountry(Locale.getDefault()).ifBlank { code }
private fun currencyName(code: String): String = if (code.isBlank()) "Currency not configured" else
    runCatching { java.util.Currency.getInstance(code).getDisplayName(Locale.getDefault()) }.getOrDefault(code)
/** Server name wins; a name equal to its code is the old seed bug, so derive it. */
private fun displayCountryName(row: JSONObject): String {
    val code = row.optString("country_code").uppercase()
    val server = row.optString("country_name").trim()
    return if (server.isNotBlank() && server != code && server != "null") server else countryName(code)
}
private fun displayCurrencyName(code: String, serverName: String): String {
    val cleanCode = code.uppercase()
    val server = serverName.trim()
    return if (server.isNotBlank() && server != cleanCode && server != "null") server else currencyName(cleanCode)
}
private fun cleanValue(value: String?): String? =
    value?.trim()?.takeIf { it.isNotBlank() && it != "null" }
private fun formatRate(value: Double): String =
    String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
private fun countryFlag(code: String): String = code.uppercase().map { char ->
    String(Character.toChars(0x1F1E6 + (char.code - 65)))
}.joinToString("")
private fun conversionRows(snapshot: JSONObject): List<JSONObject> {
    val array = snapshot.optJSONArray("conversion_activity") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
private fun withdrawalRows(snapshot: JSONObject): List<JSONObject> {
    val array = snapshot.optJSONArray("withdrawal_activity") ?: JSONArray()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}
