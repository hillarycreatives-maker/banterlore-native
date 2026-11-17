package com.banterlore.app

import com.banterlore.app.upload.Mp4FastStart
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AppLogicUnitTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(total)
        System.arraycopy(type.toByteArray(Charsets.US_ASCII), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    @Test
    fun mp4FastStart_movesMoovBeforeMdatAndPreservesMetadata() {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.US_ASCII))
        val mdatPayload = ByteArray(1024) { (it % 251).toByte() }
        val mdat = box("mdat", mdatPayload)

        // Chunk offset initially points inside mdat (after ftyp + 8-byte mdat header)
        val initialChunkOffset = ftyp.size + 8
        val stcoPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0) // version + flags
            putInt(1) // entry_count = 1
            putInt(initialChunkOffset)
        }.array()
        val stco = box("stco", stcoPayload)
        val stbl = box("stbl", stco)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)

        // Arbitrary payload containing "stco" ASCII sequence inside a custom 'free' box inside 'udta'
        // Structural box parsing must NOT corrupt these bytes!
        val decoyBytes = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put("stco".toByteArray(Charsets.US_ASCII))
            putInt(0)
            putInt(1)
            putInt(999)
        }.array()
        val freeInUdta = box("free", decoyBytes)
        val udta = box("udta", freeInUdta)

        val moovStream = ByteArrayOutputStream().apply {
            write(trak)
            write(udta)
        }
        val moov = box("moov", moovStream.toByteArray())

        val inputFile = File.createTempFile("test_in_", ".mp4")
        val outputFile = File.createTempFile("test_out_", ".mp4")
        try {
            inputFile.outputStream().use { fos ->
                fos.write(ftyp)
                fos.write(mdat)
                fos.write(moov)
            }

            val ok = Mp4FastStart.optimize(inputFile, outputFile)
            assertTrue(ok)
            assertEquals(inputFile.length(), outputFile.length())

            val outBytes = outputFile.readBytes()
            val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.BIG_ENDIAN)

            // Verify box order: ftyp -> moov -> mdat
            assertEquals("ftyp", String(outBytes, 4, 4, Charsets.US_ASCII))
            val secondBoxOffset = ftyp.size
            assertEquals("moov", String(outBytes, secondBoxOffset + 4, 4, Charsets.US_ASCII))
            val thirdBoxOffset = ftyp.size + moov.size
            assertEquals("mdat", String(outBytes, thirdBoxOffset + 4, 4, Charsets.US_ASCII))

            // Verify stco chunk offset was shifted by moov.size
            val expectedNewChunkOffset = initialChunkOffset + moov.size
            val stcoOffsetInOut = secondBoxOffset + 8 + 8 + 8 + 8 + 8 // moov+trak+mdia+minf+stbl headers
            assertEquals("stco", String(outBytes, stcoOffsetInOut + 4, 4, Charsets.US_ASCII))
            assertEquals(expectedNewChunkOffset, outBuf.getInt(stcoOffsetInOut + 16))

            // Verify decoy bytes inside udta/free were NOT touched
            val udtaOffsetInOut = secondBoxOffset + 8 + trak.size
            val freePayloadOffset = udtaOffsetInOut + 8 + 8
            val actualDecoy = outBytes.copyOfRange(freePayloadOffset, freePayloadOffset + decoyBytes.size)
            assertArrayEquals(decoyBytes, actualDecoy)
        } finally {
            inputFile.delete()
            outputFile.delete()
        }
    }

    @Test
    fun installReferrerHelper_normalizesInviteAndDeepLinkRoutesSafely() {
        val joinRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/join?ref=inviter-uuid-1234"
        )
        assertEquals("/join?ref=inviter-uuid-1234", joinRoute)

        val shortProfileRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/s/profile/creator123"
        )
        assertEquals("/user/creator123", shortProfileRoute)

        val legacyProfileRoute = com.banterlore.app.utils.InstallReferrerHelper.normalizeRoute(
            "/profile/creator123"
        )
        assertEquals("/user/creator123", legacyProfileRoute)
    }
}
