package it.farnararo.confluo.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

data class DetectedLink(
    val start: Int,
    val end: Int,
    val display: String,
    val url: String,
)

private val LINK_CANDIDATE_REGEX = Regex(
    pattern = """(?i)(?:https?://[^\s<>]+|mailto:[^\s<>]+|(?<![\p{L}\p{N}._/@-])www\.[^\s<>]+)""",
)

private val SIMPLE_TRAILING_PUNCT = setOf('.', ',', ';', ':', '!', '?', '\'', '"', '”', '’', '»', '>', '…')

/**
 * Extracts clickable links (`http://`, `https://`, `www.`, `mailto:`) from plain message text,
 * trimming trailing sentence punctuation while keeping balanced brackets (e.g. Wikipedia URLs).
 */
fun extractLinks(text: String): List<DetectedLink> {
    if (text.isEmpty()) return emptyList()
    val results = mutableListOf<DetectedLink>()
    for (match in LINK_CANDIDATE_REGEX.findAll(text)) {
        val start = match.range.first
        val raw = match.value
        val trimmed = trimTrailingPunctuation(raw)
        if (trimmed.isEmpty()) continue
        val normalized = normalizeAllowedUrl(trimmed) ?: continue
        results += DetectedLink(
            start = start,
            end = start + trimmed.length,
            display = trimmed,
            url = normalized,
        )
    }
    return results
}

private fun trimTrailingPunctuation(raw: String): String {
    var end = raw.length
    while (end > 0) {
        val last = raw[end - 1]
        when {
            last in SIMPLE_TRAILING_PUNCT -> end--
            last == ')' && countChar(raw, end, ')') > countChar(raw, end, '(') -> end--
            last == ']' && countChar(raw, end, ']') > countChar(raw, end, '[') -> end--
            last == '}' && countChar(raw, end, '}') > countChar(raw, end, '{') -> end--
            else -> break
        }
    }
    return raw.substring(0, end)
}

private fun countChar(s: String, length: Int, target: Char): Int {
    var count = 0
    for (i in 0 until length) {
        if (s[i] == target) count++
    }
    return count
}

private fun normalizeAllowedUrl(candidate: String): String? {
    val lower = candidate.lowercase()
    return when {
        lower.startsWith("http://") -> {
            val rest = candidate.substring(7)
            if (isValidHostPrefix(rest)) "http://$rest" else null
        }
        lower.startsWith("https://") -> {
            val rest = candidate.substring(8)
            if (isValidHostPrefix(rest)) "https://$rest" else null
        }
        lower.startsWith("www.") -> {
            val host = candidate.substringBefore('/').substringBefore('?').substringBefore('#')
            // Require at least www.<name>.<tld>
            if (host.count { it == '.' } >= 2 && !host.endsWith('.')) "https://$candidate" else null
        }
        lower.startsWith("mailto:") -> {
            val address = candidate.substring(7)
            val at = address.indexOf('@')
            if (at > 0 && address.indexOf('.', at + 2) > at + 2) "mailto:$address" else null
        }
        else -> null
    }
}

private fun isValidHostPrefix(rest: String): Boolean {
    if (rest.isEmpty()) return false
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    val host = authority.substringAfterLast('@').substringBefore(':')
    if (host.isEmpty() || host.startsWith('.') || host.endsWith('.')) return false
    return host.any { it.isLetterOrDigit() }
}

fun buildLinkifiedAnnotatedString(
    text: String,
    linkColor: Color,
    onOpenUrl: (String) -> Unit,
): AnnotatedString {
    val links = extractLinks(text)
    if (links.isEmpty()) return AnnotatedString(text)
    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = linkColor,
            textDecoration = TextDecoration.Underline,
        ),
    )
    return buildAnnotatedString {
        append(text)
        for (link in links) {
            addLink(
                url = LinkAnnotation.Url(
                    url = link.url,
                    styles = linkStyles,
                    linkInteractionListener = { onOpenUrl(link.url) },
                ),
                start = link.start,
                end = link.end,
            )
        }
    }
}

val ConfluoIncomingLinkColor = Color(0xFFA996FF)

@Composable
fun LinkifiedMessageText(
    text: String,
    color: Color,
    linkColor: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.5.sp,
    lineHeight: TextUnit = 18.sp,
    letterSpacing: TextUnit = 0.sp,
) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, linkColor, uriHandler) {
        buildLinkifiedAnnotatedString(
            text = text,
            linkColor = linkColor,
            onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        )
    }
    Text(
        text = annotated,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
        modifier = modifier,
    )
}
