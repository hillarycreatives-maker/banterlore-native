package com.banterlore.app.upload

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/**
 * Hardware-accelerated on-device video compressor powered by Jetpack Media3 Transformer.
 *
 * Shrinks heavy phone gallery & high-bitrate camera videos (typically 15–60 Mbps 1080p/4K)
 * by ~75%–92% into crisp, universally playable 720p H.264 SDR MP4s (~2.5 Mbps, 1-second
 * keyframes, AAC audio) so uploads are dramatically faster and feed playback starts instantly.
 *
 * Compatible H.264 SDR MP4 inputs can pass through untouched. If a source needs conversion
 * or the creator selected a trim range, a failed hardware export is surfaced instead of uploading
 * an incompatible or incorrectly edited original.
 */
@OptIn(UnstableApi::class)
object VideoCompressor {

    private const val TAG = "VideoCompressor"

    private const val TARGET_MAX_SHORT_SIDE = 720
    private const val TARGET_BITRATE_720P = 2_200_000    // 2.2 Mbps for crisp short clips (< 90s)
    private const val TARGET_BITRATE_MEDIUM = 1_750_000  // 1.75 Mbps for medium clips (1.5–3 min)
    private const val TARGET_BITRATE_LONG = 1_400_000    // 1.4 Mbps for long videos (3+ min — balanced clarity & fast upload)
    private const val TARGET_BITRATE_SD = 1_400_000      // 1.4 Mbps for <= 540p clips
    private const val PASS_THROUGH_MAX_BITRATE = 3_000_000L // Pass through crisp short 720p camera clips cleanly
    private const val PASS_THROUGH_TINY_BYTES = 1_500_000L // <= 1.5 MB already H.264 SDR MP4
    private const val MAX_UPLOAD_BYTES = 150L * 1024L * 1024L
    private const val I_FRAME_INTERVAL_SEC = 1.0f

    data class CompressionResult(
        val file: File,
        val isTempFile: Boolean,
        val didCompress: Boolean,
        val originalBytes: Long,
        val outputBytes: Long,
        val extension: String,
        val mimeType: String
    )

    private data class VideoProbe(
        val displayWidth: Int,
        val displayHeight: Int,
        val shortSide: Int,
        val durationMs: Long,
        val effectiveBitrate: Long,
        val videoMime: String?,
        val isHdr: Boolean,
        val isMp4Container: Boolean
    )

    suspend fun compressForUpload(
        context: Context,
        inputFile: File,
        uploadId: String,
        trimStartMs: Long = 0L,
        trimEndMs: Long = 0L,
        onProgress: (Int) -> Unit = {}
    ): CompressionResult = withContext(Dispatchers.IO) {
        val originalBytes = if (inputFile.exists()) inputFile.length() else 0L
        val (origExt, origMime) = inferExtAndMime(inputFile.name)

        if (!inputFile.exists() || originalBytes <= 0L) {
            return@withContext CompressionResult(
                file = inputFile,
                isTempFile = false,
                didCompress = false,
                originalBytes = originalBytes,
                outputBytes = originalBytes,
                extension = origExt,
                mimeType = origMime
            )
        }

        val probe = inspectVideo(inputFile)
        val isAlreadyH264 = probe.videoMime.equals(MimeTypes.VIDEO_H264, ignoreCase = true)
        if (trimEndMs > 0L && trimEndMs <= trimStartMs) {
            throw IllegalArgumentException("Video trim end must be after trim start.")
        }
        val effectiveTrimStartMs = trimStartMs.coerceAtLeast(0L)
        val effectiveTrimEndMs = if (trimEndMs > 0L && probe.durationMs > 0L) {
            minOf(trimEndMs, probe.durationMs)
        } else trimEndMs.coerceAtLeast(0L)
        if (effectiveTrimEndMs > 0L && effectiveTrimEndMs <= effectiveTrimStartMs) {
            throw IllegalArgumentException("Video trim range is outside the selected clip.")
        }
        val hasTrim = effectiveTrimStartMs > 0L ||
            (effectiveTrimEndMs > 0L && (probe.durationMs <= 0L || effectiveTrimEndMs < probe.durationMs - 250L))
        // Even a compatible H.264 file must be re-encoded when it exceeds the server's
        // 150 MB creator-video limit; otherwise the pass-through path rejects a file that
        // could have been reduced to an uploadable size.
        val mustTranscodeForCompat = !probe.isMp4Container || !isAlreadyH264 || probe.isHdr || hasTrim ||
            originalBytes > MAX_UPLOAD_BYTES

        // Balanced adaptive bitrate: crisp 2.2 Mbps for short clips, stepping down cleanly for long videos
        val targetBitrate = when {
            probe.shortSide in 1..599 -> TARGET_BITRATE_SD
            probe.durationMs >= 180_000L -> TARGET_BITRATE_LONG
            probe.durationMs >= 90_000L -> TARGET_BITRATE_MEDIUM
            else -> TARGET_BITRATE_720P
        }
        val passThroughMaxBitrate = if (probe.durationMs in 1L..89_999L) {
            PASS_THROUGH_MAX_BITRATE
        } else {
            (targetBitrate * 1.30).toLong()
        }

        // Skip re-encoding if clip is already compact, H.264 SDR MP4, and <= 720p
        val alreadyOptimal = !mustTranscodeForCompat &&
            originalBytes <= MAX_UPLOAD_BYTES &&
            probe.shortSide in 1..TARGET_MAX_SHORT_SIDE &&
            (probe.effectiveBitrate in 1..passThroughMaxBitrate || originalBytes <= PASS_THROUGH_TINY_BYTES)

        if (alreadyOptimal) {
            Log.d(
                TAG,
                "Skipping compression (already compact H.264 SDR): " +
                    "${probe.displayWidth}x${probe.displayHeight}, " +
                    "${probe.effectiveBitrate / 1000}kbps, ${originalBytes / 1024}KB"
            )
            onProgress(100)
            return@withContext CompressionResult(
                file = inputFile,
                isTempFile = false,
                didCompress = false,
                originalBytes = originalBytes,
                outputBytes = originalBytes,
                extension = "mp4",
                mimeType = "video/mp4"
            )
        }

        val safeId = uploadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32)
        val outFile = File(context.cacheDir, "compressed_${safeId}_${System.currentTimeMillis()}.mp4")
        if (outFile.exists()) outFile.delete()

        val shouldDownscale = probe.shortSide > TARGET_MAX_SHORT_SIDE && probe.displayHeight > 0
        val targetHeight = if (shouldDownscale) {
            val scale = TARGET_MAX_SHORT_SIDE.toDouble() / probe.shortSide.toDouble()
            val scaledH = (probe.displayHeight.toDouble() * scale).toInt()
            // Align to 16-pixel macroblock boundary to prevent vertical tile/stride artifacts on hardware H.264 encoders
            (((scaledH + 8) / 16) * 16).coerceAtLeast(368)
        } else {
            0
        }

        // Dynamic timeout: at least 90s, up to 8 minutes for long gallery videos
        val timeoutMs = if (probe.durationMs > 0L) {
            maxOf(90_000L, probe.durationMs * 3L).coerceAtMost(8 * 60_000L)
        } else {
            240_000L
        }

        Log.d(
            TAG,
            "Starting hardware compression: ${probe.displayWidth}x${probe.displayHeight}, " +
                "mime=${probe.videoMime}, hdr=${probe.isHdr}, bitrate=${probe.effectiveBitrate / 1000}kbps, " +
                "size=${originalBytes / 1024}KB -> target=${if (shouldDownscale) "h=${targetHeight}px" else "native"} @ ${targetBitrate / 1000}kbps"
        )

        val success = withTimeoutOrNull(timeoutMs) {
            runMedia3Transformer(
                context = context.applicationContext,
                inputFile = inputFile,
                outputFile = outFile,
                targetHeight = targetHeight,
                targetBitrate = targetBitrate,
                toneMapHdrToSdr = probe.isHdr,
                trimStartMs = effectiveTrimStartMs,
                trimEndMs = if (hasTrim) effectiveTrimEndMs else 0L,
                onProgress = onProgress
            )
        } ?: false

        if (success && outFile.exists() && outFile.length() > 1024L) {
            val outBytes = outFile.length()
            val savedEnough = outBytes < (originalBytes * 0.96).toLong()
            if (savedEnough || mustTranscodeForCompat) {
                val pctSaved = if (originalBytes > 0L) {
                    (((originalBytes - outBytes).toDouble() / originalBytes.toDouble()) * 100.0).toInt()
                } else 0
                Log.i(
                    TAG,
                    "Compression succeeded: ${originalBytes / 1024}KB -> ${outBytes / 1024}KB ($pctSaved% reduction)"
                )
                onProgress(100)
                return@withContext CompressionResult(
                    file = outFile,
                    isTempFile = true,
                    didCompress = true,
                    originalBytes = originalBytes,
                    outputBytes = outBytes,
                    extension = "mp4",
                    mimeType = "video/mp4"
                )
            } else {
                Log.d(
                    TAG,
                    "Compressed output (${outBytes / 1024}KB) was not smaller than H.264 input (${originalBytes / 1024}KB); keeping original"
                )
                try { outFile.delete() } catch (_: Exception) {}
            }
        } else {
            Log.w(TAG, "Hardware video compression failed or timed out; falling back to original file")
            try { if (outFile.exists()) outFile.delete() } catch (_: Exception) {}
        }

        if (mustTranscodeForCompat) {
            throw IllegalStateException("This video must be converted to H.264/AAC MP4 before it can be uploaded. Please retry the video preparation.")
        }

        onProgress(100)
        CompressionResult(
            file = inputFile,
            isTempFile = false,
            didCompress = false,
            originalBytes = originalBytes,
            outputBytes = originalBytes,
            extension = origExt,
            mimeType = origMime
        )
    }

    private suspend fun runMedia3Transformer(
        context: Context,
        inputFile: File,
        outputFile: File,
        targetHeight: Int,
        targetBitrate: Int,
        toneMapHdrToSdr: Boolean,
        trimStartMs: Long,
        trimEndMs: Long,
        onProgress: (Int) -> Unit
    ): Boolean = suspendCancellableCoroutine { cont ->
        val thread = HandlerThread("BanterLoreVideoCompressor").apply { start() }
        val looper = thread.looper
        val handler = Handler(looper)

        var transformerRef: Transformer? = null
        var progressPoller: Runnable? = null
        var finished = false

        fun finish(ok: Boolean) {
            if (finished) return
            finished = true
            progressPoller?.let { handler.removeCallbacks(it) }
            try {
                thread.quitSafely()
            } catch (_: Throwable) {}
            if (cont.isActive) {
                cont.resume(ok)
            }
        }

        cont.invokeOnCancellation {
            handler.post {
                progressPoller?.let { handler.removeCallbacks(it) }
                try {
                    transformerRef?.cancel()
                } catch (_: Throwable) {}
                try {
                    if (outputFile.exists()) outputFile.delete()
                } catch (_: Throwable) {}
                try {
                    thread.quitSafely()
                } catch (_: Throwable) {}
            }
        }

        handler.post {
            try {
                val videoEffects: List<Effect> = if (targetHeight > 0) {
                    listOf(Presentation.createForHeight(targetHeight))
                } else {
                    emptyList()
                }

                val mediaItemBuilder = MediaItem.Builder().setUri(Uri.fromFile(inputFile))
                if (trimStartMs > 0L || trimEndMs > 0L) {
                    val clipStart = trimStartMs.coerceAtLeast(0L)
                    val clipEnd = if (trimEndMs > clipStart) trimEndMs else C.TIME_UNSET
                    mediaItemBuilder.setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clipStart)
                            .apply { if (clipEnd != C.TIME_UNSET) setEndPositionMs(clipEnd) }
                            .build()
                    )
                }
                val mediaItem = mediaItemBuilder.build()
                val editedMediaItem = EditedMediaItem.Builder(mediaItem)
                    .setEffects(Effects(emptyList(), videoEffects))
                    .build()

                val compositionBuilder = Composition.Builder(
                    EditedMediaItemSequence(editedMediaItem)
                )
                if (toneMapHdrToSdr) {
                    compositionBuilder.setHdrMode(
                        Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC
                    )
                }
                val composition = compositionBuilder.build()

                val encoderSettings = VideoEncoderSettings.Builder()
                    .setBitrate(targetBitrate)
                    .setiFrameIntervalSeconds(I_FRAME_INTERVAL_SEC)
                    .build()

                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setEnableFallback(true)
                    .setRequestedVideoEncoderSettings(encoderSettings)
                    .build()

                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        onProgress(100)
                        finish(true)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        Log.w(
                            TAG,
                            "Transformer export error (code=${exportException.errorCode}): ${exportException.message}"
                        )
                        finish(false)
                    }
                }

                val transformer = Transformer.Builder(context)
                    .setLooper(looper)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                transformerRef = transformer
                transformer.start(composition, outputFile.absolutePath)

                val progressHolder = ProgressHolder()
                val poller = object : Runnable {
                    override fun run() {
                        if (finished) return
                        try {
                            val state = transformer.getProgress(progressHolder)
                            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                onProgress(progressHolder.progress.coerceIn(0, 99))
                            }
                            if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                                handler.postDelayed(this, 250L)
                            }
                        } catch (_: Throwable) {}
                    }
                }
                progressPoller = poller
                handler.postDelayed(poller, 250L)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to start Media3 Transformer: ${t.message}")
                finish(false)
            }
        }
    }

    private fun inspectVideo(file: File): VideoProbe {
        var width = 0
        var height = 0
        var rotation = 0
        var durationMs = 0L
        var metaBitrate = 0L
        var videoMime: String? = null
        var isHdr = false

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            metaBitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
        } catch (t: Throwable) {
            Log.w(TAG, "MediaMetadataRetriever probe failed: ${t.message}")
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    videoMime = mime
                    if (width <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (height <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && fmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        val transfer = fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                        if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG) {
                            isHdr = true
                        }
                    }
                    break
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaExtractor probe failed: ${t.message}")
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }

        val swapped = rotation == 90 || rotation == 270
        val displayW = if (swapped) height else width
        val displayH = if (swapped) width else height
        val shortSide = if (displayW > 0 && displayH > 0) minOf(displayW, displayH) else 0

        val computedBitrate = if (durationMs > 250L && file.length() > 0L) {
            (file.length() * 8_000L) / durationMs
        } else 0L
        val effectiveBitrate = maxOf(metaBitrate, computedBitrate)

        val isMp4 = file.name.endsWith(".mp4", ignoreCase = true) ||
            file.name.endsWith(".m4v", ignoreCase = true)

        return VideoProbe(
            displayWidth = displayW,
            displayHeight = displayH,
            shortSide = shortSide,
            durationMs = durationMs,
            effectiveBitrate = effectiveBitrate,
            videoMime = videoMime,
            isHdr = isHdr,
            isMp4Container = isMp4
        )
    }

    private fun inferExtAndMime(name: String): Pair<String, String> {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".webm") -> "webm" to "video/webm"
            lower.endsWith(".mov") -> "mov" to "video/quicktime"
            else -> "mp4" to "video/mp4"
        }
    }
}
