package com.banterlore.app.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Lightweight, lazy, coroutine-backed Firebase AI Logic engine for BanterLore Admin Center
 * and automated safety scanning. Zero startup cost; runs strictly on Dispatchers.IO with
 * concurrency limits and LRU caching so the UI never lags.
 */
object BanterLoreAiEngine {
    private const val TAG = "BanterLoreAiEngine"
    private const val PRIMARY_TIMEOUT_MS = 25_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L
    private const val MAX_IMAGE_DIM = 512
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrencyGate = Semaphore(2)
    private val scanCache = LruCache<String, String>(64)

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded"
    )

    private val moderationSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "safe" to Schema.boolean(description = "True if the content is safe for BanterLore"),
                "action" to Schema.enumeration(
                    values = listOf("allow", "blur", "hold", "remove"),
                    description = "Recommended moderation action"
                ),
                "severity" to Schema.enumeration(
                    values = listOf("none", "low", "medium", "high", "critical"),
                    description = "Severity level of any violation"
                ),
                "categories" to Schema.array(
                    items = Schema.string(),
                    description = "Detected violation categories from: adult_nudity, gore_violence, child_safety, hate_harassment, self_harm, scam_spam, illegal_dangerous"
                ),
                "confidence" to Schema.integer(description = "Confidence score 0 to 100"),
                "reason" to Schema.string(description = "Short plain-English moderation explanation"),
                "recommendedAdminNote" to Schema.string(description = "Brief note for Admin Center reviewers")
            )
        )
    }

    private val toolReportSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "headline" to Schema.string(description = "Short status headline for this Admin tool"),
                "healthStatus" to Schema.enumeration(
                    values = listOf("healthy", "attention", "urgent"),
                    description = "Overall status of this Admin Center section"
                ),
                "summary" to Schema.string(description = "Concise 2-3 sentence operational report"),
                "keyFindings" to Schema.array(
                    items = Schema.string(),
                    description = "Up to 5 actionable findings from the live data"
                ),
                "organizationTips" to Schema.array(
                    items = Schema.string(),
                    description = "Up to 3 workflow tips to keep this section organized"
                ),
                "recommendedActions" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Short unique action id"),
                            "label" to Schema.string(description = "Short button label e.g. End stale stream"),
                            "actionType" to Schema.enumeration(
                                values = listOf(
                                    "end_livestream",
                                    "end_all_stale_streams",
                                    "delete_song",
                                    "hold_song",
                                    "approve_song",
                                    "revoke_artist_verification",
                                    "grant_artist_verification",
                                    "delete_artist_claim",
                                    "delete_post",
                                    "blur_post",
                                    "restore_post",
                                    "unrecommend_user",
                                    "restore_recommended",
                                    "burn_user",
                                    "dismiss_report",
                                    "grant_verification",
                                    "revoke_verification",
                                    "scan_recent_uploads",
                                    "navigate_tool"
                                )
                            ),
                            "targetId" to Schema.string(description = "Exact ID of the item/user/tool from the context JSON"),
                            "targetLabel" to Schema.string(description = "Human-readable name of the target"),
                            "riskLevel" to Schema.enumeration(values = listOf("low", "medium", "high")),
                            "reason" to Schema.string(description = "Why the AI recommends this action")
                        )
                    ),
                    description = "Up to 6 permission-gated actions the admin can approve and run"
                )
            )
        )
    }

    private val chatResponseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "reply" to Schema.string(description = "Clear, helpful admin assistant reply in plain English"),
                "proposedActions" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Short unique action id"),
                            "label" to Schema.string(description = "Short clear button text"),
                            "actionType" to Schema.enumeration(
                                values = listOf(
                                    "end_livestream",
                                    "end_all_stale_streams",
                                    "delete_song",
                                    "hold_song",
                                    "approve_song",
                                    "revoke_artist_verification",
                                    "grant_artist_verification",
                                    "delete_artist_claim",
                                    "delete_post",
                                    "blur_post",
                                    "restore_post",
                                    "unrecommend_user",
                                    "restore_recommended",
                                    "burn_user",
                                    "dismiss_report",
                                    "grant_verification",
                                    "revoke_verification",
                                    "scan_recent_uploads",
                                    "navigate_tool"
                                )
                            ),
                            "targetId" to Schema.string(description = "Exact ID from the live Admin Center snapshot"),
                            "targetLabel" to Schema.string(description = "Name or title of the target"),
                            "riskLevel" to Schema.enumeration(values = listOf("low", "medium", "high")),
                            "reason" to Schema.string(description = "Short justification so the admin can approve safely")
                        )
                    ),
                    description = "Optional list of concrete commands waiting for admin permission before execution"
                )
            )
        )
    }

    private val moderationSystemInstruction by lazy {
        content {
            text(
                "You are BanterLore's automated safety moderator. Inspect the provided image/thumbnail " +
                    "and text carefully for policy violations: adult_nudity (explicit nudity, pornography, sexual acts), " +
                    "gore_violence (graphic blood, mutilation, dead bodies, extreme violence), child_safety (any sexualization " +
                    "or endangerment of minors - always severity critical and action remove), hate_harassment (hate speech, slurs, " +
                    "threats, severe bullying), self_harm (suicide or self-injury encouragement), scam_spam (phishing, fraud, " +
                    "money scams), and illegal_dangerous (weapons trade, hard drugs). Normal music videos, swimwear, artistic " +
                    "photography, gaming, news discussion, or comedy without graphic gore/explicit nudity should be 'allow'. " +
                    "Borderline sensitive visuals get 'blur'. Severe violations get 'hold' or 'remove'."
            )
        }
    }

    private val adminSystemInstruction by lazy {
        content {
            text(
                "You are BanterLore AI Co-Admin, an operations and moderation assistant inside the BanterLore Admin Center. " +
                    "You help the human admin review live data, generate crisp reports per tool, organize priorities, " +
                    "discuss moderation decisions, and propose exact executable commands using ONLY real IDs present in the " +
                    "provided live Admin Center snapshot. Never invent IDs. Never claim an action is already executed before " +
                    "the admin clicks Approve & Execute. Be concise, practical, and accurate."
            )
        }
    }

    // Ultra-fast primary for content moderation (free tier friendly, low latency)
    private val primaryModerationModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = moderationSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = moderationSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val fallbackModerationModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            systemInstruction = moderationSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = moderationSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val primaryToolReportModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            systemInstruction = adminSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = toolReportSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackToolReportModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = adminSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = toolReportSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val primaryAdminChatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            systemInstruction = adminSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = chatResponseSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackAdminChatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            systemInstruction = adminSystemInstruction,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = chatResponseSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    private suspend fun fetchDownscaledBitmap(url: String?): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return@withContext null
        }
        try {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("video/") || contentType.startsWith("audio/")) {
                    return@withContext null
                }
                val bytes = body.bytes()
                if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return@withContext null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                var sample = 1
                while (bounds.outWidth / sample > MAX_IMAGE_DIM || bounds.outHeight / sample > MAX_IMAGE_DIM) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not fetch image for moderation scan: ${e.message}")
            null
        }
    }

    private fun decodeBase64Bitmap(base64Image: String?): Bitmap? {
        if (base64Image.isNullOrBlank()) return null
        return try {
            val clean = base64Image.substringAfter("base64,", base64Image).trim()
            val bytes = android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
            if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > MAX_IMAGE_DIM || bounds.outHeight / sample > MAX_IMAGE_DIM) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not decode base64 image: ${e.message}")
            null
        }
    }

    @JvmStatic
    fun moderateContentAsync(
        requestId: String,
        mediaUrl: String?,
        base64Frame: String?,
        caption: String?,
        contentType: String?,
        onResult: (requestId: String, ok: Boolean, payloadJson: String) -> Unit
    ) {
        val cacheKey = "${contentType.orEmpty()}|${mediaUrl.orEmpty().take(180)}|${caption.orEmpty().take(200)}"
        if (base64Frame.isNullOrBlank()) {
            scanCache.get(cacheKey)?.let { cached ->
                onResult(requestId, true, cached)
                return
            }
        }

        scope.launch {
            concurrencyGate.withPermit {
                var bitmap: Bitmap? = null
                try {
                    bitmap = decodeBase64Bitmap(base64Frame) ?: fetchDownscaledBitmap(mediaUrl)
                    val promptContent = content {
                        if (bitmap != null) {
                            image(bitmap)
                        }
                        text(
                            "Inspect this BanterLore ${contentType ?: "post"} for policy violations.\n" +
                                "Caption/Text: ${(caption ?: "").take(1200)}\n" +
                                "Has visual frame attached: ${bitmap != null}\n" +
                                "Return strict JSON."
                        )
                    }

                    val jsonStr = runWithFallback(
                        primary = primaryModerationModel,
                        fallback = fallbackModerationModel
                    ) { model ->
                        val sb = StringBuilder()
                        model.generateContentStream(promptContent).collect { chunk ->
                            chunk.text?.let { sb.append(it) }
                        }
                        sb.toString()
                    }

                    if (jsonStr.isBlank()) {
                        onResult(requestId, false, JSONObject().put("error", "AI returned an empty moderation response.").toString())
                    } else {
                        val parsed = JSONObject(jsonStr)
                        val normalized = parsed.toString()
                        if (base64Frame.isNullOrBlank()) {
                            scanCache.put(cacheKey, normalized)
                        }
                        onResult(requestId, true, normalized)
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(TAG, "Moderation scan timed out", e)
                    onResult(requestId, false, JSONObject().put("error", "AI safety scan timed out. Please retry.").toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Moderation scan failed", e)
                    onResult(requestId, false, JSONObject().put("error", e.localizedMessage ?: "AI scan failed.").toString())
                } finally {
                    try {
                        bitmap?.recycle()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    @JvmStatic
    fun analyzeAdminToolAsync(
        requestId: String,
        toolName: String,
        summaryJson: String,
        adminQuestion: String?,
        onResult: (requestId: String, ok: Boolean, payloadJson: String) -> Unit
    ) {
        scope.launch {
            concurrencyGate.withPermit {
                try {
                    val prompt = buildString {
                        append("Admin Center Section: ").append(toolName).append("\n")
                        if (!adminQuestion.isNullOrBlank()) {
                            append("Specific Admin Focus: ").append(adminQuestion.take(600)).append("\n")
                        }
                        append("Live Snapshot JSON:\n").append(summaryJson.take(14_000))
                        append("\nGenerate a clear operational report, organization tips, and concrete permission-gated recommendedActions using ONLY exact IDs from the JSON above.")
                    }

                    val jsonStr = runWithFallback(
                        primary = primaryToolReportModel,
                        fallback = fallbackToolReportModel
                    ) { model ->
                        val sb = StringBuilder()
                        model.generateContentStream(prompt).collect { chunk ->
                            chunk.text?.let { sb.append(it) }
                        }
                        sb.toString()
                    }

                    if (jsonStr.isBlank()) {
                        onResult(requestId, false, JSONObject().put("error", "AI returned an empty report.").toString())
                    } else {
                        val parsed = JSONObject(jsonStr)
                        onResult(requestId, true, parsed.toString())
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(TAG, "Tool analysis timed out", e)
                    onResult(requestId, false, JSONObject().put("error", "AI report timed out. Please retry.").toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Tool analysis failed", e)
                    onResult(requestId, false, JSONObject().put("error", e.localizedMessage ?: "AI report failed.").toString())
                }
            }
        }
    }

    @JvmStatic
    fun adminChatAsync(
        requestId: String,
        historyJson: String?,
        userMessage: String,
        liveContextJson: String?,
        onResult: (requestId: String, ok: Boolean, payloadJson: String) -> Unit
    ) {
        scope.launch {
            concurrencyGate.withPermit {
                try {
                    val historyList = mutableListOf<Content>()
                    if (!historyJson.isNullOrBlank()) {
                        try {
                            val arr = JSONArray(historyJson)
                            val start = maxOf(0, arr.length() - 10)
                            for (i in start until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val role = if (item.optString("role") == "model") "model" else "user"
                                val text = item.optString("text").take(1500)
                                if (text.isNotBlank()) {
                                    historyList.add(content(role) { text(text) })
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Ignoring malformed chat history: ${e.message}")
                        }
                    }

                    val prompt = buildString {
                        if (!liveContextJson.isNullOrBlank()) {
                            append("[LIVE ADMIN CENTER SNAPSHOT]\n")
                            append(liveContextJson.take(15_000))
                            append("\n[/LIVE ADMIN CENTER SNAPSHOT]\n\n")
                        }
                        append("Admin request: ").append(userMessage.take(2000))
                        append("\nAnswer clearly, help organize or advise, and if any moderation action is appropriate, include proposedActions with exact IDs from the snapshot so the admin can review and approve them before execution.")
                    }

                    val jsonStr = runWithFallback(
                        primary = primaryAdminChatModel,
                        fallback = fallbackAdminChatModel
                    ) { model ->
                        val chat = model.startChat(history = historyList.toList())
                        val sb = StringBuilder()
                        chat.sendMessageStream(prompt).collect { chunk ->
                            chunk.text?.let { sb.append(it) }
                        }
                        sb.toString()
                    }

                    if (jsonStr.isBlank()) {
                        onResult(requestId, false, JSONObject().put("error", "AI returned an empty reply.").toString())
                    } else {
                        val parsed = JSONObject(jsonStr)
                        onResult(requestId, true, parsed.toString())
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(TAG, "Admin chat timed out", e)
                    onResult(requestId, false, JSONObject().put("error", "AI Assistant timed out. Please try again.").toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Admin chat failed", e)
                    onResult(requestId, false, JSONObject().put("error", e.localizedMessage ?: "AI Assistant request failed.").toString())
                }
            }
        }
    }
}
