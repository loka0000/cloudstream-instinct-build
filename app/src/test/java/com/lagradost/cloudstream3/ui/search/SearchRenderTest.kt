package com.lagradost.cloudstream3.ui.search

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.testing.FragmentScenario
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentSearchBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.RenderHarness
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.utils.DataStoreHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The search screen in the five states a search can end in, taken from the screen itself.
 *
 * Every picture here is the real [SearchFragment]: the real layout, the fragment's own text-change
 * and response observers, its own state line, its own failed-site banner and its own retry. Nothing
 * about the state is reproduced in this file - the tests only put an answer into the view model's
 * LiveData, which is what a search does when it comes back, and then photograph the fragment.
 *
 * Two things are sample data and only sample data: the search results, which a render cannot fetch
 * from a site, and the history entries, which are written through the app's own storage so the
 * screen reads them back the way it reads his.
 *
 * The images land in app/build/reports/renders and the workflow publishes them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class SearchRenderTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    /**
     * These need the host activity the debug manifest declares, so they run in the render step that
     * asks for them. Every other unit-test pass skips them instead of failing on a manifest entry
     * that is not there for a variant nobody takes a picture from.
     */
    @Before
    fun onlyInTheRenderStep() {
        assumeTrue(
            "the search renders are asked for by the render step",
            System.getProperty("instinctSearchRenders") == "true"
        )
    }

    /** A result drawn by the app's own grid: a name, a site, nothing that needs the network. */
    private class SampleResult(
        override val name: String,
        override val url: String,
        override val apiName: String,
    ) : SearchResponse {
        override var type: TvType? = TvType.Anime
        override var posterUrl: String? = null
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: Score? = null
    }

    private val sample = listOf(
        SampleResult("Black Clover", "https://example.invalid/1", "Anime4up"),
        SampleResult("Black Clover: Sword of the Wizard King", "https://example.invalid/2", "Anime4up"),
        SampleResult("Black Clover (TV)", "https://example.invalid/3", "Anime4up"),
        SampleResult("Black Clover - الموسم الثاني", "https://example.invalid/4", "Anime4up"),
    )

    /**
     * The screen as he opens it, through the real fragment and the real theme. The suggestion
     * source is off, because it is asked over the network on every keystroke and this is not a
     * picture of the suggestions.
     */
    private fun launch(): FragmentScenario<SearchFragment> {
        // Two things the app does once at startup and a render does not: it caches the poster size
        // (HomeFragment.kt:709) and the poster's title/quality switches (MainActivity.kt:1948).
        // Without the first, every poster in a row is laid out 0x0 and the row looks like a site
        // header with nothing under it; without the second, the titles are hidden by a cache that
        // was never filled - neither is a state the phone shows.
        HomeChildItemAdapter.updatePosterSize(app)
        SearchResultBuilder.updateCache(app)
        PreferenceManager.getDefaultSharedPreferences(app)
            .edit()
            .putBoolean("search_suggestions_enabled", false)
            .apply()
        return FragmentScenario.launchInContainer(SearchFragment::class.java, null, R.style.AppTheme)
    }

    private fun FragmentScenario<SearchFragment>.view(): FragmentSearchBinding {
        lateinit var binding: FragmentSearchBinding
        onFragment { binding = it.binding!! }
        return binding
    }

    private fun FragmentScenario<SearchFragment>.viewModel(): SearchViewModel {
        lateinit var viewModel: SearchViewModel
        onFragment {
            viewModel = ViewModelProvider(it.requireActivity())[SearchViewModel::class.java]
        }
        return viewModel
    }

    /** What typing does to the box: the fragment's own onQueryTextChange runs from this. */
    private fun FragmentScenario<SearchFragment>.type(text: String) {
        onFragment { it.binding?.mainSearch?.setQuery(text, false) }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Suppress("UNCHECKED_CAST")
    private fun answer(
        viewModel: SearchViewModel,
        query: String,
        items: List<SearchResponse> = emptyList(),
        failed: List<String> = emptyList(),
    ) {
        viewModel.lastQuery = query
        (viewModel.searchResponse as MutableLiveData<Resource<ExpandableSearchList>>).postValue(
            Resource.Success(ExpandableSearchList(items, 1, false, failed, query))
        )
        idle()
    }

    /** The per-site rows the advanced screen draws, which arrive on their own LiveData. */
    @Suppress("UNCHECKED_CAST")
    private fun siteRows(viewModel: SearchViewModel, provider: String, items: List<SearchResponse>) {
        (viewModel.currentSearch as MutableLiveData<Map<String, ExpandableSearchList>>).postValue(
            mapOf(provider to ExpandableSearchList(items, 1, false))
        )
        idle()
    }

    /** History entries written through the app's own storage, so the screen reads real ones. */
    private fun seedHistory(queries: List<String>) {
        val folder = "${DataStoreHelper.currentAccount}/$SEARCH_HISTORY_KEY"
        queries.forEachIndexed { index, query ->
            val key = query.hashCode().toString()
            CloudStreamApp.setKey(
                folder,
                key,
                SearchHistoryItem(
                    searchedAt = System.currentTimeMillis() - index * 60_000L,
                    searchText = query,
                    type = emptyList(),
                    key = key,
                )
            )
        }
    }

    /**
     * A row's own list is filled by a diff that lands after the bind, so the picture needs the
     * layout pass that follows it. Without this the partial-failure screen drew its site header and
     * its failed-site line with an empty row under them, which is not a state the phone shows.
     */
    private fun settle(root: View) {
        repeat(3) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, 1080, 2400)
            idle()
        }
    }

    /** History is read off the main thread, so the picture waits for the rows to arrive. */
    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < until) {
            idle()
            if (what()) return
            Thread.sleep(20)
        }
    }

    /** 11. Four sites answered with nothing: the state says nothing was found, and offers a retry. */
    @Test
    fun rendersSearchNoResults() = RenderHarness.attempt("11_search_no_results") {
        val scenario = launch()
        scenario.type("naruto")
        answer(scenario.viewModel(), "naruto")
        val binding = scenario.view()
        RenderHarness.render(binding.root, "11_search_no_results", full = true)
        assertTrue("the state line is on screen", binding.searchEmptyState.isVisible)
        assertTrue("a search that found nothing can be tried again", binding.searchEmptyRetry.isVisible)
        assertEquals(
            app.getString(R.string.search_no_results, "naruto"),
            binding.searchEmptyText.text.toString()
        )
        assertFalse("nothing failed, so nothing is named", binding.searchFailedSites.isVisible)
    }

    /**
     * 12. One site answered and one was blocked: the results are on screen and the line underneath
     * names the site that is missing from them.
     */
    @Test
    fun rendersSearchPartialFailure() = RenderHarness.attempt("12_search_partial_failure") {
        val scenario = launch()
        scenario.type("naruto")
        val viewModel = scenario.viewModel()
        // The answer first: it is what sets the query the rows belong to, and the rows observer
        // refuses a page whose query is not the one in the box.
        answer(viewModel, "naruto", items = sample, failed = listOf("Witanime"))
        siteRows(viewModel, "Anime4up", sample)
        val binding = scenario.view()
        settle(binding.root)
        RenderHarness.render(binding.root, "12_search_partial_failure", full = true)
        val row = binding.searchMasterRecycler.getChildAt(0)
        val child = row?.findViewById<RecyclerView>(R.id.home_child_recyclerview)
        assertEquals(
            "the site's results are drawn under its header",
            sample.size,
            child?.adapter?.itemCount ?: 0
        )
        val firstPoster = child?.getChildAt(0)
        assertTrue(
            "the first poster has a size to be drawn at",
            (firstPoster?.height ?: 0) > 0
        )
        assertEquals(
            "the poster carries the title the site returned",
            sample.first().name,
            firstPoster?.findViewById<TextView>(R.id.imageText)?.text?.toString()
        )
        assertTrue("the blocked site is named", binding.searchFailedSites.isVisible)
        assertEquals(
            app.getString(R.string.search_failed_sites, "Witanime"),
            binding.searchFailedSites.text.toString()
        )
        assertFalse("a partial result is not a zero", binding.searchEmptyState.isVisible)
        assertTrue("the rows of the site that answered are up", binding.searchMasterRecycler.isVisible)
    }

    /** 13. No site answered at all: that is a failed search, and it says so. */
    @Test
    fun rendersSearchTotalFailure() = RenderHarness.attempt("13_search_total_failure") {
        val scenario = launch()
        scenario.type("naruto")
        val viewModel = scenario.viewModel()
        viewModel.lastQuery = "naruto"
        @Suppress("UNCHECKED_CAST")
        (viewModel.searchResponse as MutableLiveData<Resource<ExpandableSearchList>>).postValue(
            Resource.Failure(false, "")
        )
        idle()
        val binding = scenario.view()
        RenderHarness.render(binding.root, "13_search_total_failure", full = true)
        assertEquals(
            app.getString(R.string.search_failed),
            binding.searchEmptyText.text.toString()
        )
        assertTrue("a failed search can be tried again", binding.searchEmptyRetry.isVisible)
    }

    /**
     * 14. One letter. The query is never sent, so there is nothing to retry: the line says what a
     * search needs and the button under it is gone.
     */
    @Test
    fun rendersSearchTooShort() = RenderHarness.attempt("14_search_too_short") {
        val scenario = launch()
        scenario.type("n")
        // The line belongs to a query he asked for, so the test asks for it: without this the
        // screen is only being typed into, and a typed letter is not a refused search.
        scenario.onFragment { it.search("n") }
        idle()
        answer(scenario.viewModel(), "n")
        val binding = scenario.view()
        RenderHarness.render(binding.root, "14_search_too_short", full = true)
        assertEquals(
            app.getString(R.string.search_too_short),
            binding.searchEmptyText.text.toString()
        )
        assertFalse(
            "a query that cannot be sent has nothing to try again",
            binding.searchEmptyRetry.isVisible
        )
    }

    /**
     * 16. Most sites answered with nothing and one answered with results: only the site with results
     * has a row, so there is no column of empty site headers and no state line over them. The empty
     * answers are dropped by the view model, which a render cannot run, so what this picture shows is
     * the state that produces.
     */
    @Test
    fun rendersSearchOneSiteAnswered() = RenderHarness.attempt("16_search_one_site_answered") {
        val scenario = launch()
        scenario.type("naruto")
        val viewModel = scenario.viewModel()
        answer(viewModel, "naruto", items = sample)
        siteRows(viewModel, "Anime4up", sample)
        val binding = scenario.view()
        settle(binding.root)
        RenderHarness.render(binding.root, "16_search_one_site_answered", full = true)
        assertFalse("a search that found something has no state line", binding.searchEmptyState.isVisible)
        assertEquals(
            "one site answered, so there is one row",
            1,
            binding.searchMasterRecycler.adapter?.itemCount ?: 0
        )
    }

    /** 17. Every site answered with nothing: the state line, and no row at all. */
    @Test
    fun rendersSearchNothingAnywhere() = RenderHarness.attempt("17_search_nothing_anywhere") {
        val scenario = launch()
        scenario.type("naruto")
        answer(scenario.viewModel(), "naruto")
        val binding = scenario.view()
        settle(binding.root)
        RenderHarness.render(binding.root, "17_search_nothing_anywhere", full = true)
        assertTrue("nothing found is stated", binding.searchEmptyState.isVisible)
        assertEquals(
            app.getString(R.string.search_no_results, "naruto"),
            binding.searchEmptyText.text.toString()
        )
        assertEquals(
            "no site has a row when none of them found anything",
            0,
            binding.searchMasterRecycler.adapter?.itemCount ?: 0
        )
    }

    /** 15. The state he lands on when he opens the tab: an empty box and what he searched before. */
    @Test
    fun rendersSearchHistory() = RenderHarness.attempt("15_search_history") {
        seedHistory(listOf("naruto", "one piece", "black clover"))
        val scenario = launch()
        val binding = scenario.view()
        // The adapter carries one footer row - the clear-history button - so three entries are four
        // rows. The first run of this render waited for three and photographed the right screen with
        // the wrong number in the assertion.
        waitFor { (binding.searchHistoryRecycler.adapter?.itemCount ?: 0) == 4 }
        RenderHarness.render(binding.root, "15_search_history", full = true)
        assertTrue("the history is on screen", binding.searchHistoryRecycler.isVisible)
        assertEquals(
            "the three entries he searched plus the footer are the rows",
            4,
            binding.searchHistoryRecycler.adapter?.itemCount ?: 0
        )
        assertFalse("an empty box has no state line", binding.searchEmptyState.isVisible)
    }
}
