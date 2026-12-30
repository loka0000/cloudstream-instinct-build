package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the number on a poster is.
 *
 * Two things he asked for, and each one is pinned here: the poster's count is the series' own
 * episode count, and with "hide watched" on it is what is left to watch.
 */
class SeriesStatsTotalTest {
    @Test
    fun `the series' own count wins and the tracker total is the fallback`() {
        // The recorded site list says 13, the tracker says 12: the poster follows the series page,
        // because that is the number he sees when he opens it.
        assertEquals(13, SeriesStats.preferredTotal(recordedTotal = 13, trackerTotal = 12))
        // Nothing recorded yet: a tracker library item has only the tracker's number, and a
        // poster with nothing at all draws no badge rather than a zero.
        assertEquals(24, SeriesStats.preferredTotal(recordedTotal = null, trackerTotal = 24))
        assertNull(SeriesStats.preferredTotal(recordedTotal = null, trackerTotal = null))
        // A zero is not a total, on either side.
        assertNull(SeriesStats.preferredTotal(recordedTotal = 0, trackerTotal = 0))
        assertEquals(12, SeriesStats.preferredTotal(recordedTotal = 12, trackerTotal = 0))
    }

    @Test
    fun `the badge is the total, and what is left once watched ones are hidden`() {
        val entry = SeriesStats.Entry(total = 24, watched = 22)
        // Switch off: the whole list, and watching an episode does not move the badge.
        assertEquals(24, SeriesStats.posterCount(entry.total, entry.watched, hideWatched = false))
        // Switch on: the page shows only what he has not seen, so the poster counts the same.
        assertEquals(2, SeriesStats.posterCount(entry.total, entry.watched, hideWatched = true))
        // Caught up: nothing left, so no badge at all rather than a zero or a negative.
        assertEquals(0, SeriesStats.posterCount(entry.total, 24, hideWatched = true))
        // A watched count from another source cannot push the number above the total.
        assertEquals(24, SeriesStats.posterCount(24, -5, hideWatched = true))
        // Nothing known about the series: no badge, whichever way the switch is set.
        assertNull(SeriesStats.posterCount(null, 0, hideWatched = false))
        assertNull(SeriesStats.posterCount(0, 0, hideWatched = true))
    }
}
