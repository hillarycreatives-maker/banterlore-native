package com.banterlore.app.upload

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Pure Kotlin MP4 Fast-Start Optimizer (qt-faststart).
 * Relocates the MP4 `moov` atom to the beginning of the file before `mdat`,
 * adjusting all chunk offset tables (`stco` and `co64`) by the size of `moov`.
 * This allows streaming media players to begin instant playback without downloading the full container.
 */
object Mp4FastStart {

    private const val TAG = "Mp4FastStart"

    fun optimize(inputFile: File, outputFile: File): Boolean {
        if (!inputFile.exists() || inputFile.length() < 16) {
            return false
        }

        try {
            FileInputStream(inputFile).use { fis ->
                val inChannel = fis.channel

                var ftypOffset = 0L
                var ftypSize = 0L
                var moovOffset = -1L
                var moovSize = 0L
                var mdatOffset = -1L
                var mdatSize = 0L

                val headerBuffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)

                // Scan top-level atom boxes
                var position = 0L
                val fileLength = inChannel.size()

                while (position < fileLength) {
                    inChannel.position(position)
                    headerBuffer.clear()
                    val bytesRead = inChannel.read(headerBuffer)
                    if (bytesRead < 8) break

                    headerBuffer.flip()
                    var atomSize = headerBuffer.int.toLong() and 0xFFFFFFFFL
                    val typeBytes = ByteArray(4)
                    headerBuffer.get(typeBytes)
                    val atomType = String(typeBytes, Charsets.US_ASCII)

                    if (atomSize == 1L) {
                        // 64-bit extended size
                        val extBuffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                        inChannel.read(extBuffer)
                        extBuffer.flip()
                        atomSize = extBuffer.long
                    } else if (atomSize == 0L) {
                        // Atom extends to end of file
                        atomSize = fileLength - position
                    }

                    when (atomType) {
                        "ftyp" -> {
                            ftypOffset = position
                            ftypSize = atomSize
                        }
                        "moov" -> {
                            moovOffset = position
                            moovSize = atomSize
                        }
                        "mdat" -> {
                            mdatOffset = position
                            mdatSize = atomSize
                        }
                    }

                    if (atomSize <= 0) break
                    position += atomSize
                }

                // If moov is already before mdat, the file is already fast-start optimized
                if (moovOffset in 0..<mdatOffset) {
                    Log.d(TAG, "File is already fast-start optimized (moov before mdat)")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return true
                }

                if (moovOffset == -1L || mdatOffset == -1L || moovSize <= 0) {
                    Log.w(TAG, "Could not find moov or mdat atoms in input video")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return true
                }

                // Read entire moov atom into ByteBuffer
                inChannel.position(moovOffset)
                val moovBytes = ByteArray(moovSize.toInt())
                val moovBuffer = ByteBuffer.wrap(moovBytes).order(ByteOrder.BIG_ENDIAN)
                inChannel.read(moovBuffer)
                moovBuffer.flip()

                // Patch chunk offsets in moov (stco / co64)
                patchChunkOffsets(moovBytes, moovSize)

                // Write optimized MP4:
                // 1. ftyp
                // 2. patched moov
                // 3. mdat and everything else
                FileOutputStream(outputFile).use { fos ->
                    val outChannel = fos.channel

                    // Write ftyp
                    if (ftypSize > 0) {
                        inChannel.transferTo(ftypOffset, ftypSize, outChannel)
                    }

                    // Write moov
                    outChannel.write(ByteBuffer.wrap(moovBytes))

                    // Write mdat and the rest (excluding original moov position)
                    var currentReadPos = ftypSize
                    while (currentReadPos < fileLength) {
                        if (currentReadPos == moovOffset) {
                            currentReadPos += moovSize
                            continue
                        }
                        val nextMoov = if (moovOffset > currentReadPos) moovOffset else fileLength
                        val bytesToTransfer = nextMoov - currentReadPos
                        if (bytesToTransfer > 0) {
                            inChannel.transferTo(currentReadPos, bytesToTransfer, outChannel)
                            currentReadPos += bytesToTransfer
                        } else {
                            break
                        }
                    }
                }

                Log.d(TAG, "Fast-start relocation complete! File written to ${outputFile.name}")
                return true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error performing fast-start optimization", e)
            try {
                inputFile.copyTo(outputFile, overwrite = true)
            } catch (_: Exception) {}
            return false
        }
    }

    /**
     * Recursively traverses atom structures inside moov to adjust stco and co64 chunk tables.
     */
    private fun patchChunkOffsets(moovData: ByteArray, moovShift: Long) {
        var idx = 0
        val end = moovData.size - 8
        val buf = ByteBuffer.wrap(moovData).order(ByteOrder.BIG_ENDIAN)

        while (idx < end) {
            // Check for 'stco' (32-bit chunk offset atom)
            if (moovData[idx] == 's'.code.toByte() &&
                moovData[idx + 1] == 't'.code.toByte() &&
                moovData[idx + 2] == 'c'.code.toByte() &&
                moovData[idx + 3] == 'o'.code.toByte()
            ) {
                // stco atom format:
                // 4 bytes: size (at idx - 4)
                // 4 bytes: 'stco'
                // 1 byte: version
                // 3 bytes: flags
                // 4 bytes: entry_count
                // N * 4 bytes: chunk offsets
                val entryCountIdx = idx + 8
                if (entryCountIdx + 4 <= moovData.size) {
                    val entryCount = buf.getInt(entryCountIdx)
                    var offsetIdx = entryCountIdx + 4
                    for (i in 0 until entryCount) {
                        if (offsetIdx + 4 > moovData.size) break
                        val currentOffset = buf.getInt(offsetIdx).toLong() and 0xFFFFFFFFL
                        val newOffset = currentOffset + moovShift
                        buf.putInt(offsetIdx, newOffset.toInt())
                        offsetIdx += 4
                    }
                }
            }

            // Check for 'co64' (64-bit chunk offset atom)
            if (moovData[idx] == 'c'.code.toByte() &&
                moovData[idx + 1] == 'o'.code.toByte() &&
                moovData[idx + 2] == '6'.code.toByte() &&
                moovData[idx + 3] == '4'.code.toByte()
            ) {
                val entryCountIdx = idx + 8
                if (entryCountIdx + 4 <= moovData.size) {
                    val entryCount = buf.getInt(entryCountIdx)
                    var offsetIdx = entryCountIdx + 4
                    for (i in 0 until entryCount) {
                        if (offsetIdx + 8 > moovData.size) break
                        val currentOffset = buf.getLong(offsetIdx)
                        val newOffset = currentOffset + moovShift
                        buf.putLong(offsetIdx, newOffset)
                        offsetIdx += 8
                    }
                }
            }

            idx++
        }
    }
}
