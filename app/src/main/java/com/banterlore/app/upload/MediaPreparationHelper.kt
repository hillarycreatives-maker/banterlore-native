package com.banterlore.app.upload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream

object MediaPreparationHelper {

    fun prepareImageForUpload(context: Context, uri: Uri, targetWidth: Int = 1280): File? {
        return try {
            val orientation = try {
                context.contentResolver.openInputStream(uri)?.use { exifStream ->
                    ExifInterface(exifStream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { boundsStream ->
                BitmapFactory.decodeStream(boundsStream, null, boundsOpts)
            }

            val sampleSize = computeSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetWidth)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = context.contentResolver.openInputStream(uri)?.use { decodeStream ->
                BitmapFactory.decodeStream(decodeStream, null, decodeOpts)
            } ?: return null

            compressBitmapToWebp(context, bitmap, targetWidth, orientation)
        } catch (_: Exception) {
            null
        }
    }

    fun prepareImageFileForUpload(context: Context, sourceFile: File, targetWidth: Int = 1280): File? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        return try {
            val orientation = try {
                ExifInterface(sourceFile.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.absolutePath, boundsOpts)

            val sampleSize = computeSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, targetWidth)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts) ?: return null

            compressBitmapToWebp(context, bitmap, targetWidth, orientation)
        } catch (_: Exception) {
            null
        }
    }

    private fun computeSampleSize(rawWidth: Int, rawHeight: Int, maxDim: Int): Int {
        if (rawWidth <= 0 || rawHeight <= 0) return 1
        var sampleSize = 1
        val limit = maxDim * 2
        while ((rawWidth / sampleSize) > limit && (rawHeight / sampleSize) > limit) {
            sampleSize *= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun compressBitmapToWebp(
        context: Context,
        bitmap: Bitmap,
        maxWidth: Int,
        orientation: Int
    ): File {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }

        val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        val orientedW = if (swapped) bitmap.height else bitmap.width
        val orientedH = if (swapped) bitmap.width else bitmap.height

        if (orientedW > maxWidth || orientedH > maxWidth) {
            val scale = minOf(
                maxWidth.toFloat() / orientedW.coerceAtLeast(1),
                maxWidth.toFloat() / orientedH.coerceAtLeast(1)
            )
            matrix.postScale(scale, scale)
        }

        val processed = if (!matrix.isIdentity) {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } else {
            bitmap
        }

        val outputFile = File(
            context.cacheDir,
            "prep_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.webp"
        )
        FileOutputStream(outputFile).use { outputStream ->
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            processed.compress(fmt, 80, outputStream)
            outputStream.flush()
        }

        if (processed !== bitmap) {
            processed.recycle()
        }
        bitmap.recycle()
        return outputFile
    }

    /**
     * Extracts a crisp, fast-loading WebP poster thumbnail from frame 0 of any camera-recorded
     * or phone-gallery-picked video so feed cards display instantly without a dark loading box.
     */
    fun extractVideoPosterWebp(context: Context, videoFile: File, maxDim: Int = 720): File? {
        if (!videoFile.exists() || videoFile.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val rawFrame = retriever.getFrameAtTime(100_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
                ?: return null

            val w = rawFrame.width.coerceAtLeast(1)
            val h = rawFrame.height.coerceAtLeast(1)
            val scaled = if (w > maxDim || h > maxDim) {
                val scale = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
                Bitmap.createScaledBitmap(
                    rawFrame,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                rawFrame
            }

            val outFile = File(context.cacheDir, "vthumb_${System.currentTimeMillis()}.webp")
            FileOutputStream(outFile).use { fos ->
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                scaled.compress(fmt, 82, fos)
                fos.flush()
            }
            if (scaled !== rawFrame) {
                try { scaled.recycle() } catch (_: Exception) {}
            }
            try { rawFrame.recycle() } catch (_: Exception) {}
            if (outFile.exists() && outFile.length() > 0L) outFile else null
        } catch (_: Throwable) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }
}
