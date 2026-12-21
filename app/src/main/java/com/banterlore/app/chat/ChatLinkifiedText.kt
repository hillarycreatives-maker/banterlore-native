package com.banterlore.app.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

data class ChatLinkMatch(
    val range: IntRange,
    val displayText: String,
    val normalizedUrl: String
)

object ChatLinkUtils {
    private val urlRegex = Regex(
        pattern = """(?:(?:https?://)|(?:www\.))[^\s<>"'`]+|(?<![\w@/])(?:[a-zA-Z0-9-]+\.)+(?:app|com|org|net|io|co|ke|uk|tv|me|gg|ai|dev|edu|gov|info|biz|ly|be|link|page|site|shop|store|xyz)(?::\d+)?(?:/[^\s<>"'`]*)?(?![\w-])""",
        option = RegexOption.IGNORE_CASE
    )

    private val trailingPunctuation = charArrayOf('.', ',', '!', '?', ';', ':', ']', '}', '"', '\'')

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    }

    fun extractLinks(text: String): List<ChatLinkMatch> {
        if (text.isBlank()) return emptyList()
        val matches = mutableListOf<ChatLinkMatch>()
        for (m in urlRegex.findAll(text)) {
            var end = m.range.last
            var candidate = text.substring(m.range.first, end + 1)

            // Skip email addresses like user@example.com
            if (m.range.first > 0 && text[m.range.first - 1] == '@') continue

            // Trim trailing punctuation without breaking balanced URL parentheses
            while (candidate.isNotEmpty()) {
                val lastChar = candidate.last()
                val shouldTrim = lastChar in trailingPunctuation ||
                    (lastChar == ')' && candidate.count { it == ')' } > candidate.count { it == '(' })
                if (!shouldTrim) break
                candidate = candidate.dropLast(1)
                end--
            }

            if (candidate.isBlank()) continue
            // Require at least one dot inside the host portion
            val withoutScheme = candidate
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("HTTPS://")
                .removePrefix("HTTP://")
            val hostPart = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            if (!hostPart.contains('.') || hostPart.startsWith('.') || hostPart.endsWith('.')) continue

            matches.add(
                ChatLinkMatch(
                    range = m.range.first..end,
                    displayText = candidate,
                    normalizedUrl = normalizeUrl(candidate)
                )
            )
        }
        return matches
    }

    fun isBanterLoreHost(url: String): Boolean {
        val lower = url.trim().lowercase()
        val withoutScheme = lower.removePrefix("https://").removePrefix("http://")
        val host = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return host == "banterlore.app" || host == "www.banterlore.app"
    }

    fun openChatLink(context: Context, normalizedUrl: String) {
        val uri = runCatching { Uri.parse(normalizedUrl) }.getOrNull() ?: return
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return

        if (isBanterLoreHost(normalizedUrl)) {
            val inAppIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(inAppIntent) }.isSuccess) return
        }

        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(browserIntent) }.onFailure {
            Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun LinkifiedChatText(
    text: String,
    textColor: Color,
    isMine: Boolean,
    fontSize: TextUnit = 14.sp,
    lineHeight: TextUnit = TextUnit.Unspecified,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val linkColor = if (isMine) Color(0xFFDCFCE7) else Color(0xFF0369A1)
    val links = remember(text) { ChatLinkUtils.extractLinks(text) }

    if (links.isEmpty()) {
        Text(
            text = text,
            fontSize = fontSize,
            lineHeight = lineHeight,
            color = textColor,
            modifier = modifier
        )
        return
    }

    val annotated = remember(text, links, linkColor) {
        val linkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline
            ),
            pressedStyle = SpanStyle(
                color = linkColor.copy(alpha = 0.72f),
                textDecoration = TextDecoration.Underline
            )
        )
        buildAnnotatedString {
            append(text)
            for (link in links) {
                addLink(
                    LinkAnnotation.Url(
                        url = link.normalizedUrl,
                        styles = linkStyle,
                        linkInteractionListener = {
                            ChatLinkUtils.openChatLink(context, link.normalizedUrl)
                        }
                    ),
                    start = link.range.first,
                    end = link.range.last + 1
                )
            }
        }
    }

    Text(
        text = annotated,
        fontSize = fontSize,
        lineHeight = lineHeight,
        color = textColor,
        modifier = modifier
    )
}
