package com.banterlore.app.work

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.MediaPreparationHelper
import com.banterlore.app.upload.Mp4FastStart
import com.banterlore.app.upload.SupabaseClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * WorkManager-backed background media uploader.
 * Executes via Android JobScheduler without calling setForeground(), so it survives
 * app closure and connectivity drops WITHOUT requiring FOREGROUND_SERVICE_DATA_SYNC.
 */
class UploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        SupabaseClient.init(applicationContext)

        val kind = inputData.getString(KEY_KIND) ?: return Result.failure()
        val uploadId = inputData.getString(KEY_UPLOAD_ID) ?: UUID.randomUUID().toString()
        val authToken = inputData.getString(KEY_ACCESS_TOKEN)
            ?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserToken

        return try {
            when (kind) {
                KIND_WEB_POST, KIND_FEED_POST -> handleFeedPost(uploadId, authToken)
                KIND_SONG -> handleSong(uploadId, authToken)
                KIND_VIDEO_SONG -> handleVideoSong(uploadId, authToken)
                KIND_PRODUCT -> handleProduct(uploadId, authToken)
                else -> Result.failure()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in UploadWorker ($kind)", e)
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                notifyFailure(uploadId, "Unable to complete background upload. Please try again.")
                Result.failure()
            }
        }
    }

    private suspend fun handleFeedPost(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserId
        if (userId.isNullOrBlank()) {
            Log.e(TAG, "Missing userId for feed post upload $uploadId")
            return Result.failure()
        }

        val singleMediaPath = inputData.getString(KEY_MEDIA_PATH) ?: ""
        val rawPaths = inputData.getStringArray(KEY_MEDIA_PATHS)
        val mediaPaths = (if (rawPaths != null && rawPaths.isNotEmpty()) rawPaths.toList() else listOf(singleMediaPath))
            .filter { it.isNotBlank() && File(it).let { f -> f.exists() && f.length() > 0L } }
        val thumbPath = inputData.getString(KEY_THUMB_PATH) ?: ""
        val mediaType = inputData.getString(KEY_MEDIA_TYPE) ?: "video"
        val caption = inputData.getString(KEY_CAPTION)?.trim() ?: ""
        val tagsJsonStr = inputData.getString(KEY_TAGS_JSON) ?: "[]"
        val soundId = inputData.getString(KEY_SOUND_ID)?.trim() ?: ""

        if (mediaPaths.isEmpty()) {
            Log.e(TAG, "Staged media file missing: $singleMediaPath")
            return Result.failure()
        }

        val isVideo = mediaType.equals("video", ignoreCase = true)
        val ts = System.currentTimeMillis()
        val uploadedUrls = mutableListOf<String>()

        broadcastProgress(uploadId, "profile", mediaType, caption, 5, "uploading")
        if (isVideo) {
            val rawMediaFile = File(mediaPaths.first())
            val fastStartFile = File(applicationContext.cacheDir, "faststart_${uploadId}_${ts}.mp4")
            val mediaFile = if (Mp4FastStart.optimize(rawMediaFile, fastStartFile) && fastStartFile.exists() && fastStartFile.length() > 0L) {
                fastStartFile
            } else {
                rawMediaFile
            }
            val remotePath = "user-posts/$userId/$ts.mp4"
            val publicMediaUrl = SupabaseClient.uploadFileToBucket(
                bucket = "media-uploads",
                path = remotePath,
                file = mediaFile,
                mimeType = "video/mp4",
                authTokenOverride = authToken,
                onProgress = { pct ->
                    val scaled = 5 + ((pct * 80) / 100)
                    broadcastProgress(uploadId, "profile", mediaType, caption, scaled, "uploading")
                }
            )
            if (fastStartFile.exists() && mediaFile != rawMediaFile) {
                fastStartFile.delete()
            } else if (fastStartFile.exists()) {
                fastStartFile.delete()
            }
            if (!publicMediaUrl.isNullOrBlank()) {
                uploadedUrls.add(publicMediaUrl)
            }
        } else {
            val totalFiles = mediaPaths.size.coerceAtLeast(1)
            for ((idx, path) in mediaPaths.withIndex()) {
                val mediaFile = File(path)
                var fileToUpload = mediaFile
                var compressedTempFile: File? = null
                if (!mediaFile.name.endsWith(".webp", ignoreCase = true)) {
                    compressedTempFile = MediaPreparationHelper.prepareImageFileForUpload(applicationContext, mediaFile, 1440)
                    if (compressedTempFile != null) {
                        fileToUpload = compressedTempFile
                    }
                }
                val basePct = 5 + ((idx * 80) / totalFiles)
                val spanPct = (80 / totalFiles).coerceAtLeast(5)
                val remotePath = "user-posts/$userId/${ts}_$idx.webp"
                val url = SupabaseClient.uploadFileToBucket(
                    bucket = "media-uploads",
                    path = remotePath,
                    file = fileToUpload,
                    mimeType = "image/webp",
                    authTokenOverride = authToken,
                    onProgress = { pct ->
                        val scaled = (basePct + ((pct * spanPct) / 100)).coerceIn(5, 86)
                        broadcastProgress(uploadId, "profile", mediaType, caption, scaled, "uploading")
                    }
                )
                compressedTempFile?.delete()
                if (!url.isNullOrBlank()) {
                    uploadedUrls.add(url)
                }
            }
        }

        val publicMediaUrl = uploadedUrls.firstOrNull()
        if (publicMediaUrl.isNullOrBlank() || (!isVideo && uploadedUrls.size < mediaPaths.size)) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                broadcastProgress(uploadId, "profile", mediaType, caption, 10, "uploading")
                Result.retry()
            } else {
                broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", "Could not upload media file to storage.")
                notifyFailure(uploadId, "Could not upload media file to storage.")
                Result.failure()
            }
        }

        broadcastProgress(uploadId, "profile", mediaType, caption, 88, "processing")
        var publicThumbUrl: String? = if (!isVideo) publicMediaUrl else null
        if (isVideo && thumbPath.isNotBlank()) {
            val thumbFile = File(thumbPath)
            if (thumbFile.exists() && thumbFile.length() > 0L) {
                publicThumbUrl = SupabaseClient.uploadFileToBucket(
                    bucket = "media-uploads",
                    path = "user-posts/thumbnails/$userId/$ts.webp",
                    file = thumbFile,
                    mimeType = "image/webp",
                    authTokenOverride = authToken
                )
            }
        }

        broadcastProgress(uploadId, "profile", mediaType, caption, 94, "processing")
        val resolvedProfileId = SupabaseClient.resolveProfileId(userId, authToken) ?: userId
        val specTagsArray = parseTagsArray(tagsJsonStr)
        val postPayload = JSONObject().apply {
            put("user_id", userId)
            put("caption", if (caption.isNotEmpty()) caption else JSONObject.NULL)
            put("media_url", publicMediaUrl)
            if (!isVideo && uploadedUrls.size > 1) {
                put("media_urls", JSONArray(uploadedUrls))
            }
            put("thumbnail_url", publicThumbUrl ?: JSONObject.NULL)
            put("post_type", if (isVideo) "video" else "photo")
            put("sound_id", if (soundId.isNotEmpty()) soundId else JSONObject.NULL)
            put("specialization_tags", specTagsArray)
        }

        var inserted = SupabaseClient.insertRow("user_posts", postPayload, authToken)
        if (inserted == null && resolvedProfileId != userId) {
            postPayload.put("user_id", resolvedProfileId)
            inserted = SupabaseClient.insertRow("user_posts", postPayload, authToken)
        }
        if (inserted == null) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", "Media uploaded, but publishing the post failed.")
                notifyFailure(uploadId, "Media uploaded, but publishing the post failed.")
                Result.failure()
            }
        }

        if (soundId.isNotEmpty()) {
            SupabaseClient.incrementSoundUseCount(soundId, authToken)
        }

        // Clean up staged files only after DB insert succeeds
        mediaPaths.forEach { cleanupStagedFile(it) }
        if (thumbPath.isNotBlank()) cleanupStagedFile(thumbPath)

        val postId = inserted.optString("id", "")
        broadcastProgress(uploadId, "profile", mediaType, caption, 100, "completed")
        recordCompletedUpload(uploadId, inserted.toString())

        val route = if (postId.isNotEmpty()) "/post/$postId" else "/user/$userId"
        NotificationHelper.showNotification(
            applicationContext,
            "Post published!",
            "Your post is now live on your profile under Recent Media and on Explore.",
            Math.abs(uploadId.hashCode()),
            route,
            "center",
            publicThumbUrl
        )
        return Result.success()
    }

    private suspend fun handleSong(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserId
        val audioPath = inputData.getString(KEY_AUDIO_PATH) ?: ""
        val coverPath = inputData.getString(KEY_COVER_PATH) ?: ""
        val title = inputData.getString(KEY_TITLE) ?: "Untitled Track"
        val artist = inputData.getString(KEY_ARTIST) ?: ""
        val genre = inputData.getString(KEY_GENRE) ?: ""

        val audioFile = File(audioPath)
        if (!audioFile.exists() || audioFile.length() == 0L) return Result.failure()

        val ts = System.currentTimeMillis()
        val audioUrl = SupabaseClient.uploadFileToBucket(
            bucket = "media-uploads",
            path = "songs/${userId ?: "creator"}/$ts.mp3",
            file = audioFile,
            mimeType = "audio/mpeg",
            authTokenOverride = authToken
        ) ?: return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()

        var coverUrl: String? = null
        if (coverPath.isNotBlank()) {
            val coverFile = File(coverPath)
            if (coverFile.exists()) {
                coverUrl = SupabaseClient.uploadFileToBucket(
                    bucket = "media-uploads",
                    path = "songs/covers/${userId ?: "creator"}/$ts.webp",
                    file = coverFile,
                    mimeType = "image/webp",
                    authTokenOverride = authToken
                )
            }
        }

        if (!userId.isNullOrBlank()) {
            val row = JSONObject().apply {
                put("user_id", userId)
                put("title", title)
                put("artist", artist)
                put("audio_url", audioUrl)
                put("image_url", coverUrl ?: JSONObject.NULL)
                put("genre", genre)
            }
            SupabaseClient.insertRow("posted_songs", row, authToken)
        }

        NotificationHelper.showNotification(
            applicationContext,
            "Track published!",
            "$title is now live on BanterLore Music.",
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            coverUrl
        )
        return Result.success()
    }

    private suspend fun handleVideoSong(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserId
        val audioPath = inputData.getString(KEY_AUDIO_PATH) ?: ""
        val videoPath = inputData.getString(KEY_VIDEO_PATH) ?: ""
        val coverPath = inputData.getString(KEY_COVER_PATH) ?: ""
        val title = inputData.getString(KEY_TITLE) ?: "Untitled Video Track"
        val artist = inputData.getString(KEY_ARTIST) ?: ""
        val genre = inputData.getString(KEY_GENRE) ?: ""
        val ts = System.currentTimeMillis()

        val rawVideoFile = File(videoPath)
        val audioFile = File(audioPath)
        var videoUrl: String? = null
        if (rawVideoFile.exists() && rawVideoFile.length() > 0L) {
            val fastVideoFile = File(applicationContext.cacheDir, "vsong_fast_${uploadId}_${ts}.mp4")
            val fileToUpload = if (Mp4FastStart.optimize(rawVideoFile, fastVideoFile) && fastVideoFile.exists() && fastVideoFile.length() > 0L) {
                fastVideoFile
            } else {
                rawVideoFile
            }
            videoUrl = SupabaseClient.uploadFileToBucket(
                bucket = "media-uploads",
                path = "songs/videos/${userId ?: "creator"}/$ts.mp4",
                file = fileToUpload,
                mimeType = "video/mp4",
                authTokenOverride = authToken
            )
            if (fastVideoFile.exists()) fastVideoFile.delete()
        }
        var audioUrl: String? = null
        if (audioFile.exists() && audioFile.length() > 0L) {
            audioUrl = SupabaseClient.uploadFileToBucket(
                bucket = "media-uploads",
                path = "songs/${userId ?: "creator"}/$ts.mp3",
                file = audioFile,
                mimeType = "audio/mpeg",
                authTokenOverride = authToken
            )
        }
        if (videoUrl == null && audioUrl == null) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }

        var coverUrl: String? = null
        if (coverPath.isNotBlank()) {
            val coverFile = File(coverPath)
            if (coverFile.exists()) {
                coverUrl = SupabaseClient.uploadFileToBucket(
                    bucket = "media-uploads",
                    path = "songs/covers/${userId ?: "creator"}/$ts.webp",
                    file = coverFile,
                    mimeType = "image/webp",
                    authTokenOverride = authToken
                )
            }
        }

        if (!userId.isNullOrBlank()) {
            val row = JSONObject().apply {
                put("user_id", userId)
                put("title", title)
                put("artist", artist)
                put("audio_url", audioUrl ?: videoUrl)
                put("video_url", videoUrl ?: JSONObject.NULL)
                put("image_url", coverUrl ?: JSONObject.NULL)
                put("genre", genre)
            }
            SupabaseClient.insertRow("posted_songs", row, authToken)
        }

        NotificationHelper.showNotification(
            applicationContext,
            "Music video published!",
            "$title is now live on BanterLore.",
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            coverUrl
        )
        return Result.success()
    }

    private suspend fun handleProduct(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
            ?: SupabaseClient.currentUserId
        val title = inputData.getString(KEY_TITLE) ?: "Product"
        val mediaPaths = inputData.getStringArray(KEY_MEDIA_PATHS) ?: emptyArray()
        val uploadedUrls = mutableListOf<String>()
        val ts = System.currentTimeMillis()

        for ((idx, path) in mediaPaths.withIndex()) {
            val f = File(path)
            if (!f.exists() || f.length() == 0L) continue
            val isVid = path.endsWith(".mp4", ignoreCase = true)
            val url = SupabaseClient.uploadFileToBucket(
                bucket = "media-uploads",
                path = "shop/${userId ?: "seller"}/${ts}_$idx.${if (isVid) "mp4" else "webp"}",
                file = f,
                mimeType = if (isVid) "video/mp4" else "image/webp",
                authTokenOverride = authToken
            )
            if (url != null) uploadedUrls.add(url)
        }

        if (uploadedUrls.isEmpty() && mediaPaths.isNotEmpty()) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }

        NotificationHelper.showNotification(
            applicationContext,
            "Product uploaded!",
            "$title media finished uploading in the background.",
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            uploadedUrls.firstOrNull()
        )
        return Result.success()
    }

    private fun parseTagsArray(raw: String): JSONArray {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            return try {
                JSONArray(trimmed)
            } catch (_: Exception) {
                JSONArray()
            }
        }
        val arr = JSONArray()
        if (trimmed.isNotEmpty()) {
            trimmed.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
        }
        return arr
    }

    private fun cleanupStagedFile(path: String) {
        try {
            val f = File(path)
            val stagedRoot = File(applicationContext.filesDir, "pending_uploads")
            if (f.exists() && f.absolutePath.startsWith(stagedRoot.absolutePath)) {
                f.delete()
            }
        } catch (_: Exception) {}
    }

    private fun broadcastProgress(
        uploadId: String,
        channel: String,
        mediaType: String,
        title: String,
        progress: Int,
        status: String,
        error: String? = null
    ) {
        try {
            val intent = Intent(ACTION_UPLOAD_PROGRESS).apply {
                setPackage(applicationContext.packageName)
                putExtra("upload_id", uploadId)
                putExtra("channel", channel)
                putExtra("media_type", mediaType)
                putExtra("title", title)
                putExtra("progress", progress)
                putExtra("status", status)
                if (error != null) putExtra("error", error)
            }
            applicationContext.sendBroadcast(intent)
        } catch (_: Exception) {}
    }

    private fun recordCompletedUpload(uploadId: String, postJsonStr: String) {
        try {
            val prefs = applicationContext.getSharedPreferences(PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY_COMPLETED_EVENTS, "[]") ?: "[]")
            val entry = JSONObject().apply {
                put("uploadId", uploadId)
                put("postJson", postJsonStr)
                put("timestamp", System.currentTimeMillis())
            }
            arr.put(entry)
            prefs.edit().putString(KEY_COMPLETED_EVENTS, arr.toString()).apply()

            val intent = Intent(ACTION_UPLOAD_COMPLETED).apply {
                setPackage(applicationContext.packageName)
                putExtra("upload_id", uploadId)
                putExtra("post_json", postJsonStr)
            }
            applicationContext.sendBroadcast(intent)
        } catch (e: Exception) {
            Log.w(TAG, "recordCompletedUpload error: ${e.message}")
        }
    }

    private fun notifyFailure(uploadId: String, message: String) {
        NotificationHelper.showNotification(
            applicationContext,
            "Upload issue",
            message,
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            null
        )
    }

    companion object {
        private const val TAG = "UploadWorker"
        private const val MAX_RETRY_ATTEMPTS = 2

        const val ACTION_UPLOAD_COMPLETED = "com.banterlore.app.ACTION_UPLOAD_COMPLETED"
        const val ACTION_UPLOAD_PROGRESS = "com.banterlore.app.ACTION_UPLOAD_PROGRESS"
        const val PREFS_UPLOAD_EVENTS = "banterlore_upload_events"
        const val KEY_COMPLETED_EVENTS = "completed_events"

        const val KEY_KIND = "kind"
        const val KEY_UPLOAD_ID = "upload_id"
        const val KEY_USER_ID = "user_id"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_MEDIA_PATH = "media_path"
        const val KEY_THUMB_PATH = "thumb_path"
        const val KEY_MEDIA_TYPE = "media_type"
        const val KEY_CAPTION = "caption"
        const val KEY_TAGS_JSON = "tags_json"
        const val KEY_SOUND_ID = "sound_id"

        const val KEY_AUDIO_PATH = "audio_path"
        const val KEY_VIDEO_PATH = "video_path"
        const val KEY_COVER_PATH = "cover_path"
        const val KEY_TITLE = "title"
        const val KEY_ARTIST = "artist"
        const val KEY_GENRE = "genre"
        const val KEY_MEDIA_PATHS = "media_paths"

        const val KIND_WEB_POST = "web_post"
        const val KIND_FEED_POST = "feed_post"
        const val KIND_SONG = "song"
        const val KIND_VIDEO_SONG = "video_song"
        const val KIND_PRODUCT = "product"
    }
}
