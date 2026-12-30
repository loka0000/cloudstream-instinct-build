package com.lagradost.cloudstream3.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentHomeHeadBinding
import com.lagradost.cloudstream3.databinding.FragmentHomeHeadTvBinding
import com.lagradost.cloudstream3.databinding.FragmentHomeTvBinding
import com.lagradost.cloudstream3.ui.RenderHarness
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The home header drawn from the real layout, through the same [HomeHeroBlock] function the app
 * runs, in the three states the second review asked to see: no provider, still loading, and failed.
 *
 * What a render cannot do is fetch a provider's home page, so the continue-watching row below the
 * bar is present but empty: what these pictures have to show is where that row sits and what is on
 * screen above it, not what is in it.
 *
 * The bell is on, which is the default of its switch and the state his build is in.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class HomeHeroRenderTest {
    private val context by lazy {
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
    }

    private fun header(): FragmentHomeHeadBinding {
        val binding = FragmentHomeHeadBinding.inflate(LayoutInflater.from(context))
        binding.homeAlerts.visibility = View.VISIBLE
        // He has continue-watching rows, so the row is on screen; its cards come from a provider
        // that a render does not run.
        binding.homeWatchHolder.visibility = View.VISIBLE
        return binding
    }

    /**
     * The state the app leaves the header in when there is no hero: the block collapsed to its
     * bar, the pager gone, the loading banner gone.
     */
    private fun noHero(binding: FragmentHomeHeadBinding) {
        binding.homePreviewViewpager.visibility = View.GONE
        // The loading banner is an <include> with no id on the tag, so it is not a binding
        // field; the app finds it the same way.
        binding.root.findViewById<View>(R.id.home_preview_shimmer)?.visibility = View.GONE
        HomeHeroBlock.show(
            block = binding.homePreviewViewpagerText,
            titleHolder = binding.homePreviewTitleHolder,
            alternativeAccount = binding.alternativeAccountPadding,
            show = false,
            blockHeightPx = context.resources.getDimensionPixelSize(
                R.dimen.home_preview_block_height
            ),
            isPhone = true,
        )
    }

    /** No provider at all: what he sees with the home set to none. */
    @Test
    fun rendersHomeHeaderNoProvider() = RenderHarness.attempt("06_home_header_no_provider") {
        val binding = header()
        noHero(binding)
        RenderHarness.render(binding.root, "06_home_header_no_provider", full = false)
    }

    /** The home page is still loading. */
    @Test
    fun rendersHomeHeaderLoading() = RenderHarness.attempt("07_home_header_loading") {
        val binding = header()
        noHero(binding)
        RenderHarness.render(binding.root, "07_home_header_loading", full = false)
    }

    /** The provider's home page failed. */
    @Test
    fun rendersHomeHeaderFailed() = RenderHarness.attempt("08_home_header_failed") {
        val binding = header()
        noHero(binding)
        RenderHarness.render(binding.root, "08_home_header_failed", full = false)
    }

    /** And with a hero to show, so the same header can be compared: the bar sits over it. */
    @Test
    fun rendersHomeHeaderWithHero() = RenderHarness.attempt("09_home_header_hero") {
        val binding = header()
        binding.homePreviewViewpager.visibility = View.VISIBLE
        HomeHeroBlock.show(
            block = binding.homePreviewViewpagerText,
            titleHolder = binding.homePreviewTitleHolder,
            alternativeAccount = binding.alternativeAccountPadding,
            show = true,
            blockHeightPx = context.resources.getDimensionPixelSize(
                R.dimen.home_preview_block_height
            ),
            isPhone = true,
        )
        RenderHarness.render(binding.root, "09_home_header_hero", full = false)
    }

    /**
     * The television's home while the page loads: the question this one has to answer is whether
     * the header's 400dp hero card, whose background tint is transparent in this state, lets the
     * fragment's loading shimmer show through it or paints over it. A render cannot answer that
     * from the code, so it is drawn from the two layouts the app actually puts together - the
     * fragment, and the header as the list's row 0 - with the visibility the Loading branch
     * leaves them in: the shimmer on, the error block off, the list on screen, the header's pager
     * gone and the block collapsed to its bar.
     */
    @Test
    fun rendersTvHomeLoading() = RenderHarness.attempt("10_tv_home_loading") {
        val fragment = FragmentHomeTvBinding.inflate(LayoutInflater.from(context))
        fragment.homeClock.visibility = View.GONE
        fragment.homeLoading.visibility = View.VISIBLE
        fragment.homeLoadingShimmer.startShimmer()
        fragment.homeLoadingError.visibility = View.GONE
        fragment.homeMasterRecycler.visibility = View.VISIBLE
        // A provider is chosen, so the bar shows its name with reload and search beside it.
        fragment.homeChangeApi.text = "Anime"
        fragment.homePreviewReloadProvider.visibility = View.VISIBLE
        fragment.homePreviewSearchButton.visibility = View.VISIBLE

        // Inflated with the list as its parent, the way the adapter creates it: a row inflated
        // without one loses the layout's own layout_marginTop, and the television header's 60dp
        // is exactly what puts the bell over the hero's corner instead of inside the bar. The
        // first version of this render dropped it and showed a header the app never draws.
        val head = FragmentHomeHeadTvBinding.inflate(
            LayoutInflater.from(context), fragment.homeMasterRecycler, false
        )
        val headMargin = (head.root.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        assertTrue("the header row keeps its own top margin in this render", headMargin > 0)
        head.homeAlerts.visibility = View.VISIBLE
        head.homePreviewViewpager.visibility = View.GONE
        HomeHeroBlock.show(
            block = head.homePreviewViewpagerText,
            titleHolder = null,
            alternativeAccount = null,
            show = false,
            blockHeightPx = context.resources.getDimensionPixelSize(
                R.dimen.home_preview_block_height
            ),
            isPhone = false,
        )
        // What the Loading branch does to it: no listener yet, so no focus either.
        head.homePreviewInfoBtt.isFocusable = false

        fragment.homeMasterRecycler.layoutManager = LinearLayoutManager(context)
        fragment.homeMasterRecycler.adapter = OneRowAdapter(head.root)
        RenderHarness.render(fragment.root, "10_tv_home_loading", full = false)
    }

    /** One header view as the list's only row, which is what the adapter does while loading. */
    private class OneRowAdapter(private val row: View) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(row) {}

        override fun getItemCount() = 1

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }
}
