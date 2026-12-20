package com.banterlore.app.utils

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * Locks typography to a fixed +10% (1.10f) font scale across both
 * native View/WebView contexts and Jetpack Compose screens so system Small/Large/Huge
 * font-size settings keep readable sizing while resetting system fontWeightAdjustment
 * to prevent bloated stems and double-bolding.
 */
object FontScaleHelper {

    const val FIXED_MEDIUM_FONT_SCALE: Float = 1.10f
    const val WEBVIEW_TEXT_ZOOM_PERCENT: Int = 110

    @JvmStatic
    fun lockMediumFontScale(base: Context?): Context? {
        if (base == null) return null
        val currentConfig = base.resources?.configuration ?: return base
        val needsScaleFix = currentConfig.fontScale != FIXED_MEDIUM_FONT_SCALE
        val needsWeightFix = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            currentConfig.fontWeightAdjustment != 0
        if (!needsScaleFix && !needsWeightFix) {
            return base
        }
        val fixedConfig = Configuration(currentConfig).apply {
            fontScale = FIXED_MEDIUM_FONT_SCALE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                fontWeightAdjustment = 0
            }
        }
        return base.createConfigurationContext(fixedConfig)
    }

    @Composable
    fun LockMediumFontScale(content: @Composable () -> Unit) {
        val current = LocalDensity.current
        val locked = Density(density = current.density, fontScale = FIXED_MEDIUM_FONT_SCALE)
        CompositionLocalProvider(LocalDensity provides locked) {
            content()
        }
    }
}
