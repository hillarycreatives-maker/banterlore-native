package com.banterlore.app.utils

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

object HapticsHelper {

    enum class HapticType {
        LIGHT_TICK,
        SHUTTER,
        LIKE,
        GIFT,
        TAB_SWITCH,
        ERROR
    }

    @JvmStatic
    fun trigger(context: Context, type: HapticType) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vibrator.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = when (type) {
                    HapticType.LIGHT_TICK -> VibrationEffect.createOneShot(12, 60)
                    HapticType.SHUTTER -> VibrationEffect.createOneShot(30, 180)
                    HapticType.LIKE -> VibrationEffect.createWaveform(longArrayOf(0, 20, 40, 25), intArrayOf(0, 150, 0, 220), -1)
                    HapticType.GIFT -> VibrationEffect.createWaveform(longArrayOf(0, 15, 30, 20, 30, 35), intArrayOf(0, 120, 0, 180, 0, 255), -1)
                    HapticType.TAB_SWITCH -> VibrationEffect.createOneShot(10, 45)
                    HapticType.ERROR -> VibrationEffect.createWaveform(longArrayOf(0, 50, 40, 50), intArrayOf(0, 200, 0, 200), -1)
                }
                vibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                when (type) {
                    HapticType.LIGHT_TICK, HapticType.TAB_SWITCH -> vibrator.vibrate(15)
                    HapticType.SHUTTER -> vibrator.vibrate(35)
                    HapticType.LIKE, HapticType.GIFT -> vibrator.vibrate(longArrayOf(0, 25, 40, 35), -1)
                    HapticType.ERROR -> vibrator.vibrate(longArrayOf(0, 50, 40, 50), -1)
                }
            }
        } catch (_: Exception) {}
    }
}
