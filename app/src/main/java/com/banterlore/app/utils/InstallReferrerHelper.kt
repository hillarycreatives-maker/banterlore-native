package com.banterlore.app.utils

import android.content.Context
import android.net.Uri
import android.util.Log
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import java.net.URLDecoder

/**
 * Reads the Google Play Install Referrer once after app installation so that
 * deferred deep links (shared posts, profiles, songs, and referral invites)
 * open directly to the exact intended screen on first launch.
 */
object InstallReferrerHelper {
    private const val TAG = "InstallReferrerHelper"
    private const val PREFS = "banterlore_install_referrer"
    private const val KEY_CHECKED = "referrer_checked"
    private const val KEY_PENDING_ROUTE = "pending_referrer_route"
    private const val KEY_PENDING_INVITE_REF = "pending_invite_ref"

    fun checkOnce(context: Context, onDeferredRouteReady: ((String) -> Unit)? = null) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_CHECKED, false)) {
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

                            val editor = prefs.edit()
                            if (!parsedRoute.isNullOrBlank()) {
                                editor.putString(KEY_PENDING_ROUTE, parsedRoute)
                            }
                            if (!inviteRef.isNullOrBlank()) {
                                editor.putString(KEY_PENDING_INVITE_REF, inviteRef)
                            }
                            editor.apply()

                            if (!parsedRoute.isNullOrBlank()) {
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
    fun peekPendingRoute(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_ROUTE, null)
            ?.takeIf { it.isNotBlank() }
    }

    @JvmStatic
    fun consumePendingRoute(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val route = prefs.getString(KEY_PENDING_ROUTE, null)?.takeIf { it.isNotBlank() }
        if (route != null) {
            prefs.edit().remove(KEY_PENDING_ROUTE).apply()
        }
        return route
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
            prefs.edit().putString(KEY_PENDING_INVITE_REF, ref.trim()).apply()
        }
    }

    fun parseReferrerToRoute(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val decoded = try {
            URLDecoder.decode(raw.trim(), "UTF-8")
        } catch (_: Exception) {
            raw.trim()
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
        val routeParam = fakeUri.getQueryParameter("route")
        if (!routeParam.isNullOrBlank()) {
            return extractRouteFromUri(routeParam) ?: normalizeRoute(routeParam)
        }

        val refParam = fakeUri.getQueryParameter("ref")
            ?: fakeUri.getQueryParameter("invite")
            ?: fakeUri.getQueryParameter("inviter")
        if (!refParam.isNullOrBlank()) {
            return "/join?ref=${Uri.encode(refParam.trim())}"
        }

        val postId = fakeUri.getQueryParameter("post")
        if (!postId.isNullOrBlank()) return "/post/${postId.trim()}"

        val songId = fakeUri.getQueryParameter("song")
        if (!songId.isNullOrBlank()) return "/song/${songId.trim()}"

        val userId = fakeUri.getQueryParameter("user") ?: fakeUri.getQueryParameter("profile")
        if (!userId.isNullOrBlank()) return "/user/${userId.trim()}"

        val comicId = fakeUri.getQueryParameter("comic")
        if (!comicId.isNullOrBlank()) return "/comic/${comicId.trim()}"

        val groupId = fakeUri.getQueryParameter("group") ?: fakeUri.getQueryParameter("group_invite")
        if (!groupId.isNullOrBlank()) {
            val codeParam = fakeUri.getQueryParameter("code")
            val codeSuffix = if (!codeParam.isNullOrBlank()) "&code=${Uri.encode(codeParam.trim())}" else ""
            return "/messages?group_invite=${Uri.encode(groupId.trim())}$codeSuffix"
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
                val combined = if (host.isNotBlank()) "/$host$path" else path
                val full = if (!query.isNullOrBlank()) "$combined?$query" else combined
                return normalizeRoute(full)
            }
            if (path.isNotBlank() && path != "/") {
                val full = if (!query.isNullOrBlank()) "$path?$query" else path
                return normalizeRoute(full)
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeRoute(route: String): String {
        val trimmed = route.trim()
        val withSlash = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return when {
            withSlash.startsWith("/s/profile/") -> "/user/" + withSlash.removePrefix("/s/profile/")
            withSlash.startsWith("/s/post/") -> "/post/" + withSlash.removePrefix("/s/post/")
            withSlash.startsWith("/s/song/") -> "/song/" + withSlash.removePrefix("/s/song/")
            withSlash.startsWith("/s/comic/") -> "/comic/" + withSlash.removePrefix("/s/comic/")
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
                if (!r.isNullOrBlank()) return r.trim()
            } catch (_: Exception) {}
        }
        return try {
            val uri = Uri.parse("https://banterlore.app/?$rawReferrer")
            uri.getQueryParameter("ref")?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
