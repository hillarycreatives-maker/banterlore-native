package com.banterlore.app

import android.app.Application
import android.util.Log
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.work.WorkUploadScheduler

class BanterLoreApp : Application() {
    companion object {
        private const val TAG = "BanterLoreApp"
        lateinit var instance: BanterLoreApp
            private set

        fun getMediaCache(context: android.content.Context) =
            com.banterlore.app.cache.BanterLoreMediaCache.getSimpleCache(context)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        try { NotificationHelper.createNotificationChannels(this) } catch (t: Throwable) { Log.w(TAG, "createNotificationChannels: ${t.message}") }
        try { SupabaseClient.init(this) } catch (t: Throwable) { Log.w(TAG, "SupabaseClient.init: ${t.message}") }
        try { WorkUploadScheduler.schedulePeriodicMaintenance(this) } catch (t: Throwable) { Log.w(TAG, "schedulePeriodicMaintenance: ${t.message}") }
        try { com.banterlore.app.work.CacheCleanupWorker.runStartupStorageGuard(this) } catch (t: Throwable) { Log.w(TAG, "runStartupStorageGuard: ${t.message}") }
        try { WorkUploadScheduler.scheduleNotificationPolling(this) } catch (t: Throwable) { Log.w(TAG, "scheduleNotificationPolling: ${t.message}") }
        try { WorkUploadScheduler.scheduleContactWatch(this) } catch (t: Throwable) { Log.w(TAG, "scheduleContactWatch: ${t.message}") }
        try { ReminderScheduler.cancelReminder(this) } catch (t: Throwable) { Log.w(TAG, "cancelReminder: ${t.message}") }
        Log.d(TAG, "BanterLoreApp initialized and ready")
    }
}
