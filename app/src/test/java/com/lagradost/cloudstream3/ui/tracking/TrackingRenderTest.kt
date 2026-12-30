package com.lagradost.cloudstream3.ui.tracking

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.DialogFollowSiteBinding
import com.lagradost.cloudstream3.databinding.DialogTrackingSeriesBinding
import com.lagradost.cloudstream3.databinding.DialogTrackingSheetBinding
import com.lagradost.cloudstream3.ui.RenderHarness
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

/**
 * The three pictures, taken from the screens themselves rather than drawn by hand: the same layout
 * files, the same chip style, and the same [TrackingSheetViews] the phone runs. Only the data is
 * sample data, because nothing here may touch the network.
 *
 * The images land in app/build/reports/renders and the workflow publishes them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class TrackingRenderTest {
    // Built inside the test, not while the class is being constructed: a renderer that throws
    // before the body runs used to fail the build through the gate the pictures are not part of.
    private val context by lazy {
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
    }

    /** 1. The extensions search, «بحث الإضافات»: the follow button's picker, unchanged in shape. */
    @Test
    fun rendersExtensionsSearch() = RenderHarness.attempt("01_extension_search") {
        val binding = DialogFollowSiteBinding.inflate(LayoutInflater.from(context))
        binding.followSearchInput.setText("Black Clover")
        addChip(binding.followSiteChips, context.getString(R.string.follow_all_sites), true)
        listOf("Anime4up", "Witanime", "Anime3rb", "HiAnime", "AnimeLek", "AnimeSlayer")
            .forEach { addChip(binding.followSiteChips, it, false) }
        binding.followStatus.text = context.getString(R.string.follow_search_results, 4)
        binding.followSave.isEnabled = true
        binding.followResults.layoutManager = LinearLayoutManager(context)
        binding.followResults.adapter = SiteRowAdapter(
            listOf(
                "Anime4up" to "Black Clover",
                "Witanime" to "Black Clover",
                "Anime3rb" to "Black Clover - الموسم الثاني",
                "HiAnime" to "Black Clover (TV)",
            )
        )
        RenderHarness.render(binding.root, "01_extension_search", full = false)
    }

    /** 2. The tracking sheet, «التتبع»: the information sites, asked together from the top box. */
    @Test
    fun rendersTrackingSearch() = RenderHarness.attempt("02_tracking_search") {
        val binding = DialogTrackingSheetBinding.inflate(LayoutInflater.from(context))
        binding.trackingSearchInput.setText("Black Clover")
        TrackingSheetViews.chips(context, binding.trackingSourceChips, null) {}
        val hits = listOf(
            TrackHit(TrackSource.ANILIST, "97940", "Black Clover", "2017 · tv · 170"),
            TrackHit(TrackSource.SHIKIMORI, "34572", "Black Clover", "2017 · tv · 170"),
            TrackHit(TrackSource.TMDB, "73223", "Black Clover", "2017"),
            TrackHit(TrackSource.KITSU, "13209", "Black Clover", "2017 · TV · 170"),
        )
        binding.trackingStatus.text = TrackingSheetViews.status(context, hits.size, 0)
        TrackingSheetViews.results(context, binding.trackingResults, hits) {}
        RenderHarness.render(binding.root, "02_tracking_search", full = true)
    }

    /**
     * 3. The page after he picks: AniList, sample data, one bar per part. The part with the next
     * episode is the red one and sits first; the part that has not started shows its start date.
     */
    @Test
    fun rendersTrackingSeries() = RenderHarness.attempt("03_tracking_series") {
        val binding = DialogTrackingSeriesBinding.inflate(LayoutInflater.from(context))
        val now = System.currentTimeMillis()
        binding.trackingSeriesTitle.text = "Black Clover"
        binding.trackingSeriesSource.text = "AniList · 2017 · tv · 170"
        binding.trackingSeriesNote.text = context.getString(R.string.tracking_linked, "AniList")
        val seasons = listOf(
            TrackSeason(
                key = 97940, number = 1, part = false, total = 170, released = 170,
                firstAirAt = now - TimeUnit.DAYS.toMillis(900), finished = true,
            ),
            TrackSeason(
                key = 101351, number = 2, part = false, total = 12, released = 4, nextEpisode = 5,
                nextAirAt = now + TimeUnit.DAYS.toMillis(3) + TimeUnit.HOURS.toMillis(4),
                firstAirAt = now - TimeUnit.DAYS.toMillis(60),
            ),
            TrackSeason(
                key = 999999, number = 3, part = false, total = 12, released = 0,
                startsAt = now + TimeUnit.DAYS.toMillis(40),
                firstAirAt = now + TimeUnit.DAYS.toMillis(40),
            ),
        )
        TrackingSheetViews.seasons(
            context, binding.trackingSeasons, seasons, mutableSetOf(), now, site = "AniList"
        )
        RenderHarness.render(binding.root, "03_tracking_series", full = true)
    }


    /** The picker's chips are the same pills the sheet uses, so they are built the same way. */
    private fun addChip(group: ChipGroup, label: String, checked: Boolean) {
        group.addView(TrackingSheetViews.pill(context, label, checked) {})
    }

    /** The picker's own row layout, filled the way its adapter fills it. */
    private class SiteRowAdapter(private val rows: List<Pair<String, String>>) :
        RecyclerView.Adapter<SiteRowAdapter.Holder>() {
        class Holder(val row: View) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            LayoutInflater.from(parent.context).inflate(R.layout.follow_result_item, parent, false)
        )

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (site, title) = rows[position]
            holder.row.findViewById<TextView>(R.id.follow_item_title).text = title
            holder.row.findViewById<TextView>(R.id.follow_item_site).text = site
        }
    }
}
