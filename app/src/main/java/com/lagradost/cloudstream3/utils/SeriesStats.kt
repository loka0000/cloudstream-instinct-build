package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager

/**
 * What the posters show about a series: how many episodes it has and how many he has watched,
 * remembered from the last time he opened the series page, and how many of them are downloaded,
 * read from the download list itself.
 *
 * Nothing here asks a site anything. The counts are what the app already knows, so a poster of a
 * series he has never opened shows no episode count instead of a made-up one.
 */
object SeriesStats {
    private const val FOLDER = "series_stats"

    /** How long a download change waits before it is scanned, so a burst of changes is one scan. */
    private const val REFRESH_COALESCE_MS = 250L

    data class Entry(val total: Int, val watched: Int, val changedAt: Long = 0L)

    private val memory = java.util.concurrent.ConcurrentHashMap<Int, Entry>()

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /**
     * Called when the numbers on the posters may have changed, so a visible list can rebind.
     *
     * The scan runs after the first grid is already drawn: without this a poster kept the count it
     * bound with until it was scrolled away, so he downloaded an episode, went back home, and the
     * poster still showed the old number.
     */
    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Bumped on every change, so a list that was off screen when it happened can tell on its next
     * start that it missed one. A listener cannot do that job: the adapter takes it away while the
     * list is gone, which is exactly the window a download lands in.
     */
    @Volatile
    var version: Int = 0
        private set

    private fun notifyChanged() {
        version++
        if (listeners.isEmpty()) return
        listeners.forEach { runCatching { it() } }
    }

    /**
     * The episodes this series had last time it was opened, and how many were watched.
     *
     * Read from memory only. The stored values are loaded once at start on a background thread by
     * [warm], because this is called for every poster the grid binds and reading preferences there
     * is disk work on the thread that is drawing.
     */
    fun entry(parentId: Int?): Entry? {
        if (parentId == null) return null
        return memory[parentId]
    }

    private val warmed = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Loads what the posters need, once, off the main thread: the stored episode counts, the alert
     * list and the download counts. Called when the app starts, so the first screen of posters has
     * its numbers instead of binding zeroes that only correct when they are scrolled off.
     */
    fun warm() {
        if (!warmed.compareAndSet(false, true)) return
        // The download scan is part of this one: without the flag the first posters bound before
        // it finishes ask for a second full scan and a second rebind.
        refreshing.set(true)
        scanner.execute {
            runCatching {
                getKeys(FOLDER)?.forEach { path ->
                    val raw = getKey<String>(path) ?: return@forEach
                    val id = path.substringAfterLast('/').toIntOrNull() ?: return@forEach
                    val parts = raw.split(',')
                    val total = parts.getOrNull(0)?.toIntOrNull() ?: return@forEach
                    val watched = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val changedAt = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    memory[id] = Entry(total, watched, changedAt)
                }
            }
            runCatching { alertsCache = NewEpisodeAlerts.all(); alertsAt = System.currentTimeMillis() }
            runCatching {
                downloadCounts = countDownloads()
                downloadCountsAt = System.currentTimeMillis()
            }
            warmed.set(false)
            refreshing.set(false)
            notifyChanged()
        }
    }

    @Volatile
    private var alertsCache: List<NewEpisodeAlerts.Alert> = emptyList()

    @Volatile
    private var alertsAt = 0L

    private fun alerts(): List<NewEpisodeAlerts.Alert> {
        // The list is parsed on the background thread by warm() and after a window expires here;
        // the binding thread only ever reads what is already in memory.
        if (System.currentTimeMillis() - alertsAt >= 30_000L &&
            refreshingAlerts.compareAndSet(false, true)
        ) {
            scanner.execute {
                try {
                    // A refresh that failed keeps the list it had: storing an empty one dropped
                    // every unwatched number until the next success.
                    val fresh = runCatching { NewEpisodeAlerts.all() }.getOrNull()
                    alertsAt = System.currentTimeMillis()
                    if (fresh != null) {
                        // Only a list that actually changed moves a poster: notifying on every
                        // refresh rebound every visible poster about every thirty seconds.
                        val changed = fresh != alertsCache
                        alertsCache = fresh
                        if (changed) notifyChanged()
                    }
                } finally {
                    refreshingAlerts.set(false)
                    if (alertsAgain.compareAndSet(true, false)) refreshAlerts()
                }
            }
        }
        return alertsCache
    }

    private val refreshingAlerts = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Called with the episode list of a series page. A single-episode page is a movie and is not
     * recorded, because a movie poster has nothing to count.
     */
    fun recordEpisodes(parentId: Int?, total: Int, watched: Int) {
        if (parentId == null) return
        if (total <= 1) return
        val current = memory[parentId]
        // A total above the one he was last shown is a new episode, and the moment it is seen is
        // what the library's "last episode update" order sorts by. A first sighting is not an
        // update, and a count that only went down keeps the stamp it had.
        val changedAt = when {
            current == null -> 0L
            total > current.total -> System.currentTimeMillis()
            else -> current.changedAt
        }
        val entry = Entry(total, watched.coerceIn(0, total), changedAt)
        if (current == entry) return
        memory[parentId] = entry
        setKey(FOLDER, parentId.toString(), stored(entry))
        notifyChanged()
    }

    /** The stored form: the two counts, then when the episode count last went up. */
    private fun stored(entry: Entry): String =
        "${entry.total},${entry.watched},${entry.changedAt}"

    /**
     * The background subscription check found a new episode for this series.
     *
     * That is the one place that learns of a new episode without the series page being opened, so
     * it stamps the same field [recordEpisodes] stamps when a page's own list comes back longer.
     * It runs whether or not the new-episode page is switched on: the episode came out either way.
     */
    fun recordEpisodeUpdate(parentId: Int?) {
        if (parentId == null) return
        val now = System.currentTimeMillis()
        var stamped: Entry? = null
        memory.compute(parentId) { _, current ->
            val base = current ?: Entry(0, 0)
            Entry(base.total, base.watched, now).also { stamped = it }
        }
        val entry = stamped ?: return
        setKey(FOLDER, parentId.toString(), stored(entry))
        notifyChanged()
    }

    /**
     * When this series' episode count last went up, or null when it never has since the app began
     * counting it.
     *
     * The library order runs on a background thread and [warm] may not have finished, so the
     * stored value is read when memory has nothing for this series. Null is a real answer: it
     * sorts below every series with a known time instead of posing as one from 1970.
     */
    fun episodeUpdateTime(parentId: Int?): Long? {
        if (parentId == null) return null
        memory[parentId]?.changedAt?.takeIf { it > 0L }?.let { return it }
        val raw = getKey<String>(FOLDER, parentId.toString()) ?: return null
        return raw.split(',').getOrNull(2)?.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * One episode just became watched while he was watching it, from the downloads page or from
     * continue-watching, rather than from the series page.
     *
     * The counts are stored as "total,watched" and only the series page used to write them, so a
     * poster kept saying two left after he watched one until he opened the series again. Both
     * playback paths already know the parentId at the moment the episode flips to watched, so the
     * number moves there: one stored write, no site call, no episode list to parse. It only moves
     * a series the app already has an entry for, which is the only case a poster shows a count at
     * all; the next series page load recomputes from the real list and overwrites it, so the
     * increment can never drift.
     */
    fun markWatched(parentId: Int?) {
        if (parentId == null) return
        // One atomic step on the map: a cast can bump the count from DlnaRemote's thread at the
        // same moment the series page records its own, and a read-modify-write pair would lose one
        // of the two updates.
        var bumped: Entry? = null
        memory.compute(parentId) { _, current ->
            if (current == null || current.watched >= current.total) {
                current
            } else {
                Entry(current.total, current.watched + 1, current.changedAt).also { bumped = it }
            }
        }
        val entry = bumped ?: return
        setKey(FOLDER, parentId.toString(), stored(entry))
        notifyChanged()
    }

    /**
     * The tracker's episode total for a series, recorded when the gold bar drew for it.
     *
     * The bar reads this number from the tracking site; the recorded site list is only the fallback.
     * They can and do disagree - the list is the season he has selected on the page, the tracker
     * counts its own season - so the poster takes the bar's number whenever there is one.
     */
    private val trackerTotals = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** Called when the bar has drawn for a series page, so the poster can show the same number. */
    fun recordTrackerTotal(parentId: Int?, total: Int?) {
        if (parentId == null) return
        if (total == null) {
            trackerTotals.remove(parentId)
            notifyChanged()
            return
        }
        if (trackerTotals.put(parentId, total) == total) return
        notifyChanged()
    }

    /**
     * How many episodes this series has, or null when the app knows of no total for it.
     *
     * The recorded site list first, because that is the number the series page itself shows and he
     * asked for the poster to match it; the tracker's total is the fallback, which is all a tracker
     * library item has. Null is the signal to draw no badge at all rather than a zero.
     */
    fun totalEpisodes(parentId: Int?): Int? =
        preferredTotal(parentId?.let { memory[it]?.total }, parentId?.let { trackerTotals[it] })

    /**
     * The hide-watched switch moved, so every poster's badge has to be redrawn from the new rule.
     *
     * The badge is bound when a card is drawn; without this a poster already on screen kept the
     * number it had until it was scrolled off and back, which reads as the switch doing nothing.
     */
    fun refreshPosters() = notifyChanged()

    /** The precedence on its own, so a test can pin it without a device or a preference store. */
    internal fun preferredTotal(recordedTotal: Int?, trackerTotal: Int?): Int? =
        recordedTotal?.takeIf { it > 0 } ?: trackerTotal?.takeIf { it > 0 }

    /**
     * The number the poster shows: the series' own episode count, and with "hide watched" on, what
     * is left to watch.
     *
     * He asked for two things here: the poster's number is the series' number, and it follows the
     * switch that hides watched episodes - with it on the page shows only what he has not seen, so
     * the poster counts the same thing instead of the whole list. Watching an episode then moves
     * the badge only while that switch is on, which is the point of it.
     */
    internal fun posterCount(total: Int?, watched: Int, hideWatched: Boolean): Int? {
        val count = total?.takeIf { it > 0 } ?: return null
        if (!hideWatched) return count
        return (count - watched.coerceIn(0, count)).coerceAtLeast(0)
    }

    fun posterCount(parentId: Int?): Int? = posterCount(
        totalEpisodes(parentId),
        parentId?.let { memory[it]?.watched } ?: 0,
        com.lagradost.cloudstream3.ui.result.EpisodeViewOptions.hideWatched
    )

    @Volatile
    private var downloadCounts: Map<Int, Int> = emptyMap()

    /**
     * The same scan, split by season: parent id, then the season number the download record
     * carries ([NO_SEASON] when it carries none), then the episode numbers that have a file. The gold bar
     * asks per season; the poster badge asks for the whole series.
     *
     * Episodes, not files: two files for one episode are one episode, and a season of 22 cannot
     * hold 42 - which is exactly what a count of records read as.
     */
    @Volatile
    private var downloadsBySeason: Map<Int, Map<Int, Set<Int>>> = emptyMap()

    @Volatile
    private var downloadCountsAt = 0L
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)

    /** One background thread for the scan: it reads preferences and stats every file. */
    private val scanner =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "series-stats-downloads").apply { isDaemon = true }
        }

    /**
     * The app's own id for a series a tracker lists, or null when nothing in his library matches.
     *
     * A tracker's library item carries no internal id at all - MAL, AniList, Kitsu and Simkl all
     * leave it null and carry the tracker's own id instead (MALApi.kt:437-447) - so the numbers
     * keyed on the app's page id found nothing and the whole tracker library showed no counts.
     * The stored library entry for a series he saved does carry both: its own id, and the tracker
     * ids in its syncData, written from the page when the link was resolved. The match is on that
     * pair, exact, so an unmatched item shows no number rather than a wrong one.
     *
     * The library is read on the scan thread and remembered, like the download counts: an entry
     * list is a preference read and a JSON parse per series, which does not belong on the thread
     * that is binding posters.
     */
    fun idForTracker(trackerName: String?, trackerId: String?): Int? {
        if (trackerName.isNullOrBlank() || trackerId.isNullOrBlank()) return null
        val key = syncKey(trackerName, trackerId)
        val known = syncIds[key]
        if (known != null) return known
        if (System.currentTimeMillis() - syncIdsAt > 30_000L &&
            refreshingSync.compareAndSet(false, true)
        ) {
            scanner.execute {
                try {
                    val fresh = readSyncIds()
                    if (fresh != syncIds) {
                        syncIds = fresh
                        notifyChanged()
                    }
                } catch (t: Throwable) {
                    // A library that cannot be read is no reason to fail a bind: the poster simply
                    // shows no number until the next scan.
                } finally {
                    // Stamped whatever happened. Left at zero after a throw, every later bind asked
                    // for another full library read, which is a spin - the download counts have
                    // guarded this same case from the start.
                    syncIdsAt = System.currentTimeMillis()
                    refreshingSync.set(false)
                }
            }
        }
        return syncIds[key]
    }

    /** Lowercased, because a tracker's name and its id prefix differ only in case. */
    private fun syncKey(trackerName: String, trackerId: String): String =
        trackerName.lowercase() + "\u0000" + trackerId

    private fun readSyncIds(): Map<String, Int> {
        val map = HashMap<String, Int>()
        // Typed as the base class on purpose: the two lists hold different subclasses, and
        // `+` would otherwise have to pick one of them as the element type.
        val entries: List<com.lagradost.cloudstream3.utils.DataStoreHelper.LibrarySearchResponse> =
            com.lagradost.cloudstream3.utils.DataStoreHelper.getAllBookmarkedData() +
                    com.lagradost.cloudstream3.utils.DataStoreHelper.getAllSubscriptions()
        for (entry in entries) {
            val id = entry.id ?: continue
            entry.syncData?.forEach { (prefix, trackerId) ->
                if (prefix.isNotBlank() && trackerId.isNotBlank()) {
                    map[syncKey(prefix, trackerId)] = id
                }
            }
        }
        return map
    }

    @Volatile
    private var syncIds: Map<String, Int> = emptyMap()
    @Volatile
    private var syncIdsAt = 0L
    private val refreshingSync = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The stored series behind a page url.
     *
     * A provider's search result carries no internal id, so a card in the search grid resolved to
     * nothing and drew no numbers even for a series he had already opened or downloaded. The
     * library entry for the same page does carry the id, and it is the same entry the library and
     * home cards read theirs from.
     */
    fun idForUrl(url: String?): Int? {
        if (url.isNullOrBlank()) return null
        val known = urlIds[url]
        if (known != null) return known
        if (System.currentTimeMillis() - urlIdsAt > 30_000L &&
            refreshingUrls.compareAndSet(false, true)
        ) {
            scanner.execute {
                try {
                    val fresh = readUrlIds()
                    if (fresh != urlIds) {
                        urlIds = fresh
                        notifyChanged()
                    }
                } catch (t: Throwable) {
                    // A library that cannot be read is no reason to fail a bind.
                } finally {
                    // Stamped whatever happened, like the tracker index: left at zero after a
                    // throw, every later bind would ask for another full library read.
                    urlIdsAt = System.currentTimeMillis()
                    refreshingUrls.set(false)
                }
            }
        }
        return urlIds[url]
    }

    private fun readUrlIds(): Map<String, Int> {
        val map = HashMap<String, Int>()
        val entries: List<com.lagradost.cloudstream3.utils.DataStoreHelper.LibrarySearchResponse> =
            com.lagradost.cloudstream3.utils.DataStoreHelper.getAllBookmarkedData() +
                    com.lagradost.cloudstream3.utils.DataStoreHelper.getAllSubscriptions()
        for (entry in entries) {
            val id = entry.id ?: continue
            val url = entry.url
            if (url.isNotBlank()) map[url] = id
        }
        // A series he downloaded but never bookmarked is not in the library, and the download
        // header carries both the page url and the id the numbers are stored under.
        runCatching {
            getKeys(DOWNLOAD_HEADER_CACHE)?.forEach { key ->
                val header =
                    getKey<DownloadObjects.DownloadHeaderCached>(DOWNLOAD_HEADER_CACHE, key)
                        ?: return@forEach
                if (header.url.isNotBlank()) map.putIfAbsent(header.url, header.id)
            }
        }
        return map
    }

    @Volatile
    private var urlIds: Map<String, Int> = emptyMap()
    @Volatile
    private var urlIdsAt = 0L
    private val refreshingUrls = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * How many episodes of this series are on the phone right now.
     *
     * The scan reads every download record and stats every file, so it never runs on the thread
     * that is binding posters: it is refreshed on one background thread and the last answer is
     * returned until the new one is ready.
     */
    fun downloadedCount(parentId: Int?): Int {
        if (parentId == null) return 0
        // The social folder is not a series: its number is how many videos it holds, and it has no
        // download records of its own to count.
        if (parentId == com.lagradost.cloudstream3.utils.social.SocialFolderItem.FOLDER_ID) {
            return socialFileCount
        }
        if (System.currentTimeMillis() - downloadCountsAt > 30_000L &&
            refreshing.compareAndSet(false, true)
        ) {
            scanner.execute {
                var changed = false
                try {
                    val fresh = countDownloads()
                    // The counts map compares by value, so an unchanged scan is not a reason to
                    // rebind every visible poster every thirty seconds.
                    changed = fresh != downloadCounts
                    downloadCounts = fresh
                } catch (t: Throwable) {
                    // A failed scan leaves the last answer in place rather than emptying the badge.
                } finally {
                    // The stamp is set whatever happened: left stale after a throw, the notify
                    // below asked every rebind for another scan, which is a spin.
                    downloadCountsAt = System.currentTimeMillis()
                    refreshing.set(false)
                    if (changed) notifyChanged()
                }
            }
        }
        return downloadCounts[parentId] ?: 0
    }

    /**
     * Re-reads the alert list now.
     *
     * A new alert found while he sits on home has to move the poster in front of him, not at the
     * next bind past the thirty-second mark.
     */
    fun refreshAlerts() {
        alertsAt = 0L
        if (refreshingAlerts.get()) {
            // The scan already running read the list before this change, so its result is stale the
            // moment it lands: ask for one more after it rather than dropping the change.
            alertsAgain.set(true)
            return
        }
        alerts()
    }

    /** Set when an alert change arrived while a scan was already reading the list. */
    private val alertsAgain = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Asks for a fresh download scan now.
     *
     * Called when a download lands or is deleted: nothing else in that path touches these counts,
     * so a poster on screen kept its old number until he scrolled that row.
     */
    fun refreshDownloads() {
        downloadCountsAt = 0L
        // One scan for a burst of changes. A failure and a cancel of the same download arrive as two
        // calls, and so do a type change and its clean-up, and each scan is a full enumeration, a
        // stat per record and a rebind of every list. The scan is therefore scheduled a moment
        // later and reads whatever the state is by then, so the burst costs one of each.
        if (!refreshScheduled.compareAndSet(false, true)) return
        refreshing.set(true)
        scanner.schedule({
            refreshScheduled.set(false)
            try {
                downloadCounts = countDownloads()
            } catch (t: Throwable) {
                // The last answer stands.
            } finally {
                downloadCountsAt = System.currentTimeMillis()
                refreshing.set(false)
                notifyChanged()
            }
        }, REFRESH_COALESCE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Set while a coalesced scan is waiting to run, so a burst of changes asks for one scan. */
    private val refreshScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * How many social files the folder holds, counted with the download counts.
     *
     * The folder card has no page id of its own, so the badge had nothing to read and showed no
     * numbers at all; this is the number it shows.
     */
    @Volatile
    private var socialFileCount: Int = 0

    /** The apiName of the header a child belongs to, or null when it has no header. */
    private fun headerApiName(parentId: Int): String? = getKey<DownloadObjects.DownloadHeaderCached>(
        DOWNLOAD_HEADER_CACHE, parentId.toString()
    )?.apiName

    private fun countDownloads(): Map<Int, Int> {
        val counts = mutableMapOf<Int, Int>()
        val bySeason = mutableMapOf<Int, MutableMap<Int, MutableSet<Int>>>()
        var social = 0
        // A record with no episode number cannot be told from another one, so each counts on its own.
        var unnamed = 0
        val context = com.lagradost.cloudstream3.CloudStreamApp.context ?: return counts
        getKeys(DOWNLOAD_EPISODE_CACHE)?.forEach { key ->
            val cached = getKey<DownloadObjects.DownloadEpisodeCached>(key) ?: return@forEach
            // The entry is written when a download starts resolving its links, not when the file
            // lands, so its existence says nothing. Nor does the file's: the downloader writes
            // straight into the final file and keeps a failed or paused one to resume from. Only a
            // download the app itself calls finished counts.
            if (!VideoDownloadManager.isLanded(context, cached.id)) return@forEach
            counts[cached.parentId] = (counts[cached.parentId] ?: 0) + 1
            val seasonOf = downloadSeasonKey(cached.season)
            val perSeason = bySeason.getOrPut(cached.parentId) { mutableMapOf() }
            val episodes = perSeason.getOrPut(seasonOf) { mutableSetOf() }
            val episodeNumber = cached.episode
            if (episodeNumber != null) episodes += episodeNumber else episodes += -(++unnamed)
            // A social header's children are qualities of one video each, so the folder's number is
            // the number of files, not the number of links.
            if (com.lagradost.cloudstream3.utils.social.SocialDownloader.isSocial(
                    headerApiName(cached.parentId)
                )
            ) {
                social++
            }
        }
        socialFileCount = social
        downloadsBySeason = bySeason
        return counts
    }

    /**
     * The number a download of an episode is filed under: the season the episode carries, or 0 when
     * it carries none.
     *
     * The record and the gold bar's lookup both go through this, because they used to disagree -
     * the record stored the season the episode displayed, and the bar looked up a different number,
     * so a page with 24 files on it read «0/24».
     */
    /** The series whose records have already been through [attributeMissingSeasons]. */
    private val attributed = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /**
     * The key a download with no season of its own is filed under.
     *
     * Not 0: a page with no season numbering at all would share a key with a real season 0, and a
     * box keyed 0 would then count another season's files. A number no season can carry keeps the
     * two apart, and both sides - the record and the box - read it through [downloadSeasonKey].
     */
    const val NO_SEASON: Int = Int.MIN_VALUE

    fun downloadSeasonKey(season: Int?): Int = season ?: NO_SEASON

    /**
     * How many episodes of one season of this series are on the phone.
     *
     * The gold bar's box counts what he has downloaded, which is his own wording for it: a
     * season's aired count is the tracker's number and stays where it is written to the tracker.
     * The scan is the poster badge's scan, so this never starts a second one: it asks for the
     * series' count first, which is what refreshes both maps on the background thread.
     */
    /**
     * Writes the season a download record never stored.
     *
     * A record written before the bar keyed its boxes by the season the page displays carries no
     * season at all whenever the extension numbers its seasons by index only: the record stored the
     * display season, and that was null. The page itself can say what the season is, but only while
     * it is open - at first start there is no page and nothing to match against - so the fill runs
     * there, once per series page, and only for the numbers the page gives one answer for.
     *
     * An episode number alone is not always enough: every season restarts at 1, so number 5 belongs
     * to both seasons of a two-season show. The name disambiguates those, and where the name does
     * not either, the record is left alone rather than guessed into the wrong season - it keeps
     * counting under the no-season key, which no box shows.
     *
     * A record that carries a season is never touched, 0 included: a real season 0 is a season the
     * page numbers, not a missing one.
     */
    fun attributeMissingSeasons(
        parentId: Int?,
        seasonOfEpisodeAndName: Map<Pair<Int, String?>, Int>,
        seasonOfEpisode: Map<Int, Int>,
    ) {
        if (parentId == null) return
        if (seasonOfEpisodeAndName.isEmpty() && seasonOfEpisode.isEmpty()) return
        // Once per series, not once per page load: the walk of the whole download cache is the cost,
        // and after the first pass every record of this series carries a season.
        if (!attributed.add(parentId)) return
        scanner.execute {
            runCatching {
                var changed = false
                getKeys(DOWNLOAD_EPISODE_CACHE)?.forEach { path ->
                    val cached = getKey<DownloadObjects.DownloadEpisodeCached>(path)
                        ?: return@forEach
                    if (cached.parentId != parentId) return@forEach
                    if (cached.season != null) return@forEach
                    val season = seasonOfEpisodeAndName[cached.episode to cached.name]
                        ?: seasonOfEpisode[cached.episode]
                        ?: return@forEach
                    setKey(
                        path.substringBeforeLast('/'),
                        path.substringAfterLast('/'),
                        cached.copy(season = season),
                    )
                    changed = true
                }
                if (changed) refreshDownloads()
            }
        }
    }

    /**
     * How many episodes of one season of this series are on the phone, or how many inside an
     * episode range when one is given.
     *
     * A season that aired as two cours is two boxes in the bar and one season number in the file
     * record, so a part asks for its own episodes: without the range both boxes counted every file
     * of the season and read «12/12» on the half he had downloaded nothing of.
     */
    fun downloadedCountForSeason(
        parentId: Int?,
        season: Int?,
        firstEpisode: Int? = null,
        lastEpisode: Int? = null,
    ): Int {
        if (parentId == null) return 0
        downloadedCount(parentId)
        val episodes = downloadsBySeason[parentId]?.get(downloadSeasonKey(season)) ?: return 0
        if (firstEpisode == null || lastEpisode == null) return episodes.size
        // A file with no episode number of its own is filed as a negative and belongs to no part.
        return episodes.count { it in firstEpisode..lastEpisode }
    }
}
