package com.banterlore.app.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.cache.BanterLoreWebMediaProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Periodic WorkManager maintenance worker + startup Storage Guard that cleans orphaned
 * temporary compression/recording files, old native captures, caps uploaded media cache,
 * and trims image disk cache so BanterLore never bloats device storage.
 */
class CacheCleanupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            performStorageCleanup(applicationContext)
            Log.d(TAG, "Periodic cache cleanup completed.")
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Cache cleanup notice: ${e.message}")
            Result.success()
        }
    }

    companion object {
        private const val TAG = "CacheCleanupWorker"
        private const val TEMP_CUTOFF_MS = 48L * 60 * 60 * 1000L       // 48 hours for upload retry sources
        private const val CAPTURE_CUTOFF_MS = 7L * 24 * 60 * 60 * 1000L // 7 days: retain native upload retry sources
        private const val UPLOAD_CUTOFF_MS = 48L * 60 * 60 * 1000L     // 48 hours
        private const val MAX_UPLOADED_ALIAS_BYTES = 40L * 1024 * 1024L // 40 MB LRU cap

        private val TEMP_PREFIXES = listOf(
            "prep_", "rec_", "avatar_", "compressed_",
            "web_fast_", "vsong_fast_", "prod_fast_",
            "vthumb_", "trim_", "crop_"
        )
        private val UPLOAD_SOURCE_PREFIXES = listOf("prep_", "rec_", "trim_", "crop_")

        private val guardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val startupGuardRan = AtomicBoolean(false)

        @JvmStatic
        fun runStartupStorageGuard(context: Context) {
            if (!startupGuardRan.compareAndSet(false, true)) return
            val appCtx = context.applicationContext
            guardScope.launch {
                try {
                    performStorageCleanup(appCtx)
                } catch (e: Exception) {
                    Log.w(TAG, "Startup storage guard notice: ${e.message}")
                }
            }
        }

        @JvmStatic
        fun clearAllAppMediaCaches(context: Context) {
            val appCtx = context.applicationContext
            guardScope.launch {
                try {
                    File(appCtx.filesDir, "uploaded_media_cache").deleteRecursively()
                    File(appCtx.cacheDir, "uploaded_media_cache").deleteRecursively()
                    // Native captures are the durable retry source for camera/picker uploads.
                    // A generic cache clear must not erase them or staged WorkManager inputs.
                    if (WorkUploadScheduler.canCleanupStagedUploads(appCtx)) {
                        appCtx.cacheDir.listFiles()?.forEach { file ->
                            val name = file.name
                            val isUploadSource = UPLOAD_SOURCE_PREFIXES.any { name.startsWith(it) }
                            if (file.isFile && !isUploadSource && (TEMP_PREFIXES.any { name.startsWith(it) } || name.endsWith(".tmp"))) {
                                try { file.delete() } catch (_: Exception) {}
                            }
                        }
                    }
                    Log.i(TAG, "All app temporary media caches cleared")
                } catch (e: Exception) {
                    Log.w(TAG, "clearAllAppMediaCaches notice: ${e.message}")
                }
            }
        }

        private fun performStorageCleanup(appCtx: Context) {
            val now = System.currentTimeMillis()
            val canCleanupUploadFiles = WorkUploadScheduler.canCleanupStagedUploads(appCtx)

            // 1. Clean orphaned temp/compression files only when no durable upload is active.
            appCtx.cacheDir.listFiles()?.forEach { file ->
                val name = file.name
                val isTemp = TEMP_PREFIXES.any { name.startsWith(it) } || name.endsWith(".tmp")
                if (canCleanupUploadFiles && isTemp && file.isFile && (now - file.lastModified()) > TEMP_CUTOFF_MS) {
                    try { file.delete() } catch (_: Exception) {}
                }
            }

            // 2. Retain native camera/editor captures for the retry window. Never prune
            // while any WorkManager upload is queued/running; a failed upload can still
            // be retried from the original native capture URL.
            val capturesDir = File(appCtx.cacheDir, "native_captures")
            if (canCleanupUploadFiles && capturesDir.isDirectory) {
                capturesDir.listFiles()?.forEach { file ->
                    if (file.isFile && (now - file.lastModified()) > CAPTURE_CUTOFF_MS) {
                        try { file.delete() } catch (_: Exception) {}
                    }
                }
            }

            // 3. Enforce 40 MB LRU cap on uploaded_media_cache (check both filesDir & cacheDir)
            pruneDirectoryLru(File(appCtx.filesDir, "uploaded_media_cache"), MAX_UPLOADED_ALIAS_BYTES)
            pruneDirectoryLru(File(appCtx.cacheDir, "uploaded_media_cache"), MAX_UPLOADED_ALIAS_BYTES)

            // 4. Clean expired pending upload staging files (>48h), but never
            // while a post upload is queued/running or inside its enqueue race.
            // Staged source files are the retry source of truth; deleting them while
            // WorkManager is waiting for connectivity permanently breaks recovery.
            if (canCleanupUploadFiles) {
                val stagedDir = File(appCtx.filesDir, "pending_uploads")
                if (stagedDir.isDirectory) {
                    stagedDir.listFiles()?.forEach { file ->
                        if (file.isFile && (now - file.lastModified()) > UPLOAD_CUTOFF_MS) {
                            try { file.delete() } catch (_: Exception) {}
                        }
                    }
                }
            }

            // 5. Enforce 60 MB cap on image disk cache immediately
            BanterLoreWebMediaProxy.pruneNow(appCtx)
        }

        private fun pruneDirectoryLru(dir: File, maxBytes: Long) {
            if (!dir.isDirectory) return
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            val target = (maxBytes * 0.75).toLong()
            for (file in files.sortedBy { it.lastModified() }) {
                if (total <= target) break
                val len = file.length()
                if (try { file.delete() } catch (_: Exception) { false }) {
                    total -= len
                }
            }
        }
    }
}
