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

    private fun logD(msg: String) {
        try { Log.d(TAG, msg) } catch (_: Throwable) {}
    }

    private fun logW(msg: String) {
        try { Log.w(TAG, msg) } catch (_: Throwable) {}
    }

    private fun logE(msg: String, t: Throwable) {
        try { Log.e(TAG, msg, t) } catch (_: Throwable) {}
    }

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
                    logD("File is already fast-start optimized (moov before mdat)")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return true
                }

                if (moovOffset == -1L || mdatOffset == -1L || moovSize <= 0L) {
                    logW("Could not find moov or mdat atoms in input video")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return true
                }

                if (moovSize > 64L * 1024L * 1024L) {
                    logW("moov atom exceeds 64MB safety limit ($moovSize bytes), copying input")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return true
                }

                // Read entire moov atom into ByteBuffer
                inChannel.position(moovOffset)
                val moovBytes = ByteArray(moovSize.toInt())
                val moovBuffer = ByteBuffer.wrap(moovBytes)
                while (moovBuffer.hasRemaining()) {
                    val r = inChannel.read(moovBuffer)
                    if (r < 0) break
                }
                if (moovBuffer.hasRemaining()) {
                    logW("Incomplete moov read, copying input")
                    inputFile.copyTo(outputFile, overwrite = true)
                    return false
                }

                // Patch chunk offsets in moov (stco / co64) using structural MP4 container parsing
                patchChunkOffsets(moovBytes, moovSize)

                // Write optimized MP4:
                // 1. ftyp (if present)
                // 2. patched moov
                // 3. remaining atoms excluding ftyp and original moov
                FileOutputStream(outputFile).use { fos ->
                    val outChannel = fos.channel

                    if (ftypSize > 0L) {
                        transferFully(inChannel, ftypOffset, ftypSize, outChannel)
                    }

                    val moovOutBuf = ByteBuffer.wrap(moovBytes)
                    while (moovOutBuf.hasRemaining()) {
                        outChannel.write(moovOutBuf)
                    }

                    val ftypEnd = if (ftypSize > 0L) ftypOffset + ftypSize else -1L
                    var currentReadPos = 0L
                    while (currentReadPos < fileLength) {
                        if (ftypSize > 0L && currentReadPos >= ftypOffset && currentReadPos < ftypEnd) {
                            currentReadPos = ftypEnd
                            continue
                        }
                        if (currentReadPos == moovOffset) {
                            currentReadPos += moovSize
                            continue
                        }
                        var nextBoundary = fileLength
                        if (ftypSize > 0L && ftypOffset > currentReadPos && ftypOffset < nextBoundary) {
                            nextBoundary = ftypOffset
                        }
                        if (moovOffset > currentReadPos && moovOffset < nextBoundary) {
                            nextBoundary = moovOffset
                        }
                        val bytesToTransfer = nextBoundary - currentReadPos
                        if (bytesToTransfer > 0L) {
                            transferFully(inChannel, currentReadPos, bytesToTransfer, outChannel)
                            currentReadPos += bytesToTransfer
                        } else {
                            break
                        }
                    }
                }

                logD("Fast-start relocation complete! File written to ${outputFile.name}")
                return true
            }
        } catch (e: Exception) {
            logE("Error performing fast-start optimization", e)
            try {
                inputFile.copyTo(outputFile, overwrite = true)
            } catch (_: Exception) {}
            return false
        }
    }

    private fun transferFully(
        inChannel: FileChannel,
        position: Long,
        count: Long,
        outChannel: FileChannel
    ) {
        var transferred = 0L
        while (transferred < count) {
            val step = inChannel.transferTo(position + transferred, count - transferred, outChannel)
            if (step <= 0L) {
                // Fallback buffered copy if transferTo stalls
                val buf = ByteBuffer.allocate(minOf(256L * 1024L, count - transferred).toInt())
                inChannel.position(position + transferred)
                val read = inChannel.read(buf)
                if (read <= 0) break
                buf.flip()
                while (buf.hasRemaining()) {
                    outChannel.write(buf)
                }
                transferred += read.toLong()
            } else {
                transferred += step
            }
        }
    }

    private val containerAtoms = setOf(
        "moov", "trak", "mdia", "minf", "dinf", "stbl", "edts", "udta", "meta", "mvex"
    )

    /**
     * Recursively traverses container boxes inside moov to adjust stco and co64 chunk tables
     * without risk of corrupting arbitrary payload bytes.
     */
    private fun patchChunkOffsets(moovData: ByteArray, moovShift: Long) {
        val header = ByteBuffer.wrap(moovData).order(ByteOrder.BIG_ENDIAN)
        val rootSizeU32 = if (moovData.size >= 8) header.getInt(0).toLong() and 0xFFFFFFFFL else 0L
        val rootHeaderSize = if (rootSizeU32 == 1L && moovData.size >= 16) 16 else 8
        patchContainerRange(moovData, rootHeaderSize, moovData.size, moovShift)
    }

    private fun patchContainerRange(
        moovData: ByteArray,
        start: Int,
        end: Int,
        moovShift: Long
    ) {
        val buf = ByteBuffer.wrap(moovData).order(ByteOrder.BIG_ENDIAN)
        var pos = start
        while (pos + 8 <= end) {
            val sizeU32 = buf.getInt(pos).toLong() and 0xFFFFFFFFL
            val boxType = String(moovData, pos + 4, 4, Charsets.US_ASCII)
            var headerSize = 8
            val boxLenLong = when (sizeU32) {
                1L -> {
                    if (pos + 16 > end) break
                    headerSize = 16
                    buf.getLong(pos + 8)
                }
                0L -> (end - pos).toLong()
                else -> sizeU32
            }
            if (boxLenLong < headerSize || pos + boxLenLong > end) break
            val boxLen = boxLenLong.toInt()
            val boxEnd = pos + boxLen

            when {
                boxType in containerAtoms -> {
                    // 'meta' has 4-byte version/flags after the header unless it's already a sub-box check
                    val childStart = if (boxType == "meta" && pos + headerSize + 4 <= boxEnd) {
                        pos + headerSize + 4
                    } else {
                        pos + headerSize
                    }
                    patchContainerRange(moovData, childStart, boxEnd, moovShift)
                }
                boxType == "stco" && boxLen >= headerSize + 8 -> {
                    val entryCountIdx = pos + headerSize + 4
                    val entryCount = buf.getInt(entryCountIdx)
                    var offsetIdx = entryCountIdx + 4
                    for (i in 0 until entryCount) {
                        if (offsetIdx + 4 > boxEnd) break
                        val currentOffset = buf.getInt(offsetIdx).toLong() and 0xFFFFFFFFL
                        buf.putInt(offsetIdx, (currentOffset + moovShift).toInt())
                        offsetIdx += 4
                    }
                }
                boxType == "co64" && boxLen >= headerSize + 8 -> {
                    val entryCountIdx = pos + headerSize + 4
                    val entryCount = buf.getInt(entryCountIdx)
                    var offsetIdx = entryCountIdx + 4
                    for (i in 0 until entryCount) {
                        if (offsetIdx + 8 > boxEnd) break
                        val currentOffset = buf.getLong(offsetIdx)
                        buf.putLong(offsetIdx, currentOffset + moovShift)
                        offsetIdx += 8
                    }
                }
            }

            pos = boxEnd
        }
    }
}
