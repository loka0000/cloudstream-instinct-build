package com.lagradost.cloudstream3.ui.player

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.AppContextUtils.setSeriesWatchedPercentage
import com.lagradost.cloudstream3.utils.AppContextUtils.watchedPercentage
import com.lagradost.cloudstream3.utils.AppContextUtils.watchedPercentageFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The watched point, per series.
 *
 * He asked for one thing in one sentence: long-press the mark on the player's bar, drag it, and
 * that point is the point this series counts as watched at - while every other series stays on the
 * setting. The storing is what makes that true across episodes and across a restart, so it is
 * tested where it lives rather than only through the player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeriesWatchedPointTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun startFromTheSetting() {
        // The general setting, set to a known value so "fell back to the setting" is checkable.
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(app)
        prefs.edit().putInt(app.getString(R.string.watched_threshold_key), 90).apply()
        app.setSeriesWatchedPercentage("parent:1", 100)
        app.setSeriesWatchedPercentage("parent:2", 100)
    }

    @Test
    fun `a series with no point of its own follows the setting`() {
        assertEquals(90, app.watchedPercentageFor("parent:1"))
        assertNull(app.seriesWatchedPointOf("parent:1"))
    }

    @Test
    fun `the point he drags belongs to that series and to no other`() {
        app.setSeriesWatchedPercentage("parent:1", 72)
        assertEquals(72, app.watchedPercentageFor("parent:1"))
        assertEquals(90, app.watchedPercentageFor("parent:2"))
    }

    @Test
    fun `the end of the bar clears the series instead of pinning it at a hundred`() {
        app.setSeriesWatchedPercentage("parent:1", 80)
        assertEquals(80, app.watchedPercentageFor("parent:1"))
        app.setSeriesWatchedPercentage("parent:1", 100)
        assertEquals(90, app.watchedPercentageFor("parent:1"))
    }

    @Test
    fun `a video with no series keeps the setting`() {
        app.setSeriesWatchedPercentage(null, 40)
        assertEquals(90, app.watchedPercentageFor(null))
        assertEquals(90, app.watchedPercentageFor(""))
    }

    /** The stored value itself, without the fallback, so the test can tell absent from ninety. */
    private fun Application.seriesWatchedPointOf(key: String): Int? =
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
            .getInt("series_watched_percent_$key", -1)
            .takeIf { it in 1..100 }

    @Test
    fun `the setting itself is untouched`() {
        app.setSeriesWatchedPercentage("parent:1", 33)
        assertEquals(90, app.watchedPercentage())
    }
}
