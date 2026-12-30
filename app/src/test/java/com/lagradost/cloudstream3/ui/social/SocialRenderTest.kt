package com.lagradost.cloudstream3.ui.social

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.appbar.MaterialToolbar
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.RenderHarness
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.search.SearchResultBuilder
import com.lagradost.cloudstream3.utils.social.SocialDownloader
import com.lagradost.cloudstream3.utils.social.SocialThumbnails
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * The social folder as it is drawn: its card beside a normal series card, a poster carrying both
 * numbers, and the folder's own page.
 *
 * The layouts, the drawables, the pills, the text sizes and the right-to-left direction are the
 * app's own: the cards here are the real grid item inflated and filled, and the page is the real
 * fragment layout, not a drawing of what they should look like. Two things are the test's: the
 * pictures inside the cards, because the render harness has no image loader (which is why every
 * other render in this app shows the grey placeholder), and the row of cards in place of the page's
 * RecyclerView, which needs an adapter and a live loader to fill itself.
 *
 * The picture each video gets is the app's own thumbnail code: the frames are supplied to it, the
 * choice among them is its own, and what the dark video ends up with is asserted separately in
 * SocialThumbnailsTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class SocialRenderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    /** The app's own theme: the cards read their colours from it. */
    private val themed: Context by lazy { ContextThemeWrapper(app, R.style.AppTheme) }

    private val files = mutableListOf<File>()

    @Before
    fun onlyInTheRenderStep() {
        assumeTrue(
            "the social renders are asked for by the render step",
            System.getProperty("instinctSearchRenders") == "true"
        )
        HomeChildItemAdapter.updatePosterSize(app)
        SearchResultBuilder.updateCache(app)
    }

    @After
    fun cleanUp() {
        SocialThumbnails.frameSource = null
        files.forEach { runCatching { it.delete() } }
        files.clear()
    }

    /** A picture standing in for a frame taken out of a video. */
    private fun frame(bright: Boolean, label: String = ""): Bitmap {
        val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (bright) {
            canvas.drawPaint(Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 480f, 270f,
                    intArrayOf(0xFF1E5A8A.toInt(), 0xFF3FA9C9.toInt(), 0xFFE8B15A.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
            })
            canvas.drawCircle(360f, 90f, 46f, Paint().apply { color = 0xFFFFF3C4.toInt() })
            canvas.drawRect(40f, 180f, 300f, 240f, Paint().apply { color = 0x66000000 })
        } else {
            canvas.drawColor(Color.rgb(4, 4, 6))
        }
        if (label.isNotEmpty()) {
            canvas.drawText(
                label, 24f, 44f,
                Paint().apply {
                    color = Color.WHITE
                    textSize = 30f
                    isAntiAlias = true
                }
            )
        }
        return bitmap
    }

    /** A card from the app's own grid item, filled the way the adapter fills it. */
    private fun card(
        context: Context,
        title: String,
        poster: Bitmap?,
        drawableRes: Int? = null,
        widthDp: Int = 114,
    ): View {
        val view = LayoutInflater.from(context).inflate(R.layout.search_result_grid, null, false)
        val density = context.resources.displayMetrics.density
        val width = (widthDp * density).toInt()
        view.layoutParams = LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT)
        view.findViewById<TextView>(R.id.imageText).text = title
        // Everything the adapter leaves off a card with no data, so the picture is the card and not
        // a row of empty pills.
        listOf(
            R.id.badge_row, R.id.text_quality, R.id.episode_text,
            R.id.text_is_dub, R.id.text_is_sub, R.id.text_rating, R.id.text_flag,
            R.id.watch_progress_container,
        ).forEach { id -> view.findViewById<View>(id)?.isVisible = false }
        val image = view.findViewById<ImageView>(R.id.imageView)
        // The adapter gives the poster its own height from the card's width; without it the card
        // takes the picture's own size and two cards in a row come out different shapes.
        image.layoutParams = image.layoutParams.apply {
            this.width = width
            this.height = (width / 0.68f).toInt()
        }
        if (drawableRes != null) {
            image.setImageResource(drawableRes)
        } else if (poster != null) {
            image.setImageBitmap(poster)
        }
        return view
    }

    /** 18. The folder's card, next to a series card at the same size, as the watch list draws them. */
    @Test
    fun rendersSocialFolderCard() = RenderHarness.attempt("18_social_folder_card") {
        val row = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF121212.toInt())
            setPadding(24, 24, 24, 24)
        }
        row.addView(
            card(
                themed,
                themed.getString(R.string.social_folder_card),
                null,
                R.drawable.social_folder_poster
            )
        )
        val series = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 0, 0, 0)
        }
        series.addView(card(themed, "Black Clover", frame(true, "series")))
        row.addView(series)
        RenderHarness.render(row, "18_social_folder_card", full = false)
        assertTrue("both cards are drawn", row.childCount == 2)
    }

    /** Mean brightness of a picture, the measure the thumbnail code uses to skip a black frame. */
    private fun brightness(bitmap: Bitmap): Double {
        val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        var sum = 0.0
        for (x in 0 until 16) {
            for (y in 0 until 16) {
                val color = small.getPixel(x, y)
                sum += 0.2126 * ((color shr 16) and 0xFF) +
                    0.7152 * ((color shr 8) and 0xFF) +
                    0.0722 * (color and 0xFF)
            }
        }
        if (small !== bitmap) small.recycle()
        return sum / 256.0
    }

    /** 19. One poster carrying both numbers, in Arabic and at a larger font scale. */
    @Test
    fun rendersPosterBadges() = RenderHarness.attempt("19_poster_badges") {
        val configuration = Configuration(app.resources.configuration)
        // 1.3 is the scale his screenshots read at; the badge is what has to survive it.
        configuration.fontScale = 1.3f
        val scaled = ContextThemeWrapper(
            app.createConfigurationContext(configuration),
            R.style.AppTheme
        )
        val view = card(scaled, "Black Clover - الموسم الثاني", frame(true, "poster"), widthDp = 132)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val row = view.findViewById<View>(R.id.badge_row)
        row.isVisible = true
        val episodes = view.findViewById<TextView>(R.id.badge_unwatched)
        val downloaded = view.findViewById<TextView>(R.id.badge_downloaded)
        episodes.isVisible = true
        episodes.text = "\u25B6 24"
        downloaded.isVisible = true
        downloaded.text = "\u2193 12"
        val holder = LinearLayout(scaled).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(0xFF121212.toInt())
            setPadding(32, 32, 32, 32)
        }
        holder.addView(view)
        RenderHarness.render(holder, "19_poster_badges", full = false)
        assertTrue("both numbers are on the card", episodes.isVisible && downloaded.isVisible)
    }

    /**
     * 20. The folder's own page: the real fragment layout, its poster and name at the top, the
     * link box, and the videos as a row of picture cards where the grid sits.
     */
    @Test
    fun rendersSocialPage() = RenderHarness.attempt("20_social_page") {
        val folder = SocialDownloader.folder(app)
        folder.mkdirs()
        folder.listFiles()?.forEach { runCatching { it.delete() } }
        val names = listOf("funny_cat_compilation.mp4", "tiktok_recipe_ep12.mp4", "dark_clip.mp4")
        names.forEachIndexed { index, name ->
            val file = File(folder, name)
            FileOutputStream(file).use { it.write(ByteArray(4096)) }
            file.setLastModified(System.currentTimeMillis() - index * 60_000L)
            files.add(file)
        }
        val dark = File(folder, "dark_clip.mp4")
        var asked = 0
        SocialThumbnails.frameSource = { file, _ ->
            if (file.name == dark.name) {
                asked++
                // The first frame asked for is black, as a video that opens on a fade is; the code
                // has to move on to the next one instead of showing it.
                if (asked == 1) frame(false) else frame(true, "dark clip")
            } else {
                frame(true, file.name.removeSuffix(".mp4"))
            }
        }
        // The pictures are made by the app's own code, at the positions it asks for.
        val posters = names.map { SocialThumbnails.posterUri(app, File(folder, it)) }
        assertTrue("every video got a picture", posters.all { it != null })
        // The dark video opened on a black frame; what it ended up with is the frame the code moved
        // on to, not the black one. This is the fallback he asked for, checked on the picture that
        // is in the grid rather than on the arithmetic.
        val darkPoster = posters[names.indexOf("dark_clip.mp4")]?.path?.let {
            android.graphics.BitmapFactory.decodeFile(it)
        }
        assertTrue("the dark video's card is not a black picture", brightness(darkPoster!!) > 30)

        val root = LayoutInflater.from(themed)
            .inflate(R.layout.fragment_social_download, null, false)
        // The toolbar is the fragment's own chrome and its title is set by the fragment; the page
        // below it is what this picture is for, so the bar is left out rather than drawn empty.
        val toolbar = root.findViewById<MaterialToolbar>(R.id.settings_toolbar)
        (toolbar.parent as? ViewGroup)?.let { appbar ->
            (appbar.parent as? ViewGroup)?.removeView(appbar)
        }
        root.findViewById<TextView>(R.id.social_title).text =
            themed.getString(R.string.social_folder_card)
        root.findViewById<TextView>(R.id.social_count).text =
            themed.resources.getQuantityString(
                R.plurals.social_folder_count,
                names.size,
                names.size
            )
        root.findViewById<ImageView>(R.id.social_poster)
            .setImageResource(R.drawable.social_folder_poster)
        root.findViewById<EditText>(R.id.social_link).setText("https://www.facebook.com/share/v/1CXb5qgevz/")
        root.findViewById<TextView>(R.id.social_status).isVisible = false

        // The page's grid needs an adapter and a live image loader to fill itself, so the same
        // cards the adapter would draw are placed where the grid sits.
        val grid = root.findViewById<View>(R.id.social_grid)
        val parent = grid.parent as ViewGroup
        val slot = parent.indexOfChild(grid)
        parent.removeView(grid)
        val row = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 24, 16, 24)
        }
        names.forEachIndexed { index, name ->
            row.addView(
                card(
                    themed,
                    name.removeSuffix(".mp4"),
                    android.graphics.BitmapFactory.decodeFile(posters[index]!!.path)
                )
            )
        }
        parent.addView(row, slot)
        RenderHarness.render(root, "20_social_page", full = true)
        assertTrue("the page has its cards", row.childCount == names.size)
    }
}
