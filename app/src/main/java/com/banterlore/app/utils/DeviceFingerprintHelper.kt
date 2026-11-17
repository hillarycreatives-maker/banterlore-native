package com.banterlore.app.utils

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import android.util.Base64
import java.security.MessageDigest
import java.util.UUID

object DeviceFingerprintHelper {

    // Widevine DRM scheme UUID (standard across virtually all Android devices)
    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    /**
     * Obtains a cheat-proof persistent hardware device token.
     * Uses MediaDrm widevine device unique ID if available (survives app re-installs and clear-data).
     * Falls back to Android ID + Hardware Build fingerprint hash.
     */
    fun getHardwareDeviceToken(context: Context): String {
        // 1. Try MediaDrm unique hardware device ID
        try {
            val mediaDrm = MediaDrm(WIDEVINE_UUID)
            val drmDeviceId = mediaDrm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mediaDrm.close()
            } else {
                @Suppress("DEPRECATION")
                mediaDrm.release()
            }

            if (drmDeviceId != null && drmDeviceId.isNotEmpty()) {
                val rawId = Base64.encodeToString(drmDeviceId, Base64.NO_WRAP)
                return sha256("drm:$rawId")
            }
        } catch (e: Throwable) {
            // MediaDRM might not be available on some unusual emulators or older SDKs
        }

        // 2. Hardware fallback: ANDROID_ID + Hardware serial/board/fingerprint
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        val hardwareSignature = "${Build.BOARD}_${Build.BRAND}_${Build.DEVICE}_${Build.MANUFACTURER}_${Build.MODEL}_${Build.HARDWARE}_$androidId"

        return sha256("hw:$hardwareSignature")
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(input.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }
    }
}
