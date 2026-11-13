package com.banterlore.app.upload

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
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

            // Primary path: Sign upload URL via r2-storage Edge Function and stream PUT directly to R2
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
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(signPayload.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                httpClient.newCall(signRequest).execute().use { signResp ->
                    val signBodyStr = signResp.body?.string() ?: ""
                    if (signResp.isSuccessful && signBodyStr.trim().startsWith("{")) {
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
                                    Log.e(TAG, "R2 PUT failed ($r2Key) code=${putResp.code}: ${putResp.body?.string()}")
                                }
                            }
                        }
                    } else {
                        Log.w(TAG, "r2-storage sign-upload non-2xx code=${signResp.code}: $signBodyStr")
                    }
                }
            } catch (r2Ex: Exception) {
                Log.w(TAG, "R2 sign-upload/PUT exception ($r2Key): ${r2Ex.message}")
            }

            // Fallback path: Supabase Storage
            val requestBody = ProgressFileRequestBody(file, mediaType, null, onProgress)
            val uploadUrl = "$SUPABASE_URL/storage/v1/object/$cleanBucket/$cleanPath"
            val request = Request.Builder()
                .url(uploadUrl)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("x-upsert", "true")
                .addHeader("cache-control", "max-age=31536000")
                .post(requestBody)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    onProgress?.invoke(100)
                    return@withContext "$SUPABASE_URL/storage/v1/object/public/$cleanBucket/$cleanPath"
                } else {
                    Log.e(TAG, "Fallback storage upload failed ($r2Key) code=${response.code}: ${response.body?.string()}")
                    return@withContext null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during upload: ${e.message}", e)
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

    suspend fun updateProfile(userId: String, profileJson: JSONObject): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = profileJson.toString().toRequestBody("application/json".toMediaType())
            val url = "$SUPABASE_URL/rest/v1/profiles?user_id=eq.$userId"

            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer ${currentUserToken ?: ANON_KEY}")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "resolution=merge-duplicates")
                .patch(body)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "updateProfile failed code=${response.code}: ${response.body?.string()}")
                }
                return@withContext response.isSuccessful
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating profile: ${e.message}")
            return@withContext false
        }
    }
}
