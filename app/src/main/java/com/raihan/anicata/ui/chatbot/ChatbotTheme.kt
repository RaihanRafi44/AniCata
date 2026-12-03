package com.raihan.anicata.ui.chatbot

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

internal val TealPrimary = Color(0xFF006A60)
internal val TealContainer = Color(0xFFE0F2F1)
internal val TealLight = Color(0xFFF0FDFB)
internal val TealBorder = Color(0xFFCCE8E4)
internal val DarkText = Color(0xFF191C1E)
internal val ErrorBg = Color(0xFFFEF2F2)
internal val ErrorBorder = Color(0xFFFECACA)
internal val ErrorText = Color(0xFFB91C1C)

internal val QuickPrompts = listOf(
    "Best fantasy anime recommendations",
    "Anime airing this season",
    "Highest-rated manga",
    "Find action anime similar to Solo Leveling"
)

internal fun formatMarkdownText(raw: String): AnnotatedString {
    val lines = raw.lines()
    return buildAnnotatedString {
        lines.forEachIndexed { lineIndex, originalLine ->
            val trimmed = originalLine.trimStart()
            val normalizedLine = when {
                trimmed.startsWith("* ") -> "• " + trimmed.removePrefix("* ")
                trimmed.startsWith("- ") -> "• " + trimmed.removePrefix("- ")
                trimmed.startsWith("### ") -> "**" + trimmed.removePrefix("### ") + "**"
                trimmed.startsWith("## ") -> "**" + trimmed.removePrefix("## ") + "**"
                else -> originalLine
            }

            var cursor = 0
            while (cursor < normalizedLine.length) {
                val boldStart = normalizedLine.indexOf("**", cursor)
                if (boldStart == -1) {
                    append(normalizedLine.substring(cursor))
                    break
                }
                val boldEnd = normalizedLine.indexOf("**", boldStart + 2)
                if (boldEnd == -1) {
                    append(normalizedLine.substring(cursor))
                    break
                }
                if (boldStart > cursor) {
                    append(normalizedLine.substring(cursor, boldStart))
                }
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(normalizedLine.substring(boldStart + 2, boldEnd))
                }
                cursor = boldEnd + 2
            }

            if (lineIndex < lines.lastIndex) {
                append('\n')
            }
        }
    }
}
