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
    val updatedAt: String?
)
