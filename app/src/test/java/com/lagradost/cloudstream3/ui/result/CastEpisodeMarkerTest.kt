package com.lagradost.cloudstream3.ui.result

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The cast sheet's numbering, checked as strings: the screenshot test only draws pictures, so a
 * green run there says nothing about what a row is called.
 */
@RunWith(RobolectricTestRunner::class)
class CastEpisodeMarkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** The row's words, from the app's own resources rather than a literal in the test. */
    private fun marker(episode: ResultEpisode, firstNumber: Int?): String =
        CastEpisodeSheetViews.marker(context, episode, firstNumber)

    private fun seasonEpisode(season: Int, number: Int): String =
        context.getString(R.string.alerts_episode_season, season, number)

    private fun episodeOnly(number: Int): String =
        context.getString(R.string.cast_episode_only, number)

    private fun episode(number: Int, season: Int?) = ResultEpisode(
        headerName = "Black Clover",
        name = "Episode $number",
        poster = null,
        episode = number,
        seasonIndex = season?.minus(1),
        season = season,
        data = "",
        apiName = "sample",
        id = 100 + number,
        index = number,
        position = 0L,
        duration = 0L,
        score = null,
        description = null,
        isFiller = null,
        tvType = TvType.Anime,
        parentId = 1,
        videoWatchState = VideoWatchState.None,
    )

    /** A season the site numbers 13..24 reads as the series' own 1..12. */
    @Test
    fun numbersFromTheFirstEpisodeOfTheSeason() {
        assertEquals(seasonEpisode(2, 1), marker(episode(13, 2), 13))
        assertEquals(seasonEpisode(2, 12), marker(episode(24, 2), 13))
    }

    /** A season already numbered from one is left exactly as it is. */
    @Test
    fun leavesASeasonNumberedFromOneAlone() {
        assertEquals(seasonEpisode(1, 1), marker(episode(1, 1), 1))
        assertEquals(seasonEpisode(1, 12), marker(episode(12, 1), 1))
    }

    /** A gap in the site's numbers is kept, not closed up. */
    @Test
    fun keepsAGapInTheSourceNumbers() {
        assertEquals(episodeOnly(1), marker(episode(1, null), 1))
        assertEquals(episodeOnly(2), marker(episode(2, null), 1))
        assertEquals(episodeOnly(4), marker(episode(4, null), 1))
        assertEquals(episodeOnly(5), marker(episode(5, null), 1))
    }

    /**
     * The base is the season's smallest episode, whatever order the source sent it in, and a
     * special does not count as one.
     */
    @Test
    fun takesTheSmallestEpisodeAsTheBaseWhateverOrderTheSourceSent() {
        val ascending = (13..24).map { episode(it, 2) }
        val descending = (24 downTo 13).map { episode(it, 2) }
        val withSpecial = listOf(episode(0, 2)) + ascending

        assertEquals(13, CastEpisodeSheetViews.base(ascending, ascending))
        assertEquals(13, CastEpisodeSheetViews.base(descending, descending))
        assertEquals(13, CastEpisodeSheetViews.base(withSpecial, withSpecial))

        // The season wins over the range it was sliced into: a second range still numbers from
        // the season's first episode.
        val secondRange = (21..40).map { episode(it, 2) }
        val fullSeason = (13..40).map { episode(it, 2) }
        assertEquals(13, CastEpisodeSheetViews.base(fullSeason, secondRange))
        assertEquals(21, CastEpisodeSheetViews.base(null, secondRange))

        val base = CastEpisodeSheetViews.base(descending, descending)
        assertEquals(seasonEpisode(2, 1), marker(episode(13, 2), base))
        assertEquals(seasonEpisode(2, 12), marker(episode(24, 2), base))
    }

    /** A zero-numbered special is labelled apart, and never counted as episode one. */
    @Test
    fun labelsSpecialsApart() {
        assertEquals(context.getString(R.string.cast_episode_special), marker(episode(0, 2), 13))
    }

    /** With no numbered episode in the season there is nothing to offset from. */
    @Test
    fun fallsBackWhenTheSeasonHasNoNumberedEpisode() {
        assertEquals(episodeOnly(1), marker(episode(5, null), null))
    }
}
