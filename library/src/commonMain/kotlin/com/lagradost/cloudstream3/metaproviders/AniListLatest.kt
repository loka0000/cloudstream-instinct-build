package com.lagradost.cloudstream3.metaproviders

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * AniList's newest anime, for the «أنمي» row of «آخر التحديثات».
 *
 * No key and no login: AniList's public GraphQL endpoint answers the two queries this needs, one for
 * a page of releases and one for a single entry when he opens it. The row is a list of AniList
 * entries with AniList urls, and the provider that owns the row sends those urls here rather than to
 * TMDB - there is no id translation at row time, which would be thirty searches per refresh.
 */
object AniListLatest {

    /** The url shape the row's cards carry, and the one [load] recognises. */
    const val URL_PREFIX = "https://anilist.co/anime/"

    private const val ENDPOINT = "https://graphql.anilist.co"

    /** How many entries one row page holds, the plan's 30. */
    const val PER_PAGE = 30

    /** Below this, an entry is too obscure to be what he means by a new anime. */
    private const val MIN_POPULARITY = 1000

    private val LIST_QUERY = """
        query (${'$'}page: Int, ${'$'}today: FuzzyDateInt) {
          Page(page: ${'$'}page, perPage: $PER_PAGE) {
            media(
              type: ANIME,
              sort: START_DATE_DESC,
              status_in: [RELEASING, FINISHED],
              startDate_lesser: ${'$'}today,
              popularity_greater: $MIN_POPULARITY,
              isAdult: false
            ) {
              id
              title { romaji english }
              coverImage { large }
              episodes
              seasonYear
              format
            }
          }
        }
    """.trimIndent()

    private val DETAIL_QUERY = """
        query (${'$'}id: Int) {
          Media(id: ${'$'}id, type: ANIME) {
            id
            title { romaji english }
            coverImage { large }
            bannerImage
            episodes
            format
            description(asHtml: false)
            genres
            seasonYear
            status
            nextAiringEpisode { episode airingAt }
          }
        }
    """.trimIndent()

    /**
     * Which season an entry is.
     *
     * AniList numbers episodes per cours, not per series: a second season is its own entry whose
     * episodes are 1..12 again. A source that numbers seasons needs the season to match, so the
     * entry's own line of prequels is what says it - a television prequel means this entry is one
     * season further on.
     */
    private val PREQUEL_QUERY = """
        query (${'$'}id: Int) {
          Media(id: ${'$'}id, type: ANIME) {
            relations {
              edges { relationType node { id type format } }
            }
          }
        }
    """.trimIndent()

    @Serializable
    private data class RelationsResponse(val data: RelationsData? = null)

    @Serializable
    private data class RelationsData(@SerialName("Media") val media: RelationsMedia? = null)

    @Serializable
    private data class RelationsMedia(val relations: Relations? = null)

    @Serializable
    private data class Relations(val edges: List<RelationEdge>? = null)

    @Serializable
    private data class RelationEdge(
        val relationType: String? = null,
        val node: RelationNode? = null,
    )

    @Serializable
    private data class RelationNode(
        val id: Int? = null,
        val type: String? = null,
        val format: String? = null,
    )

    /** The seasons already worked out, so opening an entry again asks AniList nothing. */
    private val seasons = mutableMapOf<Int, Int?>()

    @Serializable
    private data class ListResponse(val data: ListData? = null)

    @Serializable
    private data class ListData(@SerialName("Page") val page: PageData? = null)

    @Serializable
    private data class PageData(val media: List<Media>? = null)

    @Serializable
    private data class DetailResponse(val data: DetailData? = null)

    @Serializable
    private data class DetailData(@SerialName("Media") val media: Media? = null)

    @Serializable
    private data class Media(
        val id: Int? = null,
        val title: Title? = null,
        val coverImage: Cover? = null,
        val bannerImage: String? = null,
        val episodes: Int? = null,
        val description: String? = null,
        val genres: List<String>? = null,
        val seasonYear: Int? = null,
        val format: String? = null,
        val status: String? = null,
        val nextAiringEpisode: NextEpisode? = null,
    )

    @Serializable
    private data class Title(val romaji: String? = null, val english: String? = null)

    @Serializable
    private data class Cover(val large: String? = null)

    @Serializable
    private data class NextEpisode(val episode: Int? = null, val airingAt: Long? = null)

    /**
     * One page of the newest anime: the cards, and how many entries the page really carried.
     *
     * The two numbers are not the same - an entry with no title is dropped - and the row's hasNext
     * has to read the raw page or it ends a page early.
     */
    data class LatestPage(val cards: List<SearchResponse>, val rawCount: Int)

    /** One page of the newest anime, as cards the home row can show. */
    suspend fun latest(api: MainAPI, page: Int): LatestPage {
        val text = app.post(
            ENDPOINT,
            json = mapOf(
                "query" to LIST_QUERY,
                "variables" to mapOf("page" to page, "today" to today()),
            ),
        ).text
        val media = parseJson<ListResponse>(text)?.data?.page?.media
            ?: return LatestPage(emptyList(), 0)
        return LatestPage(media.mapNotNull { entry -> entry.toCard(api) }, media.size)
    }

    /**
     * One entry as a page of its own.
     *
     * A film with no episode count opens as a film; anything else opens as a series whose episodes
     * are the count AniList publishes, so the next-episode line has something to sit on.
     */
    suspend fun load(api: MainAPI, id: Int): LoadResponse? {
        val text = app.post(
            ENDPOINT,
            json = mapOf("query" to DETAIL_QUERY, "variables" to mapOf("id" to id)),
        ).text
        val media = parseJson<DetailResponse>(text)?.data?.media ?: return null
        val name = media.title?.romaji ?: media.title?.english ?: return null
        val url = "$URL_PREFIX$id"
        val poster = media.coverImage?.large
        val description = media.description?.let { clean(it) }
        val genres = media.genres.orEmpty()
        val year = media.seasonYear
        val count = media.episodes ?: media.nextAiringEpisode?.episode?.minus(1)

        // A series is a series even when AniList leaves its episode count empty, which it does on
        // some finished entries: the format says what it is, the count only says how long.
        val seriesFormat = media.format in SERIES_FORMATS
        if (count == null && media.nextAiringEpisode == null && !seriesFormat) {
            return api.newMovieLoadResponse(name, url, TvType.AnimeMovie, url) {
                this.posterUrl = poster
                this.backgroundPosterUrl = media.bannerImage
                this.plot = description
                this.year = year
                this.tags = genres
            }
        }

        val next = media.nextAiringEpisode
        // The season this entry is, or null when AniList could not be asked: an episode the app
        // believes is season one is a source's season-one episode, and playing that instead of
        // season two's is worse than playing nothing.
        val season = seasonOf(id)
        val total = (count ?: 0).coerceIn(0, MAX_EPISODES)
        val episodes = (1..total).map { number ->
            api.newEpisode(number.toDouble()) {
                // Only the next episode has a date AniList publishes; the rest are the count.
                if (next?.episode == number && next.airingAt != null) this.date = next.airingAt
                this.season = season
            }
        }.toMutableList()
        // The count can come from the next episode's own number, which leaves that episode outside
        // the list and its date unshown. One more row, carrying the date, is the next episode.
        if (next != null && next.airingAt != null && (next.episode ?: 0) > total) {
            episodes += api.newEpisode((next.episode ?: 0).toDouble()) {
                this.date = next.airingAt
                this.season = season
            }
        }
        return api.newTvSeriesLoadResponse(name, url, TvType.Anime, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = media.bannerImage
            this.plot = description
            this.year = year
            this.tags = genres
        }
    }

    private fun Media.toCard(api: MainAPI): SearchResponse? {
        val id = id ?: return null
        val name = title?.romaji ?: title?.english ?: return null
        return api.newAnimeSearchResponse(name, "$URL_PREFIX$id", TvType.Anime, fix = false) {
            this.posterUrl = coverImage?.large
            this.year = seasonYear
        }
    }

    /**
     * The season [id] is: one more than the television prequel it follows, or null when AniList
     * could not be asked.
     *
     * A prequel that is a film or an OVA is not a season, so only a television one counts. The walk
     * is bounded - a series longer than [MAX_SEASON_DEPTH] cours is beyond what this needs - and
     * every answer is kept, so a second open of the same entry costs nothing.
     */
    suspend fun seasonOf(id: Int): Int? {
        if (seasons.containsKey(id)) return seasons[id]
        var season = 1
        var current = id
        val seen = mutableSetOf(current)
        val chain = mutableListOf(current)
        while (season < MAX_SEASON_DEPTH) {
            when (val prequel = prequelOf(current)) {
                is Prequel.None -> break
                // The call failed, or the answer is not one thing: the season is unknown, and a
                // season this app does not know is one it must not call season one.
                is Prequel.Unknown -> return null
                is Prequel.Found -> {
                    if (!seen.add(prequel.id)) break
                    season += 1
                    current = prequel.id
                    chain += prequel.id
                }
            }
        }
        // Every entry the walk went through knows its own season from here, so opening a prequel
        // later costs nothing. An unknown answer is not cached: the next open asks again.
        chain.forEachIndexed { step, node -> seasons[node] = season - step }
        return season
    }

    /** What AniList said about the prequel of an entry. */
    private sealed class Prequel {
        /** The entry starts the line: nothing came before it. */
        object None : Prequel()

        /** AniList could not be asked, or named more than one prequel that could be the season. */
        object Unknown : Prequel()

        /** The television entry this one follows. */
        data class Found(val id: Int) : Prequel()
    }

    /**
     * The television prequel of [id].
     *
     * A film or an OVA before the series is not a season, so only a television prequel counts. Two
     * of them is not a line but a tree, and picking whichever AniList lists first is a guess, so
     * that answer is unknown rather than one of them.
     */
    private suspend fun prequelOf(id: Int): Prequel {
        val text = try {
            app.post(
                ENDPOINT,
                json = mapOf("query" to PREQUEL_QUERY, "variables" to mapOf("id" to id)),
            ).text
        } catch (error: Exception) {
            return Prequel.Unknown
        }
        val edges = parseJson<RelationsResponse>(text)?.data?.media?.relations?.edges
            ?: return Prequel.Unknown
        val series = edges.filter { edge ->
            edge.relationType.equals("PREQUEL", ignoreCase = true) &&
                edge.node?.type.equals("ANIME", ignoreCase = true) &&
                edge.node?.format in SERIES_FORMATS
        }
        return when {
            series.isEmpty() -> Prequel.None
            series.size > 1 -> Prequel.Unknown
            else -> series.first().node?.id?.let { Prequel.Found(it) } ?: Prequel.Unknown
        }
    }

    /** Today as AniList's fuzzy date, so an announced entry is not in a "latest" row. */
    private fun today(): Int {
        val calendar = Calendar.getInstance()
        val text = SimpleDateFormat("yyyyMMdd", Locale.US).format(calendar.time)
        return text.toIntOrNull() ?: 0
    }

    /**
     * AniList's description is HTML; the app's page shows plain text.
     *
     * Tags are stripped first and entities decoded after, so an escaped tag in the text survives as
     * the characters he should see instead of being deleted as markup.
     */
    private fun clean(html: String): String = decodeEntities(
        html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]*>"), "")
    ).trim()

    private fun decodeEntities(text: String): String {
        var out = text
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&mdash;", "\u2014")
            .replace("&ndash;", "\u2013")
            .replace("&hellip;", "\u2026")
        out = Regex("&#(\\d+);").replace(out) { match ->
            match.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: match.value
        }
        out = Regex("&#[xX]([0-9a-fA-F]+);").replace(out) { match ->
            match.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: match.value
        }
        // Ampersand last, so an escaped entity in the text is not decoded twice.
        return out.replace("&amp;", "&")
    }

    /** A ceiling on the episode list: a thousand rows of nothing is not a page he can use. */
    private const val MAX_EPISODES = 500

    /** The formats that are a series even when AniList publishes no episode count. */
    private val SERIES_FORMATS = setOf("TV", "TV_SHORT", "ONA")

    /** How far up a line of prequels this walks before it stops calling it one series. */
    private const val MAX_SEASON_DEPTH = 8
}
