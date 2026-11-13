package com.banterlore.app

import android.app.Application
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.work.WorkUploadScheduler

class BanterLoreApp : Application() {
    companion object {
        lateinit var instance: BanterLoreApp
            private set

        fun getMediaCache(context: android.content.Context) =
            com.banterlore.app.cache.BanterLoreMediaCache.getSimpleCache(context)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        NotificationHelper.createNotificationChannels(this)
        SupabaseClient.init(this)
        WorkUploadScheduler.schedulePeriodicMaintenance(this)
        ReminderScheduler.scheduleTenHourReminder(this)
    }
}
