package com.lagradost.cloudstream3.ui.result

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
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
 * The page a card from «آخر التحديثات» opens on.
 *
 * Two things he asked for live on this page and nowhere else: the description in Arabic, and the
 * «الإعلان» button that plays the trailer in the app's own popup. The layout is the app's own, the
 * strings are the app's own, and the only thing the test supplies is what a loaded page would carry:
 * the Arabic overview TMDB answers with, the row of buttons under it, and a picture standing in for
 * the poster (the harness has no image loader, which is why every render here shows a placeholder).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class UpdatesDetailRenderTest {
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
        canvas.drawRect(0f, 470f, 400f, 600f, Paint().apply { color = 0x88000000.toInt() })
        return bitmap
    }

    @Test
    fun rendersTheUpdatesDetailPage() = RenderHarness.attempt("25_updates_detail_arabic") {
        assumeTrue(
            "the updates render is asked for by the render step",
            System.getProperty("instinctSearchRenders") == "true"
        )
        val view = LayoutInflater.from(themed).inflate(R.layout.fragment_result, null, false).apply {
            // Detached from a window a view has no configuration to inherit a direction from and
            // falls back to left to right, which drew the buttons on the wrong side: the page he
            // sees runs from the right.
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        // Everything a page carries before its data arrives, and everything this cast of the page
        // is not about: the guide bar, the cast, the tags, the episode list and the links.
        // The page's own container: hidden until the load finishes, so the picture asks for the
        // state a loaded page is in.
        view.findViewById<View>(R.id.result_finish_loading).isVisible = true
        listOf(
            R.id.result_loading, R.id.result_loading_error,
            R.id.result_gold_bar_scroll, R.id.result_gold_tmdb_notice,
            R.id.result_cast_text, R.id.result_cast_items, R.id.result_vpn, R.id.result_info,
            R.id.result_no_episodes, R.id.result_tag_holder, R.id.result_coming_soon,
            R.id.result_data_holder,
            R.id.result_smallscreen_holder, R.id.result_offline_notice,
            R.id.result_meta_content_rating, R.id.result_meta_status, R.id.result_meta_duration,
        ).forEach { id -> view.findViewById<View>(id)?.isVisible = false }

        view.findViewById<TextView>(R.id.result_title).text = "الاختبار"
        view.findViewById<TextView>(R.id.result_meta_site).text = "آخر التحديثات"
        view.findViewById<TextView>(R.id.result_meta_type).text = "مسلسل"
        view.findViewById<TextView>(R.id.result_meta_year).text = "٢٠٢٦"
        view.findViewById<TextView>(R.id.result_meta_rating).text = "٧.٤"
        view.findViewById<TextView>(R.id.result_description).text =
            "بعد سنوات من العمل في صمت، يجد طبيب شاب نفسه أمام قضية تعيد إليه كل ما ظن أنه تركه " +
                "خلفه. مسلسل من اثني عشر حلقة عن الاختيار بين ما يعرفه وما يخشى أن يعرفه."
        // The poster and its backdrop are the page's face, and both are hidden until a load brings
        // them: the holder is gone in the layout itself.
        val picture = poster()
        view.findViewById<View>(R.id.result_poster_holder).isVisible = true
        view.findViewById<ImageView>(R.id.result_poster).setImageBitmap(picture)
        view.findViewById<ImageView>(R.id.result_poster_background).setImageBitmap(picture)

        val trailer = view.findViewById<TextView>(R.id.result_trailer_action)
        // The button is the app's own, with the app's own label; the picture is the proof it is on
        // the page he reaches from «آخر التحديثات».
        assertTrue(
            "the trailer button is on the page",
            trailer.isVisible && trailer.text == themed.getString(R.string.result_trailer_action)
        )

        RenderHarness.render(view, "25_updates_detail_arabic", full = false)
        // The two buttons are laid out from the right, «الإعلان» first, the way the rest of the app
        // reads. Laid out left to right they sat under the wrong hand.
        val track = view.findViewById<View>(R.id.result_track_action)
        assertTrue(
            "«الإعلان» sits to the right of «التتبع»",
            trailer.left > track.left
        )
    }
}
