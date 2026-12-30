package com.lagradost.cloudstream3.metaproviders

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * «آخر التحديثات»: the newest releases TMDB knows, in a row per language.
 *
 * Copied from the Zangetsu app's source so it works the first time. It is a provider of the app's
 * own, registered at launch next to the extensions, and every row is a plain TMDB discover call
 * sorted by release date with today as the ceiling, so nothing with a future date leaks in.
 *
 * Two things this must never do: return a row whose name differs from its [mainPage] name - the home
 * screen matches them and reloads the whole page when they disagree - and let one row's failure
 * escape, because the repository runs a coroutine per row and a single throw fails the entire home.
 */
/**
 * What one episode of «آخر التحديثات» carries: enough to find the title on his own sources.
 *
 * Both titles ride along because an Arabic TMDB title often is not the name an Arabic source
 * indexes, and the imdb id is the one path that skips matching altogether.
 */
@Serializable
data class LatestLink(
    @JsonProperty("imdbID") @SerialName("imdbID") val imdbId: String? = null,
    @JsonProperty("tmdbID") @SerialName("tmdbID") val tmdbId: Int,
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
) {
    fun target() = LatestTarget(imdbId, tmdbId, title, originalTitle, year, season, episode)
}

/** The few fields of a TMDB detail call the bridge needs beyond what the page already carries. */
@Serializable
private data class LatestDetail(
    @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String? = null,
    @JsonProperty("original_name") @SerialName("original_name") val originalName: String? = null,
    @JsonProperty("imdb_id") @SerialName("imdb_id") val imdbId: String? = null,
    val overview: String? = null,
)

class LatestUpdatesProvider : TmdbProvider() {
    override var name = "آخر التحديثات"
    override var mainUrl = "latest-updates"
    override var lang = "ar"

    /** The load is TMDB's own: the inherited mapping opens a film or a series as it always has. */
    override val useMetaLoadResponse = true

    /** Above the 12-second row timeout below, so a slow row reports itself rather than the home. */
    override val getMainPageTimeoutMs = 20_000L

    /** The one card a failed row shows instead of disappearing. */
    private val COULD_NOT_LOAD = "تعذّر تحميل هذا القسم الآن"

    private data class Row(
        /** The row's name on screen. It is also what [getMainPage] matches, byte for byte. */
        val name: String,
        val path: String,
        val language: String,
        val sortBy: String,
        /**
         * The date field a film row caps at today. Unused by a series row, which uses [airWindowDays].
         */
        val dateField: String,
        /**
         * The series window, in days back from today, or null for a film row.
         *
         * A series' `first_air_date` is its first episode ever, so sorting a series row by it shows
         * premieres only: a returning season or a new episode of a series he already follows would
         * never appear under «آخر التحديثات». TMDB cannot sort by last air date, but it can window
         * one - so the series rows are "aired in the last week, most popular first", which is what
         * the name promises.
         */
        val airWindowDays: Int? = null,
        /**
         * The vote floor, or null for a row that is already time-windowed.
         *
         * A film released today has no votes, so a high floor pushed the newest films out and the
         * row showed the most recent film that had already reached it - weeks old under a name that
         * says "just out". The foreign rows sit at 10, the Arabic at 5, and the series rows carry
         * none because their window is the filter.
         */
        val minVotes: Int? = null,
        /**
         * TMDB origin countries for a category row, pipe-separated, or null for the language rows.
         *
         * A country row cannot also carry `with_original_language`: a Korean film is spoken `ko`,
         * but "Indian films" is not one language at all, and asking for both at once returns almost
         * nothing. So a row is either a language row or a country row, never both.
         */
        val originCountries: String? = null,
        /**
         * Genres a row must leave out, comma-separated. 16 is animation, which is left out of the
         * Asian rows so that the anime do not fill a row that is meant for drama.
         */
        val withoutGenres: String? = null,
        /** Genres a row must contain, comma-separated. 16 is animation, which is what an anime is. */
        val withGenres: String? = null,
        /** True for the row AniList answers instead of TMDB. */
        val anilist: Boolean = false,
        /**
         * True for a «قريبًا» row: the window runs forward from today instead of back, and every
         * card carries the day it comes out.
         */
        val comingSoon: Boolean = false,
    )

    private val rows = listOf(
        Row(
            name = "أفلام عربي",
            path = "/discover/movie",
            language = "ar",
            sortBy = "primary_release_date.desc",
            dateField = "primary_release_date",
            minVotes = 5,
        ),
        Row(
            name = "مسلسلات عربي",
            path = "/discover/tv",
            language = "ar",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            airWindowDays = 7,
        ),
        // The categories he listed as missing, in his own order: Korean series, Korean films, the
        // rest of Asia as series and as films, and Indian films. Each one is the same discover call
        // the rows above use, asking TMDB by country of origin instead of by language.
        Row(
            name = "مسلسلات كوري",
            path = "/discover/tv",
            language = "ko",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            airWindowDays = 7,
            originCountries = "KR",
            withoutGenres = "16,10764,10767",
        ),
        Row(
            name = "أفلام كوري",
            path = "/discover/movie",
            language = "ko",
            sortBy = "primary_release_date.desc",
            dateField = "primary_release_date",
            minVotes = 10,
            originCountries = "KR",
        ),
        // Asia without Korea, which has its own two rows above, and without animation, so this is
        // the drama he means and not the anime row again under another name.
        Row(
            name = "آسيوية مسلسلات",
            path = "/discover/tv",
            language = "zh",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            airWindowDays = 7,
            originCountries = "CN|TW|HK|TH|JP|PH|ID|SG",
            withoutGenres = "16,10764,10767",
        ),
        Row(
            name = "آسيوية أفلام",
            path = "/discover/movie",
            language = "zh",
            sortBy = "primary_release_date.desc",
            dateField = "primary_release_date",
            minVotes = 10,
            originCountries = "CN|TW|HK|TH|JP|PH|ID|SG",
            withoutGenres = "16",
        ),
        Row(
            name = "أفلام هندي",
            path = "/discover/movie",
            language = "hi",
            sortBy = "primary_release_date.desc",
            dateField = "primary_release_date",
            minVotes = 10,
            originCountries = "IN",
        ),
        // «أنمي» sits between the Arabic rows and the foreign ones, as he listed it. It is the one row
        // that is not TMDB: AniList has the anime, and translating its ids into TMDB ids at row time
        // would be thirty searches per refresh.
        Row(
            name = "أنمي",
            path = "",
            language = "ja",
            sortBy = "",
            dateField = "",
            anilist = true,
        ),
        Row(
            name = "مسلسلات أجنبية",
            path = "/discover/tv",
            language = "en",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            airWindowDays = 7,
        ),
        Row(
            name = "أفلام أجنبية",
            path = "/discover/movie",
            language = "en",
            sortBy = "primary_release_date.desc",
            dateField = "primary_release_date",
            minVotes = 10,
        ),
        // «قريبًا»: what is not out yet, in the order he listed it - films, anime, series. Each one
        // is the same discover call with the window running forward, and the card carries the day.
        // Sorted by popularity rather than by date: sorted by date the first card was a film with
        // no votes at all that nobody has heard of, and the whole row read as noise.
        Row(
            name = "قريبًا أفلام",
            path = "/discover/movie",
            language = "ar",
            sortBy = "popularity.desc",
            dateField = "primary_release_date",
            comingSoon = true,
        ),
        Row(
            name = "قريبًا أنمي",
            path = "/discover/tv",
            language = "ja",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            originCountries = "JP",
            withGenres = "16",
            comingSoon = true,
        ),
        Row(
            name = "قريبًا مسلسلات",
            path = "/discover/tv",
            language = "en",
            sortBy = "popularity.desc",
            dateField = "first_air_date",
            comingSoon = true,
        ),
    )

    override val mainPage = mainPageOf(*rows.map { it.name to it.name }.toTypedArray())

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val row = rows.firstOrNull { it.name == request.name }
            ?: return newHomePageResponse(emptyList())
        var hasNext = false
        // Null means the row failed; an empty list means it loaded and has nothing to show. The two
        // used to look the same, so a row that timed out simply vanished from the home with no sign
        // that it had been asked for at all.
        val items: List<SearchResponse>? = try {
            withTimeout(ROW_TIMEOUT_MS) {
                if (row.anilist) {
                    // hasNext comes from the raw page, not from the cards: an entry dropped for a
                    // missing title would otherwise end the row a page early.
                    val answer = AniListLatest.latest(this@LatestUpdatesProvider, page)
                    hasNext = answer.rawCount >= AniListLatest.PER_PAGE
                    answer.cards
                } else {
                    val body = discover(row, page)
                    hasNext = (body.totalPages ?: 1) > page
                    body.results.orEmpty().take(ITEMS_PER_ROW).mapNotNull { it.toRowItem(row) }
                }
            }
        } catch (t: kotlinx.coroutines.TimeoutCancellationException) {
            // The row's own budget ran out. TimeoutCancellationException is a CancellationException,
            // so it has to be caught before the rethrow below or one slow row fails the whole home.
            null
        } catch (t: kotlinx.coroutines.CancellationException) {
            // A cancelled row is cancelled, not an empty row.
            throw t
        } catch (t: Exception) {
            // One row failing is one row missing, never a failed home.
            null
        }
        // The row keeps its name - the home matches it byte for byte - and says in its one card that
        // it could not load, which is honest where an absent row is not.
        if (items == null) {
            return newHomePageResponse(listOf(HomePageList(row.name, listOf(couldNotLoadCard(row)))))
        }
        if (items.isEmpty()) return newHomePageResponse(emptyList())
        return newHomePageResponse(listOf(HomePageList(row.name, items)), hasNext)
    }

    /** What a row says when it could not load: the row is not empty, it failed. */
    private fun couldNotLoadCard(row: Row): SearchResponse =
        newMovieSearchResponse(COULD_NOT_LOAD, "$mainUrl/${row.path}", TvType.Movie)

    /** How long the player waits for the whole sweep before it stops collecting links. */
    override val loadLinksTimeoutMs = 45_000L

    private val tmdbIdInUrl = Regex("""themoviedb\.org/(?:tv|movie)/(\d+)""")

    /**
     * The page for one card.
     *
     * An AniList url is answered by AniList and every other url by TMDB, so a card from the «أنمي»
     * row opens on the anime it is, not on a TMDB lookup that would find nothing.
     */
    override suspend fun load(url: String): LoadResponse? {
        // A row's own "could not load" card is not a title: tapping it must not send the row's path
        // to TMDB as an id.
        if (url.startsWith("$mainUrl/")) return null
        val anilistId = url.removePrefix(AniListLatest.URL_PREFIX)
            .takeIf { url.startsWith(AniListLatest.URL_PREFIX) }
            ?.substringBefore('?')
            ?.toIntOrNull()
        if (anilistId != null) {
            val page = AniListLatest.load(this, anilistId) ?: return null
            // An AniList page carries the episode number as its blob, which the sweep cannot read;
            // the same LatestLink the TMDB cards use is written over it. No imdb id: the anime row
            // has none, so its sources are matched by name.
            // The season the entry really is, carried from AniList on the page's own episodes: a
            // second cours is a second season to a source that numbers them, and calling every
            // entry season one would play that source's S1E6 where the row is about S2E6.
            fun animeBlob(season: Int?, episode: Int?) = LatestLink(
                imdbId = null,
                tmdbId = 0,
                title = page.name,
                originalTitle = null,
                year = page.year,
                season = season,
                episode = episode,
            ).toJson()
            when (page) {
                is MovieLoadResponse -> page.dataUrl = animeBlob(null, null)
                is TvSeriesLoadResponse -> page.episodes.forEach { episode ->
                    episode.data = animeBlob(episode.season, episode.episode)
                }
                else -> Unit
            }
            return page
        }
        val page = super.load(url) ?: return null
        val tmdbId = tmdbIdInUrl.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: return page
        val isTv = page is TvSeriesLoadResponse
        val detail = tmdbDetail(tmdbId, isTv)
        // The description in Arabic: TMDB's own Arabic overview when it has one. When it does not,
        // the English one is drawn and the app's own on-device translator puts Arabic over it.
        val arabicPlot = detail?.overview?.takeIf { it.isNotBlank() }
        if (arabicPlot != null) {
            page.plot = arabicPlot
        } else if (!page.plot.isNullOrBlank()) {
            page.syncData[PLOT_NEEDS_ARABIC] = "1"
        }
        val originalTitle = if (isTv) detail?.originalName else detail?.originalTitle
        fun blob(season: Int?, episode: Int?) = LatestLink(
            imdbId = detail?.imdbId,
            tmdbId = tmdbId,
            title = page.name,
            originalTitle = originalTitle,
            year = page.year,
            season = season,
            episode = episode,
        ).toJson()
        when (page) {
            is MovieLoadResponse -> page.dataUrl = blob(null, null)
            is TvSeriesLoadResponse -> page.episodes.forEach { episode ->
                episode.data = blob(episode.season, episode.episode)
            }
            else -> Unit
        }
        return page
    }

    /**
     * The id and both titles, in Arabic when TMDB has an Arabic answer.
     *
     * TMDB often holds an Arabic overview but no Arabic original title, so the Arabic call is asked
     * first and the English one only when it came back without a description.
     */
    private suspend fun tmdbDetail(id: Int, isTv: Boolean): LatestDetail? {
        val kind = if (isTv) "tv" else "movie"
        val arabic = runCatching { detailCall(kind, id, "ar") }.getOrNull()
        if (!arabic?.overview.isNullOrBlank()) return arabic
        return runCatching { detailCall(kind, id, "en-US") }.getOrNull() ?: arabic
    }

    private suspend fun detailCall(kind: String, id: Int, language: String): LatestDetail =
        parseJson<LatestDetail>(
            app.get(
                "https://api.themoviedb.org/3/$kind/$id",
                params = mapOf("api_key" to tmdbApiKey, "language" to language),
            ).text
        )

    /**
     * Plays one episode of «آخر التحديثات» from the sources he has installed.
     *
     * Never throws: a source that hangs or breaks costs its own budget, and the links of the others
     * still reach the player as they arrive.
     */
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean = try {
        val link = tryParseJson<LatestLink>(data)
        if (link == null) {
            false
        } else {
            sweepSources(link.target(), this, isCasting, callback, subtitleCallback)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        logError(t)
        false
    }

    private suspend fun discover(row: Row, page: Int): TmdbPageResult {
        val params = mutableMapOf(
            "api_key" to tmdbApiKey,
            "language" to "ar",
            "include_adult" to "false",
            // Newest first is the server's sort; there is no date on a SearchResponse, so it cannot
            // be re-applied on this side and must not be dropped.
            "sort_by" to row.sortBy,
            "page" to page.toString(),
        )
        // A category row asks by where the title is from; a language row by what it is spoken in.
        val countries = row.originCountries
        if (countries != null) {
            params["with_origin_country"] = countries
        } else {
            params["with_original_language"] = row.language
        }
        row.withoutGenres?.let { params["without_genres"] = it }
        row.withGenres?.let { params["with_genres"] = it }
        row.minVotes?.let { params["vote_count.gte"] = it.toString() }
        val window = row.airWindowDays
        if (row.comingSoon) {
            // «قريبًا» looks forward: from today to a few months out, so the row is what is coming
            // and not everything TMDB has ever announced.
            params["${row.dateField}.gte"] = dayOffset(0)
            params["${row.dateField}.lte"] = dayOffset(COMING_SOON_DAYS)
        } else if (window != null) {
            params["air_date.gte"] = dayOffset(-window)
            params["air_date.lte"] = dayOffset(0)
        } else {
            // Today is the ceiling: an announced film is not out yet and does not belong here.
            params["${row.dateField}.lte"] = dayOffset(0)
        }
        val text = app.get("$API_URL${row.path}", params = params).text
        return parseJson(text)
    }

    /** A date TMDB accepts, this many days from today, negative for days past. */
    private fun dayOffset(days: Int): String {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.DAY_OF_YEAR, days)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(calendar.time)
    }

    /**
     * One TMDB entry as a card the home screen can open.
     *
     * The url is the one [TmdbProvider.load] parses, so a tap goes through the inherited load and
     * nothing about opening a film or a series is re-implemented here.
     */
    private fun TmdbSearchResult.toRowItem(row: Row): SearchResponse? {
        val id = id ?: return null
        val title = displayTitle.takeIf { it.isNotBlank() } ?: return null
        val poster = posterPath?.let { "$IMAGE_URL$it" }
        if (row.comingSoon) {
            // The card keeps the url shape every other row uses, so a tap opens the page through
            // the same inherited load, and it carries the day it comes out for the poster to draw.
            val day = if (isTv) firstAirDate else releaseDate
            return ComingSoonCard(
                name = title,
                url = "$SITE_URL/${if (isTv) "tv" else "movie"}/$id",
                apiName = this@LatestUpdatesProvider.name,
                type = if (isTv) TvType.TvSeries else TvType.Movie,
                posterUrl = poster,
                id = this.id,
                score = Score.from10(voteAverage),
                dateText = comingSoonDate(day),
            )
        }
        return if (isTv) {
            newTvSeriesSearchResponse(
                name = title,
                url = "$SITE_URL/tv/$id",
                type = TvType.TvSeries,
                fix = false,
            ) {
                this.id = this@toRowItem.id
                this.posterUrl = poster
                this.score = Score.from10(voteAverage)
                this.year = this@toRowItem.year
            }
        } else {
            newMovieSearchResponse(
                name = title,
                url = "$SITE_URL/movie/$id",
                type = TvType.Movie,
                fix = false,
            ) {
                this.id = this@toRowItem.id
                this.posterUrl = poster
                this.score = Score.from10(voteAverage)
                this.year = this@toRowItem.year
            }
        }
    }

    /**
     * «١٥ يناير»: the day a coming-soon card comes out, in the same Arabic the rest of the app uses.
     *
     * A date TMDB did not give is written as an empty string rather than a guess, and the card then
     * shows no date at all instead of a wrong one.
     */
    private fun comingSoonDate(isoDate: String?): String {
        if (isoDate.isNullOrBlank()) return ""
        return runCatching {
            val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDate) ?: return@runCatching ""
            SimpleDateFormat("d MMMM", Locale("ar")).format(parsed)
        }.getOrDefault("")
    }

    private companion object {
        const val API_URL = "https://api.themoviedb.org/3"
        const val SITE_URL = "https://www.themoviedb.org"
        const val IMAGE_URL = "https://image.tmdb.org/t/p/w342"
        const val ITEMS_PER_ROW = 20
        /** How far ahead «قريبًا» looks, in days. */
        const val COMING_SOON_DAYS = 180
        const val ROW_TIMEOUT_MS = 12_000L
    }
}
