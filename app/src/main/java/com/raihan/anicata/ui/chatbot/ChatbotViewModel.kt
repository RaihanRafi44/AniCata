package com.raihan.anicata.ui.chatbot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raihan.anicata.data.model.hoshina.ChatMessage
import com.raihan.anicata.data.model.hoshina.ChatRole
import com.raihan.anicata.data.model.hoshina.HoshinaSession
import com.raihan.anicata.data.model.hoshina.RecommendedAnimePreview
import com.raihan.anicata.data.repository.anime.AnimeDetailRepository
import com.raihan.anicata.data.repository.hoshina.HoshinaRepository
import com.raihan.anicata.data.repository.user.UserRepository
import com.raihan.anicata.utils.ResultWrapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class ChatbotUiState(
    val userId: String = "guest",
    val currentSessionId: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
    val isSending: Boolean = false,
    val isLoadingMessages: Boolean = false,
    val isLoadingSessions: Boolean = false,
    val sessions: List<HoshinaSession> = emptyList(),
    val isBackendOnline: Boolean? = null,
    val errorMessage: String? = null,
    val lastFailedPrompt: String? = null
)

class ChatbotViewModel(
    private val hoshinaRepository: HoshinaRepository,
    private val animeDetailRepository: AnimeDetailRepository,
    private val userRepository: UserRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatbotUiState(
            userId = userRepository.getCurrentUserId()?.takeIf { it.isNotBlank() } ?: "guest"
        )
    )
    val uiState: StateFlow<ChatbotUiState> = _uiState.asStateFlow()

    private val animePreviewCache = mutableMapOf<Int, RecommendedAnimePreview>()

    init {
        refreshStatusAndSessions()
    }

    fun onInputTextChanged(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun refreshStatusAndSessions() {
        checkHealth()
        loadSessions()
    }

    fun checkHealth() {
        viewModelScope.launch {
            hoshinaRepository.checkHealth().collect { result ->
                when (result) {
                    is ResultWrapper.Success -> {
                        _uiState.update { it.copy(isBackendOnline = result.payload == true) }
                    }
                    is ResultWrapper.Error -> {
                        _uiState.update { it.copy(isBackendOnline = false) }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun loadSessions() {
        val userId = _uiState.value.userId
        viewModelScope.launch {
            hoshinaRepository.getSessions(userId = userId).collect { result ->
                when (result) {
                    is ResultWrapper.Loading -> {
                        _uiState.update { it.copy(isLoadingSessions = true) }
                    }
                    is ResultWrapper.Success -> {
                        _uiState.update {
                            it.copy(
                                isLoadingSessions = false,
                                sessions = result.payload.orEmpty()
                            )
                        }
                    }
                    is ResultWrapper.Empty -> {
                        _uiState.update {
                            it.copy(
                                isLoadingSessions = false,
                                sessions = emptyList()
                            )
                        }
                    }
                    is ResultWrapper.Error -> {
                        _uiState.update { it.copy(isLoadingSessions = false) }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun sendMessage(customPrompt: String? = null) {
        val currentState = _uiState.value
        val prompt = (customPrompt ?: currentState.inputText).trim()
        if (prompt.isEmpty() || currentState.isSending) return

        val userMessage = ChatMessage(
            id = "user_${UUID.randomUUID()}",
            role = ChatRole.USER,
            text = prompt
        )

        _uiState.update { state ->
            state.copy(
                messages = state.messages + userMessage,
                inputText = if (customPrompt == null) "" else state.inputText,
                isSending = true,
                errorMessage = null,
                lastFailedPrompt = null
            )
        }

        val userId = currentState.userId
        val sessionId = currentState.currentSessionId

        viewModelScope.launch {
            hoshinaRepository.sendMessage(
                userId = userId,
                sessionId = sessionId,
                message = prompt
            ).collect { result ->
                when (result) {
                    is ResultWrapper.Success -> {
                        val reply = result.payload ?: return@collect
                        val modelMessageId = "model_${UUID.randomUUID()}"
                        reply.recommendedAnimes.forEach { preview ->
                            animePreviewCache[preview.id] = preview
                        }
                        val preloadedById = reply.recommendedAnimes.associateBy { it.id }
                        val initialPreviews = reply.recommendedAnimeIds
                            .distinct()
                            .take(15)
                            .mapNotNull { id -> preloadedById[id] ?: animePreviewCache[id] }
                        val modelMessage = ChatMessage(
                            id = modelMessageId,
                            role = ChatRole.MODEL,
                            text = reply.reply,
                            recommendedAnimeIds = reply.recommendedAnimeIds,
                            recommendedAnimes = initialPreviews
                        )
                        _uiState.update { state ->
                            state.copy(
                                currentSessionId = reply.sessionId,
                                messages = state.messages + modelMessage,
                                isSending = false,
                                isBackendOnline = true
                            )
                        }
                        loadSessions()
                        val missingIds = reply.recommendedAnimeIds
                            .distinct()
                            .take(15)
                            .filterNot { id -> initialPreviews.any { it.id == id } }
                        if (missingIds.isNotEmpty()) {
                            enrichRecommendedAnimes(modelMessageId, missingIds)
                        }
                    }
                    is ResultWrapper.Error -> {
                        val errorText = result.exception?.message
                            ?: "Gagal mendapatkan balasan dari Hoshina."
                        val createdSessionId = result.payload?.sessionId?.takeIf { it.isNotBlank() }
                        val errorBubble = ChatMessage(
                            id = "err_${UUID.randomUUID()}",
                            role = ChatRole.MODEL,
                            text = errorText,
                            isError = true
                        )
                        _uiState.update { state ->
                            state.copy(
                                currentSessionId = createdSessionId ?: state.currentSessionId,
                                messages = state.messages + errorBubble,
                                isSending = false,
                                errorMessage = errorText,
                                lastFailedPrompt = prompt
                            )
                        }
                        if (createdSessionId != null) {
                            loadSessions()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun retryLastFailedPrompt() {
        val failedPrompt = _uiState.value.lastFailedPrompt ?: return
        if (_uiState.value.isSending) return
        _uiState.update { state ->
            val cleaned = state.messages.dropLastWhile { it.isError || (it.role == ChatRole.USER && it.text == failedPrompt) }
            state.copy(messages = cleaned, errorMessage = null, lastFailedPrompt = null)
        }
        sendMessage(customPrompt = failedPrompt)
    }

    fun startNewChat() {
        _uiState.update {
            it.copy(
                currentSessionId = null,
                messages = emptyList(),
                errorMessage = null,
                lastFailedPrompt = null,
                isLoadingMessages = false
            )
        }
    }

    fun selectSession(sessionId: String) {
        if (sessionId == _uiState.value.currentSessionId && _uiState.value.messages.isNotEmpty()) {
            return
        }
        val userId = _uiState.value.userId
        _uiState.update {
            it.copy(
                currentSessionId = sessionId,
                isLoadingMessages = true,
                errorMessage = null,
                lastFailedPrompt = null
            )
        }
        viewModelScope.launch {
            hoshinaRepository.getSessionMessages(userId = userId, sessionId = sessionId).collect { result ->
                when (result) {
                    is ResultWrapper.Success -> {
                        val loadedMessages = result.payload.orEmpty()
                        _uiState.update {
                            it.copy(
                                messages = loadedMessages,
                                isLoadingMessages = false
                            )
                        }
                        loadedMessages
                            .filter { it.recommendedAnimeIds.isNotEmpty() && it.recommendedAnimes.isEmpty() }
                            .forEach { enrichRecommendedAnimes(it.id, it.recommendedAnimeIds) }
                    }
                    is ResultWrapper.Empty -> {
                        _uiState.update {
                            it.copy(
                                messages = emptyList(),
                                isLoadingMessages = false
                            )
                        }
                    }
                    is ResultWrapper.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoadingMessages = false,
                                errorMessage = result.exception?.message ?: "Gagal memuat riwayat chat."
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        val userId = _uiState.value.userId
        viewModelScope.launch {
            hoshinaRepository.deleteSession(userId = userId, sessionId = sessionId).collect { result ->
                when (result) {
                    is ResultWrapper.Success -> {
                        val isDeletingCurrent = _uiState.value.currentSessionId == sessionId
                        _uiState.update { state ->
                            state.copy(
                                sessions = state.sessions.filterNot { it.sessionId == sessionId }
                            )
                        }
                        if (isDeletingCurrent) {
                            startNewChat()
                        }
                    }
                    is ResultWrapper.Error -> {
                        _uiState.update {
                            it.copy(
                                errorMessage = result.exception?.message ?: "Gagal menghapus sesi."
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun enrichRecommendedAnimes(messageId: String, animeIds: List<Int>) {
        viewModelScope.launch {
            val limitedIds = animeIds.distinct().take(15)
            for ((index, animeId) in limitedIds.withIndex()) {
                val cached = animePreviewCache[animeId]
                if (cached != null) {
                    appendRecommendedPreview(messageId, cached)
                    continue
                }
                if (index > 0) {
                    delay(250L)
                }
                animeDetailRepository.getAnimeDetailList(animeId).collect { result ->
                    if (result is ResultWrapper.Success) {
                        val anime = result.payload ?: return@collect
                        val preview = RecommendedAnimePreview(
                            id = anime.id,
                            title = anime.titleEnglish?.takeIf { it.isNotBlank() } ?: anime.title,
                            imageUrl = anime.images.jpg.largeImageUrl ?: anime.images.jpg.imageUrl,
                            score = anime.score,
                            type = anime.type,
                            episodes = anime.episodes
                        )
                        animePreviewCache[animeId] = preview
                        appendRecommendedPreview(messageId, preview)
                    }
                }
            }
        }
    }

    private fun appendRecommendedPreview(messageId: String, preview: RecommendedAnimePreview) {
        _uiState.update { state ->
            val updatedMessages = state.messages.map { msg ->
                if (msg.id == messageId && msg.recommendedAnimes.none { it.id == preview.id }) {
                    msg.copy(recommendedAnimes = msg.recommendedAnimes + preview)
                } else {
                    msg
                }
            }
            state.copy(messages = updatedMessages)
        }
    }
}
