package com.banterlore.app.utils

import android.content.Context
import android.util.Log
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager

/** Requests a fresh Standard Play Integrity token. The server verifies every verdict. */
object InviteWinIntegrityHelper {
    private const val TAG = "InviteWinIntegrity"
    private const val CLOUD_PROJECT_NUMBER = 542482104553L

    @JvmStatic
    fun requestToken(context: Context, requestHash: String, callback: (String?, Exception?) -> Unit) {
        if (!requestHash.matches(Regex("^[a-fA-F0-9]{64}$"))) {
            callback(null, IllegalArgumentException("Invalid Play Integrity request hash"))
            return
        }
        try {
            val manager = IntegrityManagerFactory.createStandard(context.applicationContext)
            val prepare = StandardIntegrityManager.PrepareIntegrityTokenRequest.builder()
                .setCloudProjectNumber(CLOUD_PROJECT_NUMBER)
                .build()
            manager.prepareIntegrityToken(prepare)
                .addOnSuccessListener { provider ->
                    val request = StandardIntegrityManager.RequestStandardIntegrityTokenRequest.builder()
                        .setRequestHash(requestHash)
                        .build()
                    provider.request(request)
                        .addOnSuccessListener { response -> callback(response.token(), null) }
                        .addOnFailureListener { error ->
                            Log.w(TAG, "Integrity token request failed: " + error.message)
                            callback(null, error as? Exception ?: RuntimeException(error))
                        }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Integrity provider preparation failed: " + error.message)
                    callback(null, error as? Exception ?: RuntimeException(error))
                }
        } catch (error: Exception) {
            Log.w(TAG, "Play Integrity unavailable: " + error.message)
            callback(null, error)
        }
    }
}
