package com.banterlore.app.upload

import android.content.Context
import android.net.Uri
import android.util.Log
import com.banterlore.app.work.WorkUploadScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Shared native compression + FastStart + WebP poster pipeline for WebView feature uploads
 * (Shop Campaign Studio, Official Music Videos, etc.), matching the Upload area pipeline
 * in UploadWorker.
 */
object NativeMediaPipelineHelper {

    private const val TAG = "NativeMediaPipeline"
    private const val CAPTURE_PREFIX = "/__native_capture__/"

    @JvmStatic
    fun prepareVideoForWebAsync(
        context: Context,
        captureUrlOrStagedKey: String,
        callbackId: String,
        onProgress: (Int) -> Unit,
        onComplete: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val cbId = callbackId.ifBlank { "vid_${System.currentTimeMillis()}" }
        CoroutineScope(Dispatchers.IO).launch {
            var stagedSourceToDelete: File? = null
            var fastTmp: File? = null
            var compressedTemp: File? = null
            try {
                val capturesDir = File(appCtx.cacheDir, "native_captures").apply { mkdirs() }
                val rawInput = captureUrlOrStagedKey.trim()
                val srcFile: File? = when {
                    rawInput.startsWith("staged:") -> {
                        val key = rawInput.removePrefix("staged:").trim()
                        val staged = WorkUploadScheduler.getStagedUploadFile(appCtx, key)
                        stagedSourceToDelete = staged
                        staged
                    }
                    rawInput.contains(CAPTURE_PREFIX) -> {
                        val idx = rawInput.indexOf(CAPTURE_PREFIX)
                        var fname = Uri.decode(rawInput.substring(idx + CAPTURE_PREFIX.length))
                        val q = fname.indexOf('?')
                        if (q >= 0) fname = fname.substring(0, q)
                        fname = fname.trimStart('/')
                        val candidate = File(capturesDir, fname).canonicalFile
                        if (candidate.canonicalPath.startsWith(capturesDir.canonicalPath + File.separator) && candidate.isFile) {
                            candidate
                        } else {
                            null
                        }
                    }
                    rawInput.isNotEmpty() -> {
                        val candidate = File(capturesDir, rawInput.trimStart('/')).canonicalFile
                        if (candidate.canonicalPath.startsWith(capturesDir.canonicalPath + File.separator) && candidate.isFile) {
                            candidate
                        } else {
                            null
                        }
                    }
                    else -> null
                }

                if (srcFile == null || !srcFile.exists() || srcFile.length() <= 0L) {
                    onComplete(
                        JSONObject().apply {
                            put("ok", false)
                            put("error", "Selected video file could not be found.")
                        }.toString()
                    )
                    return@launch
                }

                val ts = System.currentTimeMillis()
                val uid = UUID.randomUUID().toString().take(6)

                onProgress(5)
                val compressed = VideoCompressor.compressForUpload(
                    context = appCtx,
                    inputFile = srcFile,
                    uploadId = cbId,
                    onProgress = { pct ->
                        onProgress((5 + (pct * 82) / 100).coerceIn(5, 87))
                    }
                )
                if (compressed.isTempFile) {
                    compressedTemp = compressed.file
                }

                onProgress(90)
                val ext = compressed.extension
                val mimeType = compressed.mimeType
                var readyFile = compressed.file
                if (ext.equals("mp4", ignoreCase = true)) {
                    val fTmp = File(appCtx.cacheDir, "web_fast_${ts}_$uid.mp4")
                    if (Mp4FastStart.optimize(compressed.file, fTmp) && fTmp.exists() && fTmp.length() > 0L) {
                        fastTmp = fTmp
                        readyFile = fTmp
                    } else if (fTmp.exists()) {
                        fTmp.delete()
                    }
                }

                val outName = "bl_opt_${ts}_$uid.$ext"
                val outFile = File(capturesDir, outName)
                if (readyFile.canonicalPath != outFile.canonicalPath) {
                    readyFile.copyTo(outFile, overwrite = true)
                }

                var thumbUrl: String? = null
                try {
                    val posterTmp = MediaPreparationHelper.extractVideoPosterWebp(appCtx, outFile)
                    if (posterTmp != null && posterTmp.exists() && posterTmp.length() > 0L) {
                        val thumbName = "bl_opt_thumb_${ts}_$uid.webp"
                        val thumbDest = File(capturesDir, thumbName)
                        posterTmp.copyTo(thumbDest, overwrite = true)
                        posterTmp.delete()
                        thumbUrl = "https://appassets.androidplatform.net/__native_capture__/${Uri.encode(thumbName)}"
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Poster extraction note: ${e.message}")
                }

                onProgress(100)
                val captureUrl = "https://appassets.androidplatform.net/__native_capture__/${Uri.encode(outName)}"
                val payload = JSONObject().apply {
                    put("ok", true)
                    put("url", captureUrl)
                    put("fileName", outName)
                    put("ext", ext)
                    put("mimeType", mimeType)
                    put("originalBytes", compressed.originalBytes)
                    put("outputBytes", outFile.length())
                    put("didCompress", compressed.didCompress)
                    if (thumbUrl != null) put("thumbUrl", thumbUrl)
                }
                onComplete(payload.toString())
            } catch (e: Exception) {
                Log.e(TAG, "prepareVideoForWebAsync error", e)
                onComplete(
                    JSONObject().apply {
                        put("ok", false)
                        put("error", e.message ?: "Video preparation failed")
                    }.toString()
                )
            } finally {
                try { fastTmp?.delete() } catch (_: Exception) {}
                try { compressedTemp?.delete() } catch (_: Exception) {}
                try { stagedSourceToDelete?.delete() } catch (_: Exception) {}
            }
        }
    }

    @JvmStatic
    fun uploadFileForWebAsync(
        context: Context,
        callbackId: String,
        bucket: String,
        path: String,
        captureUrlOrStagedKey: String,
        contentType: String,
        accessToken: String?,
        onProgress: (Int) -> Unit,
        onComplete: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val cbId = callbackId.ifBlank { "r2_${System.currentTimeMillis()}" }
        CoroutineScope(Dispatchers.IO).launch {
            var stagedSourceToDelete: File? = null
            try {
                val capturesDir = File(appCtx.cacheDir, "native_captures").apply { mkdirs() }
                val rawInput = captureUrlOrStagedKey.trim()
                val srcFile: File? = when {
                    rawInput.startsWith("staged:") -> {
                        val key = rawInput.removePrefix("staged:").trim()
                        val staged = WorkUploadScheduler.getStagedUploadFile(appCtx, key)
                        stagedSourceToDelete = staged
                        staged
                    }
                    rawInput.contains(CAPTURE_PREFIX) -> {
                        val idx = rawInput.indexOf(CAPTURE_PREFIX)
                        var fname = Uri.decode(rawInput.substring(idx + CAPTURE_PREFIX.length))
                        val q = fname.indexOf('?')
                        if (q >= 0) fname = fname.substring(0, q)
                        fname = fname.trimStart('/')
                        val candidate = File(capturesDir, fname).canonicalFile
                        if (candidate.canonicalPath.startsWith(capturesDir.canonicalPath + File.separator) && candidate.isFile) {
                            candidate
                        } else {
                            null
                        }
                    }
                    rawInput.isNotEmpty() -> {
                        val candidate = File(capturesDir, rawInput.trimStart('/')).canonicalFile
                        if (candidate.canonicalPath.startsWith(capturesDir.canonicalPath + File.separator) && candidate.isFile) {
                            candidate
                        } else {
                            null
                        }
                    }
                    else -> null
                }

                if (srcFile == null || !srcFile.exists() || srcFile.length() <= 0L) {
                    onComplete(
                        JSONObject().apply {
                            put("ok", false)
                            put("code", 400)
                            put("permanent", true)
                            put("error", "Selected media file could not be found on device.")
                        }.toString()
                    )
                    return@launch
                }

                val safeMime = contentType.trim().ifBlank { "application/octet-stream" }
                val result = SupabaseClient.uploadFileToBucketResumableDetailed(
                    context = appCtx,
                    bucket = bucket,
                    path = path,
                    file = srcFile,
                    mimeType = safeMime,
                    uploadSessionKey = "web-r2-$cbId",
                    authTokenOverride = accessToken?.takeIf { it.isNotBlank() },
                    onProgress = onProgress
                )

                if (!result.publicUrl.isNullOrBlank()) {
                    onComplete(
                        JSONObject().apply {
                            put("ok", true)
                            put("publicUrl", result.publicUrl)
                        }.toString()
                    )
                } else {
                    Log.e(TAG, "uploadFileForWebAsync ($cbId) failed code=${result.httpCode}: ${result.errorMessage}")
                    onComplete(
                        JSONObject().apply {
                            put("ok", false)
                            put("code", result.httpCode)
                            put("permanent", result.isPermanentError)
                            put("error", result.errorMessage ?: "Media upload failed. Please try again.")
                        }.toString()
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "uploadFileForWebAsync ($cbId) exception", e)
                onComplete(
                    JSONObject().apply {
                        put("ok", false)
                        put("code", 0)
                        put("permanent", false)
                        put("error", e.message ?: "Media upload failed. Please try again.")
                    }.toString()
                )
            } finally {
                try { stagedSourceToDelete?.delete() } catch (_: Exception) {}
            }
        }
    }
}

