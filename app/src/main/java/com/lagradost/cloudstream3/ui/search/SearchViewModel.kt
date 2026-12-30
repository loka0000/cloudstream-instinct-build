package com.lagradost.cloudstream3.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


data class ExpandableSearchList(
    var list: List<SearchResponse>,
    var currentPage: Int,
    var hasNext: Boolean,
    /**
     * The sites that threw while this search ran. A partial result is not a genuine zero, and the
     * screen says which sites it is missing instead of drawing the rest as if it were everything.
     */
    val failedProviders: List<String> = emptyList(),
    /**
     * The query this response is the answer to. The screen used to key its message to whatever was
     * in the box when the answer landed, so typing on while the slow sites answered printed
     * "nothing found" for a query that had never been searched.
     */
    val query: String = "",
)

const val SEARCH_HISTORY_KEY = "search_history"

class SearchViewModel : ViewModel() {
    private val _searchResponse: MutableLiveData<Resource<ExpandableSearchList>> =
        MutableLiveData()
    val searchResponse: LiveData<Resource<ExpandableSearchList>> get() = _searchResponse

    private val _currentSearch: MutableLiveData<Map<String, ExpandableSearchList>> =
        MutableLiveData()
    val currentSearch: LiveData<Map<String, ExpandableSearchList>> get() = _currentSearch

    private val _currentHistory: MutableLiveData<List<SearchHistoryItem>> = MutableLiveData()
    val currentHistory: LiveData<List<SearchHistoryItem>> get() = _currentHistory

    private val _searchSuggestions: MutableLiveData<List<String>> = MutableLiveData()
    val searchSuggestions: LiveData<List<String>> get() = _searchSuggestions

    /** True when TMDB refused the app, so the list can say so instead of looking simply empty. */
    private val _suggestionsUnavailable: MutableLiveData<Boolean> = MutableLiveData(false)
    val suggestionsUnavailable: LiveData<Boolean> get() = _suggestionsUnavailable

    private var suggestionJob: Job? = null

    private var repos = apis.withLock { apis.map { APIRepository(it) } }

    /**
     * A text change means whatever is in flight belongs to a query that is no longer in the box.
     *
     * Only a new search bumps the index on its own, so an answer for the word he has typed past used
     * to land afterwards and be posted as the current one - in quick search that drew its posters
     * under the new text and left them there. Bumping the index and cancelling the request means the
     * stale answer is dropped where it lands instead.
     */
    fun abandonSearch() {
        currentSearchIndex++
        onGoingSearch?.cancel()
        onGoingSearch = null
        // Nothing is running any more, so the last response must not stay Loading. The response is
        // activity-scoped and re-delivered to a rebuilt view, which then turned the spinner on and
        // hid the clear X for a search that no longer exists. This is the terminal, query-less
        // answer: the screens read it as "nothing to draw", so it cannot land on a state that was
        // drawn for the text in the box.
        _searchResponse.postValue(
            Resource.Success(ExpandableSearchList(emptyList(), 0, false, emptyList(), ""))
        )
    }

    /**
     * Forgets the page that failed. A failed page belongs to the query it failed for, and the value
     * is posted once and never cleared, so a re-created screen used to find the last failure waiting
     * for it and draw the line over the history or over a later query's posters.
     */
    fun clearPageFailed() {
        if (_pageFailed.value != null) _pageFailed.postValue(null)
    }

    /** Asks again for the page that failed, instead of starting the whole search over. */
    fun retryFailedPage() {
        val name = _pageFailed.value ?: return
        _pageFailed.postValue(null)
        // The row was marked as having no next page when it failed, so the retry has to undo that.
        expandableSearches[name]?.hasNext = true
        ioSafe { expandAndReturn(name) }
    }

    fun clearSearch() {
        abandonSearch()
        _pageFailed.postValue(null)
        _searchResponse.postValue(Resource.Success(ExpandableSearchList(emptyList(), 0, false)))
        _currentSearch.postValue(emptyMap())
        expandableSearches.clear()
    }

    var lastQuery: String? = null

    /** Save which providers can searched again and which search result page they are on.
     * Maps provider name to search list.
     * @see [HomeViewModel.expandable] */
    private val expandableSearches: MutableMap<String, ExpandableSearchList> = mutableMapOf()

    private var currentSearchIndex = 0
    private var onGoingSearch: Job? = null

    fun reloadRepos() {
        repos = apis.withLock { apis.map { APIRepository(it) } }
    }

    fun searchAndCancel(
        query: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) {
        currentSearchIndex++
        onGoingSearch?.cancel()
        onGoingSearch = search(query, providersActive, ignoreSettings, isQuickSearch)
    }

    fun updateHistory() = ioSafe {
        val items = getKeys("$currentAccount/$SEARCH_HISTORY_KEY")?.mapNotNull {
            getKey<SearchHistoryItem>(it)
        }?.sortedByDescending { it.searchedAt } ?: emptyList()
        _currentHistory.postValue(items)
    }

    /**
     * Fetches search suggestions with debouncing.
     * Waits 300ms before making the API call to avoid too many requests.
     * 
     * @param query The search query to get suggestions for
     */
    fun fetchSuggestions(query: String, language: String? = null) {
        suggestionJob?.cancel()

        if (query.isBlank() || query.length < 2) {
            _suggestionsUnavailable.postValue(false)
            _searchSuggestions.postValue(emptyList())
            return
        }

        suggestionJob = ioSafe {
            delay(300) // Debounce
            val answer = SearchSuggestionApi.getSuggestions(query, language)
            _suggestionsUnavailable.postValue(answer.unavailable)
            _searchSuggestions.postValue(answer.items)
        }
    }

    /**
     * Clears the current search suggestions.
     */
    fun clearSuggestions() {
        suggestionJob?.cancel()
        _suggestionsUnavailable.postValue(false)
        _searchSuggestions.postValue(emptyList())
    }

    private val lock: MutableSet<String> = mutableSetOf()

    /** The sites that failed for the search that is on screen, kept while he pages it. */
    private var currentFailedProviders: List<String> = emptyList()

    /**
     * One query's answer: the flat list the grid draws and the per-site rows the advanced screen
     * draws, kept together so a screen that goes back to that text draws one coherent answer and
     * never another query's rows under it.
     */
    data class SearchAnswer(
        val response: ExpandableSearchList,
        val rows: Map<String, ExpandableSearchList>,
    )

    /**
     * The answers this session still holds, six of them. A text change used to have nothing to draw
     * unless a search for that exact text ran again, which in the full search screen only happens on
     * submit.
     *
     * Keyed by the query and the scope it was searched in, not by the text alone: the same word
     * searched over a different set of sites is a different answer, and restoring the older one
     * showed results from sites he had since turned off. A scope change whose own search failed on
     * every site stores nothing, so the previous scope's answer used to be the one a return to that
     * text drew.
     */
    private val answers = object : LinkedHashMap<String, SearchAnswer>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SearchAnswer>?) =
            size > 6
    }

    /** The scope the last search ran in: the sites it was sent to, and whether settings were ignored. */
    private var currentScope: String = ""

    private fun keyFor(query: String) = currentScope + "|" + query

    fun answerFor(query: String): SearchAnswer? =
        synchronized(answers) { answers[keyFor(query)] }

    /**
     * Puts a stored answer back as the live one, so the rows under the box belong to the text in it
     * again: paging, the failed-page line and the rows observer all key off the live search, and
     * without this a page asked from a restored answer paged whatever query was last submitted.
     *
     * Whatever was running is abandoned first, because it belongs to a query that is no longer in
     * the box.
     */
    fun restoreAnswer(query: String): Boolean {
        val held = synchronized(answers) { answers[keyFor(query)] } ?: return false
        abandonSearch()
        lastQuery = query
        expandableSearches.clear()
        expandableSearches.putAll(held.rows)
        currentFailedProviders = held.response.failedProviders
        _currentSearch.postValue(expandableSearches)
        return true
    }

    /**
     * The site whose next page just failed. A failed page used to end the list in silence, which
     * reads as the site having nothing more to give.
     */
    private val _pageFailed = MutableLiveData<String?>()
    val pageFailed: LiveData<String?> get() = _pageFailed

    // ExpandableHomepageList because the home adapter is reused in the search fragment
    suspend fun expandAndReturn(name: String): HomeViewModel.ExpandableHomepageList? {
        if (lock.contains(name)) return null
        val query = lastQuery ?: return null
        val repo = repos.find { it.name == name } ?: return null

        lock += name

        // The search this page belongs to, taken before the request goes out. A new search started
        // while this page is in flight bumps the index and re-bundles its own answer; this one used
        // to re-bundle afterwards with whatever query was current by then, so its post carried the
        // new query and the screen took it as that query's answer - the bar dropped and "nothing
        // found" showed until the real answer landed.
        val searchIndex = currentSearchIndex
        val failedForThisSearch = currentFailedProviders
        // Whether the page this call asks for came back failed. A failed page must not hand a list
        // back: the sheet reads a non-null result as "the row advanced" and hides the line that says
        // the page failed, so the row ended in silence with no way to ask again.
        var pageFailedThisPage = false

        expandableSearches[name]?.let { current ->
            debugAssert({ !current.hasNext }) {
                "Expand called when not needed"
            }

            val nextPage = current.currentPage + 1
            val next = repo.search(query, nextPage)
            // A page belongs to the search it was asked for. If a new search started while it was in
            // flight, this answer is not the screen's: it must not be appended to the new query's
            // row for this site, must not report a failure for a query that never paged, and must
            // not re-bundle. Every effect below is behind the same index check as the bundle.
            if (searchIndex != currentSearchIndex) {
                lock -= name
                return null
            }
            if (next is Resource.Success) {
                val nextValue = next.value
                expandableSearches[name]?.apply {
                    this.hasNext = nextValue.hasNext
                    this.currentPage = nextPage

                    debugWarning({ nextValue.items.any { outer -> this.list.any { it.url == outer.url } } }) {
                        "Expanded search contained an item that was previously already in the list.\nQuery = $query, ${nextValue.items} = ${this.list}"
                    }

                    // just to be sure we are not adding the same shit for some reason
                    // Avoids weird behavior in the recyclerview by recreating the list
                    this.list = (this.list + nextValue.items).distinctBy { it.url }
                } ?: debugWarning {
                    "Expanded an item not in search load named $name, current list is ${expandableSearches.keys}"
                }
                // The page came back: whatever failed before is answered.
                _pageFailed.postValue(null)
            } else {
                current.hasNext = false
                pageFailedThisPage = true
                _pageFailed.postValue(name)
            }

            // Paging re-bundles the same search: the sites that failed when it ran are still
            // missing from it, so the notice must survive the scroll. Both the query and the failed
            // sites are the ones captured before the request, and nothing is posted at all if a new
            // search has taken over the screen in the meantime.
            if (searchIndex == currentSearchIndex) {
                _searchResponse.postValue(
                    Resource.Success(
                        bundleSearch(expandableSearches, failedForThisSearch, query)
                    )
                )
                _currentSearch.postValue(expandableSearches)
                // The page is part of that query's answer now, so going back to the text shows the
                // row as far as it was paged.
                synchronized(answers) {
                    if (answers.containsKey(keyFor(query))) {
                        answers[keyFor(query)] = SearchAnswer(
                            bundleSearch(expandableSearches, failedForThisSearch, query),
                            expandableSearches.toMap()
                        )
                    }
                }
            }
        }

        lock -= name

        // The page failed: null is what keeps the line that says so on screen, and what makes the
        // sheet's own line a working retry instead of a message the row's update wipes out.
        if (pageFailedThisPage) return null

        val item = expandableSearches[name] ?: return null
        return HomeViewModel.ExpandableHomepageList(
            HomePageList(name, item.list),
            item.currentPage,
            item.hasNext
        )
    }

    private fun bundleSearch(
        lists: MutableMap<String, ExpandableSearchList>,
        failedProviders: List<String> = emptyList(),
        query: String = "",
    ): ExpandableSearchList {
        if (lists.size == 1) {
            return lists.values.first().copy(failedProviders = failedProviders, query = query)
        }

        val list = ArrayList<SearchResponse>()
        val nestedList =
            lists.map { it.value.list }

        // I do it this way to move the relevant search results to the top
        var index = 0
        while (true) {
            var added = 0
            for (sublist in nestedList) {
                if (sublist.size > index) {
                    list.add(sublist[index])
                    added++
                }
            }
            if (added == 0) break
            index++
        }

        return ExpandableSearchList(list, 1, false, failedProviders, query)
    }

    private fun search(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) =
        viewModelScope.launchSafe {
            val currentIndex = currentSearchIndex
            _pageFailed.postValue(null)
            // The scope this search runs in, taken before anything is stored: every answer below is
            // filed under it, and so is every lookup.
            currentScope = (if (ignoreSettings) "!" else "") +
                providersActive.sorted().joinToString(",")
            if (query.length <= 1) {
                // Too short to send, but the screen still has to be reset: the previous query's
                // posters go, the spinner comes down and the clear icon comes back. The response
                // carries this query, which is what lets the screen say a search needs two letters
                // instead of claiming a false "nothing found".
                lastQuery = query
                _currentSearch.postValue(emptyMap())
                expandableSearches.clear()
                currentFailedProviders = emptyList()
                val tooShort = ExpandableSearchList(emptyList(), 0, false, emptyList(), query)
                synchronized(answers) { answers[keyFor(query)] = SearchAnswer(tooShort, emptyMap()) }
                _searchResponse.postValue(Resource.Success(tooShort))
                return@launchSafe
            }

            _searchResponse.postValue(Resource.Loading())
            _currentSearch.postValue(emptyMap())
            expandableSearches.clear()
            currentFailedProviders = emptyList()

            lastQuery = query

            withContext(Dispatchers.IO) { // This interrupts UI otherwise
                val outcomes = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }.amap { a -> // Parallel
                    val search = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                    if (currentSearchIndex != currentIndex) return@amap null
                    if (search is Resource.Success) {
                        val searchValue = search.value
                        // A site that answered with nothing gets no row: a row per empty answer drew
                        // a column of site headers with nothing under them, and the state line then
                        // sat in the middle of them.
                        if (searchValue.items.isNotEmpty()) {
                            expandableSearches[a.name] =
                                ExpandableSearchList(searchValue.items, 1, searchValue.hasNext)
                        }
                    }

                    _currentSearch.postValue(expandableSearches)
                    a.name to search
                }

                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug

                _currentSearch.postValue(expandableSearches)

                // A provider that threw used to be dropped here, so a search where every site
                // failed ended as a Success with an empty list and the screen drew the same blank
                // page as a genuine zero. The two states are kept apart: nothing found stays a
                // Success with no items, and no site answering at all is a Failure.
                val answered = outcomes.count { it?.second is Resource.Success }
                // The sites that threw, in the order they were asked, so the screen can name them
                // instead of showing the rest as if the search had gone as well as it could.
                val failedProviders = outcomes.mapNotNull { outcome ->
                    if (outcome == null || outcome.second is Resource.Success) null else outcome.first
                }

                if (answered == 0) {
                    _searchResponse.postValue(Resource.Failure(false, ""))
                    return@withContext
                }

                // The query is only written into his history once a site has actually answered:
                // a failed search is not something he searched, and it used to land in the list
                // before anything had been asked.
                if (!isQuickSearch) {
                    val key = query.hashCode().toString()
                    setKey(
                        "$currentAccount/$SEARCH_HISTORY_KEY",
                        key,
                        SearchHistoryItem(
                            searchedAt = System.currentTimeMillis(),
                            searchText = query,
                            type = emptyList(), // TODO implement tv type
                            key = key,
                        )
                    )
                }

                currentFailedProviders = failedProviders
                val list = bundleSearch(expandableSearches, failedProviders, query)
                synchronized(answers) {
                    answers[keyFor(query)] = SearchAnswer(list, expandableSearches.toMap())
                }
                _searchResponse.postValue(Resource.Success(list))
            }
        }
}
