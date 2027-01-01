package com.banterlore.app.utils

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.banterlore.app.upload.SupabaseClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Reads the Google Play Install Referrer once after app installation so that
 * deferred deep links (shared posts, profiles, songs, and groups) open directly
 * to the intended screen, while referral invite links are recorded silently in
 * the background using a Play-policy-compliant SHA-256 hashed ANDROID_ID
 * (app-scoped, survives reinstall, reset by factory reset; the server
 * salts it again before storage). One counted invite per device/account.
 */
object InstallReferrerHelper {
    private const val TAG = "InstallReferrerHelper"
    private const val PREFS = "banterlore_install_referrer"
    private const val KEY_CHECKED = "referrer_checked"
    private const val KEY_PENDING_ROUTE = "pending_referrer_route"
    private const val KEY_PENDING_INVITE_REF = "pending_invite_ref"
    private const val KEY_INSTALL_RECORDED = "invite_win_install_attributed"
    private const val KEY_REGISTRATION_RECORDED = "invite_win_registration_credited"
    private const val KEY_INSTALL_BEGIN_MS = "invite_win_install_begin_ms"
    private const val KEY_REFERRER_CLICK_MS = "invite_win_referrer_click_ms"
    private const val KEY_REFERRER_SOURCE_VALID = "invite_win_play_referrer_valid"
    private const val KEY_FALLBACK_DEVICE_ID = "fallback_device_uuid"
    private val jsonMediaType = "application/json".toMediaType()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun checkOnce(context: Context, onDeferredRouteReady: ((String) -> Unit)? = null) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_CHECKED, false)) {
            val savedRef = prefs.getString(KEY_PENDING_INVITE_REF, null)?.takeIf { it.isNotBlank() }
            if (savedRef != null && !prefs.getBoolean(KEY_INSTALL_RECORDED, false)) {
                recordSilentInviteInstall(appContext, savedRef)
            }
            val unconsumed = prefs.getString(KEY_PENDING_ROUTE, null)?.takeIf { it.isNotBlank() }
            if (unconsumed != null) {
                if (unconsumed.startsWith("/join")) {
                    // Never show /join invite popup screen on launch; process silently.
                    prefs.edit().remove(KEY_PENDING_ROUTE).apply()
                } else {
                    onDeferredRouteReady?.invoke(unconsumed)
                }
            }
            return
        }

        try {
            val client = InstallReferrerClient.newBuilder(appContext).build()
            client.startConnection(object : InstallReferrerStateListener {
                override fun onInstallReferrerSetupFinished(responseCode: Int) {
                    try {
                        if (responseCode == InstallReferrerClient.InstallReferrerResponse.OK) {
                            val details = client.installReferrer
                            val rawReferrer = details?.installReferrer ?: ""
                            Log.d(TAG, "Install referrer received: $rawReferrer")
                            prefs.edit().putBoolean(KEY_CHECKED, true).apply()

                            val parsedRoute = parseReferrerToRoute(rawReferrer)
                            val inviteRef = extractInviteRef(rawReferrer, parsedRoute)
                            val isInviteOnlyRoute = parsedRoute.isNullOrBlank() || parsedRoute.startsWith("/join")

                            val editor = prefs.edit()
                            if (!parsedRoute.isNullOrBlank() && !isInviteOnlyRoute) {
                                editor.putString(KEY_PENDING_ROUTE, parsedRoute)
                            } else {
                                editor.remove(KEY_PENDING_ROUTE)
                            }
                            if (!inviteRef.isNullOrBlank()) {
                                val installBeginMs = (details?.installBeginTimestampSeconds ?: 0L) * 1000L
                                val clickMs = (details?.referrerClickTimestampSeconds ?: 0L) * 1000L
                                editor.putString(KEY_PENDING_INVITE_REF, inviteRef)
                                editor.putLong(KEY_INSTALL_BEGIN_MS, installBeginMs)
                                editor.putLong(KEY_REFERRER_CLICK_MS, clickMs)
                                editor.putBoolean(KEY_REFERRER_SOURCE_VALID, installBeginMs > 0L && clickMs > 0L && clickMs <= installBeginMs)
                            } else {
                                editor.remove(KEY_REFERRER_SOURCE_VALID)
                            }
                            editor.apply()

                            if (!inviteRef.isNullOrBlank()) {
                                // Count +1 silently for unique new devices right away (before sign-up)
                                // and notify the link owner, while opening the app normally for this user.
                                recordSilentInviteInstall(appContext, inviteRef)
                            }

                            if (!parsedRoute.isNullOrBlank() && !isInviteOnlyRoute) {
                                onDeferredRouteReady?.invoke(parsedRoute)
                            }
                        } else if (responseCode == InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED ||
                            responseCode == InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR
                        ) {
                            prefs.edit().putBoolean(KEY_CHECKED, true).apply()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Error handling install referrer response: ${e.message}")
                    } finally {
                        try {
                            client.endConnection()
                        } catch (_: Exception) {}
                    }
                }

                override fun onInstallReferrerServiceDisconnected() {
                    // Retry allowed on next cold launch if KEY_CHECKED was not set
                }
            })
        } catch (e: Throwable) {
            Log.w(TAG, "InstallReferrerClient init skipped: ${e.message}")
        }
    }

    @JvmStatic
    @SuppressLint("HardwareIds")
    fun getHashedDeviceId(context: Context): String {
        val appContext = context.applicationContext
        val rawId = try {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
                ?.trim()
                ?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
        } catch (_: Exception) {
            null
        } ?: run {
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.getString(KEY_FALLBACK_DEVICE_ID, null)?.takeIf { it.isNotBlank() } ?: run {
                val generated = "fallback_${UUID.randomUUID()}"
                prefs.edit().putString(KEY_FALLBACK_DEVICE_ID, generated).apply()
                generated
            }
        }
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("banterlore:device:$rawId".toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            rawId
        }
    }

    @JvmStatic
    fun recordSilentInviteInstall(context: Context, inviterRef: String?) {
        val inviterId = inviterRef?.trim().orEmpty()
        if (inviterId.isBlank()) return
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_INSTALL_RECORDED, false)) return
        prefs.edit().putString(KEY_PENDING_INVITE_REF, inviterId).apply()
        if (!prefs.getBoolean(KEY_REFERRER_SOURCE_VALID, false)) {
            Log.d(TAG, "Invite Win install attribution deferred until a verified Play Install Referrer is available")
            return
        }
        Thread {
            try {
                val deviceHash = getHashedDeviceId(appContext)
                val installBeginMs = prefs.getLong(KEY_INSTALL_BEGIN_MS, 0L)
                val clickMs = prefs.getLong(KEY_REFERRER_CLICK_MS, 0L)
                if (installBeginMs <= 0L || clickMs <= 0L || clickMs > installBeginMs) {
                    Log.d(TAG, "Invite Win install attribution requires valid Google Play install and click timestamps")
                    return@Thread
                }
                val requestHash = sha256Hex("capture_install|" + inviterId + "|" + deviceHash + "|" + installBeginMs + "|" + clickMs)
                InviteWinIntegrityHelper.requestToken(appContext, requestHash) { integrityToken, integrityError ->
                    if (integrityToken.isNullOrBlank()) {
                        Log.w(TAG, "Invite Win install attribution deferred: " + (integrityError?.message ?: "Play Integrity unavailable"))
                        return@requestToken
                    }
                    Thread {
                        try {
                            val body = JSONObject()
                                .put("action", "capture_install")
                                .put("inviter_user_id", inviterId)
                                .put("device_hash", deviceHash)
                                .put("install_begin_ms", installBeginMs)
                                .put("referrer_click_ms", clickMs)
                                .put("request_hash", requestHash)
                                .put("integrity_token", integrityToken)
                                .toString()
                            val req = Request.Builder()
                                .url(SupabaseClient.SUPABASE_URL + "/functions/v1/invite-win-attribution")
                                .addHeader("apikey", SupabaseClient.ANON_KEY)
                                .addHeader("Content-Type", "application/json")
                                .post(body.toRequestBody(jsonMediaType))
                                .build()
                            httpClient.newCall(req).execute().use { resp ->
                                val responseText = resp.body?.string().orEmpty()
                                val result = runCatching { JSONObject(responseText) }.getOrNull()
                                if (resp.isSuccessful && result?.optBoolean("success", false) == true) {
                                    prefs.edit().putBoolean(KEY_INSTALL_RECORDED, true).apply()
                                    Log.d(TAG, "Invite Win install attribution: " + result.optString("status"))
                                    val currentToken = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() && it != SupabaseClient.ANON_KEY }
                                    if (currentToken != null) completeInviteWinRegistrationAsync(appContext, currentToken, deviceHash)
                                } else {
                                    Log.w(TAG, "Invite Win install attribution deferred HTTP " + resp.code + ": " + (result?.optString("error") ?: "request rejected"))
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Invite Win install attribution failed: " + e.message)
                        }
                    }.start()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Invite Win install attribution setup failed: " + e.message)
            }
        }.start()
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun completeInviteWinRegistrationAsync(context: Context, accessToken: String, deviceHash: String) {
        val userId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() } ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_REGISTRATION_RECORDED, false)) return
        if (getPendingInviteRef(context).isNullOrBlank()) return
        val requestHash = sha256Hex("complete_registration|" + userId + "|" + deviceHash)
        InviteWinIntegrityHelper.requestToken(context.applicationContext, requestHash) { integrityToken, integrityError ->
            if (integrityToken.isNullOrBlank()) {
                Log.w(TAG, "Invite Win registration attribution deferred: " + (integrityError?.message ?: "Play Integrity unavailable"))
                return@requestToken
            }
            Thread {
                try {
                    val body = JSONObject()
                        .put("action", "complete_registration")
                        .put("device_hash", deviceHash)
                        .put("request_hash", requestHash)
                        .put("integrity_token", integrityToken)
                        .toString()
                    val req = Request.Builder()
                        .url(SupabaseClient.SUPABASE_URL + "/functions/v1/invite-win-attribution")
                        .addHeader("apikey", SupabaseClient.ANON_KEY)
                        .addHeader("Authorization", "Bearer " + accessToken)
                        .addHeader("Content-Type", "application/json")
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val responseText = resp.body?.string().orEmpty()
                        val result = runCatching { JSONObject(responseText) }.getOrNull()
                        if (resp.isSuccessful && result?.optBoolean("success", false) == true) {
                            prefs.edit().putBoolean(KEY_REGISTRATION_RECORDED, true).apply()
                            Log.d(TAG, "Invite Win registration attribution: " + result.optString("status"))
                        } else {
                            Log.w(TAG, "Invite Win registration attribution deferred HTTP " + resp.code + ": " + (result?.optString("error") ?: "request rejected"))
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Invite Win registration attribution failed: " + e.message)
                }
            }.start()
        }
    }

    @JvmStatic
    fun linkDeviceHashToUserAsync(context: Context) {
        val appContext = context.applicationContext
        Thread {
            try {
                SupabaseClient.init(appContext)
                val token = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() && it != SupabaseClient.ANON_KEY }
                    ?: return@Thread
                val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val pendingRef = prefs.getString(KEY_PENDING_INVITE_REF, null)?.takeIf { it.isNotBlank() }
                val installRecorded = prefs.getBoolean(KEY_INSTALL_RECORDED, false)
                if (pendingRef != null && !installRecorded &&
                    prefs.getBoolean(KEY_REFERRER_SOURCE_VALID, false)) {
                    // Capture the Play install first. Registration must not race ahead of
                    // the server-side attribution row, or the invitee can be lost forever.
                    recordSilentInviteInstall(appContext, pendingRef)
                }
                val deviceHash = getHashedDeviceId(appContext)
                // Link through the Play-Integrity-verified Edge action:
                // the server salts the hash and refuses unverified or
                // rotated device hashes (self-invite protection). Only
                // the SHA-256 of the app-scoped ANDROID_ID leaves the
                // device; no raw identifier is sent or stored.
                val userId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
                if (userId == null) return@Thread
                val requestHash = sha256Hex("link_device|" + userId + "|" + deviceHash)
                InviteWinIntegrityHelper.requestToken(appContext, requestHash) { integrityToken, integrityError ->
                    if (integrityToken.isNullOrBlank()) {
                        Log.w(TAG, "Device hash link deferred: " + (integrityError?.message ?: "Play Integrity unavailable"))
                        return@requestToken
                    }
                    Thread {
                        try {
                            val body = JSONObject()
                                .put("action", "link_device")
                                .put("device_hash", deviceHash)
                                .put("request_hash", requestHash)
                                .put("integrity_token", integrityToken)
                                .toString()
                            val req = Request.Builder()
                                .url(SupabaseClient.SUPABASE_URL + "/functions/v1/invite-win-attribution")
                                .addHeader("apikey", SupabaseClient.ANON_KEY)
                                .addHeader("Authorization", "Bearer " + token)
                                .addHeader("Content-Type", "application/json")
                                .post(body.toRequestBody(jsonMediaType))
                                .build()
                            httpClient.newCall(req).execute().use { resp ->
                                Log.d(TAG, "Device hash link status: " + resp.code)
                            }
                            if (prefs.getBoolean(KEY_INSTALL_RECORDED, false)) {
                                completeInviteWinRegistrationAsync(appContext, token, deviceHash)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Device hash link failed: " + e.message)
                        }
                    }.start()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Device hash link failed: ${e.message}")
            }
        }.start()
    }

    @JvmStatic
    fun peekPendingRoute(context: Context): String? {
        val route = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_ROUTE, null)
            ?.takeIf { it.isNotBlank() }
        return if (route?.startsWith("/join") == true) null else route
    }

    @JvmStatic
    fun consumePendingRoute(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val route = prefs.getString(KEY_PENDING_ROUTE, null)?.takeIf { it.isNotBlank() }
        if (route != null) {
            prefs.edit().remove(KEY_PENDING_ROUTE).apply()
        }
        return if (route?.startsWith("/join") == true) null else route
    }

    @JvmStatic
    fun getPendingInviteRef(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_INVITE_REF, null)
            ?.takeIf { it.isNotBlank() }
    }

    @JvmStatic
    fun setPendingInviteRef(context: Context, ref: String?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (ref.isNullOrBlank()) {
            prefs.edit().remove(KEY_PENDING_INVITE_REF).apply()
        } else {
            prefs.edit().putString(KEY_PENDING_INVITE_REF, ref.trim()).remove(KEY_REFERRER_SOURCE_VALID).apply()
        }
    }

    fun parseReferrerToRoute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var decoded = raw.trim()
        // Decode up to 2 times in case an in-app browser double-encoded the Play Store referrer parameter
        repeat(2) {
            if (decoded.contains("%")) {
                try {
                    val next = URLDecoder.decode(decoded, "UTF-8").trim()
                    if (next.isNotBlank()) decoded = next
                } catch (_: Exception) {}
            }
        }

        // Ignore default Play organic UTM strings with no app target
        if (decoded.equals("utm_source=google-play&utm_medium=organic", ignoreCase = true)) {
            return null
        }

        // Support direct path or URL inside referrer
        if (decoded.startsWith("/")) {
            return normalizeRoute(decoded)
        }
        if (decoded.startsWith("http://") || decoded.startsWith("https://") || decoded.startsWith("banterlore://")) {
            return extractRouteFromUri(decoded)
        }

        // Parse key=value pairs (e.g. "route=/join?ref=123" or "ref=123" or "post=uuid")
        val fakeUri = Uri.parse("https://banterlore.app/?$decoded")
        val routeParam = fakeUri.getQueryParameter("route") ?: fakeUri.getQueryParameter("deep_link")
        if (!routeParam.isNullOrBlank()) {
            var cleanRouteParam = routeParam.trim()
            if (cleanRouteParam.contains("%")) {
                try {
                    cleanRouteParam = URLDecoder.decode(cleanRouteParam, "UTF-8").trim()
                } catch (_: Exception) {}
            }
            return extractRouteFromUri(cleanRouteParam) ?: normalizeRoute(cleanRouteParam)
        }

        val postId = fakeUri.getQueryParameter("post")
        if (!postId.isNullOrBlank()) return "/post/${postId.trim()}"

        val songId = fakeUri.getQueryParameter("song")
        if (!songId.isNullOrBlank()) return "/song/${songId.trim()}"

        val userId = fakeUri.getQueryParameter("user") ?: fakeUri.getQueryParameter("profile")
        if (!userId.isNullOrBlank()) return "/user/${userId.trim()}"

        val comicId = fakeUri.getQueryParameter("comic")
        if (!comicId.isNullOrBlank()) return "/comic/${comicId.trim()}"

        val liveId = fakeUri.getQueryParameter("live")
        if (!liveId.isNullOrBlank()) return "/live/${liveId.trim()}"

        val soundId = fakeUri.getQueryParameter("sound")
        if (!soundId.isNullOrBlank()) return "/sound/${soundId.trim()}"

        val hashtag = fakeUri.getQueryParameter("hashtag")
        if (!hashtag.isNullOrBlank()) return "/hashtag/${Uri.encode(hashtag.trim())}"

        val productId = fakeUri.getQueryParameter("product")
        if (!productId.isNullOrBlank()) return "/shop/product/${productId.trim()}"

        val storyId = fakeUri.getQueryParameter("story") ?: fakeUri.getQueryParameter("story_id")
        if (!storyId.isNullOrBlank()) return "/messages?story_id=${Uri.encode(storyId.trim())}"

        val groupId = fakeUri.getQueryParameter("group") ?: fakeUri.getQueryParameter("group_invite")
        if (!groupId.isNullOrBlank()) {
            val codeParam = fakeUri.getQueryParameter("code")
            val codeSuffix = if (!codeParam.isNullOrBlank()) "&code=${Uri.encode(codeParam.trim())}" else ""
            return "/messages?group_invite=${Uri.encode(groupId.trim())}$codeSuffix"
        }

        val refParam = fakeUri.getQueryParameter("ref")
            ?: fakeUri.getQueryParameter("invite")
            ?: fakeUri.getQueryParameter("inviter")
        if (!refParam.isNullOrBlank()) {
            return "/join?ref=${Uri.encode(refParam.trim())}"
        }

        val utmContent = fakeUri.getQueryParameter("utm_content")
        if (!utmContent.isNullOrBlank() && utmContent.startsWith("/")) {
            return normalizeRoute(utmContent)
        }
        return null
    }

    private fun extractRouteFromUri(rawUri: String): String? {
        return try {
            val uri = Uri.parse(rawUri)
            val path = uri.path ?: ""
            val query = uri.query
            if ("banterlore".equals(uri.scheme, ignoreCase = true)) {
                val host = uri.host ?: ""
                if ("open".equals(host, ignoreCase = true)) {
                    val r = uri.getQueryParameter("route")
                    if (!r.isNullOrBlank()) return normalizeRoute(r)
                }
                val combined = if (host.isNotBlank()) "/$host$path" else path
                val full = if (!query.isNullOrBlank()) "$combined?$query" else combined
                return normalizeRoute(full)
            }
            if (path.isNotBlank() && path != "/") {
                val full = if (!query.isNullOrBlank()) "$path?$query" else path
                return normalizeRoute(full)
            }
            if (!query.isNullOrBlank()) {
                return parseReferrerToRoute(query)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun normalizeRoute(route: String): String {
        val trimmed = route.trim()
        val withSlash = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return when {
            withSlash.startsWith("/s/profile/") -> "/user/" + withSlash.removePrefix("/s/profile/")
            withSlash.startsWith("/s/post/") -> "/post/" + withSlash.removePrefix("/s/post/")
            withSlash.startsWith("/s/song/") -> "/song/" + withSlash.removePrefix("/s/song/")
            withSlash.startsWith("/s/comic/") -> "/comic/" + withSlash.removePrefix("/s/comic/")
            withSlash.startsWith("/s/live/") -> "/live/" + withSlash.removePrefix("/s/live/")
            withSlash.startsWith("/s/sound/") -> "/sound/" + withSlash.removePrefix("/s/sound/")
            withSlash.startsWith("/s/story/") -> {
                val sid = withSlash.removePrefix("/s/story/").substringBefore('?')
                "/messages?story_id=${Uri.encode(sid.trim())}"
            }
            withSlash.startsWith("/s/group/") -> {
                val rest = withSlash.removePrefix("/s/group/")
                val qIdx = rest.indexOf('?')
                val gid = if (qIdx >= 0) rest.substring(0, qIdx) else rest
                val qPart = if (qIdx >= 0) rest.substring(qIdx + 1) else ""
                val codeVal = try {
                    Uri.parse("https://banterlore.app/?$qPart").getQueryParameter("code")
                } catch (_: Exception) { null }
                val codeSuffix = if (!codeVal.isNullOrBlank()) "&code=${Uri.encode(codeVal.trim())}" else ""
                "/messages?group_invite=${Uri.encode(gid.trim())}$codeSuffix"
            }
            withSlash.startsWith("/profile/") -> "/user/" + withSlash.removePrefix("/profile/")
            else -> withSlash
        }
    }

    private fun extractInviteRef(rawReferrer: String, parsedRoute: String?): String? {
        if (!parsedRoute.isNullOrBlank()) {
            try {
                val uri = Uri.parse("https://banterlore.app$parsedRoute")
                val r = uri.getQueryParameter("ref")
                    ?: uri.getQueryParameter("invite")
                    ?: uri.getQueryParameter("inviter")
                if (!r.isNullOrBlank()) return r.trim()
            } catch (_: Exception) {}
        }
        return try {
            var dec = rawReferrer.trim()
            if (dec.contains("%")) {
                try { dec = URLDecoder.decode(dec, "UTF-8") } catch (_: Exception) {}
            }
            val uri = Uri.parse("https://banterlore.app/?$dec")
            (uri.getQueryParameter("ref")
                ?: uri.getQueryParameter("invite")
                ?: uri.getQueryParameter("inviter"))
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
