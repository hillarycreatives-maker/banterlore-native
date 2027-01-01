package com.banterlore.app.upload

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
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
    private const val KEY_WEB_AUTH_BLOB = "sb_auth_storage_json"
    private const val KEY_WEB_AUTH_KEY = "sb_auth_storage_key"
    private const val KEY_EXPLICIT_LOGOUT = "explicit_logout"
    private const val KEY_LAST_NATIVE_ROTATION_MS = "last_native_token_rotation_ms"

    private val authLock = Any()
    private val refreshLock = Any()
    @Volatile
    private var lastRefreshSuccessAtMs: Long = 0L

    data class UploadResult(
        val publicUrl: String?,
        val httpCode: Int = 0,
        val isPermanentError: Boolean = false,
        val errorMessage: String? = null
    )

    data class RowInsertResult(
        val data: JSONObject?,
        val code: Int = 0,
        val errorBody: String = "",
        val isPermanentError: Boolean = false
    )

    private data class HttpResponseSnapshot(
        val code: Int,
        val isSuccessful: Boolean,
        val body: String,
        val etag: String?
    )

    /**
     * OkHttp's blocking execute() does not stop when a WorkManager coroutine is cancelled.
     * Use enqueue + invokeOnCancellation so cancelling an upload actually cancels the
     * in-flight network request before multipart cleanup begins.
     */
    private suspend fun OkHttpClient.executeSnapshot(request: Request): HttpResponseSnapshot =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (!continuation.isActive) {
                        response.close()
                        return
                    }
                    val snapshot = try {
                        response.use {
                            HttpResponseSnapshot(
                                code = it.code,
                                isSuccessful = it.isSuccessful,
                                body = it.body?.string().orEmpty(),
                                etag = it.header("ETag")
                            )
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                        return
                    }
                    if (continuation.isActive) continuation.resume(snapshot)
                }
            })
        }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    // Dedicated client for R2 media PUT uploads: no artificial 5-minute total call cap so
    // longer videos on mobile data can finish cleanly on attempt 1, while writeTimeout still
    // catches genuine network stalls if zero bytes flow for 120 seconds.
    private val uploadHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    @JvmStatic
    var currentUserId: String? = null

    @JvmStatic
    var currentUserToken: String? = null

    @JvmStatic
    var currentRefreshToken: String? = null

    @JvmStatic
    var currentUserName: String? = null

    @JvmStatic
    var currentUserHandle: String? = null

    private fun extractJwtExp(token: String?): Long? {
        if (token.isNullOrBlank()) return null
        return try {
            val parts = token.split(".")
            if (parts.size >= 2) {
                val decoded = String(
                    android.util.Base64.decode(
                        parts[1],
                        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                    )
                )
                val obj = JSONObject(decoded)
                val exp = obj.optLong("exp", 0L)
                if (exp > 0L) exp else null
            } else null
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun clearProfileAndRotationCache(context: Context) {
        synchronized(authLock) {
            currentUserName = null
            currentUserHandle = null
            lastRefreshSuccessAtMs = 0L
            profileIdCache.clear()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("display_name")
                .remove("username")
                .remove("phone_number")
                    .remove("avatar_url")
                .putLong(KEY_LAST_NATIVE_ROTATION_MS, 0L)
                .commit()
        }
    }

    private fun patchBlobWithTokens(
        existingBlob: String?,
        userId: String?,
        accessToken: String?,
        refreshToken: String?
    ): String? {
        if (accessToken.isNullOrBlank() && refreshToken.isNullOrBlank()) return existingBlob
        return try {
            val obj = if (!existingBlob.isNullOrBlank() && existingBlob.trim().startsWith("{")) {
                JSONObject(existingBlob)
            } else {
                if (userId.isNullOrBlank() || accessToken.isNullOrBlank() || refreshToken.isNullOrBlank()) {
                    return existingBlob
                }
                JSONObject().apply {
                    put("token_type", "bearer")
                    put("user", JSONObject().apply { put("id", userId) })
                }
            }
            if (!accessToken.isNullOrBlank()) {
                obj.put("access_token", accessToken)
                val exp = extractJwtExp(accessToken)
                if (exp != null && exp > 0L) {
                    obj.put("expires_at", exp)
                    val remaining = (exp - (System.currentTimeMillis() / 1000L)).coerceAtLeast(60L)
                    obj.put("expires_in", remaining)
                }
            }
            if (!refreshToken.isNullOrBlank()) {
                obj.put("refresh_token", refreshToken)
            }
            if (!obj.has("token_type")) {
                obj.put("token_type", "bearer")
            }
            if (!userId.isNullOrBlank() && obj.optJSONObject("user") == null) {
                obj.put("user", JSONObject().apply { put("id", userId) })
            }
            obj.toString()
        } catch (e: Exception) {
            Log.w(TAG, "patchBlobWithTokens notice: ${e.message}")
            existingBlob
        }
    }

    @JvmStatic
    fun init(context: Context) {
        synchronized(authLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_EXPLICIT_LOGOUT, false)) {
                return
            }
            if (currentUserId.isNullOrEmpty()) {
                currentUserId = prefs.getString("user_id", null)
            }
            if (currentUserToken.isNullOrEmpty()) {
                currentUserToken = prefs.getString("access_token", null)
            }
            if (currentRefreshToken.isNullOrEmpty()) {
                currentRefreshToken = prefs.getString("refresh_token", null)
            }
            if (currentUserName.isNullOrEmpty()) {
                currentUserName = prefs.getString("display_name", null)
            }
            if (currentUserHandle.isNullOrEmpty()) {
                currentUserHandle = prefs.getString("username", null)
            }
            // Recover from persisted web auth blob if discrete keys were missing
            if (currentUserId.isNullOrEmpty() || currentUserToken.isNullOrEmpty() || currentRefreshToken.isNullOrEmpty()) {
                val blob = prefs.getString(KEY_WEB_AUTH_BLOB, null)
                if (!blob.isNullOrBlank() && blob.trim().startsWith("{")) {
                    try {
                        val obj = JSONObject(blob)
                        val at = obj.optString("access_token", "").takeIf { it.isNotBlank() }
                        val rt = obj.optString("refresh_token", "").takeIf { it.isNotBlank() }
                        val uid = obj.optJSONObject("user")?.optString("id", "")?.takeIf { it.isNotBlank() }
                        if (currentUserId.isNullOrEmpty() && uid != null) currentUserId = uid
                        if (currentUserToken.isNullOrEmpty() && at != null) currentUserToken = at
                        if (currentRefreshToken.isNullOrEmpty() && rt != null) currentRefreshToken = rt
                    } catch (_: Exception) {}
                }
            }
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
        persistSession(context, userId, accessToken, displayName, username, null, false)
    }

    @JvmStatic
    fun persistSession(
        context: Context,
        userId: String?,
        accessToken: String?,
        displayName: String? = null,
        username: String? = null,
        refreshToken: String? = null
    ) {
        persistSession(context, userId, accessToken, displayName, username, refreshToken, false)
    }

    @JvmStatic
    fun persistSession(
        context: Context,
        userId: String?,
        accessToken: String?,
        displayName: String? = null,
        username: String? = null,
        refreshToken: String? = null,
        fromNativeRefresh: Boolean = false
    ) {
        // Refuse a mismatched id/token pair outright: persisting it is how
        // a stale async setUserSession from the previous account overwrote
        // the new account and the switch "returned to the same account".
        val tokenSubject = extractJwtSub(accessToken)
        if (!userId.isNullOrBlank() && tokenSubject != null && tokenSubject != userId) {
            Log.w(TAG, "persistSession refused: token subject does not match user id")
            return
        }
        synchronized(authLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val prevUid = currentUserId?.takeIf { it.isNotBlank() } ?: prefs.getString("user_id", null)
            val isAccountChange = !userId.isNullOrBlank() && !prevUid.isNullOrBlank() && userId != prevUid
            val editor = prefs.edit()
            var hasValidAuth = false
            if (isAccountChange) {
                // Wipe previous account's profile cache, display name, rotation timestamp, and auth blob
                currentUserName = null
                currentUserHandle = null
                lastRefreshSuccessAtMs = 0L
                profileIdCache.clear()
                editor.remove("display_name")
                    .remove("username")
                    .remove("phone_number")
                    .remove("avatar_url")
                    .remove(KEY_WEB_AUTH_BLOB)
                    .remove(KEY_WEB_AUTH_KEY)
                    .putLong(KEY_LAST_NATIVE_ROTATION_MS, 0L)
                if (com.banterlore.app.feed.FeedSessionPolicy.shouldClearRefreshToken(
                        prevUid, userId, refreshToken
                    )
                ) {
                    // New account arrived without a refresh token (legacy
                    // setUserSession bridge): the old account's refresh
                    // token must not stay paired with the new user id, or
                    // the next native refresh rotates back to the old
                    // account. Feed pool/seen are invalidated by callers.
                    currentRefreshToken = null
                    editor.remove("refresh_token")
                }
            }
            if (!userId.isNullOrEmpty()) {
                currentUserId = userId
                editor.putString("user_id", userId)
                hasValidAuth = true
            }
            if (!accessToken.isNullOrEmpty()) {
                currentUserToken = accessToken
                editor.putString("access_token", accessToken)
                hasValidAuth = true
            }
            if (!refreshToken.isNullOrEmpty()) {
                currentRefreshToken = refreshToken
                editor.putString("refresh_token", refreshToken)
                hasValidAuth = true
            }
            if (!displayName.isNullOrEmpty()) {
                currentUserName = displayName
                editor.putString("display_name", displayName)
            }
            if (!username.isNullOrEmpty()) {
                currentUserHandle = username
                editor.putString("username", username)
            }
            if (hasValidAuth) {
                editor.putBoolean(KEY_EXPLICIT_LOGOUT, false)
                val effectiveUid = userId?.takeIf { it.isNotBlank() } ?: currentUserId ?: prefs.getString("user_id", null)
                val effectiveAt = accessToken?.takeIf { it.isNotBlank() } ?: currentUserToken ?: prefs.getString("access_token", null)
                val effectiveRt = refreshToken?.takeIf { it.isNotBlank() } ?: currentRefreshToken ?: prefs.getString("refresh_token", null)
                val existingBlob = if (isAccountChange) null else prefs.getString(KEY_WEB_AUTH_BLOB, null)
                val existingBlobUid = try {
                    if (!existingBlob.isNullOrBlank()) JSONObject(existingBlob).optJSONObject("user")?.optString("id", "")?.takeIf { it.isNotBlank() } else null
                } catch (_: Exception) { null }
                val safeBlob = if (existingBlobUid != null && !effectiveUid.isNullOrBlank() && existingBlobUid != effectiveUid) null else existingBlob
                val patched = patchBlobWithTokens(safeBlob, effectiveUid, effectiveAt, effectiveRt)
                if (!patched.isNullOrBlank()) {
                    editor.putString(KEY_WEB_AUTH_BLOB, patched)
                }
            }
            if (fromNativeRefresh && !isAccountChange) {
                editor.putLong(KEY_LAST_NATIVE_ROTATION_MS, System.currentTimeMillis())
            }
            editor.commit()
        }
    }

    @JvmStatic
    fun saveWebAuthBlob(context: Context, key: String, value: String) {
        if (value.isBlank() || !value.trim().startsWith("{")) return
        synchronized(authLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val prevUid = currentUserId?.takeIf { it.isNotBlank() } ?: prefs.getString("user_id", null)
            val editor = prefs.edit()
            editor.putString(KEY_WEB_AUTH_BLOB, value)
            if (key.isNotBlank()) {
                editor.putString(KEY_WEB_AUTH_KEY, key)
            }
            editor.putBoolean(KEY_EXPLICIT_LOGOUT, false)
            try {
                val obj = JSONObject(value)
                val at = obj.optString("access_token", "").takeIf { it.isNotBlank() }
                val rt = obj.optString("refresh_token", "").takeIf { it.isNotBlank() }
                val userObj = obj.optJSONObject("user")
                val blobUid = userObj?.optString("id", "")?.takeIf { it.isNotBlank() }
                val subject = extractJwtSub(at)
                if (blobUid != null && subject != null && blobUid != subject) {
                    // Internally inconsistent blob: never persist it.
                    Log.w(TAG, "saveWebAuthBlob refused: blob user id != token subject")
                    return
                }
                val uid = blobUid ?: subject
                if (uid != null && !prevUid.isNullOrBlank() && uid != prevUid) {
                    // Account switch detected: purge previous account's profile & rotation state
                    currentUserName = null
                    currentUserHandle = null
                    lastRefreshSuccessAtMs = 0L
                    profileIdCache.clear()
                    editor.remove("display_name")
                        .remove("username")
                        .remove("phone_number")
                    .remove("avatar_url")
                        .putLong(KEY_LAST_NATIVE_ROTATION_MS, 0L)
                    if (com.banterlore.app.feed.FeedSessionPolicy.shouldClearRefreshToken(
                            prevUid, uid, rt
                        )
                    ) {
                        currentRefreshToken = null
                        editor.remove("refresh_token")
                    }
                }
                if (uid != null) {
                    currentUserId = uid
                    editor.putString("user_id", uid)
                }
                if (at != null) {
                    currentUserToken = at
                    editor.putString("access_token", at)
                }
                if (rt != null) {
                    currentRefreshToken = rt
                    editor.putString("refresh_token", rt)
                }
            } catch (e: Exception) {
                Log.w(TAG, "saveWebAuthBlob parse notice: ${e.message}")
            }
            editor.commit()
        }
    }

    @JvmStatic
    fun getWebAuthBlob(context: Context, key: String): String {
        synchronized(authLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_EXPLICIT_LOGOUT, false)) {
                return ""
            }
            init(context)
            val storedBlob = prefs.getString(KEY_WEB_AUTH_BLOB, null)
            val nativeUid = currentUserId?.takeIf { it.isNotBlank() } ?: prefs.getString("user_id", null)
            val nativeAt = currentUserToken?.takeIf { it.isNotBlank() } ?: prefs.getString("access_token", null)
            val nativeRt = currentRefreshToken?.takeIf { it.isNotBlank() } ?: prefs.getString("refresh_token", null)

            if (!storedBlob.isNullOrBlank() && storedBlob.trim().startsWith("{")) {
                val storedUid = try {
                    JSONObject(storedBlob).optJSONObject("user")?.optString("id", "")?.takeIf { it.isNotBlank() }
                } catch (_: Exception) { null }
                val canPatchWithNative = storedUid.isNullOrBlank() || (!nativeUid.isNullOrBlank() && storedUid == nativeUid)
                if (canPatchWithNative) {
                    val patched = patchBlobWithTokens(storedBlob, nativeUid, nativeAt, nativeRt)
                    if (!patched.isNullOrBlank()) {
                        if (patched != storedBlob) {
                            prefs.edit().putString(KEY_WEB_AUTH_BLOB, patched).commit()
                        }
                        return patched
                    }
                }
                if (com.banterlore.app.feed.FeedSessionPolicy.isForeignAuthBlob(storedUid, nativeUid)) {
                    // The stored blob belongs to the PREVIOUS account.
                    // Returning it (the old behaviour) re-authenticated the
                    // web layer as that account after a switch. Drop it and
                    // fall through to synthesizing from the native session.
                    prefs.edit().remove(KEY_WEB_AUTH_BLOB).remove(KEY_WEB_AUTH_KEY).commit()
                } else {
                    return storedBlob
                }
            }

            if (!nativeUid.isNullOrBlank() && !nativeAt.isNullOrBlank() && !nativeRt.isNullOrBlank()) {
                val synthesized = patchBlobWithTokens(null, nativeUid, nativeAt, nativeRt)
                if (!synthesized.isNullOrBlank()) {
                    prefs.edit().putString(KEY_WEB_AUTH_BLOB, synthesized).commit()
                    return synthesized
                }
            }
            return ""
        }
    }

    @JvmStatic
    fun removeWebAuthBlob(context: Context, key: String, isExplicit: Boolean) {
        if (!isExplicit) return
        synchronized(authLock) {
            currentUserId = null
            currentUserToken = null
            currentRefreshToken = null
            currentUserName = null
            currentUserHandle = null
            lastRefreshSuccessAtMs = 0L
            profileIdCache.clear()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("user_id")
                .remove("access_token")
                .remove("refresh_token")
                .remove("display_name")
                .remove("username")
                .remove("phone_number")
                .remove("avatar_url")
                .remove(KEY_WEB_AUTH_BLOB)
                .remove(KEY_WEB_AUTH_KEY)
                .remove(KEY_LAST_NATIVE_ROTATION_MS)
                .putBoolean(KEY_EXPLICIT_LOGOUT, true)
                .commit()
        }
    }

    @JvmStatic
    fun getNativeSessionJson(context: Context): String {
        synchronized(authLock) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_EXPLICIT_LOGOUT, false)) return ""
            init(context)
            val uid = currentUserId?.takeIf { it.isNotBlank() } ?: prefs.getString("user_id", null)
            val at = currentUserToken?.takeIf { it.isNotBlank() } ?: prefs.getString("access_token", null)
            val rt = currentRefreshToken?.takeIf { it.isNotBlank() } ?: prefs.getString("refresh_token", null)
            if (at.isNullOrBlank() || rt.isNullOrBlank()) return ""
            val subject = extractJwtSub(at)
            if (!uid.isNullOrBlank() && subject != null && subject != uid) return ""
            return try {
                JSONObject().apply {
                    put("userId", uid ?: "")
                    put("accessToken", at)
                    put("refreshToken", rt)
                    put("rotationMs", prefs.getLong(KEY_LAST_NATIVE_ROTATION_MS, 0L))
                }.toString()
            } catch (_: Exception) {
                ""
            }
        }
    }

    @JvmStatic
    fun getLastNativeTokenRotationMs(context: Context): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_NATIVE_ROTATION_MS, 0L)
    }

    @JvmStatic
    fun clearSession(context: Context) {
        synchronized(authLock) {
            currentUserId = null
            currentUserToken = null
            currentRefreshToken = null
            currentUserName = null
            currentUserHandle = null
            lastRefreshSuccessAtMs = 0L
            profileIdCache.clear()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("user_id")
                .remove("access_token")
                .remove("refresh_token")
                .remove("display_name")
                .remove("username")
                .remove("phone_number")
                    .remove("avatar_url")
                .remove(KEY_WEB_AUTH_BLOB)
                .remove(KEY_WEB_AUTH_KEY)
                .remove(KEY_LAST_NATIVE_ROTATION_MS)
                .putBoolean(KEY_EXPLICIT_LOGOUT, true)
                .commit()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun refreshAccessTokenBlocking(context: Context?, force: Boolean = false): String? {
        synchronized(refreshLock) {
            if (context != null) {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_EXPLICIT_LOGOUT, false)) {
                    return null
                }
                init(context)
            }
            val nowMs = System.currentTimeMillis()
            val freshExisting = currentUserToken?.takeIf { it.isNotBlank() && it != ANON_KEY }
            if (!force && freshExisting != null) {
                // Skip unnecessary refresh-token rotation when the current JWT still has >90s left
                // (prevents single-use refresh_token collisions with WebView's Supabase JS client).
                val expSec = extractJwtExp(freshExisting)
                val nowSec = nowMs / 1000L
                if (expSec != null && expSec - nowSec > 90L) {
                    return freshExisting
                }
            }
            // If another thread just rotated the token within the last 10 seconds, reuse it
            // instead of colliding on the previous refresh_token!
            if (freshExisting != null && (nowMs - lastRefreshSuccessAtMs) in 0L..10_000L) {
                return freshExisting
            }

            val rt = currentRefreshToken?.takeIf { it.isNotBlank() } ?: return freshExisting
            val attemptedUserId = currentUserId?.takeIf { it.isNotBlank() }
                ?: context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.getString("user_id", null)
            try {
                val payload = JSONObject().apply { put("refresh_token", rt) }
                val request = Request.Builder()
                    .url("$SUPABASE_URL/auth/v1/token?grant_type=refresh_token")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (resp.isSuccessful && body.trim().startsWith("{")) {
                        val json = JSONObject(body)
                        val newAccess = json.optString("access_token", "").takeIf { it.isNotBlank() }
                        val newRefresh = json.optString("refresh_token", "").takeIf { it.isNotBlank() }
                        val uid = json.optJSONObject("user")?.optString("id", "")?.takeIf { it.isNotBlank() } ?: attemptedUserId
                        if (newAccess != null) {
                            // A logout or account switch may happen while the HTTP refresh is
                            // in flight. Never let the old response recreate that session.
                            if (context != null) {
                                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                val stillSameSession = shouldApplyRefreshResult(
                                    explicitLogout = prefs.getBoolean(KEY_EXPLICIT_LOGOUT, false),
                                    currentRefreshToken = prefs.getString("refresh_token", null) ?: currentRefreshToken,
                                    attemptedRefreshToken = rt,
                                    currentUserId = prefs.getString("user_id", null) ?: currentUserId,
                                    attemptedUserId = attemptedUserId,
                                    returnedUserId = uid
                                )
                                if (!stillSameSession) {
                                    return currentUserToken?.takeIf {
                                        isAccessTokenUsable(extractJwtExp(it), System.currentTimeMillis() / 1000L)
                                    }
                                }
                            }
                            lastRefreshSuccessAtMs = System.currentTimeMillis()
                            if (context != null) {
                                persistSession(context, uid, newAccess, null, null, newRefresh ?: rt, true)
                            } else {
                                currentUserToken = newAccess
                                if (newRefresh != null) currentRefreshToken = newRefresh
                            }
                            return newAccess
                        }
                    } else {
                        Log.w(TAG, "refreshAccessToken non-2xx code=${resp.code}: $body")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "refreshAccessToken error: ${e.message}")
            }
            // Never hand an expired or unverifiable access token back to callers after a
            // failed refresh. Keep the refresh token persisted so a later retry can recover,
            // but do not let requests reuse a stale JWT.
            return freshExisting?.takeIf {
                isAccessTokenUsable(extractJwtExp(it), System.currentTimeMillis() / 1000L)
            }
        }
    }

    suspend fun refreshAccessToken(context: Context?, force: Boolean = false): String? = withContext(Dispatchers.IO) {
        refreshAccessTokenBlocking(context, force)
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

    private class FileSliceRequestBody(
        private val file: File,
        private val contentTypeValue: okhttp3.MediaType,
        private val offset: Long,
        private val length: Long
    ) : okhttp3.RequestBody() {
        override fun contentType() = contentTypeValue
        override fun contentLength() = length
        override fun writeTo(sink: okio.BufferedSink) {
            java.io.RandomAccessFile(file, "r").use { input ->
                input.seek(offset)
                val buffer = ByteArray(128 * 1024)
                var remaining = length
                while (remaining > 0L) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read <= 0) throw java.io.EOFException("Unexpected end of staged upload file")
                    sink.write(buffer, 0, read)
                    remaining -= read.toLong()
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
    ): String? {
        return uploadFileToBucketDetailed(
            context = null,
            bucket = bucket,
            path = path,
            file = file,
            mimeType = mimeType,
            authTokenOverride = authTokenOverride,
            onProgress = onProgress
        ).publicUrl
    }

    suspend fun uploadFileToBucketDetailed(
        context: Context?,
        bucket: String,
        path: String,
        file: File,
        mimeType: String,
        authTokenOverride: String? = null,
        onProgress: ((Int) -> Unit)? = null
    ): UploadResult = withContext(Dispatchers.IO) {
        try {
            if (context != null) init(context)
            if (!file.exists() || file.length() <= 0L) {
                Log.e(TAG, "Upload file does not exist or is empty: ${file.absolutePath}")
                return@withContext UploadResult(null, 400, true, "Selected media file could not be read.")
            }
            val safeMime = mimeType.trim().ifBlank { "application/octet-stream" }
            val mediaType = safeMime.toMediaType()
            val cleanBucket = bucket.trim('/')
            val cleanPath = path.trimStart('/')
            val r2Key = "$cleanBucket/$cleanPath"
            val cacheControl = "public, max-age=31536000, immutable"

            var effectiveToken = authTokenOverride?.takeIf { it.isNotBlank() && it != ANON_KEY }
                ?: currentUserToken?.takeIf { it.isNotBlank() && it != ANON_KEY }
            if (effectiveToken == null && context != null) {
                effectiveToken = refreshAccessToken(context)
            }
            if (effectiveToken.isNullOrBlank()) {
                return@withContext UploadResult(null, 401, true, "Your session expired. Please sign in again.")
            }

            var triedRefresh = false
            val maxAttempts = 3
            var lastCode = 0
            var lastMsg = "Could not upload media file to storage."

            for (attempt in 1..maxAttempts) {
                try {
                    val signPayload = JSONObject().apply {
                        put("action", "sign-upload")
                        put("key", r2Key)
                        put("contentType", safeMime)
                        put("fileSize", file.length())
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
                    val signResp = httpClient.executeSnapshot(signRequest)
                    signCode = signResp.code
                    signOk = signResp.isSuccessful
                    signBodyStr = signResp.body

                    // If token is expired, refresh via refresh_token ONCE (never downgrade to ANON_KEY)
                    if (!signOk && (signCode == 401 || signCode == 403)) {
                        if (!triedRefresh && context != null) {
                            triedRefresh = true
                            val refreshed = refreshAccessToken(context)
                            if (!refreshed.isNullOrBlank()) {
                                effectiveToken = refreshed
                                val retrySignReq = Request.Builder()
                                    .url("$SUPABASE_URL/functions/v1/r2-storage")
                                    .addHeader("apikey", ANON_KEY)
                                    .addHeader("Authorization", "Bearer $effectiveToken")
                                    .addHeader("Content-Type", "application/json")
                                    .post(signPayload.toString().toRequestBody("application/json".toMediaType()))
                                    .build()
                                val retryResp = httpClient.executeSnapshot(retrySignReq)
                                signCode = retryResp.code
                                signOk = retryResp.isSuccessful
                                signBodyStr = retryResp.body
                            }
                        }
                        if (!signOk && (signCode == 401 || signCode == 403)) {
                            Log.e(TAG, "r2-storage sign-upload unauthorized ($r2Key) code=$signCode: $signBodyStr")
                            return@withContext UploadResult(
                                publicUrl = null,
                                httpCode = signCode,
                                isPermanentError = true,
                                errorMessage = "Your session expired. Please sign in again."
                            )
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
                                .addHeader("Content-Type", safeMime)
                                .addHeader("Cache-Control", cacheControl)
                                .put(putBody)
                                .build()
                            val putResp = uploadHttpClient.executeSnapshot(putRequest)
                            if (putResp.isSuccessful) {
                                onProgress?.invoke(100)
                                val finalUrl = normalizeR2PublicUrl(rawPublicUrl, cleanBucket, cleanPath)
                                return@withContext UploadResult(finalUrl, putResp.code, false, null)
                            } else {
                                lastCode = putResp.code
                                lastMsg = "Storage rejected upload (${putResp.code})."
                                Log.e(TAG, "R2 PUT failed ($r2Key) attempt=$attempt/$maxAttempts code=${putResp.code}: ${putResp.body}")
                                if (putResp.code == 400 || putResp.code == 413) {
                                    return@withContext UploadResult(null, putResp.code, true, lastMsg)
                                }
                            }
                        } else {
                            lastMsg = "Storage returned an invalid upload link."
                            Log.w(TAG, "r2-storage returned invalid uploadUrl ($r2Key) attempt=$attempt/$maxAttempts")
                        }
                    } else {
                        lastCode = signCode
                        lastMsg = "Storage service error ($signCode)."
                        Log.w(TAG, "r2-storage sign-upload non-2xx ($r2Key) attempt=$attempt/$maxAttempts code=$signCode: $signBodyStr")
                        if (signCode in 400..499 && signCode != 408 && signCode != 429) {
                            return@withContext UploadResult(null, signCode, true, lastMsg)
                        }
                    }
                } catch (r2Ex: Exception) {
                    lastMsg = r2Ex.message ?: "Network error while uploading media."
                    Log.w(TAG, "R2 sign-upload/PUT exception ($r2Key) attempt=$attempt/$maxAttempts: ${r2Ex.message}")
                }

                if (attempt < maxAttempts) {
                    delay(800L * attempt)
                }
            }

            Log.e(TAG, "R2 upload failed after $maxAttempts attempts ($r2Key)")
            return@withContext UploadResult(null, lastCode, false, lastMsg)
        } catch (e: Exception) {
            Log.e(TAG, "Exception during R2 upload: ${e.message}", e)
            return@withContext UploadResult(null, 0, false, e.message ?: "Upload failed")
        }
    }

    suspend fun uploadFileToBucketResumableDetailed(
        context: Context,
        bucket: String,
        path: String,
        file: File,
        mimeType: String,
        uploadSessionKey: String,
        authTokenOverride: String? = null,
        onProgress: ((Int) -> Unit)? = null
    ): UploadResult = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) {
            return@withContext UploadResult(null, 400, true, "Selected media file could not be read.")
        }
        if (file.length() <= 8L * 1024L * 1024L) {
            return@withContext uploadFileToBucketDetailed(context, bucket, path, file, mimeType, authTokenOverride, onProgress)
        }
        try {
            init(context)
            var token = authTokenOverride?.takeIf { it.isNotBlank() && it != ANON_KEY }
                ?: currentUserToken?.takeIf { it.isNotBlank() && it != ANON_KEY }
                ?: refreshAccessToken(context)
            if (token.isNullOrBlank() || token == ANON_KEY) {
                return@withContext UploadResult(null, 401, true, "Your session expired. Please sign in again.")
            }
            val cleanBucket = bucket.trim('/')
            val cleanPath = path.trimStart('/')
            val r2Key = "$cleanBucket/$cleanPath"
            val cacheControl = "public, max-age=31536000, immutable"
            val prefs = context.getSharedPreferences("banterlore_r2_multipart", Context.MODE_PRIVATE)
            val stateKey = "upload_" + uploadSessionKey.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(100) +
                "_" + Integer.toHexString(r2Key.hashCode())
            val completedUrl = prefs.getString(stateKey + "_completed", null)
            if (!completedUrl.isNullOrBlank()) {
                onProgress?.invoke(100)
                return@withContext UploadResult(completedUrl, 200, false, null)
            }

            suspend fun callStorage(payload: JSONObject): Pair<Int, JSONObject?> {
                fun buildRequest(): Request = Request.Builder()
                    .url("$SUPABASE_URL/functions/v1/r2-storage")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                var code = 0
                var json: JSONObject? = null
                val response = httpClient.executeSnapshot(buildRequest())
                code = response.code
                json = try { JSONObject(response.body) } catch (_: Exception) { null }
                if ((code == 401 || code == 403) && context != null) {
                    val refreshed = refreshAccessToken(context)
                    if (!refreshed.isNullOrBlank()) {
                        token = refreshed
                        val retry = httpClient.executeSnapshot(buildRequest())
                        code = retry.code
                        json = try { JSONObject(retry.body) } catch (_: Exception) { null }
                    }
                }
                return code to json
            }

            var multipartId = prefs.getString(stateKey, null)
            var publicUrl = "https://assets.buzzbee.company/$r2Key"
            if (multipartId.isNullOrBlank()) {
                val createPayload = JSONObject().apply {
                    put("action", "create-multipart")
                    put("key", r2Key)
                    put("contentType", mimeType)
                    put("fileSize", file.length())
                    put("cacheControl", cacheControl)
                }
                val (code, json) = callStorage(createPayload)
                multipartId = json?.optString("uploadId", "")?.takeIf { it.isNotBlank() }
                if (code !in 200..299 || multipartId.isNullOrBlank()) {
                    return@withContext UploadResult(null, code, code in 400..499 && code != 408 && code != 429, json?.optString("error") ?: "Could not start resumable upload.")
                }
                publicUrl = json?.optString("publicUrl", publicUrl) ?: publicUrl
                prefs.edit().putString(stateKey, multipartId).putString(stateKey + "_key", r2Key).commit()
            }

            var listPayload = JSONObject().apply {
                put("action", "list-multipart")
                put("key", r2Key)
                put("uploadId", multipartId)
            }
            var listResponse = callStorage(listPayload)
            var listCode = listResponse.first
            var listJson = listResponse.second
            if (listCode == 404) {
                val headPayload = JSONObject().apply { put("action", "head-object"); put("key", r2Key) }
                val (headCode, headJson) = callStorage(headPayload)
                if (headCode in 200..299 && headJson?.optBoolean("exists") == true) {
                    val recoveredUrl = normalizeR2PublicUrl(headJson.optString("publicUrl", publicUrl), cleanBucket, cleanPath)
                    prefs.edit().remove(stateKey).remove(stateKey + "_key").putString(stateKey + "_completed", recoveredUrl).commit()
                    onProgress?.invoke(100)
                    return@withContext UploadResult(recoveredUrl, 200, false, null)
                }
                if (headCode == 404 || (headCode in 200..299 && headJson?.optBoolean("exists") == false)) {
                    // R2 may have expired or an earlier cancellation may have aborted this
                    // multipart ID. Start a fresh session rather than treating a recoverable
                    // stale checkpoint as a permanent upload failure.
                    prefs.edit().remove(stateKey).remove(stateKey + "_key").remove(stateKey + "_completed").commit()
                    val createPayload = JSONObject().apply {
                        put("action", "create-multipart")
                        put("key", r2Key)
                        put("contentType", mimeType)
                        put("fileSize", file.length())
                        put("cacheControl", cacheControl)
                    }
                    val (createCode, createJson) = callStorage(createPayload)
                    val freshMultipartId = createJson?.optString("uploadId", "")?.takeIf { it.isNotBlank() }
                    if (createCode !in 200..299 || freshMultipartId.isNullOrBlank()) {
                        return@withContext UploadResult(null, createCode, createCode in 400..499 && createCode != 408 && createCode != 429, createJson?.optString("error") ?: "Could not restart resumable upload.")
                    }
                    multipartId = freshMultipartId
                    publicUrl = createJson?.optString("publicUrl", publicUrl) ?: publicUrl
                    prefs.edit().putString(stateKey, multipartId).putString(stateKey + "_key", r2Key).commit()
                    listPayload = JSONObject().apply {
                        put("action", "list-multipart")
                        put("key", r2Key)
                        put("uploadId", multipartId)
                    }
                    listResponse = callStorage(listPayload)
                    listCode = listResponse.first
                    listJson = listResponse.second
                }
            }
            if (listCode !in 200..299 || listJson == null) {
                return@withContext UploadResult(null, listCode, listCode in 400..499 && listCode != 408 && listCode != 429, listJson?.optString("error") ?: "Could not resume R2 upload.")
            }
            val uploadedParts = listJson.optJSONArray("parts") ?: org.json.JSONArray()
            val etags = LinkedHashMap<Int, String>()
            var uploadedBytes = 0L
            for (i in 0 until uploadedParts.length()) {
                val part = uploadedParts.optJSONObject(i) ?: continue
                val number = part.optInt("partNumber", 0)
                val etag = part.optString("etag", "")
                if (number > 0 && etag.isNotBlank()) {
                    etags[number] = etag
                    val size = part.optLong("size", 0L)
                    uploadedBytes += if (size > 0L) size else minOf(8L * 1024L * 1024L, (file.length() - (number - 1L) * 8L * 1024L * 1024L).coerceAtLeast(0L))
                }
            }

            val partSize = 8L * 1024L * 1024L
            val totalParts = ((file.length() + partSize - 1L) / partSize).toInt()
            if (totalParts > 10000) return@withContext UploadResult(null, 413, true, "This media file is too large for resumable upload.")
            for (partNumber in 1..totalParts) {
                if (etags.containsKey(partNumber)) continue
                val offset = (partNumber - 1L) * partSize
                val length = minOf(partSize, file.length() - offset)
                val signPayload = JSONObject().apply {
                    put("action", "sign-part")
                    put("key", r2Key)
                    put("uploadId", multipartId)
                    put("partNumber", partNumber)
                }
                val (signCode, signJson) = callStorage(signPayload)
                val partUrl = signJson?.optString("uploadUrl", "") ?: ""
                if (signCode !in 200..299 || !partUrl.startsWith("https://")) {
                    return@withContext UploadResult(null, signCode, signCode in 400..499 && signCode != 408 && signCode != 429, signJson?.optString("error") ?: "Could not prepare resumable upload part.")
                }
                val partBody = FileSliceRequestBody(file, mimeType.toMediaType(), offset, length)
                val putRequest = Request.Builder().url(partUrl).put(partBody).build()
                val response = uploadHttpClient.executeSnapshot(putRequest)
                if (!response.isSuccessful) {
                    return@withContext UploadResult(null, response.code, response.code in 400..499 && response.code != 408 && response.code != 429, "R2 rejected upload part $partNumber.")
                }
                val etag = response.etag?.trim().orEmpty()
                if (etag.isBlank()) return@withContext UploadResult(null, response.code, false, "R2 did not return an upload part ETag.")
                etags[partNumber] = etag
                uploadedBytes += length
                onProgress?.invoke(((uploadedBytes * 100L) / file.length()).toInt().coerceIn(0, 99))
            }

            val partsJson = org.json.JSONArray()
            etags.toSortedMap().forEach { (number, etag) ->
                partsJson.put(JSONObject().apply { put("partNumber", number); put("etag", etag) })
            }
            val completePayload = JSONObject().apply {
                put("action", "complete-multipart")
                put("key", r2Key)
                put("uploadId", multipartId)
                put("parts", partsJson)
            }
            val (completeCode, completeJson) = callStorage(completePayload)
            if (completeCode !in 200..299 || completeJson?.optBoolean("ok") != true) {
                return@withContext UploadResult(null, completeCode, completeCode in 400..499 && completeCode != 408 && completeCode != 429, completeJson?.optString("error") ?: "Could not finalize R2 upload.")
            }
            val finalUrl = normalizeR2PublicUrl(completeJson?.optString("publicUrl", publicUrl) ?: publicUrl, cleanBucket, cleanPath)
            prefs.edit().remove(stateKey).remove(stateKey + "_key").putString(stateKey + "_completed", finalUrl).commit()
            onProgress?.invoke(100)
            UploadResult(finalUrl, completeCode, false, null)
        } catch (e: Exception) {
            Log.e(TAG, "Resumable R2 upload failed: ${e.message}", e)
            UploadResult(null, 0, false, e.message ?: "Resumable upload failed.")
        }
    }

    suspend fun abortResumableUploadSessions(
        context: Context,
        uploadId: String,
        authTokenOverride: String? = null
    ) = withContext(Dispatchers.IO) {
        val safeId = uploadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(100)
        val prefs = context.getSharedPreferences("banterlore_r2_multipart", Context.MODE_PRIVATE)
        val prefix = "upload_${safeId}"
        var token = authTokenOverride?.takeIf { it.isNotBlank() && it != ANON_KEY }
            ?: currentUserToken?.takeIf { it.isNotBlank() && it != ANON_KEY }
            ?: refreshAccessToken(context)
        if (token.isNullOrBlank() || token == ANON_KEY) return@withContext
        val sessionKeys = prefs.all.keys.filter {
            it.startsWith(prefix) && !it.endsWith("_key") && !it.endsWith("_completed")
        }
        for (stateKey in sessionKeys) {
            val multipartId = prefs.getString(stateKey, null)?.takeIf { it.isNotBlank() } ?: continue
            val objectKey = prefs.getString(stateKey + "_key", null)?.takeIf { it.isNotBlank() } ?: continue
            try {
                val payload = JSONObject().apply {
                    put("action", "abort-multipart")
                    put("key", objectKey)
                    put("uploadId", multipartId)
                }
                var aborted = false
                var lastCode = 0
                for (attempt in 0..1) {
                    val request = Request.Builder()
                        .url("$SUPABASE_URL/functions/v1/r2-storage")
                        .addHeader("apikey", ANON_KEY)
                        .addHeader("Authorization", "Bearer $token")
                        .addHeader("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    val response = withTimeout(15_000L) { httpClient.executeSnapshot(request) }
                    lastCode = response.code
                    if (response.isSuccessful || response.code == 404) {
                        aborted = true
                    } else if ((response.code == 401 || response.code == 403) && attempt == 0) {
                        val refreshed = refreshAccessToken(context)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                        } else {
                            lastCode = response.code
                        }
                    }
                    if (aborted) break
                    if (attempt == 0 && (lastCode == 401 || lastCode == 403)) continue
                    break
                }
                if (aborted) {
                    prefs.edit().remove(stateKey).remove(stateKey + "_key").apply()
                } else {
                    Log.w(TAG, "Could not abort multipart upload for $stateKey: HTTP $lastCode")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Multipart abort deferred for $stateKey: ${e.message}")
            }
        }
    }

    fun clearResumableUploadState(context: Context, uploadId: String) {
        val safeId = uploadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(100)
        val prefs = context.getSharedPreferences("banterlore_r2_multipart", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("upload_${safeId}") }.forEach { editor.remove(it) }
        editor.apply()
    }

    suspend fun submitCreatorPost(
        context: Context,
        payload: JSONObject,
        authTokenOverride: String? = null
    ): RowInsertResult = withContext(Dispatchers.IO) {
        try {
            init(context)
            var token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken
            if (token.isNullOrBlank() || token == ANON_KEY) {
                token = refreshAccessToken(context)
            }
            if (token.isNullOrBlank() || token == ANON_KEY) {
                return@withContext RowInsertResult(null, 401, "Sign in to submit this post.", true)
            }
            val expectedUserId = extractJwtSub(token) ?: currentUserId
            for (attempt in 0..1) {
                val request = Request.Builder()
                    .url("$SUPABASE_URL/functions/v1/creator-upload-submit")
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                var retryWithFreshToken = false
                val response = httpClient.executeSnapshot(request)
                val body = response.body
                if (response.isSuccessful) {
                    val root = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                    val post = root.optJSONObject("post")
                    if (root.optBoolean("ok") && post != null) {
                        return@withContext RowInsertResult(post, response.code, "", false)
                    }
                }
                if (attempt == 0 && (response.code == 401 || response.code == 403)) {
                    val refreshed = refreshAccessToken(context)
                    if (!refreshed.isNullOrBlank() &&
                        !expectedUserId.isNullOrBlank() &&
                        extractJwtSub(refreshed) == expectedUserId &&
                        refreshed != token
                    ) {
                        token = refreshed
                        retryWithFreshToken = true
                    }
                }
                if (!retryWithFreshToken) {
                    val permanent = response.code in 400..499 && response.code != 408 && response.code != 429
                    return@withContext RowInsertResult(null, response.code, body, permanent)
                }
                if (!retryWithFreshToken) break
            }
            return@withContext RowInsertResult(null, 401, "Your session changed while the post was being submitted. Please sign in again.", true)
        } catch (e: Exception) {
            Log.e(TAG, "Creator post submission failed: ${e.message}", e)
            return@withContext RowInsertResult(null, 0, e.message ?: "Post submission failed", false)
        }
    }

    suspend fun insertRow(
        table: String,
        rowJson: JSONObject,
        authTokenOverride: String? = null
    ): JSONObject? {
        return insertRowDetailed(null, table, rowJson, authTokenOverride).data
    }

    @JvmStatic
    fun extractJwtSub(token: String?): String? {
        if (token.isNullOrBlank()) return null
        return try {
            val parts = token.split(".")
            if (parts.size >= 2) {
                val decoded = String(android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING))
                val obj = JSONObject(decoded)
                obj.optString("sub", "").takeIf { it.isNotBlank() }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun insertRowDetailed(
        context: Context?,
        table: String,
        rowJson: JSONObject,
        authTokenOverride: String? = null
    ): RowInsertResult = withContext(Dispatchers.IO) {
        try {
            if (context != null) init(context)
            var token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
            val body = rowJson.toString().toRequestBody("application/json".toMediaType())
            val url = "$SUPABASE_URL/rest/v1/$table"

            for (attempt in 0..1) {
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=representation")
                    .post(body)
                    .build()

                var retryWithNewToken = false
                val response = httpClient.executeSnapshot(request)
                val respBody = response.body
                if (response.isSuccessful) {
                    val trimmed = respBody.trim()
                    val parsed = when {
                        trimmed.startsWith("[") -> {
                            val arr = JSONArray(trimmed)
                            if (arr.length() > 0) arr.getJSONObject(0) else rowJson
                        }
                        trimmed.startsWith("{") -> JSONObject(trimmed)
                        else -> rowJson
                    }
                    return@withContext RowInsertResult(parsed, response.code, "", false)
                }
                if (attempt == 0 && (response.code == 401 || response.code == 403 || respBody.contains("42501") || respBody.contains("JWT", ignoreCase = true)) && context != null) {
                    val refreshed = refreshAccessToken(context)
                    if (!refreshed.isNullOrBlank() && refreshed != token) {
                        token = refreshed
                        retryWithNewToken = true
                    }
                }
                if (!retryWithNewToken) {
                    // If SELECT RLS blocked return=representation, try return=minimal (like stories.insert)
                    if (respBody.contains("42501") || respBody.contains("row-level security", ignoreCase = true) || respBody.contains("PGRST116")) {
                        val minReq = Request.Builder()
                            .url(url)
                            .addHeader("apikey", ANON_KEY)
                            .addHeader("Authorization", "Bearer $token")
                            .addHeader("Content-Type", "application/json")
                            .addHeader("Prefer", "return=minimal")
                            .post(body)
                            .build()
                        val minResp = httpClient.executeSnapshot(minReq)
                        if (minResp.isSuccessful) {
                            return@withContext RowInsertResult(rowJson, minResp.code, "", false)
                        }
                    }
                    val perm = response.code in 400..499 && response.code != 408 && response.code != 429
                    Log.e(TAG, "Insert failed ($table) code=" + response.code + ": " + respBody)
                    return@withContext RowInsertResult(null, response.code, respBody, perm)
                }
            }
            return@withContext RowInsertResult(null, 401, "Unauthorized", true)
        } catch (e: Exception) {
            Log.e(TAG, "Exception inserting into $table: ${e.message}", e)
            return@withContext RowInsertResult(null, 0, e.message ?: "", false)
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

    suspend fun resolveProfileId(
        userId: String?,
        authTokenOverride: String? = null,
        context: Context? = null
    ): String? = withContext(Dispatchers.IO) {
        if (userId.isNullOrBlank()) return@withContext null
        profileIdCache[userId]?.let { return@withContext it }
        if (context != null) init(context)

        var token = authTokenOverride?.takeIf { it.isNotBlank() } ?: currentUserToken ?: ANON_KEY
        try {
            val lookupUrl = "$SUPABASE_URL/rest/v1/profiles?or=(user_id.eq.$userId,id.eq.$userId)&select=id,user_id&limit=1"
            for (attempt in 0..1) {
                val req = Request.Builder()
                    .url(lookupUrl)
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()

                var retryLookup = false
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
                    } else if (attempt == 0 && (resp.code == 401 || resp.code == 403) && context != null) {
                        val refreshed = refreshAccessToken(context)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            retryLookup = true
                        }
                    }
                }
                if (!retryLookup) break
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
                    } else if ((createResp.code == 401 || createResp.code == 403) && attempt == 0 && context != null) {
                        val refreshed = refreshAccessToken(context)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                        } else {
                            shouldBreak = true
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

    suspend fun updateProfile(
        userId: String,
        profileJson: JSONObject,
        context: Context? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            if (context != null) init(context)
            var token = currentUserToken ?: ANON_KEY
            val checkUrl = "$SUPABASE_URL/rest/v1/profiles?user_id=eq.$userId&select=id&limit=1"

            var existingId: String? = null
            for (attempt in 0..1) {
                val checkReq = Request.Builder()
                    .url(checkUrl)
                    .addHeader("apikey", ANON_KEY)
                    .addHeader("Authorization", "Bearer $token")
                    .build()

                var retryCheck = false
                httpClient.newCall(checkReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        if (arr.length() > 0) {
                            existingId = arr.getJSONObject(0).optString("id", "").takeIf { it.isNotBlank() }
                        }
                    } else if (attempt == 0 && (resp.code == 401 || resp.code == 403) && context != null) {
                        val refreshed = refreshAccessToken(context)
                        if (!refreshed.isNullOrBlank() && refreshed != token) {
                            token = refreshed
                            retryCheck = true
                        }
                    }
                }
                if (!retryCheck) break
            }

            if (existingId != null) {
                profileIdCache[userId] = existingId!!
                val body = profileJson.toString().toRequestBody("application/json".toMediaType())
                for (attempt in 0..1) {
                    val request = Request.Builder()
                        .url("$SUPABASE_URL/rest/v1/profiles?user_id=eq.$userId")
                        .addHeader("apikey", ANON_KEY)
                        .addHeader("Authorization", "Bearer $token")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", "resolution=merge-duplicates")
                        .patch(body)
                        .build()

                    var retryPatch = false
                    httpClient.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            return@withContext true
                        }
                        if (attempt == 0 && (response.code == 401 || response.code == 403) && context != null) {
                            val refreshed = refreshAccessToken(context)
                            if (!refreshed.isNullOrBlank() && refreshed != token) {
                                token = refreshed
                                retryPatch = true
                            }
                        }
                        if (!retryPatch) {
                            Log.e(TAG, "updateProfile PATCH failed code=${response.code}: ${response.body?.string()}")
                            return@withContext false
                        }
                    }
                }
                return@withContext false
            } else {
                val insertJson = JSONObject(profileJson.toString())
                insertJson.put("user_id", userId)
                val body = insertJson.toString().toRequestBody("application/json".toMediaType())
                for (attempt in 0..1) {
                    val request = Request.Builder()
                        .url("$SUPABASE_URL/rest/v1/profiles")
                        .addHeader("apikey", ANON_KEY)
                        .addHeader("Authorization", "Bearer $token")
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Prefer", "return=representation")
                        .post(body)
                        .build()
                    var retryPost = false
                    httpClient.newCall(request).execute().use { response ->
                        val respStr = response.body?.string() ?: ""
                        if (response.isSuccessful) {
                            val arr = if (respStr.trim().startsWith("[")) JSONArray(respStr) else null
                            val newId = arr?.optJSONObject(0)?.optString("id", "")
                            if (!newId.isNullOrBlank()) profileIdCache[userId] = newId
                            return@withContext true
                        }
                        if (attempt == 0 && (response.code == 401 || response.code == 403) && context != null) {
                            val refreshed = refreshAccessToken(context)
                            if (!refreshed.isNullOrBlank() && refreshed != token) {
                                token = refreshed
                                retryPost = true
                            }
                        }
                        if (!retryPost) {
                            Log.e(TAG, "updateProfile POST failed code=${response.code}: $respStr")
                            return@withContext false
                        }
                    }
                }
                return@withContext false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating profile: ${e.message}")
            return@withContext false
        }
    }
}


/**
 * Returns whether a JWT has enough verified lifetime left for a request.
 * A missing expiry is treated as unusable because it cannot be safely bounded.
 */
internal fun isAccessTokenUsable(
    expirationEpochSeconds: Long?,
    nowEpochSeconds: Long,
    minimumValiditySeconds: Long = 90L
): Boolean {
    if (expirationEpochSeconds == null || minimumValiditySeconds < 0L) return false
    return expirationEpochSeconds - nowEpochSeconds > minimumValiditySeconds
}

/**
 * Guards against a late refresh response resurrecting a logged-out or switched account.
 */
internal fun shouldApplyRefreshResult(
    explicitLogout: Boolean,
    currentRefreshToken: String?,
    attemptedRefreshToken: String,
    currentUserId: String? = null,
    attemptedUserId: String? = null,
    returnedUserId: String? = null
): Boolean = !explicitLogout &&
    !attemptedRefreshToken.isBlank() &&
    currentRefreshToken == attemptedRefreshToken &&
    (attemptedUserId.isNullOrBlank() || (
        currentUserId == attemptedUserId &&
            (returnedUserId.isNullOrBlank() || returnedUserId == attemptedUserId)
    ))
