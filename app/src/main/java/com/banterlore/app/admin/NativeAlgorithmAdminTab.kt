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
 * switch, plus pin/boost for a single post. Mirrors the deployed backend:
 * get_algorithm_settings() returns {weights:{...}, boost_strength,
 * kill_switch}; saves go back as that same shape in p_patch.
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
    var killSwitchOff by remember { mutableStateOf(false) }
    val numericFields = remember { mutableStateMapOf<String, String>() }
    var postId by remember { mutableStateOf("") }
    var postActionBusy by remember { mutableStateOf(false) }

    fun applySettings(loaded: JSONObject) {
        numericFields.clear()
        val weights = loaded.optJSONObject("weights")
        if (weights != null) {
            weights.keys().forEach { key ->
                val value = weights.opt(key)
                if (value is Number) numericFields["weights.$key"] = trimNumber(value.toDouble())
            }
        }
        // Only boost_strength is a top-level number; updated_by/updated_at
        // are read-only metadata and are never sent back.
        (loaded.opt("boost_strength") as? Number)?.let { value ->
            numericFields["boost_strength"] = trimNumber(value.toDouble())
        }
        killSwitchOff = loaded.optBoolean("kill_switch", false)
        // Always offer every deployed control even if the backend omits a key.
        listOf(
            "weights.share", "weights.save", "weights.comment", "weights.like",
            "weights.view", "weights.watch_completion", "weights.following",
            "weights.same_country", "weights.language", "weights.interest",
            "weights.boost", "weights.cold_start_share",
            "weights.recency_half_life_hours", "boost_strength"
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
        // Clean p_patch in the deployed shape; nothing else is sent back.
        val weights = JSONObject()
        val updated = JSONObject()
        numericFields.forEach { (key, raw) ->
            val value = raw.trim().toDoubleOrNull() ?: return@forEach
            if (key.startsWith("weights.")) {
                weights.put(key.removePrefix("weights."), value)
            } else if (key == "boost_strength") {
                updated.put("boost_strength", value)
            }
        }
        updated.put("weights", weights)
        updated.put("kill_switch", killSwitchOff)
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

private fun algorithmFieldLabel(key: String): String = when (key) {
    "weights.cold_start_share" -> "Cold start share (0-0.5)"
    "weights.recency_half_life_hours" -> "Recency half life (hours)"
    "boost_strength" -> "Boost strength"
    else -> {
        val clean = key.removePrefix("weights.")
        val label = clean.replace('_', ' ').replaceFirstChar { it.uppercase() }
        if (key.startsWith("weights.")) "$label weight" else label
    }
}
