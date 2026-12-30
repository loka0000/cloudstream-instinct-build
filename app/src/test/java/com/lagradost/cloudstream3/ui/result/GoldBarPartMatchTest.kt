package com.lagradost.cloudstream3.ui.result

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Where the parts of one season meet the page: the page carries one count and one next-episode date
 * for a season that is two boxes in the bar, and each box has to take only what is its own.
 */
class GoldBarPartMatchTest {

    @Test
    fun `the page's next episode belongs to the part that holds it`() {
        // A 12 + 12 split: episode 13 is the second cour's first, and episode 5 the first cour's.
        assertEquals(false, boxHoldsEpisode(1, 12, 13, finished = true))
        assertEquals(true, boxHoldsEpisode(13, 24, 13, finished = false))
        assertEquals(true, boxHoldsEpisode(1, 12, 5, finished = false))
        assertEquals(false, boxHoldsEpisode(13, 24, 24 + 1, finished = false))
    }

    @Test
    fun `a box with no range is the whole season`() {
        assertEquals(true, boxHoldsEpisode(null, null, 13, finished = true))
    }

    @Test
    fun `a page with no episode number speaks only for the half still airing`() {
        assertEquals(true, boxHoldsEpisode(13, 24, null, finished = false))
        assertEquals(false, boxHoldsEpisode(1, 12, null, finished = true))
    }

    @Test
    fun `a finished half is not kept alive by the season's own count`() {
        // The page says the season has 24; this box holds 12 and all 12 have aired, so it is over.
        assertEquals(false, pageSaysMoreToCome(pageCount = 24, boxTotal = 12, released = 12))
        // The half that has not aired yet is still to come.
        assertEquals(true, pageSaysMoreToCome(pageCount = 24, boxTotal = 12, released = 0))
        // A box that is the whole season reads the page, as it always did.
        assertEquals(true, pageSaysMoreToCome(pageCount = 24, boxTotal = 24, released = 18))
        assertEquals(false, pageSaysMoreToCome(pageCount = 24, boxTotal = 24, released = 24))
        // No total from the tracker: the page's count is the box's.
        assertEquals(true, pageSaysMoreToCome(pageCount = 12, boxTotal = null, released = 4))
    }
}
