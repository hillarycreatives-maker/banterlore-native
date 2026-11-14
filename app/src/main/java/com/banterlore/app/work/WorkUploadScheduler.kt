package com.banterlore.app.work

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Central WorkManager coordinator for BanterLore.
 * Replaces Foreground Services with system-managed JobScheduler work (zero FGS Play Console declarations).
 */
object WorkUploadScheduler {

    private const val TAG = "WorkUploadScheduler"
    private const val PERIODIC_CLEANUP_WORK = "banterlore_cache_cleanup_work"
    private const val PRECACHE_WORK = "banterlore_media_precache_work"

    fun getStagedUploadDir(context: Context): File {
        val dir = File(context.filesDir, "pending_uploads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getStagedUploadFile(context: Context, fileKey: String): File {
        val safeKey = fileKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(getStagedUploadDir(context), safeKey)
    }

    @JvmStatic
    fun prepareStagedUploadFile(context: Context, fileKey: String): String {
        return try {
            val file = getStagedUploadFile(context, fileKey)
            if (file.exists()) file.delete()
            file.parentFile?.mkdirs()
            file.createNewFile()
            "ok"
        } catch (e: Exception) {
            Log.e(TAG, "prepareStagedUploadFile error: ${e.message}")
            "err:${e.message}"
        }
    }

    @JvmStatic
    fun appendStagedUploadChunk(context: Context, fileKey: String, base64Chunk: String): String {
        return try {
            val file = getStagedUploadFile(context, fileKey)
            val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
            FileOutputStream(file, true).use { fos ->
                fos.write(bytes)
            }
            "ok"
        } catch (e: Exception) {
            Log.e(TAG, "appendStagedUploadChunk error: ${e.message}")
            "err:${e.message}"
        }
    }

    @JvmStatic
    fun enqueueWebPostUpload(
        context: Context,
        uploadId: String,
        userId: String,
        accessToken: String?,
        mediaFileKey: String,
        thumbFileKey: String?,
        mediaType: String,
        caption: String,
        tagsJson: String,
        soundId: String?
    ): String {
        return try {
            val mediaPaths = ArrayList<String>()
            val trimmedKey = mediaFileKey.trim()
            if (trimmedKey.startsWith("[")) {
                val keyArr = org.json.JSONArray(trimmedKey)
                for (i in 0 until keyArr.length()) {
                    val k = keyArr.optString(i, "")
                    if (k.isNotBlank()) {
                        val f = getStagedUploadFile(context, k)
                        if (f.exists() && f.length() > 0L) {
                            mediaPaths.add(f.absolutePath)
                        }
                    }
                }
            } else {
                val mediaFile = getStagedUploadFile(context, mediaFileKey)
                if (mediaFile.exists() && mediaFile.length() > 0L) {
                    mediaPaths.add(mediaFile.absolutePath)
                }
            }
            if (mediaPaths.isEmpty()) {
                return "err:staged media file missing"
            }
            val thumbPath = if (!thumbFileKey.isNullOrBlank()) {
                val tf = getStagedUploadFile(context, thumbFileKey)
                if (tf.exists() && tf.length() > 0L) tf.absolutePath else ""
            } else {
                ""
            }

            val data = Data.Builder()
                .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_WEB_POST)
                .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
                .putString(UploadWorker.KEY_USER_ID, userId)
                .putString(UploadWorker.KEY_ACCESS_TOKEN, accessToken ?: "")
                .putString(UploadWorker.KEY_MEDIA_PATH, mediaPaths.first())
                .putStringArray(UploadWorker.KEY_MEDIA_PATHS, mediaPaths.toTypedArray())
                .putString(UploadWorker.KEY_THUMB_PATH, thumbPath)
                .putString(UploadWorker.KEY_MEDIA_TYPE, mediaType)
                .putString(UploadWorker.KEY_CAPTION, caption)
                .putString(UploadWorker.KEY_TAGS_JSON, tagsJson)
                .putString(UploadWorker.KEY_SOUND_ID, soundId ?: "")
                .build()

            enqueueUploadRequest(context, "upload_$uploadId", data)
            "ok"
        } catch (e: Exception) {
            Log.e(TAG, "enqueueWebPostUpload error: ${e.message}")
            "err:${e.message}"
        }
    }

    @JvmStatic
    fun enqueueFeedPostUpload(
        context: Context,
        mediaPath: String,
        contentType: String,
        caption: String,
        tags: String
    ) {
        val uploadId = "feed_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_FEED_POST)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_MEDIA_PATH, mediaPath)
            .putString(UploadWorker.KEY_MEDIA_TYPE, contentType)
            .putString(UploadWorker.KEY_CAPTION, caption)
            .putString(UploadWorker.KEY_TAGS_JSON, tags)
            .build()

        enqueueUploadRequest(context, uploadId, data)
    }

    @JvmStatic
    fun enqueueSongUpload(
        context: Context,
        audioPath: String,
        title: String,
        artist: String,
        coverPath: String,
        genre: String
    ) {
        val uploadId = "song_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_SONG)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_AUDIO_PATH, audioPath)
            .putString(UploadWorker.KEY_TITLE, title)
            .putString(UploadWorker.KEY_ARTIST, artist)
            .putString(UploadWorker.KEY_COVER_PATH, coverPath)
            .putString(UploadWorker.KEY_GENRE, genre)
            .build()

        enqueueUploadRequest(context, uploadId, data)
    }

    @JvmStatic
    fun enqueueVideoSongUpload(
        context: Context,
        audioPath: String,
        videoPath: String,
        title: String,
        artist: String,
        coverPath: String,
        genre: String
    ) {
        val uploadId = "vsong_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_VIDEO_SONG)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_AUDIO_PATH, audioPath)
            .putString(UploadWorker.KEY_VIDEO_PATH, videoPath)
            .putString(UploadWorker.KEY_TITLE, title)
            .putString(UploadWorker.KEY_ARTIST, artist)
            .putString(UploadWorker.KEY_COVER_PATH, coverPath)
            .putString(UploadWorker.KEY_GENRE, genre)
            .build()

        enqueueUploadRequest(context, uploadId, data)
    }

    @JvmStatic
    fun enqueueProductUpload(
        context: Context,
        title: String,
        mediaPaths: ArrayList<String>
    ) {
        val uploadId = "product_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_PRODUCT)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_TITLE, title)
            .putStringArray(UploadWorker.KEY_MEDIA_PATHS, mediaPaths.toTypedArray())
            .build()

        enqueueUploadRequest(context, uploadId, data)
    }

    private fun enqueueUploadRequest(context: Context, uniqueWorkName: String, data: Data) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("banterlore_upload")
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            uniqueWorkName,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    @JvmStatic
    fun enqueueMediaPreCache(context: Context, urls: List<String>, bytesToPrecache: Long) {
        if (urls.isEmpty()) return
        val boundedUrls = urls.filter { it.startsWith("http") }.take(15).toTypedArray()
        if (boundedUrls.isEmpty()) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val data = Data.Builder()
            .putStringArray(MediaPreCacheWorker.KEY_URLS, boundedUrls)
            .putLong(MediaPreCacheWorker.KEY_BYTES, bytesToPrecache)
            .build()

        val request = OneTimeWorkRequestBuilder<MediaPreCacheWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            PRECACHE_WORK,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    @JvmStatic
    fun schedulePeriodicMaintenance(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .build()

        val cleanupRequest = PeriodicWorkRequestBuilder<CacheCleanupWorker>(
            24, TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_CLEANUP_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            cleanupRequest
        )
    }

    @JvmStatic
    fun scheduleNotificationPolling(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val pollRequest = PeriodicWorkRequestBuilder<NotificationPollWorker>(
            15, TimeUnit.MINUTES
        )
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            "banterlore_notification_poll_work",
            ExistingPeriodicWorkPolicy.KEEP,
            pollRequest
        )
    }
}
