package com.lagradost.cloudstream3.ui.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The fold that numbers a walk: the site's own season and part, never the position.
 *
 * Every case here carries a title on purpose. With no title, the two branches that read one are dead
 * and the numbering silently falls back to the running count - which is exactly the positional
 * renumbering the port replaced, and what the parsers alone could not catch.
 */
class FoldSeasonsTest {

    private fun season(
        key: Int,
        title: String?,
        seasonKey: String = "",
        sourceId: Long? = null,
    ) = TrackSeason(
        key = key,
        number = 0,
        part = false,
        title = title,
        seasonKey = seasonKey,
        sourceId = sourceId,
    )

    @Test
    fun `a split cour keeps its own season and numbers its parts`() {
        val folded = TrackingSources.foldSeasons(
            listOf(
                season(1, "بيت بابا الموسم الثاني - الجزء الأول"),
                season(2, "بيت بابا الموسم الثاني - الجزء الثاني"),
                season(3, "بيت بابا الموسم الثالث"),
            )
        )
        assertEquals(listOf(2, 2, 3), folded.map { it.number })
        assertEquals(listOf(1, 2, null), folded.map { it.partNumber })
    }

    @Test
    fun `a titled season is not renumbered by the entries before it`() {
        val folded = TrackingSources.foldSeasons(listOf(season(1, "Some Show 3rd Season")))
        assertEquals(3, folded.single().number)
        assertNull(folded.single().partNumber)
    }

    @Test
    fun `a later part gets a key of its own`() {
        val folded = TrackingSources.foldSeasons(
            listOf(
                season(10, "Some Show Part 1", sourceId = 55L),
                season(11, "Some Show Part 2", sourceId = 55L),
            )
        )
        assertEquals(2, folded.map { it.key }.distinct().size)
        // Part one keeps the key the entry already had, so a box hidden before the change stays
        // hidden; the later part must not share it, or one long-press hides both.
        assertEquals(10, folded[0].key)
    }

    @Test
    fun `a same-year pair separates when the second names its season`() {
        // The case that was actually broken: both entries carry the same year as their season key,
        // so the key alone says "one season" - only the title separates them, and with the title
        // missing this folded into one season with two parts.
        val folded = TrackingSources.foldSeasons(
            listOf(
                season(1, "Y", seasonKey = "2019"),
                season(2, "Y 2nd Season", seasonKey = "2019"),
            )
        )
        assertEquals(listOf(1, 2), folded.map { it.number })
        assertEquals(listOf(null, null), folded.map { it.partNumber })
    }

    @Test
    fun `the same site season written twice stays one season`() {
        val folded = TrackingSources.foldSeasons(
            listOf(
                season(1, null, seasonKey = "WINTER 2024"),
                season(2, null, seasonKey = "WINTER 2024"),
                season(3, null, seasonKey = "WINTER 2025"),
            )
        )
        assertEquals(listOf(1, 1, 2), folded.map { it.number })
        assertEquals(listOf(1, 2, null), folded.map { it.partNumber })
    }
}
