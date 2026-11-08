package com.banterlore.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.transition.CrossfadeTransition
import java.io.File

class BanterLoreApp : Application(), ImageLoaderFactory {

    companion object {
        lateinit var instance: BanterLoreApp
            private set

        @Volatile
        private var mediaCacheInstance: SimpleCache? = null

        const val UPLOAD_CHANNEL_ID = "banterlore_upload_channel"
        const val PLAYBACK_CHANNEL_ID = "banterlore_playback_channel"

        fun getMediaCache(application: Application): SimpleCache {
            return mediaCacheInstance ?: synchronized(this) {
                mediaCacheInstance ?: run {
                    val cacheDir = File(application.cacheDir, "banterlore_media_cache")
                    if (!cacheDir.exists()) cacheDir.mkdirs()
                    // 250 MB Least-Recently-Used eviction
                    val evictor = LeastRecentlyUsedCacheEvictor(250L * 1024L * 1024L)
                    val databaseProvider = StandaloneDatabaseProvider(application)
                    SimpleCache(cacheDir, evictor, databaseProvider).also {
                        mediaCacheInstance = it
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createRequiredNotificationChannels()
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    // 25% RAM memory cache
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "banterlore_image_cache"))
                    // 100 MB disk cache
                    .maxSizeBytes(100L * 1024L * 1024L)
                    .build()
            }
            // 150ms crossfade animation for seamless instant rendering
            .transitionFactory(CrossfadeTransition.Factory(150))
            .respectCacheHeaders(false)
            .crossfade(150)
            .build()
    }

    private fun createRequiredNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java) ?: return

            // Upload foreground service notification channel
            val uploadChannel = NotificationChannel(
                UPLOAD_CHANNEL_ID,
                "Media Uploads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows upload progress for BanterLore videos, songs, and products"
                setShowBadge(false)
            }

            // System playback channel
            val playbackChannel = NotificationChannel(
                PLAYBACK_CHANNEL_ID,
                "BanterLore Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Controls background audio playback on lock screen and notification shade"
                setShowBadge(false)
            }

            notificationManager.createNotificationChannel(uploadChannel)
            notificationManager.createNotificationChannel(playbackChannel)
        }
    }
}
