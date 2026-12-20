package com.banterlore.app.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.banterlore.app.ai.BanterLoreAiEngine
import com.banterlore.app.utils.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume

suspend fun requestAiToolReport(toolName: String, summaryJson: String): Result<AiToolReport> =
    suspendCancellableCoroutine { cont ->
        val reqId = UUID.randomUUID().toString()
        BanterLoreAiEngine.analyzeAdminToolAsync(reqId, toolName, summaryJson, null) { _, ok, payload ->
            if (!cont.isActive) return@analyzeAdminToolAsync
            if (!ok) {
                val err = runCatching { JSONObject(payload).optString("error") }.getOrNull().orEmpty()
                cont.resume(Result.failure(IllegalStateException(err.ifBlank { "AI report failed" })))
                return@analyzeAdminToolAsync
            }
            try {
                val obj = JSONObject(payload)
                val findings = obj.optJSONArray("keyFindings").toStringList()
                val tips = obj.optJSONArray("organizationTips").toStringList()
                val actions = parseProposedActions(obj.optJSONArray("recommendedActions"))
                cont.resume(
                    Result.success(
                        AiToolReport(
                            headline = obj.optString("headline", "Platform Status"),
                            healthStatus = obj.optString("healthStatus", "healthy"),
                            summary = obj.optString("summary", ""),
                            keyFindings = findings,
                            organizationTips = tips,
                            recommendedActions = actions
                        )
                    )
                )
            } catch (e: Exception) {
                cont.resume(Result.failure(e))
            }
        }
    }

suspend fun requestAiAdminChat(
    history: List<AiChatMessage>,
    userText: String,
    liveContextJson: String
): Result<AiChatMessage> = suspendCancellableCoroutine { cont ->
    val reqId = UUID.randomUUID().toString()
    val histArr = JSONArray().apply {
        history.takeLast(10).forEach { msg ->
            put(JSONObject().put("role", if (msg.isModel) "model" else "user").put("text", msg.text))
        }
    }.toString()

    BanterLoreAiEngine.adminChatAsync(reqId, histArr, userText, liveContextJson) { _, ok, payload ->
        if (!cont.isActive) return@adminChatAsync
        if (!ok) {
            val err = runCatching { JSONObject(payload).optString("error") }.getOrNull().orEmpty()
            cont.resume(Result.failure(IllegalStateException(err.ifBlank { "AI Co-Admin unavailable" })))
            return@adminChatAsync
        }
        try {
            val obj = JSONObject(payload)
            cont.resume(
                Result.success(
                    AiChatMessage(
                        id = reqId,
                        isModel = true,
                        text = obj.optString("reply", "Done."),
                        proposedActions = parseProposedActions(obj.optJSONArray("proposedActions"))
                    )
                )
            )
        } catch (e: Exception) {
            cont.resume(Result.failure(e))
        }
    }
}

suspend fun requestAiContentScan(mediaUrl: String?, caption: String?, contentType: String): Result<String> =
    suspendCancellableCoroutine { cont ->
        val reqId = UUID.randomUUID().toString()
        BanterLoreAiEngine.moderateContentAsync(reqId, mediaUrl, null, caption, contentType) { _, ok, payload ->
            if (!cont.isActive) return@moderateContentAsync
            if (!ok) {
                val err = runCatching { JSONObject(payload).optString("error") }.getOrNull().orEmpty()
                cont.resume(Result.failure(IllegalStateException(err.ifBlank { "Scan failed" })))
                return@moderateContentAsync
            }
            try {
                val obj = JSONObject(payload)
                val action = obj.optString("action", "allow").uppercase()
                val severity = obj.optString("severity", "none").uppercase()
                val conf = obj.optInt("confidence", 0)
                val reason = obj.optString("reason", "")
                cont.resume(Result.success("$action ($severity • $conf%): $reason"))
            } catch (e: Exception) {
                cont.resume(Result.failure(e))
            }
        }
    }

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optString(it)?.takeIf { s -> s.isNotBlank() } }
}

private fun parseProposedActions(arr: JSONArray?): List<AiProposedAction> {
    if (arr == null) return emptyList()
    val out = mutableListOf<AiProposedAction>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val actionType = o.optString("actionType", "")
        if (actionType.isBlank()) continue
        out.add(
            AiProposedAction(
                id = o.optString("id", "act_$i").ifBlank { "act_$i" },
                label = o.optString("label", actionType),
                actionType = actionType,
                targetId = o.optString("targetId", ""),
                targetLabel = o.optString("targetLabel", ""),
                riskLevel = o.optString("riskLevel", "medium"),
                reason = o.optString("reason", "")
            )
        )
    }
    return out
}

@Composable
fun NativeAdminAiCoAdminTab(
    snapshot: AdminSnapshot,
    repository: SupabaseAdminRepository,
    onActionExecuted: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var aiReport by remember { mutableStateOf<AiToolReport?>(null) }
    var loadingReport by remember { mutableStateOf(false) }
    var messages by remember {
        mutableStateOf(
            listOf(
                AiChatMessage(
                    id = "welcome",
                    isModel = true,
                    text = "BanterLore AI Co-Admin ready. Ask me to prioritize reports, audit stale livestreams, or prepare moderation actions for your approval."
                )
            )
        )
    }
    var promptInput by remember { mutableStateOf("") }
    var sendingChat by remember { mutableStateOf(false) }
    var executedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val snapshotJson = remember(snapshot) { repository.buildAiSnapshotJson(snapshot) }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Surface(color = BanterSurface, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = BanterRed)
                            Spacer(Modifier.width(8.dp))
                            Text("AI Operations Audit", color = BanterText, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            Button(
                                enabled = !loadingReport,
                                onClick = {
                                    scope.launch {
                                        loadingReport = true
                                        requestAiToolReport("Full Admin Center", snapshotJson).fold(
                                            onSuccess = { aiReport = it },
                                            onFailure = { onActionExecuted(it.message ?: "AI audit failed") }
                                        )
                                        loadingReport = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                                modifier = Modifier.height(48.dp).testTag("admin_run_ai_audit")
                            ) {
                                Text(if (loadingReport) "Analyzing..." else "Run Audit", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        val rep = aiReport
                        if (rep != null) {
                            val badgeColor = when (rep.healthStatus) {
                                "urgent" -> BanterRed
                                "attention" -> Color(0xFFD97706)
                                else -> Color(0xFF16A34A)
                            }
                            Text(rep.headline, color = badgeColor, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(rep.summary, color = BanterText, fontSize = 13.sp, lineHeight = 18.sp)
                            rep.keyFindings.forEach { finding ->
                                Text("• $finding", color = BanterMuted, fontSize = 12.sp)
                            }
                            rep.recommendedActions.forEach { act ->
                                AiActionCard(
                                    action = act,
                                    executed = act.id in executedIds,
                                    onExecute = {
                                        scope.launch {
                                            repository.executeAiAction(act).fold(
                                                onSuccess = { msg ->
                                                    executedIds = executedIds + act.id
                                                    onActionExecuted(msg)
                                                },
                                                onFailure = { onActionExecuted(it.message ?: "Execution failed") }
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (msg.isModel) Alignment.Start else Alignment.End
                ) {
                    Surface(
                        color = if (msg.isModel) BanterSurface else BanterRed,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.widthIn(max = 320.dp)
                    ) {
                        Text(
                            text = msg.text,
                            color = if (msg.isModel) BanterText else Color.White,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    msg.proposedActions.forEach { act ->
                        Spacer(Modifier.height(6.dp))
                        AiActionCard(
                            action = act,
                            executed = act.id in executedIds,
                            onExecute = {
                                scope.launch {
                                    repository.executeAiAction(act).fold(
                                        onSuccess = { info ->
                                            executedIds = executedIds + act.id
                                            onActionExecuted(info)
                                        },
                                        onFailure = { onActionExecuted(it.message ?: "Execution failed") }
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(BanterSurface)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = promptInput,
                onValueChange = { promptInput = it },
                placeholder = { Text("Ask AI Co-Admin...") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("admin_ai_chat_input")
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                enabled = promptInput.isNotBlank() && !sendingChat,
                onClick = {
                    val txt = promptInput.trim()
                    promptInput = ""
                    val userMsg = AiChatMessage(UUID.randomUUID().toString(), isModel = false, text = txt)
                    val historySnapshot = messages
                    messages = messages + userMsg
                    scope.launch {
                        sendingChat = true
                        requestAiAdminChat(historySnapshot, txt, snapshotJson).fold(
                            onSuccess = { reply -> messages = messages + reply },
                            onFailure = { err ->
                                messages = messages + AiChatMessage(UUID.randomUUID().toString(), isModel = true, text = "Error: ${err.message}")
                            }
                        )
                        sendingChat = false
                    }
                },
                modifier = Modifier.testTag("admin_ai_chat_send")
            ) {
                if (sendingChat) {
                    CircularProgressIndicator(color = BanterRed, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Ask AI Co-Admin", tint = BanterRed)
                }
            }
        }
    }
}

@Composable
private fun AiActionCard(
    action: AiProposedAction,
    executed: Boolean,
    onExecute: () -> Unit
) {
    Surface(color = BanterSurfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(action.label, color = BanterText, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                if (action.reason.isNotBlank()) {
                    Text(action.reason, color = BanterMuted, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = !executed,
                onClick = onExecute,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (executed) Color(0xFF166534) else BanterRed
                ),
                modifier = Modifier.height(48.dp)
            ) {
                Icon(
                    imageVector = if (executed) Icons.Filled.CheckCircle else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (executed) "Done" else "Approve", fontSize = 12.sp)
            }
        }
    }
}
