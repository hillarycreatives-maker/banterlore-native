package com.banterlore.app.network

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ApiResponse(
    val ok: Boolean,
    val code: Int,
    val body: String
)

class NativeSupabaseApi(private val context: Context) {

    val supabaseUrl: String = SupabaseClient.SUPABASE_URL
    val anonKey: String = SupabaseClient.ANON_KEY

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun currentUserId(): String? {
        SupabaseClient.init(context)
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        return SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: prefs.getString("user_id", null)?.takeIf { it.isNotBlank() }
    }

    fun currentToken(): String {
        SupabaseClient.init(context)
        return SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() } ?: anonKey
    }

    fun isAuthenticated(): Boolean {
        SupabaseClient.init(context)
        val tok = SupabaseClient.currentUserToken
        return !currentUserId().isNullOrBlank() && !tok.isNullOrBlank() && tok != anonKey
    }

    suspend fun getMyAllIds(): List<String> = withContext(Dispatchers.IO) {
        val uid = currentUserId() ?: return@withContext emptyList()
        val ids = mutableListOf(uid)
        try {
            val pid = SupabaseClient.resolveProfileId(uid, currentToken(), context)
            if (!pid.isNullOrBlank() && pid != uid) ids.add(pid)
        } catch (_: Exception) {}
        ids.distinct()
    }

    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun executeWithRetry(build: (token: String) -> Request): ApiResponse {
        var token = currentToken()
        for (attempt in 0..1) {
            var shouldRetry = false
            var out: ApiResponse? = null
            try {
                client.newCall(build(token)).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (resp.isSuccessful) {
                        out = ApiResponse(true, resp.code, body)
                    } else if (attempt == 0 && (resp.code == 401 || resp.code == 403 || body.contains("JWT", ignoreCase = true))) {
                        val refreshed = SupabaseClient.refreshAccessTokenBlocking(context, force = false)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            shouldRetry = true
                        } else {
                            out = ApiResponse(false, resp.code, body)
                        }
                    } else {
                        out = ApiResponse(false, resp.code, body)
                    }
                }
            } catch (e: Exception) {
                Log.w("NativeSupabaseApi", "HTTP call error: ${e.message}")
                out = ApiResponse(false, 0, e.message ?: "Network error")
            }
            if (out != null) return out!!
            if (!shouldRetry) break
        }
        return ApiResponse(false, 401, "Session expired")
    }

    suspend fun get(pathAndQuery: String): ApiResponse = withContext(Dispatchers.IO) {
        val fullUrl = if (pathAndQuery.startsWith("http")) pathAndQuery else "$supabaseUrl/rest/v1/$pathAndQuery"
        executeWithRetry { token ->
            Request.Builder()
                .url(fullUrl)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .build()
        }
    }

    suspend fun countExact(pathAndQuery: String): Long? = withContext(Dispatchers.IO) {
        val fullUrl = if (pathAndQuery.startsWith("http")) pathAndQuery else "$supabaseUrl/rest/v1/$pathAndQuery"
        var token = currentToken()
        for (attempt in 0..1) {
            try {
                val req = Request.Builder()
                    .url(fullUrl)
                    .addHeader("apikey", anonKey)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Prefer", "count=exact")
                    .addHeader("Range-Unit", "items")
                    .addHeader("Range", "0-0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val cr = resp.header("Content-Range") ?: resp.header("content-range")
                        val total = cr?.substringAfter("/")?.trim()?.toLongOrNull()
                        if (total != null) return@withContext total
                        val body = resp.body?.string().orEmpty()
                        return@withContext parseJsonArray(body).length().toLong()
                    } else if (attempt == 0 && (resp.code == 401 || resp.code == 403)) {
                        val refreshed = SupabaseClient.refreshAccessTokenBlocking(context, force = false)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                        } else {
                            return@withContext null
                        }
                    } else {
                        return@withContext null
                    }
                }
            } catch (_: Exception) {
                return@withContext null
            }
        }
        null
    }

    suspend fun post(pathAndQuery: String, payload: Any, prefer: String = "return=representation"): ApiResponse = withContext(Dispatchers.IO) {
        val fullUrl = if (pathAndQuery.startsWith("http")) pathAndQuery else "$supabaseUrl/rest/v1/$pathAndQuery"
        val bodyStr = payload.toString()
        executeWithRetry { token ->
            Request.Builder()
                .url(fullUrl)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", prefer)
                .post(bodyStr.toRequestBody(jsonType))
                .build()
        }
    }

    suspend fun patch(pathAndQuery: String, payload: JSONObject, prefer: String = "return=representation"): ApiResponse = withContext(Dispatchers.IO) {
        val fullUrl = if (pathAndQuery.startsWith("http")) pathAndQuery else "$supabaseUrl/rest/v1/$pathAndQuery"
        val bodyStr = payload.toString()
        executeWithRetry { token ->
            Request.Builder()
                .url(fullUrl)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", prefer)
                .patch(bodyStr.toRequestBody(jsonType))
                .build()
        }
    }

    suspend fun delete(pathAndQuery: String): ApiResponse = withContext(Dispatchers.IO) {
        val fullUrl = if (pathAndQuery.startsWith("http")) pathAndQuery else "$supabaseUrl/rest/v1/$pathAndQuery"
        executeWithRetry { token ->
            Request.Builder()
                .url(fullUrl)
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .delete()
                .build()
        }
    }

    suspend fun rpc(fnName: String, params: JSONObject = JSONObject()): ApiResponse = withContext(Dispatchers.IO) {
        executeWithRetry { token ->
            Request.Builder()
                .url("$supabaseUrl/rest/v1/rpc/$fnName")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .post(params.toString().toRequestBody(jsonType))
                .build()
        }
    }

    suspend fun invokeEdgeFunction(fnName: String, body: JSONObject = JSONObject()): ApiResponse = withContext(Dispatchers.IO) {
        executeWithRetry { token ->
            Request.Builder()
                .url("$supabaseUrl/functions/v1/$fnName")
                .addHeader("apikey", anonKey)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody(jsonType))
                .build()
        }
    }

    suspend fun uploadImageUri(uri: Uri, bucket: String = "media-uploads", prefix: String = "uploads"): Result<String> = withContext(Dispatchers.IO) {
        try {
            val uid = currentUserId() ?: return@withContext Result.failure(IllegalStateException("Sign in required"))
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            val ext = when {
                mime.contains("png") -> "png"
                mime.contains("webp") -> "webp"
                else -> "jpg"
            }
            val tmp = File.createTempFile("bl_img_${UUID.randomUUID()}", ".$ext", context.cacheDir)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                } ?: return@withContext Result.failure(IllegalStateException("Cannot read selected image"))

                val remotePath = "$prefix/$uid/${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext"
                val res = SupabaseClient.uploadFileToBucketDetailed(
                    context = context,
                    bucket = bucket,
                    path = remotePath,
                    file = tmp,
                    mimeType = mime
                )
                val pub = res.publicUrl
                if (!pub.isNullOrBlank()) {
                    Result.success(pub)
                } else {
                    Result.failure(IllegalStateException(res.errorMessage ?: "Upload failed (${res.httpCode})"))
                }
            } finally {
                try { tmp.delete() } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        const val PUBLIC_PROFILE_COLUMNS =
            "id,user_id,username,display_name,avatar_url,cover_photo_url,bio,gender,country,country_code," +
                "currency_code,is_public,is_verified,niche,primary_domain,selected_domains,specializations," +
                "pinned_content_id,pinned_content_type,show_email,show_phone,show_subscribers_list," +
                "show_reposts,show_favorites,subscription_price_ksh,subscribers_free_all_content"

        fun parseJsonArray(body: String): JSONArray {
            val trimmed = body.trim()
            return if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONArray()
        }

        fun extractErrorMessage(body: String, fallback: String): String {
            return try {
                val obj = JSONObject(body)
                obj.optString("error").takeIf { it.isNotBlank() }
                    ?: obj.optString("message").takeIf { it.isNotBlank() }
                    ?: obj.optString("details").takeIf { it.isNotBlank() }
                    ?: fallback
            } catch (_: Exception) {
                fallback
            }
        }
    }
}
