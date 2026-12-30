package com.lagradost.cloudstream3.ui.result

import android.content.Context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.SeriesStats
import com.lagradost.cloudstream3.ui.tracking.TrackHit
import com.lagradost.cloudstream3.ui.tracking.TrackLink
import com.lagradost.cloudstream3.ui.tracking.TrackingLinks
import com.lagradost.cloudstream3.ui.tracking.TrackSeason
import com.lagradost.cloudstream3.ui.tracking.TrackSource
import com.lagradost.cloudstream3.ui.tracking.TrackingSheetViews
import com.lagradost.cloudstream3.utils.bidiIsolate
import com.lagradost.cloudstream3.ui.tracking.TrackingSources

/** The key holding the parts he removed from the bar, one comma list per series. */
const val GOLD_HIDDEN_SEASONS_KEY = "gold_hidden_seasons"

/** The box that says the list was cut; it belongs to no season, so it is never hidden. */
const val CUT_BOX_KEY = -987654

/** The box that says the bar could not be refreshed and is showing what it last knew. */
const val STALE_BOX_KEY = -987653

/**
 * The box that says the tracking site would not answer. The bar is empty because the app was
 * refused, not because the series has no seasons, and the two must not look the same to him.
 */
const val UNAVAILABLE_BOX_KEY = -987652

/**
 * The box that says why a season has no date to show: the site does not publish one. Without it a
 * season with nothing to say looks exactly like a season the app could not read.
 */
const val NOTE_BOX_KEY = -987651

/** True for a key that belongs to a message, not a season: the cut list, the stale bar, the notes. */
fun isNoteKey(key: Int): Boolean =
    key == CUT_BOX_KEY || key == STALE_BOX_KEY ||
            key == UNAVAILABLE_BOX_KEY || key == NOTE_BOX_KEY

/**
 * The key range page-only boxes live in.
 *
 * A box that comes from the page alone has no site id behind it, so it used to key on `-number` -
 * the same key a tracker entry with no id of its own falls back to, which made one long-press hide
 * two boxes. Everything below this base is a page box; the tracker's own keys are positive or a
 * small negative fallback, so the two can never meet.
 */
const val PAGE_ONLY_KEY_BASE = -900_000_000

/** True for a box that is a message, not a season. */
val GoldBox.isNoteBox: Boolean get() = isNoteKey(key)

/**
 * True when the page's next episode belongs to this box.
 *
 * A season that aired as two cours is one season on the page and two boxes in the bar, and the page
 * carries one count and one date for the whole season. Written onto both parts, the page's date put
 * the red box on the half that was already over. A box that holds no range of its own is the whole
 * season, so everything the page says is about it.
 */
internal fun boxHoldsEpisode(
    firstEpisode: Int?,
    lastEpisode: Int?,
    episode: Int?,
    finished: Boolean,
): Boolean {
    val first = firstEpisode ?: return true
    // A page that gives no episode number can only be about the half that is still airing.
    if (episode == null) return !finished
    return episode in first..(lastEpisode ?: first)
}

/**
 * True when the page's own count says this box still has episodes to come.
 *
 * The page's count is the whole season's. Judged against it, the first cour's box was never struck
 * however completely its own twelve had aired; the box's own total is what says whether the box is
 * done, and a box that is the whole season has the page's count as its total anyway.
 */
internal fun pageSaysMoreToCome(pageCount: Int, boxTotal: Int?, released: Int?): Boolean =
    (boxTotal ?: pageCount) > (released ?: 0)

/**
 * What the extension's own season list says about one season: how many episodes it has on the page,
 * and the next one it carries a date for. The bar counts with these, because this is the season he
 * can actually open; the tracker supplies air dates and a finish state on top.
 */
data class PageSeason(
    val count: Int,
    val nextEpisode: Int? = null,
    val nextAt: Long? = null,
    /** The season the page's own episodes display, which is the number he sees on the picker. */
    val raw: Int = 1,
    /** The number a download of this season is filed under, which is the episode's own season. */
    val downloadKey: Int = 0,
    /** How many of its episodes carry an air date that has already passed. */
    val aired: Int = 0,
)

/**
 * One thin box of the gold bar. [key] is the entry it came from, so a removed box stays removed;
 * [next] is the red first box, the next episode; [finished] is a part whose episodes are all out,
 * and it is drawn struck through.
 */
data class GoldBox(
    val key: Int,
    val text: String,
    val next: Boolean = false,
    val finished: Boolean = false,
    /** True when this box's dates came from TMDB, which needs its notice shown with them. */
    val tmdb: Boolean = false,
    /**
     * When this box counts down to, and the text it carries without the countdown. The bar was
     * fetched once, so a countdown baked into [text] never moved; the page redraws these two.
     */
    val countdownAt: Long? = null,
    val base: String = "",
    /** True when this box's dates are days, so the redraw counts days and not hours. */
    val dateOnly: Boolean = false,
    /** The season's own number, so the opened bar can list them from the first to the last. */
    val number: Int = 0,
    /**
     * The date written inside this box that belongs to a season that has not started, drawn in its
     * own colour so it reads as "this one is new and has not aired yet".
     */
    val highlight: String? = null,
)

/**
 * The bar's information, read from AniList's public reads: no token, no account, nothing about him
 * is sent. Every count is of episodes RELEASED, never of episodes watched.
 *
 * One request per series covers the entry and its sequels, so a series split into parts gets a box
 * per part. Answers are kept for a few minutes, because AniList allows 30 requests a minute.
 */
object GoldBarData {

    /** One box's data: the season, the number he sees on it, and the total to count against. */
    private data class BarEntry(
        val season: TrackSeason,
        val number: Int,
        val total: Int?,
        /** The season number a download of it is filed under, which is the page's own. */
        val downloadSeason: Int = 1,
        /** True for a box that comes from the page alone, with no tracker season behind it. */
        val pageOnly: Boolean = false,
        /** True for the one box that stands for the whole show, when the page has no seasons. */
        val wholeShow: Boolean = false,
    )

    /**
     * The bar's one box for "this site would not answer". A note, not a season: it carries the
     * whole message in [GoldBox.text] and no base, the way the cut and stale boxes do. It names the
     * site, because the reason is the site's own key or limit and not the series.
     */
    private fun unavailableBox(context: Context, source: TrackSource) = GoldBox(
        key = UNAVAILABLE_BOX_KEY,
        text = context.getString(R.string.gold_tracker_unavailable, source.site),
    )

    /** One line where the boxes would be, for a site that has an answer about this title. */
    private fun textBox(text: String) = GoldBox(key = NOTE_BOX_KEY, text = text)

    /**
     * The line for a site that was never set up, which is not the same as a site that refused the
     * app: one says the key is missing, the other says the key was rejected.
     */
    private fun setupBox(context: Context, source: TrackSource?) = textBox(
        context.getString(
            if (source == TrackSource.MAL) R.string.tracking_mal_note
            else R.string.tracking_tmdb_note
        )
    )

    /**
     * One box for a show the page lists as a single unnumbered list.
     *
     * That list is the whole show, so its count belongs to no single season of the tracker's, and
     * its own next date is the show's. Counting it against season 1 read «موسم ١ · ٣٠/٦٧» on a
     * two-season show while season 2 sat at «٠/٢٢» with his own files in neither box.
     */
    private fun wholeShowEntry(
        info: PageSeason,
        pageEnded: Boolean?,
        stillAiring: Boolean,
    ): BarEntry {
        val now = System.currentTimeMillis()
        val upcoming = info.nextAt != null && info.nextAt + 86_400_000L > now
        return BarEntry(
            season = TrackSeason(
                key = PAGE_ONLY_KEY_BASE,
                number = 1,
                part = false,
                finished = info.count > 0 && info.aired >= info.count && !upcoming &&
                        (pageEnded == true || !stillAiring),
                nextAirAt = info.nextAt?.takeIf { upcoming },
                nextEpisode = info.nextEpisode,
                dateOnly = true,
            ),
            number = 1,
            total = info.count,
            downloadSeason = info.downloadKey,
            pageOnly = true,
            wholeShow = true,
        )
    }

    /**
     * The boxes for a series that has no link yet. The entry is resolved with the same rules the
     * automatic link uses, and the bar is then drawn by the linked path, so the two can never
     * disagree about the chain, the labels or the films.
     */
    suspend fun boxes(
        context: Context,
        name: String,
        year: Int?,
        hidden: Set<Int>,
        /** The series on screen, so each box can count his own downloads of that season. */
        parentId: Int? = null,
        /** What the extension's own season list says, passed straight to the linked path. */
        page: Map<Int, PageSeason> = emptyMap(),
        /** The page's own verdict that the show has ended; null when it does not say. */
        pageEnded: Boolean? = null,
    ): List<GoldBox> {
        // A title already known to be unknown is not searched again by this path.
        if (TrackingLinks.isMiss(TrackingLinks.key(null, name, year))) return emptyList()
        val hit = (try {
            TrackingSources.findSeries(name, year)
        } catch (t: Throwable) {
            // A site refusing the app is not a series with no seasons: the bar says which it is.
            // This path only ever asks TMDB, so that is the site it names.
            // A site with an answer about this title is not a site that failed to answer: each of
            // these says its own line instead of blaming the app's key.
            when (t) {
                is TrackingSources.NotConfigured -> return listOf(setupBox(context, t.source))
                is TrackingSources.Unavailable -> return listOf(unavailableBox(context, t.source))
                is TrackingSources.NotOnSite ->
                    return listOf(textBox(context.getString(R.string.tracking_no_entry, t.source.site)))
                is TrackingSources.Unanswered ->
                    return listOf(textBox(context.getString(R.string.tracking_detail_failed, t.source.site)))
            }
            null
        }) ?: return emptyList()
        return boxesForLink(context, TrackLink(hit.source, hit.id, hit.title), hidden, parentId, page, pageEnded)
    }

    /**
     * The bar for a series he linked in the tracking sheet. The entry he picked is read by its own
     * id on its own site, so nothing here is guessed from the title, and a site that answers with
     * no seasons leaves the bar empty instead of quietly asking another site.
     */
    /**
     * The episode total of the season the bar draws first, per link, kept in memory.
     *
     * A poster binds on the main thread and must never start a request of its own, so the number it
     * shows is the one this read already produced. The bar is the source of truth here: a poster
     * saying 12 beside a bar saying 24/24 is a contradiction he can see on one row.
     */
    private val seasonTotals = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun linkKey(link: TrackLink): String = "${link.source}:${link.id}"

    /** The bar's own episode total for a link, or null when it has not drawn one yet. */
    fun totalFor(link: TrackLink): Int? = seasonTotals[linkKey(link)]

    suspend fun boxesForLink(
        context: Context,
        link: TrackLink,
        hidden: Set<Int>,
        parentId: Int? = null,
        /** What the extension's own season list says: the reference where it has the season. */
        page: Map<Int, PageSeason> = emptyMap(),
        /** The page's own verdict that the show has ended; null when it does not say. */
        pageEnded: Boolean? = null,
    ): List<GoldBox> {
        val detail = try {
            TrackingSources.detail(TrackHit(link.source, link.id, link.title))
        } catch (t: Throwable) {
            // A site the app cannot ask is not a series with no seasons: one note box says so, and
            // names the site. Not TMDB only: MAL is refused the same way when its key is wrong.
            return when (t) {
                is TrackingSources.NotConfigured -> listOf(setupBox(context, t.source ?: link.source))
                is TrackingSources.Unavailable -> listOf(unavailableBox(context, t.source))
                is TrackingSources.NotOnSite ->
                    listOf(textBox(context.getString(R.string.tracking_no_entry, t.source.site)))
                is TrackingSources.Unanswered ->
                    listOf(textBox(context.getString(R.string.tracking_detail_failed, t.source.site)))
                else -> emptyList()
            }
        }
        if (detail.seasons.isEmpty() && page.isEmpty()) return emptyList()

        val now = System.currentTimeMillis()
        // A date is a day, not an instant: an air date is midnight, so an episode airing today is
        // still the next one until the day is over. Compared against the instant, today's episode
        // dropped its date and its red box, and left the note saying the site publishes none.
        val dayMs = 86_400_000L
        fun upcoming(at: Long?): Boolean = at != null && at + dayMs > now
        // The seasons the page itself has, in order. That list is what he sees on the page, so it is
        // the reference: a tracker that files two of his seasons as one must not put its own number
        // on the box, and a season the tracker does not have at all is still one he can watch.
        val pageNumbers = page.keys.sorted()
        // Every source's number is now the season its own title or season key names, not the
        // position in the walk, so a box is matched to the page by that number and nothing else.
        val trackerSeasons = detail.seasons.sortedBy { it.number }
        // A page with no season numbering at all is one list for the whole show, or one season of
        // it, and its own length says which. Treated as season 1 it put the whole show's count on
        // one season's box - «موسم ١ · ٣٠/٦٧» for a two-season show, and «٠/٢٢» on the other with
        // his own files in neither.
        val wholeShowPage = page.size == 1 &&
                page.values.first().raw <= 0 &&
                trackerSeasons.size > 1 &&
                page.values.first().count > (trackerSeasons.mapNotNull { it.total }.maxOrNull() ?: 0)
        // A season number the page carries is matched by that number first, whichever source this
        // is: a franchise the page lists as 1 and 3 must never hand its season 3 to the box for
        // season 2. Position is only the fallback, for the four chained sources whose number is a
        // position and nothing else.
        // The page season a part belongs to: the one with the same number when the page lists it,
        // otherwise the page's only season when it lists just one - a page that puts a whole season
        // in one list is still where his files of every part of it live.
        // Only when the tracker carries one season: a page that lists a single season of a two-season
        // show is not the whole show, and letting season 2 read the page's season 1 gave its box
        // season 1's download count and total.
        val onlyPageNumber = page.keys.singleOrNull()?.takeIf { trackerSeasons.size == 1 }
        val lastTrackerNumber = trackerSeasons.maxOfOrNull { it.number } ?: 0
        // A tracker whose own titles skip a number - a season that was a film, an OVA, an entry that
        // is not in the chain - while the page counts straight through. Then the tracker's later
        // season stands beside the page's leftover season as an empty box, and the red box and the
        // episode number land on it while his files sit on the other one. Such a season belongs to
        // the page's leftover season. A page season the tracker simply does not carry leaves no
        // leftover to take, so a real season 3 the page lacks still reads «موسم 3 · 0/12».
        val equalityMatched = trackerSeasons
            .filter { page.containsKey(it.number) }
            .map { it.number }
            .toSet()
        val leftoverPages = pageNumbers.filter { it !in equalityMatched }
        val pairedToPage = mutableMapOf<Int, Int>()
        // Only when the leftovers are the page's own last seasons. The other way round - the tracker's
        // numbering starting above the page's, a link to season 2 whose walk never reaches season 1 -
        // the same pairing hands the tracker's season 3 the page's season 1 and buries his files under
        // the wrong number. There the page's seasons line up from the bottom and nothing is paired.
        if (leftoverPages.isNotEmpty() && pageNumbers.isNotEmpty() &&
            leftoverPages == pageNumbers.takeLast(leftoverPages.size)
        ) {
            val highestPage = pageNumbers.last()
            trackerSeasons
                .map { it.number }
                .filter { it !in equalityMatched && it > highestPage }
                .distinct()
                .sorted()
                .take(leftoverPages.size)
                .forEachIndexed { index, number -> pairedToPage[number] = leftoverPages[index] }
        }
        // One box per part, numbered by the season its own title or season key names. A second cours
        // the site files as its own entry is part 1 of its season, not «الموسم ٢», and the page's
        // season number is what his downloads are filed under, so the box asks for that and never
        // for the part's own number.
        val trackerEntries = trackerSeasons.map { season ->
            val pageNumber = when {
                page.containsKey(season.number) -> season.number
                pairedToPage.containsKey(season.number) -> pairedToPage.getValue(season.number)
                onlyPageNumber != null -> onlyPageNumber
                else -> null
            }
            val info = pageNumber?.let { page[it] }
            var merged = season
            if (info != null) {
                // The page's count is the whole season's, and a season that aired as two cours is
                // two boxes here. Judged against the page's 24, the first cour's box was never
                // struck however completely its own twelve had aired, so a finished half sat in the
                // bar as a live season. The part's own total is what says whether the part is done;
                // a box that is the whole season still reads the page.
                if (pageSaysMoreToCome(info.count, merged.total, merged.released)) {
                    merged = merged.copy(finished = false)
                }
                // The page's date belongs to the part that holds the episode it is for.
                val pageNext = info.nextEpisode
                val holdsPageNext = boxHoldsEpisode(
                    merged.firstEpisode,
                    merged.lastEpisode,
                    pageNext,
                    merged.finished,
                )
                // The page can carry the date of the next episode when the tracker has none - or
                // when the tracker's has already gone by.
                if (holdsPageNext && !upcoming(merged.nextAirAt) && upcoming(info.nextAt)) {
                    merged = merged.copy(
                        nextAirAt = info.nextAt,
                        nextEpisode = merged.nextEpisode ?: info.nextEpisode,
                        finished = false,
                        // The page's date comes from an extension's own list, which carries days and
                        // not times: the countdown to it counts whole days.
                        dateOnly = true,
                    )
                }
            }
            // A show the site still calls returning cannot have its last season struck on dates
            // alone - whether or not the page lists that season. The dates say the episodes listed
            // have aired; they cannot say no more are coming. Only the page saying the show has
            // ended lets the strike stand.
            if (merged.finished && merged.number == lastTrackerNumber &&
                detail.stillAiring && pageEnded != true
            ) {
                merged = merged.copy(finished = false)
            }
            BarEntry(
                season = merged,
                // The number he reads and the number the count comes from must be the same season.
                // When the box was paired to a page season the tracker skipped, that is the page's.
                number = pageNumber ?: merged.number,
                // The tracker's own count for this part. The page's list is the season he can open,
                // but a page that lists only what has aired sized a running season to its aired
                // episodes and clamped his files to it; the tracker's number is the part's size.
                total = merged.total ?: pageNumber?.let { page[it]?.count },
                downloadSeason = pageNumber?.let { page[it]?.downloadKey } ?: merged.number,
            )
        }
        val matchedNumbers = equalityMatched + pairedToPage.values
        // A season the page has and the tracker has no box for is still a season he can watch: it
        // comes from the page alone, with the page's count and the page's own date.
        val pageOnlyEntries = pageNumbers
            .filter { it !in matchedNumbers }
            .map { number ->
                val info = page[number]
                // The page alone can finish a season: every episode it lists has aired and it has
                // no date left to come. Without that evidence the box says it has no data from the
                // site, instead of a count that can never change state.
                // The same gate the tracker seasons get: a page that lists only the aired
                // episodes of a running season satisfies the count test every day, so the page may
                // only finish a season when the show is not still returning or the page says it
                // ended.
                val finished = info != null && info.count > 0 && info.aired >= info.count &&
                    !upcoming(info.nextAt) && (pageEnded == true || !detail.stillAiring)
                BarEntry(
                    TrackSeason(
                        key = PAGE_ONLY_KEY_BASE - number,
                        number = number,
                        part = false,
                        finished = finished,
                        // An extension publishes an air date, not a time.
                        dateOnly = true,
                        // The date the page carries for this season. Dropped here it took the box's
                        // only date with it, and the note below then said the site publishes none.
                        nextAirAt = info?.nextAt?.takeIf { upcoming(it) },
                        nextEpisode = info?.nextEpisode,
                    ),
                    number,
                    info?.count,
                    downloadSeason = info?.downloadKey ?: number,
                    pageOnly = true,
                )
            }
        val entries = if (wholeShowPage)
            listOf(wholeShowEntry(page.values.first(), pageEnded, detail.stillAiring))
        else trackerEntries + pageOnlyEntries
        // The airing season first and the rest in the order he reads them, exactly as the sheet
        // does, but ordered by the number the box carries rather than the tracker's own.
        // The red box is the part that airs next, and it is never an extra: a film or an OVA in the
        // chain carries a date too, and taking it put the next-episode box on something that is not
        // a season. A box from the page alone counts, since the page is the only thing that knows
        // the date when the tracker has none.
        val nextEntry = entries
            .filter { upcoming(it.season.nextAirAt) && it.season.kind == "series" }
            .minByOrNull { it.season.nextAirAt ?: Long.MAX_VALUE }
        val ordered = if (nextEntry == null) entries.sortedBy { it.number }
        else listOf(nextEntry) + entries
            .filter { it.season.key != nextEntry.season.key }
            .sortedBy { it.number }
        // Chosen after hiding: hiding the airing season must not leave the bar without a red box.
        val visible = ordered.filter { it.season.key !in hidden }
        // What the poster shows for this series: the show's own size, which is the sum of its
        // seasons. The first box is the airing season, so its total alone showed 22 for a
        // 67-episode show. Summed before hiding, because hiding a season from the bar is not a
        // statement about the series; a cut list is not the whole show, so it records nothing.
        val showTotal = ordered.map { it.total }
            .takeIf { totals -> totals.isNotEmpty() && totals.all { it != null } }
            ?.sumOf { it ?: 0 }
        if (showTotal != null && !detail.capped && detail.truncatedAt == null) {
            seasonTotals[linkKey(link)] = showTotal
        }
        // The same rule as the red box itself: a film or an OVA in the chain can carry a date, and
        // it must never take the red box or the white text that goes with it.
        val nextKey = visible.firstOrNull {
            upcoming(it.season.nextAirAt) && it.season.kind == "series"
        }?.season?.key
        val boxes = visible.map { entry ->
            val season = entry.season
            val parts = mutableListOf<String>()
            parts += when {
                entry.wholeShow -> context.getString(R.string.gold_whole_series)
                else -> {
                    // «الموسم ٢ · الجزء ١»: the part rides on the season it belongs to, so the two
                    // numbers he reads are the two the tracker gave.
                    val base = context.getString(R.string.gold_season_prefix, entry.number)
                    val partNumber = season.partNumber
                    if (partNumber != null && partNumber > 1) {
                        base + " · " + context.getString(R.string.gold_part_prefix, partNumber)
                    } else base
                }
            }
            // The season's own size, from the season he can open: never a sum that includes another
            // season, and never the tracker's number when the page knows the real one.
            val total = entry.total
            // His spec for this box: one box per season or part, "downloaded X of Y", counting the
            // files on the phone. The tracker's aired count is a different number and stays where
            // it is written to the tracker; it used to be printed here, which made the box a count
            // of what aired rather than of what he has.
            if (total != null) {
                // His own files, clamped to the box: a season of 22 can never read «42/22». A part
                // counts only the episodes it holds - all of a season's files are filed under the
                // one season number, so a 12+12 split with his twelve first-cour files read «12/12»
                // on both boxes, on one of which he owned nothing.
                val downloaded = minOf(
                    SeriesStats.downloadedCountForSeason(
                        parentId,
                        entry.downloadSeason,
                        season.firstEpisode,
                        season.lastEpisode,
                    ),
                    total,
                )
                parts += context.getString(R.string.gold_count, downloaded, total)
            }
            val nextAir = season.nextAirAt?.takeIf { upcoming(it) }
            val starts = season.startsAt?.takeIf { upcoming(it) }
            when {
                season.finished -> parts += context.getString(R.string.gold_finished)
                nextAir != null -> {
                    // A number above the box's own total belongs to a later part, not this one:
                    // the date alone is honest where «الحلقة ٢٤ من ٢٣» is not.
                    if (season.nextEpisode != null && total != null && season.nextEpisode <= total) {
                        parts += context.getString(
                            R.string.gold_episode_of,
                            season.nextEpisode,
                            total
                        )
                    }
                    parts += TrackingSheetViews.dateOf(nextAir)
                }
                starts != null -> {
                    parts += context.getString(R.string.gold_starts, TrackingSheetViews.dateOf(starts))
                }
                // A box from the page alone has no site behind it: it says so rather than showing a
                // count with nothing else, which reads the same as a season with nothing to say.
                entry.pageOnly -> parts += context.getString(R.string.gold_no_site_data)
            }
            // The countdown is kept apart from the rest of the text, with the time it counts to, so
            // the page can redraw it while the bar stays open instead of showing the hours it had
            // when the bar was fetched.
            val countdownAt = when {
                season.finished -> null
                nextAir != null -> nextAir
                starts != null -> starts
                else -> null
            }
            val base = parts.joinToString(" · ")
            // A start date is a day on every source, so its countdown counts whole days whatever the
            // season's own next date says: AniList's startDate carries no time, and counting hours
            // from its midnight read «بعد ٣ أيام و٤ ساعات» for an hour the site never gave.
            val countdownDays = starts != null && nextAir == null || season.dateOnly
            val countdown = countdownAt?.let {
                TrackingSheetViews.countdown(context, it, now, countdownDays)
            }
            GoldBox(
                key = season.key,
                text = if (countdown != null) "$base · $countdown" else base,
                next = season.key == nextKey,
                finished = season.finished,
                tmdb = link.source == TrackSource.TMDB,
                countdownAt = countdownAt,
                base = base,
                dateOnly = countdownDays,
                number = entry.number,
                // Only a season that has not started yet: its release date is the thing that makes
                // it obvious it is new, so that date is the one drawn differently.
                highlight = starts?.let { TrackingSheetViews.dateOf(it) },
            )
        }
        // A list that was cut must say so on the bar itself, or eight boxes read as the whole show.
        val cut = detail.truncatedAt
        val total = detail.seasonCount
        // A part is not a season: these notes count the seasons the list names, so a show whose one
        // season the site splits into two parts is not said to have twelve seasons when it has eleven.
        val seasonNumbers = detail.seasons.map { it.number }.distinct().sorted()
        val seasonCount = seasonNumbers.size
        val cappedBox = if (detail.capped) {
            listOf(
                GoldBox(
                    key = NOTE_BOX_KEY,
                    text = context.getString(R.string.gold_seasons_capped, seasonCount),
                )
            )
        } else emptyList()
        // TMDB keeps the airing season as well as the first eleven, so its boxes are not the first N
        // of the list: saying «أول ١٢» there described a list the bar is not showing - twelve boxes
        // with seasons 12 to 14 missing and the twelfth being the season that airs.
        val shownNumbers = seasonNumbers
        val isPrefix = shownNumbers.isNotEmpty() && shownNumbers.first() == 1 &&
                shownNumbers.last() == shownNumbers.size
        val cutBox = if (cut != null && total != null && total > seasonCount) {
            listOf(
                GoldBox(
                    key = CUT_BOX_KEY,
                    text = context.getString(
                        if (isPrefix) R.string.tracking_seasons_cut
                        else R.string.tracking_seasons_shown,
                        seasonCount,
                        total,
                    ),
                    next = false,
                    finished = false,
                    tmdb = link.source == TrackSource.TMDB,
                )
            )
        } else emptyList()
        // A season with no date must not look like a season with nothing to say. The site's own
        // reason wins when it has one (MAL and Kitsu publish no times at all); otherwise the bar
        // says that this site does not publish the next episode's date, which is what TMDB leaves
        // unsaid when a season's list stops at the last aired episode.
        // Only a box with a site behind it: a box from the page alone already says «no data from the
        // site», and adding the site's own missing-date line gave two notes for one absence. And
        // only when no box carries a date at all: the note under a bar that already shows one season's
        // date contradicted the box above it.
        // Any box with a date silences it, page-only boxes included: the next-episode walk can move
        // the tracker's date onto a page-only part, and a note saying the site gives no date under a
        // red box that shows one contradicted the bar.
        val silentSeason = visible.none { entry ->
            upcoming(entry.season.nextAirAt) || upcoming(entry.season.startsAt)
        } && visible.any { !it.pageOnly && !it.season.finished }
        val noteRes = detail.noteRes
            ?: if (silentSeason) R.string.tracking_no_next_known else null
        val noteBox = noteRes?.let {
            // The note names the site it is about. It is the tracker's answer, not the streaming
            // site's: «this site» read as the streaming site and he went looking there for a date
            // the tracker never had.
            val text = if (it == R.string.tracking_no_next_known) {
                // Isolated like the unavailable note's site name: a Latin name inside an Arabic
                // sentence otherwise drags the full stop to the front of it.
                context.getString(it, bidiIsolate(link.source.site))
            } else context.getString(it)
            listOf(GoldBox(key = NOTE_BOX_KEY, text = text))
        } ?: emptyList()
        return boxes + cutBox + cappedBox + noteBox
    }
}
