package com.lagradost.cloudstream3.ui.social

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.view.ContextThemeWrapper
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentSocialDownloadBinding
import com.lagradost.cloudstream3.databinding.SocialDownloadRowBinding
import com.lagradost.cloudstream3.ui.RenderHarness
import com.lagradost.cloudstream3.utils.DataStoreHelper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The social folder as he sees it: a list of rows, newest first, with one video he has started.
 *
 * The requirement is a look - "like a normal series page, not a grid of posters" - and a look cannot
 * be read out of code, so this draws the real fragment layout and the real row binding, through the
 * adapter's own `bind`, and leaves the picture in app/build/reports/renders.
 *
 * Two things it is here to show: the progress bar sitting on the picture of a started video, and
 * where a long Arabic file name lands beside it - the two places this page can go wrong.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class SocialFolderRenderTest {

    private val context by lazy {
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
    }

    private val longName =
        "محاضرة الفيزياء - الوحدة الثالثة - الجزء الثاني - مراجعة نهائية قبل الامتحان.mp4"

    private fun row(
        name: String,
        watchPos: DataStoreHelper.PosDur?,
        sizeBytes: Long,
        modifiedAt: Long,
    ) = SocialFolderRow(
        file = File("/tmp/$name"),
        name = SocialDownloadFragment.displayName(name),
        poster = null,
        watchPos = watchPos,
        sizeBytes = sizeBytes,
        modifiedAt = modifiedAt,
    )

    @Test
    fun rendersSocialFolder() = RenderHarness.attempt("04_social_folder") {
        val binding = FragmentSocialDownloadBinding.inflate(LayoutInflater.from(context))
        val rows = listOf(
            // 8 of 19 minutes watched: the bar has to be visibly a third along.
            row(
                longName,
                DataStoreHelper.PosDur(8 * 60_000L, 19 * 60_000L),
                42_600_000L,
                1_766_900_000_000L,
            ),
            row("مذاكرة سريعة.mp4", null, 8_400_000L, 1_766_000_000_000L),
        )
        // The count alone, exactly as the fragment sets it: a file name in the header wrapped to
        // three lines and pushed the list down the page.
        binding.socialCount.text = context.resources.getQuantityString(
            R.plurals.social_folder_count,
            rows.size,
            rows.size,
        )
        binding.socialEmpty.visibility = View.GONE
        val adapter = SocialFolderAdapter({}, {})
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { row ->
            val rowBinding = SocialDownloadRowBinding.inflate(
                LayoutInflater.from(context), list, false
            )
            adapter.bind(rowBinding, row)
            list.addView(rowBinding.root)
        }
        // The rows go where the list sits, in the same column, so the picture is the page as it is
        // built rather than a row drawn on its own.
        val parent = binding.socialGrid.parent as android.view.ViewGroup
        parent.addView(list, parent.indexOfChild(binding.socialGrid))
        binding.socialGrid.visibility = View.GONE
        // The harness has no image loader, so each picture is given a flat colour before the frame
        // is drawn: without it the row's picture is empty and the bar sitting on it cannot be judged.
        RenderHarness.render(
            root = binding.root,
            name = "04_social_folder",
            full = true,
            beforeDraw = { paintThumbs(list, 0xFF3A3A3A.toInt()) },
            // The folder's own header - poster, count, link box, fetch button - is about 940px at this
            // width, so the list needs its own room for the picture, the bar, the name and the line
            // under it to be in the picture at all.
            height = 1700,
        )
    }

    /**
     * Gives every picture a flat colour in place of the frame the row would show.
     *
     * The image itself, not the background behind it: the placeholder covers the picture, and the
     * progress bar sits on the picture, so leaving it in place hides the one thing this exists for.
     */
    private fun paintThumbs(list: LinearLayout, colour: Int) {
        for (index in 0 until list.childCount) {
            list.getChildAt(index)
                .findViewById<ImageView>(R.id.social_row_thumb)
                ?.setImageDrawable(android.graphics.drawable.ColorDrawable(colour))
        }
    }
}
