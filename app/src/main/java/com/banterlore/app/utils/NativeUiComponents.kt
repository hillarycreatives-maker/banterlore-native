package com.banterlore.app.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.banterlore.app.MainActivity
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

val BanterRed = Color(0xFFFE2C55)
val BanterCyan = Color(0xFF25F4EE)
val BanterBg = Color(0xFF0A0A0E)
val BanterSurface = Color(0xFF16161D)
val BanterSurfaceVariant = Color(0xFF21212B)
val BanterBorder = Color(0xFF2C2C38)
val BanterMuted = Color(0xFF9CA3AF)

@Composable
fun BanterLoreTheme(content: @Composable () -> Unit) {
    FontScaleHelper.LockMediumFontScale {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = BanterRed,
                secondary = BanterCyan,
                background = BanterBg,
                surface = BanterSurface,
                surfaceVariant = BanterSurfaceVariant,
                onPrimary = Color.White,
                onBackground = Color.White,
                onSurface = Color.White
            ),
            content = content
        )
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
    val cleanUrl = imageUrl?.trim()?.takeIf {
        it.isNotEmpty() && !it.contains("null", ignoreCase = true) &&
            (it.startsWith("http://") || it.startsWith("https://"))
    }
    val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "B"
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(BanterSurfaceVariant)
            .then(
                if (showRing) Modifier.border(2.dp, BanterRed, CircleShape)
                else Modifier.border(1.dp, BanterBorder, CircleShape)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            color = Color.White,
            fontWeight = FontWeight.Bold,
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

@Composable
fun VerifiedCheckIcon(
    size: Dp = 15.dp,
    tint: Color = Color(0xFF38BDF8),
    modifier: Modifier = Modifier
) {
    Icon(
        imageVector = Icons.Filled.CheckCircle,
        contentDescription = "Verified account",
        tint = tint,
        modifier = modifier.size(size)
    )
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
                .background(BanterSurface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = BanterMuted,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = BanterMuted,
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
                Text(actionLabel, color = Color.White, fontWeight = FontWeight.SemiBold)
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

fun openWebRouteFallback(context: Context, route: String) {
    try {
        val clean = if (route.startsWith("/")) route else "/$route"
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("banterlore://open?route=${Uri.encode(clean)}&force_web=1")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        context.startActivity(intent)
    } catch (_: Exception) {}
}
