package com.banterlore.app

import android.app.Application
import com.banterlore.app.upload.SupabaseClient

class BanterLoreApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createNotificationChannel(this)
        SupabaseClient.init(this)
    }
}
