package io.github.wellnoted.batchwise.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * The Markdown assistants actually write in chat, as styled text: **bold**,
 * *italic*, `code`, # headings and - bullets. Anything else (tables, links)
 * shows as written. A marker with no closing pair stays literal, so "2 * 3"
 * or an unfinished reply never swallows the rest of the line.
 */
object ChatMarkdown {
    fun render(text: String): AnnotatedString = buildAnnotatedString {
        text.lines().forEachIndexed { i, raw ->
            if (i > 0) append('\n')
            val heading = HEADING.matchEntire(raw)
            val bullet = BULLET.matchEntire(raw)
            when {
                heading != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(heading.groupValues[1]) }
                bullet != null -> { append(bullet.groupValues[1]); append("•  "); inline(bullet.groupValues[2]) }
                else -> inline(raw)
            }
        }
    }

    private val HEADING = Regex("""\s{0,3}#{1,6}\s+(.*?)\s*#*\s*""")
    private val BULLET = Regex("""(\s*)[-*+]\s+(.*)""")

    private fun AnnotatedString.Builder.inline(s: String) {
        var i = 0
        while (i < s.length) {
            val span = SPANS.firstOrNull { s.startsWith(it.marker, i) && canOpen(s, i, it.marker) }
            val close = span?.let { closing(s, i + it.marker.length, it.marker) } ?: -1
            if (span == null || close < 0) {
                append(s[i]); i++; continue
            }
            val inner = s.substring(i + span.marker.length, close)
            if (span.code) withStyle(span.style) { append(inner) } else withStyle(span.style) { inline(inner) }
            i = close + span.marker.length
        }
    }

    /** An opening marker is followed by text, and an underscore one doesn't sit inside a word (snake_case). */
    private fun canOpen(s: String, at: Int, marker: String): Boolean {
        val next = s.getOrNull(at + marker.length) ?: return false
        if (next.isWhitespace()) return false
        if (marker.startsWith("_") && s.getOrNull(at - 1)?.isLetterOrDigit() == true) return false
        return true
    }

    /** Where the matching closing marker starts, or -1. It must follow text, not a space. */
    private fun closing(s: String, from: Int, marker: String): Int {
        var j = s.indexOf(marker, from)
        while (j >= 0) {
            val before = s.getOrNull(j - 1)
            val after = s.getOrNull(j + marker.length)
            // "**" mustn't close a single "*", and an underscore closer can't be mid-word.
            val doubled = marker.length == 1 && after == marker[0]
            val midWord = marker.startsWith("_") && after?.isLetterOrDigit() == true
            if (j > from && before != null && !before.isWhitespace() && !doubled && !midWord) return j
            j = s.indexOf(marker, j + if (doubled) 2 else 1)
        }
        return -1
    }

    private class Span(val marker: String, val style: SpanStyle, val code: Boolean = false)

    // Longest markers first, so ** isn't read as two *s.
    private val SPANS = listOf(
        Span("`", SpanStyle(fontFamily = FontFamily.Monospace), code = true),
        Span("**", SpanStyle(fontWeight = FontWeight.Bold)),
        Span("__", SpanStyle(fontWeight = FontWeight.Bold)),
        Span("*", SpanStyle(fontStyle = FontStyle.Italic)),
        Span("_", SpanStyle(fontStyle = FontStyle.Italic)),
    )
}
