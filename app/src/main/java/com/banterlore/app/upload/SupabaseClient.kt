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

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @JvmStatic
    var currentUserId: String? = null

    @JvmStatic
    var currentUserToken: String? = null

    @JvmStatic
    var currentUserName: String? = null

    @JvmStatic
    var currentUserHandle: String? = null

    fun init(context: Context) {
        val prefs = context.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
        currentUserId = prefs.getString("user_id", null)
        currentUserName = prefs.getString("display_name", null)
        currentUserHandle = prefs.getString("username", null)
    }

    suspend fun isUsernameAvailable(username: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = "$SUPABASE_URL/rest/v1/profiles?username=eq.${username.lowercase().trim()}&select=id&limit=1"
            val request = Request.Builder()
                .url(url)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer ${currentUserToken ?: ANON_KEY}")
                .build()

            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                val array = JSONArray(body)
                return@withContext array.length() == 0
            }
            return@withContext true
        } catch (e: Exception) {
            Log.e(TAG, "Error checking username availability: ${e.message}")
            return@withContext true
        }
    }

    suspend fun uploadFileToBucket(
        bucket: String,
        path: String,
        file: File,
        mimeType: String
    ): String? = withContext(Dispatchers.IO) {
        try {
            val mediaType = mimeType.toMediaType()
            val requestBody = file.asRequestBody(mediaType)
            val uploadUrl = "$SUPABASE_URL/storage/v1/object/$bucket/$path"

            val request = Request.Builder()
                .url(uploadUrl)
                .addHeader("apikey", ANON_KEY)
                .addHeader("Authorization", "Bearer ${currentUserToken ?: ANON_KEY}")
                .addHeader("x-upsert", "true")
                .post(requestBody)
                .build()

            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                return@withContext "$SUPABASE_URL/storage/v1/object/public/$bucket/$path"
            } else {
                Log.e(TAG, "Upload failed with code ${response.code}: ${response.body?.string()}")
                return@withContext null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception during upload: ${e.message}")
            return@withContext null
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
                .addHeader("Prefer", "resolution=merge-duplicates")
                .patch(body)
                .build()

            val response = httpClient.newCall(request).execute()
            return@withContext response.isSuccessful
        } catch (e: Exception) {
            Log.e(TAG, "Error updating profile: ${e.message}")
            return@withContext false
        }
    }
}
