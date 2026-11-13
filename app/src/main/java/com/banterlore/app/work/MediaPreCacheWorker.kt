package com.banterlore.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.cache.BanterLoreMediaCache

/**
 * WorkManager worker for network- and battery-constrained background media pre-caching
 * so upcoming feed items play instantly with zero unscheduled background threads.
 */
class MediaPreCacheWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val urls = inputData.getStringArray(KEY_URLS)?.toList() ?: return Result.success()
        val bytes = inputData.getLong(KEY_BYTES, BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES)
        BanterLoreMediaCache.preCacheMediaBlocking(applicationContext, urls, bytes)
        return Result.success()
    }

    companion object {
        const val KEY_URLS = "urls"
        const val KEY_BYTES = "bytes"
    }
}
