package com.lagradost.cloudstream3.ui.alerts

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.RenderHarness
import com.lagradost.cloudstream3.utils.NewEpisodeAlerts
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The bell page, drawn with the updates page's own rows and day headers.
 *
 * He asked for the list on this page to look like the list in the library: the poster, the series
 * name, the episode, and اليوم / أمس / منذ N أيام above each day - while the page keeps its own
 * hours and skip hours and its own buttons. The test drives the same two builders the page itself
 * uses, so the picture is of the real rows, and the only thing it supplies is what the page would
 * carry: a few alerts, and a picture standing in for the posters (the harness has no image loader,
 * which is why every render here shows a placeholder).
 *
 * It is drawn twice, at his width and on a narrower phone, because a button row that only fits at
 * one width is a row that will break at another.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class AlertsPageRenderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val themed: Context by lazy { ContextThemeWrapper(app, R.style.AppTheme) }

    private fun poster(): Bitmap {
        val bitmap = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawPaint(Paint().apply {
            shader = LinearGradient(
                0f, 0f, 400f, 600f,
                intArrayOf(0xFF1E3A5A.toInt(), 0xFF2E7C8A.toInt(), 0xFFB06A3A.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
        })
        return bitmap
    }

    /** The page as he would see it with a few days of alerts on it. */
    private fun buildPage(): View {
        val root = LayoutInflater.from(themed)
            .inflate(R.layout.activity_new_episodes, null, false).apply {
                // Detached from a window a view has no configuration to inherit a direction from
                // and falls back to left to right, which is not the screen he sees.
                layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
        val list = root.findViewById<LinearLayout>(R.id.alerts_list)
        // The page with alerts on it: the empty note is gone, the buttons are the page's own.
        root.findViewById<View>(R.id.alerts_empty).isVisible = false
        root.findViewById<TextView>(R.id.alerts_hours).text =
            themed.resources.getQuantityString(R.plurals.alerts_hours, 12, 12)
        root.findViewById<TextView>(R.id.alerts_skip_hours).text =
            themed.resources.getQuantityString(R.plurals.alerts_skip_hours, 6, 6)

        val picture = poster()
        val now = System.currentTimeMillis()
        val days = listOf(
            themed.getString(R.string.updates_today) to listOf(
                NewEpisodeAlerts.Alert(
                    id = "a", parentId = 1, title = "Kyoufu Collector",
                    episode = 12, season = 1, at = now - 25 * 60_000L
                ),
                NewEpisodeAlerts.Alert(
                    id = "b", parentId = 2, title = "بيت التنين",
                    episode = 7, season = 2, at = now - 3 * 3_600_000L
                ),
            ),
            themed.getString(R.string.updates_yesterday) to listOf(
                NewEpisodeAlerts.Alert(
                    id = "c", parentId = 3, title = "الاختبار",
                    episode = 2, season = 1, at = now - 26 * 3_600_000L
                ),
            ),
        )
        days.forEach { (day, alerts) ->
            val label = themed.resources.getQuantityString(
                R.plurals.alerts_day, alerts.size, day, alerts.size
            )
            list.addView(alertsDayHeader(themed, list, label) {})
            alerts.forEach { alert ->
                val row = alertRowView(
                    context = themed,
                    parent = list,
                    alert = alert,
                    selecting = false,
                    selected = emptySet(),
                    onSelected = { _, _ -> },
                    onDelete = {},
                    timeAgo = { at -> alertTimeAgo(themed, at) },
                )
                // The harness has no image loader: the poster stands in, as on the other renders.
                row.findViewById<ImageView>(R.id.update_poster).apply {
                    isVisible = true
                    setImageBitmap(picture)
                }
                list.addView(row)
            }
        }
        return root
    }

    /**
     * The row is the updates row and it runs from the right: the poster is the row's first child
     * and the delete its last, in a row that took the page's direction rather than falling back to
     * left to right. Compared by order, because where a child sits inside a row is the row's own
     * business; the picture is what shows it drawn.
     */
    private fun assertRowRunsFromTheRight(root: View) {
        val list = root.findViewById<LinearLayout>(R.id.alerts_list)
        val first = list.getChildAt(1) as ViewGroup
        assertTrue(
            "the row runs from the right (poster first, delete last, direction " +
                "${first.layoutDirection})",
            first.layoutDirection == View.LAYOUT_DIRECTION_RTL &&
                first.getChildAt(0).id == R.id.update_poster &&
                first.getChildAt(first.childCount - 1).id == R.id.update_download
        )
    }

    /** Every control is inside the page, not running off either edge of it. */
    private fun assertControlsFit(root: View, width: Int) {
        listOf(
            R.id.alerts_back, R.id.alerts_refresh, R.id.alerts_select, R.id.alerts_browser
        ).forEach { id ->
            val view = root.findViewById<View>(id)
            assertTrue(
                "control $id stays inside the page at ${width}px " +
                    "(left ${view.left}, right ${view.right})",
                view.left >= 0 && view.right <= width
            )
        }
    }

    @Test
    fun rendersTheAlertsPage() = RenderHarness.attempt("26_alerts_page_arabic") {
        assumeTrue(
            "the alerts render is asked for by the render step",
            System.getProperty("instinctSearchRenders") == "true"
        )
        val root = buildPage()
        RenderHarness.render(root, "26_alerts_page_arabic", full = true)
        assertRowRunsFromTheRight(root)
        assertControlsFit(root, 1080)
        assertTrue(
            "the day header is the updates page's own header",
            (root.findViewById<LinearLayout>(R.id.alerts_list).getChildAt(0) as TextView)
                .text.toString().contains(themed.getString(R.string.updates_today))
        )
    }

    @Test
    fun rendersTheAlertsPageOnANarrowPhone() =
        RenderHarness.attempt("27_alerts_page_narrow_arabic") {
            assumeTrue(
                "the alerts render is asked for by the render step",
                System.getProperty("instinctSearchRenders") == "true"
            )
            // 960px is a 320dp phone, narrower than his: the buttons have to hold there too.
            val root = buildPage()
            RenderHarness.render(root, "27_alerts_page_narrow_arabic", full = true, width = 960)
            assertRowRunsFromTheRight(root)
            assertControlsFit(root, 960)
        }
}
