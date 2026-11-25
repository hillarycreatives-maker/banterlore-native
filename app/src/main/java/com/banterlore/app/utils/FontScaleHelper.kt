package com.banterlore.app.utils

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * Locks typography to Android's standard Medium (1.0f) font scale across both
 * native View/WebView contexts and Jetpack Compose screens so system Small/Large/Huge
 * font-size settings cannot distort layouts or cause controls to overflow.
 */
object FontScaleHelper {

    const val FIXED_MEDIUM_FONT_SCALE: Float = 1.0f

    @JvmStatic
    fun lockMediumFontScale(base: Context?): Context? {
        if (base == null) return null
        val currentConfig = base.resources?.configuration ?: return base
        if (currentConfig.fontScale == FIXED_MEDIUM_FONT_SCALE) {
            return base
        }
        val fixedConfig = Configuration(currentConfig).apply {
            fontScale = FIXED_MEDIUM_FONT_SCALE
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
