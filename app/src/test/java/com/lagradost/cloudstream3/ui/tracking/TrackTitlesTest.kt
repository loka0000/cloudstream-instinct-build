package com.lagradost.cloudstream3.ui.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the titles say, pinned without a site.
 *
 * Stage 1 of the season/part port: the parsers and the grouping, tested here so the first real
 * check is not his phone. Every case below is a shape his own sites publish: an English franchise
 * numbered in words, an Arabic one numbered in Arabic-Indic digits, and one numbered by ordinal.
 */
class TrackTitlesTest {

    @Test
    fun `a season in digits is that season`() {
        assertEquals(2, TrackTitles.seasonInTitle("Season 2"))
        assertEquals(2, TrackTitles.seasonInTitle("2nd Season"))
        assertEquals(4, TrackTitles.seasonInTitle("Mushoku Tensei S4"))
        assertEquals(3, TrackTitles.seasonInTitle("Season 3 (2025)"))
    }

    @Test
    fun `an Arabic season, in digits or in the ordinal word`() {
        assertEquals(2, TrackTitles.seasonInTitle("الموسم الثاني"))
        assertEquals(2, TrackTitles.seasonInTitle("الموسم ٢"))
        assertEquals(1, TrackTitles.seasonInTitle("الموسم الأول"))
        assertEquals(3, TrackTitles.seasonInTitle("موسم ۳"))
    }

    @Test
    fun `an ordinal belongs to its own keyword when a title names both`() {
        assertEquals(2, TrackTitles.seasonInTitle("الموسم الثاني - الجزء الأول"))
        assertEquals(1, TrackTitles.partInTitle("الموسم الثاني - الجزء الأول"))
        assertEquals(1, TrackTitles.seasonInTitle("الجزء الثاني من الموسم الأول"))
        assertEquals(2, TrackTitles.partInTitle("الجزء الثاني من الموسم الأول"))
    }

    @Test
    fun `a title that names no season answers nothing`() {
        assertNull(TrackTitles.seasonInTitle("بيت بابا"))
        assertNull(TrackTitles.seasonInTitle("Dad's house"))
        assertNull(TrackTitles.seasonInTitle(null))
    }

    @Test
    fun `a part is a part, not a season`() {
        assertEquals(2, TrackTitles.partInTitle("Part 2"))
        assertEquals(1, TrackTitles.partInTitle("الجزء الأول"))
        assertEquals(3, TrackTitles.partInTitle("الجزء ٣"))
        assertNull(TrackTitles.partInTitle("Season 2"))
    }

    @Test
    fun `what kind of entry it is, in one vocabulary`() {
        assertEquals("movie", TrackTitles.kindOf("MOVIE"))
        assertEquals("ova", TrackTitles.kindOf("OVA"))
        assertEquals("special", TrackTitles.kindOf("SPECIAL"))
        assertEquals("series", TrackTitles.kindOf("TV"))
        assertEquals("series", TrackTitles.kindOf(null))
    }

    @Test
    fun `Arabic-Indic digits become Latin ones`() {
        assertEquals("الحلقة 5", TrackTitles.digitsToLatin("الحلقة ٥"))
        assertEquals("12", TrackTitles.digitsToLatin("۱۲"))
        assertEquals("Season 2", TrackTitles.digitsToLatin("Season 2"))
    }

    @Test
    fun `a year, from a date string or from a timestamp`() {
        assertEquals("2024", TrackTitles.yearOf("2024-01-11"))
        assertEquals("", TrackTitles.yearOf("n/a"))
        assertEquals("1970", TrackTitles.yearOfMillis(0L))
        assertEquals("2026", TrackTitles.yearOfMillis(1_767_225_600_000L))
        assertEquals("", TrackTitles.yearOfMillis(null))
    }

    @Test
    fun `a season's parts group under its number, in part order`() {
        val season = listOf(
            TrackSeason(key = 12, number = 2, part = true, partNumber = 2),
            TrackSeason(key = 11, number = 2, part = true, partNumber = 1),
            TrackSeason(key = 1, number = 1, part = false),
        )
        val groups = season.groups()
        assertEquals(2, groups.size)
        assertEquals(1, groups[0].number)
        assertEquals(2, groups[1].number)
        assertEquals(listOf(11, 12), groups[1].parts.map { it.key })
    }
}
