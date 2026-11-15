package com.banterlore.app.recommendations

import android.content.Context
import android.util.Log
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.utils.ContactsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

object ContactRecommendationManager {
    private const val TAG = "ContactRecommendation"
    private const val PREFS = "banterlore_contact_recommendations"
    private const val NOTIFIED_KEY = "notified_user_ids"

    fun scanAndRecommend(context: Context) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 1. Fetch address book contacts
                val contacts = ContactsHelper.getAddressBookContacts(appContext)
                if (contacts.isEmpty()) {
                    Log.d(TAG, "No device contacts available or permission not yet granted")
                    return@launch
                }

                // Map clean phone suffix (last 8-9 digits) -> contact name
                val phoneToName = mutableMapOf<String, String>()
                for (contact in contacts) {
                    val digits = contact.phoneNumber.replace("[^0-9]".toRegex(), "")
                    if (digits.length >= 7) {
                        val suffix = digits.takeLast(8)
                        phoneToName[suffix] = contact.name
                    }
                }

                if (phoneToName.isEmpty()) return@launch

                val userToken = SupabaseClient.currentUserToken
                if (userToken.isNullOrBlank()) {
                    Log.d(TAG, "Skipping contact recommendation scan: user not authenticated")
                    return@launch
                }

                // 2. Match phone suffixes server-side via match_phone_contacts RPC (never exposes raw phone_number column)
                val suffixesJson = JSONArray()
                phoneToName.keys.take(500).forEach { suffixesJson.put(it) }
                val rpcPayload = JSONObject().put("p_suffixes", suffixesJson).toString()
                val mediaType = okhttp3.MediaType.Companion.run { "application/json; charset=utf-8".toMediaType() }
                val reqBody = okhttp3.RequestBody.Companion.run { rpcPayload.toRequestBody(mediaType) }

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

                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.w(TAG, "Failed to match phone contacts via RPC: ${response.code}")
                    return@launch
                }

                val bodyString = response.body?.string() ?: return@launch
                val profilesArray = JSONArray(bodyString)

                val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val notifiedSet = prefs.getStringSet(NOTIFIED_KEY, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
                val myId = SupabaseClient.currentUserId ?: ""

                var matchCount = 0
                for (i in 0 until profilesArray.length()) {
                    val profile = profilesArray.getJSONObject(i)
                    val userId = profile.optString("user_id", "")
                    if (userId.isEmpty() || userId == myId || notifiedSet.contains(userId)) continue

                    val suffix = profile.optString("matched_suffix", "")
                    val contactName = phoneToName[suffix]
                    if (contactName != null) {
                        val displayName = profile.optString("display_name", contactName)
                        val avatarUrl = profile.optString("avatar_url", "")

                        // Send push notification & store in notification center
                        val title = "Profile you may know from your contacts"
                        val message = "$contactName ($displayName) is on BanterLore. Tap to view profile."
                        val route = "/user/$userId"
                        val notifId = Math.abs((userId + System.currentTimeMillis()).hashCode())

                        NotificationHelper.showNotification(
                            appContext,
                            title,
                            message,
                            notifId,
                            route,
                            "contact_recommendation",
                            avatarUrl
                        )

                        notifiedSet.add(userId)
                        matchCount++
                        if (matchCount >= 5) break // Do not overwhelm at once
                    }
                }

                prefs.edit().putStringSet(NOTIFIED_KEY, notifiedSet).apply()
                Log.d(TAG, "Contact recommendation scan completed. Matched and notified: $matchCount")

            } catch (e: Exception) {
                Log.e(TAG, "Error in contact recommendation scan", e)
            }
        }
    }
}
