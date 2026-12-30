package com.lagradost.cloudstream3.metaproviders

import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.ProviderType
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.syncproviders.SyncIdName
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkPlayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One title of «آخر التحديثات», as the sweep needs it: the ids that open it on a source without a
 * search, and the names to search with when the ids cannot be used.
 */
data class LatestTarget(
    /** TMDB's imdb id for the title, when TMDB has one. The one path that works for Arabic names. */
    val imdbId: String?,
    val tmdbId: Int,
    /** The Arabic title, which is what the row showed him. */
    val title: String,
    /** TMDB's original title, which is often what an Arabic source indexes instead. */
    val originalTitle: String?,
    val year: Int?,
    /** The season, or null for a film. */
    val season: Int?,
    /** The episode, or null for a film. */
    val episode: Int?,
)

/**
 * Marks a page whose description is not in Arabic yet.
 *
 * Set by a provider that could only get an English overview. The result screen translates it on the
 * device and replaces the text when the answer lands, so the page never waits on a model download
 * and an English description is what he sees if the translation never comes.
 */
const val PLOT_NEEDS_ARABIC = "plot_needs_arabic"

/** How long one source gets before the sweep moves on without it. */
private const val PER_SOURCE_BUDGET_MS = 8_000L

/** How many sources are asked at once. Twenty at eight seconds each, four at a time, is the 40s. */
private const val SWEEP_WIDTH = 4

/** How long a resolved page url is reused, so episode 6 does not search for the show episode 5 did. */
private const val SHOW_URL_TTL_MS = 20 * 60_000L

/**
 * How long "nobody has this" is remembered. Short on purpose: a source that gains the title, or a
 * network that comes back, must not need the app restarted.
 */
private const val NO_SOURCE_TTL_MS = 5 * 60_000L

private data class ResolvedUrl(val url: String, val at: Long)

/** The page a title opened on, per source and season, for the length of one watch. */
private val showUrlCache = ConcurrentHashMap<String, ResolvedUrl>()

/** When a title was last swept with nothing found, per title and season. */
private val noSourceCache = ConcurrentHashMap<String, Long>()

/** A retry after the player's own clear-cache must sweep again, not read a memo. */
fun clearSourceBridgeCaches() {
    showUrlCache.clear()
    noSourceCache.clear()
}

private fun now(): Long = unixTimeMS

/**
 * Plays a title of «آخر التحديثات» from the sources he has installed.
 *
 * The detail page is TMDB's, so nothing here is about showing a title: it is about finding which of
 * his sources carries it and handing the player that source's own links. The sweep opens each
 * candidate on the id first (imdb, when the source supports it) and only searches when it cannot,
 * because an Arabic TMDB title often is not the name an Arabic source indexes.
 *
 * Never throws: one source that hangs, throws or answers nonsense costs its own budget and nothing
 * else, and the links of the others still reach the player as they arrive.
 */
suspend fun sweepSources(
    target: LatestTarget,
    self: MainAPI,
    isCasting: Boolean,
    callback: (ExtractorLink) -> Unit,
    subtitleCallback: (SubtitleFile) -> Unit,
    candidates: List<MainAPI> = candidatesFor(self, target),
): Boolean {
    // Season 0 is not a season: a special has no episode to land on.
    if (target.season != null && target.season <= 0) return false
    val memoKey = "${target.title}|${target.season ?: -1}"
    val memoAt = noSourceCache[memoKey]
    if (memoAt != null && now() - memoAt < NO_SOURCE_TTL_MS) return false

    val found = AtomicBoolean(false)
    val gate = Semaphore(SWEEP_WIDTH)
    candidates.amap { api ->
        gate.withPermit {
            askOne(api, target, isCasting, found, callback, subtitleCallback)
        }
    }

    val any = found.get()
    if (any) noSourceCache.remove(memoKey) else noSourceCache[memoKey] = now()
    return any
}

/**
 * The installed sources that could carry this title.
 *
 * Meta providers are excluded or the sweep would re-enter one and loop. The language is not
 * filtered on: his sources are a mix, and a language filter would drop most of them.
 */
internal fun candidatesFor(self: MainAPI, target: LatestTarget): List<MainAPI> {
    val wanted = if (target.season == null) {
        setOf(TvType.Movie)
    } else {
        setOf(TvType.TvSeries, TvType.Anime, TvType.OVA, TvType.Cartoon)
    }
    return apis.filter { api ->
        api !== self &&
                api.name.isNotBlank() &&
                api.name != self.name &&
                api.providerType != ProviderType.MetaProvider &&
                api.supportedTypes.any { it in wanted }
    }
}

private suspend fun askOne(
    api: MainAPI,
    target: LatestTarget,
    isCasting: Boolean,
    found: AtomicBoolean,
    callback: (ExtractorLink) -> Unit,
    subtitleCallback: (SubtitleFile) -> Unit,
) {
    val started = now()
    var links = 0
    var where = "no match"
    try {
        val url = resolve(api, target) ?: return
        where = url
        val page = api.load(url) ?: return
        val data = dataFor(page, target) ?: return
        withTimeoutOrNull(PER_SOURCE_BUDGET_MS) {
            api.loadLinks(data, isCasting, subtitleCallback) { link ->
                links += 1
                found.set(true)
                callback(withProvenance(link, api))
            }
        }
    } catch (e: CancellationException) {
        // A cancelled sweep is cancelled, not a source that failed.
        throw e
    } catch (t: Throwable) {
        logError(t)
    } finally {
        // One line per source, so a log he sends says which source failed and where.
        println("[latest] ${api.name} · $where · ${now() - started}ms · $links")
    }
}

/**
 * The link, saying which source it came from.
 *
 * The player shows the link's source, so a stream that will not play is traceable to the source it
 * came from instead of looking like the app's own failure. A playlist link is left alone: it carries
 * a list rather than a url and rebuilding it would drop that.
 */
private fun withProvenance(link: ExtractorLink, api: MainAPI): ExtractorLink {
    if (link is ExtractorLinkPlayList) return link
    @Suppress("DEPRECATION")
    return ExtractorLink(
        source = "${api.name} · ${link.source}",
        name = link.name,
        url = link.url,
        referer = link.referer,
        quality = link.quality,
        headers = link.headers,
        extractorData = link.extractorData,
        type = link.type,
        audioTracks = link.audioTracks,
    )
}

/** The url this source opens the title on: its own id path first, then a title search. */
private suspend fun resolve(api: MainAPI, target: LatestTarget): String? {
    val imdb = target.imdbId
    if (imdb != null && api.supportedSyncNames.contains(SyncIdName.Imdb)) {
        runCatching { api.getLoadUrl(SyncIdName.Imdb, imdb) }.getOrNull()?.let { return it }
    }
    val key = "${api.name}|${target.title}|${target.season ?: -1}"
    showUrlCache[key]?.let { cached ->
        if (now() - cached.at < SHOW_URL_TTL_MS) return cached.url
    }
    val hit = search(api, target.title, target.year)
        ?: target.originalTitle?.takeIf { it != target.title }?.let {
            search(api, it, target.year)
        }
        ?: return null
    showUrlCache[key] = ResolvedUrl(hit.url, now())
    return hit.url
}

private suspend fun search(api: MainAPI, title: String, year: Int?): SearchResponse? {
    if (title.isBlank()) return null
    val hits = runCatching { api.search(title, 1)?.items }.getOrNull() ?: return null
    val wanted = normalize(title)
    if (wanted.isEmpty()) return null
    return hits.mapNotNull { hit ->
        val name = normalize(hit.name)
        val rank = when {
            name == wanted -> 3
            name.startsWith(wanted) || wanted.startsWith(name) -> 2
            else -> 0
        }
        if (rank == 0) null else Triple(hit, rank, year != null && hit.yearOrNull() == year)
    }.sortedWith(
        // The name decides first: a result whose name is exactly the title is the title, whatever
        // year it carries, and a year only separates two results that match the name equally well.
        compareByDescending<Triple<SearchResponse, Int, Boolean>> { it.second }
            .thenByDescending { it.third }
    ).firstOrNull()?.first
}

/** A search result's year: only the two kinds that carry one have it. */
private fun SearchResponse.yearOrNull(): Int? = when (this) {
    is MovieSearchResponse -> year
    is TvSeriesSearchResponse -> year
    else -> null
}

/** Letters and digits only, in any script: Arabic titles must survive this untouched. */
internal fun normalize(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }

/** The blob the source's own `loadLinks` wants for the episode the row is about. */
internal fun dataFor(page: LoadResponse, target: LatestTarget): String? = when (page) {
    is MovieLoadResponse -> page.dataUrl
    is TvSeriesLoadResponse -> episodeFor(page.episodes, target)
    is AnimeLoadResponse -> episodeFor(page.episodes.values.flatten(), target)
    else -> null
}

/**
 * The episode the row is about, or null rather than a guess.
 *
 * A source that numbers each season from 1 matches on the season and the episode. A source that
 * lists one season with no numbers at all is matched by position, which is what the app's own
 * resume does. Anything else is skipped: playing the wrong episode is worse than playing none.
 */
internal fun episodeFor(episodes: List<Episode>, target: LatestTarget): String? {
    val season = target.season ?: return null
    val number = target.episode ?: return null
    if (episodes.isEmpty()) return null
    episodes.firstOrNull { it.season == season && it.episode == number }?.let { return it.data }
    // A source that numbers one season and leaves the season itself unsaid: position is the only
    // match it offers, and it is the match the app's own resume makes - but only for a first
    // season. Counting positions on any other season plays that source's season one.
    if (season == 1 && episodes.all { it.season == null }) {
        return episodes.getOrNull(number - 1)?.data
    }
    if (season == 1) {
        return episodes.firstOrNull { it.season == null && it.episode == number }?.data
    }
    return null
}
