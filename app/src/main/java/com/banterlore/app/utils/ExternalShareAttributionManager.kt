package com.banterlore.app.utils

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.network.NativeSupabaseApi
import com.banterlore.app.upload.SupabaseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Tracks external shared post/song links carrying `?ref=<sharer_uid>`.
 *
 * Security & durability:
 * - Strictly validates UUIDs on both `postId` and `sharerId` before making any request.
 * - Requires an authenticated viewer session (defers pending attribution until login).
 * - Deduplicates once per `(viewerId, postId)` so reopening a link never inflates counts or spams DMs.
 * - Never attributes self-opens (`viewerId == sharerId`).
 */
object ExternalShareAttributionManager {
    private const val TAG = "ShareAttribution"
    private const val PREFS_NAME = "banterlore_share_attr_v1"
    private const val KEY_PROCESSED = "processed_pairs_v1"
    private const val KEY_PENDING_TYPE = "pending_type"
    private const val KEY_PENDING_ID = "pending_id"
    private const val KEY_PENDING_SHARER = "pending_sharer"
    private const val MAX_PROCESSED_ENTRIES = 500

    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @JvmStatic
    fun isValidUuid(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        return clean.isNotEmpty() && UUID_RE.matches(clean)
    }

    /**
     * Appends `?ref=<currentUserId>` (or `&ref=<currentUserId>`) to outgoing BanterLore
     * share URLs when the current user is signed in with a valid UUID and no `ref` param is set.
     */
    @JvmStatic
    fun appendRefParam(url: String?, context: Context): String {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        val lower = clean.lowercase(Locale.US)
        if (!lower.contains("banterlore.app/")) return clean
        if (lower.contains("?ref=") || lower.contains("&ref=")) return clean

        return try {
            SupabaseClient.init(context.applicationContext)
            val uid = SupabaseClient.currentUserId?.trim().orEmpty()
            if (!isValidUuid(uid)) return clean
            val sep = if (clean.contains("?")) "&" else "?"
            "$clean${sep}ref=$uid"
        } catch (_: Exception) {
            clean
        }
    }

    /**
     * Parses a deep-link URI for `/post/<id>`, `/s/post/<id>`, `/song/<id>`, `/s/song/<id>`
     * with `?ref=<sharer_uid>`. If signed in, processes immediately on IO thread; otherwise
     * stores it as pending until the user signs in.
     */
    @JvmStatic
    fun captureAndProcessAsync(context: Context, uri: Uri?) {
        if (uri == null) return
        val parsed = parseShareUri(uri) ?: return
        val appContext = context.applicationContext
        val (contentType, contentId, sharerId) = parsed

        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PENDING_TYPE, contentType)
            .putString(KEY_PENDING_ID, contentId)
            .putString(KEY_PENDING_SHARER, sharerId)
            .apply()

        scope.launch {
            processPendingInternal(appContext)
        }
    }

    /**
     * Convenience wrapper for canonical in-app route strings such as `/post/<id>?ref=<uid>`.
     */
    @JvmStatic
    fun captureAndProcessFromRouteAsync(context: Context, route: String?) {
        val clean = route?.trim().orEmpty()
        if (clean.isEmpty()) return
        val normalized = if (clean.startsWith("http", ignoreCase = true)) {
            clean
        } else {
            "https://banterlore.app" + if (clean.startsWith("/")) clean else "/$clean"
        }
        runCatching { Uri.parse(normalized) }.getOrNull()?.let { uri ->
            captureAndProcessAsync(context, uri)
        }
    }

    /**
     * Retries any deferred share attribution once a user completes sign-in.
     */
    @JvmStatic
    fun retryPendingIfAuthenticatedAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            processPendingInternal(appContext)
        }
    }

    private data class ParsedShareLink(
        val contentType: String,
        val contentId: String,
        val sharerId: String
    )

    private fun parseShareUri(uri: Uri): ParsedShareLink? {
        return try {
            val sharer = (uri.getQueryParameter("ref") ?: uri.getQueryParameter("invite"))?.trim().orEmpty()
            if (!isValidUuid(sharer)) return null

            val path = uri.path?.trim().orEmpty()
            val segments = path.split('/').filter { it.isNotBlank() }

            var type: String? = null
            var id: String? = null

            when {
                segments.size >= 3 && segments[0].equals("s", ignoreCase = true) -> {
                    if (segments[1].equals("post", ignoreCase = true) || segments[1].equals("song", ignoreCase = true)) {
                        type = segments[1].lowercase(Locale.US)
                        id = segments[2].substringBefore("_c")
                    }
                }
                segments.size >= 2 -> {
                    if (segments[0].equals("post", ignoreCase = true) || segments[0].equals("song", ignoreCase = true)) {
                        type = segments[0].lowercase(Locale.US)
                        id = segments[1].substringBefore("_c")
                    }
                }
            }

            if (type == null || id == null) {
                val postParam = uri.getQueryParameter("post")?.trim()?.substringBefore("_c")
                val songParam = uri.getQueryParameter("song")?.trim()?.substringBefore("_c")
                if (isValidUuid(postParam)) {
                    type = "post"
                    id = postParam
                } else if (isValidUuid(songParam)) {
                    type = "song"
                    id = songParam
                }
            }

            if (type != null && isValidUuid(id)) {
                ParsedShareLink(type, id!!.lowercase(Locale.US), sharer.lowercase(Locale.US))
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun processPendingInternal(appContext: Context) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val type = prefs.getString(KEY_PENDING_TYPE, null)?.takeIf { it == "post" || it == "song" } ?: return
        val contentId = prefs.getString(KEY_PENDING_ID, null)?.takeIf { isValidUuid(it) } ?: run {
            clearPending(prefs)
            return
        }
        val sharerId = prefs.getString(KEY_PENDING_SHARER, null)?.takeIf { isValidUuid(it) } ?: run {
            clearPending(prefs)
            return
        }

        val api = NativeSupabaseApi(appContext)
        if (!api.isAuthenticated()) {
            // Keep pending until the user signs in
            return
        }
        val viewerId = api.currentUserId()?.trim()?.lowercase(Locale.US).orEmpty()
        if (!isValidUuid(viewerId)) return

        // Clear pending now so transient re-entries don't race; self-opens are discarded
        clearPending(prefs)
        if (viewerId == sharerId) return

        val pairKey = "$viewerId:$contentId"
        val processed = prefs.getStringSet(KEY_PROCESSED, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (pairKey in processed) return

        // Optimistically mark processed before network writes to prevent duplicates on quick re-opens
        processed.add(pairKey)
        if (processed.size > MAX_PROCESSED_ENTRIES) {
            val trimmed = processed.toList().takeLast(MAX_PROCESSED_ENTRIES).toSet()
            prefs.edit().putStringSet(KEY_PROCESSED, trimmed).apply()
        } else {
            prefs.edit().putStringSet(KEY_PROCESSED, processed).apply()
        }

        try {
            val table = if (type == "song") "posted_songs" else "user_posts"

            // 1. Fetch content owner + increment share count atomically via RPC (with PATCH fallback)
            var ownerId: String? = null
            var rpcIncremented = false
            val rpcRes = api.rpc(
                "increment_external_post_share",
                JSONObject()
                    .put("p_content_type", type)
                    .put("p_content_id", contentId)
                    .put("p_sharer_id", sharerId)
            )
            if (rpcRes.ok) {
                rpcIncremented = true
                runCatching {
                    val bodyTrim = rpcRes.body.trim()
                    if (bodyTrim.startsWith("{")) {
                        val o = JSONObject(bodyTrim)
                        val rpcOwner = o.optString("owner_id", "").trim().lowercase(Locale.US)
                        if (isValidUuid(rpcOwner)) ownerId = rpcOwner
                    } else if (bodyTrim.startsWith("\"") && bodyTrim.endsWith("\"")) {
                        val unquoted = bodyTrim.trim('"').trim().lowercase(Locale.US)
                        if (isValidUuid(unquoted)) ownerId = unquoted
                    }
                }
            }

            if (ownerId == null || !rpcIncremented) {
                val postRes = api.get("$table?select=user_id,shares_count&id=eq.$contentId&limit=1")
                if (postRes.ok) {
                    val arr = NativeSupabaseApi.parseJsonArray(postRes.body)
                    if (arr.length() > 0) {
                        val row = arr.optJSONObject(0)
                        if (ownerId == null) {
                            ownerId = row?.optString("user_id", "")?.trim()?.lowercase(Locale.US)?.takeIf { isValidUuid(it) }
                        }
                        if (!rpcIncremented) {
                            val currentShares = (row?.optLong("shares_count", 0L) ?: 0L).coerceAtLeast(0L)
                            val patchRes = api.patch(
                                "$table?id=eq.$contentId",
                                JSONObject().put("shares_count", currentShares + 1L),
                                prefer = "return=minimal"
                            )
                            if (!patchRes.ok) {
                                Log.w(TAG, "shares_count patch failed (${patchRes.code}): ${patchRes.body}")
                            }
                        }
                    }
                }
            }

            // 2. Look up display names for friendly DM & owner notification
            val viewerName = fetchDisplayName(api, viewerId, "Someone")
            val sharerName = fetchDisplayName(api, sharerId, "A friend")
            val cleanLink = "https://banterlore.app/$type/$contentId"

            // 3. Insert DM from viewer to sharer
            val dmText = "$viewerName opened the post link you shared!\n$cleanLink"
            var dmRes = api.post(
                "direct_messages",
                JSONObject()
                    .put("sender_id", viewerId)
                    .put("receiver_id", sharerId)
                    .put("message", dmText)
            )
            if (!dmRes.ok) {
                dmRes = api.post(
                    "direct_messages",
                    JSONObject()
                        .put("sender_id", viewerId)
                        .put("receiver_id", sharerId)
                        .put("recipient_id", sharerId)
                        .put("message", dmText)
                )
            }
            if (!dmRes.ok) {
                api.post(
                    "direct_messages",
                    JSONObject()
                        .put("sender_id", viewerId)
                        .put("receiver_id", sharerId)
                        .put("content", dmText)
                )
            }

            // Best-effort push notification to sharer for the DM
            runCatching {
                api.invokeEdgeFunction(
                    "send-notification",
                    JSONObject()
                        .put("title", "Shared link opened")
                        .put("message", "$viewerName opened the post link you shared!")
                        .put("targetType", "specific")
                        .put("targetUserIds", JSONArray().put(sharerId))
                        .put("actionUrl", "/messages/$viewerId")
                        .put("eventType", "direct_message")
                        .put("dispatchFcm", true)
                )
            }

            // 4. Notify the post owner that sharer shared their post (if owner is known, != viewer, and != sharer)
            if (ownerId != null && ownerId != viewerId && ownerId != sharerId) {
                runCatching {
                    api.invokeEdgeFunction(
                        "send-notification",
                        JSONObject()
                            .put("title", "Your post was shared")
                            .put("message", "$sharerName shared your post with $viewerName")
                            .put("targetType", "specific")
                            .put("targetUserIds", JSONArray().put(ownerId))
                            .put("actionUrl", "/$type/$contentId")
                            .put("eventType", "post_share")
                            .put("dispatchFcm", true)
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Attribution error: ${e.message}")
        }
    }

    private suspend fun fetchDisplayName(api: NativeSupabaseApi, uid: String, fallback: String): String {
        return try {
            var res = api.get("public_profiles?select=display_name,username&user_id=eq.$uid&limit=1")
            if (!res.ok) {
                res = api.get("profiles?select=display_name,username&user_id=eq.$uid&limit=1")
            }
            if (res.ok) {
                val arr = NativeSupabaseApi.parseJsonArray(res.body)
                if (arr.length() > 0) {
                    val o = arr.optJSONObject(0)
                    val dn = o?.optString("display_name", "")?.trim().orEmpty()
                    val un = o?.optString("username", "")?.trim()?.trimStart('@').orEmpty()
                    return dn.ifBlank { if (un.isNotBlank()) "@$un" else fallback }
                }
            }
            fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun clearPending(prefs: android.content.SharedPreferences) {
        prefs.edit()
            .remove(KEY_PENDING_TYPE)
            .remove(KEY_PENDING_ID)
            .remove(KEY_PENDING_SHARER)
            .apply()
    }
}
