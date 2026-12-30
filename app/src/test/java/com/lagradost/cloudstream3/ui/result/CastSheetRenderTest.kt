package com.lagradost.cloudstream3.ui.result

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.DialogCastEpisodesBinding
import com.lagradost.cloudstream3.ui.RenderHarness
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The cast sheet, drawn from the same layout and the same row code the phone runs.
 *
 * The sample season is one a site numbers absolutely: its own numbers run 13 to 24 while the
 * series' numbering is S2:E1 to S2:E12, which is what the rows have to show. Three are watched and
 * the fourth is the one he is on.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class CastSheetRenderTest {
    // Built inside the test, not while the class is being constructed: a renderer that throws
    // before the body runs used to fail the build through the gate the pictures are not part of.
    private val context by lazy {
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
    }

    private companion object {
        const val ON_NOW = 104
        const val BASE = 13
        val NAMES = listOf(
            "The Exam", "The Rival", "The Promise", "The Rescue", "The Village", "The Return",
            "The Trial", "The Storm", "The Letter", "The Gate", "The Farewell", "The Dawn"
        )
    }

    /** Every episode, the one he is on in colour. */
    @Test
    fun rendersCastSheet() = RenderHarness.attempt("04_cast_sheet") {
        val sheet = sheet()
        CastEpisodeSheetViews.rows(
            context,
            sheet.binding.castEpisodeList,
            sheet.binding.castEpisodeScroll,
            sheet.binding.castEpisodeEmpty,
            episodes(),
            BASE,
            false,
            ON_NOW
        ) {}
        RenderHarness.render(sheet.root, "04_cast_sheet", full = false)
    }

    /** The same sheet with the watched hidden, which is the switch doing its work. */
    @Test
    fun rendersCastSheetHideWatched() = RenderHarness.attempt("05_cast_sheet_hidden") {
        val sheet = sheet()
        sheet.binding.castEpisodeHideWatched.isChecked = true
        CastEpisodeSheetViews.rows(
            context,
            sheet.binding.castEpisodeList,
            sheet.binding.castEpisodeScroll,
            sheet.binding.castEpisodeEmpty,
            episodes(),
            BASE,
            true,
            ON_NOW
        ) {}
        RenderHarness.render(sheet.root, "05_cast_sheet_hidden", full = false)
    }

    /** The sheet's own layout, with the title the dialog puts above it. */
    private class Sheet(val root: View, val binding: DialogCastEpisodesBinding)

    private fun sheet(): Sheet {
        val binding = DialogCastEpisodesBinding.inflate(LayoutInflater.from(context))
        // On the phone the list scrolls inside 320dp; the picture has to show the whole season at
        // once, so here it takes the height its rows need.
        binding.castEpisodeScroll.layoutParams = binding.castEpisodeScroll.layoutParams.apply {
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // The phone runs this sheet in an Arabic, right-to-left layout; the picture has to
            // show that, not a left-to-right arrangement he will never see.
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(0xFF1E1E1E.toInt())
        }
        wrapper.addView(TextView(context).apply {
            text = context.getString(R.string.cast_pick_episode)
            textSize = 20f
            setTextColor(context.colorFromAttribute(R.attr.textColor))
            setPadding(40, 32, 40, 16)
        })
        wrapper.addView(binding.root)
        return Sheet(wrapper, binding)
    }

    /** A season the site numbers 13..24, the series numbers 1..12, plus one zero-numbered special. */
    private fun episodes(): List<ResultEpisode> =
        (NAMES + listOf("Recap")).mapIndexed { index, name ->
            val position = index + 1
            ResultEpisode(
                headerName = "Black Clover",
                name = name,
                poster = null,
                episode = if (position > NAMES.size) 0 else 12 + position,
                seasonIndex = 1,
                season = 2,
                data = "",
                apiName = "sample",
                id = 100 + position,
                index = position,
                position = 0L,
                duration = 0L,
                score = null,
                description = null,
                isFiller = null,
                tvType = TvType.Anime,
                parentId = 1,
                videoWatchState = if (position <= 3) {
                    VideoWatchState.Watched
                } else {
                    VideoWatchState.None
                },
            )
        }
}
