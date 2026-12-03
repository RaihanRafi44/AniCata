package com.raihan.anicata.data.datasource.hoshina

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.raihan.anicata.data.model.hoshina.RecommendedAnimePreview
import com.raihan.anicata.data.source.network.service.AniCataApiService
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

internal data class FetchedAnimeRef(
    val id: Int,
    val title: String,
    val titleEnglish: String?,
    val preview: RecommendedAnimePreview? = null
)

internal data class ToolExecutionResult(
    val responsePayload: JsonObject,
    val fetchedAnimes: List<FetchedAnimeRef> = emptyList()
)

private data class CatalogMediaItem(
    val id: Int?,
    val title: String,
    val titleEnglish: String?,
    val score: Double?,
    val type: String?,
    val status: String?,
    val genres: List<String>,
    val synopsis: String,
    val episodes: Int? = null,
    val year: Int? = null,
    val season: String? = null,
    val chapters: Int? = null,
    val volumes: Int? = null,
    val imageUrl: String? = null
)

class HoshinaTenraiToolExecutor(
    private val apiService: AniCataApiService
) {
    private val genreCache = ConcurrentHashMap<String, Map<String, Int>>()

    internal fun buildFunctionDeclarations(): JsonArray {
        return JsonArray().apply {
            add(
                functionDeclaration(
                    name = "search_anime",
                    description = "Mencari anime di katalog Tenrai API berdasarkan judul spesifik atau genre/tema. Gunakan 'query' HANYA untuk judul anime (jangan isi deskripsi/kalimat), atau gunakan 'genre' untuk pencarian kategori.",
                    properties = mapOf(
                        "query" to propertySchema("STRING", "Judul anime spesifik saja (misal 'Solo Leveling', '86', 'Frieren'). Kosongkan jika mencari berdasarkan genre."),
                        "genre" to propertySchema("STRING", "Genre atau tema anime dalam bahasa Inggris, misalnya 'Action', 'Fantasy', 'Military', 'Isekai', 'Romance'."),
                        "limit" to propertySchema("INTEGER", "Jumlah maksimal anime yang dikembalikan (1 sampai 25, default 10). Set minimal sama dengan jumlah rekomendasi yang diminta user."),
                        "page" to propertySchema("INTEGER", "Halaman hasil (default 1, gunakan 2 atau lebih jika user meminta rekomendasi lain yang belum disebut).")
                    )
                )
            )
            add(
                functionDeclaration(
                    name = "get_seasonal_anime",
                    description = "Mengambil daftar anime yang sedang tayang musim ini (current season) dari katalog Tenrai API.",
                    properties = mapOf(
                        "limit" to propertySchema("INTEGER", "Jumlah maksimal anime yang dikembalikan (1 sampai 25, default 10).")
                    )
                )
            )
            add(
                functionDeclaration(
                    name = "get_top_anime",
                    description = "Mengambil daftar anime dengan rating atau popularitas tertinggi dari Tenrai API.",
                    properties = mapOf(
                        "limit" to propertySchema("INTEGER", "Jumlah maksimal anime yang dikembalikan (1 sampai 25, default 10)."),
                        "filter_by" to propertySchema("STRING", "Filter opsional ('airing', 'upcoming', 'bypopularity', 'favorite').")
                    )
                )
            )
            add(
                functionDeclaration(
                    name = "search_manga",
                    description = "Mencari manga di katalog Tenrai API berdasarkan judul spesifik atau genre/tema.",
                    properties = mapOf(
                        "query" to propertySchema("STRING", "Judul manga spesifik saja. Kosongkan jika hanya mencari berdasarkan genre."),
                        "genre" to propertySchema("STRING", "Genre atau tema manga dalam bahasa Inggris, misalnya 'Action', 'Fantasy', 'Military', 'Romance'."),
                        "limit" to propertySchema("INTEGER", "Jumlah maksimal manga yang dikembalikan (1 sampai 25, default 10)."),
                        "page" to propertySchema("INTEGER", "Halaman hasil (default 1).")
                    )
                )
            )
            add(
                functionDeclaration(
                    name = "get_top_manga",
                    description = "Mengambil daftar manga dengan rating atau popularitas tertinggi dari Tenrai API.",
                    properties = mapOf(
                        "limit" to propertySchema("INTEGER", "Jumlah maksimal manga yang dikembalikan (1 sampai 25, default 10)."),
                        "filter_by" to propertySchema("STRING", "Filter opsional ('publishing', 'upcoming', 'bypopularity', 'favorite').")
                    )
                )
            )
        }
    }

    internal suspend fun execute(name: String, args: JsonObject?): ToolExecutionResult {
        return try {
            withTimeout(TOOL_TIMEOUT_MS) {
                when (name) {
                    "search_anime" -> executeSearchAnime(
                        query = args.optString("query"),
                        genre = args.optString("genre"),
                        limit = args.optInt("limit"),
                        page = args.optInt("page")
                    )
                    "get_seasonal_anime" -> executeGetSeasonalAnime(
                        limit = args.optInt("limit")
                    )
                    "get_top_anime" -> executeGetTopAnime(
                        limit = args.optInt("limit"),
                        filterBy = args.optString("filter_by")
                    )
                    "search_manga" -> executeSearchManga(
                        query = args.optString("query"),
                        genre = args.optString("genre"),
                        limit = args.optInt("limit"),
                        page = args.optInt("page")
                    )
                    "get_top_manga" -> executeGetTopManga(
                        limit = args.optInt("limit"),
                        filterBy = args.optString("filter_by")
                    )
                    else -> ToolExecutionResult(
                        responsePayload = errorJson("Fungsi '$name' tidak dikenal.")
                    )
                }
            }
        } catch (exc: Exception) {
            ToolExecutionResult(
                responsePayload = errorJson("Gagal mengambil data dari Tenrai API: ${exc.message ?: "kesalahan jaringan"}")
            )
        }
    }

    private suspend fun executeSearchAnime(
        query: String,
        genre: String,
        limit: Int?,
        page: Int?
    ): ToolExecutionResult {
        val clampedLimit = clampLimit(limit)
        val clampedPage = page?.coerceAtLeast(1)
        val cleanQuery = query.trim()
        val genreIds = resolveGenreIds(genre, mediaType = "anime")

        val resolvedQuery = when {
            cleanQuery.isNotEmpty() -> cleanQuery
            genreIds.isEmpty() && genre.trim().isNotEmpty() -> genre.trim()
            else -> null
        }

        val response = apiService.searchAnimeForHoshina(
            q = resolvedQuery,
            genres = genreIds.ifEmpty { null },
            limit = clampedLimit,
            sfw = true,
            orderBy = if (cleanQuery.isEmpty()) "score" else null,
            sort = if (cleanQuery.isEmpty()) "desc" else null,
            page = clampedPage
        )

        val items = response.data.orEmpty().map { item ->
            CatalogMediaItem(
                id = item.malId,
                title = item.title ?: item.titleEnglish ?: "Unknown Title",
                titleEnglish = item.titleEnglish,
                score = item.score,
                type = item.type,
                status = item.status,
                genres = item.genres.orEmpty().mapNotNull { it.name?.takeIf(String::isNotBlank) },
                synopsis = truncateText(item.synopsis),
                episodes = item.episodes,
                year = item.year,
                season = item.season,
                imageUrl = item.images?.jpg?.largeImageUrl ?: item.images?.jpg?.imageUrl
            )
        }
        return formatListResult(items, mediaType = "anime")
    }

    private suspend fun executeGetSeasonalAnime(limit: Int?): ToolExecutionResult {
        val clampedLimit = clampLimit(limit)
        val response = apiService.getSeasonNowForHoshina(limit = clampedLimit, sfw = true)
        val items = response.data.orEmpty().take(clampedLimit).map { item ->
            CatalogMediaItem(
                id = item.malId,
                title = item.title ?: item.titleEnglish ?: "Unknown Title",
                titleEnglish = item.titleEnglish,
                score = item.score,
                type = item.type,
                status = item.status,
                genres = item.genres.orEmpty().mapNotNull { it.name?.takeIf(String::isNotBlank) },
                synopsis = truncateText(item.synopsis),
                episodes = item.episodes,
                year = item.year,
                season = item.season,
                imageUrl = item.images?.jpg?.largeImageUrl ?: item.images?.jpg?.imageUrl
            )
        }
        return formatListResult(items, mediaType = "anime")
    }

    private suspend fun executeGetTopAnime(limit: Int?, filterBy: String): ToolExecutionResult {
        val clampedLimit = clampLimit(limit)
        val normalizedFilter = filterBy.trim().lowercase().takeIf { it in ALLOWED_ANIME_FILTERS }
        val response = apiService.getTopAnimeForHoshina(
            filter = normalizedFilter,
            limit = clampedLimit,
            sfw = true
        )
        val items = response.data.orEmpty().take(clampedLimit).map { item ->
            CatalogMediaItem(
                id = item.malId,
                title = item.title ?: item.titleEnglish ?: "Unknown Title",
                titleEnglish = item.titleEnglish,
                score = item.score,
                type = item.type,
                status = item.status,
                genres = item.genres.orEmpty().mapNotNull { it.name?.takeIf(String::isNotBlank) },
                synopsis = truncateText(item.synopsis),
                episodes = item.episodes,
                year = item.year,
                season = item.season,
                imageUrl = item.images?.jpg?.largeImageUrl ?: item.images?.jpg?.imageUrl
            )
        }
        return formatListResult(items, mediaType = "anime")
    }

    private suspend fun executeSearchManga(
        query: String,
        genre: String,
        limit: Int?,
        page: Int?
    ): ToolExecutionResult {
        val clampedLimit = clampLimit(limit)
        val clampedPage = page?.coerceAtLeast(1)
        val cleanQuery = query.trim()
        val genreIds = resolveGenreIds(genre, mediaType = "manga")

        val resolvedQuery = when {
            cleanQuery.isNotEmpty() -> cleanQuery
            genreIds.isEmpty() && genre.trim().isNotEmpty() -> genre.trim()
            else -> null
        }

        val response = apiService.searchMangaForHoshina(
            q = resolvedQuery,
            genres = genreIds.ifEmpty { null },
            limit = clampedLimit,
            sfw = true,
            orderBy = if (cleanQuery.isEmpty()) "score" else null,
            sort = if (cleanQuery.isEmpty()) "desc" else null,
            page = clampedPage
        )

        val items = response.data.orEmpty().map { item ->
            CatalogMediaItem(
                id = item.malId,
                title = item.title ?: item.titleEnglish ?: "Unknown Title",
                titleEnglish = item.titleEnglish,
                score = item.score,
                type = item.type,
                status = item.status,
                genres = item.genres.orEmpty().mapNotNull { it.name?.takeIf(String::isNotBlank) },
                synopsis = truncateText(item.synopsis),
                chapters = item.chapters,
                volumes = item.volumes
            )
        }
        return formatListResult(items, mediaType = "manga")
    }

    private suspend fun executeGetTopManga(limit: Int?, filterBy: String): ToolExecutionResult {
        val clampedLimit = clampLimit(limit)
        val normalizedFilter = filterBy.trim().lowercase().takeIf { it in ALLOWED_MANGA_FILTERS }
        val response = apiService.getTopMangaForHoshina(
            filter = normalizedFilter,
            limit = clampedLimit,
            sfw = true
        )
        val items = response.data.orEmpty().take(clampedLimit).map { item ->
            CatalogMediaItem(
                id = item.malId,
                title = item.title ?: item.titleEnglish ?: "Unknown Title",
                titleEnglish = item.titleEnglish,
                score = item.score,
                type = item.type,
                status = item.status,
                genres = item.genres.orEmpty().mapNotNull { it.name?.takeIf(String::isNotBlank) },
                synopsis = truncateText(item.synopsis),
                chapters = item.chapters,
                volumes = item.volumes
            )
        }
        return formatListResult(items, mediaType = "manga")
    }

    private suspend fun resolveGenreIds(genre: String, mediaType: String): String {
        if (genre.isBlank()) return ""
        val parts = genre.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val resolvedIds = LinkedHashSet<String>()
        var dynamicMap: Map<String, Int>? = null

        for (part in parts) {
            if (part.all { it.isDigit() }) {
                resolvedIds.add(part)
                continue
            }
            val lowered = part.lowercase()
            val commonId = COMMON_GENRE_IDS[lowered]
            if (commonId != null) {
                resolvedIds.add(commonId.toString())
                continue
            }
            if (dynamicMap == null) {
                dynamicMap = fetchGenreMap(mediaType)
            }
            dynamicMap[lowered]?.let { resolvedIds.add(it.toString()) }
        }
        return resolvedIds.joinToString(",")
    }

    private suspend fun fetchGenreMap(mediaType: String): Map<String, Int> {
        genreCache[mediaType]?.let { return it }

        val mapping = COMMON_GENRE_IDS.toMutableMap()
        val fetched = runCatching {
            if (mediaType == "manga") {
                apiService.getGenreManga("").data.orEmpty().map { it.name to it.malId }
            } else {
                apiService.getGenreAnime("").data.orEmpty().map { it.name to it.malId }
            }
        }.getOrDefault(emptyList())

        for ((name, malId) in fetched) {
            val cleanName = name?.trim()?.lowercase()
            if (!cleanName.isNullOrEmpty() && malId != null) {
                mapping[cleanName] = malId
            }
        }
        if (fetched.isNotEmpty()) {
            genreCache[mediaType] = mapping
        }
        return mapping
    }

    private fun formatListResult(items: List<CatalogMediaItem>, mediaType: String): ToolExecutionResult {
        if (items.isEmpty()) {
            val emptyObj = JsonObject().apply {
                addProperty("info", "Could not find $mediaType data in the Tenrai API.")
                add("items", JsonArray())
            }
            return ToolExecutionResult(responsePayload = emptyObj)
        }

        val itemsArray = JsonArray()
        val fetchedAnimes = mutableListOf<FetchedAnimeRef>()

        for (item in items) {
            itemsArray.add(item.toJsonObject(mediaType))
            if (mediaType == "anime" && item.id != null) {
                fetchedAnimes.add(
                    FetchedAnimeRef(
                        id = item.id,
                        title = item.title,
                        titleEnglish = item.titleEnglish,
                        preview = RecommendedAnimePreview(
                            id = item.id,
                            title = item.titleEnglish?.takeIf { it.isNotBlank() } ?: item.title,
                            imageUrl = item.imageUrl,
                            score = item.score,
                            type = item.type,
                            episodes = item.episodes
                        )
                    )
                )
            }
        }

        val resultObj = JsonObject().apply {
            addProperty("count", items.size)
            add("items", itemsArray)
        }
        return ToolExecutionResult(
            responsePayload = resultObj,
            fetchedAnimes = fetchedAnimes
        )
    }

    private fun CatalogMediaItem.toJsonObject(mediaType: String): JsonObject {
        return JsonObject().apply {
            addProperty("id", id?.toString().orEmpty())
            addProperty("title", title)
            if (!titleEnglish.isNullOrBlank() && titleEnglish != title) {
                addProperty("title_english", titleEnglish)
            }
            score?.let { addProperty("score", it) }
            type?.let { addProperty("type", it) }
            status?.let { addProperty("status", it) }
            add(
                "genres",
                JsonArray().apply { genres.forEach { add(it) } }
            )
            addProperty("synopsis", synopsis)
            if (mediaType == "anime") {
                episodes?.let { addProperty("episodes", it) }
                year?.let { addProperty("year", it) }
                season?.let { addProperty("season", it) }
            } else {
                chapters?.let { addProperty("chapters", it) }
                volumes?.let { addProperty("volumes", it) }
            }
        }
    }

    private fun functionDeclaration(
        name: String,
        description: String,
        properties: Map<String, JsonObject>
    ): JsonObject {
        val propsObj = JsonObject().apply {
            properties.forEach { (key, schema) -> add(key, schema) }
        }
        val paramsObj = JsonObject().apply {
            addProperty("type", "OBJECT")
            add("properties", propsObj)
        }
        return JsonObject().apply {
            addProperty("name", name)
            addProperty("description", description)
            add("parameters", paramsObj)
        }
    }

    private fun propertySchema(type: String, description: String): JsonObject {
        return JsonObject().apply {
            addProperty("type", type)
            addProperty("description", description)
        }
    }

    private fun errorJson(message: String): JsonObject {
        return JsonObject().apply {
            addProperty("error", message)
        }
    }

    private fun clampLimit(limit: Int?): Int {
        return (limit ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
    }

    private fun truncateText(text: String?, maxLength: Int = MAX_SYNOPSIS_LENGTH): String {
        if (text.isNullOrBlank()) return ""
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.length <= maxLength) return cleaned
        return cleaned.take(maxLength - 3).trimEnd() + "..."
    }

    private fun JsonObject?.optString(key: String): String {
        if (this == null || !has(key)) return ""
        val elem = get(key)
        return if (elem.isJsonNull) "" else runCatching { elem.asString }.getOrDefault("")
    }

    private fun JsonObject?.optInt(key: String): Int? {
        if (this == null || !has(key)) return null
        val elem = get(key)
        return if (elem.isJsonNull) null else runCatching { elem.asInt }.getOrNull()
    }

    companion object {
        private const val DEFAULT_LIMIT = 10
        private const val MAX_LIMIT = 25
        private const val MAX_SYNOPSIS_LENGTH = 350
        private const val TOOL_TIMEOUT_MS = 12_000L

        private val ALLOWED_ANIME_FILTERS = setOf("airing", "upcoming", "bypopularity", "favorite")
        private val ALLOWED_MANGA_FILTERS = setOf("publishing", "upcoming", "bypopularity", "favorite")

        private val COMMON_GENRE_IDS = mapOf(
            "action" to 1,
            "adventure" to 2,
            "avant garde" to 5,
            "award winning" to 46,
            "boys love" to 28,
            "comedy" to 4,
            "demons" to 6,
            "detective" to 39,
            "drama" to 8,
            "fantasy" to 10,
            "girls love" to 26,
            "gore" to 58,
            "gourmet" to 47,
            "harem" to 35,
            "historical" to 13,
            "horror" to 14,
            "isekai" to 62,
            "josei" to 43,
            "magic" to 16,
            "martial arts" to 17,
            "mecha" to 18,
            "military" to 38,
            "music" to 19,
            "mystery" to 7,
            "parody" to 20,
            "police" to 39,
            "psychological" to 40,
            "reincarnation" to 72,
            "romance" to 22,
            "samurai" to 21,
            "school" to 23,
            "sci-fi" to 24,
            "scifi" to 24,
            "seinen" to 42,
            "shoujo" to 25,
            "shounen" to 27,
            "slice of life" to 36,
            "space" to 29,
            "sports" to 30,
            "supernatural" to 37,
            "survival" to 76,
            "suspense" to 41,
            "thriller" to 41,
            "time travel" to 78,
            "vampire" to 32
        )
    }
}
