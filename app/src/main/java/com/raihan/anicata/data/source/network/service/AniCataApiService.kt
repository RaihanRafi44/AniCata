package com.raihan.anicata.data.source.network.service

import  com.raihan.anicata.BuildConfig
import com.raihan.anicata.data.source.network.model.anime.characters.CharactersAnimeResponse
import com.raihan.anicata.data.source.network.model.anime.full.AnimeDetailFullResponse
import com.raihan.anicata.data.source.network.model.anime.genres.GenreAnimeResponse
import com.raihan.anicata.data.source.network.model.anime.search.SearchAnimeResponse
import com.raihan.anicata.data.source.network.model.anime.seasons.lists.SeasonListsResponse
import com.raihan.anicata.data.source.network.model.anime.seasons.now.SeasonNowResponse
import com.raihan.anicata.data.source.network.model.anime.seasons.upcoming.SeasonUpcomingResponse
import com.raihan.anicata.data.source.network.model.anime.seasons.year.SeasonYearResponse
import com.raihan.anicata.data.source.network.model.anime.staff.StaffAnimeResponse
import com.raihan.anicata.data.source.network.model.anime.top.anime.TopAnimeResponse
import com.raihan.anicata.data.source.network.model.manga.characters.CharactersMangaResponse
import com.raihan.anicata.data.source.network.model.manga.full.MangaDetailFullResponse
import com.raihan.anicata.data.source.network.model.manga.genres.GenreMangaResponse
import com.raihan.anicata.data.source.network.model.manga.search.SearchMangaResponse
import com.raihan.anicata.data.source.network.model.manga.staff.StaffMangaResponse
import com.raihan.anicata.data.source.network.model.manga.top.manga.TopMangaResponse
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

interface AniCataApiService {

    @GET("anime/{id}/full")
    suspend fun getAnimeDetailFull(
        @Path("id") id: Int
    ): AnimeDetailFullResponse

    @GET("manga/{id}/full")
    suspend fun getMangaDetailFull(
        @Path("id") id: Int
    ): MangaDetailFullResponse

    @GET("anime/{id}/characters")
    suspend fun getAnimeCharacters(
        @Path("id") id: Int
    ): CharactersAnimeResponse

    @GET("anime/{id}/staff")
    suspend fun getAnimeStaff(
        @Path("id") id: Int
    ): StaffAnimeResponse

    @GET("manga/{id}/characters")
    suspend fun getMangaCharacters(
        @Path("id") id: Int
    ): CharactersMangaResponse

    @GET("manga/{id}/staff")
    suspend fun getMangaStaff(
        @Path("id") id: Int
    ): StaffMangaResponse

    @GET("seasons/now")
    suspend fun getSeasonNow(
        @Query("filter") filter: String,
        @Query("continuing") continuing: Boolean
    ): SeasonNowResponse

    @GET("seasons/{year}/{season}")
    suspend fun getSeasonYear(
        @Path("year") year: Int,
        @Path("season") season: String,
        @Query("filter") filter: String,
        @Query("continuing") continuing: Boolean,
        @Query("page") page: Int = 1,
        @Query("order_by") orderBy: String? = null,
        @Query("sort") sort: String? = null
    ): SeasonYearResponse

    @GET("seasons")
    suspend fun getSeasonList(): SeasonListsResponse

    @GET("seasons/upcoming")
    suspend fun getSeasonUpcoming(
        @Query("filter") filter: String,
        @Query("continuing") continuing: Boolean,
        @Query("page") page: Int = 1
    ): SeasonUpcomingResponse

    @GET("genres/anime")
    suspend fun getGenreAnime(
        @Query("filter") filter: String
    ): GenreAnimeResponse

    @GET("genres/manga")
    suspend fun getGenreManga(
        @Query("filter") filter: String
    ): GenreMangaResponse

    @GET("top/anime")
    suspend fun getTopAnime(
        @Query("type") type: String,
        @Query("filter") filter: String,
        @Query("page") page: Int,
        @Query("limit") limit: Int
    ): TopAnimeResponse

    @GET("top/manga")
    suspend fun getTopManga(
        @Query("type") type: String,
        @Query("filter") filter: String,
        @Query("page") page: Int,
        @Query("limit") limit: Int
    ): TopMangaResponse

    @GET("anime")
    suspend fun getSearchAnime(
        @Query("q") q: String?,
        @Query("page") page: Int?,
        @Query("limit") limit: Int?,
        @Query("type") type: String?,
        @Query("score") score: Double?,
        @Query("genres") genres: String?,
        @Query("order_by") orderBy: String?,
        @Query("sort") sort: String?
    ): SearchAnimeResponse

    @GET("manga")
    suspend fun getSearchManga(
        @Query("q") q: String?,
        @Query("page") page: Int?,
        @Query("limit") limit: Int?,
        @Query("type") type: String?,
        @Query("score") score: Int?,
        @Query("genres") genres: String?,
        @Query("order_by") orderBy: String?,
        @Query("sort") sort: String?
    ): SearchMangaResponse

    @GET("anime")
    suspend fun searchAnimeForHoshina(
        @Query("q") q: String? = null,
        @Query("genres") genres: String? = null,
        @Query("limit") limit: Int = 5,
        @Query("sfw") sfw: Boolean = true,
        @Query("order_by") orderBy: String? = null,
        @Query("sort") sort: String? = null,
        @Query("page") page: Int? = null
    ): SearchAnimeResponse

    @GET("seasons/now")
    suspend fun getSeasonNowForHoshina(
        @Query("limit") limit: Int = 5,
        @Query("sfw") sfw: Boolean = true
    ): SeasonNowResponse

    @GET("top/anime")
    suspend fun getTopAnimeForHoshina(
        @Query("filter") filter: String? = null,
        @Query("limit") limit: Int = 5,
        @Query("sfw") sfw: Boolean = true
    ): TopAnimeResponse

    @GET("manga")
    suspend fun searchMangaForHoshina(
        @Query("q") q: String? = null,
        @Query("genres") genres: String? = null,
        @Query("limit") limit: Int = 5,
        @Query("sfw") sfw: Boolean = true,
        @Query("order_by") orderBy: String? = null,
        @Query("sort") sort: String? = null,
        @Query("page") page: Int? = null
    ): SearchMangaResponse

    @GET("top/manga")
    suspend fun getTopMangaForHoshina(
        @Query("filter") filter: String? = null,
        @Query("limit") limit: Int = 5,
        @Query("sfw") sfw: Boolean = true
    ): TopMangaResponse

    companion object {
        @JvmStatic
        operator fun invoke(): AniCataApiService {
            val okHttpClient =
                OkHttpClient.Builder()
                    .connectTimeout(120, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .build()
            val retrofit =
                Retrofit.Builder()
                    .baseUrl(BuildConfig.BASE_URL)
                    .addConverterFactory(GsonConverterFactory.create())
                    .client(okHttpClient)
                    .build()
            return retrofit.create(AniCataApiService::class.java)
        }
    }
}