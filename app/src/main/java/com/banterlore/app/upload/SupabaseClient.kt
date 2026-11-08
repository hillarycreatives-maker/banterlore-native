package com.banterlore.app.upload

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object SupabaseClient {

    private const val TAG = "SupabaseClient"

    const val SUPABASE_URL = "https://yjninmwqalgwkqbqythw.supabase.co"
    const val ANON_KEY = "sb_publishable_fvf23WHW_VpbwurHfsKqiw_SqZk0Qjz"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    var currentUserToken: String? = null
    var currentUserId: String? = null
    var currentUserName: String? = null
    var currentUserHandle: String? = null

    private fun getAuthHeader(): String {
        val token = currentUserToken
        return if (!token.isNullOrEmpty()) "Bearer $token" else "Bearer $ANON_KEY"
    }

    /**
     * Uploads file to Supabase Storage bucket and returns public URL
     */
    fun uploadFileToBucket(
        bucketName: String,
        destinationFileName: String,
        file: File,
        mimeType: String,
        onProgress: (Int) -> Unit = {}
    ): String? {
        val endpoint = "$SUPABASE_URL/storage/v1/object/$bucketName/$destinationFileName"
        val requestBody = file.asRequestBody(mimeType.toMediaType())

        val request = Request.Builder()
            .url(endpoint)
            .addHeader("apikey", ANON_KEY)
            .addHeader("Authorization", getAuthHeader())
            .addHeader("x-upsert", "true")
            .post(requestBody)
            .build()

        return try {
            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                val publicUrl = "$SUPABASE_URL/storage/v1/object/public/$bucketName/$destinationFileName"
                Log.d(TAG, "Uploaded successfully to $publicUrl")
                publicUrl
            } else {
                Log.e(TAG, "Upload failed [${response.code}]: ${response.body?.string()}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error uploading to bucket $bucketName", e)
            null
        }
    }

    /**
     * Inserts row into a Supabase REST table
     */
    fun insertRow(tableName: String, jsonObject: JSONObject): Boolean {
        val endpoint = "$SUPABASE_URL/rest/v1/$tableName"
        val body = jsonObject.toString().toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url(endpoint)
            .addHeader("apikey", ANON_KEY)
            .addHeader("Authorization", getAuthHeader())
            .addHeader("Prefer", "return=representation")
            .post(body)
            .build()

        return try {
            val response = httpClient.newCall(request).execute()
            val success = response.isSuccessful
            if (success) {
                Log.d(TAG, "Successfully inserted row into $tableName")
            } else {
                Log.e(TAG, "Failed inserting row into $tableName [${response.code}]: ${response.body?.string()}")
            }
            success
        } catch (e: Exception) {
            Log.e(TAG, "Error inserting row into $tableName", e)
            false
        }
    }

    /**
     * Updates user profile in profiles table
     */
    fun updateProfile(userId: String, updates: JSONObject): Boolean {
        val endpoint = "$SUPABASE_URL/rest/v1/profiles?or=(user_id.eq.$userId,id.eq.$userId)"
        val body = updates.toString().toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url(endpoint)
            .addHeader("apikey", ANON_KEY)
            .addHeader("Authorization", getAuthHeader())
            .addHeader("Prefer", "return=representation")
            .patch(body)
            .build()

        return try {
            val response = httpClient.newCall(request).execute()
            response.isSuccessful
        } catch (e: Exception) {
            Log.e(TAG, "Error updating profile $userId", e)
            false
        }
    }

    /**
     * Checks username availability in profiles table
     */
    fun isUsernameAvailable(username: String): Boolean {
        val endpoint = "$SUPABASE_URL/rest/v1/profiles?username=eq.$username&select=id"
        val request = Request.Builder()
            .url(endpoint)
            .addHeader("apikey", ANON_KEY)
            .addHeader("Authorization", getAuthHeader())
            .get()
            .build()

        return try {
            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: "[]"
                // If returned array is empty, username is available
                body.trim() == "[]"
            } else {
                true
            }
        } catch (e: Exception) {
            true
        }
    }
}
