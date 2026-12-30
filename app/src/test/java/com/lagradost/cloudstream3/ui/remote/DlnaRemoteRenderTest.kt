package com.lagradost.cloudstream3.ui.remote

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.RenderHarness
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The remote control as it is drawn, with the level row in each of the states it can be in.
 *
 * The layout, its theme, its strings and its right-to-left direction are the app's own; the test
 * only fills in what a live session would have filled in - the episode, the device, where the
 * episode is, and which road to a quieter sound this set has. What it is here to show is the row
 * that decides whether he can ask for a level at all, because that row is the thing that changed
 * and a picture is the only way to see whether the long line fits beside the slider.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class DlnaRemoteRenderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val themed: Context by lazy { ContextThemeWrapper(app, R.style.AppTheme) }

    private fun remote(): View {
        assumeTrue(
            "the remote renders are asked for by the render step",
            System.getProperty("instinctSearchRenders") == "true"
        )
        return LayoutInflater.from(themed).inflate(R.layout.activity_dlna_remote, null, false).apply {
            // A view that is not in a window has no configuration to inherit a direction from, and
            // defaults to left to right: drawn that way, every row came out mirrored from what the
            // phone shows. The app is Arabic, so the picture is drawn right to left.
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
    }

    /** What a live session puts on the screen before the level row is decided. */
    private fun filled(view: View): View {
        // The two episode steps are in the layout already; they are hidden until the queue has an
        // episode to move to, and a cast started from a series page always has one.
        view.findViewById<TextView>(R.id.dlna_remote_previous).isVisible = true
        view.findViewById<TextView>(R.id.dlna_remote_next).isVisible = true
        view.findViewById<TextView>(R.id.dlna_remote_title).text = "The Rescue"
        view.findViewById<TextView>(R.id.dlna_remote_device).text = "Living room TV"
        view.findViewById<TextView>(R.id.dlna_remote_position).text = "12:34"
        view.findViewById<TextView>(R.id.dlna_remote_duration).text = "43:10"
        view.findViewById<SeekBar>(R.id.dlna_remote_seek).progress = 29
        view.findViewById<TextView>(R.id.dlna_remote_volume).text =
            themed.getString(R.string.cast_volume_level, 40)
        return view
    }

    private fun level(view: View, enabled: Boolean, percent: Int) {
        view.findViewById<SeekBar>(R.id.dlna_remote_attenuation_seek).apply {
            this.isEnabled = enabled
            progress = percent
        }
        view.findViewById<TextView>(R.id.dlna_remote_attenuation_level).text =
            themed.getString(R.string.remote_level_percent, percent)
    }

    /** 22. A set with a level under its own volume: the switch, the slider and the dB steps. */
    @Test
    fun rendersTheLevelOnTheSet() = RenderHarness.attempt("22_cast_remote_level_on_the_set") {
        val view = filled(remote())
        view.findViewById<ImageButton>(R.id.dlna_remote_db_down).isVisible = true
        view.findViewById<ImageButton>(R.id.dlna_remote_db_up).isVisible = true
        val toggle = view.findViewById<CheckBox>(R.id.dlna_remote_attenuation_toggle).apply {
            isVisible = true
            isChecked = true
            refreshDrawableState()
        }
        // The picture is not the proof of this: the renderer draws the box but not its tick, so
        // the state is asserted here and the run is what says the switch is on.
        assertTrue("the switch is on in this state", toggle.isChecked)
        level(view, enabled = true, percent = 60)
        RenderHarness.render(view, "22_cast_remote_level_on_the_set", full = false)
        // Right to left means the earlier episode sits on the right, as it does on the phone.
        val previous = view.findViewById<TextView>(R.id.dlna_remote_previous)
        val next = view.findViewById<TextView>(R.id.dlna_remote_next)
        assertTrue(
            "«الحلقة السابقة» sits to the right of «الحلقة التالية»",
            previous.left > next.left
        )
    }

    /** 23. A set with no volume of its own: the sound is lowered on the phone, so no switch. */
    @Test
    fun rendersTheLevelOnThePhone() = RenderHarness.attempt("23_cast_remote_level_on_the_phone") {
        val view = filled(remote())
        view.findViewById<CheckBox>(R.id.dlna_remote_attenuation_toggle).isVisible = false
        level(view, enabled = true, percent = 60)
        RenderHarness.render(view, "23_cast_remote_level_on_the_phone", full = false)
    }

    /** 24. Neither road: the slider cannot move, and the row says why. */
    @Test
    fun rendersTheLevelNowhere() = RenderHarness.attempt("24_cast_remote_level_nowhere") {
        val view = filled(remote())
        view.findViewById<CheckBox>(R.id.dlna_remote_attenuation_toggle).isVisible = false
        level(view, enabled = false, percent = 60)
        view.findViewById<TextView>(R.id.dlna_remote_attenuation_level).text =
            themed.getString(R.string.remote_level_no_road)
        RenderHarness.render(view, "24_cast_remote_level_nowhere", full = false)
    }
}
