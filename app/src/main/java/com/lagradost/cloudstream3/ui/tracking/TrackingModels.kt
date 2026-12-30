package com.lagradost.cloudstream3.ui.tracking

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount

/**
 * The five places the tracking sheet reads from. They carry information about a series, not
 * streams: the follow button's picker stays the place where a playable site is chosen.
 */
enum class TrackSource(val site: String) {
    ANILIST("AniList"),
    SHIKIMORI("Shikimori"),
    TMDB("TMDB"),
    MAL("MyAnimeList"),
    KITSU("Kitsu");

    companion object {
        fun fromKey(key: String): TrackSource? =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
    }
}

/** One search result: which site it came from, its own id there, and what the row shows. */
data class TrackHit(
    val source: TrackSource,
    val id: String,
    val title: String,
    val detail: String = "",
    val poster: String? = null,
    /** False for a film, an OVA or a special: those must never stand in for a series. */
    val isSeries: Boolean = true,
    /** Other names the same site gives the entry, so a title in either language can match. */
    val aliases: List<String> = emptyList(),
    /** How many episodes the entry has, when the site says so; used to break ties. */
    val episodes: Int? = null,
)

/**
 * One season or part of a series, in the one shape every site is squeezed into. A field a site
 * does not publish stays null and the sheet says so, rather than filling it from another site.
 */
data class TrackSeason(
    val key: Int,
    /** The season number he sees, not the position in the walk. */
    val number: Int,
    /** True when this entry is part N of its season: partNumber above 1, or a season in parts. */
    val part: Boolean,
    val title: String? = null,
    val total: Int? = null,
    val released: Int? = null,
    val nextEpisode: Int? = null,
    val nextAirAt: Long? = null,
    val firstAirAt: Long? = null,
    /** When a part that has not started yet is due to start. */
    val startsAt: Long? = null,
    /**
     * True when the site publishes dates, not times. Its midnight is the day an episode airs, so a
     * countdown to it must count whole days rather than hours the site never gave.
     */
    val dateOnly: Boolean = false,
    val finished: Boolean = false,
    /**
     * The site's own name for the season, so the same season is one box on every entry.
     *
     * The four fields below sit at the end on purpose: they are additive, and a caller that builds
     * a season positionally - the render tests do - must keep compiling.
     */
    val seasonKey: String = "",
    /** The part this entry is of its season, or null when the season is not split. */
    val partNumber: Int? = null,
    /** "series", "movie", "ova", "special" or "music", in the one vocabulary TrackTitles.kindOf sets. */
    val kind: String = "series",
    /** The site's own id for the entry, so a part's box key can be built from it. */
    val sourceId: Long? = null,
    /**
     * The episodes this box holds, when it holds a range of them rather than the whole season.
     *
     * A season that aired as two cours is one season on the page and two boxes in the bar, and the
     * page knows nothing about the cut: its count is the whole season's, its next-episode date is
     * for whichever half is airing, and his downloads are all filed under the one season number. The
     * range is what tells the two boxes apart - which of them the page's date is for, which of them
     * the page's count judges, and which of his files belong to each.
     *
     * Null on a season that is not split: a whole season holds every episode it has.
     */
    val firstEpisode: Int? = null,
    val lastEpisode: Int? = null,
)

/** Everything one site gives for one entry, and what it could not give. */
data class TrackDetail(
    val hit: TrackHit,
    val seasons: List<TrackSeason> = emptyList(),
    /** Set when the site had more seasons than were read, and how many were read. */
    val truncatedAt: Int? = null,
    /** How many seasons the site says the series has, so a cut list can say what it left out. */
    val seasonCount: Int? = null,
    /** Set when the site's own shape explains a missing field. */
    val noteRes: Int? = null,
    /**
     * True when the site itself has not said the show is over: TMDB's in_production/Returning
     * Series, AniList's RELEASING, Shikimori's ongoing, MAL's currently_airing, Kitsu's current, and
     * an unknown status anywhere. All five set it, because the bar's page-only gate reads it: set by
     * TMDB alone it meant "not returning" on one source and "unknown" on four, and the four let a
     * page-only box strike a season that is still running.
     *
     * The bar uses it only where the page has nothing to say about a season: a season the page is
     * still listing is judged by the page, not by the show's flag.
     */
    val stillAiring: Boolean = true,
    /**
     * True when a franchise was longer than the walk that read it, so the list he sees is the first
     * part of it and not all of it.
     */
    val capped: Boolean = false,
)

/** One season and the parts it is made of, in the order they are watched. */
data class TrackSeasonGroup(val number: Int, val parts: List<TrackSeason>)

/**
 * The flat list as seasons and their parts.
 *
 * The bar and the sheet both walk a flat list, so nothing here changes what they do; this is for
 * the callers that need to say "season 2 has two parts" without walking it twice.
 */
fun List<TrackSeason>.groups(): List<TrackSeasonGroup> =
    groupBy { it.number }
        .map { (number, parts) ->
            TrackSeasonGroup(
                number,
                parts.sortedWith(compareBy({ it.partNumber ?: 0 }, { it.key })),
            )
        }
        .sortedBy { it.number }

/** A link he made on purpose: this series here is that entry there. */
data class TrackLink(val source: TrackSource, val id: String, val title: String) {
    fun encode(): String = "${source.name}|$id|$title"

    companion object {
        fun decode(text: String?): TrackLink? {
            val parts = text?.split('|') ?: return null
            if (parts.size < 3) return null
            val source = TrackSource.fromKey(parts[0]) ?: return null
            return TrackLink(source, parts[1], parts.drop(2).joinToString("|"))
        }
    }
}

/**
 * The link he made, kept per account and per show. The key is the show's title, cleaned up, not
 * the streaming site's own id: the same series on two sites is one show and must keep one link,
 * or the bar would disagree with itself and a hidden season would come back on the other site.
 */
object TrackingLinks {
    private const val FOLDER = "tracking_links"
    private const val MISSES = "tracking_misses"

    /** Which yearful key a page without a year should use, so one show is still one link. */
    private const val INDEX = "tracking_link_index"

    /** How long a title that no site knew is left alone before it is asked again. */
    private const val MISS_TTL = 3L * 24 * 60 * 60 * 1000

    private fun folder() = "$currentAccount/$FOLDER"

    /** The show's key: its title without punctuation, or the series id when there is no title. */
    fun key(seriesId: Int?, title: String?, year: Int? = null): String? {
        val name = title
            ?.lowercase()
            ?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            ?.trim()
            ?.replace(' ', '-')
        // Two remakes of one title are two shows, so the year is part of the key; a page that
        // carries no year still gets a key, and lookup tries the yearless one after it.
        if (!name.isNullOrBlank()) {
            // A title that already carries its year ("black-clover-2017") must not get it twice:
            // that made one show two keys, two links and two hidden sets.
            return if (year != null && !name.endsWith("-$year")) "$name-$year" else name
        }
        return seriesId?.let { "id-$it" }
    }

    fun of(key: String?): TrackLink? {
        if (key == null) return null
        return TrackLink.decode(getKey<String>(folder(), key))
    }

    /** The keys to try for one page: with its year first, then the yearless one. */
    fun keys(seriesId: Int?, title: String?, year: Int?): List<String> =
        listOfNotNull(key(seriesId, title, year), key(seriesId, title, null)).distinct()

    /**
     * The link for one page: the yearful key first, then the yearless one, and finally the key the
     * yearless name points at, so a page reached without a year still finds its own link.
     */
    fun forPage(seriesId: Int?, title: String?, year: Int?): Pair<String, TrackLink>? {
        keys(seriesId, title, year).forEach { key ->
            of(key)?.let { return key to it }
        }
        if (year == null) {
            val plain = key(seriesId, title, null) ?: return null
            val pointed = getKey<String>("$currentAccount/$INDEX", plain) ?: return null
            of(pointed)?.let { return pointed to it }
        }
        return null
    }

    fun save(key: String?, link: TrackLink, plainKey: String? = null) {
        if (key == null) return
        setKey(folder(), key, link.encode())
        if (plainKey != null && plainKey != key) setKey("$currentAccount/$INDEX", plainKey, key)
        // A link he made or one that resolved means the title is known: the miss is spent.
        removeKey("$currentAccount/$MISSES", key)
    }

    fun clear(key: String?) {
        if (key == null) return
        removeKey(folder(), key)
    }

    /** True while a title that no site knew should not be asked again. */
    fun isMiss(key: String?): Boolean {
        if (key == null) return false
        val at = getKey<String>("$currentAccount/$MISSES", key)?.toLongOrNull() ?: return false
        return System.currentTimeMillis() - at < MISS_TTL
    }

    fun saveMiss(key: String?) {
        if (key == null) return
        setKey("$currentAccount/$MISSES", key, System.currentTimeMillis().toString())
    }
}
