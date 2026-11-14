package com.banterlore.app.upload

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object SupabaseClient {

    private const val TAG = "SupabaseClient"
    const val SUPABASE_URL = "https://yjninmwqalgwkqbqythw.supabase.co"
    const val ANON_KEY = "sb_publishable_fvf23WHW_VpbwurHfsKqiw_SqZk0Qjz"
    private const val PREFS_NAME = "banterlore_native_runtime"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .build()

    @JvmStatic
    var currentUserId: String? = null

    @JvmStatic
    var currentUserToken: String? = null

    @JvmStatic
    var currentUserName: String? = null

    @JvmStatic
    var currentUserHandle: String? = null

    @JvmStatic
    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (currentUserId.isNullOrEmpty()) {
            currentUserId = prefs.getString("user_id", null)
        }
        if (currentUserToken.isNullOrEmpty()) {
            currentUserToken = prefs.getString("access_token", null)
        }
        if (currentUserName.isNullOrEmpty()) {
            currentUserName = prefs.getString("display_name", null)
        }
        if (currentUserHandle.isNullOrEmpty()) {
            currentUserHandle = prefs.getString("username", null)
        }
    }

    @JvmStatic
    fun persistSession(
        context: Context,
        userId: String?,
        accessToken: String?,
        displayName: String? = null,
        username: String? = null
    ) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (!userId.isNullOrEmpty()) {
            currentUserId = userId
            editor.putString("user_id", userId)
        }
        if (!accessToken.isNullOrEmpty()) {
            currentUserToken = accessToken
            editor.putString("access_token", accessToken)
        }
        if (!displayName.isNullOrEmpty()) {
            currentUserName = displayName
            editor.putString("display_name", displayName)
        }
        if (!username.isNullOrEmpty()) {
            currentUserHandle = username
            editor.putString("username", username)
        }
        editor.apply()
    }

    suspend fun isUsernameAvailable(username: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = "$SUPABASE_URL/rest/v1/profiles?username=eq.${username.lowercase().trim()}&select=id&limit=1"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer ${currentUserToken ?: ANON_KEY}")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: "[]"
                    val array = JSONArray(body)
                    return@withContext array.length() == 0
                }
                return@withContext true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking username availability: ${e.message}")
            return@withContext true
        }
    }

    private class ProgressFileRequestBody(
        private val file: File,
        private val contentType: okhttp3.MediaType,
        private val cacheControl: String?,
        private val onProgress: ((Int) -> Unit)?
    ) : okhttp3.RequestBody() {
        override fun contentType() = contentType
        override fun contentLength() = file.length()
        override fun writeTo(sink: okio.BufferedSink) {
            val total = file.length().coerceAtLeast(1L)
            val buffer = ByteArray(64 * 1024)
            var uploaded = 0L
            var lastPct = -1
            file.inputStream().use { input ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    sink.write(buffer, 0, read)
                    uploaded += read
                    val pct = ((uploaded * 100L) / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress?.invoke(pct)
                    }
                }
            }
        }
    }

    private fun normalizeR2PublicUrl(rawUrl: String?, bucket: String, cleanPath: String): String {
        val fallback = "https://assets.buzzbee.company/$bucket/$cleanPath"
        if (rawUrl.isNullOrBlank()) return fallback
        val trimmed = rawUrl.trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://assets.buzzbee.company/${trimmed.trimStart('/')}"
        }
    }

    suspend fun uploadFileToBucket(
        bucket: String,
        path: String,
        file: File,
        mimeType: String,
        authTokenOverride: String? = null,
        onProgress: ((Int) -> Unit)? = null
    ): String? = withContext(Dispatchers.IO) {
        try {
            if (!file.exists()) {
                Log.e(TAG, "Upload file does not exist: ${file.absolutePath}")
                return@withContext null
            }
            val token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
            val mediaType = mimeType.toMediaType()
            val cleanBucket = bucket.trim('/')
            val cleanPath = path.trimStart('/')
            val r2Key = "$cleanBucket/$cleanPath"
            val cacheControl = "public, max-age=31536000, immutable"

            val maxAttempts = 3
            for (attempt in 1..maxAttempts) {
                var effectiveToken = token
                // R2-only upload: Sign upload URL via r2-storage Edge Function and stream PUT directly to R2
                try {
                    val signPayload = JSONObject().apply {
                        put("action", "sign-upload")
                        put("key", r2Key)
                        put("contentType", mimeType)
                        put("cacheControl", cacheControl)
                    }
                    val signRequest = Request.Builder()
                        .url("$SUPABASE_URL/functions/v1/r2-storage")
                        .addHeader("apikey", ANON_KEY)
                        .addHeader("Authorization", "Bearer $effectiveToken")
                        .addHeader("Content-Type", "application/json")
                        .post(signPayload.toString().toRequestBody("application/json".toMediaType()))
                        .build()

                    var signBodyStr = ""
                    var signCode = 0
                    var signOk = false
                    httpClient.newCall(signRequest).execute().use { signResp ->
                        signCode = signResp.code
                        signOk = signResp.isSuccessful
                        signBodyStr = signResp.body?.string() ?: ""
                    }

                    // If user token was rejected as stale, retry signing with ANON_KEY once
                    if (!signOk && (signCode == 401 || signCode == 403) && effectiveToken != ANON_KEY) {
                        effectiveToken = ANON_KEY
                        val retrySignReq = Request.Builder()
                            .url("$SUPABASE_URL/functions/v1/r2-storage")
                            .addHeader("apikey", ANON_KEY)
                            .addHeader("Authorization", "Bearer $effectiveToken")
                            .addHeader("Content-Type", "application/json")
                            .post(signPayload.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        httpClient.newCall(retrySignReq).execute().use { retryResp ->
                            signCode = retryResp.code
                            signOk = retryResp.isSuccessful
                            signBodyStr = retryResp.body?.string() ?: ""
                        }
                    }

                    if (signOk && signBodyStr.trim().startsWith("{")) {
                        val json = JSONObject(signBodyStr)
                        val signedUploadUrl = json.optString("uploadUrl", "")
                        val rawPublicUrl = json.optString("publicUrl", "")
                        if (signedUploadUrl.startsWith("http://") || signedUploadUrl.startsWith("https://")) {
                            val putBody = ProgressFileRequestBody(file, mediaType, cacheControl, onProgress)
                            val putRequest = Request.Builder()
                                .url(signedUploadUrl)
                                .addHeader("Content-Type", mimeType)
                                .addHeader("Cache-Control", cacheControl)
                                .put(putBody)
                                .build()
                            httpClient.newCall(putRequest).execute().use { putResp ->
                                if (putResp.isSuccessful) {
                                    onProgress?.invoke(100)
                                    return@withContext normalizeR2PublicUrl(rawPublicUrl, cleanBucket, cleanPath)
                                } else {
                                    Log.e(TAG, "R2 PUT failed ($r2Key) attempt=$attempt/$maxAttempts code=${putResp.code}: ${putResp.body?.string()}")
                                }
                            }
                        } else {
                            Log.w(TAG, "r2-storage returned invalid uploadUrl ($r2Key) attempt=$attempt/$maxAttempts")
                        }
                    } else {
                        Log.w(TAG, "r2-storage sign-upload non-2xx ($r2Key) attempt=$attempt/$maxAttempts code=$signCode: $signBodyStr")
                    }
                } catch (r2Ex: Exception) {
                    Log.w(TAG, "R2 sign-upload/PUT exception ($r2Key) attempt=$attempt/$maxAttempts: ${r2Ex.message}")
                }

                if (attempt < maxAttempts) {
                    delay(800L * attempt)
                }
            }

            Log.e(TAG, "R2 upload failed after $maxAttempts attempts ($r2Key); Supabase Storage fallback is disabled.")
            return@withContext null
        } catch (e: Exception) {
            Log.e(TAG, "Exception during R2 upload: ${e.message}", e)
            return@withContext null
        }
    }

    suspend fun insertRow(
        table: String,
        rowJson: JSONObject,
        authTokenOverride: String? = null
    ): JSONObject? = withContext(Dispatchers.IO) {
        try {
            val token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
            val body = rowJson.toString().toRequestBody("application/json".toMediaType())
            val url = "$SUPABASE_URL/rest/v1/$table"

            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=representation")
                .post(body)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val respBody = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    val trimmed = respBody.trim()
                    return@withContext when {
                        trimmed.startsWith("[") -> {
                            val arr = JSONArray(trimmed)
                            if (arr.length() > 0) arr.getJSONObject(0) else rowJson
                        }
                        trimmed.startsWith("{") -> JSONObject(trimmed)
                        else -> rowJson
                    }
                } else {
                    Log.e(TAG, "Insert failed ($table) code=${response.code}: $respBody")
                    return@withContext null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception inserting into $table: ${e.message}", e)
            return@withContext null
        }
    }

    suspend fun incrementSoundUseCount(
        soundId: String,
        authTokenOverride: String? = null
    ) = withContext(Dispatchers.IO) {
        if (soundId.isBlank()) return@withContext
        try {
            val token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
            val payload = JSONObject().apply { put("sound_id", soundId) }
            val body = payload.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url("$SUPABASE_URL/rest/v1/rpc/increment_sound_use_count")
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build()
            httpClient.newCall(request).execute().close()
        } catch (e: Exception) {
            Log.w(TAG, "incrementSoundUseCount notice: ${e.message}")
        }
    }

    private val profileIdCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun resolveProfileId(userId: String?, authTokenOverride: String? = null): String? = withContext(Dispatchers.IO) {
        if (userId.isNullOrBlank()) return@withContext null
        profileIdCache[userId]?.let { return@withContext it }

        val token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
        try {
            val lookupUrl = "$SUPABASE_URL/rest/v1/profiles?or=(user_id.eq.$userId,id.eq.$userId)&select=id,user_id&limit=1"
            val req = Request.Builder()
                .url(lookupUrl)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: "[]"
                    val arr = JSONArray(body)
                    if (arr.length() > 0) {
                        val id = arr.getJSONObject(0).optString("id", "")
                        if (id.isNotBlank()) {
                            profileIdCache[userId] = id
                            return@withContext id
                        }
                    }
                }
            }

            // Profile row doesn't exist yet — create a minimal row so FK constraints against profiles(id) succeed
            val displayName = currentUserName?.takeIf { it.isNotBlank() && !it.equals("user", ignoreCase = true) } ?: "BanterLore Member"
            val baseHandle = (currentUserHandle?.takeIf { it.isNotBlank() } ?: "member_${userId.take(8)}")
                .lowercase().replace(Regex("[^a-z0-9_]"), "").take(24)
                .ifBlank { "member_${userId.take(8)}" }

            for (attempt in 0..1) {
                val handle = if (attempt == 0) baseHandle else "${baseHandle.take(19)}_${userId.take(4)}"
                val row = JSONObject().apply {
                    put("user_id", userId)
                    put("display_name", displayName)
                    put("username", handle)
                }
                val createReq = Request.Builder()
                    .url("$SUPABASE_URL/rest/v1/profiles")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .post(row.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                var shouldBreak = false
                httpClient.newCall(createReq).execute().use { createResp ->
                    val createBody = createResp.body?.string() ?: ""
                    if (createResp.isSuccessful) {
                        val trimmed = createBody.trim()
                        val obj = when {
                            trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0)
                            trimmed.startsWith("{") -> JSONObject(trimmed)
                            else -> null
                        }
                        val id = obj?.optString("id", "") ?: ""
                        if (id.isNotBlank()) {
                            profileIdCache[userId] = id
                            return@withContext id
                        }
                    } else if (createResp.code != 409) {
                        Log.w(TAG, "resolveProfileId auto-create returned ${createResp.code}: $createBody")
                        shouldBreak = true
                    }
                }
                if (shouldBreak) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "resolveProfileId notice: ${e.message}")
        }
        return@withContext null
    }

    suspend fun updateProfile(userId: String, profileJson: JSONObject): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = currentUserToken ?: ANON_KEY
            val checkReq = Request.Builder()
                .url("$SUPABASE_URL/rest/v1/profiles?user_id=eq.$userId&select=id&limit=1")
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .build()

            var existingId: String? = null
            httpClient.newCall(checkReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONArray(resp.body?.string() ?: "[]")
                    if (arr.length() > 0) {
                        existingId = arr.getJSONObject(0).optString("id", "").takeIf { it.isNotBlank() }
                    }
                }
            }

            if (existingId != null) {
                profileIdCache[userId] = existingId!!
                val body = profileJson.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$SUPABASE_URL/rest/v1/profiles?user_id=eq.$userId")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "resolution=merge-duplicates")
                    .patch(body)
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(TAG, "updateProfile PATCH failed code=${response.code}: ${response.body?.string()}")
                    }
                    return@withContext response.isSuccessful
                }
            } else {
                val insertJson = JSONObject(profileJson.toString())
                insertJson.put("user_id", userId)
                val body = insertJson.toString().toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$SUPABASE_URL/rest/v1/profiles")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .post(body)
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val respStr = response.body?.string() ?: ""
                    if (response.isSuccessful) {
                        val arr = if (respStr.trim().startsWith("[")) JSONArray(respStr) else null
                        val newId = arr?.optJSONObject(0)?.optString("id", "")
                        if (!newId.isNullOrBlank()) profileIdCache[userId] = newId
                        return@withContext true
                    }
                    Log.e(TAG, "updateProfile POST failed code=${response.code}: $respStr")
                    return@withContext false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating profile: ${e.message}")
            return@withContext false
        }
    }
}
