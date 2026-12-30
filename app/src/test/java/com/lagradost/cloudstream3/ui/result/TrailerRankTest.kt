package com.lagradost.cloudstream3.ui.result

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The order he chose for TMDB's videos, pinned without a network.
 *
 * official Trailer, then Trailer, then official Teaser, then Teaser - and nothing that is not one of
 * those two types is ever picked, however well it ranks.
 */
class TrailerRankTest {

    @Test
    fun `an official trailer beats everything`() {
        assertEquals(0, TrailerPopup.tmdbRank("Trailer", official = true))
        assertEquals(1, TrailerPopup.tmdbRank("Trailer", official = false))
        assertEquals(2, TrailerPopup.tmdbRank("Teaser", official = true))
        assertEquals(3, TrailerPopup.tmdbRank("Teaser", official = false))
    }

    @Test
    fun `the order is the one he asked for`() {
        val ranked = listOf(
            TrailerPopup.tmdbRank("Teaser", false),
            TrailerPopup.tmdbRank("Teaser", true),
            TrailerPopup.tmdbRank("Trailer", false),
            TrailerPopup.tmdbRank("Trailer", true),
        ).filterNotNull().sorted()
        assertEquals(listOf(0, 1, 2, 3), ranked)
    }

    @Test
    fun `anything that is not a trailer or a teaser is never chosen`() {
        assertNull(TrailerPopup.tmdbRank("Featurette", true))
        assertNull(TrailerPopup.tmdbRank("Clip", true))
        assertNull(TrailerPopup.tmdbRank("Behind the Scenes", false))
        assertNull(TrailerPopup.tmdbRank("", true))
    }
}
