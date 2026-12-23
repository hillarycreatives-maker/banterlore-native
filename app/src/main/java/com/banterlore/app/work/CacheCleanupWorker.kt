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
        private const val TEMP_CUTOFF_MS = 6L * 60 * 60 * 1000L        // 6 hours
        private const val CAPTURE_CUTOFF_MS = 2L * 60 * 60 * 1000L     // 2 hours
        private const val UPLOAD_CUTOFF_MS = 48L * 60 * 60 * 1000L     // 48 hours
        private const val MAX_UPLOADED_ALIAS_BYTES = 40L * 1024 * 1024L // 40 MB LRU cap

        private val TEMP_PREFIXES = listOf(
            "prep_", "rec_", "avatar_", "compressed_",
            "web_fast_", "vsong_fast_", "prod_fast_",
            "vthumb_", "trim_", "crop_"
        )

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
                    File(appCtx.cacheDir, "native_captures").deleteRecursively()
                    File(appCtx.filesDir, "uploaded_media_cache").deleteRecursively()
                    File(appCtx.cacheDir, "uploaded_media_cache").deleteRecursively()
                    appCtx.cacheDir.listFiles()?.forEach { file ->
                        val name = file.name
                        if (file.isFile && (TEMP_PREFIXES.any { name.startsWith(it) } || name.endsWith(".tmp"))) {
                            try { file.delete() } catch (_: Exception) {}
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

            // 1. Clean orphaned temp/compression files in cacheDir (>6h)
            appCtx.cacheDir.listFiles()?.forEach { file ->
                val name = file.name
                val isTemp = TEMP_PREFIXES.any { name.startsWith(it) } || name.endsWith(".tmp")
                if (isTemp && file.isFile && (now - file.lastModified()) > TEMP_CUTOFF_MS) {
                    try { file.delete() } catch (_: Exception) {}
                }
            }

            // 2. Clean stale native camera/editor captures (>2h)
            val capturesDir = File(appCtx.cacheDir, "native_captures")
            if (capturesDir.isDirectory) {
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
            if (WorkUploadScheduler.canCleanupStagedUploads(appCtx)) {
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
