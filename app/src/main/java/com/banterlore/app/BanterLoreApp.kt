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
        try { cleanStaleWebViewVariationsSeed() } catch (_: Throwable) {}
        try { ensureWebViewCacheDirs() } catch (_: Throwable) {}
        try { NotificationHelper.createNotificationChannels(this) } catch (t: Throwable) { Log.w(TAG, "createNotificationChannels: ${t.message}") }
        try { SupabaseClient.init(this) } catch (t: Throwable) { Log.w(TAG, "SupabaseClient.init: ${t.message}") }
        try { com.banterlore.app.cache.BanterLoreMediaCache.warmUpAsync(this) } catch (t: Throwable) { Log.w(TAG, "Media cache warmup: ${t.message}") }
        try { com.banterlore.app.feed.FeedRotationManager.init(this) } catch (t: Throwable) { Log.w(TAG, "FeedRotationManager.init: ${t.message}") }
        try { WorkUploadScheduler.schedulePeriodicMaintenance(this) } catch (t: Throwable) { Log.w(TAG, "schedulePeriodicMaintenance: ${t.message}") }
        try { com.banterlore.app.work.CacheCleanupWorker.runStartupStorageGuard(this) } catch (t: Throwable) { Log.w(TAG, "runStartupStorageGuard: ${t.message}") }
        try { WorkUploadScheduler.scheduleNotificationPolling(this) } catch (t: Throwable) { Log.w(TAG, "scheduleNotificationPolling: ${t.message}") }
        try { WorkUploadScheduler.scheduleContactWatch(this) } catch (t: Throwable) { Log.w(TAG, "scheduleContactWatch: ${t.message}") }
        try { ReminderScheduler.cancelReminder(this) } catch (t: Throwable) { Log.w(TAG, "cancelReminder: ${t.message}") }
        try { com.banterlore.app.announcement.AnnouncementPopup.install(this) } catch (t: Throwable) { Log.w(TAG, "AnnouncementPopup.install: ${t.message}") }
        Log.d(TAG, "BanterLoreApp initialized and ready")
    }

    private fun ensureWebViewCacheDirs() {
        val base = cacheDir ?: return
        listOf(
            "WebView/Default/HTTP Cache/Code Cache/wasm",
            "WebView/Default/HTTP Cache/Code Cache/js",
        ).forEach { rel ->
            val dir = java.io.File(base, rel)
            if (!dir.exists()) {
                runCatching { dir.mkdirs() }
            }
        }
    }

    private fun cleanStaleWebViewVariationsSeed() {
        val dataRoot = filesDir?.parentFile ?: return
        val webViewDirs = dataRoot.listFiles { f -> f.isDirectory && f.name.startsWith("app_webview") } ?: return
        for (dir in webViewDirs) {
            listOf("variations_seed", "variations_seed_new", "variations_stamp").forEach { name ->
                val target = java.io.File(dir, name)
                if (target.exists() && target.isFile) {
                    runCatching { target.delete() }
                }
            }
        }
    }
}
