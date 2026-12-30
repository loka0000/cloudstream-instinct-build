package com.lagradost.cloudstream3.ui.quicksearch

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.QuickSearchBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.loadHomepageList
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.search.ExpandableSearchList
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.search.SearchViewModel
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.isRecyclerScrollable
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import java.util.concurrent.locks.ReentrantLock

class QuickSearchFragment : BaseFragment<QuickSearchBinding>(
    BaseFragment.BindingCreator.Inflate(QuickSearchBinding::inflate)
) {
    companion object {
        const val AUTOSEARCH_KEY = "autosearch"
        const val PROVIDER_KEY = "providers"

        fun pushSearch(
            autoSearch: String? = null,
            providers: Array<String>? = null
        ) {
            pushSearch(activity, autoSearch, providers)
        }

        fun pushSearch(
            activity: Activity?,
            autoSearch: String? = null,
            providers: Array<String>? = null
        ) {
            activity.navigate(R.id.global_to_navigation_quick_search, Bundle().apply {
                providers?.let {
                    putStringArray(PROVIDER_KEY, it)
                }
                autoSearch?.let {
                    putString(
                        AUTOSEARCH_KEY,
                        it.trim()
                            .removeSuffix("(DUB)")
                            .removeSuffix("(SUB)")
                            .removeSuffix("(Dub)")
                            .removeSuffix("(Sub)").trim()
                    )
                }
            })
        }

        var clickCallback: ((SearchClickCallback) -> Unit)? = null
    }

    private var providers: Set<String>? = null
    private lateinit var searchViewModel: SearchViewModel

    private var bottomSheetDialog: BottomSheetDialog? = null

    /**
     * The query the box last sent on purpose (a submit, the retry, or the re-ask on entry), as
     * opposed to the live search single-provider mode runs on every keystroke. The too-short line
     * belongs only to that: typing one letter used to tell him a search needs two letters, as if he
     * had submitted something wrong, and the line vanished on the second letter.
     */
    private var submittedQuery: String? = null

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)

        // Fix grid
        HomeFragment.currentSpan = view.context.getSpanCount()
        binding?.quickSearchAutofitResults?.spanCount = HomeFragment.currentSpan
        HomeFragment.configEvent.invoke()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        activity?.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
        searchViewModel = ViewModelProvider(this)[SearchViewModel::class.java]
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onDestroy() {
        super.onDestroy()
        clickCallback = null
    }

    fun search(context: Context?, query: String, isQuickSearch: Boolean): Boolean {
        (providers ?: context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
            ?.map { it.name }?.toSet())?.let { active ->
            // A live search is every keystroke; anything else is him asking for that query.
            if (!isQuickSearch) submittedQuery = query
            searchViewModel.searchAndCancel(
                query = query,
                ignoreSettings = false,
                providersActive = active,
                isQuickSearch = isQuickSearch
            )
            return true
        }
        return false
    }

    /**
     * The one place that decides what quick search says when it has nothing to show: null hides
     * it, a string is a state with the retry button under it. The retry is left out for the state
     * that has nothing to retry: under "a search needs at least two letters" it re-sent the same
     * short query, which is refused again and redraws the same line.
     */
    private fun showQuickSearchState(text: String?, retry: Boolean = true) {
        val binding = binding ?: return
        binding.quickSearchEmptyState.isVisible = text != null
        binding.quickSearchEmptyText.text = text.orEmpty()
        binding.quickSearchEmptyRetry.isVisible = text != null && retry
    }

    /**
     * The box keeps its text across a rotation and the grid does not: the answer is drawn only for
     * the text in the box, and a restored text never reaches the text listener. Asking the box for
     * its own text again runs that one path, so quick search comes back with what it had.
     */
    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val box = binding?.quickSearch ?: return
        val text = box.query?.toString().orEmpty()
        if (text.isNotBlank()) box.setQuery(text, false)
    }

    override fun onBindingCreated(binding: QuickSearchBinding) {
        arguments?.getStringArray(PROVIDER_KEY)?.let {
            providers = it.toSet()
        }
        // A page that failed belongs to the query it failed for, and the view model outlives this
        // view: without this a rebuilt screen drew the last failure's line over whatever was there.
        searchViewModel.clearPageFailed()

        val isSingleProvider = providers?.size == 1
        val isSingleProviderQuickSearch = if (isSingleProvider) {
            getApiFromNameNull(providers?.first())?.hasQuickSearch ?: false
        } else false

        val firstProvider = providers?.firstOrNull()
        if (isSingleProvider && firstProvider != null) {
            binding.quickSearchAutofitResults.apply {
                setRecycledViewPool(SearchAdapter.sharedPool)
                adapter = SearchAdapter(
                    this,
                ) { callback ->
                    SearchHelper.handleSearchClickCallback(callback)
                }
            }

            binding.quickSearchAutofitResults.addOnScrollListener(object :
                RecyclerView.OnScrollListener() {
                var expandCount = 0

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    super.onScrollStateChanged(recyclerView, newState)

                    val adapter = recyclerView.adapter
                    if (adapter !is SearchAdapter) return

                    val count = adapter.itemCount
                    val currentHasNext = adapter.hasNext

                    if (!recyclerView.isRecyclerScrollable() && currentHasNext && expandCount != count) {
                        expandCount = count
                        // A page takes a moment and used to load with nothing on screen at all: the
                        // search box's own bar is where he is already looking.
                        binding.quickSearchLoadingBar.alpha = 1f
                        ioSafe {
                            searchViewModel.expandAndReturn(firstProvider)
                            main { binding.quickSearchLoadingBar.alpha = 0f }
                        }
                    }
                }
            })

            try {
                binding.quickSearch.queryHint =
                    getString(R.string.search_hint_site).format(firstProvider)
            } catch (e: Exception) {
                logError(e)
            }
        } else {
            binding.quickSearchMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            binding.quickSearchMasterRecycler.adapter =
                ParentItemAdapter(
                    id = "quickSearchMasterRecycler".hashCode(),
                    { callback ->
                        SearchHelper.handleSearchClickCallback(callback)
                        //when (callback.action) {
                        //SEARCH_ACTION_LOAD -> {
                        //    clickCallback?.invoke(callback)
                        //}
                        //    else -> SearchHelper.handleSearchClickCallback(activity, callback)
                        //}
                    },
                    { item ->
                        bottomSheetDialog = activity?.loadHomepageList(item, dismissCallback = {
                            bottomSheetDialog = null
                        }, expandCallback = { searchViewModel.expandAndReturn(it) },
                            pageFailed = searchViewModel.pageFailed)
                    },
                    expandCallback = { name ->
                        ioSafe {
                            searchViewModel.expandAndReturn(name)
                        }
                    })
            binding.quickSearchMasterRecycler.layoutManager = GridLayoutManager(context, 1)
        }
        binding.quickSearchAutofitResults.isVisible = isSingleProvider
        binding.quickSearchMasterRecycler.isGone = isSingleProvider

        val searchExitIcon =
            binding.quickSearch.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)

        val listLock = ReentrantLock()

        /** What quick search says and draws for one answer, for the box text it belongs to. */
        fun drawResponse(response: Resource<ExpandableSearchList>, boxText: String) {
            val adapter = binding.quickSearchAutofitResults.adapter as? SearchAdapter
            when (response) {
                is Resource.Success -> {
                    val list = context?.filterSearchResultByFilmQuality(response.value.list)
                        ?: response.value.list
                    val ranQuery = response.value.query
                    // The terminal state a text change posts when it drops a search: nothing to
                    // draw, only the box put back at rest, so it cannot hide a state drawn for the
                    // text that is in the box.
                    if (ranQuery.isBlank() && list.isEmpty()) {
                        searchExitIcon?.alpha = 1f
                        binding.quickSearchLoadingBar.alpha = 0f
                        return
                    }
                    val forBox = ranQuery.isNotBlank() && ranQuery == boxText
                    if (forBox) {
                        adapter?.apply {
                            submitList(list)
                            hasNext = response.value.hasNext
                        }
                    } else if (boxText.isBlank()) {
                        // An emptied box shows nothing, not the posters of the word he deleted - in
                        // either mode, so the multi-provider rows go with the grid.
                        adapter?.apply {
                            submitList(emptyList())
                            hasNext = false
                        }
                        (binding.quickSearchMasterRecycler.adapter as? ParentItemAdapter)
                            ?.submitList(emptyList())
                    }
                    val failed = response.value.failedProviders
                    // A response only exists when at least one site answered: with none of them
                    // answering, the view model posts a Failure instead. So an empty list with sites
                    // missing here means the search ran and found nothing, not that it failed, and it
                    // says so with the blocked sites named underneath it.
                    // A query of one character is never sent: the view model still answers with
                    // that query and an empty list, so its answer must not be drawn as a result
                    // while he is typing - live quick search runs on every keystroke, and the first
                    // letter used to pop "nothing found for n" with a Try again that re-sent a query
                    // the view model refuses again. The too-short line belongs to a query he
                    // actually asked for, and the retry with it.
                    val refusedForLength = forBox && ranQuery.length <= 1
                    val tooShort = refusedForLength && submittedQuery == ranQuery
                    showQuickSearchState(
                        when {
                            !forBox -> null
                            list.isNotEmpty() -> null
                            tooShort -> getString(R.string.search_too_short)
                            refusedForLength -> null
                            else -> getString(R.string.search_no_results, ranQuery)
                        },
                        retry = !tooShort
                    )
                    // Whenever sites failed, results or not: quick search is what the home bar and
                    // the library use, and a multi-site search can lose three of five silently.
                    binding.quickSearchFailedSites.isVisible = forBox && failed.isNotEmpty()
                    if (binding.quickSearchFailedSites.isVisible) {
                        binding.quickSearchFailedSites.text =
                            getString(R.string.search_failed_sites, failed.joinToString(", "))
                    }
                    searchExitIcon?.alpha = 1f
                    binding.quickSearchLoadingBar.alpha = 0f
                }

                is Resource.Failure -> {
                    val ranQuery = searchViewModel.lastQuery.orEmpty()
                    val forBox = ranQuery.isNotBlank() && ranQuery == boxText
                    // The previous query's posters used to stay under this line, and it is one
                    // centred line with no background, so stale results read as the answer to the
                    // query that just failed.
                    if (forBox) {
                        adapter?.apply {
                            submitList(emptyList())
                            hasNext = false
                        }
                    }
                    showQuickSearchState(
                        if (forBox) getString(R.string.search_failed) else null
                    )
                    binding.quickSearchFailedSites.isVisible = false
                    searchExitIcon?.alpha = 1f
                    binding.quickSearchLoadingBar.alpha = 0f
                }

                is Resource.Loading -> {
                    showQuickSearchState(null)
                    binding.quickSearchFailedSites.isVisible = false
                    searchExitIcon?.alpha = 0f
                    binding.quickSearchLoadingBar.alpha = 1f
                }
            }
        }

        /** The provider rows for the search that is on screen. */
        fun drawRows(list: Map<String, ExpandableSearchList>) {
            try {
                // https://stackoverflow.com/questions/6866238/concurrent-modification-exception-adding-to-an-arraylist
                listLock.lock()
                (binding.quickSearchMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                    val newItems = list.map { ongoing ->
                        val dataList = ongoing.value.list
                        val dataListFiltered =
                            context?.filterSearchResultByFilmQuality(dataList) ?: dataList

                        val homePageList = HomePageList(
                            ongoing.key,
                            dataListFiltered
                        )

                        val expandableList = HomeViewModel.ExpandableHomepageList(
                            homePageList,
                            ongoing.value.currentPage,
                            ongoing.value.hasNext
                        )

                        expandableList
                    }

                    submitList(newItems)
                    //notifyDataSetChanged()
                }
            } catch (e: Exception) {
                logError(e)
            } finally {
                listLock.unlock()
            }
        }

        observe(searchViewModel.currentSearch) { list ->
            // Rows belong to the query that produced them. Typing does not start a search here, so
            // a slow site could answer for the word he has typed past and draw its posters under the
            // new text, where they stayed because the answer carried the old query. The search
            // screen's copy of this observer has the same check.
            val ran = searchViewModel.lastQuery.orEmpty()
            if (ran.isBlank() || ran != binding.quickSearch.query?.toString().orEmpty()) {
                return@observe
            }
            drawRows(list)
        }

        binding.quickSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                if (search(context, query, false))
                    hideKeyboard(binding.quickSearch)
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                // A page that failed belongs to the query it failed for, so it goes with the text.
                searchViewModel.clearPageFailed()
                // Whatever is in flight belongs to the word he has typed past, so it is dropped
                // where it lands instead of being posted as the answer to the new text.
                searchViewModel.abandonSearch()
                // Nothing is running for the new text, so the box stops showing that it is: the
                // spinner went out with the cancelled search and the X that clears the box came
                // back, instead of a spinner turning for a search that no longer exists.
                binding.quickSearchLoadingBar.alpha = 0f
                searchExitIcon?.alpha = 1f
                // Whatever answer the app holds for this text is drawn, whatever search is running:
                // the grid and the per-site rows both come out of that one answer, so nothing of
                // another query is ever drawn under this text. Typing a letter and deleting it again
                // used to leave the page blank, and in multi-provider mode typing never starts a
                // search at all, so nothing would ever bring it back.
                val answer = if (newText.isBlank()) null else searchViewModel.answerFor(newText)
                if (answer != null) {
                    // Restoring the answer as the live one too, so the rows under the box are the
                    // ones a page request and a failure belong to.
                    searchViewModel.restoreAnswer(newText)
                    drawResponse(Resource.Success(answer.response), newText)
                    drawRows(answer.rows)
                } else {
                    // A state belongs to the query that produced it.
                    showQuickSearchState(null)
                    // So does the failed-site line: it names the sites that failed for the word he
                    // has just changed, so it went with it instead of sitting under a query never run.
                    binding.quickSearchFailedSites.isVisible = false
                    // Neither grid keeps the previous query's posters. The blank branch below only
                    // ever cleared the single-provider grid, which does not exist in the
                    // multi-provider mode the result page and the library open, so emptying the box
                    // there left the posters and the provider rows on a blank screen.
                    (binding.quickSearchAutofitResults.adapter as? SearchAdapter)?.apply {
                        clearState()
                        submitList(emptyList())
                        hasNext = false
                    }
                    (binding.quickSearchMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                        clearState()
                        submitList(emptyList())
                    }
                }
                if (isSingleProviderQuickSearch)
                    search(context, newText, true)
                return true
            }
        })
        binding.quickSearchLoadingBar.alpha = 0f
        binding.quickSearchEmptyRetry.setOnClickListener {
            val query = binding.quickSearch.query?.toString()
            if (!query.isNullOrBlank()) search(context, query, false)
        }
        observe(searchViewModel.searchResponse) {
            // Everything here is keyed to the query the answer belongs to, not to whatever is in
            // the box: a query of one character is never sent, and an answer can land after he has
            // typed on. This response is activity-scoped and is re-delivered when the screen is
            // rebuilt, so the box is read first.
            drawResponse(it, binding.quickSearch.query?.toString().orEmpty())
        }

        observe(searchViewModel.pageFailed) { failed ->
            // A page that failed used to end the grid in silence, as if the site had nothing more.
            // It has its own strip under the grid, and tapping it asks for that page again.
            binding.quickSearchPageFailed.isVisible =
                failed != null && (providers == null || failed == providers?.firstOrNull())
        }
        binding.quickSearchPageFailed.setOnClickListener {
            searchViewModel.retryFailedPage()
        }

        if (isLayout(PHONE or EMULATOR)) {
            binding.quickSearchBack.apply {
                isVisible = true
                setOnClickListener {
                    activity?.popCurrentPage()
                }
            }
        }

        if (isLayout(TV)) {
            binding.quickSearch.requestFocus()
        }

        arguments?.getString(AUTOSEARCH_KEY)?.let {
            binding.quickSearch.setQuery(it, true)
            arguments?.remove(AUTOSEARCH_KEY)
        }
    }
}