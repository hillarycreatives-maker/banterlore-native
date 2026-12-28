package com.banterlore.app.work

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.banterlore.app.MainActivity
import com.banterlore.app.NotificationHelper
import com.banterlore.app.upload.MediaPreparationHelper
import com.banterlore.app.upload.Mp4FastStart
import com.banterlore.app.upload.SupabaseClient
import com.banterlore.app.upload.VideoCompressor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
            val result = when (kind) {
                KIND_WEB_POST, KIND_FEED_POST -> handleFeedPost(uploadId, authToken)
                KIND_SONG -> handleSong(uploadId, authToken)
                KIND_VIDEO_SONG -> handleVideoSong(uploadId, authToken)
                KIND_PRODUCT -> handleProduct(uploadId, authToken)
                else -> Result.failure()
            }
            if (result is Result.Failure && kind in UPLOAD_KINDS_WITH_STAGED_MEDIA) {
                // Terminal failures cannot resume in WorkManager. Release unfinished R2
                // multipart sessions and staged copies; the web upload queue retains its
                // original retryable media blobs and can stage them again on explicit retry.
                withContext(NonCancellable) {
                    cleanupTerminalUpload(uploadId, authToken)
                    if (kind == KIND_WEB_POST || kind == KIND_FEED_POST) {
                        WorkUploadScheduler.clearPostUploadCancelled(applicationContext, uploadId)
                    }
                }
            }
            if ((kind == KIND_WEB_POST || kind == KIND_FEED_POST) && result !is Result.Retry) {
                WorkUploadScheduler.clearPostUploadActive(applicationContext, uploadId)
                WorkUploadScheduler.clearPostUploadCancelled(applicationContext, uploadId)
            }
            result
        } catch (cancelled: CancellationException) {
            if (kind in UPLOAD_KINDS_WITH_STAGED_MEDIA) {
                withContext(NonCancellable) {
                    val explicitlyCancelled = (kind == KIND_WEB_POST || kind == KIND_FEED_POST) &&
                        WorkUploadScheduler.wasPostUploadCancelledByUser(applicationContext, uploadId)
                    if (explicitlyCancelled) {
                        cleanupTerminalUpload(uploadId, authToken)
                        WorkUploadScheduler.clearPostUploadActive(applicationContext, uploadId)
                        WorkUploadScheduler.clearPostUploadCancelled(applicationContext, uploadId)
                    } else {
                        // WorkManager also cancels workers for lost constraints, OS stops and
                        // process restarts. Preserve staged files and R2 part checkpoints so
                        // the durable job can resume instead of restarting or losing media.
                        Log.i(TAG, "Upload $uploadId was interrupted by the system; preserving resumable state.")
                    }
                }
            }
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in UploadWorker ($kind)", e)
            val message = e.message ?: ""
            if (e is IllegalArgumentException || message.contains("must be converted to H.264/AAC MP4", ignoreCase = true)) {
                if (kind in UPLOAD_KINDS_WITH_STAGED_MEDIA) {
                    withContext(NonCancellable) { cleanupTerminalUpload(uploadId, authToken) }
                }
                WorkUploadScheduler.clearPostUploadActive(applicationContext, uploadId)
                notifyFailure(uploadId, message.ifBlank { "The selected video edit could not be prepared." })
                Result.failure()
            } else if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                if (kind in UPLOAD_KINDS_WITH_STAGED_MEDIA) {
                    withContext(NonCancellable) { cleanupTerminalUpload(uploadId, authToken) }
                }
                WorkUploadScheduler.clearPostUploadActive(applicationContext, uploadId)
                notifyFailure(uploadId, "Unable to complete background upload. Please try again.")
                Result.failure()
            }
        }
    }

    private fun latestAuthToken(initialAuthToken: String?, expectedUserId: String? = null): String? {
        val candidates = listOfNotNull(
            SupabaseClient.currentUserToken?.takeIf { it.isNotBlank() },
            initialAuthToken?.takeIf { it.isNotBlank() }
        ).distinct()
        return if (expectedUserId.isNullOrBlank()) {
            candidates.firstOrNull()
        } else {
            candidates.firstOrNull { token ->
                SupabaseClient.extractJwtSub(token) == expectedUserId
            }
        }
    }

    private fun inferVideoExtAndMime(path: String): Pair<String, String> {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".webm") -> "webm" to "video/webm"
            lower.endsWith(".mov") -> "mov" to "video/quicktime"
            else -> "mp4" to "video/mp4"
        }
    }

    private fun inferAudioExtAndMime(path: String): Pair<String, String> {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".wav") -> "wav" to "audio/wav"
            lower.endsWith(".m4a") -> "m4a" to "audio/mp4"
            lower.endsWith(".aac") -> "aac" to "audio/aac"
            lower.endsWith(".ogg") -> "ogg" to "audio/ogg"
            lower.endsWith(".flac") -> "flac" to "audio/flac"
            lower.endsWith(".opus") -> "opus" to "audio/opus"
            else -> "mp3" to "audio/mpeg"
        }
    }

    private fun loadCachedUploadState(uploadId: String): Pair<MutableList<String>, String?> {
        val urls = mutableListOf<String>()
        var thumb: String? = null
        try {
            val prefs = applicationContext.getSharedPreferences(PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val raw = prefs.getString("r2_state_$uploadId", null) ?: return urls to null
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("mediaUrls")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i, "")
                    if (u.isNotBlank()) urls.add(u)
                }
            }
            thumb = obj.optString("thumbUrl", "").takeIf { it.isNotBlank() }
        } catch (_: Exception) {}
        return urls to thumb
    }

    private fun saveCachedUploadState(uploadId: String, mediaUrls: List<String>, thumbUrl: String?) {
        try {
            val prefs = applicationContext.getSharedPreferences(PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            val obj = JSONObject().apply {
                put("mediaUrls", JSONArray(mediaUrls))
                if (!thumbUrl.isNullOrBlank()) put("thumbUrl", thumbUrl)
            }
            prefs.edit().putString("r2_state_$uploadId", obj.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun clearCachedUploadState(uploadId: String) {
        try {
            val prefs = applicationContext.getSharedPreferences(PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE)
            prefs.edit().remove("r2_state_$uploadId").apply()
        } catch (_: Exception) {}
    }

    private suspend fun handleFeedPost(uploadId: String, authToken: String?): Result {
        val scheduledUserId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
        // Older queued work may lack KEY_USER_ID but still carries its original JWT.
        // Never fall back to whichever account happens to be active when the worker runs.
        val userId = scheduledUserId ?: SupabaseClient.extractJwtSub(authToken)
        if (userId.isNullOrBlank()) {
            Log.e(TAG, "Missing userId for feed post upload $uploadId")
            broadcastProgress(uploadId, "profile", "post", "", 0, "error", "Please sign in to upload posts.")
            return Result.failure()
        }
        val activeUserId = SupabaseClient.currentUserId
        if (!activeUserId.isNullOrBlank() && activeUserId != userId) {
            val message = "Your BanterLore account changed while this upload was pending. Sign in to the original account to retry."
            broadcastProgress(uploadId, "profile", "post", "", 0, "error", message)
            return Result.failure()
        }
        if (latestAuthToken(authToken, userId).isNullOrBlank()) {
            val message = "The original upload account is no longer authenticated. Sign in again to retry."
            broadcastProgress(uploadId, "profile", "post", "", 0, "error", message)
            return Result.failure()
        }

        val singleMediaPath = inputData.getString(KEY_MEDIA_PATH) ?: ""
        val rawPaths = inputData.getStringArray(KEY_MEDIA_PATHS)
        val requestedMediaPaths = if (rawPaths != null && rawPaths.isNotEmpty()) rawPaths.toList() else listOf(singleMediaPath)
        if (requestedMediaPaths.isEmpty() || requestedMediaPaths.any { path ->
                path.isBlank() || !File(path).let { file -> file.isFile && file.length() > 0L }
            }) {
            val message = "One or more staged media files are missing. Please retry the upload."
            broadcastProgress(uploadId, "profile", inputData.getString(KEY_MEDIA_TYPE) ?: "video", "", 0, "error", message)
            return Result.failure()
        }
        val mediaPaths = requestedMediaPaths.map { File(it).canonicalPath }
        val thumbPath = inputData.getString(KEY_THUMB_PATH) ?: ""
        val mediaType = inputData.getString(KEY_MEDIA_TYPE) ?: "video"
        val caption = inputData.getString(KEY_CAPTION)?.trim() ?: ""
        val tagsJsonStr = inputData.getString(KEY_TAGS_JSON) ?: "[]"
        val contentDeclarationJson = inputData.getString(KEY_CONTENT_DECLARATION_JSON) ?: ""
        val contentDeclaration = try { JSONObject(contentDeclarationJson) } catch (_: Exception) { JSONObject() }
        if (contentDeclaration.length() == 0) {
            val message = "Content ownership, AI-use and watermark declarations are required before publishing."
            broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", message)
            notifyFailure(uploadId, message)
            return Result.failure()
        }
        val soundId = inputData.getString(KEY_SOUND_ID)?.trim() ?: ""
        val musicClipStart = inputData.getDouble(KEY_CLIP_START_SECONDS, 0.0).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val musicClipEnd = inputData.getDouble(KEY_CLIP_END_SECONDS, 30.0).takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 30.0
        val safeUploadId = uploadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(120)
        val trimStartMs = inputData.getLong(KEY_TRIM_START_MS, 0L).coerceAtLeast(0L)
        val trimEndMs = inputData.getLong(KEY_TRIM_END_MS, 0L).coerceAtLeast(0L)
        val isVideo = mediaType.equals("video", ignoreCase = true)

        val (cachedUrls, cachedThumbUrl) = loadCachedUploadState(uploadId)
        val uploadedUrls = cachedUrls.toMutableList()
        var publicThumbUrl: String? = cachedThumbUrl

        val expectedMediaCount = if (isVideo) 1 else mediaPaths.size.coerceAtLeast(1)
        val alreadyUploadedAllMedia = uploadedUrls.size >= expectedMediaCount

        if (!alreadyUploadedAllMedia) {
            if (mediaPaths.isEmpty()) {
                Log.e(TAG, "Staged media file missing: $singleMediaPath")
                broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", "Selected media file is missing.")
                clearCachedUploadState(uploadId)
                return Result.failure()
            }

            broadcastProgress(uploadId, "profile", mediaType, caption, 5, "uploading")

            if (isVideo) {
                val rawMediaFile = File(mediaPaths.first())
                val compressed = VideoCompressor.compressForUpload(
                    context = applicationContext,
                    inputFile = rawMediaFile,
                    uploadId = uploadId,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    onProgress = { pct ->
                        val scaled = 5 + ((pct * 27) / 100)
                        broadcastProgress(uploadId, "profile", mediaType, caption, scaled.coerceIn(5, 32), "uploading", stage = "optimizing")
                    }
                )
                if (compressed.file.length() > 150L * 1024L * 1024L) {
                    if (compressed.isTempFile) try { compressed.file.delete() } catch (_: Exception) {}
                    val message = "The processed video is larger than the 150 MB upload limit. Please choose a shorter or smaller video."
                    broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", message)
                    notifyFailure(uploadId, message)
                    clearCachedUploadState(uploadId)
                    return Result.failure()
                }
                val vidExt = compressed.extension
                val vidMime = compressed.mimeType
                val fastStartFile = File(applicationContext.cacheDir, "faststart_${safeUploadId}.mp4")
                val mediaFile = if (vidExt == "mp4" && Mp4FastStart.optimize(compressed.file, fastStartFile) && fastStartFile.exists() && fastStartFile.length() > 0L) {
                    fastStartFile
                } else {
                    compressed.file
                }
                val remotePath = "user-posts/$userId/$safeUploadId.$vidExt"
                val upRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                    context = applicationContext,
                    bucket = "media-uploads",
                    path = remotePath,
                    file = mediaFile,
                    mimeType = vidMime,
                    uploadSessionKey = "$uploadId-video",
                    authTokenOverride = authToken,
                    onProgress = { pct ->
                        val scaled = 32 + ((pct * 54) / 100)
                        broadcastProgress(uploadId, "profile", mediaType, caption, scaled.coerceIn(32, 86), "uploading", stage = "uploading")
                    }
                )
                if (!upRes.publicUrl.isNullOrBlank()) {
                    // Cache locally BEFORE deleting temp compressed/faststart files so WebView serves it at 0ms!
                    MainActivity.cacheUploadedMediaFile(applicationContext, upRes.publicUrl, mediaFile)
                }
                if (fastStartFile.exists()) {
                    fastStartFile.delete()
                }
                if (compressed.isTempFile && compressed.file.exists()) {
                    compressed.file.delete()
                }
                if (upRes.publicUrl.isNullOrBlank()) {
                    return if (!upRes.isPermanentError && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        broadcastProgress(uploadId, "profile", mediaType, caption, 85, "uploading", upRes.errorMessage)
                        Result.retry()
                    } else {
                        val msg = upRes.errorMessage ?: "Could not upload media file to storage."
                        broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", msg)
                        notifyFailure(uploadId, msg)
                        clearCachedUploadState(uploadId)
                        Result.failure()
                    }
                }
                uploadedUrls.add(upRes.publicUrl)
                saveCachedUploadState(uploadId, uploadedUrls, publicThumbUrl)
            } else {
                val totalFiles = mediaPaths.size.coerceAtLeast(1)
                val resultUrls = arrayOfNulls<String>(totalFiles)
                for (i in 0 until minOf(uploadedUrls.size, totalFiles)) {
                    resultUrls[i] = uploadedUrls[i]
                }
                val photoProgress = IntArray(totalFiles) { idx -> if (resultUrls[idx] != null) 100 else 0 }
                val progressLock = Any()
                val semaphore = Semaphore(4)

                fun reportMultiPhotoProgress() {
                    val avg = synchronized(progressLock) { photoProgress.sum() / totalFiles }
                    val scaled = (5 + ((avg * 81) / 100)).coerceIn(5, 86)
                    broadcastProgress(uploadId, "profile", mediaType, caption, scaled, "uploading")
                }

                val firstError: SupabaseClient.UploadResult? = coroutineScope {
                    val outcomes = mediaPaths.mapIndexed { idx, path ->
                        async(Dispatchers.IO) {
                            if (resultUrls[idx] != null) return@async null
                            semaphore.withPermit {
                                val mediaFile = File(path)
                                var fileToUpload = mediaFile
                                var compressedTempFile: File? = null
                                if (!mediaFile.name.endsWith(".webp", ignoreCase = true) && !mediaFile.name.endsWith(".gif", ignoreCase = true)) {
                                    compressedTempFile = MediaPreparationHelper.prepareImageFileForUpload(applicationContext, mediaFile, 1280)
                                    if (compressedTempFile != null) {
                                        fileToUpload = compressedTempFile
                                    }
                                }
                                if (fileToUpload.length() > 25L * 1024L * 1024L) {
                                    compressedTempFile?.delete()
                                    return@withPermit SupabaseClient.UploadResult(
                                        null, 413, true,
                                        "Each photo must be 25 MB or smaller after image preparation."
                                    )
                                }
                                val isGif = fileToUpload.name.endsWith(".gif", ignoreCase = true)
                                val ext = if (isGif) "gif" else "webp"
                                val mime = if (isGif) "image/gif" else "image/webp"
                                val remotePath = "user-posts/$userId/${safeUploadId}_$idx.$ext"
                                val upRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                                    context = applicationContext,
                                    bucket = "media-uploads",
                                    path = remotePath,
                                    file = fileToUpload,
                                    mimeType = mime,
                                    uploadSessionKey = "$uploadId-photo-$idx",
                                    authTokenOverride = authToken,
                                    onProgress = { pct ->
                                        synchronized(progressLock) { photoProgress[idx] = pct.coerceIn(0, 100) }
                                        reportMultiPhotoProgress()
                                    }
                                )
                                if (!upRes.publicUrl.isNullOrBlank()) {
                                    MainActivity.cacheUploadedMediaFile(applicationContext, upRes.publicUrl, fileToUpload)
                                    synchronized(progressLock) {
                                        resultUrls[idx] = upRes.publicUrl
                                        photoProgress[idx] = 100
                                    }
                                    reportMultiPhotoProgress()
                                }
                                compressedTempFile?.delete()
                                if (upRes.publicUrl.isNullOrBlank()) upRes else null
                            }
                        }
                    }.awaitAll()
                    outcomes.firstOrNull { it != null }
                }

                // Preserve contiguous uploaded prefix so retries skip already-uploaded photos cleanly
                uploadedUrls.clear()
                for (u in resultUrls) {
                    if (!u.isNullOrBlank()) uploadedUrls.add(u) else break
                }
                if (firstError != null || resultUrls.any { it.isNullOrBlank() }) {
                    saveCachedUploadState(uploadId, uploadedUrls, publicThumbUrl)
                    val isPerm = firstError?.isPermanentError == true
                    return if (!isPerm && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        val msg = firstError?.errorMessage ?: "Could not upload media file to storage."
                        broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", msg)
                        notifyFailure(uploadId, msg)
                        clearCachedUploadState(uploadId)
                        Result.failure()
                    }
                }
                uploadedUrls.clear()
                resultUrls.filterNotNull().forEach { uploadedUrls.add(it) }
                saveCachedUploadState(uploadId, uploadedUrls, publicThumbUrl)
            }
        }

        val publicMediaUrl = uploadedUrls.firstOrNull()
        if (publicMediaUrl.isNullOrBlank()) {
            clearCachedUploadState(uploadId)
            return Result.failure()
        }

        broadcastProgress(uploadId, "profile", mediaType, caption, 88, "processing")
        if (!isVideo && publicThumbUrl.isNullOrBlank()) {
            publicThumbUrl = publicMediaUrl
        } else if (isVideo && publicThumbUrl.isNullOrBlank()) {
            var generatedThumbTemp: File? = null
            val resolvedThumbFile = when {
                thumbPath.isNotBlank() && File(thumbPath).let { it.exists() && it.length() > 0L } -> File(thumbPath)
                mediaPaths.isNotEmpty() -> {
                    generatedThumbTemp = MediaPreparationHelper.extractVideoPosterWebp(
                        applicationContext,
                        File(mediaPaths.first())
                    )
                    generatedThumbTemp
                }
                else -> null
            }
            if (resolvedThumbFile != null && resolvedThumbFile.exists() && resolvedThumbFile.length() > 0L) {
                var preparedCustomThumb: File? = null
                val uploadThumbFile = if (!resolvedThumbFile.name.endsWith(".webp", ignoreCase = true)) {
                    preparedCustomThumb = MediaPreparationHelper.prepareImageFileForUpload(applicationContext, resolvedThumbFile, 1280)
                    preparedCustomThumb ?: resolvedThumbFile
                } else resolvedThumbFile
                val thumbExt = when {
                    uploadThumbFile.name.endsWith(".webp", ignoreCase = true) -> "webp"
                    uploadThumbFile.name.endsWith(".png", ignoreCase = true) -> "png"
                    else -> "jpg"
                }
                val thumbMime = when (thumbExt) {
                    "webp" -> "image/webp"
                    "png" -> "image/png"
                    else -> "image/jpeg"
                }
                val thumbRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                    context = applicationContext,
                    bucket = "media-uploads",
                    path = "user-posts/thumbnails/$userId/$safeUploadId.$thumbExt",
                    file = uploadThumbFile,
                    mimeType = thumbMime,
                    uploadSessionKey = "$uploadId-thumbnail",
                    authTokenOverride = authToken
                )
                if (!thumbRes.publicUrl.isNullOrBlank()) {
                    publicThumbUrl = thumbRes.publicUrl
                    MainActivity.cacheUploadedMediaFile(applicationContext, thumbRes.publicUrl, uploadThumbFile)
                    saveCachedUploadState(uploadId, uploadedUrls, publicThumbUrl)
                }
                try { preparedCustomThumb?.delete() } catch (_: Exception) {}
            }
            try { generatedThumbTemp?.delete() } catch (_: Exception) {}
        }

        broadcastProgress(uploadId, "profile", mediaType, caption, 94, "processing")
        val accountAtSubmit = SupabaseClient.currentUserId
        if (!accountAtSubmit.isNullOrBlank() && accountAtSubmit != userId) {
            val message = "Your BanterLore account changed during this upload. Sign in to the original account to retry."
            broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", message)
            notifyFailure(uploadId, message)
            return Result.failure()
        }
        val latestToken = latestAuthToken(authToken, userId)
        if (latestToken.isNullOrBlank()) {
            val message = "Your account changed before this post could be submitted. Sign in to the original account to retry."
            broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", message)
            notifyFailure(uploadId, message)
            return Result.failure()
        }
        val tagPayload = try {
            if (tagsJsonStr.trim().startsWith("{")) JSONObject(tagsJsonStr) else JSONObject()
        } catch (_: Exception) { JSONObject() }
        val specTagsArray = parseTagsArray(tagPayload.optJSONArray("specializationTags")?.toString() ?: tagsJsonStr)
        val hashtagsArray = parseTagsArray(tagPayload.optJSONArray("tags")?.toString() ?: "[]")
        val submitPayload = JSONObject().apply {
            put("uploadId", uploadId)
            put("postType", if (isVideo) "video" else "photo")
            put("mediaUrls", JSONArray(uploadedUrls))
            put("thumbnailUrl", publicThumbUrl ?: JSONObject.NULL)
            // The editor renders the selected catalogue clip into the MP4 itself.
            // Keep soundId for attribution/usage accounting, but don't ask feed playback
            // to mix the same track a second time through user_posts.audio_url.
            put("musicEmbedded", isVideo && soundId.isNotEmpty())
            put("caption", caption)
            put("tags", hashtagsArray)
            put("specializationTags", specTagsArray)
            put("contentDeclaration", contentDeclaration)
            if (soundId.isNotEmpty()) {
                put("soundId", soundId)
                put("clipStart", musicClipStart)
                put("clipEnd", musicClipEnd)
            }
        }
        val insertRes = SupabaseClient.submitCreatorPost(
            applicationContext,
            submitPayload,
            latestToken
        )
        val inserted = insertRes.data
        if (inserted == null) {
            return if (!insertRes.isPermanentError && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                val serverMessage = try {
                    JSONObject(insertRes.errorBody).optString("error", "").trim().take(240)
                } catch (_: Exception) { "" }
                val msg = when {
                    insertRes.code == 401 || insertRes.code == 403 ->
                        "Session expired. Please sign in and retry."
                    serverMessage.isNotBlank() -> serverMessage
                    else -> "Media uploaded, but publishing the post failed."
                }
                broadcastProgress(uploadId, "profile", mediaType, caption, 0, "error", msg)
                notifyFailure(uploadId, msg)
                clearCachedUploadState(uploadId)
                Result.failure()
            }
        }

        // Clean up staged files and multipart checkpoints only after the post is safely submitted.
        SupabaseClient.clearResumableUploadState(applicationContext, uploadId)
        clearCachedUploadState(uploadId)
        mediaPaths.forEach { cleanupStagedFile(it) }
        if (thumbPath.isNotBlank()) cleanupStagedFile(thumbPath)

        val postId = inserted.optString("id", "")
        broadcastProgress(uploadId, "profile", mediaType, caption, 100, "completed")
        // Cancel only this upload's notification; other native uploads may still be active.
        NotificationHelper.cancelUploadNotification(applicationContext, uploadId)
        recordCompletedUpload(uploadId, inserted.toString())

        val route = if (postId.isNotEmpty()) "/post/$postId" else "/user/$userId"
        NotificationHelper.showNotification(
            applicationContext,
            "Post submitted for review",
            "Your upload is complete and is waiting for Banterlore moderation before it appears publicly.",
            Math.abs(uploadId.hashCode()),
            route,
            "center",
            publicThumbUrl
        )
        return Result.success()
    }

    private suspend fun handleSong(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) {
            notifyFailure(uploadId, "Please sign in to upload this song under the account that started it.")
            return Result.failure()
        }
        val activeUserId = SupabaseClient.currentUserId
        if (!activeUserId.isNullOrBlank() && activeUserId != userId) {
            notifyFailure(uploadId, "Your BanterLore account changed while this upload was pending. Sign in to the original account to retry.")
            return Result.failure()
        }
        val uploadToken = latestAuthToken(authToken, userId)
        if (uploadToken.isNullOrBlank()) {
            notifyFailure(uploadId, "The original upload account is no longer authenticated. Sign in again to retry.")
            return Result.failure()
        }
        val audioPath = inputData.getString(KEY_AUDIO_PATH) ?: ""
        val coverPath = inputData.getString(KEY_COVER_PATH) ?: ""
        val title = inputData.getString(KEY_TITLE) ?: "Untitled Track"
        val artist = inputData.getString(KEY_ARTIST) ?: ""
        val genre = inputData.getString(KEY_GENRE) ?: ""

        val audioFile = File(audioPath)
        if (!audioFile.isFile || audioFile.length() <= 0L) {
            notifyFailure(uploadId, "The selected audio file is missing. Please select it again.")
            return Result.failure()
        }
        if (audioFile.length() > MAX_AUDIO_UPLOAD_BYTES) {
            notifyFailure(uploadId, "Audio files must be 250 MB or smaller.")
            return Result.failure()
        }

        val (cachedUrls, cachedCover) = loadCachedUploadState(uploadId)
        var audioUrl = cachedUrls.firstOrNull()?.takeIf { it.startsWith("private://") }
        var coverUrl = cachedCover
        val ts = System.currentTimeMillis()

        if (audioUrl.isNullOrBlank()) {
            NotificationHelper.showUploadProgressNotification(
                applicationContext,
                uploadId,
                "Uploading song...",
                "$title • 10% uploaded",
                10,
                "/artist-profile"
            )
            val (audExt, audMime) = inferAudioExtAndMime(audioFile.name)
            val res = SupabaseClient.uploadFileToBucketResumableDetailed(
                context = applicationContext,
                bucket = "media-uploads",
                path = "songs/masters/$userId/$uploadId.$audExt",
                file = audioFile,
                mimeType = audMime,
                uploadSessionKey = "$uploadId-song-audio",
                authTokenOverride = uploadToken,
                onProgress = { pct ->
                    val scaled = 10 + (pct * 0.65).toInt()
                    broadcastProgress(uploadId, "artist", "song", title, scaled.coerceIn(10, 75), "uploading")
                }
            )
            if (res.publicUrl.isNullOrBlank()) {
                return if (!res.isPermanentError && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else {
                    notifyFailure(uploadId, res.errorMessage ?: "Audio upload failed.")
                    clearCachedUploadState(uploadId)
                    Result.failure()
                }
            }
            audioUrl = res.publicUrl
            MainActivity.cacheUploadedMediaFile(applicationContext, audioUrl, audioFile)
            saveCachedUploadState(uploadId, listOf(audioUrl), coverUrl)
        }

        if (coverUrl.isNullOrBlank() && coverPath.isNotBlank()) {
            val coverFile = File(coverPath)
            if (coverFile.exists() && coverFile.length() > 0L) {
                val preparedCover = if (!coverFile.name.endsWith(".webp", ignoreCase = true) && !coverFile.name.endsWith(".gif", ignoreCase = true)) {
                    MediaPreparationHelper.prepareImageFileForUpload(applicationContext, coverFile, 1280)
                } else null
                val fileToUpload = preparedCover ?: coverFile
                val covRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                    context = applicationContext,
                    bucket = "media-uploads",
                    path = "songs/covers/$userId/$uploadId.webp",
                    file = fileToUpload,
                    mimeType = "image/webp",
                    uploadSessionKey = "$uploadId-song-cover",
                    authTokenOverride = uploadToken
                )
                if (!covRes.publicUrl.isNullOrBlank()) {
                    coverUrl = covRes.publicUrl
                    MainActivity.cacheUploadedMediaFile(applicationContext, coverUrl, fileToUpload)
                    saveCachedUploadState(uploadId, listOf(audioUrl), coverUrl)
                }
                try { preparedCover?.delete() } catch (_: Exception) {}
            }
        }

        val songToken = uploadToken
        val resolvedProfileId = SupabaseClient.resolveProfileId(userId, songToken, applicationContext) ?: userId
        val row = JSONObject().apply {
            put("user_id", userId)
            put("title", title)
            put("artist_name", artist)
            put("audio_url", audioUrl)
            put("full_audio_url", audioUrl ?: JSONObject.NULL)
            put("storage_path", audioUrl?.removePrefix("private://") ?: JSONObject.NULL)
            put("preview_url", JSONObject.NULL)
            put("image_url", coverUrl ?: JSONObject.NULL)
            put("genre", genre)
            put("clip_start", 0)
            put("clip_end", 30)
            put("is_active", false)
            put("moderation_status", "pending")
        }
        var insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, songToken)
        if (insertRes.data == null && (insertRes.errorBody.contains("PGRST204") || insertRes.errorBody.contains("clip_start") || insertRes.errorBody.contains("clip_end"))) {
            row.remove("clip_start")
            row.remove("clip_end")
            insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, uploadToken)
        }
        if (insertRes.data == null && insertRes.errorBody.contains("23503") && resolvedProfileId != userId) {
            row.put("user_id", resolvedProfileId)
            insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, uploadToken)
        }
        if (insertRes.data == null) {
            return if (!insertRes.isPermanentError && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else {
                notifyFailure(uploadId, "Track uploaded, but saving details failed.")
                clearCachedUploadState(uploadId)
                Result.failure()
            }
        }

        SupabaseClient.clearResumableUploadState(applicationContext, uploadId)
        clearCachedUploadState(uploadId)
        cleanupStagedFile(audioPath)
        cleanupStagedFile(coverPath)
        NotificationHelper.cancelUploadNotification(applicationContext, uploadId)
        NotificationHelper.showNotification(
            applicationContext,
            "Track submitted for review",
            "$title was uploaded successfully and is waiting for Banterlore moderation.",
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            coverUrl
        )
        return Result.success()
    }

    private suspend fun handleVideoSong(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) {
            notifyFailure(uploadId, "Please sign in to upload this music video under the account that started it.")
            return Result.failure()
        }
        val activeUserId = SupabaseClient.currentUserId
        if (!activeUserId.isNullOrBlank() && activeUserId != userId) {
            notifyFailure(uploadId, "Your BanterLore account changed while this upload was pending. Sign in to the original account to retry.")
            return Result.failure()
        }
        val uploadToken = latestAuthToken(authToken, userId)
        if (uploadToken.isNullOrBlank()) {
            notifyFailure(uploadId, "The original upload account is no longer authenticated. Sign in again to retry.")
            return Result.failure()
        }
        val audioPath = inputData.getString(KEY_AUDIO_PATH) ?: ""
        val videoPath = inputData.getString(KEY_VIDEO_PATH) ?: ""
        val coverPath = inputData.getString(KEY_COVER_PATH) ?: ""
        val title = inputData.getString(KEY_TITLE) ?: "Untitled Video Track"
        val artist = inputData.getString(KEY_ARTIST) ?: ""
        val genre = inputData.getString(KEY_GENRE) ?: ""
        val ts = System.currentTimeMillis()

        val (cachedUrls, cachedCover) = loadCachedUploadState(uploadId)
        var videoUrl = cachedUrls.getOrNull(0)?.takeIf { it.startsWith("private://") }
        var audioUrl = cachedUrls.getOrNull(1)?.takeIf { it.startsWith("private://") }
        var coverUrl = cachedCover

        val rawVideoFile = File(videoPath)
        val audioFile = File(audioPath)
        if (!rawVideoFile.isFile || rawVideoFile.length() <= 0L || !audioFile.isFile || audioFile.length() <= 0L) {
            notifyFailure(uploadId, "Both the music video and its audio track are required.")
            return Result.failure()
        }
        if (audioFile.length() > MAX_AUDIO_UPLOAD_BYTES) {
            notifyFailure(uploadId, "Audio files must be 250 MB or smaller.")
            return Result.failure()
        }
        if (videoUrl == null && rawVideoFile.exists() && rawVideoFile.length() > 0L) {
            broadcastProgress(uploadId, "artist", "video", title, 5, "uploading", stage = "optimizing")
            val compressed = VideoCompressor.compressForUpload(
                context = applicationContext,
                inputFile = rawVideoFile,
                uploadId = uploadId,
                onProgress = { pct ->
                    val scaled = 5 + (pct * 0.25).toInt()
                    broadcastProgress(uploadId, "artist", "video", title, scaled.coerceIn(5, 30), "uploading", stage = "optimizing")
                }
            )
            if (compressed.file.length() > MAX_VIDEO_UPLOAD_BYTES) {
                if (compressed.isTempFile) compressed.file.delete()
                notifyFailure(uploadId, "The prepared music video is larger than the 1 GB upload limit.")
                return Result.failure()
            }
            val vidExt = compressed.extension
            val vidMime = compressed.mimeType
            val fastVideoFile = File(applicationContext.cacheDir, "vsong_fast_${uploadId}_${ts}.mp4")
            val fileToUpload = if (vidExt == "mp4" && Mp4FastStart.optimize(compressed.file, fastVideoFile) && fastVideoFile.exists() && fastVideoFile.length() > 0L) {
                fastVideoFile
            } else {
                compressed.file
            }
            val vidRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                context = applicationContext,
                bucket = "media-uploads",
                path = "songs/videos/$userId/$uploadId.$vidExt",
                file = fileToUpload,
                mimeType = vidMime,
                uploadSessionKey = "$uploadId-video-song",
                authTokenOverride = uploadToken,
                onProgress = { pct ->
                    val scaled = 30 + (pct * 0.55).toInt()
                    broadcastProgress(uploadId, "artist", "video", title, scaled.coerceIn(30, 85), "uploading")
                }
            )
            if (!vidRes.publicUrl.isNullOrBlank()) {
                MainActivity.cacheUploadedMediaFile(applicationContext, vidRes.publicUrl, fileToUpload)
            }
            if (fastVideoFile.exists()) fastVideoFile.delete()
            if (compressed.isTempFile && compressed.file.exists()) compressed.file.delete()
            if (vidRes.publicUrl.isNullOrBlank() && vidRes.isPermanentError) {
                notifyFailure(uploadId, vidRes.errorMessage ?: "Video upload failed.")
                clearCachedUploadState(uploadId)
                return Result.failure()
            }
            videoUrl = vidRes.publicUrl
        }
        if (audioUrl == null && audioFile.exists() && audioFile.length() > 0L) {
            val (audExt, audMime) = inferAudioExtAndMime(audioFile.name)
            val audRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                context = applicationContext,
                bucket = "media-uploads",
                path = "songs/masters/$userId/${uploadId}_audio.$audExt",
                file = audioFile,
                mimeType = audMime,
                uploadSessionKey = "$uploadId-video-song-audio",
                authTokenOverride = uploadToken
            )
            if (audRes.publicUrl.isNullOrBlank() && audRes.isPermanentError && videoUrl == null) {
                notifyFailure(uploadId, audRes.errorMessage ?: "Audio upload failed.")
                clearCachedUploadState(uploadId)
                return Result.failure()
            }
            audioUrl = audRes.publicUrl
            if (!audioUrl.isNullOrBlank()) {
                MainActivity.cacheUploadedMediaFile(applicationContext, audioUrl, audioFile)
            }
        }
        if (videoUrl == null && audioUrl == null) {
            return if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else {
                clearCachedUploadState(uploadId)
                Result.failure()
            }
        }
        saveCachedUploadState(uploadId, listOf(videoUrl ?: "", audioUrl ?: ""), coverUrl)

        if (coverUrl.isNullOrBlank() && coverPath.isNotBlank()) {
            val coverFile = File(coverPath)
            if (coverFile.exists() && coverFile.length() > 0L) {
                val preparedCover = if (!coverFile.name.endsWith(".webp", ignoreCase = true) && !coverFile.name.endsWith(".gif", ignoreCase = true)) {
                    MediaPreparationHelper.prepareImageFileForUpload(applicationContext, coverFile, 1280)
                } else null
                val fileToUpload = preparedCover ?: coverFile
                val covRes = SupabaseClient.uploadFileToBucketResumableDetailed(
                    context = applicationContext,
                    bucket = "media-uploads",
                    path = "songs/covers/$userId/${uploadId}_cover.webp",
                    file = fileToUpload,
                    mimeType = "image/webp",
                    uploadSessionKey = "$uploadId-video-song-cover",
                    authTokenOverride = uploadToken
                )
                if (!covRes.publicUrl.isNullOrBlank()) {
                    coverUrl = covRes.publicUrl
                    MainActivity.cacheUploadedMediaFile(applicationContext, coverUrl, fileToUpload)
                    saveCachedUploadState(uploadId, listOf(videoUrl ?: "", audioUrl ?: ""), coverUrl)
                }
                try { preparedCover?.delete() } catch (_: Exception) {}
            }
        }

        val vsongToken = uploadToken
        val resolvedProfileId = SupabaseClient.resolveProfileId(userId, vsongToken, applicationContext) ?: userId
        val row = JSONObject().apply {
            put("user_id", userId)
            put("title", title)
            put("artist_name", artist)
            put("audio_url", audioUrl ?: videoUrl)
            put("full_audio_url", audioUrl ?: JSONObject.NULL)
            put("storage_path", audioUrl?.removePrefix("private://") ?: JSONObject.NULL)
            put("preview_url", JSONObject.NULL)
            put("video_url", videoUrl ?: JSONObject.NULL)
            put("image_url", coverUrl ?: JSONObject.NULL)
            put("genre", genre)
            put("clip_start", 0)
            put("clip_end", 30)
            put("is_active", false)
            put("moderation_status", "pending")
        }
        var insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, vsongToken)
        if (insertRes.data == null && (insertRes.errorBody.contains("PGRST204") || insertRes.errorBody.contains("clip_start") || insertRes.errorBody.contains("clip_end"))) {
            row.remove("clip_start")
            row.remove("clip_end")
            insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, uploadToken)
        }
        if (insertRes.data == null && insertRes.errorBody.contains("23503") && resolvedProfileId != userId) {
            row.put("user_id", resolvedProfileId)
            insertRes = SupabaseClient.insertRowDetailed(applicationContext, "posted_songs", row, uploadToken)
        }
        if (insertRes.data == null) {
            return if (!insertRes.isPermanentError && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else {
                notifyFailure(uploadId, "Media uploaded, but publishing the release failed.")
                clearCachedUploadState(uploadId)
                Result.failure()
            }
        }

        SupabaseClient.clearResumableUploadState(applicationContext, uploadId)
        clearCachedUploadState(uploadId)
        cleanupStagedFile(audioPath)
        cleanupStagedFile(videoPath)
        cleanupStagedFile(coverPath)
        NotificationHelper.cancelUploadNotification(applicationContext, uploadId)
        NotificationHelper.showNotification(
            applicationContext,
            "Music video submitted for review",
            "$title was uploaded successfully and is waiting for Banterlore moderation.",
            Math.abs(uploadId.hashCode()),
            "/",
            "center",
            coverUrl
        )
        return Result.success()
    }

    private suspend fun handleProduct(uploadId: String, authToken: String?): Result {
        val userId = inputData.getString(KEY_USER_ID)?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) {
            notifyFailure(uploadId, "Please sign in to upload this product media under the account that started it.")
            return Result.failure()
        }
        val activeUserId = SupabaseClient.currentUserId
        if (!activeUserId.isNullOrBlank() && activeUserId != userId) {
            notifyFailure(uploadId, "Your BanterLore account changed while this upload was pending. Sign in to the original account to retry.")
            return Result.failure()
        }
        val uploadToken = latestAuthToken(authToken, userId)
        if (uploadToken.isNullOrBlank()) {
            notifyFailure(uploadId, "The original upload account is no longer authenticated. Sign in again to retry.")
            return Result.failure()
        }
        val title = inputData.getString(KEY_TITLE) ?: "Product"
        val mediaPaths = inputData.getStringArray(KEY_MEDIA_PATHS) ?: emptyArray()
        if (mediaPaths.isEmpty() || mediaPaths.size > 20 || mediaPaths.any { path ->
                path.isBlank() || !File(path).let { file -> file.isFile && file.length() > 0L }
            }) {
            notifyFailure(uploadId, "One or more product media files are missing. Please select the media again.")
            return Result.failure()
        }
        val validEntries = mediaPaths.map { path -> path to File(path) }
        val (cachedUrls, _) = loadCachedUploadState(uploadId)
        val uploadedUrls = cachedUrls.toMutableList()
        val ts = System.currentTimeMillis()

        if (validEntries.isNotEmpty() && uploadedUrls.size < validEntries.size) {
            val totalFiles = validEntries.size
            val resultUrls = arrayOfNulls<String>(totalFiles)
            for (i in 0 until minOf(uploadedUrls.size, totalFiles)) {
                resultUrls[i] = uploadedUrls[i]
            }
            val itemProgress = IntArray(totalFiles) { idx -> if (resultUrls[idx] != null) 100 else 0 }
            val progressLock = Any()
            val uploadSemaphore = Semaphore(4)
            val videoCompressSemaphore = Semaphore(1)

            fun reportProductProgress(stage: String? = null) {
                val avg = synchronized(progressLock) { itemProgress.sum() / totalFiles }
                val scaled = (5 + ((avg * 90) / 100)).coerceIn(5, 95)
                broadcastProgress(uploadId, "shop", "product", title, scaled, "uploading", stage = stage)
            }

            reportProductProgress()

            val firstError: SupabaseClient.UploadResult? = coroutineScope {
                val outcomes = validEntries.mapIndexed { idx, (path, f) ->
                    async(Dispatchers.IO) {
                        if (resultUrls[idx] != null) return@async null
                        uploadSemaphore.withPermit {
                            val isVid = listOf(".mp4", ".webm", ".mov", ".m4v", ".3gp", ".mkv")
                                .any { path.endsWith(it, ignoreCase = true) }
                            var fileToUpload = f
                            var preparedTempFile: File? = null
                            var fastStartTempFile: File? = null
                            val (ext, mime) = if (isVid) {
                                val compressed = videoCompressSemaphore.withPermit {
                                    reportProductProgress(stage = "optimizing")
                                    VideoCompressor.compressForUpload(
                                        context = applicationContext,
                                        inputFile = f,
                                        uploadId = "${uploadId}_$idx",
                                        onProgress = { pct ->
                                            synchronized(progressLock) {
                                                itemProgress[idx] = (pct * 0.35).toInt().coerceIn(0, 35)
                                            }
                                            reportProductProgress(stage = "optimizing")
                                        }
                                    )
                                }
                                if (compressed.isTempFile) {
                                    preparedTempFile = compressed.file
                                }
                                fileToUpload = compressed.file
                                if (compressed.extension == "mp4") {
                                    val fastTmp = File(applicationContext.cacheDir, "prod_fast_${uploadId}_${ts}_$idx.mp4")
                                    if (Mp4FastStart.optimize(compressed.file, fastTmp) && fastTmp.exists() && fastTmp.length() > 0L) {
                                        fastStartTempFile = fastTmp
                                        fileToUpload = fastTmp
                                    } else if (fastTmp.exists()) {
                                        fastTmp.delete()
                                    }
                                }
                                compressed.extension to compressed.mimeType
                            } else if (f.name.endsWith(".gif", ignoreCase = true)) {
                                "gif" to "image/gif"
                            } else {
                                if (!f.name.endsWith(".webp", ignoreCase = true)) {
                                    preparedTempFile = MediaPreparationHelper.prepareImageFileForUpload(applicationContext, f, 1280)
                                    if (preparedTempFile != null) {
                                        fileToUpload = preparedTempFile
                                    }
                                }
                                "webp" to "image/webp"
                            }
                            val maxProductMediaBytes = if (isVid) MAX_VIDEO_UPLOAD_BYTES else MAX_IMAGE_UPLOAD_BYTES
                            if (fileToUpload.length() > maxProductMediaBytes) {
                                fastStartTempFile?.delete()
                                preparedTempFile?.delete()
                                return@withPermit SupabaseClient.UploadResult(
                                    null, 413, true,
                                    if (isVid) "Product videos must be 150 MB or smaller after preparation."
                                    else "Product photos must be 25 MB or smaller after preparation."
                                )
                            }
                            val res = SupabaseClient.uploadFileToBucketResumableDetailed(
                                context = applicationContext,
                                bucket = "media-uploads",
                                path = "shop/$userId/${uploadId}_$idx.$ext",
                                file = fileToUpload,
                                mimeType = mime,
                                uploadSessionKey = "$uploadId-shop-$idx",
                                authTokenOverride = uploadToken,
                                onProgress = { pct ->
                                    val mapped = if (isVid) {
                                        35 + (pct * 0.65).toInt()
                                    } else {
                                        pct
                                    }
                                    synchronized(progressLock) { itemProgress[idx] = mapped.coerceIn(0, 100) }
                                    reportProductProgress(stage = "uploading")
                                }
                            )
                            if (!res.publicUrl.isNullOrBlank()) {
                                MainActivity.cacheUploadedMediaFile(applicationContext, res.publicUrl, fileToUpload)
                                synchronized(progressLock) {
                                    resultUrls[idx] = res.publicUrl
                                    itemProgress[idx] = 100
                                }
                                reportProductProgress(stage = "uploading")
                            }
                            fastStartTempFile?.delete()
                            preparedTempFile?.delete()
                            if (res.publicUrl.isNullOrBlank()) res else null
                        }
                    }
                }.awaitAll()
                outcomes.firstOrNull { it != null }
            }

            uploadedUrls.clear()
            for (u in resultUrls) {
                if (!u.isNullOrBlank()) uploadedUrls.add(u) else break
            }
            if (firstError != null || resultUrls.any { it.isNullOrBlank() }) {
                saveCachedUploadState(uploadId, uploadedUrls, null)
                val isPerm = firstError?.isPermanentError == true
                return if (!isPerm && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    val msg = firstError?.errorMessage ?: "Product media upload failed."
                    broadcastProgress(uploadId, "shop", "product", title, 0, "error", msg)
                    notifyFailure(uploadId, msg)
                    clearCachedUploadState(uploadId)
                    Result.failure()
                }
            }
            uploadedUrls.clear()
            resultUrls.filterNotNull().forEach { uploadedUrls.add(it) }
            saveCachedUploadState(uploadId, uploadedUrls, null)
        }

        if (uploadedUrls.isEmpty() && mediaPaths.isNotEmpty()) {
            clearCachedUploadState(uploadId)
            return Result.failure()
        }

        broadcastProgress(uploadId, "shop", "product", title, 100, "completed")
        SupabaseClient.clearResumableUploadState(applicationContext, uploadId)
        clearCachedUploadState(uploadId)
        mediaPaths.forEach { cleanupStagedFile(it) }
        NotificationHelper.cancelUploadNotification(applicationContext, uploadId)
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

    private suspend fun cleanupTerminalUpload(uploadId: String, authToken: String?) {
        try {
            SupabaseClient.abortResumableUploadSessions(applicationContext, uploadId, authToken)
        } catch (e: Exception) {
            Log.w(TAG, "Terminal upload multipart cleanup deferred: ${e.message}")
        }
        val stagedPaths = linkedSetOf<String>()
        inputData.getStringArray(KEY_MEDIA_PATHS)?.filter { it.isNotBlank() }?.let { stagedPaths.addAll(it) }
        listOf(KEY_MEDIA_PATH, KEY_THUMB_PATH, KEY_AUDIO_PATH, KEY_VIDEO_PATH, KEY_COVER_PATH)
            .mapNotNull { inputData.getString(it)?.takeIf(String::isNotBlank) }
            .forEach { stagedPaths.add(it) }
        stagedPaths.forEach { cleanupStagedFile(it) }
        clearCachedUploadState(uploadId)
    }

    private fun cleanupStagedFile(path: String) {
        try {
            val stagedRoot = File(applicationContext.filesDir, "pending_uploads").canonicalFile
            val candidate = File(path).canonicalFile
            val rootPrefix = stagedRoot.path + File.separator
            if (candidate.isFile && candidate.path.startsWith(rootPrefix)) {
                candidate.delete()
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
        error: String? = null,
        stage: String? = null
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
                if (stage != null) putExtra("stage", stage)
            }
            applicationContext.sendBroadcast(intent)
        } catch (_: Exception) {}

        try {
            val destRoute = if (channel == "artist") "/artist-profile" else "/profile"
            when (status) {
                "completed" -> {
                    lastNotifProgress.remove(uploadId)
                    NotificationHelper.cancelUploadNotification(applicationContext, uploadId)
                    NotificationHelper.cancelAllUploadNotifications(applicationContext)
                }
                "error" -> {
                    lastNotifProgress.remove(uploadId)
                    NotificationHelper.showUploadFailedNotification(
                        applicationContext,
                        uploadId,
                        "Upload paused",
                        error ?: "Tap to check your upload in BanterLore.",
                        destRoute
                    )
                }
                else -> {
                    val now = System.currentTimeMillis()
                    val clamped = progress.coerceIn(0, 99)
                    val prev = lastNotifProgress[uploadId]
                    val shouldUpdate = prev == null ||
                        clamped <= 5 ||
                        clamped >= 94 ||
                        kotlin.math.abs(clamped - prev.second) >= 3 ||
                        (now - prev.first) >= 350L
                    if (shouldUpdate) {
                        lastNotifProgress[uploadId] = Pair(now, clamped)
                        val isOptimizing = stage == "optimizing"
                        val label = when {
                            isOptimizing && (mediaType.equals("video", ignoreCase = true) || mediaType.equals("product", ignoreCase = true)) -> "Optimizing video..."
                            mediaType.equals("video", ignoreCase = true) -> "Uploading video..."
                            mediaType.equals("photo", ignoreCase = true) || mediaType.equals("image", ignoreCase = true) -> "Uploading photos..."
                            mediaType.equals("song", ignoreCase = true) || mediaType.equals("audio", ignoreCase = true) -> "Uploading song..."
                            mediaType.equals("product", ignoreCase = true) -> "Uploading product..."
                            else -> "Uploading post..."
                        }
                        val sub = when {
                            status == "processing" -> if (title.isNotBlank()) "Finishing \"$title\" • $clamped%" else "Finishing upload • $clamped%"
                            isOptimizing -> if (title.isNotBlank()) "Optimizing \"$title\" • $clamped%" else "Optimizing video • $clamped%"
                            else -> if (title.isNotBlank()) "$title • $clamped% uploaded" else "$clamped% uploaded"
                        }
                        NotificationHelper.showUploadProgressNotification(
                            applicationContext,
                            uploadId,
                            label,
                            sub,
                            clamped,
                            destRoute
                        )
                    }
                }
            }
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
        lastNotifProgress.remove(uploadId)
        NotificationHelper.showUploadFailedNotification(
            applicationContext,
            uploadId,
            "Upload issue",
            message,
            "/profile"
        )
    }

    companion object {
        private val lastNotifProgress = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Int>>()
        private const val TAG = "UploadWorker"
        private const val MAX_RETRY_ATTEMPTS = 8
        private const val MAX_VIDEO_UPLOAD_BYTES = 1024L * 1024L * 1024L
        private const val MAX_IMAGE_UPLOAD_BYTES = 25L * 1024L * 1024L
        private const val MAX_AUDIO_UPLOAD_BYTES = 250L * 1024L * 1024L
        private val UPLOAD_KINDS_WITH_STAGED_MEDIA = setOf(
            KIND_WEB_POST, KIND_FEED_POST, KIND_SONG, KIND_VIDEO_SONG, KIND_PRODUCT
        )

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
        const val KEY_CONTENT_DECLARATION_JSON = "content_declaration_json"
        const val KEY_SOUND_ID = "sound_id"
        const val KEY_CLIP_START_SECONDS = "clip_start_seconds"
        const val KEY_CLIP_END_SECONDS = "clip_end_seconds"
        const val KEY_TRIM_START_MS = "trim_start_ms"
        const val KEY_TRIM_END_MS = "trim_end_ms"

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
