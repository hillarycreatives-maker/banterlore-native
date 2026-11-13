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

    suspend fun uploadFileToBucket(
        bucket: String,
        path: String,
        file: File,
        mimeType: String,
        authTokenOverride: String? = null
    ): String? = withContext(Dispatchers.IO) {
        try {
            if (!file.exists()) {
                Log.e(TAG, "Upload file does not exist: ${file.absolutePath}")
                return@withContext null
            }
            val token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
            val mediaType = mimeType.toMediaType()
            val requestBody = file.asRequestBody(mediaType)
            val cleanPath = path.trimStart('/')
            val uploadUrl = "$SUPABASE_URL/storage/v1/object/$bucket/$cleanPath"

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
                    return@withContext "$SUPABASE_URL/storage/v1/object/public/$bucket/$cleanPath"
                } else {
                    Log.e(TAG, "Upload failed ($bucket/$cleanPath) code=${response.code}: ${response.body?.string()}")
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
