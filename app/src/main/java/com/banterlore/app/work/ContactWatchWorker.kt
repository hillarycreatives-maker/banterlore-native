package com.banterlore.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.recommendations.ContactRecommendationManager

/**
 * Lightweight background WorkManager worker that continuously watches device contacts:
 *  - Notifies via Push + Alert Center when a new contact is added or joins BanterLore
 *  - Notifies via Push + Alert Center when a matched contact shares a new unseen post
 * Zero in-app toast popups; respects battery & network constraints.
 */
class ContactWatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        var shouldReschedule = false
        return try {
            com.banterlore.app.upload.SupabaseClient.init(applicationContext)
            val myId = com.banterlore.app.upload.SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
                ?: com.banterlore.app.NotificationHelper.getCurrentAccountId(applicationContext)?.takeIf { it.isNotBlank() }
            shouldReschedule = !myId.isNullOrBlank() &&
                ContactRecommendationManager.hasContactsPermission(applicationContext) &&
                ContactRecommendationManager.hasContactSyncConsent(applicationContext, myId)
            if (shouldReschedule) {
                ContactRecommendationManager.scanContactsAndPostsNow(applicationContext, force = false)
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "ContactWatchWorker notice: ${e.message}")
            Result.success()
        } finally {
            if (shouldReschedule) {
                try {
                    WorkUploadScheduler.scheduleContactUriTrigger(applicationContext)
                } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val TAG = "ContactWatchWorker"
    }
}
