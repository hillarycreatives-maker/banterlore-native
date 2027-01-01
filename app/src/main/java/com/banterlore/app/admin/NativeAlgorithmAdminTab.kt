package com.banterlore.app.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.utils.BanterMuted
import com.banterlore.app.utils.BanterRed
import com.banterlore.app.utils.BanterSurface
import com.banterlore.app.utils.BanterText
import com.banterlore.app.utils.ErrorRetryBlock
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Admin Center > Algorithm: ranking weights, cold-start, boost and the kill
 * switch, plus pin/boost for a single post. Settings are edited generically
 * (every numeric key the backend returns becomes a field, unknown keys are
 * preserved on save) so new backend weights appear without an app update.
 */
@Composable
fun NativeAlgorithmAdminTab(
    repository: SupabaseAdminRepository,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf<JSONObject?>(null) }
    var killSwitchOff by remember { mutableStateOf(false) }
    val numericFields = remember { mutableStateMapOf<String, String>() }
    var postId by remember { mutableStateOf("") }
    var postActionBusy by remember { mutableStateOf(false) }

    fun applySettings(loaded: JSONObject) {
        settings = loaded
        numericFields.clear()
        val weights = loaded.optJSONObject("weights")
        if (weights != null) {
            weights.keys().forEach { key ->
                val value = weights.opt(key)
                if (value is Number) numericFields["weights.$key"] = trimNumber(value.toDouble())
            }
        }
        loaded.keys().forEach { key ->
            val value = loaded.opt(key)
            if (value is Number) numericFields[key] = trimNumber(value.toDouble())
        }
        // Kill switch: accept the common backend spellings.
        killSwitchOff = when {
            loaded.has("kill_switch") -> loaded.optBoolean("kill_switch", false)
            loaded.has("algorithm_enabled") -> !loaded.optBoolean("algorithm_enabled", true)
            loaded.has("enabled") -> !loaded.optBoolean("enabled", true)
            loaded.has("ranking_enabled") -> !loaded.optBoolean("ranking_enabled", true)
            else -> false
        }
        // Always offer the core controls even if the backend omits a key.
        listOf(
            "cold_start_boost", "cold_start_hours", "boost_multiplier",
            "weights.watch", "weights.completion", "weights.like",
            "weights.comment", "weights.share", "weights.save",
            "weights.freshness", "weights.following"
        ).forEach { key -> if (key !in numericFields) numericFields[key] = "" }
    }

    fun reload() {
        scope.launch {
            loading = true
            errorMsg = null
            repository.loadAlgorithmSettings().fold(
                onSuccess = { applySettings(it) },
                onFailure = { errorMsg = it.message ?: "Algorithm settings are not available yet." }
            )
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    fun save() {
        val base = settings ?: JSONObject()
        val updated = JSONObject(base.toString())
        var weights = updated.optJSONObject("weights")
        numericFields.forEach { (key, raw) ->
            val value = raw.trim().toDoubleOrNull() ?: return@forEach
            if (key.startsWith("weights.")) {
                if (weights == null) {
                    weights = JSONObject()
                    updated.put("weights", weights)
                }
                weights!!.put(key.removePrefix("weights."), value)
            } else {
                updated.put(key, value)
            }
        }
        // Write the kill switch back in every spelling the backend may read,
        // preserving whichever key it originally sent.
        when {
            base.has("kill_switch") -> updated.put("kill_switch", killSwitchOff)
            base.has("algorithm_enabled") -> updated.put("algorithm_enabled", !killSwitchOff)
            base.has("ranking_enabled") -> updated.put("ranking_enabled", !killSwitchOff)
            else -> updated.put("enabled", !killSwitchOff)
        }
        scope.launch {
            saving = true
            repository.updateAlgorithmSettings(updated).fold(
                onSuccess = {
                    onMessage("Algorithm settings saved")
                    reload()
                },
                onFailure = { onMessage(it.message ?: "Could not save algorithm settings") }
            )
            saving = false
        }
    }

    fun postAction(label: String, action: suspend () -> Result<Unit>) {
        scope.launch {
            postActionBusy = true
            action().fold(
                onSuccess = { onMessage(label) },
                onFailure = { onMessage(it.message ?: "Admin action failed") }
            )
            postActionBusy = false
        }
    }

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = BanterRed)
        }
        errorMsg != null -> ErrorRetryBlock(message = errorMsg!!, onRetry = { reload() })
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("admin_algorithm_tab"),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Feed Algorithm", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Weights, cold-start and boost for the For You / Following ranking. " +
                        "Turning the kill switch on stops server ranking and the app falls back to local ranking.",
                    color = BanterMuted,
                    fontSize = 12.sp
                )
            }
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Kill switch", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(
                                if (killSwitchOff) "Server ranking is OFF" else "Server ranking is on",
                                color = BanterMuted,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = killSwitchOff,
                            onCheckedChange = { killSwitchOff = it },
                            modifier = Modifier.testTag("algorithm_kill_switch")
                        )
                    }
                }
            }
            val sortedKeys = numericFields.keys.sortedWith(
                compareBy({ if (it.startsWith("weights.")) 1 else 0 }, { it })
            )
            sortedKeys.forEach { key ->
                item(key = key) {
                    OutlinedTextField(
                        value = numericFields[key].orEmpty(),
                        onValueChange = { numericFields[key] = it.filter { ch -> ch.isDigit() || ch == '.' || ch == '-' } },
                        label = { Text(algorithmFieldLabel(key)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().testTag("algorithm_field_$key")
                    )
                }
            }
            item {
                Button(
                    onClick = { save() },
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("algorithm_save_button")
                ) {
                    Text(if (saving) "Saving…" else "Save algorithm settings", color = Color.White)
                }
            }
            item {
                Spacer(Modifier.height(6.dp))
                Text("Pin / boost a post", color = BanterText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Boosted posts are labelled \"Boosted · Paid promotion\" in the feed.",
                    color = BanterMuted,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = postId,
                    onValueChange = { postId = it.trim() },
                    label = { Text("Post ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("algorithm_post_id_field")
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { postAction("Post pinned") { repository.setPostPinned(postId, true) } },
                        enabled = !postActionBusy && postId.isNotBlank(),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("algorithm_pin_button")
                    ) { Text("Pin", color = BanterText) }
                    OutlinedButton(
                        onClick = { postAction("Post unpinned") { repository.setPostPinned(postId, false) } },
                        enabled = !postActionBusy && postId.isNotBlank(),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("Unpin", color = BanterText) }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { postAction("Post boosted") { repository.setPostBoosted(postId, true) } },
                        enabled = !postActionBusy && postId.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("algorithm_boost_button")
                    ) { Text("Boost", color = Color.White) }
                    OutlinedButton(
                        onClick = { postAction("Boost removed") { repository.setPostBoosted(postId, false) } },
                        enabled = !postActionBusy && postId.isNotBlank(),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("Remove boost", color = BanterText) }
                }
                if (postActionBusy) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = BanterRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Working…", color = BanterMuted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

private fun trimNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

private fun algorithmFieldLabel(key: String): String {
    val clean = key.removePrefix("weights.")
    val label = clean.replace('_', ' ').replaceFirstChar { it.uppercase() }
    return if (key.startsWith("weights.")) "$label weight" else label
}
