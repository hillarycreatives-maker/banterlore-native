package com.banterlore.app

import android.app.Application
import com.banterlore.app.upload.SupabaseClient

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
        NotificationHelper.createNotificationChannel(this)
        SupabaseClient.init(this)
    }
}
