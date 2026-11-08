package com.banterlore.app.utils

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

object HapticsHelper {

    enum class HapticType {
        SHUTTER,
        LIKE,
        GIFT,
        TAB_SWITCH,
        LIGHT_TICK,
        ERROR
    }

    fun trigger(context: Context, type: HapticType = HapticType.LIGHT_TICK) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator == null || !vibrator.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val effect = when (type) {
                    HapticType.SHUTTER -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                    HapticType.LIKE -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
                    HapticType.GIFT -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                    HapticType.TAB_SWITCH -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    HapticType.LIGHT_TICK -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                    HapticType.ERROR -> VibrationEffect.createWaveform(longArrayOf(0, 40, 60, 40), -1)
                }
                vibrator.vibrate(effect)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val duration = when (type) {
                    HapticType.SHUTTER, HapticType.LIKE -> 30L
                    HapticType.GIFT -> 60L
                    HapticType.TAB_SWITCH, HapticType.LIGHT_TICK -> 15L
                    HapticType.ERROR -> 70L
                }
                @Suppress("DEPRECATION")
                vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(25L)
            }
        } catch (_: Exception) {}
    }

    fun performViewHaptic(view: View, type: HapticType = HapticType.LIGHT_TICK) {
        val constant = when (type) {
            HapticType.TAB_SWITCH, HapticType.LIGHT_TICK -> HapticFeedbackConstants.KEYBOARD_TAP
            HapticType.SHUTTER -> HapticFeedbackConstants.VIRTUAL_KEY
            HapticType.LIKE, HapticType.GIFT -> HapticFeedbackConstants.LONG_PRESS
            HapticType.ERROR -> HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}
