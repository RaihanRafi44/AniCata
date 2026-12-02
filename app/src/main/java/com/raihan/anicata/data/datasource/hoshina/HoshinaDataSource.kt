package com.raihan.anicata.data.datasource.hoshina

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
import retrofit2.HttpException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

interface HoshinaDataSource {
    suspend fun checkHealth(): Boolean

    suspend fun sendMessage(
        userId: String,
        sessionId: String,
        message: String
    ): HoshinaChatReply

    suspend fun getSessions(userId: String, limit: Int = 20): List<HoshinaSession>

    suspend fun getSessionMessages(
        userId: String,
        sessionId: String,
        limit: Int = 50
    ): List<ChatMessage>

    suspend fun deleteSession(userId: String, sessionId: String): Boolean
}

class HoshinaGeminiDataSource(
    private val geminiApiService: GeminiApiService,
    private val toolExecutor: HoshinaTenraiToolExecutor,
    private val apiKey: String = BuildConfig.GEMINI_API_KEY.trim(),
    private val primaryModel: String = BuildConfig.GEMINI_MODEL.trim().ifEmpty { DEFAULT_MODEL },
    private val gson: Gson = Gson()
) : HoshinaDataSource {

    private data class StoredSession(
        val title: String,
        var updatedAtMillis: Long,
        var updatedAtIso: String,
        val messages: MutableList<ChatMessage> = mutableListOf(),
        val animeCatalog: MutableMap<Int, FetchedAnimeRef> = mutableMapOf()
    )

    // Penyimpanan sesi sementara di memori (cloud Firestore akan ditambahkan pada tahap berikutnya).
    private val sessionLock = Any()
    private val memorySessions = ConcurrentHashMap<String, MutableMap<String, StoredSession>>()

    override suspend fun checkHealth(): Boolean {
        return isApiKeyValid(apiKey)
    }

    override suspend fun sendMessage(
        userId: String,
        sessionId: String,
        message: String
    ): HoshinaChatReply {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val cleanSessionId = sessionId.trim().ifEmpty { "default" }
        val cleanMessage = message.trim()

        if (cleanMessage.isEmpty()) {
            throw IllegalArgumentException("Pesan tidak boleh kosong.")
        }
        if (!isApiKeyValid(apiKey)) {
            throw IllegalStateException(
                "GEMINI_API_KEY belum diatur dengan API key yang valid di file secrets.properties."
            )
        }

        val history = getRecentMessages(cleanUserId, cleanSessionId, HISTORY_CONTEXT_LIMIT)
        val initialContents = buildInitialContents(message = cleanMessage, history = history)
        val functionDeclarations = toolExecutor.buildFunctionDeclarations()

        var lastRetryableException: Exception? = null
        var replyText = ""
        val fetchedAnimes = mutableListOf<FetchedAnimeRef>()
        var succeeded = false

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
            throw cause ?: IllegalStateException("Failed to connect to the Gemini model.")
        }

        val rawReply = replyText.trim()
        val parsedTag = parseRecommendedTag(rawReply)
        val finalReply = parsedTag.cleanReply.ifEmpty {
            "Sorry, Hoshina is unable to process your request right now. " +
                    "Please try asking again about an anime or manga you're interested in!"
        }

        val sessionCatalogSnapshot = getSessionCatalogSnapshot(cleanUserId, cleanSessionId)
        val knownCatalogById = LinkedHashMap<Int, FetchedAnimeRef>().apply {
            putAll(sessionCatalogSnapshot)
            fetchedAnimes.forEach { put(it.id, it) }
        }

        val recommendedAnimeIds = resolveRecommendedAnimeIds(
            parsedTag = parsedTag,
            fetchedAnimesThisTurn = fetchedAnimes,
            knownCatalogById = knownCatalogById,
            cleanReply = finalReply
        )
        val recommendedAnimes = recommendedAnimeIds.mapNotNull { knownCatalogById[it]?.preview }

        saveConversationTurn(
            userId = cleanUserId,
            sessionId = cleanSessionId,
            userMessage = cleanMessage,
            modelReply = finalReply,
            recommendedAnimeIds = recommendedAnimeIds,
            recommendedAnimes = recommendedAnimes,
            fetchedAnimes = fetchedAnimes
        )

        return HoshinaChatReply(
            reply = finalReply,
            recommendedAnimeIds = recommendedAnimeIds,
            sessionId = cleanSessionId,
            recommendedAnimes = recommendedAnimes
        )
    }

    override suspend fun getSessions(userId: String, limit: Int): List<HoshinaSession> {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val safeLimit = limit.coerceIn(1, 50)
        synchronized(sessionLock) {
            val userSessions = memorySessions[cleanUserId].orEmpty()
            return userSessions.entries
                .sortedByDescending { it.value.updatedAtMillis }
                .take(safeLimit)
                .map { (sid, session) ->
                    HoshinaSession(
                        sessionId = sid,
                        title = session.title,
                        updatedAt = session.updatedAtIso
                    )
                }
        }
    }

    override suspend fun getSessionMessages(
        userId: String,
        sessionId: String,
        limit: Int
    ): List<ChatMessage> {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return emptyList()
        return getRecentMessages(cleanUserId, cleanSessionId, limit.coerceIn(1, 100))
    }

    override suspend fun deleteSession(userId: String, sessionId: String): Boolean {
        val cleanUserId = userId.trim().ifEmpty { "guest" }
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return false
        synchronized(sessionLock) {
            val userSessions = memorySessions[cleanUserId] ?: return false
            return userSessions.remove(cleanSessionId) != null
        }
    }

    private suspend fun runConversationWithModel(
        model: String,
        initialContents: JsonArray,
        functionDeclarations: JsonArray,
        fetchedAnimes: MutableList<FetchedAnimeRef>
    ): String {
        val workingContents = initialContents.deepCopy()

        for (round in 0 until MAX_TOOL_ROUNDS) {
            val requestBody = buildGenerateContentRequest(
                contents = workingContents,
                functionDeclarations = functionDeclarations
            )
            val response = geminiApiService.generateContent(
                model = model,
                apiKey = apiKey,
                request = requestBody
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

            val functionResponseParts = JsonArray()
            for (call in functionCalls) {
                val toolResult = toolExecutor.execute(call.name, call.args)
                fetchedAnimes.addAll(toolResult.fetchedAnimes)

                val functionResponseObj = JsonObject().apply {
                    addProperty("name", call.name)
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

    private fun buildGenerateContentRequest(
        contents: JsonArray,
        functionDeclarations: JsonArray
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

    private fun getSessionCatalogSnapshot(userId: String, sessionId: String): Map<Int, FetchedAnimeRef> {
        synchronized(sessionLock) {
            return memorySessions[userId]?.get(sessionId)?.animeCatalog?.toMap().orEmpty()
        }
    }

    private fun getRecentMessages(
        userId: String,
        sessionId: String,
        limit: Int
    ): List<ChatMessage> {
        synchronized(sessionLock) {
            val session = memorySessions[userId]?.get(sessionId) ?: return emptyList()
            return session.messages.takeLast(limit)
        }
    }

    private fun saveConversationTurn(
        userId: String,
        sessionId: String,
        userMessage: String,
        modelReply: String,
        recommendedAnimeIds: List<Int>,
        recommendedAnimes: List<RecommendedAnimePreview>,
        fetchedAnimes: List<FetchedAnimeRef>
    ) {
        val nowMillis = System.currentTimeMillis()
        val nowIso = Instant.ofEpochMilli(nowMillis).toString()

        synchronized(sessionLock) {
            val userSessions = memorySessions.getOrPut(userId) { mutableMapOf() }
            val session = userSessions.getOrPut(sessionId) {
                StoredSession(
                    title = deriveSessionTitle(userMessage),
                    updatedAtMillis = nowMillis,
                    updatedAtIso = nowIso
                )
            }
            session.updatedAtMillis = nowMillis
            session.updatedAtIso = nowIso
            fetchedAnimes.forEach { session.animeCatalog[it.id] = it }

            session.messages.add(
                ChatMessage(
                    id = "user_${UUID.randomUUID()}",
                    role = ChatRole.USER,
                    text = userMessage,
                    timestamp = nowIso
                )
            )
            session.messages.add(
                ChatMessage(
                    id = "model_${UUID.randomUUID()}",
                    role = ChatRole.MODEL,
                    text = modelReply,
                    timestamp = nowIso,
                    recommendedAnimeIds = recommendedAnimeIds,
                    recommendedAnimes = recommendedAnimes
                )
            )
        }
    }

    private fun deriveSessionTitle(message: String, maxLength: Int = 50): String {
        val cleaned = message.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return "Percakapan Baru"
        if (cleaned.length <= maxLength) return cleaned
        return cleaned.take(maxLength - 3).trimEnd() + "..."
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
        private const val DEFAULT_MODEL = "gemini-3.8-flash"
        private const val HISTORY_CONTEXT_LIMIT = 10
        private const val MAX_TOOL_ROUNDS = 8
        private const val MAX_RECOMMENDATIONS = 10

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
                    "Your job is to answer user questions about anime and manga, as well as provide relevant recommendations " +
                    "based on data from the Tenrai catalog. " +
                    "LANGUAGE RULE: Always reply in the exact same language as the user's LATEST message, using a casual, friendly, and informative tone " +
                    "(for example, reply in Indonesian if the user's latest message is in Indonesian, or in English if the user's latest message is in English). " +
                    "If the user switches languages mid-conversation, immediately switch your reply language to match their latest message. " +
                    "If users ask about topics unrelated to anime or manga, politely guide the conversation back to anime or manga in their language. " +
                    "IMPORTANT RECOMMENDATION RULES: " +
                    "1) Every anime title you recommend or discuss MUST first be retrieved using a Tenrai catalog function " +
                    "(search_anime, get_seasonal_anime, or get_top_anime) to ensure its ID and data are accurate. " +
                    "If you want to suggest a specific title based on your own knowledge, call search_anime for that title first. " +
                    "2) Only recommend anime titles that actually appear in the Tenrai function results within the current conversation. " +
                    "3) At the very end of your response, if you mention or recommend any anime from Tenrai results, " +
                    "you MUST include a tag in exactly this format: [RECOMMENDED_ANIME_IDS: id1, id2, id3] " +
                    "Fill it ONLY with the numeric IDs of anime you actually recommend in the current response, in the order they are mentioned " +
                    "(do not include manga IDs or IDs of other anime from search results that you do not recommend in your response). " +
                    "If no anime is recommended, do not include any IDs."

    }
}
