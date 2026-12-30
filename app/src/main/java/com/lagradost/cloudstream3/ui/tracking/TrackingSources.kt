package com.lagradost.cloudstream3.ui.tracking

import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar

/**
 * The five information sites, each read with its own public endpoint and its own shape, then
 * squeezed into [TrackSeason]. Nothing here logs in and nothing about him is sent; every request
 * is a public catalogue read.
 *
 * What each site can give, as of the requests below:
 *  - AniList: per entry, total episodes, status, start date, the next episode's number and its
 *    exact airing instant, and the relations that make up a franchise. This is the only one that
 *    gives an instant rather than a date, so it is the only one that can count hours.
 *  - Shikimori: the same fields in GraphQL, including nextEpisodeAt and the sequel chain.
 *  - TMDB: numbered seasons with an episode count and one air date per episode, no times at all.
 *  - MyAnimeList: episodes, status and dates through the official v2 API, which needs the app's
 *    client id; without one the site reports itself unavailable instead of guessing.
 *  - Kitsu: episode count, status, start/end dates, nextRelease and the sequel/prequel links. Its
 *    per-episode airdates are often empty, so no next-episode instant is claimed from it.
 */
object TrackingSources {
    private const val ANILIST = "https://graphql.anilist.co"
    private const val SHIKI = "https://shikimori.io/api/graphql"
    private const val TMDB_API = "https://api.themoviedb.org/3"
    private const val MAL_API = "https://api.myanimelist.net/v2"
    private const val KITSU = "https://kitsu.app/api/edge"

    /** Shikimori asks for an application name here and bans addresses that pretend to be a browser. */
    private const val UA = "CloudStream"

    private const val MAX_TMDB_SEASONS = 12

    /** How many entries of one franchise are walked before stopping, so a loop cannot run away. */
    private const val MAX_CHAIN = 12

    /** One day. A published air date is a day, so it is compared against the end of that day. */
    private const val DAY_MS = 86_400_000L

    /** GraphQL error types that mean the app was not allowed to ask, not that the title is missing. */
    private val REFUSAL_TYPES = setOf(
        "UNAUTHENTICATED", "FORBIDDEN", "AUTHORIZATION_ERROR", "AUTH_ERROR", "INVALID_TOKEN",
        "RATE_LIMITED", "TOO_MANY_REQUESTS",
    )

    /** The statuses that mean the site has no more episodes to come for this show. */
    private val ENDED_STATUSES = setOf(
        "FINISHED", "FINISHED_AIRING", "RELEASED", "CANCELLED", "CANCELED",
    )

    /**
     * True when the site has not said the show is over.
     *
     * All five sources publish a status, and the bar's page-only gate needs it: with the flag set by
     * TMDB alone, "still airing" was false on the other four, so a page-only box could strike a
     * season that is still running - the defect the gate exists to close. An unknown status counts
     * as not over: a late strike is better than a wrong one.
     */
    private fun notEnded(status: String?): Boolean =
        status == null || status.uppercase() !in ENDED_STATUSES

    /** Formats that are not a series: a film, an OVA or a special must not count as a season. */
    val NON_SERIES_FORMATS = setOf("MOVIE", "SPECIAL", "MUSIC", "OVA")

    /** The kinds a series can be. */
    private val SERIES_KINDS = setOf("tv", "ona")

    fun isAvailable(source: TrackSource): Boolean = when (source) {
        TrackSource.MAL -> BuildConfig.MAL_KEY.isNotBlank() && BuildConfig.MAL_KEY != "null"
        // TMDB needs a key of its own. Every normal build ships one, so this is true there; a build
        // without it says the source is unavailable rather than asking with nothing and reading the
        // refusal as "this series has no seasons".
        TrackSource.TMDB -> BuildConfig.TMDB_KEY.isNotBlank() && BuildConfig.TMDB_KEY != "null"
        // AniList's GraphQL is public: it needs no key and the requests here send none, so asking
        // for one only greyed the site out of a build that never set it. Verified against the live
        // endpoint with the queries below (search and detail both answer).
        TrackSource.ANILIST -> true
        else -> true
    }

    suspend fun search(source: TrackSource, query: String): List<TrackHit> =
        withContext(Dispatchers.IO) {
            when (source) {
                TrackSource.ANILIST -> anilistSearch(query)
                TrackSource.SHIKIMORI -> shikiSearch(query)
                TrackSource.TMDB -> tmdbSearch(query)
                TrackSource.MAL -> malSearch(query)
                TrackSource.KITSU -> kitsuSearch(query)
            }
        }

    /**
     * The automatic pair he asked for: Shikimori first, and TMDB only when Shikimori has no entry
     * for the title. His own pick in the sheet always wins, because a link that exists is never
     * replaced by this.
     */
    /** What the automatic lookup found, and whether the sites really answered. */
    data class AutoLink(val link: TrackLink?, val answered: Boolean)

    suspend fun autoLink(title: String, year: Int? = null): AutoLink = withContext(Dispatchers.IO) {
        // A hit only counts when it is a series and its name is the name on screen. The first
        // search result is not good enough: "One Piece" answers with "One Piece Movie 01" first,
        // and linking a thousand episodes to a one-episode film is worse than linking nothing.
        fun pick(hits: List<TrackHit>): TrackHit? = best(hits, title, year)

        var answered = false
        var failed = false
        suspend fun look(source: TrackSource, query: String): TrackHit? = try {
            val hits = search(source, query)
            answered = true
            pick(hits)
        } catch (t: Throwable) {
            failed = true
            null
        }

        var hit = look(TrackSource.SHIKIMORI, title)
        // A qualifier the site does not use ("Season 4", a bracketed year) is dropped and the site
        // is asked again, rather than giving up on a title it certainly has.
        if (hit == null && !failed) {
            val base = baseTitle(title)
            if (base.isNotEmpty() && base != title) hit = look(TrackSource.SHIKIMORI, base)
        }
        if (hit == null) {
            hit = look(TrackSource.TMDB, title)
            if (hit == null) {
                val base = baseTitle(title)
                if (base.isNotEmpty() && base != title) hit = look(TrackSource.TMDB, base)
            }
        }
        // A miss may only be remembered when the sites actually answered; an outage or a rate
        // limit must not shut the automatic link off for days.
        AutoLink(hit?.let { TrackLink(it.source, it.id, it.title) }, answered && !failed)
    }

    /** The entry a title means, for the bar that has no link yet: same rules as the automatic one. */
    suspend fun findSeries(title: String, year: Int?): TrackHit? = withContext(Dispatchers.IO) {
        fun pick(hits: List<TrackHit>): TrackHit? = best(hits, title, year)
        val base = baseTitle(title)
        // A site that refused the app did not tell us it does not know the title. Kept, so a bar
        // that found nothing can say which site refused instead of coming back blank.
        var shikiRefusal: TrackSource? = null
        val shiki = try {
            pick(search(TrackSource.SHIKIMORI, title))
                ?: if (base.isNotEmpty() && base != title) pick(search(TrackSource.SHIKIMORI, base)) else null
        } catch (t: Throwable) {
            if (t is Unavailable) shikiRefusal = t.source
            null
        }
        if (shiki != null) return@withContext shiki
        val tmdb = try {
            pick(search(TrackSource.TMDB, title))
                ?: if (base.isNotEmpty() && base != title) pick(search(TrackSource.TMDB, base)) else null
        } catch (t: Throwable) {
            // TMDB refusing the app is not "no site knows this title": it goes up to the caller so
            // the bar can say why it is empty instead of coming back blank.
            if (t is Unavailable || t is NotConfigured) throw t
            null
        }
        tmdb ?: shikiRefusal?.let { throw Unavailable(it) }
    }

    /** True when a title carries no Latin letters at all, so the two names cannot be compared. */
    private fun isOtherScript(text: String): Boolean =
        text.any { it.isLetter() } && text.none { it in 'a'..'z' || it in 'A'..'Z' }

    /** Lower case, no accents, no punctuation: "Shippūden" and "Shippuden" are the same word. */
    private fun fold(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    private fun yearOf(text: String?): Int? =
        text?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toInt() }

    /** The title with its season or part qualifier removed, for a second try at the same site. */
    private fun baseTitle(title: String): String =
        title.replace(Regex("(?i)\\b(season|part|cour|الموسم|الجزء)\\s*\\d+\\b"), " ")
            .replace(Regex("\\((19|20)\\d{2}\\)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** How well a hit answers the title: 0 the same words, 1 a prefix, 2 the same opening. */
    private fun matchRank(query: String, title: String): Int? {
        val q = fold(query)
        val t = fold(title)
        if (q.isEmpty() || t.isEmpty()) return null
        if (q == t) return 0
        if (t.startsWith(q) || q.startsWith(t)) return 1
        val qWords = q.split(' ')
        val tWords = t.split(' ')
        val shared = qWords.zip(tWords).takeWhile { (a, b) -> a == b }.size
        return if (shared >= 2 && shared >= minOf(qWords.size, tWords.size) - 1) 2 else null
    }

    /**
     * The best hit for a title, or none. A franchise entry carries the first season's year, so a
     * site year older than the page's is expected and allowed; a site year in the future is not.
     * Among the hits that pass, the closest title wins and then the closest year, which is what
     * keeps "Fruits Basket (2019)" off the 2001 series and off a "Specials" entry.
     */
    fun best(hits: List<TrackHit>, title: String, year: Int?): TrackHit? {
        val base = baseTitle(title)
        data class Scored(val hit: TrackHit, val rank: Int, val distance: Int)

        // 0 an exact title, 1 an exact alias, 2 a title that starts the same, 3 an alias that
        // does, 4 the same opening words. A title beats an alias of the same quality.
        fun rankOf(hit: TrackHit): Int {
            val titleRanks = listOfNotNull(
                matchRank(title, hit.title),
                matchRank(base, hit.title),
            )
            val aliasRanks = hit.aliases.flatMap { alias ->
                listOfNotNull(matchRank(title, alias), matchRank(base, alias))
            }
            val bestTitle = titleRanks.minOrNull()
            val bestAlias = aliasRanks.minOrNull()
            return when {
                bestTitle == null && bestAlias == null -> 99
                bestTitle == 0 -> 0
                bestAlias == 0 -> 1
                bestTitle != null && bestTitle <= 2 -> 2
                bestAlias != null && bestAlias <= 2 -> 3
                else -> 4
            }
        }

        val dated = mutableListOf<Scored>()
        val undated = mutableListOf<Scored>()
        hits.filter { it.isSeries }.forEach { hit ->
            val siteYear = yearOf(hit.detail) ?: yearOf(hit.title)
            if (isOtherScript(title) != isOtherScript(hit.title)) {
                if (year == null || siteYear == null || kotlin.math.abs(siteYear - year) > 1) return@forEach
                dated += Scored(hit, 0, 0)
                return@forEach
            }
            if (year != null && siteYear != null && siteYear > year + 1) return@forEach
            val rank = rankOf(hit)
            if (rank == 99) return@forEach
            val scored = Scored(
                hit,
                rank,
                if (year != null && siteYear != null) kotlin.math.abs(siteYear - year) else 40,
            )
            if (siteYear == null) undated += scored else dated += scored
        }
        // An entry with no date of its own cannot answer a page that has one: it is a duplicate
        // more often than it is the show, and the site usually has a dated one too.
        val all = if (year != null && dated.isNotEmpty()) dated else dated + undated
        if (all.isEmpty()) return null
        // The year narrows the pool first, then the title, then the weight of the entry: a
        // one-episode special must not win a tie against the series it borrows its name from.
        val sameEra = all.filter { it.distance <= 1 }
        val pool = if (sameEra.isNotEmpty()) sameEra else all
        return pool.sortedWith(
            compareBy({ it.rank }, { -(it.hit.episodes ?: 0) }, { it.distance })
        ).first().hit
    }

    /** Thrown by a site that cannot answer until he sets it up. */
    class NotConfigured(val source: TrackSource? = null) : Exception()

    /**
     * The site answered, but refused the app itself: the key was rejected or revoked, or the app has
     * spent the site's rate limit. That is not an answer about the title, so it must never be read
     * as "this series has no seasons" and never remembered as a miss - and the screen has to say it
     * instead of showing nothing.
     */
    class Unavailable(val source: TrackSource) : Exception("unavailable: ${source.site}")

    /**
     * The site answered about the title and has no such entry: an id that was deleted, or an id that
     * belongs to another site. Its own line, because "the app was refused" would blame the key.
     */
    class NotOnSite(val source: TrackSource) : Exception("not on site: ${source.site}")

    /** The site answered with an error about the request itself, so it never answered about the title. */
    class Unanswered(val source: TrackSource) : Exception("unanswered: ${source.site}")

    /** The seasons the link knows about, so a site that lists one of them cannot shrink the series. */
    suspend fun seasonsOf(link: TrackLink): List<TrackSeason> = try {
        detail(TrackHit(link.source, link.id, link.title)).seasons
    } catch (t: Throwable) {
        emptyList()
    }

    private data class CachedDetail(val at: Long, val detail: TrackDetail)

    /** The bar and the season list ask for the same entry; one read answers both for ten minutes. */
    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, CachedDetail>()
    private const val DETAIL_TTL = 10 * 60 * 1000L

    suspend fun detail(hit: TrackHit): TrackDetail = withContext(Dispatchers.IO) {
        val key = "${hit.source}|${hit.id}"
        detailCache[key]?.let {
            if (System.currentTimeMillis() - it.at < DETAIL_TTL) return@withContext it.detail
        }
        val fresh = when (hit.source) {
            TrackSource.ANILIST -> anilistDetail(hit)
            TrackSource.SHIKIMORI -> shikiDetail(hit)
            TrackSource.TMDB -> tmdbDetail(hit)
            TrackSource.MAL -> malDetail(hit)
            TrackSource.KITSU -> kitsuDetail(hit)
        }
        if (fresh.seasons.isNotEmpty()) {
            detailCache[key] = CachedDetail(System.currentTimeMillis(), fresh)
        }
        fresh
    }

    // ---- small json helpers -----------------------------------------------------------

    private fun JSONObject.str(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() && it != "null" }

    private fun JSONObject.num(name: String): Int? = optInt(name, 0).takeIf { it > 0 }

    private fun JSONArray.obj(index: Int): JSONObject? = optJSONObject(index)

    /** Inline so a caller may read the next page inside the loop. */
    private inline fun JSONArray.map(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) obj(i)?.let(block)
    }

    private fun dateMillis(year: Int?, month: Int?, day: Int?): Long? {
        val y = year ?: return null
        if (y <= 0) return null
        val calendar = Calendar.getInstance()
        calendar.clear()
        calendar.set(y, (month ?: 1).coerceAtLeast(1) - 1, (day ?: 1).coerceAtLeast(1))
        return calendar.timeInMillis
    }

    private fun isoMillis(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd")
        for (pattern in patterns) {
            try {
                return java.text.SimpleDateFormat(pattern, java.util.Locale.US).parse(text)?.time
            } catch (_: Throwable) {
                // try the next shape
            }
        }
        return null
    }

    private fun dayMillis(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return try {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(text)?.time
        } catch (_: Throwable) {
            null
        }
    }

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

    /**
     * The chain as seasons and their parts.
     *
     * The sites give a chain of entries, not seasons: AniList answers one entry per cours, MAL and
     * Kitsu per season, and the titles are the only place that says which season or which part an
     * entry is. Reading them here replaces the positional renumbering that made a franchise's
     * second cours «الموسم ٢» and its third «الموسم ٣».
     *
     * A title naming a season opens that season. A title naming a part joins the season before it.
     * Neither falls back to the entry's own seasonKey - AniList's season + year, TMDB's season year -
     * and only then to the walk's running count, which is what the positional numbering was.
     *
     * A season that turns out to be one entry is not a part: partNumber stays null and `part` false,
     * so a plain show reads «موسم ١» and never «الجزء ١».
     */
    internal fun foldSeasons(ordered: List<TrackSeason>): List<TrackSeason> {
        if (ordered.isEmpty()) return ordered
        val numbers = mutableListOf<Int>()
        val seasonOfKey = mutableMapOf<String, Int>()
        var running = 0
        var lastSeason = 0
        for (entry in ordered) {
            val namedSeason = TrackTitles.seasonInTitle(entry.title)
            val namedPart = TrackTitles.partInTitle(entry.title)
            val key = entry.seasonKey
            val number = when {
                namedSeason != null -> namedSeason
                namedPart != null && lastSeason > 0 -> lastSeason
                key.isNotBlank() && seasonOfKey.containsKey(key) -> seasonOfKey.getValue(key)
                else -> {
                    running += 1
                    running
                }
            }
            if (running < number) running = number
            if (key.isNotBlank()) seasonOfKey[key] = number
            lastSeason = number
            numbers += number
        }
        val perSeason = numbers.withIndex().groupBy({ it.value }, { it.index })
        return ordered.mapIndexed { index, entry ->
            val season = numbers[index]
            val positions = perSeason.getValue(season)
            val position = positions.indexOf(index) + 1
            // Part 1 keeps the key the entry already had, so a box he hid before this change stays
            // hidden. A later part gets its own key from the site's id and its part number: the two
            // parts of one season must not answer to the same key in the bar or in the hidden set.
            val partKey = if (position > 1) partKey(entry.sourceId, season, position) else entry.key
            if (positions.size > 1) {
                entry.copy(key = partKey, number = season, partNumber = position, part = true)
            } else {
                entry.copy(number = season, partNumber = null, part = false)
            }
        }
    }

    /**
     * A key for part N of a season, in a reserved range no site id can be.
     *
     * Every site id is positive and the readers' fallbacks are -1, -2 and -3, so a part's key cannot
     * land on another box's. The season is part of it: a show whose season 1 and season 3 both aired
     * in two cours had one key for both their second parts, so a single long-press hid two boxes and
     * a red box could drop the other from the list. The site id keeps its low digits only, which is
     * harmless - a franchise's own entries never share a source id, and the season and part carry
     * the rest.
     */
    private fun partKey(sourceId: Long?, season: Int, partNumber: Int): Int {
        val base = ((sourceId ?: 0L) % 100_000L).toInt()
        val offset = base * 10_000 + (season.coerceIn(0, 9_999)) * 10 + partNumber
        return Int.MIN_VALUE + 1_000_000_000 + offset
    }

    private fun sortKey(season: TrackSeason): Int =
        (season.firstAirAt ?: Long.MAX_VALUE).let { if (it == Long.MAX_VALUE) Int.MAX_VALUE else (it / 86_400_000L).toInt() }

    // ---- AniList ----------------------------------------------------------------------

    private val ANILIST_SEARCH = """
        query (${'$'}search: String) {
          Page(perPage: 10) {
            media(search: ${'$'}search, type: ANIME) {
              id
              title { romaji english }
              format
              episodes
              seasonYear
              coverImage { medium }
            }
          }
        }
    """.trimIndent()

    private val ANILIST_DETAIL = """
        query (${'$'}id: Int) {
          Media(id: ${'$'}id, type: ANIME) {
            id
            title { romaji english }
            format
            episodes
            status
            season
            seasonYear
            startDate { year month day }
            nextAiringEpisode { episode airingAt }
            relations {
              edges {
                relationType
                node {
                  id
                  title { romaji english }
                  type
                  episodes
                  status
                  format
                  season
                  seasonYear
                  startDate { year month day }
                  nextAiringEpisode { episode airingAt }
                }
              }
            }
          }
        }
    """.trimIndent()

    /**
     * The airing schedule of the entries a split needs dates for, in one request.
     *
     * AniList is the only one of the five that publishes an instant per episode rather than a date,
     * so a season it says aired in two cours is split on its own times. Asked for only where the
     * split can apply: an entry of twelve or fewer episodes is one cour by definition, and a title
     * that already names a part is never split again.
     */
    private val ANILIST_SCHEDULE = """
        query (${'$'}ids: [Int]) {
          Page(perPage: 50) {
            media(id_in: ${'$'}ids, type: ANIME) {
              id
              airingSchedule(perPage: 100) {
                nodes { episode airingAt }
              }
            }
          }
        }
    """.trimIndent()

    private suspend fun anilistSearch(query: String): List<TrackHit> {
        val body = call("anilist", TrackSource.ANILIST) {
            val response = app.get(
                ANILIST,
                params = mapOf(
                    "query" to ANILIST_SEARCH,
                    "variables" to JSONObject().put("search", query).toString(),
                ),
                cacheTime = 0,
            )
            response.code to response.text
        }
        refuseOnGraphQlErrors(body, TrackSource.ANILIST)
        val media = JSONObject(body).optJSONObject("data")
            ?.optJSONObject("Page")
            ?.optJSONArray("media")
            ?: return emptyList()
        val hits = mutableListOf<TrackHit>()
        media.map { entry -> anilistHit(entry)?.let { hits += it } }
        return hits
    }

    private fun anilistHit(entry: JSONObject): TrackHit? {
        val id = entry.optInt("id", 0)
        if (id == 0) return null
        val title = entry.optJSONObject("title")
        val name = title?.str("romaji") ?: title?.str("english") ?: return null
        val bits = mutableListOf<String>()
        entry.num("seasonYear")?.let { bits += it.toString() }
        entry.str("format")?.let { bits += it.lowercase().replace('_', ' ') }
        entry.num("episodes")?.let { bits += "$it" }
        return TrackHit(
            TrackSource.ANILIST,
            id.toString(),
            name,
            bits.joinToString(" · "),
            entry.optJSONObject("coverImage")?.str("medium"),
            isSeries = entry.str("format") !in NON_SERIES_FORMATS,
            aliases = listOfNotNull(title.str("english"), title.str("romaji")).distinct(),
            episodes = entry.num("episodes"),
        )
    }

    private suspend fun anilistNode(id: Int): JSONObject? {
        val body = call("anilist", TrackSource.ANILIST) {
            val response = app.post(
                ANILIST,
                data = mapOf(
                    "query" to ANILIST_DETAIL,
                    "variables" to JSONObject().put("id", id).toString(),
                ),
            )
            response.code to response.text
        }
        refuseOnGraphQlErrors(body, TrackSource.ANILIST)
        return JSONObject(body).optJSONObject("data")?.optJSONObject("Media")
    }

    private suspend fun anilistDetail(hit: TrackHit): TrackDetail {
        val id = hit.id.toIntOrNull() ?: return TrackDetail(hit)
        val seed = anilistNode(id) ?: return TrackDetail(hit)
        val nodes = LinkedHashMap<Int, JSONObject>()
        nodes[id] = seed
        // The whole franchise, not one hop: a sequel's own sequels are part of the same show, and
        // stopping at the first ring showed two boxes for a six-season series.
        val queue = ArrayDeque(listOf(id))
        // The walk runs one entry past the cap: the entry sitting at the cap has its own sequels
        // read, and a refusal there is what "the list is cut" means. Without that pass a complete
        // twelve-part franchise queued its last entry, never read it, and reported itself cut.
        var blocked = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            var node = nodes[current] ?: continue
            if (!node.has("relations")) {
                node = anilistNode(current) ?: node
                nodes[current] = node
            }
            node.optJSONObject("relations")?.optJSONArray("edges")?.map { edge ->
                val kind = edge.str("relationType") ?: return@map
                // PARENT is the series a spin-off came from, not a season of the spin-off.
                if (kind != "SEQUEL" && kind != "PREQUEL") return@map
                val next = edge.optJSONObject("node") ?: return@map
                if ((next.str("type") ?: "ANIME") != "ANIME") return@map
                if (next.str("format") in NON_SERIES_FORMATS) return@map
                // An entry with no episode count is still a season of the franchise: AniList leaves
                // the count empty on long-runners, and dropping the entry renumbered everything
                // after it, so season 3's dates and finish state landed on the box for season 2.
                val nextId = next.optInt("id", 0)
                if (nextId == 0 || nodes.containsKey(nextId)) return@map
                if (nodes.size >= MAX_CHAIN) {
                    blocked = true
                    return@map
                }
                nodes[nextId] = next
                queue += nextId
            }
            if (blocked) break
        }
        // The dates the split is made of, one request for the entries long enough to be two cours.
        val schedules = anilistSchedules(nodes.values.toList())
        val now = System.currentTimeMillis()
        val ordered = nodes.values
            .flatMap { anilistSeasons(it, schedules[it.optInt("id", 0)], 0, now) }
            .sortedWith(compareBy({ sortKey(it) }, { it.key }))
        val seasons = foldSeasons(ordered)
        return TrackDetail(
            hit,
            seasons,
            seasonCount = seasons.size,
            capped = blocked,
            // The whole walk, not the entry he linked: a chained source links season 1 for a plain
            // title, so its own status says FINISHED while season 4 is airing, and reading that as
            // "the show ended" reopened the page-only gate and dropped the last-season guard.
            stillAiring = nodes.values.any { notEnded(it.str("status")) },
        )
    }

    private fun anilistSeason(node: JSONObject, number: Int): TrackSeason {
        val id = node.optInt("id", 0)
        val total = node.num("episodes")
        val status = node.str("status")
        val next = node.optJSONObject("nextAiringEpisode")
        val nextEpisode = next?.num("episode")
        val nextAirAt = next?.optLong("airingAt", 0L)?.takeIf { it > 0 }?.times(1000)
        val start = node.optJSONObject("startDate")?.let {
            dateMillis(it.num("year"), it.num("month"), it.num("day"))
        }
        val released = when {
            status == "FINISHED" -> total
            nextEpisode != null -> (nextEpisode - 1).coerceAtLeast(0)
            status == "NOT_YET_RELEASED" -> 0
            else -> null
        }
        val finished = status == "FINISHED" ||
                (total != null && released != null && released >= total && next == null)
        return TrackSeason(
            key = if (id != 0) id else -number,
            number = number,
            part = false,
            // The title is what the fold reads to find the season and the part the site itself names:
            // without it a split cour was numbered by position, and two seasons of one year folded
            // into one.
            title = node.optJSONObject("title")?.let { it.str("romaji") ?: it.str("english") },
            total = total,
            released = released,
            nextEpisode = nextEpisode,
            nextAirAt = if (finished) null else nextAirAt,
            firstAirAt = start,
            startsAt = if (status == "NOT_YET_RELEASED") start else null,
            finished = finished,
            // AniList publishes the real airing time, so its countdown keeps its hours.
            dateOnly = false,
            // Stage 0: what this entry is and where it belongs. Filled now, read by nothing yet.
            kind = TrackTitles.kindOf(node.str("format")),
            sourceId = if (id != 0) id.toLong() else null,
            // The site's own season, so two entries that are the same season agree on one key even
            // when neither title names it: "WINTER 2024", else the start year on its own.
            seasonKey = node.str("season")?.let { season ->
                node.num("seasonYear")?.let { year -> "$season $year" }
            } ?: node.optJSONObject("startDate")?.num("year")?.toString() ?: "",
        )
    }

    /** The (episode, airing instant) pairs out of an AniList airingSchedule object. */
    private fun datedFrom(schedule: JSONObject?): List<Pair<Int, Long>> {
        val out = mutableListOf<Pair<Int, Long>>()
        schedule?.optJSONArray("nodes")?.map { node ->
            val episode = node.optInt("episode", 0)
            val at = node.optLong("airingAt", 0L)
            if (episode > 0 && at > 0L) out += episode to at * 1000
        }
        return out
    }

    /** The entries of a franchise a split could apply to, in the order the walk found them. */
    private fun splitCandidates(nodes: Collection<JSONObject>, totalOf: (JSONObject) -> Int?, titleOf: (JSONObject) -> String?): List<JSONObject> =
        nodes.filter { node ->
            val total = totalOf(node)
            total != null && total > CoursSplit.MIN_EPISODES_TO_SPLIT &&
                    TrackTitles.partInTitle(titleOf(node)) == null
        }.take(CoursSplit.MAX_SPLIT_LOOKUPS)

    private suspend fun anilistSchedules(nodes: List<JSONObject>): Map<Int, List<Pair<Int, Long>>> {
        val candidates = splitCandidates(
            nodes,
            { it.num("episodes") },
            { it.optJSONObject("title")?.let { title -> title.str("romaji") ?: title.str("english") } },
        )
        val ids = candidates.map { it.optInt("id", 0) }.filter { it != 0 }
        if (ids.isEmpty()) return emptyMap()
        return try {
            val body = call("anilist", TrackSource.ANILIST) {
                val response = app.post(
                    ANILIST,
                    data = mapOf(
                        "query" to ANILIST_SCHEDULE,
                        "variables" to JSONObject().put("ids", JSONArray(ids)).toString(),
                    ),
                )
                response.code to response.text
            }
            refuseOnGraphQlErrors(body, TrackSource.ANILIST)
            val media = JSONObject(body).optJSONObject("data")
                ?.optJSONObject("Page")
                ?.optJSONArray("media")
                ?: return emptyMap()
            val out = mutableMapOf<Int, List<Pair<Int, Long>>>()
            media.map { entry ->
                val id = entry.optInt("id", 0)
                val dated = datedFrom(entry.optJSONObject("airingSchedule"))
                if (id != 0 && dated.isNotEmpty()) out[id] = dated
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // A schedule that could not be read is a season that is not split, never a lost season.
            emptyMap()
        }
    }

    private fun anilistSeasons(
        node: JSONObject,
        schedule: List<Pair<Int, Long>>?,
        number: Int,
        now: Long,
    ): List<TrackSeason> {
        val base = anilistSeason(node, number)
        if (schedule.isNullOrEmpty()) return listOf(base)
        return CoursSplit.partsOf(base, schedule, now, base.dateOnly) ?: listOf(base)
    }

    // ---- Shikimori --------------------------------------------------------------------

    private val SHIKI_SEARCH = """
        query (${'$'}search: String) {
          animes(search: ${'$'}search, limit: 10, censored: true) {
            id
            name
            russian
            english
            kind
            episodes
            episodesAired
            status
            airedOn { date }
            poster { mainUrl }
          }
        }
    """.trimIndent()

    private val SHIKI_DETAIL = """
        query (${'$'}ids: String) {
          animes(ids: ${'$'}ids, limit: 1) {
            id
            name
            russian
            english
            kind
            episodes
            episodesAired
            status
            airedOn { date }
            nextEpisodeAt
            related {
              relationKind
              anime {
                id
                name
                russian
                english
                kind
                episodes
                episodesAired
                status
                airedOn { date }
                nextEpisodeAt
              }
            }
          }
        }
    """.trimIndent()

    private suspend fun shikiQuery(query: String, variables: JSONObject): String {
        val body = call("shikimori", TrackSource.SHIKIMORI) {
            val response = app.post(
                SHIKI,
                data = mapOf("query" to query, "variables" to variables.toString()),
                headers = mapOf("User-Agent" to UA),
            )
            response.code to response.text
        }
        // Shikimori answers a refused key or a rate limit with 200 and an `errors` body, which used
        // to parse to no data: an empty answer with no site named.
        refuseOnGraphQlErrors(body, TrackSource.SHIKIMORI)
        return body
    }

    /**
     * A GraphQL site answers a refusal with 200 and an `errors` body. That is not "no results": it
     * is the site refusing the app, and it has to reach the bar as such or it reads as an empty bar.
     */
    private fun refuseOnGraphQlErrors(body: String, source: TrackSource) {
        val errors = runCatching { JSONObject(body).optJSONArray("errors") }.getOrNull()
        if (errors == null || errors.length() == 0) return
        // Not every `errors` body is a refusal. A deleted id answers not-found and a malformed query
        // answers a validation error; calling either of those "the site refused the app" told him his
        // key was wrong when it was not. Only auth and rate errors are refusals.
        var refused = false
        var missing = false
        var failed = false
        for (index in 0 until errors.length()) {
            val error = errors.optJSONObject(index) ?: continue
            val status = error.optInt("status", 0)
            val type = (error.optString("type") ?: "").uppercase()
            when {
                status == 401 || status == 403 || status == 429 -> refused = true
                type in REFUSAL_TYPES -> refused = true
                status == 404 || type == "NOT_FOUND" -> missing = true
                else -> failed = true
            }
        }
        if (refused) throw Unavailable(source)
        if (missing) throw NotOnSite(source)
        if (failed) throw Unanswered(source)
    }

    /**
     * The HTTP layer hands back the body of a 429 rather than throwing, so the status has to be
     * read from the response. Two retries with a growing pause, and a 429 that never clears is an
     * exception, never an answer: it must not be remembered as "no site knows this title".
     */
    private suspend fun call(
        host: String = "default",
        source: TrackSource? = null,
        block: suspend () -> Pair<Int, String>,
    ): String {
        var attempt = 0
        while (true) {
            pace(host)
            val (code, text) = block()
            // A refused key is not an answer about the title: the app was not allowed to ask. Said
            // out loud where the result would be shown, and never remembered as a miss.
            if (source != null && (code == 401 || code == 403)) throw Unavailable(source)
            if (code == 429) {
                if (attempt >= 2) {
                    if (source != null) throw Unavailable(source)
                    throw IllegalStateException("429 from the site")
                }
                attempt++
                kotlinx.coroutines.delay(5_000L * attempt)
                continue
            }
            return text
        }
    }

    /**
     * One gate per site for the whole app, not just this chain: Shikimori allows five requests a
     * second, so 150ms between the steps of one chain still breaks the limit when six pages open
     * at once. Everything waits its turn here.
     */
    private val siteGate = kotlinx.coroutines.sync.Mutex()
    private val lastCall = mutableMapOf<String, Long>()

    /** Each site has its own limit: AniList allows thirty a minute, Shikimori five a second. */
    private val hostGapMs = mapOf(
        "anilist" to 2_100L,
        "shikimori" to 320L,
        "tmdb" to 80L,
        "kitsu" to 400L,
        "mal" to 400L,
    )

    private suspend fun pace(host: String = "default") {
        val gap = hostGapMs[host] ?: 260L
        siteGate.withLock {
            val last = lastCall[host] ?: 0L
            val wait = gap - (System.currentTimeMillis() - last)
            if (wait > 0) kotlinx.coroutines.delay(wait)
            lastCall[host] = System.currentTimeMillis()
        }
    }

    private suspend fun shikiSearch(query: String): List<TrackHit> {
        val body = shikiQuery(SHIKI_SEARCH, JSONObject().put("search", query))
        val animes = JSONObject(body).optJSONObject("data")?.optJSONArray("animes")
            ?: return emptyList()
        val hits = mutableListOf<TrackHit>()
        animes.map { entry -> shikiHit(entry)?.let { hits += it } }
        return hits
    }

    private fun shikiHit(entry: JSONObject): TrackHit? {
        val id = entry.str("id") ?: return null
        val name = entry.str("name") ?: entry.str("english") ?: entry.str("russian") ?: return null
        val bits = mutableListOf<String>()
        entry.optJSONObject("airedOn")?.str("date")?.take(4)?.let { bits += it }
        entry.str("kind")?.let { bits += it }
        entry.num("episodes")?.let { bits += "$it" }
        return TrackHit(
            TrackSource.SHIKIMORI,
            id,
            name,
            bits.joinToString(" · "),
            // The site's own poster. Without it every Shikimori row in the search list was an empty
            // square while the same list showed pictures from the other sites: the query never
            // asked for it, so there was nothing to draw.
            entry.optJSONObject("poster")?.str("mainUrl"),
            isSeries = entry.str("kind") in SERIES_KINDS,
            // Shikimori holds the romaji as the name and the English and Russian beside it; a
            // search for "Demon Slayer" has to be able to match on those too.
            aliases = listOfNotNull(entry.str("english"), entry.str("russian")).distinct(),
            episodes = entry.num("episodes"),
        )
    }

    private suspend fun shikiNode(id: String): JSONObject? {
        val body = shikiQuery(SHIKI_DETAIL, JSONObject().put("ids", id))
        return JSONObject(body).optJSONObject("data")?.optJSONArray("animes")?.obj(0)
    }

    private suspend fun shikiDetail(hit: TrackHit): TrackDetail {
        val seed = shikiNode(hit.id) ?: return TrackDetail(hit)
        val nodes = LinkedHashMap<String, JSONObject>()
        nodes[hit.id] = seed
        val queue = ArrayDeque(listOf(hit.id))
        // The walk runs one entry past the cap: the entry sitting at the cap has its own sequels
        // read, and a refusal there is what "the list is cut" means. Without that pass a complete
        // twelve-part franchise queued its last entry, never read it, and reported itself cut.
        var blocked = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            var node = nodes[current] ?: continue
            if (!node.has("related")) {
                node = shikiNode(current) ?: node
                nodes[current] = node
            }
            node.optJSONArray("related")?.map { related ->
                val kind = related.str("relationKind") ?: return@map
                if (kind != "sequel" && kind != "prequel") return@map
                val next = related.optJSONObject("anime") ?: return@map
                if (next.str("kind") !in SERIES_KINDS) return@map
                val nextId = next.str("id") ?: return@map
                if (nodes.containsKey(nextId)) return@map
                if (nodes.size >= MAX_CHAIN) {
                    blocked = true
                    return@map
                }
                nodes[nextId] = next
                queue += nextId
            }
            if (blocked) break
        }
        val ordered = nodes.values
            .map { shikiSeason(it, 0) }
            .sortedWith(compareBy({ sortKey(it) }, { it.key }))
        val seasons = foldSeasons(ordered)
        return TrackDetail(
            hit,
            seasons,
            seasonCount = seasons.size,
            capped = blocked,
            // The whole walk, not the entry he linked: a chained source links season 1 for a plain
            // title, so its own status says FINISHED while season 4 is airing, and reading that as
            // "the show ended" reopened the page-only gate and dropped the last-season guard.
            stillAiring = nodes.values.any { notEnded(it.str("status")) },
        )
    }

    private fun shikiSeason(node: JSONObject, number: Int): TrackSeason {
        val id = node.str("id")?.toIntOrNull() ?: 0
        val total = node.num("episodes")
        val aired = node.num("episodesAired")
        val status = node.str("status")
        val nextAirAt = isoMillis(node.str("nextEpisodeAt"))
        val start = dayMillis(node.optJSONObject("airedOn")?.str("date"))
        val released = when {
            status == "released" -> total ?: aired
            else -> aired
        }
        val finished = status == "released" || (total != null && released != null && released >= total)
        return TrackSeason(
            key = if (id != 0) id else -number,
            number = number,
            part = false,
            // Shikimori's own name for the entry, which carries «2nd Season» or «Часть 2» when the
            // site splits one: the fold reads it instead of counting positions.
            title = node.str("name"),
            total = total,
            released = released,
            nextEpisode = if (nextAirAt != null && released != null) released + 1 else null,
            nextAirAt = if (finished) null else nextAirAt,
            firstAirAt = start,
            startsAt = if (status == "anons") start else null,
            finished = finished,
            // airedOn is a date; nextEpisodeAt carries a time, but the season's own dates are days.
            dateOnly = nextAirAt == null,
            kind = TrackTitles.kindOf(node.str("kind")),
            sourceId = if (id != 0) id.toLong() else null,
            seasonKey = TrackTitles.yearOf(node.optJSONObject("airedOn")?.str("date")),
        )
    }

    // ---- TMDB -------------------------------------------------------------------------

    private suspend fun tmdbGet(path: String): String = call("tmdb", TrackSource.TMDB) {
        val response = app.get("$TMDB_API$path", cacheTime = 0)
        response.code to response.text
    }

    private suspend fun tmdbSearch(query: String): List<TrackHit> {
        if (!isAvailable(TrackSource.TMDB)) throw NotConfigured(TrackSource.TMDB)
        val body = tmdbGet("/search/tv?api_key=${BuildConfig.TMDB_KEY}&language=en-US&query=${encode(query)}")
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val hits = mutableListOf<TrackHit>()
        results.map { entry ->
            val id = entry.optInt("id", 0)
            if (id == 0) return@map
            val name = entry.str("name") ?: return@map
            val bits = mutableListOf<String>()
            entry.str("first_air_date")?.take(4)?.takeIf { it.length == 4 }?.let { bits += it }
            val poster = entry.str("poster_path")?.let { "https://image.tmdb.org/t/p/w185$it" }
            hits += TrackHit(
                TrackSource.TMDB,
                id.toString(),
                name,
                bits.joinToString(" · "),
                poster,
                aliases = listOfNotNull(entry.str("original_name")).distinct(),
            )
        }
        return hits
    }

    /** One season as TMDB's own list gives it: its number, its episode count, and its air date. */
    private data class TmdbSeasonEntry(
        val number: Int,
        val count: Int,
        val airDate: Long?,
        val name: String? = null,
    )

    private suspend fun tmdbDetail(hit: TrackHit): TrackDetail {
        if (!isAvailable(TrackSource.TMDB)) throw NotConfigured(TrackSource.TMDB)
        val tvId = hit.id.toIntOrNull() ?: return TrackDetail(hit)
        val body = tmdbGet("/tv/$tvId?api_key=${BuildConfig.TMDB_KEY}&language=en-US")
        val show = JSONObject(body)
        val seasonsJson = show.optJSONArray("seasons") ?: return TrackDetail(hit)
        val now = System.currentTimeMillis()
        // A show still in production has not ended its last season: its episode list stops at what
        // has aired, and reading "no future episode" as "finished" struck a season that is running.
        val inProduction = show.optBoolean("in_production") || show.str("status") == "Returning Series"
        // The next episode the show itself announces. A season's own list can be missing it, and
        // the show-level field is the one TMDB keeps up to date.
        val nextUp = show.optJSONObject("next_episode_to_air")
        val nextUpSeason = nextUp?.optInt("season_number", 0) ?: 0
        val nextUpEpisode = nextUp?.optInt("episode_number", 0) ?: 0
        val nextUpAt = dayMillis(nextUp?.str("air_date"))
        // Every season the series has, before any of them is read: which one is airing decides
        // which one must survive the cap.
        val all = mutableListOf<TmdbSeasonEntry>()
        seasonsJson.map { season ->
            val number = season.optInt("season_number", 0)
            if (number <= 0) return@map
            val count = season.optInt("episode_count", 0)
            if (count <= 0) return@map
            all += TmdbSeasonEntry(
                number, count, dayMillis(season.str("air_date")), season.str("name")
            )
        }
        if (all.isEmpty()) return TrackDetail(hit)
        val sorted = all.sortedBy { it.number }
        val airing = sorted.lastOrNull { (it.airDate ?: 0L) <= now }?.number
        val chosen = if (sorted.size <= MAX_TMDB_SEASONS) {
            sorted
        } else {
            val keep = sorted.take(MAX_TMDB_SEASONS - 1).toMutableList()
            sorted.firstOrNull { it.number == airing }?.let { live ->
                if (keep.none { it.number == live.number }) keep += live
            }
            keep.sortedBy { it.number }
        }
        val seasons = chosen.map { entry ->
            tmdbSeasons(tvId, entry.number, entry.count, now, entry.airDate, entry.name).map { box ->
                if (entry.number == nextUpSeason && nextUpAt != null && nextUpEpisode > 0) {
                    box.copy(
                        nextAirAt = nextUpAt,
                        nextEpisode = nextUpEpisode,
                        finished = false,
                    )
                } else box
            }
        }.flatten()
        val truncated = if (sorted.size > chosen.size) MAX_TMDB_SEASONS else null
        return TrackDetail(
            hit,
            seasons.sortedBy { it.number },
            truncatedAt = truncated,
            seasonCount = sorted.size,
            // Passed up rather than applied here: a season the page is still listing is judged by
            // the page, and only a season the page is silent about falls back to the show's flag.
            stillAiring = inProduction,
        )
    }

    private suspend fun tmdbSeasons(
        tvId: Int,
        number: Int,
        count: Int,
        now: Long,
        seasonAirDate: Long?,
        seasonName: String? = null,
    ): List<TrackSeason> {
        val body = tmdbGet("/tv/$tvId/season/$number?api_key=${BuildConfig.TMDB_KEY}&language=en-US")
        val episodes = JSONObject(body).optJSONArray("episodes")
        val dated = mutableListOf<Pair<Int, Long>>()
        episodes?.map { episode ->
            val epNumber = episode.optInt("episode_number", 0)
            val at = dayMillis(episode.str("air_date")) ?: return@map
            dated += epNumber to at
        }
        // TMDB publishes every episode's date, so a season that aired as two cours is split here
        // without a single extra request. The split itself is the shared builder every other source
        // uses, so the four paths cannot drift apart on counts, on the next episode or on a part's
        // own episode numbers. Its keys are built here because TMDB's seasons are never renumbered
        // by the fold, which is where the other four get theirs.
        val base = tmdbSeasonOf(tvId, number, count, dated, now, seasonAirDate, seasonName)
        return CoursSplit.partsOf(base, dated, now, base.dateOnly) { part ->
            if (part == 1) number else partKey(tvId.toLong(), number, part)
        } ?: listOf(base)
    }

    /** One TMDB season as the whole season it is: the split into cours is [CoursSplit.partsOf]'s. */
    private fun tmdbSeasonOf(
        tvId: Int,
        number: Int,
        count: Int,
        dated: List<Pair<Int, Long>>,
        now: Long,
        seasonAirDate: Long?,
        seasonName: String?,
    ): TrackSeason {
        // An air_date is a day: an episode airing today is not aired yet and is still the next one,
        // so every comparison here is against the end of that day. Against the instant, a finale was
        // struck the morning it aired and today's episode lost its red box.
        val next = dated.filter { it.second + DAY_MS > now }.minByOrNull { it.second }
        return TrackSeason(
            key = number,
            number = number,
            part = false,
            // TMDB's own season name, for the same reason as the four above; its numbers are real
            // season numbers already, so the fold finds the same answer with or without it.
            title = seasonName,
            total = count,
            released = dated.count { it.second + DAY_MS <= now },
            nextEpisode = next?.first,
            nextAirAt = next?.second,
            firstAirAt = dated.minByOrNull { it.second }?.second,
            finished = dated.isNotEmpty() && dated.all { it.second + DAY_MS <= now } &&
                    dated.size >= count,
            dateOnly = true,
            kind = "series",
            sourceId = tvId.toLong(),
            seasonKey = TrackTitles.yearOfMillis(seasonAirDate),
            // The episodes this season holds, so a part of it can be told from its other part.
            firstEpisode = dated.minOfOrNull { it.first },
            lastEpisode = dated.maxOfOrNull { it.first },
        )
    }

    // ---- MyAnimeList ------------------------------------------------------------------

    private suspend fun malGet(path: String): String = call("mal", TrackSource.MAL) {
        val response = app.get(
            "$MAL_API$path",
            headers = mapOf("X-MAL-CLIENT-ID" to BuildConfig.MAL_KEY),
            cacheTime = 0,
        )
        response.code to response.text
    }

    private suspend fun malSearch(query: String): List<TrackHit> {
        if (!isAvailable(TrackSource.MAL)) throw NotConfigured(TrackSource.MAL)
        val body = malGet("/anime?q=${encode(query)}&limit=10&fields=id,title,num_episodes,start_date,media_type,main_picture")
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val hits = mutableListOf<TrackHit>()
        data.map { row ->
            val node = row.optJSONObject("node") ?: return@map
            val id = node.optInt("id", 0)
            val name = node.str("title") ?: return@map
            val bits = mutableListOf<String>()
            node.str("start_date")?.take(4)?.takeIf { it.length == 4 }?.let { bits += it }
            node.str("media_type")?.let { bits += it }
            node.num("num_episodes")?.let { bits += "$it" }
            hits += TrackHit(
                TrackSource.MAL,
                id.toString(),
                name,
                bits.joinToString(" · "),
                node.optJSONObject("main_picture")?.str("medium"),
                isSeries = node.str("media_type") == "tv",
                episodes = node.num("num_episodes"),
            )
        }
        return hits
    }

    private suspend fun malNode(id: String): JSONObject? {
        val body = malGet("/anime/$id?fields=id,title,num_episodes,status,start_date,end_date,media_type,related_anime")
        return JSONObject(body)
    }

    private suspend fun malDetail(hit: TrackHit): TrackDetail {
        if (!isAvailable(TrackSource.MAL)) throw NotConfigured(TrackSource.MAL)
        val seed = malNode(hit.id) ?: return TrackDetail(hit)
        val nodes = LinkedHashMap<String, JSONObject>()
        nodes[hit.id] = seed
        val queue = ArrayDeque(listOf(hit.id))
        // The walk runs one entry past the cap: the entry sitting at the cap has its own sequels
        // read, and a refusal there is what "the list is cut" means. Without that pass a complete
        // twelve-part franchise queued its last entry, never read it, and reported itself cut.
        var blocked = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            var node = nodes[current] ?: continue
            if (!node.has("related_anime")) {
                node = malNode(current) ?: node
                nodes[current] = node
            }
            node.optJSONArray("related_anime")?.map { related ->
                val kind = related.str("relation_type") ?: return@map
                if (kind != "sequel" && kind != "prequel") return@map
                val next = related.optJSONObject("node") ?: return@map
                if (next.str("media_type") != null && next.str("media_type") != "tv") return@map
                val nextId = next.optInt("id", 0).toString()
                if (nextId == "0" || nodes.containsKey(nextId)) return@map
                if (nodes.size >= MAX_CHAIN) {
                    blocked = true
                    return@map
                }
                nodes[nextId] = next
                queue += nextId
            }
            if (blocked) break
        }
        // MyAnimeList's own API publishes no episode dates, so a season that aired as two cours
        // cannot be told apart from it. AniList keeps the same series under the id it calls idMal,
        // and one request for all of them is enough - the same trick its own next-episode line uses.
        val schedules = anilistSchedulesByMal(nodes.values.toList())
        val now = System.currentTimeMillis()
        val ordered = nodes.values
            .flatMap { malSeasons(it, schedules[it.optInt("id", 0)], 0, now) }
            .sortedWith(compareBy({ sortKey(it) }, { it.key }))
        val seasons = foldSeasons(ordered)
        // MyAnimeList publishes a weekly broadcast slot, not the date of the next episode.
        val note = if (seasons.any { it.nextAirAt == null && !it.finished }) {
            com.lagradost.cloudstream3.R.string.tracking_mal_no_times
        } else null
        return TrackDetail(
            hit,
            seasons,
            seasonCount = seasons.size,
            noteRes = note,
            capped = blocked,
            // The whole walk, not the entry he linked: a chained source links season 1 for a plain
            // title, so its own status says FINISHED while season 4 is airing, and reading that as
            // "the show ended" reopened the page-only gate and dropped the last-season guard.
            stillAiring = nodes.values.any { notEnded(it.str("status")) },
        )
    }

    private fun malSeason(node: JSONObject, number: Int): TrackSeason {
        val id = node.optInt("id", 0)
        val total = node.num("num_episodes")
        val status = node.str("status")
        val start = dayMillis(node.str("start_date"))
        val released = if (status == "finished_airing") total else null
        return TrackSeason(
            key = if (id != 0) id else -number,
            number = number,
            part = false,
            title = node.str("title"),
            total = total,
            released = released,
            firstAirAt = start,
            startsAt = if (status == "not_yet_aired") start else null,
            finished = status == "finished_airing",
            // A start_date is a day and MyAnimeList publishes no time at all.
            dateOnly = true,
            kind = TrackTitles.kindOf(node.str("media_type")),
            sourceId = if (id != 0) id.toLong() else null,
            seasonKey = TrackTitles.yearOf(node.str("start_date")),
        )
    }

    /** The AniList query that gives an AniList airing schedule for a batch of MyAnimeList ids. */
    private val ANILIST_BY_MAL = """
        query (${'$'}ids: [Int]) {
          Page(perPage: 50) {
            media(idMal_in: ${'$'}ids, type: ANIME) {
              idMal
              airingSchedule(perPage: 100) {
                nodes { episode airingAt }
              }
            }
          }
        }
    """.trimIndent()

    private suspend fun anilistSchedulesByMal(nodes: List<JSONObject>): Map<Int, List<Pair<Int, Long>>> {
        val candidates = splitCandidates(
            nodes,
            { it.num("num_episodes") },
            { it.str("title") },
        )
        val ids = candidates.map { it.optInt("id", 0) }.filter { it != 0 }
        if (ids.isEmpty()) return emptyMap()
        return try {
            val body = call("anilist", TrackSource.ANILIST) {
                val response = app.post(
                    ANILIST,
                    data = mapOf(
                        "query" to ANILIST_BY_MAL,
                        "variables" to JSONObject().put("ids", JSONArray(ids)).toString(),
                    ),
                )
                response.code to response.text
            }
            refuseOnGraphQlErrors(body, TrackSource.ANILIST)
            val media = JSONObject(body).optJSONObject("data")
                ?.optJSONObject("Page")
                ?.optJSONArray("media")
                ?: return emptyMap()
            val out = mutableMapOf<Int, List<Pair<Int, Long>>>()
            media.map { entry ->
                val idMal = entry.optInt("idMal", 0)
                val dated = datedFrom(entry.optJSONObject("airingSchedule"))
                if (idMal != 0 && dated.isNotEmpty()) out[idMal] = dated
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun malSeasons(
        node: JSONObject,
        schedule: List<Pair<Int, Long>>?,
        number: Int,
        now: Long,
    ): List<TrackSeason> {
        val base = malSeason(node, number)
        if (schedule.isNullOrEmpty()) return listOf(base)
        return CoursSplit.partsOf(base, schedule, now, base.dateOnly) ?: listOf(base)
    }

    // ---- Kitsu ------------------------------------------------------------------------

    private suspend fun kitsuGet(path: String): String = call("kitsu", TrackSource.KITSU) {
        val response = app.get(
            "$KITSU$path",
            headers = mapOf("Accept" to "application/vnd.api+json"),
            cacheTime = 0,
        )
        response.code to response.text
    }

    private suspend fun kitsuSearch(query: String): List<TrackHit> {
        val body = kitsuGet("/anime?filter[text]=${encode(query)}&page[limit]=10")
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val hits = mutableListOf<TrackHit>()
        data.map { row -> kitsuHit(row)?.let { hits += it } }
        return hits
    }

    private fun kitsuHit(row: JSONObject): TrackHit? {
        val id = row.str("id") ?: return null
        val attributes = row.optJSONObject("attributes") ?: return null
        val titles = attributes.optJSONObject("titles")
        val name = attributes.str("canonicalTitle")
            ?: titles?.str("en")
            ?: titles?.str("en_jp")
            ?: titles?.str("ja_jp")
            ?: return null
        val bits = mutableListOf<String>()
        attributes.str("startDate")?.take(4)?.takeIf { it.length == 4 }?.let { bits += it }
        attributes.str("subtype")?.let { bits += it }
        attributes.num("episodeCount")?.let { bits += "$it" }
        val poster = attributes.optJSONObject("posterImage")?.str("medium")
        return TrackHit(
            TrackSource.KITSU,
            id,
            name,
            bits.joinToString(" · "),
            poster,
            isSeries = attributes.str("subtype")?.lowercase() == "tv",
            aliases = listOfNotNull(titles?.str("en"), titles?.str("en_jp"), titles?.str("ja_jp"))
                .distinct(),
            episodes = attributes.num("episodeCount"),
        )
    }

    private suspend fun kitsuAttributes(id: String): JSONObject? {
        val body = kitsuGet("/anime/$id")
        return JSONObject(body).optJSONObject("data")?.optJSONObject("attributes")
    }

    /** The ids this entry is a sequel or prequel of, read from the relationship's own data id. */
    private suspend fun kitsuNeighbours(id: String): List<String> {
        val text = kitsuGet("/anime/$id/media-relationships?include=destination&page[limit]=20")
        val links = JSONObject(text).optJSONArray("data") ?: return emptyList()
        val ids = mutableListOf<String>()
        links.map { link ->
            val role = link.optJSONObject("attributes")?.str("role") ?: return@map
            if (role != "sequel" && role != "prequel") return@map
            // The relationship points at the other anime by id; the old code read the related
            // *link* and compared it with anime ids, which could never match.
            val destination = link.optJSONObject("relationships")
                ?.optJSONObject("destination")
                ?.optJSONObject("data")
                ?.str("id")
                ?: return@map
            ids += destination
        }
        return ids
    }

    private suspend fun kitsuDetail(hit: TrackHit): TrackDetail {
        val seed = kitsuAttributes(hit.id) ?: return TrackDetail(hit)
        val nodes = LinkedHashMap<String, JSONObject>()
        nodes[hit.id] = seed
        val queue = ArrayDeque(listOf(hit.id))
        // The walk runs one entry past the cap: the entry sitting at the cap has its own sequels
        // read, and a refusal there is what "the list is cut" means. Without that pass a complete
        // twelve-part franchise queued its last entry, never read it, and reported itself cut.
        var blocked = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val next = try {
                kitsuNeighbours(current)
            } catch (t: Throwable) {
                emptyList()
            }
            next.forEach { id ->
                if (!nodes.containsKey(id)) {
                    try {
                        kitsuAttributes(id)?.let { attributes ->
                            // A special or an OVA is not a season, and one of them could take the
                            // red box on a franchise that has nothing airing.
                            if (attributes.str("subtype")?.lowercase() in SERIES_KINDS) {
                                if (nodes.size >= MAX_CHAIN) {
                                    blocked = true
                                    return@forEach
                                }
                                nodes[id] = attributes
                                queue += id
                            }
                        }
                    } catch (_: Throwable) {
                        // a broken sequel link must not lose the entry he picked
                    }
                }
            }
            if (blocked) break
        }
        // Kitsu has its own episodes endpoint, and its airdates are usually empty: a first page
        // with no dates at all stops the lookup instead of paging a season that cannot be split.
        val schedules = kitsuSchedules(nodes)
        val now = System.currentTimeMillis()
        val ordered = nodes.entries
            .flatMap { (id, attributes) -> kitsuSeasons(attributes, schedules[id], 0, now) }
            .sortedWith(compareBy({ sortKey(it) }, { it.key }))
        val seasons = foldSeasons(ordered)
        val note = if (seasons.any { it.nextAirAt == null && !it.finished }) {
            com.lagradost.cloudstream3.R.string.tracking_kitsu_no_times
        } else null
        return TrackDetail(
            hit,
            seasons,
            seasonCount = seasons.size,
            noteRes = note,
            capped = blocked,
            // The whole walk, not the entry he linked: a chained source links season 1 for a plain
            // title, so its own status says FINISHED while season 4 is airing, and reading that as
            // "the show ended" reopened the page-only gate and dropped the last-season guard.
            stillAiring = nodes.values.any { notEnded(it.str("status")) },
        )
    }

    private fun kitsuSeason(attributes: JSONObject, number: Int): TrackSeason {
        val total = attributes.num("episodeCount")
        val status = attributes.str("status")
        val start = isoMillis(attributes.str("startDate"))
        val nextRelease = isoMillis(attributes.str("nextRelease"))
        // Kitsu publishes how many episodes have aired as currentEpisode, so an airing season can
        // say how far along it is instead of showing a total and nothing else.
        val current = attributes.num("currentEpisode")
        val released = when {
            status == "finished" -> total
            current != null -> current
            else -> null
        }
        val finished = status == "finished"
        return TrackSeason(
            // Positive on purpose: a negative key collided with the note boxes' own keys.
            key = kotlin.math.abs((attributes.str("slug") ?: "k$number").hashCode()),
            number = number,
            part = false,
            title = attributes.str("canonicalTitle")
                ?: attributes.optJSONObject("titles")?.str("en"),
            total = total,
            released = released,
            // Kitsu keeps a stale nextRelease on a finished show, which would take the red box.
            nextAirAt = if (finished) null else nextRelease,
            nextEpisode = if (!finished && nextRelease != null && released != null) released + 1 else null,
            firstAirAt = start,
            startsAt = if (status == "upcoming") start else null,
            finished = finished,
            // Kitsu's start and release dates are days, not times.
            dateOnly = true,
            kind = TrackTitles.kindOf(attributes.str("subtype")),
            sourceId = attributes.str("id")?.toLongOrNull()
                ?: attributes.str("slug")?.hashCode()?.toLong(),
            seasonKey = TrackTitles.yearOf(attributes.str("startDate")),
        )
    }

    /** How many episodes Kitsu's episodes endpoint returns at a time. */
    private const val KITSU_EPISODE_PAGE = 20

    /** How many of those pages one entry is worth before the split gives up on its dates. */
    private const val KITSU_EPISODE_PAGES = 5

    private suspend fun kitsuEpisodeDates(id: String, total: Int?): List<Pair<Int, Long>> {
        val out = mutableListOf<Pair<Int, Long>>()
        var offset = 0
        repeat(KITSU_EPISODE_PAGES) {
            val body = kitsuGet(
                "/anime/$id/episodes?page[limit]=$KITSU_EPISODE_PAGE&page[offset]=$offset"
            )
            val data = JSONObject(body).optJSONArray("data") ?: return out
            if (data.length() == 0) return out
            var added = 0
            data.map { row ->
                val attributes = row.optJSONObject("attributes") ?: return@map
                val number = attributes.optInt("number", 0)
                val at = isoMillis(attributes.str("airdate")) ?: return@map
                if (number <= 0) return@map
                out += number to at
                added += 1
            }
            // An entry whose episodes carry no airdates is the normal case here: stop at the first
            // page that says nothing rather than spending four more requests to learn it again.
            if (added == 0) return out
            if (total != null && out.size >= total) return out
            offset += KITSU_EPISODE_PAGE
        }
        return out
    }

    private suspend fun kitsuSchedules(nodes: Map<String, JSONObject>): Map<String, List<Pair<Int, Long>>> {
        val out = mutableMapOf<String, List<Pair<Int, Long>>>()
        var looked = 0
        for ((id, attributes) in nodes) {
            if (looked >= CoursSplit.MAX_SPLIT_LOOKUPS) break
            val total = attributes.num("episodeCount")
            if (total == null || total <= CoursSplit.MIN_EPISODES_TO_SPLIT) continue
            val title = attributes.str("canonicalTitle")
                ?: attributes.optJSONObject("titles")?.str("en")
            if (TrackTitles.partInTitle(title) != null) continue
            looked += 1
            val dated = try {
                kitsuEpisodeDates(id, total)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
            if (dated.isNotEmpty()) out[id] = dated
        }
        return out
    }

    private fun kitsuSeasons(
        attributes: JSONObject,
        schedule: List<Pair<Int, Long>>?,
        number: Int,
        now: Long,
    ): List<TrackSeason> {
        val base = kitsuSeason(attributes, number)
        if (schedule.isNullOrEmpty()) return listOf(base)
        return CoursSplit.partsOf(base, schedule, now, base.dateOnly) ?: listOf(base)
    }
}
