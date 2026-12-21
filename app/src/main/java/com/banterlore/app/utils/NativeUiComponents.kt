package com.banterlore.app.utils

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.banterlore.app.MainActivity
import com.banterlore.app.R
import com.banterlore.app.search.NativeSearchActivity
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.UUID

/**
 * BanterLore Clean 3-Color System:
 *   Light mode = White background + Black text + Red highlight
 *   Dark mode  = Black/dark background + White text + Red highlight
 */
val BanterRed = Color(0xFFE11D48)
val BanterRedSoftLight = Color(0xFFFFF1F2)
val BanterRedSoftDark = Color(0xFF2A1217)
val BanterCyan = BanterRed // Deprecated alias redirected to brand red so no screen shows off-brand cyan
val BanterHairlineBorderWidth: Dp = 0.6.dp

val PlusJakartaFontFamily = FontFamily(
    Font(R.font.plus_jakarta_sans, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans, FontWeight.Medium)
)

val InterFontFamily = FontFamily(
    Font(R.font.inter, FontWeight.Normal),
    Font(R.font.inter, FontWeight.Medium)
)

val BanterLoreTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.25).sp
    ),
    displayMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 36.sp
    ),
    displaySmall = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 30.sp
    ),
    headlineLarge = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleLarge = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    titleSmall = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp
    )
)

data class BanterPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    val primary: Color = BanterRed,
    val primarySoft: Color = if (isDark) BanterRedSoftDark else BanterRedSoftLight
)

val BanterLightPalette = BanterPalette(
    isDark = false,
    bg = Color(0xFFFFFFFF),
    surface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFFEAECEF),
    border = Color(0xFFE4E4E7),
    text = Color(0xFF0A0A0A),
    muted = Color(0xFF52525B),
    primary = BanterRed,
    primarySoft = BanterRedSoftLight
)

val BanterDarkPalette = BanterPalette(
    isDark = true,
    bg = Color(0xFF0A0A0A),
    surface = Color(0xFF141418),
    surfaceVariant = Color(0xFF1E1E24),
    border = Color(0xFF27272E),
    text = Color(0xFFFFFFFF),
    muted = Color(0xFFA1A1AA),
    primary = BanterRed,
    primarySoft = BanterRedSoftDark
)

val LocalBanterPalette = compositionLocalOf { BanterLightPalette }

val BanterBg: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.bg

val BanterSurface: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.surface

val BanterSurfaceVariant: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.surfaceVariant

val BanterBorder: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.border

val BanterText: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.text

val BanterMuted: Color
    @Composable @ReadOnlyComposable get() = LocalBanterPalette.current.muted

object BanterThemePrefs {
    private const val PREFS_NAME = "banterlore_native_runtime"
    private const val KEY_THEME = "system_theme"

    @JvmStatic
    fun isDarkMode(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return "dark".equals(prefs.getString(KEY_THEME, "light"), ignoreCase = true)
    }

    @JvmStatic
    fun setTheme(context: Context, theme: String) {
        val resolved = if ("dark".equals(theme, ignoreCase = true)) "dark" else "light"
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, resolved)
            .apply()
    }

    @JvmStatic
    fun isDarkModeForViewer(context: Context): Boolean {
        com.banterlore.app.upload.SupabaseClient.init(context)
        val isLoggedIn = !com.banterlore.app.upload.SupabaseClient.currentUserToken.isNullOrBlank()
        return isLoggedIn && isDarkMode(context)
    }
}

@Composable
fun BanterLoreTheme(
    forceDark: Boolean? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val isDark = forceDark ?: remember(context) { BanterThemePrefs.isDarkMode(context) }
    val palette = if (isDark) BanterDarkPalette else BanterLightPalette

    val colorScheme = if (isDark) {
        darkColorScheme(
            primary = BanterRed,
            onPrimary = Color.White,
            secondary = BanterRed,
            onSecondary = Color.White,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.muted,
            outline = palette.border
        )
    } else {
        lightColorScheme(
            primary = BanterRed,
            onPrimary = Color.White,
            secondary = BanterRed,
            onSecondary = Color.White,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.muted,
            outline = palette.border
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val barColor = palette.bg.toArgb()
            @Suppress("DEPRECATION")
            window.statusBarColor = barColor
            @Suppress("DEPRECATION")
            window.navigationBarColor = barColor
            val controller = WindowInsetsControllerCompat(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    FontScaleHelper.LockMediumFontScale {
        CompositionLocalProvider(LocalBanterPalette provides palette) {
            MaterialTheme(
                colorScheme = colorScheme,
                typography = BanterLoreTypography,
                content = content
            )
        }
    }
}

@Composable
fun BanterLoreAvatar(
    imageUrl: String?,
    displayName: String,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
    showRing: Boolean = false
) {
    val palette = LocalBanterPalette.current
    val cleanUrl = imageUrl?.trim()?.takeIf {
        it.isNotEmpty() && !it.contains("null", ignoreCase = true) &&
            (it.startsWith("http://") || it.startsWith("https://"))
    }
    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "B"
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.surfaceVariant)
            .then(
                if (showRing) Modifier.border(1.5.dp, BanterRed, CircleShape)
                else Modifier.border(BanterHairlineBorderWidth, palette.border, CircleShape)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = palette.text,
            fontWeight = FontWeight.Medium,
            fontSize = (size.value * 0.38f).sp
        )
        if (cleanUrl != null) {
            AsyncImage(
                model = cleanUrl,
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

val BanterVerifiedBlue = Color(0xFF1DA1F2)

/**
 * Canonical BanterLore verification badge matching web VerifiedBadge.tsx:
 * solid #1DA1F2 circle (r=11/24) with white rounded checkmark (M7.5 12.5 L10.5 15.5 L16.5 9, stroke=3/24).
 */
@Composable
fun VerifiedCheckIcon(
    size: Dp = 15.dp,
    @Suppress("UNUSED_PARAMETER") tint: Color = BanterVerifiedBlue,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Verified account" }
    ) {
        val w = this.size.width
        val h = this.size.height
        val s = minOf(w, h)
        val cx = w / 2f
        val cy = h / 2f
        drawCircle(
            color = BanterVerifiedBlue,
            radius = s * (11f / 24f),
            center = Offset(cx, cy)
        )
        val checkPath = Path().apply {
            moveTo(cx + s * ((7.5f - 12f) / 24f), cy + s * ((12.5f - 12f) / 24f))
            lineTo(cx + s * ((10.5f - 12f) / 24f), cy + s * ((15.5f - 12f) / 24f))
            lineTo(cx + s * ((16.5f - 12f) / 24f), cy + s * ((9.0f - 12f) / 24f))
        }
        drawPath(
            path = checkPath,
            color = Color.White,
            style = Stroke(
                width = s * (3f / 24f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
fun EmptyStateBlock(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val palette = LocalBanterPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(palette.surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = palette.muted,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            color = palette.text,
            fontFamily = PlusJakartaFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = palette.muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = BanterRed),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("empty_state_action")
            ) {
                Text(actionLabel, color = Color.White, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
fun ErrorRetryBlock(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    EmptyStateBlock(
        icon = Icons.Filled.ErrorOutline,
        title = "Something went wrong",
        subtitle = message,
        actionLabel = "Retry",
        onAction = onRetry,
        modifier = modifier
    )
}

fun formatCompactCount(count: Long): String {
    return when {
        count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0).replace(".0M", "M")
        count >= 1_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0).replace(".0K", "K")
        else -> count.toString()
    }
}

fun formatRelativeTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return try {
        val instant = try {
            OffsetDateTime.parse(iso).toInstant()
        } catch (_: Exception) {
            Instant.parse(iso)
        }
        val diff = Duration.between(instant, Instant.now())
        val secs = diff.seconds.coerceAtLeast(0)
        when {
            secs < 60 -> "Just now"
            secs < 3600 -> "${secs / 60}m ago"
            secs < 86_400 -> "${secs / 3600}h ago"
            secs < 604_800 -> "${secs / 86_400}d ago"
            else -> "${secs / 604_800}w ago"
        }
    } catch (_: Exception) {
        iso.take(10)
    }
}

/**
 * Preserves native Activity return intents across MainActivity's singleTask/CLEAR_TOP transitions
 * so pressing Back (or finishing login) on a web profile/auth/hashtag page returns to the exact
 * native screen (e.g. Search results, Feed post, Chat, Notifications, Admin) instead of Home Feed.
 */
object NativeReturnOriginStore {
    const val EXTRA_NATIVE_RETURN_TOKEN = "bl_native_return_token"
    private val entries = LinkedHashMap<String, Intent>()

    @JvmStatic
    @Synchronized
    fun captureCallingActivity(context: Context): String? {
        val activity = unwrapActivity(context) ?: return null
        if (activity is MainActivity) return null
        val sourceIntent = activity.intent ?: return null
        val clone = Intent(sourceIntent).apply {
            component = activity.componentName
            flags = 0
            // Clear stale action/data only if safe; keep extras so Search/Feed/Chat restore accurately
            if (activity is NativeSearchActivity) {
                val activeQuery = NativeSearchActivity.activeSearchQuery.trim()
                if (activeQuery.isNotEmpty()) {
                    putExtra(NativeSearchActivity.EXTRA_QUERY, activeQuery)
                }
            }
        }
        val token = UUID.randomUUID().toString()
        if (entries.size >= 16) {
            val firstKey = entries.keys.firstOrNull()
            if (firstKey != null) entries.remove(firstKey)
        }
        entries[token] = clone
        return token
    }

    @JvmStatic
    @Synchronized
    fun consume(token: String?): Intent? {
        if (token.isNullOrBlank()) return null
        return entries.remove(token)
    }

    @JvmStatic
    @Synchronized
    fun peek(token: String?): Intent? {
        if (token.isNullOrBlank()) return null
        return entries[token]
    }

    private fun unwrapActivity(context: Context): Activity? {
        var cur: Context? = context
        var depth = 0
        while (cur is ContextWrapper && depth < 12) {
            if (cur is Activity) return cur
            cur = cur.baseContext
            depth++
        }
        return cur as? Activity
    }
}

@JvmOverloads
fun openWebRouteFallback(context: Context, route: String, saveReturnOrigin: Boolean = true) {
    try {
        val clean = if (route.startsWith("/")) route else "/$route"
        val returnToken = if (saveReturnOrigin) NativeReturnOriginStore.captureCallingActivity(context) else null
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("banterlore://open?route=${Uri.encode(clean)}&force_web=1")
            if (!returnToken.isNullOrBlank()) {
                putExtra(NativeReturnOriginStore.EXTRA_NATIVE_RETURN_TOKEN, returnToken)
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}
