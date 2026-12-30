package com.lagradost.cloudstream3.ui.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The cours split, pinned without a site: one season that aired as two, and the gates that keep it
 * from cutting a season that is really one.
 */
class CoursSplitTest {

    private val day = 86_400_000L

    private fun weekly(from: Int, count: Int, startAt: Long): List<Pair<Int, Long>> =
        (0 until count).map { (from + it) to (startAt + it * 7 * day) }

    @Test
    fun `a season that broke for a season is two parts`() {
        val dated = weekly(1, 12, 0L) + weekly(13, 12, 12 * 7 * day + 90 * day)
        val runs = CoursSplit.split(dated, 24, titleNamesPart = false)
        assertEquals(2, runs?.size)
        assertEquals(12, runs?.get(0)?.size)
        assertEquals(12, runs?.get(1)?.size)
    }

    @Test
    fun `a weekly season is not split`() {
        val dated = weekly(1, 24, 0L)
        assertNull(CoursSplit.split(dated, 24, titleNamesPart = false))
    }

    @Test
    fun `a title that already names a part is never split again`() {
        val dated = weekly(1, 12, 0L) + weekly(13, 12, 12 * 7 * day + 90 * day)
        assertNull(CoursSplit.split(dated, 24, titleNamesPart = true))
    }

    @Test
    fun `a half-published season is not cut in two`() {
        // A gap after episode 6 of a season that has 24: the runs cover 12 of 24, so it stays one.
        val dated = weekly(1, 6, 0L) + weekly(7, 6, 6 * 7 * day + 90 * day)
        assertNull(CoursSplit.split(dated, 24, titleNamesPart = false))
    }

    @Test
    fun `a short season is one cour by definition`() {
        val dated = weekly(1, 6, 0L) + weekly(7, 6, 6 * 7 * day + 90 * day)
        assertNull(CoursSplit.split(dated, 12, titleNamesPart = false))
    }

    private val start = 1_600_000_000_000L

    private fun season(total: Int, title: String? = "Some Anime") =
        TrackSeason(key = 9001, number = 1, part = false, title = title, total = total)

    @Test
    fun `each cours becomes its own box with its own count`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val parts = CoursSplit.partsOf(season(24), dated, start + 400 * day, dayOnly = false)
        assertEquals(2, parts?.size)
        assertEquals(listOf(1, 2), parts?.map { it.partNumber })
        assertEquals(listOf(12, 12), parts?.map { it.total })
        assertEquals(listOf(12, 12), parts?.map { it.released })
        assertEquals(listOf(true, true), parts?.map { it.part })
        // Both halves have aired out: neither may take the red box.
        assertEquals(listOf(true, true), parts?.map { it.finished })
        assertEquals(listOf(null, null), parts?.map { it.nextAirAt })
        // The episodes each box holds, so the bar can hand the page's one date to the right half.
        assertEquals(listOf(1, 13), parts?.map { it.firstEpisode })
        assertEquals(listOf(12, 24), parts?.map { it.lastEpisode })
    }

    @Test
    fun `a part keeps its season number and takes its key from the caller`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val parts = CoursSplit.partsOf(season(24), dated, start + 400 * day, false) { part ->
            if (part == 1) 7001 else 7002
        }
        assertEquals(listOf(7001, 7002), parts?.map { it.key })
        // The season number is the season's on both parts: the download key and the page match are
        // made from it, and a part's own episode numbering must never reach them.
        assertEquals(listOf(1, 1), parts?.map { it.number })
    }

    @Test
    fun `the half that is airing is the one with the next episode`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val parts = CoursSplit.partsOf(season(24), dated, start + 190 * day, dayOnly = false)
        val first = parts?.get(0)
        val second = parts?.get(1)
        assertEquals(true, first?.finished)
        assertEquals(12, first?.released)
        assertEquals(false, second?.finished)
        // Three of the second cour have aired by then, and its fourth is next - numbered inside
        // the part, the way Aniyomi does it, not 16 of the season.
        assertEquals(3, second?.released)
        assertEquals(4, second?.nextEpisode)
        assertEquals(start + 195 * day, second?.nextAirAt)
    }

    @Test
    fun `a part that has not started says when it starts`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val parts = CoursSplit.partsOf(season(24), dated, start + 30 * day, dayOnly = false)
        assertEquals(0, parts?.get(1)?.released)
        assertEquals(1, parts?.get(1)?.nextEpisode)
        assertEquals(start + 174 * day, parts?.get(1)?.startsAt)
        assertEquals(start + 174 * day, parts?.get(1)?.nextAirAt)
    }

    @Test
    fun `the parts of a season with no season key still fold into one season`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val parts = CoursSplit.partsOf(season(24, "Some Anime"), dated, start + 400 * day, false)
        val folded = TrackingSources.foldSeasons(parts!!)
        // One season, two parts, two keys: a blank season key must not turn the two halves into
        // two seasons with half a count each.
        assertEquals(listOf(1, 1), folded.map { it.number })
        assertEquals(listOf(1, 2), folded.map { it.partNumber })
        assertEquals(2, folded.map { it.key }.distinct().size)
    }

    @Test
    fun `a title that names a part is not split into parts`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        assertNull(CoursSplit.partsOf(season(24, "Some Anime Part 2"), dated, start + 400 * day, false))
    }

    @Test
    fun `a half-published season is left whole by the parts builder too`() {
        val dated = weekly(1, 6, start) + weekly(7, 6, start + 6 * 7 * day + 90 * day)
        assertNull(CoursSplit.partsOf(season(24), dated, start + 400 * day, false))
    }

    @Test
    fun `a published day counts as the whole day`() {
        val dated = weekly(1, 12, start) + weekly(13, 12, start + 12 * 7 * day + 90 * day)
        val lastAt = start + 12 * 7 * day + 90 * day + 11 * 7 * day
        // An hour after the last episode's own date: a date-only site has not aired it yet.
        val parts = CoursSplit.partsOf(season(24), dated, lastAt + 3_600_000L, dayOnly = true)
        assertEquals(11, parts?.get(1)?.released)
        assertEquals(12, parts?.get(1)?.nextEpisode)
        assertEquals(false, parts?.get(1)?.finished)
        // The same instant with real times: it has aired, and the season is over.
        val timed = CoursSplit.partsOf(season(24), dated, lastAt + 3_600_000L, dayOnly = false)
        assertEquals(12, timed?.get(1)?.released)
        assertEquals(true, timed?.get(1)?.finished)
    }
}
