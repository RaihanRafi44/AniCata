package com.raihan.anicata.data.model.hoshina

enum class ChatRole {
    USER,
    MODEL
}

data class RecommendedAnimePreview(
    val id: Int,
    val title: String,
    val imageUrl: String? = null,
    val score: Double? = null,
    val type: String? = null,
    val episodes: Int? = null
)

data class ChatMessage(
    val id: String,
    val role: ChatRole,
    val text: String,
    val timestamp: String? = null,
    val recommendedAnimeIds: List<Int> = emptyList(),
    val recommendedAnimes: List<RecommendedAnimePreview> = emptyList(),
    val isError: Boolean = false
)

data class HoshinaChatReply(
    val reply: String,
    val recommendedAnimeIds: List<Int>,
    val sessionId: String,
    val recommendedAnimes: List<RecommendedAnimePreview> = emptyList()
)

data class HoshinaSession(
    val sessionId: String,
    val title: String,
    val lastMessage: String = "",
    val lastRole: String = "user",
    val createdAt: String? = null,
    val updatedAt: String? = null
) {
    fun formattedPreview(): String {
        val cleanPreview = lastMessage.trim()
        if (cleanPreview.isEmpty()) return ""
        return if (lastRole == "user") "Anda: $cleanPreview" else cleanPreview
    }
}

fun formatPreviewText(rawText: String, maxLength: Int = 90): String {
    val cleanText = rawText
        .replace(Regex("[*#_`~]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    return if (cleanText.length > maxLength) cleanText.take(maxLength) + "..." else cleanText
}

fun formatSessionTitle(firstMessage: String, maxLength: Int = 48): String {
    var cleanText = firstMessage
        .replace(Regex("[*#_`~]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (cleanText.isEmpty()) return "Obrolan Baru"

    val withoutGreeting = cleanText
        .replace(Regex("^(halo|hai|hello|hi|hey)\\s*,?\\s*hoshina[.,!?\\s]*", RegexOption.IGNORE_CASE), "")
        .trim()
    if (withoutGreeting.isNotEmpty()) {
        cleanText = withoutGreeting.replaceFirstChar { it.uppercaseChar() }
    }

    if (cleanText.length <= maxLength) return cleanText
    val cut = cleanText.take(maxLength)
    val lastSpace = cut.lastIndexOf(' ')
    val neatCut = if (lastSpace >= maxLength / 2) cut.substring(0, lastSpace) else cut
    return neatCut.trimEnd('.', ',', ' ') + "..."
}
