package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.content.Intent
import android.content.DialogInterface
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKeys
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentSearchBinding
import com.lagradost.cloudstream3.databinding.HomeSelectMainpageBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.currentSpan
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.loadHomepageList
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.updateChips
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.settings.getCurrentLocale
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.ownHide
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock

class SearchFragment : BaseFragment<FragmentSearchBinding>(
    BaseFragment.BindingCreator.Bind(FragmentSearchBinding::bind)
) {
    companion object {
        fun List<SearchResponse>.filterSearchResponse(): List<SearchResponse> {
            return this.filter { response ->
                if (response is AnimeSearchResponse) {
                    val status = response.dubStatus
                    (status.isNullOrEmpty()) || (status.any {
                        APIRepository.dubStatusActive.contains(it)
                    })
                } else {
                    true
                }
            }
        }

        const val SEARCH_QUERY = "search_query"

        fun newInstance(query: String): Bundle {
            return Bundle().apply {
                if (query.isNotBlank()) putString(SEARCH_QUERY, query)
            }
        }
    }

    private val searchViewModel: SearchViewModel by activityViewModels()
    private var bottomSheetDialog: BottomSheetDialog? = null

    private val speechRecognizerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data: Intent? = result.data
                val matches = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                if (!matches.isNullOrEmpty()) {
                    val recognizedText = matches[0]
                    binding?.mainSearch?.setQuery(recognizedText, true)
                }
            }
        }

    override fun pickLayout(): Int? =
        if (isLayout(TV or EMULATOR)) R.layout.fragment_search_tv else R.layout.fragment_search

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        activity?.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onDestroyView() {
        hideKeyboard()
        bottomSheetDialog?.ownHide()
        activity?.detachBackPressedCallback("SearchFragment")
        super.onDestroyView()
    }

    /**
     * The box keeps its text across a rotation and the grid does not: the answer is drawn only for
     * the text in the box, and a restored text never reaches the text listener. Asking the box for
     * its own text again is what runs that one path, so the screen comes back with what it had
     * instead of a word in the box over nothing.
     */
    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val box = binding?.mainSearch ?: return
        val text = box.query?.toString().orEmpty()
        if (text.isNotBlank()) box.setQuery(text, false)
    }

    override fun onResume() {
        super.onResume()
        searchViewModel.clearSuggestions()
        afterPluginsLoadedEvent += ::reloadRepos
    }

    override fun onStop() {
        super.onStop()
        afterPluginsLoadedEvent -= ::reloadRepos
    }

    var selectedSearchTypes = mutableListOf<TvType>()
    var selectedApis = mutableSetOf<String>()

    /**
     * True while the chips are being put back after a cancelled sheet. Each chip flipped back fires
     * the chips callback, and with the selection already restored every intermediate list looked like
     * a change, so cancelling after editing the chips ran two or three searches over every site. The
     * end state was right; the searches were not.
     */
    private var restoringChips = false

    /**
     * The query he asked for (a submit, the retry, a history entry), as opposed to text he is still
     * typing. The "a search needs two letters" line belongs only to that: without this, typing the
     * one letter he had submitted once in this session told him off before he asked for anything.
     */
    private var submittedQuery: String? = null

    /**
     * Will filter all providers by preferred media and selectedSearchTypes.
     * If that results in no available providers then only filter
     * providers by preferred media
     **/
    fun search(query: String?) {
        if (query == null) return
        submittedQuery = query
        searchViewModel.clearSuggestions()
        // don't resume state from prev search
        (binding?.searchMasterRecycler?.adapter as? BaseAdapter<*, *>)?.clearState()
        // The results grid was never cleared, so with advanced search off a search that found
        // nothing left the previous query's posters on screen under the new text. A query too
        // short to send resets it too: the screen then says why instead of showing old posters.
        (binding?.searchAutofitResults?.adapter as? SearchAdapter)?.apply {
            clearState()
            submitList(emptyList())
        }
        context?.let { ctx ->
            val default = enumValues<TvType>().sorted().filter { it != TvType.NSFW }
                .map { it.ordinal.toString() }.toSet()
            val preferredTypes = (PreferenceManager.getDefaultSharedPreferences(ctx)
                .getStringSet(this.getString(R.string.prefer_media_type_key), default)
                ?.ifEmpty { default } ?: default)
                .mapNotNull { it.toIntOrNull() ?: return@mapNotNull null }

            val settings = ctx.getApiSettings()

            val notFilteredBySelectedTypes = selectedApis.filter { name ->
                settings.contains(name)
            }.map { name ->
                name to getApiFromNameNull(name)?.supportedTypes
            }.filter { (_, types) ->
                types?.any { preferredTypes.contains(it.ordinal) } == true
            }

            searchViewModel.searchAndCancel(
                query = query,
                providersActive = notFilteredBySelectedTypes.filter { (_, types) ->
                    types?.any { selectedSearchTypes.contains(it) } == true
                }.ifEmpty { notFilteredBySelectedTypes }.map { it.first }.toSet()
            )
        }
    }

    /**
     * The one place that decides what the search screen says when it has nothing to show: null
     * hides it, a string is a state drawn with the retry button under it.
     *
     * The retry is left out for the state that has nothing to retry: under "a search needs at least
     * two letters" it re-sent the same short query, which is refused again and redraws the same line.
     */
    private fun showSearchState(text: String?, retry: Boolean = true) {
        val binding = binding ?: return
        binding.searchEmptyState.isVisible = text != null
        binding.searchEmptyText.text = text.orEmpty()
        binding.searchEmptyRetry.isVisible = text != null && retry
    }

    /**
     * What the search box holds after a suggestion is tapped: the suggestion, unless it is written
     * in another script than what he typed, in which case his own text is kept. An Arabic query
     * replaced by an English title sends the Arabic sites looking for a name that is not there.
     */
    private fun typedOrSuggestion(suggestion: String): String {
        val typed = binding?.mainSearch?.query?.toString().orEmpty()
        return if (typed.isNotBlank() && !SearchSuggestionApi.isSameScript(typed, suggestion)) {
            typed
        } else {
            suggestion
        }
    }

    // Null if defined as a variable
    // This needs to be run after view created

    private fun reloadRepos(success: Boolean = false) = main {
        searchViewModel.reloadRepos()
        context?.filterProviderByPreferredMedia()?.let { validAPIs ->
            bindChips(
                binding?.tvtypesChipsScroll?.tvtypesChips,
                selectedSearchTypes,
                validAPIs.flatMap { api -> api.supportedTypes }.distinct()
            ) { list ->
                if (restoringChips) return@bindChips
                if (selectedSearchTypes.toSet() != list.toSet()) {
                    DataStoreHelper.searchPreferenceTags = list
                    selectedSearchTypes.clear()
                    selectedSearchTypes.addAll(list)
                    search(binding?.mainSearch?.query?.toString())
                }
            }
        }
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR)
        )

        // Fix grid
        currentSpan = view.context.getSpanCount()
        binding?.searchAutofitResults?.spanCount = currentSpan
        HomeFragment.configEvent.invoke()
    }

    override fun onBindingCreated(
        binding: FragmentSearchBinding,
        savedInstanceState: Bundle?
    ) {
        // The saved type filter is read before the chips are bound, not after: bound first, every
        // chip drew unchecked while searches still filtered by the saved types, and the next tap on
        // one chip replaced the whole set.
        selectedSearchTypes = DataStoreHelper.searchPreferenceTags.toMutableList()
        // A page that failed belongs to the query it failed for. The value lives in the activity's
        // view model, so a rebuilt screen used to find the last failure waiting and draw its line
        // over the history or over a later query's posters.
        searchViewModel.clearPageFailed()
        reloadRepos()
        binding.apply {
            val adapter =
                SearchAdapter(
                    searchAutofitResults,
                ) { callback ->
                    SearchHelper.handleSearchClickCallback(callback)
                }

            searchRoot.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)?.tag =
                "tv_no_focus_tag"
            searchAutofitResults.setRecycledViewPool(SearchAdapter.sharedPool)
            searchAutofitResults.adapter = adapter
            searchLoadingBar.alpha = 0f
            searchEmptyRetry.setOnClickListener {
                val query = mainSearch.query?.toString()
                if (!query.isNullOrBlank()) search(query)
            }
        }

        binding.voiceSearch.setOnClickListener { searchView ->
            searchView?.context?.let { ctx ->
                try {
                    if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                        showToast(R.string.speech_recognition_unavailable)
                    } else {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                            )
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                            putExtra(
                                RecognizerIntent.EXTRA_PROMPT,
                                ctx.getString(R.string.begin_speaking)
                            )
                        }
                        speechRecognizerLauncher.launch(intent)
                    }
                } catch (_: Throwable) {
                    // launch may throw
                    showToast(R.string.speech_recognition_unavailable)
                }
            }
        }

        val searchExitIcon =
            binding.mainSearch.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)

        val listLock = ReentrantLock()

        /** What the screen says and draws for one answer, for the box text it belongs to. */
        fun drawResponse(response: Resource<ExpandableSearchList>, boxText: String) {
            when (response) {
                is Resource.Success -> {
                    // The quality filter the advanced rows apply is applied here too, so the state
                    // is computed from what is actually on screen: a search whose every result was
                    // filtered out used to draw a blank page with no state at all.
                    val list = context?.filterSearchResultByFilmQuality(response.value.list)
                        ?: response.value.list
                    // Keyed to the query this answer belongs to, not to whatever is in the box: a
                    // query that was never sent (one character, or typed on while the answer was
                    // in flight) draws neither its results nor a state.
                    val ranQuery = response.value.query
                    // An answer with no query is not an answer: it is the terminal state a text
                    // change posts when it drops a search, and drawing it would hide a state that
                    // belongs to the text in the box. It only puts the box back at rest.
                    if (ranQuery.isBlank() && list.isEmpty()) {
                        searchExitIcon?.alpha = 1f
                        binding.searchLoadingBar.alpha = 0f
                        return
                    }
                    val stateFor =
                        if (ranQuery.isNotBlank() && ranQuery == boxText) ranQuery else null
                    // Submitted even when it is empty: a stored answer that found nothing has to
                    // clear the grid, or its "no results for X" is drawn over the previous query's
                    // posters. Quick search submits its list the same way.
                    if (stateFor != null) {
                        (binding.searchAutofitResults.adapter as? SearchAdapter)?.submitList(list)
                    }
                    val failed = response.value.failedProviders
                    // A response only exists when at least one site answered: with none of them
                    // answering, the view model posts a Failure instead. So an empty list with sites
                    // missing here is not "the search failed" - it ran, four sites answered with
                    // nothing and one was blocked - and it now says nothing was found, with the
                    // sites that were blocked named underneath it.
                    // Only for a query he asked for, the way quick search decides it: a letter he is
                    // still typing is not a search that was refused. And a one-letter answer is
                    // never a search that found nothing - the view model refuses to send it - so a
                    // letter brought back into the box after another search stays blank instead of
                    // claiming no results with a retry for a query that was never sent.
                    val refusedForLength = stateFor != null && stateFor.length <= 1
                    val tooShort = refusedForLength && submittedQuery == stateFor
                    showSearchState(
                        when {
                            stateFor == null -> null
                            list.isNotEmpty() -> null
                            tooShort -> getString(R.string.search_too_short)
                            refusedForLength -> null
                            else -> getString(R.string.search_no_results, stateFor)
                        },
                        retry = !tooShort
                    )
                    // A partial result names the sites it is missing, so the rest is not read as
                    // everything there is. It sits under the state above, which says nothing was
                    // found rather than claiming the search itself failed: a response only exists
                    // when at least one site answered.
                    binding.searchFailedSites.isVisible =
                        failed.isNotEmpty() && stateFor != null
                    if (binding.searchFailedSites.isVisible) {
                        binding.searchFailedSites.text =
                            getString(R.string.search_failed_sites, failed.joinToString(", "))
                    }
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Failure -> {
                    // Every site that was asked threw. That is a different thing from a genuine
                    // zero, and it says so now instead of drawing the same empty page. A failure
                    // carries no query of its own, so the last one that actually ran is used, and
                    // only while it is still the query in the box.
                    val ranQuery = searchViewModel.lastQuery.orEmpty()
                    showSearchState(
                        if (ranQuery.isNotBlank() && ranQuery == boxText) {
                            getString(R.string.search_failed)
                        } else {
                            null
                        }
                    )
                    binding.searchFailedSites.isVisible = false
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Loading -> {
                    // A search that is still running belongs to the query it was started for. This
                    // response is re-delivered when the screen is rebuilt, so opening the tab again
                    // while an old search was in flight used to turn the spinner in an empty box
                    // over the history and hide the X that clears it, until that search landed.
                    val running = searchViewModel.lastQuery.orEmpty()
                    if (running.isNotBlank() && running == boxText) {
                        showSearchState(null)
                        binding.searchFailedSites.isVisible = false
                        searchExitIcon?.alpha = 0f
                        binding.searchLoadingBar.alpha = 1f
                    }
                }
            }
        }

        /** The per-site rows for the search that is on screen. */
        fun drawRows(list: Map<String, ExpandableSearchList>) {
            try {
                // https://stackoverflow.com/questions/6866238/concurrent-modification-exception-adding-to-an-arraylist
                listLock.lock()

                val pinnedOrder = DataStoreHelper.pinnedProviders.reversedArray()

                val sortedList = list.toList().sortedWith(compareBy { (providerName, _) ->
                    val index = pinnedOrder.indexOf(providerName)
                    if (index == -1) Int.MAX_VALUE else index
                })

                (binding.searchMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                    val newItems = sortedList.map { (providerName, providerData) ->
                        val dataList = providerData.list
                        val dataListFiltered =
                            context?.filterSearchResultByFilmQuality(dataList) ?: dataList

                        val homePageList = HomePageList(
                            providerName,
                            dataListFiltered
                        )

                        HomeViewModel.ExpandableHomepageList(
                            homePageList,
                            providerData.currentPage,
                            providerData.hasNext
                        )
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

        selectedApis = DataStoreHelper.searchPreferenceProviders.toMutableSet()

        binding.searchFilter.setOnClickListener { searchView ->
            searchView?.context?.let { ctx ->
                val validAPIs = ctx.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
                var currentValidApis = listOf<MainAPI>()
                val currentSelectedApis = if (selectedApis.isEmpty()) validAPIs.map { it.name }
                    .toMutableSet() else selectedApis

                val builder =
                    BottomSheetDialog(ctx)

                builder.behavior.state = BottomSheetBehavior.STATE_EXPANDED

                val selectMainpageBinding: HomeSelectMainpageBinding =
                    HomeSelectMainpageBinding.inflate(
                        builder.layoutInflater,
                        null,
                        false
                    )
                builder.setContentView(selectMainpageBinding.root)
                builder.show()
                builder.let { dialog ->
                    val previousSelectedApis = selectedApis.toSet()
                    val previousSelectedSearchTypes = selectedSearchTypes.toSet()

                    val isMultiLang = ctx.getApiProviderLangSettings().let { set ->
                        set.size > 1 || set.contains(AllLanguagesName)
                    }

                    val cancelBtt = dialog.findViewById<MaterialButton>(R.id.cancel_btt)
                    val applyBtt = dialog.findViewById<MaterialButton>(R.id.apply_btt)

                    val listView = dialog.findViewById<ListView>(R.id.listview1)
                    val arrayAdapter = ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)
                    listView?.adapter = arrayAdapter
                    listView?.choiceMode = AbsListView.CHOICE_MODE_MULTIPLE

                    listView?.setOnItemClickListener { _, _, i, _ ->
                        if (currentValidApis.isNotEmpty()) {
                            val api = currentValidApis[i].name
                            if (currentSelectedApis.contains(api)) {
                                listView.setItemChecked(i, false)
                                currentSelectedApis -= api
                            } else {
                                listView.setItemChecked(i, true)
                                currentSelectedApis += api
                            }
                            selectMainpageBinding.selectRequiresOne.isGone =
                                currentSelectedApis.isNotEmpty()
                        }
                    }

                    fun updateList(types: List<TvType>) {
                        DataStoreHelper.searchPreferenceTags = types

                        arrayAdapter.clear()
                        currentValidApis = validAPIs.filter { api ->
                            api.supportedTypes.any {
                                types.contains(it)
                            }
                        }.sortedBy { it.name.lowercase() }

                        val names = currentValidApis.map {
                            if (isMultiLang) "${
                                SubtitleHelper.getFlagFromIso(
                                    it.lang
                                )?.plus(" ") ?: ""
                            }${it.name}" else it.name
                        }
                        for ((index, api) in currentValidApis.map { it.name }.withIndex()) {
                            listView?.setItemChecked(index, currentSelectedApis.contains(api))
                        }

                        //arrayAdapter.notifyDataSetChanged()
                        arrayAdapter.addAll(names)
                        arrayAdapter.notifyDataSetChanged()
                    }

                    bindChips(
                        selectMainpageBinding.tvtypesChipsScroll.tvtypesChips,
                        selectedSearchTypes,
                        validAPIs.flatMap { api -> api.supportedTypes }.distinct()
                    ) { list ->
                        updateList(list)

                        // refresh selected chips in main chips
                        if (selectedSearchTypes.toSet() != list.toSet()) {
                            selectedSearchTypes.clear()
                            selectedSearchTypes.addAll(list)
                            updateChips(
                                binding.tvtypesChipsScroll.tvtypesChips,
                                selectedSearchTypes
                            )

                        }
                    }


                    // The confirm and cancel buttons are in this layout, but their holder is
                    // GONE and nothing ever showed it, while every dismissal path wrote the
                    // selection and re-ran the search: a mistaken tap could only be undone by
                    // tapping it again before leaving. Show them, give them a row of their own -
                    // they were pulled up over the chip row by a -60dp margin and covered its last
                    // chips - and make leaving change nothing.
                    selectMainpageBinding.applyBttHolder.isVisible = true
                    (selectMainpageBinding.applyBttHolder.layoutParams as? ViewGroup.MarginLayoutParams)
                        ?.let {
                            it.topMargin = 0
                            selectMainpageBinding.applyBttHolder.layoutParams = it
                        }
                    val bandPx = (60 * ctx.resources.displayMetrics.density).toInt()
                    (selectMainpageBinding.applyBttHolder.parent as? View)?.let { band ->
                        band.layoutParams = band.layoutParams.apply { height = bandPx * 2 }
                    }
                    listView?.layoutParams = listView?.layoutParams?.apply {
                        (this as? ViewGroup.MarginLayoutParams)?.bottomMargin = bandPx * 2
                    }

                    var applied = false
                    cancelBtt?.setOnClickListener {
                        dialog.dismissSafe()
                    }

                    applyBtt?.setOnClickListener {
                        // Nothing selected is not "every site": the search contract reads an empty
                        // providersActive as all of them, so the sheet refuses instead of applying
                        // a selection that means the opposite of what it looks like.
                        if (currentSelectedApis.isEmpty()) {
                            selectMainpageBinding.selectRequiresOne.isVisible = true
                            return@setOnClickListener
                        }
                        applied = true
                        DataStoreHelper.searchPreferenceProviders = currentSelectedApis.toList()
                        DataStoreHelper.searchPreferenceTags = selectedSearchTypes.toList()
                        selectedApis = currentSelectedApis
                        dialog.dismissSafe()
                    }

                    dialog.setOnDismissListener {
                        if (applied) {
                            if (previousSelectedApis != selectedApis.toSet() ||
                                previousSelectedSearchTypes != selectedSearchTypes.toSet()
                            ) {
                                search(binding.mainSearch.query.toString())
                            }
                        } else {
                            // Nothing was confirmed, so put back everything the sheet wrote while
                            // it was open: the chips wrote straight into the live selection, and
                            // updateList wrote the tag preference on every change.
                            selectedSearchTypes.clear()
                            selectedSearchTypes.addAll(previousSelectedSearchTypes)
                            currentSelectedApis.clear()
                            currentSelectedApis.addAll(previousSelectedApis)
                            DataStoreHelper.searchPreferenceTags = previousSelectedSearchTypes.toList()
                            restoringChips = true
                            updateChips(
                                binding.tvtypesChipsScroll.tvtypesChips,
                                selectedSearchTypes
                            )
                            restoringChips = false
                        }
                    }
                    updateList(selectedSearchTypes.toList())
                }
            }
        }

        val settingsManager = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }
        val isAdvancedSearch = settingsManager?.getBoolean("advanced_search", true) ?: true
        val isSearchSuggestionsEnabled = settingsManager?.getBoolean("search_suggestions_enabled", true) ?: true

        if (!isLayout(PHONE)) {
            binding.searchFilter.isFocusable = true
            binding.searchFilter.isFocusableInTouchMode = true
        }

        // Hide suggestions when search view loses focus (phone only)
        if (isLayout(PHONE)) {
            binding.mainSearch.setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchViewModel.clearSuggestions()
                }
            }
        }


        binding.mainSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                search(query)
                searchViewModel.clearSuggestions()

                binding.mainSearch.let {
                    hideKeyboard(it)
                }

                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                //searchViewModel.quickSearch(newText)
                // A page that failed belongs to the query it failed for, so it goes with the text.
                searchViewModel.clearPageFailed()
                // Whatever answer the app holds for this text is drawn, whatever search is running:
                // the grid and the per-site rows both come out of that one answer, so nothing of
                // another query is ever drawn under this text. Typing a letter and deleting it again
                // used to leave the page blank - no posters, no state - for a query the app held.
                // Whatever is in flight belongs to the word he has typed past: it is dropped where it
                // lands, so a page that was loading cannot report a failure for a text that is no
                // longer in the box. Quick search has done this since the same finding.
                searchViewModel.abandonSearch()
                // Nothing is running for the new text, so the box stops showing that it is: the
                // spinner went out with the cancelled search and the X that clears the box came
                // back, instead of a spinner turning for a search that no longer exists until the
                // next submit. Quick search resets the same two here.
                searchExitIcon?.alpha = 1f
                binding.searchLoadingBar.alpha = 0f
                val answer = if (newText.isBlank()) null else searchViewModel.answerFor(newText)
                if (answer != null) {
                    // Restoring the answer as the live one too, so the rows under the box are the
                    // ones a page request and a failure belong to.
                    searchViewModel.restoreAnswer(newText)
                    drawResponse(Resource.Success(answer.response), newText)
                    drawRows(answer.rows)
                } else {
                    // A state belongs to the query that produced it, so it goes as soon as the text
                    // does: the old message used to sit there until the next submit.
                    showSearchState(null)
                    binding.searchFailedSites.isVisible = false
                    // Results belong to the query that produced them, so they go with it. Only a
                    // submit used to clear them, so the previous word's posters sat under the new
                    // text while quick search had already dropped its own.
                    (binding.searchAutofitResults.adapter as? SearchAdapter)?.apply {
                        clearState()
                        submitList(emptyList())
                        hasNext = false
                    }
                    (binding.searchMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                        clearState()
                        submitList(emptyList())
                    }
                }
                val showHistory = newText.isBlank()
                if (showHistory) {
                    searchViewModel.clearSearch()
                    searchViewModel.updateHistory()
                    searchViewModel.clearSuggestions()
                } else {
                    // Fetch suggestions when user is typing (if enabled). The suggestion source
                    // is asked in the app's own language; it used to be asked in English whatever
                    // the app was set to, which is why an Arabic query came back empty or English.
                    if (isSearchSuggestionsEnabled) {
                        searchViewModel.fetchSuggestions(
                            newText,
                            context?.let { getCurrentLocale(it) }
                        )
                    }
                }
                binding.apply {
                    searchHistoryRecycler.isVisible = showHistory
                    searchMasterRecycler.isVisible = !showHistory && isAdvancedSearch
                    searchAutofitResults.isVisible = !showHistory && !isAdvancedSearch
                    // Hide suggestions when showing history or showing search results
                    searchSuggestionsRecycler.isVisible = !showHistory && isSearchSuggestionsEnabled
                }

                return true
            }
        })

        observe(searchViewModel.searchResponse) {
            // The state belongs to a query that is in the box. The response is activity-scoped and
            // re-delivered when the screen is rebuilt, so without this an old "could not search"
            // sat over the history with a dead Try again the next time he opened the tab.
            drawResponse(it, binding.mainSearch.query?.toString().orEmpty())
        }

        observe(searchViewModel.pageFailed) { failed ->
            // A page that failed used to end the row in silence, as if the site had nothing more.
            // It has its own strip under the grid, and tapping it asks for that page again: it used
            // to be drawn as the centred state, on top of the posters, with a retry that started the
            // whole search over from page one.
            binding.searchPageFailed.isVisible = failed != null
        }
        binding.searchPageFailed.setOnClickListener {
            searchViewModel.retryFailedPage()
        }

        observe(searchViewModel.currentSearch) { list ->
            // Rows belong to the query that produced them: an answer for a query he has typed past
            // must not draw its posters under the new text.
            val ran = searchViewModel.lastQuery.orEmpty()
            if (ran.isBlank() || ran != binding.mainSearch.query?.toString().orEmpty()) {
                return@observe
            }
            drawRows(list)
        }

        /*main_search.setOnQueryTextFocusChangeListener { _, b ->
            if (b) {
                // https://stackoverflow.com/questions/12022715/unable-to-show-keyboard-automatically-in-the-searchview
                showInputMethod(view.findFocus())
            }
        }*/
        //main_search.onActionViewExpanded()*/

        val masterAdapter =
            ParentItemAdapter(id = "masterAdapter".hashCode(), { callback ->
                SearchHelper.handleSearchClickCallback(callback)
            }, { item ->
                bottomSheetDialog = activity?.loadHomepageList(item, dismissCallback = {
                    bottomSheetDialog = null
                }, expandCallback = { name -> searchViewModel.expandAndReturn(name) },
                    pageFailed = searchViewModel.pageFailed)
            }, expandCallback = { name ->
                ioSafe {
                    searchViewModel.expandAndReturn(name)
                }
            })

        val historyAdapter = SearchHistoryAdaptor { click ->
            val searchItem = click.item
            when (click.clickAction) {
                SEARCH_HISTORY_OPEN -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    searchViewModel.clearSearch()
                    if (searchItem.type.isNotEmpty())
                        updateChips(
                            binding.tvtypesChipsScroll.tvtypesChips,
                            searchItem.type.toMutableList()
                        )
                    binding.mainSearch.setQuery(searchItem.searchText, true)
                }

                SEARCH_HISTORY_REMOVE -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    removeKey("$currentAccount/$SEARCH_HISTORY_KEY", searchItem.key)
                    searchViewModel.updateHistory()
                }

                SEARCH_HISTORY_CLEAR -> {
                    // Show confirmation dialog (from footer button)
                    activity?.let { ctx ->
                        val builder: AlertDialog.Builder = AlertDialog.Builder(ctx)
                        val dialogClickListener =
                            DialogInterface.OnClickListener { _, which ->
                                when (which) {
                                    DialogInterface.BUTTON_POSITIVE -> {
                                        removeKeys("$currentAccount/$SEARCH_HISTORY_KEY")
                                        searchViewModel.updateHistory()
                                    }

                                    DialogInterface.BUTTON_NEGATIVE -> {
                                    }
                                }
                            }

                        try {
                            builder.setTitle(R.string.clear_history).setMessage(
                                ctx.getString(R.string.delete_message).format(
                                    ctx.getString(R.string.history)
                                )
                            )
                                .setPositiveButton(R.string.sort_clear, dialogClickListener)
                                .setNegativeButton(R.string.cancel, dialogClickListener)
                                .show().setDefaultFocus()
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }

                else -> {
                    // wth are you doing???
                }
            }
        }

        val suggestionAdapter = SearchSuggestionAdapter(
            typedQuery = { binding.mainSearch.query?.toString().orEmpty() }
        ) { callback ->
            when (callback.clickAction) {
                SEARCH_SUGGESTION_CLICK -> {
                    // Search directly
                    binding.mainSearch.setQuery(typedOrSuggestion(callback.suggestion), true)
                    searchViewModel.clearSuggestions()
                }
                SEARCH_SUGGESTION_FILL -> {
                    // Fill the search box without searching
                    binding.mainSearch.setQuery(typedOrSuggestion(callback.suggestion), false)
                }
                SEARCH_SUGGESTION_CLEAR -> {
                    // Clear suggestions (from footer button)
                    searchViewModel.clearSuggestions()
                }
            }
        }

        binding.apply {
            searchHistoryRecycler.adapter = historyAdapter
            searchHistoryRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)
            //searchHistoryRecycler.layoutManager = GridLayoutManager(context, 1)

            // Setup suggestions RecyclerView
            searchSuggestionsRecycler.adapter = suggestionAdapter
            searchSuggestionsRecycler.layoutManager = LinearLayoutManager(context)

            searchMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            searchMasterRecycler.adapter = masterAdapter
            //searchMasterRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)

            searchMasterRecycler.layoutManager = GridLayoutManager(context, 1)

            // Automatically search the specified query, this allows the app search to launch from intent
            var sq =
                arguments?.getString(SEARCH_QUERY) ?: savedInstanceState?.getString(SEARCH_QUERY)
            if (sq.isNullOrBlank()) {
                sq = MainActivity.nextSearchQuery
            }

            sq?.let { query ->
                if (query.isBlank()) return@let

                // Queries are dropped if you are submitted before layout finishes
                mainSearch.doOnLayout {
                    mainSearch.setQuery(query, true)
                }
                // Clear the query as to not make it request the same query every time the page is opened
                arguments?.remove(SEARCH_QUERY)
                savedInstanceState?.remove(SEARCH_QUERY)
                MainActivity.nextSearchQuery = null
            }
        }

        observe(searchViewModel.currentHistory) { list ->
            (binding.searchHistoryRecycler.adapter as? SearchHistoryAdaptor?)?.submitList(list)
             // Scroll to top to show newest items (list is sorted by newest first)
            if (list.isNotEmpty()) {
                binding.searchHistoryRecycler.scrollToPosition(0)
            }
        }

        // Observe search suggestions
        observe(searchViewModel.searchSuggestions) { suggestions ->
            val hasSuggestions = suggestions.isNotEmpty()
            // A list that is empty because TMDB refused the app says so, instead of vanishing the
            // way an empty list does: the two are different things to him.
            val unavailableNotice = if (searchViewModel.suggestionsUnavailable.value == true) {
                getString(R.string.suggestion_tmdb_unavailable)
            } else null
            val suggestionAdapterNow = binding.searchSuggestionsRecycler.adapter as? SearchSuggestionAdapter?
            suggestionAdapterNow?.notice = unavailableNotice
            suggestionAdapterNow?.submitList(suggestions)
            binding.searchSuggestionsRecycler.isVisible = hasSuggestions || unavailableNotice != null

            // On non-phone layouts, redirect focus and handle back button
            if (!isLayout(PHONE)) {
                if (hasSuggestions) {
                    binding.tvtypesChipsScroll.tvtypesChips.root.nextFocusDownId = R.id.search_suggestions_recycler
                    // Attach back button callback to clear suggestions
                    activity?.attachBackPressedCallback("SearchFragment") {
                        searchViewModel.clearSuggestions()
                    }
                } else {
                    // Reset to default focus target (history)
                    binding.tvtypesChipsScroll.tvtypesChips.root.nextFocusDownId = R.id.search_history_recycler
                    // Detach back button callback when no suggestions
                    activity?.detachBackPressedCallback("SearchFragment")
                }
            }
        }

        searchViewModel.updateHistory()
    }
}
