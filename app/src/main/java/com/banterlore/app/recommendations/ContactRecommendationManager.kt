package com.banterlore.app.recommendations

import android.content.Context
import android.util.Log
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.ContactsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Continuously monitors the user's device contacts (with polite throttling) to:
 * 1. Detect whenever a contact joins BanterLore -> Push + Alert Center only (never an in-app toast).
 * 2. Detect when a matched contact shares a new post that the user has not seen yet -> Push + Alert Center only.
 */
object ContactRecommendationManager {
    private const val TAG = "ContactRecommendation"
    private const val PREFS = "banterlore_contact_recommendations"
    private const val RUNTIME_PREFS = "banterlore_native_runtime"
    private const val NOTIFIED_KEY_PREFIX = "notified_user_ids_"
    private const val NOTIFIED_POSTS_PREFIX = "notified_contact_posts_"
    private const val MATCHED_MAP_PREFIX = "matched_contacts_map_"
    private const val LAST_SCAN_TS_PREFIX = "last_contact_scan_ts_"
    private const val SYNCED_ACCOUNT_PREFIX = "synced_account_"
    private const val SCAN_THROTTLE_MS = 30L * 60L * 1000L // 30 minutes between automatic scans

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun hasCompletedForAccount(context: Context, userId: String?): Boolean {
        if (userId.isNullOrBlank()) return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("$SYNCED_ACCOUNT_PREFIX$userId", false)
    }

    fun markCompletedForAccount(context: Context, userId: String?) {
        if (userId.isNullOrBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$SYNCED_ACCOUNT_PREFIX$userId", true).apply()
    }

    fun isOnboardingCompleted(context: Context, userId: String?): Boolean {
        if (userId.isNullOrBlank()) return false
        val prefs = context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean("onboarding_completed_$userId", false)
    }

    fun markOnboardingCompleted(context: Context, userId: String?) {
        if (userId.isNullOrBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("onboarding_completed_$userId", true).apply()
    }

    fun getMatchedContactIds(context: Context, userId: String?): Set<String> {
        if (userId.isNullOrBlank()) return emptySet()
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("$MATCHED_MAP_PREFIX$userId", "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw)
            val result = linkedSetOf<String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                if (id.isNotBlank()) result.add(id)
            }
            result
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun scanAndRecommend(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            scanContactsAndPostsNow(appContext, force = false)
        }
    }

    suspend fun scanContactsAndPostsNow(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        try {
            SupabaseClient.init(appContext)
            var userToken = SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() }
            if (userToken == null) {
                userToken = SupabaseClient.refreshAccessToken(appContext)
            }
            val myId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
                ?: NotificationHelper.getCurrentAccountId(appContext)?.takeIf { it.isNotBlank() }
            if (userToken.isNullOrBlank() || myId.isNullOrBlank()) {
                Log.d(TAG, "Skipping contact watch: user not authenticated")
                return@withContext
            }

            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastScanTs = prefs.getLong("$LAST_SCAN_TS_PREFIX$myId", 0L)
            val now = System.currentTimeMillis()
            if (!force && lastScanTs > 0L && (now - lastScanTs) < SCAN_THROTTLE_MS) {
                Log.d(TAG, "Skipping contact watch: throttled")
                return@withContext
            }
            prefs.edit().putLong("$LAST_SCAN_TS_PREFIX$myId", now).apply()

            // Load previously matched contacts so we can still check their new posts even if contacts scan is skipped
            val matchedMapKey = "$MATCHED_MAP_PREFIX$myId"
            val matchedContacts = try {
                JSONObject(prefs.getString(matchedMapKey, "{}") ?: "{}")
            } catch (_: Exception) {
                JSONObject()
            }

            // Step 1: Continuously watch device address book for contacts who joined BanterLore
            val contacts = ContactsHelper.getAddressBookContacts(appContext)
            if (contacts.isNotEmpty()) {
                val runtimePrefs = appContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                val myPhoneDigits = runtimePrefs.getString("phone_number", "")?.replace("[^0-9]".toRegex(), "") ?: ""
                val myS9 = if (myPhoneDigits.length >= 9) myPhoneDigits.takeLast(9) else myPhoneDigits
                val myS8 = if (myPhoneDigits.length >= 8) myPhoneDigits.takeLast(8) else myPhoneDigits

                val phoneToName = mutableMapOf<String, String>()
                val suffixSet = linkedSetOf<String>()
                for (contact in contacts) {
                    val digits = contact.phoneNumber.replace("[^0-9]".toRegex(), "")
                    if (digits.length >= 7) {
                        val s9 = if (digits.length >= 9) digits.takeLast(9) else digits
                        val s8 = if (digits.length >= 8) digits.takeLast(8) else digits
                        if ((myS9.isNotEmpty() && s9 == myS9) || (myS8.isNotEmpty() && s8 == myS8)) {
                            continue
                        }
                        phoneToName[s9] = contact.name
                        phoneToName[s8] = contact.name
                        suffixSet.add(s9)
                        if (s8 != s9) suffixSet.add(s8)
                    }
                }

                if (suffixSet.isNotEmpty()) {
                    val profilesArray = matchContactsViaRpc(suffixSet, userToken)
                    if (profilesArray != null) {
                        val notifiedKey = "$NOTIFIED_KEY_PREFIX$myId"
                        val notifiedSet = prefs.getStringSet(notifiedKey, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
                        var newJoinsNotified = 0

                        for (i in 0 until profilesArray.length()) {
                            val profile = profilesArray.optJSONObject(i) ?: continue
                            val matchedUserId = profile.optString("user_id", "").trim()
                            val matchedProfileId = profile.optString("id", "").trim()
                            if (matchedUserId.isEmpty() || matchedUserId == myId) continue

                            val suffix = profile.optString("matched_suffix", "")
                            val rawContactName = phoneToName[suffix] ?: phoneToName[suffix.takeLast(8)] ?: ""
                            val cleanContactName = rawContactName
                                .replace(Regex("\\s*\\([^)]*founder[^)]*\\)", RegexOption.IGNORE_CASE), "")
                                .replace(Regex("\\bfounder\\b", RegexOption.IGNORE_CASE), "")
                                .trim()
                            val displayName = profile.optString("display_name", "").trim()
                            val primaryName = when {
                                displayName.isNotBlank() && (cleanContactName.isBlank() || rawContactName.contains("founder", ignoreCase = true)) -> displayName
                                cleanContactName.isNotBlank() -> cleanContactName
                                displayName.isNotBlank() -> displayName
                                else -> "A contact"
                            }
                            val avatarUrl = profile.optString("avatar_url", "").trim()

                            // Persist matched contact metadata so we also monitor their posts & livestreams
                            val contactMeta = JSONObject().apply {
                                put("name", primaryName)
                                put("display_name", displayName.ifBlank { primaryName })
                                put("avatar_url", avatarUrl)
                                if (matchedProfileId.isNotBlank()) put("profile_id", matchedProfileId)
                            }
                            matchedContacts.put(matchedUserId, contactMeta)

                            // Notify ONLY once per newly joined contact (Push + Alert Center only — never in-app toast)
                            if (!notifiedSet.contains(matchedUserId)) {
                                if (newJoinsNotified < 4) {
                                    val label = if (displayName.isNotBlank() && !displayName.equals(primaryName, ignoreCase = true)) {
                                        "$primaryName ($displayName)"
                                    } else {
                                        primaryName
                                    }
                                    val title = "$primaryName is on BanterLore"
                                    val message = "$label from your contacts is on BanterLore. Tap to view their profile."
                                    val route = "/user/$matchedUserId"
                                    val notifId = abs(("contact_join_${myId}_$matchedUserId").hashCode())

                                    NotificationHelper.showNotification(
                                        appContext,
                                        title,
                                        message,
                                        notifId,
                                        route,
                                        "contact_recommendation",
                                        avatarUrl.ifBlank { null },
                                        myId,
                                        null,
                                        null,
                                        null
                                    )
                                    notifiedSet.add(matchedUserId)
                                    newJoinsNotified++
                                }
                            }
                        }

                        prefs.edit()
                            .putStringSet(notifiedKey, notifiedSet)
                            .putString(matchedMapKey, matchedContacts.toString())
                            .putBoolean("$SYNCED_ACCOUNT_PREFIX$myId", true)
                            .apply()
                        Log.d(TAG, "Contact watch matched=${matchedContacts.length()}, newly notified=$newJoinsNotified")
                    }
                }
            }

            // Step 2: Check for recent unseen posts from matched contacts -> Push + Alert Center only
            if (matchedContacts.length() > 0) {
                checkMatchedContactsPosts(appContext, myId, userToken, matchedContacts, prefs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in contact watch scan", e)
        }
    }

    private fun matchContactsViaRpc(suffixSet: Set<String>, userToken: String): JSONArray? {
        return try {
            val suffixesJson = JSONArray()
            suffixSet.take(500).forEach { suffixesJson.put(it) }
            val rpcPayload = JSONObject().put("p_suffixes", suffixesJson).toString()
            val reqBody = rpcPayload.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/match_phone_contacts")
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $userToken")
                .post(reqBody)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "match_phone_contacts RPC returned ${resp.code}")
                    null
                } else {
                    JSONArray(resp.body?.string() ?: "[]")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "match_phone_contacts error: ${e.message}")
            null
        }
    }

    private fun checkMatchedContactsPosts(
        appContext: Context,
        myId: String,
        userToken: String,
        matchedContacts: JSONObject,
        prefs: android.content.SharedPreferences
    ) {
        try {
            val authorIds = linkedSetOf<String>()
            val idToMeta = mutableMapOf<String, JSONObject>()
            val keys = matchedContacts.keys()
            while (keys.hasNext()) {
                val uid = keys.next()
                val meta = matchedContacts.optJSONObject(uid) ?: continue
                if (uid.isNotBlank() && uid != myId) {
                    authorIds.add(uid)
                    idToMeta[uid] = meta
                }
                val pid = meta.optString("profile_id", "").trim()
                if (pid.isNotBlank() && pid != myId) {
                    authorIds.add(pid)
                    idToMeta[pid] = meta
                }
                if (authorIds.size >= 80) break
            }
            if (authorIds.isEmpty()) return

            val sinceIso = isoHoursAgo(48)
            val idsParam = authorIds.joinToString(",")
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/user_posts" +
                "?user_id=in.($idsParam)&created_at=gte.$sinceIso" +
                "&order=created_at.desc&limit=12&select=id,user_id,caption,title,media_url,media_type,created_at"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $userToken")
                .get()
                .build()

            val posts = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                JSONArray(resp.body?.string() ?: "[]")
            }
            if (posts.length() == 0) return

            val postIds = mutableListOf<String>()
            for (i in 0 until posts.length()) {
                val pid = posts.optJSONObject(i)?.optString("id", "")?.trim().orEmpty()
                if (pid.isNotEmpty()) postIds.add(pid)
            }
            val seenPostIds = fetchSeenPostIds(myId, postIds, userToken)

            val notifiedPostsKey = "$NOTIFIED_POSTS_PREFIX$myId"
            val notifiedPosts = prefs.getStringSet(notifiedPostsKey, mutableSetOf())?.toMutableSet() ?: mutableSetOf()

            var sentCount = 0
            for (i in 0 until posts.length()) {
                val post = posts.optJSONObject(i) ?: continue
                val postId = post.optString("id", "").trim()
                val authorId = post.optString("user_id", "").trim()
                if (postId.isEmpty() || authorId.isEmpty() || authorId == myId) continue
                if (seenPostIds.contains(postId) || notifiedPosts.contains(postId)) continue

                val dedupKey = "contact_post_${myId}_$postId"
                if (NotificationHelper.wasAlreadyNotified(appContext, dedupKey)) {
                    notifiedPosts.add(postId)
                    continue
                }

                val meta = idToMeta[authorId]
                val name = meta?.optString("name", "")?.ifBlank {
                    meta.optString("display_name", "Your contact")
                } ?: "Your contact"
                val avatarUrl = meta?.optString("avatar_url", "")?.takeIf { it.isNotBlank() }
                val caption = post.optString("caption", "").ifBlank { post.optString("title", "") }.trim()
                val preview = if (caption.isNotEmpty()) {
                    if (caption.length > 90) caption.take(87) + "..." else caption
                } else {
                    "Check out this new post from $name"
                }

                NotificationHelper.markAsNotified(appContext, dedupKey)
                notifiedPosts.add(postId)

                val notifId = abs(dedupKey.hashCode())
                NotificationHelper.showNotification(
                    appContext,
                    "$name posted on BanterLore",
                    preview,
                    notifId,
                    "/post/$postId",
                    "contact_post",
                    avatarUrl,
                    myId,
                    null,
                    null,
                    null
                )
                sentCount++
                if (sentCount >= 2) break
            }

            if (notifiedPosts.size > 120) {
                val trimmed = notifiedPosts.toList().takeLast(100).toSet()
                prefs.edit().putStringSet(notifiedPostsKey, trimmed).apply()
            } else {
                prefs.edit().putStringSet(notifiedPostsKey, notifiedPosts).apply()
            }
            if (sentCount > 0) {
                Log.d(TAG, "Notified $sentCount unseen contact posts for $myId")
            }
        } catch (e: Exception) {
            Log.w(TAG, "checkMatchedContactsPosts notice: ${e.message}")
        }
    }

    private fun fetchSeenPostIds(myId: String, postIds: List<String>, token: String): Set<String> {
        if (postIds.isEmpty()) return emptySet()
        val seen = mutableSetOf<String>()
        try {
            val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/post_views" +
                "?user_id=eq.$myId&post_id=in.(${postIds.joinToString(",")})&select=post_id"
            val req = Request.Builder()
                .url(url)
                .addHeader("apikey", SupabaseClient.ANON_KEY)
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return seen
                val arr = JSONArray(resp.body?.string() ?: "[]")
                for (i in 0 until arr.length()) {
                    val pid = arr.optJSONObject(i)?.optString("post_id", "")?.trim().orEmpty()
                    if (pid.isNotEmpty()) seen.add(pid)
                }
            }
        } catch (_: Exception) {}
        return seen
    }

    private fun isoHoursAgo(hours: Int): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(System.currentTimeMillis() - hours * 3600L * 1000L))
    }
}
