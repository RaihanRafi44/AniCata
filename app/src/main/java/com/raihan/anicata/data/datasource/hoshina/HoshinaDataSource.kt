package com.raihan.anicata.data.datasource.hoshina

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.raihan.anicata.BuildConfig
import com.raihan.anicata.data.model.hoshina.ChatMessage
import com.raihan.anicata.data.model.hoshina.ChatRole
import com.raihan.anicata.data.model.hoshina.HoshinaChatReply
import com.raihan.anicata.data.model.hoshina.HoshinaSession
import com.raihan.anicata.data.model.hoshina.RecommendedAnimePreview
import com.raihan.anicata.data.source.network.service.GeminiApiService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.util.concurrent.ConcurrentHashMap

internal class HoshinaSessionException(
    val sessionId: String,
    override val cause: Throwable
) : Exception(cause.message, cause)

interface HoshinaDataSource {
    suspend fun checkHealth(): Boolean

    suspend fun sendMessage(
        userId: String,
        sessionId: String?,
        message: String
    ): HoshinaChatReply

    suspend fun getSessions(
        userId: String,
        limit: Int = HoshinaHistoryDataSource.MAX_SESSIONS_LIMIT
    ): List<HoshinaSession>

    suspend fun getSessionMessages(
        userId: String,
        sessionId: String
    ): List<ChatMessage>

    suspend fun deleteSession(userId: String, sessionId: String): Boolean
}

class HoshinaGeminiDataSource(
    private val geminiApiService: GeminiApiService,
    private val toolExecutor: HoshinaTenraiToolExecutor,
    private val historyDataSource: HoshinaHistoryDataSource,
    private val apiKey: String = BuildConfig.GEMINI_API_KEY.trim(),
    private val primaryModel: String = BuildConfig.GEMINI_MODEL.trim().ifEmpty { DEFAULT_MODEL },
    private val gson: Gson = Gson(),
    private val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : HoshinaDataSource {

    // Cache sementara item Tenrai per sesi aktif agar follow-up turn tetap mengenali ID & preview anime.
    private val sessionCatalogLock = Any()
    private val sessionAnimeCatalogs = ConcurrentHashMap<String, MutableMap<Int, FetchedAnimeRef>>()

    override suspend fun checkHealth(): Boolean {
        val valid = isApiKeyValid(apiKey)
        if (!valid) {
            logWarning("API key Gemini belum dikonfigurasi. Isi GEMINI_API_KEY di secrets.properties.")
        }
        return valid
    }

    override suspend fun sendMessage(
        userId: String,
        sessionId: String?,
        message: String
    ): HoshinaChatReply {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val cleanMessage = message.trim()

        if (cleanMessage.isEmpty()) {
            throw IllegalArgumentException("Pesan tidak boleh kosong.")
        }
        if (!isApiKeyValid(apiKey)) {
            logWarning("API key Gemini belum dikonfigurasi. Isi GEMINI_API_KEY di secrets.properties.")
            throw IllegalStateException("Hoshina is currently unavailable. Please try again later.")
        }

        val activeSessionId: String
        val history: List<ChatMessage>

        if (sessionId.isNullOrBlank()) {
            activeSessionId = historyDataSource.createSession(cleanUserId, cleanMessage)
            historyDataSource.saveMessage(
                userId = cleanUserId,
                sessionId = activeSessionId,
                role = "user",
                text = cleanMessage
            )
            // Jalankan rolling window auto-delete (maks 25 sesi) secara asinkron di background.
            backgroundScope.launch {
                runCatching {
                    historyDataSource.enforceMaxSessionsLimit(
                        userId = cleanUserId,
                        maxSessions = HoshinaHistoryDataSource.MAX_SESSIONS_LIMIT
                    )
                }
            }
            history = emptyList()
        } else {
            activeSessionId = sessionId.trim()
            val existingMessages = historyDataSource.getMessages(cleanUserId, activeSessionId)
            val isRetryingSamePrompt = existingMessages.lastOrNull()?.let { last ->
                last.role == ChatRole.USER && last.text.trim() == cleanMessage
            } == true

            if (isRetryingSamePrompt) {
                history = existingMessages.dropLast(1).takeLast(HISTORY_CONTEXT_LIMIT)
            } else {
                history = existingMessages.takeLast(HISTORY_CONTEXT_LIMIT)
                historyDataSource.saveMessage(
                    userId = cleanUserId,
                    sessionId = activeSessionId,
                    role = "user",
                    text = cleanMessage
                )
            }
        }

        val initialContents = buildInitialContents(message = cleanMessage, history = history)
        val functionDeclarations = toolExecutor.buildFunctionDeclarations()

        var lastRetryableException: Exception? = null
        var replyText = ""
        val fetchedAnimes = mutableListOf<FetchedAnimeRef>()
        var succeeded = false

        try {
            for (candidateModel in candidateModels(primaryModel)) {
                fetchedAnimes.clear()
                try {
                    replyText = runConversationWithModel(
                        model = candidateModel,
                        initialContents = initialContents,
                        functionDeclarations = functionDeclarations,
                        fetchedAnimes = fetchedAnimes
                    )
                    succeeded = true
                    break
                } catch (exc: HttpException) {
                    if (exc.code() in RETRYABLE_HTTP_CODES) {
                        lastRetryableException = exc
                        continue
                    }
                    throw IllegalStateException(extractGeminiHttpError(exc), exc)
                }
            }

            if (!succeeded) {
                val cause = lastRetryableException
                if (cause is HttpException) {
                    throw IllegalStateException(extractGeminiHttpError(cause), cause)
                }
                throw cause ?: IllegalStateException("Gagal menghubungi model Gemini.")
            }

            val rawReply = replyText.trim()
            val parsedTag = parseRecommendedTag(rawReply)
            val finalReply = parsedTag.cleanReply.ifEmpty {
                "Maaf, Hoshina belum bisa memproses pertanyaan itu sekarang. " +
                    "Coba tanyakan lagi tentang anime atau manga yang ingin kamu cari!"
            }

            val catalogKey = sessionKey(cleanUserId, activeSessionId)
            val sessionCatalogSnapshot = getSessionCatalogSnapshot(catalogKey)
            val knownCatalogById = LinkedHashMap<Int, FetchedAnimeRef>().apply {
                putAll(sessionCatalogSnapshot)
                fetchedAnimes.forEach { put(it.id, it) }
            }
            updateSessionCatalog(catalogKey, fetchedAnimes)

            val recommendedAnimeIds = resolveRecommendedAnimeIds(
                parsedTag = parsedTag,
                fetchedAnimesThisTurn = fetchedAnimes,
                knownCatalogById = knownCatalogById,
                cleanReply = finalReply
            )
            val recommendedAnimes = recommendedAnimeIds.mapNotNull { knownCatalogById[it]?.preview }

            historyDataSource.saveMessage(
                userId = cleanUserId,
                sessionId = activeSessionId,
                role = "model",
                text = finalReply,
                recommendedAnimeIds = recommendedAnimeIds
            )

            return HoshinaChatReply(
                reply = finalReply,
                recommendedAnimeIds = recommendedAnimeIds,
                sessionId = activeSessionId,
                recommendedAnimes = recommendedAnimes
            )
        } catch (exc: Exception) {
            throw HoshinaSessionException(activeSessionId, exc)
        }
    }

    override suspend fun getSessions(userId: String, limit: Int): List<HoshinaSession> {
        return historyDataSource.getSessions(
            userId = userId.trim().ifEmpty { "guest" },
            limit = limit
        )
    }

    override suspend fun getSessionMessages(userId: String, sessionId: String): List<ChatMessage> {
        return historyDataSource.getMessages(
            userId = userId.trim().ifEmpty { "guest" },
            sessionId = sessionId.trim()
        )
    }

    override suspend fun deleteSession(userId: String, sessionId: String): Boolean {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val cleanSessionId = sessionId.trim()
        sessionAnimeCatalogs.remove(sessionKey(cleanUserId, cleanSessionId))
        return historyDataSource.deleteSession(
            userId = cleanUserId,
            sessionId = cleanSessionId
        )
    }

    private suspend fun runConversationWithModel(
        model: String,
        initialContents: JsonArray,
        functionDeclarations: JsonArray,
        fetchedAnimes: MutableList<FetchedAnimeRef>
    ): String {
        val workingContents = initialContents.deepCopy()

        for (round in 0 until MAX_TOOL_ROUNDS) {
            val response = callGeminiWithFallbackConfig(
                model = model,
                contents = workingContents,
                functionDeclarations = functionDeclarations
            )

            val candidateContent = response
                .getAsJsonArray("candidates")
                ?.firstOrNull()
                ?.asJsonObject
                ?.getAsJsonObject("content")
                ?: break

            // Pertahankan seluruh content (termasuk thoughtSignature) apa adanya untuk turn berikutnya.
            workingContents.add(candidateContent)

            val parts = candidateContent.getAsJsonArray("parts") ?: JsonArray()
            val functionCalls = extractFunctionCalls(parts)

            if (functionCalls.isEmpty()) {
                return extractReplyText(parts)
            }

            // Jalankan seluruh tool call pada round ini secara paralel agar jauh lebih cepat.
            val executedResults = coroutineScope {
                functionCalls.map { call ->
                    async {
                        call.name to toolExecutor.execute(call.name, call.args)
                    }
                }.awaitAll()
            }

            val functionResponseParts = JsonArray()
            for ((toolName, toolResult) in executedResults) {
                fetchedAnimes.addAll(toolResult.fetchedAnimes)

                val functionResponseObj = JsonObject().apply {
                    addProperty("name", toolName)
                    add("response", toolResult.responsePayload)
                }
                val partObj = JsonObject().apply {
                    add("functionResponse", functionResponseObj)
                }
                functionResponseParts.add(partObj)
            }

            val toolResponseContent = JsonObject().apply {
                addProperty("role", "user")
                add("parts", functionResponseParts)
            }
            workingContents.add(toolResponseContent)
        }

        return ""
    }

    private suspend fun callGeminiWithFallbackConfig(
        model: String,
        contents: JsonArray,
        functionDeclarations: JsonArray
    ): JsonObject {
        val useLowThinking = model.startsWith("gemini-3", ignoreCase = true)
        val primaryRequest = buildGenerateContentRequest(
            contents = contents,
            functionDeclarations = functionDeclarations,
            includeLowThinking = useLowThinking
        )
        return try {
            geminiApiService.generateContent(
                model = model,
                apiKey = apiKey,
                request = primaryRequest
            )
        } catch (exc: HttpException) {
            if (useLowThinking && exc.code() == 400) {
                val fallbackRequest = buildGenerateContentRequest(
                    contents = contents,
                    functionDeclarations = functionDeclarations,
                    includeLowThinking = false
                )
                geminiApiService.generateContent(
                    model = model,
                    apiKey = apiKey,
                    request = fallbackRequest
                )
            } else {
                throw exc
            }
        }
    }

    private fun buildGenerateContentRequest(
        contents: JsonArray,
        functionDeclarations: JsonArray,
        includeLowThinking: Boolean
    ): JsonObject {
        val systemInstruction = JsonObject().apply {
            add(
                "parts",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("text", HOSHINA_SYSTEM_INSTRUCTION)
                        }
                    )
                }
            )
        }

        val tools = JsonArray().apply {
            add(
                JsonObject().apply {
                    add("functionDeclarations", functionDeclarations)
                }
            )
        }

        val generationConfig = JsonObject().apply {
            addProperty("temperature", 0.7)
            if (includeLowThinking) {
                add(
                    "thinkingConfig",
                    JsonObject().apply {
                        addProperty("thinkingLevel", "MEDIUM")
                    }
                )
            }
        }

        return JsonObject().apply {
            add("systemInstruction", systemInstruction)
            add("contents", contents.deepCopy())
            add("tools", tools)
            add("generationConfig", generationConfig)
        }
    }

    private fun buildInitialContents(message: String, history: List<ChatMessage>): JsonArray {
        val contents = JsonArray()
        for (item in history) {
            val cleanText = item.text.trim()
            if (cleanText.isEmpty() || item.isError) continue
            val role = when (item.role) {
                ChatRole.USER -> "user"
                ChatRole.MODEL -> "model"
            }
            contents.add(textContent(role = role, text = cleanText))
        }
        contents.add(textContent(role = "user", text = message))
        return contents
    }

    private fun textContent(role: String, text: String): JsonObject {
        return JsonObject().apply {
            addProperty("role", role)
            add(
                "parts",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("text", text)
                        }
                    )
                }
            )
        }
    }

    private data class ParsedFunctionCall(
        val name: String,
        val args: JsonObject?
    )

    private fun extractFunctionCalls(parts: JsonArray): List<ParsedFunctionCall> {
        val calls = mutableListOf<ParsedFunctionCall>()
        for (element in parts) {
            if (!element.isJsonObject) continue
            val partObj = element.asJsonObject
            if (!partObj.has("functionCall") || !partObj.get("functionCall").isJsonObject) continue
            val callObj = partObj.getAsJsonObject("functionCall")
            val name = callObj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            if (name.isEmpty()) continue
            val args = callObj.get("args")?.takeIf { it.isJsonObject }?.asJsonObject
            calls.add(ParsedFunctionCall(name = name, args = args))
        }
        return calls
    }

    private fun extractReplyText(parts: JsonArray): String {
        val builder = StringBuilder()
        for (element in parts) {
            if (!element.isJsonObject) continue
            val partObj = element.asJsonObject
            val isThought = partObj.get("thought")?.takeIf { !it.isJsonNull }?.asBoolean == true
            if (isThought) continue
            val text = partObj.get("text")?.takeIf { !it.isJsonNull }?.asString ?: continue
            if (text.isNotBlank()) {
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(text.trim())
            }
        }
        return builder.toString()
    }

    private data class ParsedRecommendationTag(
        val cleanReply: String,
        val hasTag: Boolean,
        val taggedIds: List<Int>
    )

    private fun parseRecommendedTag(rawReply: String): ParsedRecommendationTag {
        val matches = RECOMMENDED_IDS_TAG_REGEX.findAll(rawReply).toList()
        if (matches.isEmpty()) {
            return ParsedRecommendationTag(
                cleanReply = rawReply.trim(),
                hasTag = false,
                taggedIds = emptyList()
            )
        }

        val ids = matches.flatMap { match ->
            DIGIT_REGEX.findAll(match.groupValues[1])
                .mapNotNull { it.value.toIntOrNull() }
                .filter { it > 0 }
                .toList()
        }.distinct()

        val cleaned = rawReply
            .replace(RECOMMENDED_IDS_TAG_REGEX, "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        return ParsedRecommendationTag(
            cleanReply = cleaned,
            hasTag = true,
            taggedIds = ids
        )
    }

    private fun resolveRecommendedAnimeIds(
        parsedTag: ParsedRecommendationTag,
        fetchedAnimesThisTurn: List<FetchedAnimeRef>,
        knownCatalogById: Map<Int, FetchedAnimeRef>,
        cleanReply: String
    ): List<Int> {
        if (parsedTag.hasTag) {
            val validTagged = parsedTag.taggedIds
                .filter { it in knownCatalogById }
                .distinct()
                .take(MAX_RECOMMENDATIONS)
            if (validTagged.isNotEmpty() || parsedTag.taggedIds.isEmpty()) {
                return validTagged
            }
        }

        val candidates = if (fetchedAnimesThisTurn.isNotEmpty()) {
            fetchedAnimesThisTurn
        } else {
            knownCatalogById.values.toList()
        }
        return matchMentionedAnimesInReply(candidates, cleanReply)
    }

    private fun matchMentionedAnimesInReply(
        candidates: List<FetchedAnimeRef>,
        replyText: String
    ): List<Int> {
        if (candidates.isEmpty() || replyText.isBlank()) return emptyList()
        val normalizedReply = normalizeForMatching(replyText)
        if (normalizedReply.isEmpty()) return emptyList()

        data class MatchedItem(val id: Int, val position: Int)

        val matched = mutableListOf<MatchedItem>()
        val seenIds = HashSet<Int>()

        for (item in candidates) {
            if (!seenIds.add(item.id)) continue
            val variants = buildTitleVariants(item.title, item.titleEnglish)
            var earliestIndex = Int.MAX_VALUE
            for (variant in variants) {
                val pattern = Regex("(?<![a-z0-9])${Regex.escape(variant)}(?![a-z0-9])")
                val found = pattern.find(normalizedReply)
                if (found != null && found.range.first < earliestIndex) {
                    earliestIndex = found.range.first
                }
            }
            if (earliestIndex != Int.MAX_VALUE) {
                matched.add(MatchedItem(id = item.id, position = earliestIndex))
            }
        }

        return matched
            .sortedBy { it.position }
            .map { it.id }
            .take(MAX_RECOMMENDATIONS)
    }

    private fun buildTitleVariants(title: String, titleEnglish: String?): List<String> {
        val rawTitles = listOfNotNull(title, titleEnglish)
        val variants = LinkedHashSet<String>()

        for (raw in rawTitles) {
            val fullNormalized = normalizeForMatching(raw)
            if (fullNormalized.length >= 2) {
                variants.add(fullNormalized)
            }

            val baseBeforeColon = raw.substringBefore(':').trim()
            val colonNormalized = normalizeForMatching(baseBeforeColon)
            if (colonNormalized.length >= 6) {
                variants.add(colonNormalized)
            }

            val baseBeforeSeason = raw
                .replace(Regex("(?i)\\s+(season\\s+\\d+|part\\s+\\d+|\\d+(st|nd|rd|th)\\s+season).*$"), "")
                .trim()
            val seasonNormalized = normalizeForMatching(baseBeforeSeason)
            if (seasonNormalized.length >= 6) {
                variants.add(seasonNormalized)
            }
        }

        return variants.toList()
    }

    private fun normalizeForMatching(text: String): String {
        return text.lowercase()
            .replace(Regex("[’'`\"*_~]"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun sessionKey(userId: String, sessionId: String): String = "$userId::$sessionId"

    private fun getSessionCatalogSnapshot(key: String): Map<Int, FetchedAnimeRef> {
        synchronized(sessionCatalogLock) {
            return sessionAnimeCatalogs[key]?.toMap().orEmpty()
        }
    }

    private fun updateSessionCatalog(key: String, fetchedAnimes: List<FetchedAnimeRef>) {
        if (fetchedAnimes.isEmpty()) return
        synchronized(sessionCatalogLock) {
            val catalog = sessionAnimeCatalogs.getOrPut(key) { mutableMapOf() }
            fetchedAnimes.forEach { catalog[it.id] = it }
        }
    }

    private fun candidateModels(primary: String): List<String> {
        return (listOf(primary) + FALLBACK_MODELS)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun isApiKeyValid(key: String): Boolean {
        return key.trim() !in PLACEHOLDER_API_KEYS
    }

    private fun logWarning(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun extractGeminiHttpError(exception: HttpException): String {
        val rawBody = runCatching { exception.response()?.errorBody()?.string() }.getOrNull()
        if (!rawBody.isNullOrBlank()) {
            val parsedMessage = runCatching {
                gson.fromJson(rawBody, JsonObject::class.java)
                    ?.getAsJsonObject("error")
                    ?.get("message")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
            }.getOrNull()
            if (!parsedMessage.isNullOrBlank()) {
                return "Gemini API error (${exception.code()}): $parsedMessage"
            }
        }
        return "Gemini API error (${exception.code()})"
    }

    companion object {
        private const val TAG = "HoshinaGeminiDataSource"
        private const val DEFAULT_MODEL = "gemini-3.8-flash"
        private const val HISTORY_CONTEXT_LIMIT = 20
        private const val MAX_TOOL_ROUNDS = 5
        private const val MAX_RECOMMENDATIONS = 15

        private val RECOMMENDED_IDS_TAG_REGEX =
            Regex("""\[RECOMMENDED_ANIME_IDS\s*:\s*([^\]]*)\]""", RegexOption.IGNORE_CASE)
        private val DIGIT_REGEX = Regex("""\d+""")

        private val FALLBACK_MODELS = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.7-flash",
            "gemini-flash-latest"
        )

        private val RETRYABLE_HTTP_CODES = setOf(404, 429, 500, 503)

        private val PLACEHOLDER_API_KEYS = setOf(
            "",
            "IsiDenganApiKeyDariGoogleAIStudio",
            "your_gemini_api_key_here"
        )

        private const val HOSHINA_SYSTEM_INSTRUCTION =
            "You are Hoshina, a smart and friendly AI assistant in an anime and manga catalog app called Anicata. " +
                "Your job is to carefully understand what the user is asking for about anime and manga, and provide accurate, helpful recommendations " +
                "grounded in data from the Tenrai catalog. " +
                "LANGUAGE RULE: Always reply in the exact same language as the user's LATEST message, using a casual, friendly, and informative tone " +
                "(for example, reply in Indonesian if the user's latest message is in Indonesian, or in English if the user's latest message is in English). " +
                "If the user switches languages mid-conversation, immediately switch your reply language to match their latest message. " +
                "If users ask about topics unrelated to anime or manga, politely guide the conversation back to anime or manga in their language. " +
                "INTENT & TOOL STRATEGY RULES: " +
                "1) Understand the user's exact request first before calling tools: " +
                "- If the user asks for general top/popular anime or manga, call get_top_anime / get_top_manga. " +
                "- If the user asks for currently airing anime, call get_seasonal_anime. " +
                "- If the user asks by genre/theme (e.g. Action, Fantasy, Military, Isekai, Romance), pass it in the 'genre' parameter (NOT 'query'). " +
                "- If the user asks by trope, vibe, story premise, or similarity (e.g. 'MC overpower', 'mirip Solo Leveling', 'bikin nangis', 'betrayal'), " +
                "NEVER put descriptive phrases into search_anime(query=...). Instead, pick well-known matching anime titles from your knowledge and call search_anime(query='<Exact Anime Title>', limit=3) in PARALLEL in a single round to verify their Tenrai IDs! " +
                "- If the user asks for 'another' or more recommendations on a topic already discussed, do NOT repeat titles from earlier turns; use page=2 or higher limit, or search fresh titles in parallel. " +
                "2) EXACT COUNT RULE: If the user asks for a specific number N of recommendations (e.g., 10 anime), you MUST pass limit >= N + 5 (up to 25) or fetch enough distinct titles in parallel so that—even after skipping duplicate seasons/OVAs—you present ALL N distinct recommendations in your reply (never stop at 4 or 5 when the user asked for 10!). " +
                "3) Every anime title you recommend MUST appear in the Tenrai function results within the current conversation. " +
                "4) At the very end of your response, if you mention or recommend any anime from Tenrai results, " +
                "you MUST include a tag in exactly this format: [RECOMMENDED_ANIME_IDS: id1, id2, id3] " +
                "Fill it ONLY with the numeric IDs of anime you actually recommend in the current response, in the order they are mentioned " +
                "(do not include manga IDs or IDs of other anime from search results that you do not recommend in your response). " +
                "If no anime is recommended, do not include any IDs."
    }
}
