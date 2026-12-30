package com.lagradost.cloudstream3.ui.player

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.RenderHarness
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where the skip controls sit on the phone player.
 *
 * His spec, in his words on Dec 26: the skip-intro button moves from the top-right to the
 * bottom-left, above the video bar. Not into the row of buttons - that was a wrong turn and it is
 * reverted here. So the checks are about position, not parentage: the chip must be above the
 * progress bar, at the left, and in the lower part of the screen. The defect he reports on
 * instinct-15 is that it draws at the top-left instead, which is what a position check catches and
 * a parentage check does not.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class PlayerSkipChipRenderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val themed: Context by lazy { ContextThemeWrapper(app, R.style.AppTheme) }

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent is ViewGroup) {
            if (parent === ancestor) return true
            parent = parent.parent
        }
        return false
    }

    private fun inflate() =
        LayoutInflater.from(themed).inflate(R.layout.player_custom_layout, null, false)

    private fun absoluteTop(view: View): Int {
        var top = 0
        var v: View? = view
        while (v != null) {
            top += v.top
            v = v.parent as? View
        }
        return top
    }

    private fun dp(value: Int): Int = (value * app.resources.displayMetrics.density).toInt()

    private fun absoluteLeft(view: View): Int {
        var left = 0
        var v: View? = view
        while (v != null) {
            left += v.left
            v = v.parent as? View
        }
        return left
    }

    /** Landscape, at his phone's own size, laid out for real so the positions mean something. */
    private fun laidOut(): View {
        val root = inflate()
        // The same visibility the picture is taken with. The first version of this test showed only
        // the intro chip, so the bar stayed short, the chip landed low and the test passed while the
        // published render showed it at the top of the screen. A test that lays out a different
        // screen from the one that is photographed proves nothing.
        root.findViewById<View>(R.id.player_skip_intro_button).isVisible = true
        root.findViewById<View>(R.id.skip_chapter_button).isVisible = true
        root.findViewById<View>(R.id.player_controls_scroll)?.isVisible = true
        root.findViewById<View>(R.id.player_metadata_scrim)?.isVisible = false
        root.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, WIDTH, HEIGHT)
        return root
    }

    /**
     * The measured positions go to a file as well as to the assertion message: Gradle prints the
     * message only in its report, and the workflow can cat a file into the run summary, so this is
     * how the numbers become readable from a run.
     */
    private fun dumpGeometry(root: View) {
        val intro = root.findViewById<View>(R.id.player_skip_intro_button)
        val bottomBar = root.findViewById<View>(R.id.bottom_player_bar)
        val videoBar = root.findViewById<View>(R.id.player_video_bar)
        val line = "chipTop=" + absoluteTop(intro) +
                " chipHeight=" + intro.height +
                " chipLeft=" + absoluteLeft(intro) +
                " bottomBarTop=" + absoluteTop(bottomBar) +
                " bottomBarHeight=" + bottomBar.height +
                " videoBarTop=" + absoluteTop(videoBar) +
                " screenHeight=" + HEIGHT
        runCatching {
            val dir = java.io.File("build/reports/renders").apply { mkdirs() }
            java.io.File(dir, "chip_geometry.error.txt").writeText(line + "\n")
        }
        println("chip geometry: $line")
    }

    @Test
    fun theIntroChipSitsAboveTheProgressBarAtTheLeft() {
        val root = laidOut()
        dumpGeometry(root)
        val intro = root.findViewById<View>(R.id.player_skip_intro_button)
        val bar = root.findViewById<View>(R.id.player_video_bar)
        val bottomBar = root.findViewById<View>(R.id.bottom_player_bar)

        // Above the progress bar, not on it and not under it.
        assertTrue(
            "the chip's bottom is above the progress bar",
            absoluteTop(intro) + intro.height <= absoluteTop(bar)
        )
        // In the lower part of the player: this is the check that fails if it is ever drawn at the
        // top of the screen, which is what he sees on his phone.
        assertTrue(
            "the chip is in the bottom half of the player, not at the top: chipTop=" +
                    "${absoluteTop(intro)} bottomBarTop=${absoluteTop(bottomBar)} " +
                    "videoBarTop=${absoluteTop(bar)} height=$HEIGHT",
            absoluteTop(intro) > HEIGHT / 2
        )
        // At the left edge.
        assertTrue(
            "the chip is on the left",
            absoluteLeft(intro) < WIDTH / 4
        )
        // Directly above it, not merely somewhere above it: the check that passed while the chip
        // sat 500 pixels away at the top of the screen was "above", so this one measures the gap.
        val gap = absoluteTop(bar) - (absoluteTop(intro) + intro.height)
        assertTrue(
            "the chip sits directly above the progress bar, the gap was $gap px " +
                    "(chipTop=${absoluteTop(intro)} chipHeight=${intro.height} " +
                    "videoBarTop=${absoluteTop(bar)})",
            gap in 0..dp(24)
        )
    }

    /**
     * The scrub preview must still show when the player shows it, and it must not be what decides
     * the bar's height. Both halves matter: the preview is a feature, and the bar sizing itself to
     * the preview is what pushed the skip chips to the top of the screen.
     */
    @Test
    fun theScrubPreviewStillShowsAndDoesNotSizeTheBar() {
        val root = inflate()
        root.findViewById<View>(R.id.player_skip_intro_button).isVisible = true
        root.findViewById<View>(R.id.skip_chapter_button).isVisible = true
        root.findViewById<View>(R.id.player_controls_scroll)?.isVisible = true

        fun layOut() {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, WIDTH, HEIGHT)
        }

        val preview = root.findViewById<View>(R.id.previewFrameLayout)
        val previewImage = root.findViewById<android.widget.ImageView>(R.id.previewImageView)
        val bar = root.findViewById<View>(R.id.bottom_player_bar)

        layOut()
        val barWithoutPreview = bar.height

        // What a scrub does: the bar turns the frame on and the loader fills the image.
        preview.isVisible = true
        previewImage.setImageBitmap(
            android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        )
        layOut()

        // The numbers go to a file the workflow publishes, so a failure is readable without the
        // run's log viewer.
        val report = "previewVisible=" + preview.isVisible +
                " previewWidth=" + preview.width +
                " previewHeight=" + preview.height +
                " hasImage=" + (previewImage.drawable != null) +
                " barHeightWithoutPreview=" + barWithoutPreview +
                " barHeightWithPreview=" + bar.height +
                " previewTop=" + absoluteTop(preview)
        runCatching {
            val dir = java.io.File("build/reports/renders").apply { mkdirs() }
            java.io.File(dir, "preview_geometry.error.txt").writeText(report + "\n")
        }

        assertTrue("the preview frame is visible while scrubbing: $report", preview.isVisible)
        assertTrue(
            "the preview frame has a size: $report",
            preview.width > 0 && preview.height > 0
        )
        assertTrue("the preview carries an image: $report", previewImage.drawable != null)
        assertTrue("the bar does not grow for the preview: $report", bar.height == barWithoutPreview)
    }

    @Test
    fun theChipsAreOrderedChildrenOfTheBottomBar() {
        val root = inflate()
        val intro = root.findViewById<View>(R.id.player_skip_intro_button)
        val chapter = root.findViewById<View>(R.id.skip_chapter_button)
        val bar = root.findViewById<View>(R.id.bottom_player_bar)
        val block = root.findViewById<View>(R.id.player_chip_block)
        val row = root.findViewById<View>(R.id.player_controls_scroll)
        val videoBar = root.findViewById<View>(R.id.player_video_bar)

        // He asked for it above the video bar, not with the other buttons.
        assertTrue("the intro chip is not in the control row", !isInside(intro, row))
        assertTrue("the chapter chip is not in the control row", !isInside(chapter, row))

        // The chips and the video bar share one block, so the chips are glued to the top of the
        // progress row however tall the bar gets. Being the first children of the bar itself was
        // not enough: the bar also holds the weighted control row, so its top is the top of the
        // screen and that is where the chips drew.
        val parent = block as ViewGroup
        assertTrue("the chip block is inside the bottom bar", isInside(block, bar))
        assertTrue("the intro chip is a child of the chip block", intro.parent === parent)
        assertTrue("the chapter chip is a child of the chip block", chapter.parent === parent)
        // His spec: the intro chip sits directly above the progress bar, at the left. The chip block
        // is vertical, so that means the intro chip is the last child before the bar and the chapter
        // chip sits above it. This check encodes the row order that puts the intro chip directly
        // above the bar; it is NOT the authority on his spec. The position test above - bottom half,
        // left, within 24dp above the progress bar - is that authority, and it must never be
        // loosened to make a build pass. The assertion replaced here encoded the earlier attempt's
        // row order (intro first), which is the opposite of "directly above the bar".
        assertTrue(
            "the intro chip is the last child before the progress bar: intro=" +
                    parent.indexOfChild(intro) + " chapter=" + parent.indexOfChild(chapter) +
                    " videoBar=" + parent.indexOfChild(videoBar),
            parent.indexOfChild(intro) == parent.indexOfChild(videoBar) - 1
        )
        assertTrue(
            "the chapter chip sits above the intro chip",
            parent.indexOfChild(chapter) < parent.indexOfChild(intro)
        )
    }

    @Test
    fun rendersThePlayerBottomBar() = RenderHarness.attempt("21_player_skip_chips_v2") {
        val root = inflate()
        val bar = root.findViewById<View>(R.id.bottom_player_bar)
        bar.isVisible = true

        val intro = root.findViewById<TextView>(R.id.player_skip_intro_button)
        intro.isVisible = true
        intro.text = themed.getString(R.string.player_skip_intro_button, "1:25")

        val chapter = root.findViewById<TextView>(R.id.skip_chapter_button)
        chapter.isVisible = true
        chapter.text = themed.getString(R.string.video_skip_op)

        root.findViewById<View>(R.id.player_controls_scroll)?.isVisible = true
        root.findViewById<View>(R.id.player_metadata_scrim)?.isVisible = false

        // Landscape at his phone's size: the row is a horizontal scroller, so a portrait canvas
        // showed three of the buttons and looked like a different player.
        RenderHarness.render(
            root,
            "21_player_skip_chips_v2",
            full = true,
            width = WIDTH,
            height = HEIGHT
        )
        assertTrue("the picture has the bar", bar.isVisible)
    }

    private companion object {
        const val WIDTH = 2400
        const val HEIGHT = 1080
    }
}
