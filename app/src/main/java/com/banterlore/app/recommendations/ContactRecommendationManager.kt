package com.banterlore.app.recommendations

import android.content.Context
import android.util.Log
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.ContactsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

object ContactRecommendationManager {
    private const val TAG = "ContactRecommendation"
    private const val PREFS = "banterlore_contact_recommendations"
    private const val RUNTIME_PREFS = "banterlore_native_runtime"
    private const val NOTIFIED_KEY_PREFIX = "notified_user_ids_"
    private const val SYNCED_ACCOUNT_PREFIX = "synced_account_"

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

    fun scanAndRecommend(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SupabaseClient.init(appContext)
                val userToken = SupabaseClient.currentUserToken
                val myId = SupabaseClient.currentUserId
                if (userToken.isNullOrBlank() || myId.isNullOrBlank()) {
                    Log.d(TAG, "Skipping contact recommendation scan: user not authenticated")
                    return@launch
                }

                // Only run after onboarding has finished, and strictly once per account
                if (!isOnboardingCompleted(appContext, myId)) {
                    Log.d(TAG, "Skipping contact recommendation scan: onboarding not completed for $myId")
                    return@launch
                }
                if (hasCompletedForAccount(appContext, myId)) {
                    Log.d(TAG, "Skipping contact recommendation scan: already synced once for account $myId")
                    return@launch
                }

                val contacts = ContactsHelper.getAddressBookContacts(appContext)
                if (contacts.isEmpty()) {
                    Log.d(TAG, "No device contacts available or permission not yet granted")
                    return@launch
                }

                val runtimePrefs = appContext.getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                val myPhoneDigits = runtimePrefs.getString("phone_number", "")?.replace("[^0-9]".toRegex(), "") ?: ""
                val myS9 = if (myPhoneDigits.length >= 9) myPhoneDigits.takeLast(9) else myPhoneDigits
                val myS8 = if (myPhoneDigits.length >= 8) myPhoneDigits.takeLast(8) else myPhoneDigits

                // Map clean phone suffix (last 9 and last 8 digits) -> contact name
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

                if (suffixSet.isEmpty()) return@launch

                val suffixesJson = JSONArray()
                suffixSet.take(500).forEach { suffixesJson.put(it) }
                val rpcPayload = JSONObject().put("p_suffixes", suffixesJson).toString()
                val mediaType = "application/json; charset=utf-8".toMediaType()
                val reqBody = rpcPayload.toRequestBody(mediaType)

                val url = "${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/match_phone_contacts"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("apikey", SupabaseClient.ANON_KEY)
                    .addHeader("Authorization", "Bearer $userToken")
                    .post(reqBody)
                    .build()

                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val profilesArray = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.w(TAG, "Failed to match phone contacts via RPC: ${response.code}")
                        return@launch
                    }
                    val bodyString = response.body?.string() ?: return@launch
                    JSONArray(bodyString)
                }

                val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val notifiedKey = "$NOTIFIED_KEY_PREFIX$myId"
                val notifiedSet = prefs.getStringSet(notifiedKey, mutableSetOf())?.toMutableSet() ?: mutableSetOf()

                var matchCount = 0
                for (i in 0 until profilesArray.length()) {
                    val profile = profilesArray.getJSONObject(i)
                    val matchedUserId = profile.optString("user_id", "")
                    if (matchedUserId.isEmpty() || matchedUserId == myId || notifiedSet.contains(matchedUserId)) continue

                    val suffix = profile.optString("matched_suffix", "")
                    val rawContactName = phoneToName[suffix] ?: phoneToName[suffix.takeLast(8)] ?: ""
                    val cleanContactName = rawContactName.replace(Regex("\\s*\\([^)]*founder[^)]*\\)", RegexOption.IGNORE_CASE), "")
                        .replace(Regex("\\bfounder\\b", RegexOption.IGNORE_CASE), "")
                        .trim()
                    val displayName = profile.optString("display_name", "").trim()
                    val primaryName = when {
                        displayName.isNotBlank() && (cleanContactName.isBlank() || rawContactName.contains("founder", ignoreCase = true)) -> displayName
                        cleanContactName.isNotBlank() -> cleanContactName
                        displayName.isNotBlank() -> displayName
                        else -> "A contact"
                    }
                    val avatarUrl = profile.optString("avatar_url", "")

                    val label = if (displayName.isNotBlank() && !displayName.equals(primaryName, ignoreCase = true)) {
                        "$primaryName ($displayName)"
                    } else {
                        primaryName
                    }
                    val title = "$primaryName is on BanterLore"
                    val message = "$label is on BanterLore! Tap here to view them."
                    val route = "/user/$matchedUserId"
                    val notifId = kotlin.math.abs(("contact_$matchedUserId").hashCode())

                    NotificationHelper.showNotification(
                        appContext,
                        title,
                        message,
                        notifId,
                        route,
                        "contact_recommendation",
                        avatarUrl,
                        myId,
                        null,
                        null,
                        null
                    )

                    notifiedSet.add(matchedUserId)
                    matchCount++
                    if (matchCount >= 5) break
                }

                prefs.edit()
                    .putStringSet(notifiedKey, notifiedSet)
                    .putBoolean("$SYNCED_ACCOUNT_PREFIX$myId", true)
                    .apply()
                Log.d(TAG, "Contact recommendation scan completed for $myId. Matched and notified: $matchCount")

            } catch (e: Exception) {
                Log.e(TAG, "Error in contact recommendation scan", e)
            }
        }
    }
}
