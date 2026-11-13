package com.banterlore.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File

/**
 * Periodic WorkManager maintenance worker that cleans orphaned temporary compression/recording
 * files and expired pending upload staging files so device storage stays lean.
 */
class CacheCleanupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val now = System.currentTimeMillis()
            val cacheCutOffMs = 24L * 60 * 60 * 1000 // 24 hours
            val uploadCutOffMs = 48L * 60 * 60 * 1000 // 48 hours

            applicationContext.cacheDir.listFiles()?.forEach { file ->
                val name = file.name
                val isTemp = name.startsWith("prep_") ||
                    name.startsWith("rec_") ||
                    name.startsWith("avatar_")
                if (isTemp && file.isFile && (now - file.lastModified()) > cacheCutOffMs) {
                    file.delete()
                }
            }

            val stagedDir = File(applicationContext.filesDir, "pending_uploads")
            if (stagedDir.exists()) {
                stagedDir.listFiles()?.forEach { file ->
                    if (file.isFile && (now - file.lastModified()) > uploadCutOffMs) {
                        file.delete()
                    }
                }
            }

            Log.d(TAG, "Periodic cache cleanup completed.")
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Cache cleanup notice: ${e.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "CacheCleanupWorker"
    }
}
