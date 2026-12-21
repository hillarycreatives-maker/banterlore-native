package com.banterlore.app.recommendations

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Continuously monitors the user's device contacts to:
 * 1. Immediately detect when a newly added phone contact is already on BanterLore (bypasses throttle).
 * 2. Periodically detect when existing contacts newly join BanterLore -> Push + Alert Center only.
 * 3. Detect when a matched contact shares a new unseen post -> Push + Alert Center only.
 */
object ContactRecommendationManager {
    private const val TAG = "ContactRecommendation"
    private const val PREFS = "banterlore_contact_recommendations"
    private const val RUNTIME_PREFS = "banterlore_native_runtime"
    private const val NOTIFIED_KEY_PREFIX = "notified_user_ids_"
    private const val NOTIFIED_POSTS_PREFIX = "notified_contact_posts_"
    private const val MATCHED_MAP_PREFIX = "matched_contacts_map_"
    private const val SCANNED_SUFFIXES_PREFIX = "scanned_phone_suffixes_"
    private const val LAST_SCAN_TS_PREFIX = "last_contact_scan_ts_"
    private const val SYNCED_ACCOUNT_PREFIX = "synced_account_"
    private const val CONSENT_PREFIX = "contacts_consent_"
    const val CONSENT_PROMPT = "prompt"
    const val CONSENT_GRANTED = "granted"
    const val CONSENT_DENIED = "denied"
    private const val SCAN_THROTTLE_MS = 5L * 60L * 1000L // 5 minutes between unchanged full scans
    private const val OBSERVER_DEBOUNCE_MS = 5_000L // debounce batch contact imports
    private const val RPC_BATCH_SIZE = 400
    private const val MAX_JOIN_NOTIFS_PER_SCAN = 8

    private val isScanning = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var contactsObserver: ContentObserver? = null
    private var observerContext: Context? = null
    private var observerUserId: String? = null
    private var pendingObserverScan: Runnable? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun hasContactsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun getContactSyncConsent(context: Context, userId: String?): String {
        if (userId.isNullOrBlank()) return CONSENT_PROMPT
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString("$CONSENT_PREFIX${userId.trim()}", null)
        return when (stored) {
            CONSENT_GRANTED, CONSENT_DENIED -> stored
            else -> CONSENT_PROMPT
        }
    }

    fun setContactSyncConsent(context: Context, userId: String?, state: String) {
        if (userId.isNullOrBlank()) return
        val normalized = when (state.trim().lowercase(Locale.US)) {
            CONSENT_GRANTED -> CONSENT_GRANTED
            CONSENT_DENIED -> CONSENT_DENIED
            else -> CONSENT_PROMPT
        }
        val uid = userId.trim()
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("$CONSENT_PREFIX$uid", normalized).apply()
        if (normalized != CONSENT_GRANTED && observerUserId == uid) {
            unregisterContactsObserver()
        }
    }

    fun hasContactSyncConsent(context: Context, userId: String?): Boolean {
        return getContactSyncConsent(context, userId) == CONSENT_GRANTED
    }

    fun shouldScanContacts(hasOsPermission: Boolean, consentState: String): Boolean {
        return hasOsPermission && consentState == CONSENT_GRANTED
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
        if (!hasContactSyncConsent(context, userId)) return emptySet()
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

    /**
     * Watches the Android Contacts provider while the app is alive ONLY when both OS READ_CONTACTS
     * permission AND explicit per-account contacts sync consent are granted for the active account.
     */
    fun registerContactsObserver(context: Context) {
        val appContext = context.applicationContext
        SupabaseClient.init(appContext)
        val myId = SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: NotificationHelper.getCurrentAccountId(appContext)?.takeIf { it.isNotBlank() }
        if (myId.isNullOrBlank() || !shouldScanContacts(hasContactsPermission(appContext), getContactSyncConsent(appContext, myId))) {
            unregisterContactsObserver()
            return
        }
        if (contactsObserver != null && observerUserId == myId) return
        unregisterContactsObserver()
        try {
            val observer = object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    super.onChange(selfChange)
                    pendingObserverScan?.let { mainHandler.removeCallbacks(it) }
                    val task = Runnable {
                        CoroutineScope(Dispatchers.IO).launch {
                            // force = false still immediately detects & scans any newly added phone numbers
                            scanContactsAndPostsNow(appContext, force = false)
                        }
                    }
                    pendingObserverScan = task
                    mainHandler.postDelayed(task, OBSERVER_DEBOUNCE_MS)
                }
            }
            appContext.contentResolver.registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI,
                true,
                observer
            )
            contactsObserver = observer
            observerContext = appContext
            observerUserId = myId
            Log.d(TAG, "Contacts ContentObserver registered for $myId")
        } catch (e: Exception) {
            Log.w(TAG, "registerContactsObserver notice: ${e.message}")
        }
    }

    fun unregisterContactsObserver() {
        pendingObserverScan?.let { mainHandler.removeCallbacks(it) }
        pendingObserverScan = null
        val obs = contactsObserver
        val ctx = observerContext
        contactsObserver = null
        observerContext = null
        observerUserId = null
        if (obs != null && ctx != null) {
            try {
                ctx.contentResolver.unregisterContentObserver(obs)
            } catch (_: Exception) {}
        }
    }

    fun scanAndRecommend(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            scanContactsAndPostsNow(appContext, force = false)
        }
    }

    suspend fun scanContactsAndPostsNow(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!isScanning.compareAndSet(false, true)) {
            Log.d(TAG, "Skipping contact watch: scan already in progress")
            return@withContext
        }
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

            // Strictly require explicit per-account consent BEFORE reading contacts or emitting contact alerts.
            val consent = getContactSyncConsent(appContext, myId)
            if (consent != CONSENT_GRANTED) {
                Log.d(TAG, "Skipping contact watch for $myId: consent=$consent")
                return@withContext
            }

            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastScanTs = prefs.getLong("$LAST_SCAN_TS_PREFIX$myId", 0L)
            val now = System.currentTimeMillis()
            val throttleExpired = force || lastScanTs <= 0L || (now - lastScanTs) >= SCAN_THROTTLE_MS

            // Load previously matched contacts so we can also monitor their new posts
            val matchedMapKey = "$MATCHED_MAP_PREFIX$myId"
            val matchedContacts = try {
                JSONObject(prefs.getString(matchedMapKey, "{}") ?: "{}")
            } catch (_: Exception) {
                JSONObject()
            }

            // Step 1: Read device address book if permission is granted and check for newly added numbers
            val canReadContacts = shouldScanContacts(hasContactsPermission(appContext), consent)
            val contacts = if (canReadContacts) ContactsHelper.getAddressBookContacts(appContext) else emptyList()

            val phoneToName = mutableMapOf<String, String>()
            val suffixSet = linkedSetOf<String>()
            if (contacts.isNotEmpty()) {
                val runtimePrefs = appContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                val myPhoneDigits = runtimePrefs.getString("phone_number", "")?.replace("[^0-9]".toRegex(), "") ?: ""
                val myS9 = if (myPhoneDigits.length >= 9) myPhoneDigits.takeLast(9) else myPhoneDigits
                val myS8 = if (myPhoneDigits.length >= 8) myPhoneDigits.takeLast(8) else myPhoneDigits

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
            }

            val scannedKey = "$SCANNED_SUFFIXES_PREFIX$myId"
            val previousSuffixes = prefs.getStringSet(scannedKey, emptySet()) ?: emptySet()
            val newSuffixes = if (suffixSet.isNotEmpty()) {
                suffixSet.filter { !previousSuffixes.contains(it) }.toSet()
            } else {
                emptySet()
            }

            // Skip only when throttle hasn't expired AND no new phone numbers were added to Contacts
            if (!throttleExpired && newSuffixes.isEmpty()) {
                Log.d(TAG, "Skipping contact watch: throttled and no new contacts")
                return@withContext
            }

            val targetSuffixes = if (throttleExpired) suffixSet else newSuffixes
            if (throttleExpired) {
                prefs.edit().putLong("$LAST_SCAN_TS_PREFIX$myId", now).apply()
            }

            if (targetSuffixes.isNotEmpty()) {
                val profilesArray = matchContactsViaRpcBatched(targetSuffixes, userToken)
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

                        val contactMeta = JSONObject().apply {
                            put("name", primaryName)
                            put("display_name", displayName.ifBlank { primaryName })
                            put("avatar_url", avatarUrl)
                            if (matchedProfileId.isNotBlank()) put("profile_id", matchedProfileId)
                        }
                        matchedContacts.put(matchedUserId, contactMeta)

                        // Notify once per newly joined/added BanterLore contact (Push + Alert Center only)
                        if (!notifiedSet.contains(matchedUserId) && newJoinsNotified < MAX_JOIN_NOTIFS_PER_SCAN) {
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

                    val updatedSuffixes = HashSet(suffixSet)
                    prefs.edit()
                        .putStringSet(notifiedKey, notifiedSet)
                        .putStringSet(scannedKey, updatedSuffixes)
                        .putString(matchedMapKey, matchedContacts.toString())
                        .putBoolean("$SYNCED_ACCOUNT_PREFIX$myId", true)
                        .apply()
                    Log.d(
                        TAG,
                        "Contact watch matched=${matchedContacts.length()}, scanned=${targetSuffixes.size}, newContacts=${newSuffixes.size}, newlyNotified=$newJoinsNotified"
                    )
                }
            } else if (canReadContacts && contacts.isEmpty()) {
                // Keep synced state clean if address book is empty
                prefs.edit().putStringSet(scannedKey, emptySet()).apply()
            }

            // Step 2: Check for recent unseen posts from matched contacts -> Push + Alert Center only
            if (throttleExpired && matchedContacts.length() > 0) {
                checkMatchedContactsPosts(appContext, myId, userToken, matchedContacts, prefs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in contact watch scan", e)
        } finally {
            isScanning.set(false)
        }
    }

    private fun matchContactsViaRpcBatched(suffixSet: Set<String>, userToken: String): JSONArray? {
        val list = suffixSet.toList()
        val combined = JSONArray()
        var anySuccess = false
        var idx = 0
        while (idx < list.size) {
            val chunk = list.subList(idx, minOf(idx + RPC_BATCH_SIZE, list.size))
            val res = matchContactsViaRpc(chunk, userToken)
            if (res != null) {
                anySuccess = true
                for (i in 0 until res.length()) {
                    res.optJSONObject(i)?.let { combined.put(it) }
                }
            }
            idx += RPC_BATCH_SIZE
        }
        return if (anySuccess) combined else null
    }

    private fun matchContactsViaRpc(suffixes: List<String>, userToken: String): JSONArray? {
        return try {
            val suffixesJson = JSONArray()
            suffixes.forEach { suffixesJson.put(it) }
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
