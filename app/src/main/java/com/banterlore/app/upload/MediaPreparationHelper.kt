package com.banterlore.app.upload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream

object MediaPreparationHelper {

    fun prepareImageForUpload(context: Context, uri: Uri, targetWidth: Int = 1920): File? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bitmap = BitmapFactory.decodeStream(input)
            input.close()
            if (bitmap == null) return null
            compressBitmapToWebp(context, bitmap, targetWidth)
        } catch (_: Exception) {
            null
        }
    }

    fun prepareImageFileForUpload(context: Context, sourceFile: File, targetWidth: Int = 1920): File? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        return try {
            val bitmap = BitmapFactory.decodeFile(sourceFile.absolutePath) ?: return null
            compressBitmapToWebp(context, bitmap, targetWidth)
        } catch (_: Exception) {
            null
        }
    }

    private fun compressBitmapToWebp(context: Context, bitmap: Bitmap, maxWidth: Int): File {
        val finalWidth = if (bitmap.width > maxWidth) maxWidth else bitmap.width
        val aspectRatio = bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1).toFloat()
        val finalHeight = (finalWidth * aspectRatio).toInt().coerceAtLeast(1)

        val scaled = if (finalWidth != bitmap.width || finalHeight != bitmap.height) {
            Bitmap.createScaledBitmap(bitmap, finalWidth, finalHeight, true)
        } else {
            bitmap
        }

        val outputFile = File(context.cacheDir, "prep_${System.currentTimeMillis()}.webp")
        FileOutputStream(outputFile).use { outputStream ->
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            scaled.compress(format, 94, outputStream)
            outputStream.flush()
        }

        if (scaled !== bitmap) {
            scaled.recycle()
        }
        bitmap.recycle()
        return outputFile
    }
}
