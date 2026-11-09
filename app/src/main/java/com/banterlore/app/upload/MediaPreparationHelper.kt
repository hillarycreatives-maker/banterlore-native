package com.banterlore.app.upload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

object MediaPreparationHelper {

    fun prepareImageForUpload(context: Context, uri: Uri, targetWidth: Int = 1080): File? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bitmap = BitmapFactory.decodeStream(input)
            input.close()

            val aspectRatio = bitmap.height.toFloat() / bitmap.width.toFloat()
            val targetHeight = (targetWidth * aspectRatio).toInt()
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)

            val outputFile = File(context.cacheDir, "prep_${System.currentTimeMillis()}.webp")
            val outputStream = FileOutputStream(outputFile)
            scaled.compress(Bitmap.CompressFormat.WEBP, 85, outputStream)
            outputStream.flush()
            outputStream.close()

            outputFile
        } catch (_: Exception) {
            null
        }
    }
}
