package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.remote.CastResume
import com.lagradost.cloudstream3.utils.DataStoreHelper
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a cast starts, by the player's own rule, checked as numbers. */
class CastResumeTest {
    private fun stored(position: Long, duration: Long) = DataStoreHelper.PosDur(position, duration)

    @Test
    fun resumesInTheMiddle() {
        assertEquals(600_000L, CastResume.position(stored(600_000L, 1_440_000L), null))
    }

    @Test
    fun startsOverNearEitherEnd() {
        assertEquals(0L, CastResume.position(stored(30_000L, 1_440_000L), null))
        assertEquals(0L, CastResume.position(stored(1_430_000L, 1_440_000L), null))
    }

    @Test
    fun startsOverPastAShorterStream() {
        assertEquals(0L, CastResume.position(stored(600_000L, 1_440_000L), 300_000L))
    }

    @Test
    fun nothingStoredMeansNothingToResume() {
        assertEquals(0L, CastResume.position(null, null))
        assertEquals(0L, CastResume.position(stored(0L, 1_440_000L), null))
        assertEquals(0L, CastResume.position(stored(600_000L, 0L), null))
    }
}
