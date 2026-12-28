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
import com.banterlore.app.upload.SupabaseClient

/**
 * Central WorkManager coordinator for BanterLore.
 * Replaces Foreground Services with system-managed JobScheduler work (zero FGS Play Console declarations).
 */
object WorkUploadScheduler {

    private const val TAG = "WorkUploadScheduler"
    private const val PERIODIC_CLEANUP_WORK = "banterlore_cache_cleanup_work"
    private const val PRECACHE_WORK = "banterlore_media_precache_work"
    private const val KEY_ACTIVE_POST_UPLOADS = "active_post_uploads_json"
    private const val KEY_USER_CANCELLED_POST_UPLOADS = "user_cancelled_post_uploads_json"
    private const val ACTIVE_UPLOAD_TTL_MS = 30 * 60 * 1000L
    private const val USER_CANCEL_TTL_MS = 30 * 60 * 1000L

    @JvmStatic
    fun markPostUploadCancelled(context: Context, uploadId: String) {
        val safeId = uploadId.trim().take(160)
        if (safeId.isBlank()) return
        try {
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = org.json.JSONObject(prefs.getString(KEY_USER_CANCELLED_POST_UPLOADS, "{}") ?: "{}")
            val now = System.currentTimeMillis()
            val keys = obj.keys()
            val expired = ArrayList<String>()
            while (keys.hasNext()) {
                val key = keys.next()
                val age = now - obj.optLong(key, 0L)
                if (age !in 0..USER_CANCEL_TTL_MS) expired.add(key)
            }
            expired.forEach { obj.remove(it) }
            obj.put(safeId, now)
            prefs.edit().putString(KEY_USER_CANCELLED_POST_UPLOADS, obj.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Could not mark explicit upload cancellation: ${e.message}")
        }
    }

    @JvmStatic
    fun wasPostUploadCancelledByUser(context: Context, uploadId: String): Boolean {
        return try {
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = org.json.JSONObject(prefs.getString(KEY_USER_CANCELLED_POST_UPLOADS, "{}") ?: "{}")
            val timestamp = obj.optLong(uploadId, 0L)
            val age = System.currentTimeMillis() - timestamp
            timestamp > 0L && age in 0..USER_CANCEL_TTL_MS
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun clearPostUploadCancelled(context: Context, uploadId: String) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = org.json.JSONObject(prefs.getString(KEY_USER_CANCELLED_POST_UPLOADS, "{}") ?: "{}")
            obj.remove(uploadId)
            prefs.edit().putString(KEY_USER_CANCELLED_POST_UPLOADS, obj.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Could not clear upload cancellation marker: ${e.message}")
        }
    }

    @JvmStatic
    fun markPostUploadActive(context: Context, uploadId: String) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val obj = try {
                org.json.JSONObject(prefs.getString(KEY_ACTIVE_POST_UPLOADS, "{}") ?: "{}")
            } catch (_: Exception) {
                org.json.JSONObject()
            }
            obj.put(uploadId, now)
            prefs.edit().putString(KEY_ACTIVE_POST_UPLOADS, obj.toString()).apply()
        } catch (_: Exception) {}
    }

    @JvmStatic
    fun clearPostUploadActive(context: Context, uploadId: String) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = try {
                org.json.JSONObject(prefs.getString(KEY_ACTIVE_POST_UPLOADS, "{}") ?: "{}")
            } catch (_: Exception) {
                return
            }
            if (obj.has(uploadId)) {
                obj.remove(uploadId)
                prefs.edit().putString(KEY_ACTIVE_POST_UPLOADS, obj.toString()).apply()
            }
        } catch (_: Exception) {}
    }

    @JvmStatic
    fun hasActivePostUpload(context: Context, uploadId: String): Boolean {
        val safeId = uploadId.trim()
        if (safeId.isBlank() || safeId.length > 160 || !safeId.matches(Regex("[a-zA-Z0-9_-]+"))) return false
        return try {
            val wm = WorkManager.getInstance(context.applicationContext)
            val uniqueNames = listOf("upload_$safeId", safeId).distinct()
            val workInfos = uniqueNames.flatMap { name ->
                wm.getWorkInfosForUniqueWork(name).get()
            }
            if (workInfos.any {
                    it.state == androidx.work.WorkInfo.State.RUNNING ||
                        it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                        it.state == androidx.work.WorkInfo.State.BLOCKED
                }) return true
            val prefs = context.applicationContext.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val active = org.json.JSONObject(prefs.getString(KEY_ACTIVE_POST_UPLOADS, "{}") ?: "{}")
            val timestamp = active.optLong(safeId, 0L)
            val age = System.currentTimeMillis() - timestamp
            timestamp > 0L && age in 0..ACTIVE_UPLOAD_TTL_MS
        } catch (e: Exception) {
            Log.w(TAG, "Cannot verify upload $safeId state; treating it as active: ${e.message}")
            true
        }
    }

    @JvmStatic
    fun hasActivePostUpload(context: Context): Boolean {
        try {
            val appCtx = context.applicationContext
            val workInfos = try {
                WorkManager.getInstance(appCtx).getWorkInfosByTag("banterlore_post_upload").get()
            } catch (e: Exception) {
                // Do not allow a second post when the scheduler cannot establish whether
                // an earlier durable upload is still queued or running.
                Log.w(TAG, "Cannot verify active post uploads; keeping upload lock: ${e.message}")
                return true
            }
            val wmActive = workInfos.any {
                it.state == androidx.work.WorkInfo.State.RUNNING ||
                    it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                    it.state == androidx.work.WorkInfo.State.BLOCKED
            }

            val prefs = appCtx.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = try {
                org.json.JSONObject(prefs.getString(KEY_ACTIVE_POST_UPLOADS, "{}") ?: "{}")
            } catch (_: Exception) {
                org.json.JSONObject()
            }
            val now = System.currentTimeMillis()
            // When WorkManager reports no active post jobs, only honor very recent (< 15s) markers to cover enqueue race
            val maxAgeMs = if (wmActive) ACTIVE_UPLOAD_TTL_MS else 15_000L
            var changed = false
            val activeIds = mutableListOf<String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ts = obj.optLong(k, 0L)
                if (now - ts in 0..maxAgeMs) {
                    activeIds.add(k)
                } else {
                    changed = true
                }
            }
            if (changed) {
                val cleaned = org.json.JSONObject()
                activeIds.forEach { cleaned.put(it, obj.optLong(it, now)) }
                prefs.edit().putString(KEY_ACTIVE_POST_UPLOADS, cleaned.toString()).apply()
            }
            if (wmActive || activeIds.isNotEmpty()) {
                return true
            }
        } catch (e: Exception) {
            Log.w(TAG, "hasActivePostUpload check failed; keeping upload lock: ${e.message}")
            return true
        }
        return false
    }

    /**
     * Conservative cleanup gate: if WorkManager cannot be queried, preserve staged
     * media. These files are the durable source for uploads waiting on connectivity.
     */
    @JvmStatic
    fun canCleanupStagedUploads(context: Context): Boolean {
        val appCtx = context.applicationContext
        val workInfos = try {
            WorkManager.getInstance(appCtx).getWorkInfosByTag("banterlore_upload").get()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot verify post upload state; preserving staged files: ${e.message}")
            return false
        }
        if (workInfos.any {
                it.state == androidx.work.WorkInfo.State.RUNNING ||
                    it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                    it.state == androidx.work.WorkInfo.State.BLOCKED
            }) return false

        return try {
            val prefs = appCtx.getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = org.json.JSONObject(prefs.getString(KEY_ACTIVE_POST_UPLOADS, "{}") ?: "{}")
            val now = System.currentTimeMillis()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val timestamp = obj.optLong(keys.next(), 0L)
                if (now - timestamp in 0..ACTIVE_UPLOAD_TTL_MS) return false
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot verify active upload markers; preserving staged files: ${e.message}")
            false
        }
    }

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
        contentDeclarationJson: String,
        soundId: String?,
        trimStartMs: Long,
        trimEndMs: Long,
        clipStart: Double,
        clipEnd: Double
    ): String {
        return try {
            if (hasActivePostUpload(context)) {
                return "err:Another post is currently uploading. Please wait until it finishes."
            }
            val mediaPaths = ArrayList<String>()
            val trimmedKey = mediaFileKey.trim()
            if (trimmedKey.startsWith("[")) {
                val keyArr = org.json.JSONArray(trimmedKey)
                if (keyArr.length() !in 1..20) return "err:post must contain 1 to 20 staged media files"
                for (i in 0 until keyArr.length()) {
                    val k = keyArr.optString(i, "").trim()
                    if (k.isBlank()) return "err:staged media key is empty"
                    val staged = getStagedUploadFile(context, k)
                    if (!staged.isFile || staged.length() <= 0L) {
                        return "err:staged media file missing: $k"
                    }
                    mediaPaths.add(staged.canonicalPath)
                }
            } else {
                val mediaFile = getStagedUploadFile(context, trimmedKey)
                if (!mediaFile.isFile || mediaFile.length() <= 0L) {
                    return "err:staged media file missing"
                }
                mediaPaths.add(mediaFile.canonicalPath)
            }
            if (mediaPaths.isEmpty() || mediaPaths.size > 20) {
                return "err:post must contain 1 to 20 staged media files"
            }
            if (mediaType.equals("video", ignoreCase = true) && mediaPaths.size != 1) {
                return "err:video posts require exactly one staged video"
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
                .putString(UploadWorker.KEY_CONTENT_DECLARATION_JSON, contentDeclarationJson)
                .putString(UploadWorker.KEY_SOUND_ID, soundId ?: "")
                .putLong(UploadWorker.KEY_TRIM_START_MS, trimStartMs.coerceAtLeast(0L))
                .putLong(UploadWorker.KEY_TRIM_END_MS, trimEndMs.coerceAtLeast(0L))
                .putDouble(UploadWorker.KEY_CLIP_START_SECONDS, clipStart.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0)
                .putDouble(UploadWorker.KEY_CLIP_END_SECONDS, clipEnd.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 30.0)
                .build()

            markPostUploadActive(context, uploadId)
            enqueueUploadRequest(context, "upload_$uploadId", data, isPostUpload = true)
            "ok"
        } catch (e: Exception) {
            clearPostUploadActive(context, uploadId)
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
        if (hasActivePostUpload(context)) return
        SupabaseClient.init(context)
        val uploadUserId = SupabaseClient.currentUserId ?: ""
        val uploadToken = SupabaseClient.currentUserToken ?: ""
        val uploadId = "feed_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_FEED_POST)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_USER_ID, uploadUserId)
            .putString(UploadWorker.KEY_ACCESS_TOKEN, uploadToken)
            .putString(UploadWorker.KEY_MEDIA_PATH, mediaPath)
            .putString(UploadWorker.KEY_MEDIA_TYPE, contentType)
            .putString(UploadWorker.KEY_CAPTION, caption)
            .putString(UploadWorker.KEY_TAGS_JSON, tags)
            .build()

        markPostUploadActive(context, uploadId)
        enqueueUploadRequest(context, uploadId, data, isPostUpload = true)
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
        SupabaseClient.init(context)
        val uploadUserId = SupabaseClient.currentUserId ?: ""
        val uploadToken = SupabaseClient.currentUserToken ?: ""
        val uploadId = "song_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_SONG)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_USER_ID, uploadUserId)
            .putString(UploadWorker.KEY_ACCESS_TOKEN, uploadToken)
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
        SupabaseClient.init(context)
        val uploadUserId = SupabaseClient.currentUserId ?: ""
        val uploadToken = SupabaseClient.currentUserToken ?: ""
        val uploadId = "vsong_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_VIDEO_SONG)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_USER_ID, uploadUserId)
            .putString(UploadWorker.KEY_ACCESS_TOKEN, uploadToken)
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
        SupabaseClient.init(context)
        val uploadUserId = SupabaseClient.currentUserId ?: ""
        val uploadToken = SupabaseClient.currentUserToken ?: ""
        val uploadId = "product_${UUID.randomUUID()}"
        val data = Data.Builder()
            .putString(UploadWorker.KEY_KIND, UploadWorker.KIND_PRODUCT)
            .putString(UploadWorker.KEY_UPLOAD_ID, uploadId)
            .putString(UploadWorker.KEY_USER_ID, uploadUserId)
            .putString(UploadWorker.KEY_ACCESS_TOKEN, uploadToken)
            .putString(UploadWorker.KEY_TITLE, title)
            .putStringArray(UploadWorker.KEY_MEDIA_PATHS, mediaPaths.toTypedArray())
            .build()

        enqueueUploadRequest(context, uploadId, data)
    }

    @JvmStatic
    fun cancelPostUpload(context: Context, uploadId: String): Boolean {
        val safeId = uploadId.trim()
        if (safeId.isBlank() || safeId.length > 160 || !safeId.matches(Regex("[a-zA-Z0-9_-]+"))) return false
        return try {
            // Keep the active marker briefly: WorkManager cancellation is asynchronous,
            // and cleanup must not race a worker that is still unwinding.
            markPostUploadCancelled(context, safeId)
            val workManager = WorkManager.getInstance(context.applicationContext)
            // Web composer jobs are named upload_<id>; the legacy native feed bridge
            // uses the raw feed_<id> upload ID as its unique work name.
            workManager.cancelUniqueWork("upload_$safeId")
            workManager.cancelUniqueWork(safeId)
            true
        } catch (e: Exception) {
            clearPostUploadCancelled(context, safeId)
            Log.e(TAG, "cancelPostUpload error: ${e.message}")
            false
        }
    }

    private fun enqueueUploadRequest(context: Context, uniqueWorkName: String, data: Data, isPostUpload: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val builder = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("banterlore_upload")
        if (isPostUpload) {
            builder.addTag("banterlore_post_upload")
        }

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            uniqueWorkName,
            ExistingWorkPolicy.KEEP,
            builder.build()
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

    @JvmStatic
    fun triggerImmediateNotificationPoll(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val immediateRequest = OneTimeWorkRequestBuilder<NotificationPollWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "banterlore_notification_poll_now",
            ExistingWorkPolicy.REPLACE,
            immediateRequest
        )
    }

    @JvmStatic
    fun scheduleContactWatch(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val contactWatchRequest = PeriodicWorkRequestBuilder<ContactWatchWorker>(
            1, TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            "banterlore_contact_watch_work",
            ExistingPeriodicWorkPolicy.UPDATE,
            contactWatchRequest
        )
        scheduleContactUriTrigger(context)
    }

    @JvmStatic
    fun scheduleContactUriTrigger(context: Context) {
        val mgr = com.banterlore.app.recommendations.ContactRecommendationManager
        if (!mgr.hasContactsPermission(context)) {
            return
        }
        com.banterlore.app.upload.SupabaseClient.init(context.applicationContext)
        val myId = com.banterlore.app.upload.SupabaseClient.currentUserId?.takeIf { it.isNotBlank() }
            ?: com.banterlore.app.NotificationHelper.getCurrentAccountId(context.applicationContext)?.takeIf { it.isNotBlank() }
        if (myId.isNullOrBlank() || !mgr.hasContactSyncConsent(context, myId)) {
            cancelContactWatchWork(context)
            return
        }
        try {
            val triggerConstraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .addContentUriTrigger(android.provider.ContactsContract.Contacts.CONTENT_URI, true)
                .setTriggerContentUpdateDelay(5, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(60, TimeUnit.SECONDS)
                .build()

            val triggerRequest = OneTimeWorkRequestBuilder<ContactWatchWorker>()
                .setConstraints(triggerConstraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "banterlore_contact_uri_trigger_work",
                ExistingWorkPolicy.REPLACE,
                triggerRequest
            )
        } catch (_: Exception) {}
    }

    @JvmStatic
    fun cancelContactWatchWork(context: Context) {
        try {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork("banterlore_contact_uri_trigger_work")
            wm.cancelUniqueWork("banterlore_contact_watch_work")
        } catch (_: Exception) {}
    }
}
