package com.lagradost.cloudstream3.ui.tracking

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.inputmethod.EditorInfo
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.DialogTrackingSeriesBinding
import com.lagradost.cloudstream3.databinding.DialogTrackingSheetBinding
import com.lagradost.cloudstream3.utils.bidiIsolate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long one information site gets before its rows are dropped and it is counted as silent. */
private const val TRACK_DEADLINE_MS = 20_000L

/** What one site answered: rows, a setup problem, or silence. */
private sealed interface Answer {
    data class Hits(val hits: List<TrackHit>) : Answer
    object Setup : Answer
    object Silent : Answer
}

/**
 * «التتبع»: the sheet where he looks a series up in the information sites and links it.
 *
 * The first screen asks every site at once from the top box, or only the site whose chip is
 * chosen; every row carries the site it came from. Picking a row reads that entry's seasons and
 * saves the link, and the seasons come back as one bar each, the next episode's bar first.
 *
 * This is not the follow button's picker. That one searches the streaming extensions, so a result
 * there is something he can play; nothing here is playable, it is where the numbers come from.
 */
class TrackingSheet(
    private val context: Context,
    private val initialQuery: String?,
    /** Called with the entry he picked, so the link is saved and the summary reads from it. */
    private val onLink: (TrackHit) -> Unit,
) {
    private val searchBinding = DialogTrackingSheetBinding.inflate(LayoutInflater.from(context))
    private val seriesBinding = DialogTrackingSeriesBinding.inflate(LayoutInflater.from(context))
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val expanded = mutableSetOf<Int>()
    private var picked: TrackSource? = null
    private var job: Job? = null

    private val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }

    fun show() {
        searchBinding.trackingSearchInput.setText(initialQuery)
        refreshChips()
        searchBinding.trackingSearchButton.setOnClickListener { startSearch() }
        searchBinding.trackingSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch()
                true
            } else false
        }
        searchBinding.trackingStatus.text = context.getString(R.string.tracking_pick_site)
        // The sentence is built from the sites this build can actually ask, so it can never name a
        // site the pills left out. A site that is missing is said out loud once, rather than being
        // an absence he has to guess at.
        val offered = TrackSource.entries
            .filter { TrackingSources.isAvailable(it) }
            .joinToString(context.getString(R.string.tracking_sites_separator)) { bidiIsolate(it.site) }
        searchBinding.trackingSubtitle.text = listOfNotNull(
            context.getString(R.string.tracking_subtitle, offered),
            if (!TrackingSources.isAvailable(TrackSource.MAL)) {
                context.getString(R.string.tracking_mal_note)
            } else null,
            // The same line MAL gets: a source this build cannot ask says so, instead of being an
            // absence he has to guess at.
            if (!TrackingSources.isAvailable(TrackSource.TMDB)) {
                context.getString(R.string.tracking_tmdb_note)
            } else null,
        ).joinToString("\n")
        seriesBinding.trackingSeriesChange.setOnClickListener { showSearch() }
        dialog.setOnDismissListener {
            job?.cancel()
            scope.cancel()
        }
        dialog.setContentView(searchBinding.root)
        dialog.show()
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    }

    /**
     * Ends the search and the sheet together, for the page that opened it going away.
     *
     * The dismiss listener already cancels both, but a page torn down while the sheet is open does
     * not always dismiss it first, and a lookup still running then wrote into views that no longer
     * had a window.
     */
    fun cancel() {
        job?.cancel()
        job = null
        scope.cancel()
        runCatching { dialog.dismiss() }
    }

    /** The chips are redrawn on every pick, so the chosen one is the one that looks chosen. */
    private fun refreshChips() {
        TrackingSheetViews.chips(context, searchBinding.trackingSourceChips, picked) {
            picked = it
            refreshChips()
        }
    }

    private fun showSearch() {
        dialog.setContentView(searchBinding.root)
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    }

    /** Asks the chosen sites at once; one silent site costs its own rows and nothing else. */
    private fun startSearch() {
        val query = searchBinding.trackingSearchInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return
        val chosen = picked
        if (chosen != null && !TrackingSources.isAvailable(chosen)) {
            // A site that needs setting up says so instead of pretending to search.
            searchBinding.trackingStatus.text =
                context.getString(R.string.tracking_site_not_set_up, bidiIsolate(chosen.site))
            return
        }
        val sources = chosen?.let { listOf(it) }
            ?: TrackSource.entries.filter { TrackingSources.isAvailable(it) }
        job?.cancel()
        TrackingSheetViews.results(context, searchBinding.trackingResults, emptyList()) {}
        searchBinding.trackingStatus.text =
            context.getString(R.string.tracking_searching, sources.size)
        job = scope.launch {
            val answers = withContext(Dispatchers.IO) {
                sources.map { source ->
                    async { searchOne(source, query) }
                }.awaitAll()
            }
            val hits = mutableListOf<TrackHit>()
            var failed = 0
            var needsSetup = 0
            answers.forEach { answer ->
                when (answer) {
                    is Answer.Hits -> hits += answer.hits
                    Answer.Setup -> needsSetup++
                    Answer.Silent -> failed++
                }
            }
            searchBinding.trackingStatus.text =
                TrackingSheetViews.status(context, hits.size, failed, needsSetup)
            TrackingSheetViews.results(context, searchBinding.trackingResults, hits) { hit ->
                open(hit)
            }
        }
    }

    private suspend fun searchOne(source: TrackSource, query: String): Answer =
        withTimeoutOrNull(TRACK_DEADLINE_MS) {
            try {
                Answer.Hits(TrackingSources.search(source, query))
            } catch (e: CancellationException) {
                throw e
            } catch (n: TrackingSources.NotConfigured) {
                Answer.Setup
            } catch (t: Throwable) {
                Answer.Silent
            }
        } ?: Answer.Silent

    private fun open(hit: TrackHit) {
        job?.cancel()
        searchBinding.trackingStatus.text = context.getString(R.string.tracking_loading, bidiIsolate(hit.source.site))
        job = scope.launch {
            // Set when the site refused the app itself rather than failing to answer, and when the
            // site answered that it has no such entry: two different lines, not one.
            var refused = false
            var missing = false
            val detail = withContext(Dispatchers.IO) {
                try {
                    // The same deadline a search gets: a slow site must not leave the sheet hanging.
                    withTimeoutOrNull(TRACK_DEADLINE_MS) { TrackingSources.detail(hit) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // A site that refused the app is not a site that did not answer: the same line
                    // the gold bar shows, instead of "it did not respond, try again".
                    refused = t is TrackingSources.Unavailable
                    missing = t is TrackingSources.NotOnSite
                    null
                }
            }
            if (detail == null) {
                searchBinding.trackingStatus.text = when {
                    refused -> context.getString(R.string.gold_tracker_unavailable, hit.source.site)
                    missing -> context.getString(R.string.tracking_no_entry, bidiIsolate(hit.source.site))
                    else -> context.getString(R.string.tracking_detail_failed, bidiIsolate(hit.source.site))
                }
                return@launch
            }
            // Only an entry that actually gave seasons becomes the link; an empty entry must not
            // replace one that was working.
            if (detail.seasons.isNotEmpty()) onLink(hit)
            showSeasons(detail)
        }
    }

    /** The page after he picks: one bar per season or part, all of them closed. */
    private fun showSeasons(detail: TrackDetail) {
        expanded.clear()
        seriesBinding.trackingSeriesTitle.text = detail.hit.title
        seriesBinding.trackingSeriesSource.text = context.getString(
            R.string.tracking_source_line,
            bidiIsolate(detail.hit.source.site),
            bidiIsolate(detail.hit.detail)
        ).trim(' ', '·')
        val linked = context.getString(R.string.tracking_linked, bidiIsolate(detail.hit.source.site))
        val note = listOfNotNull(
            detail.noteRes?.let { context.getString(it) },
            detail.truncatedAt?.let { context.getString(R.string.tracking_seasons_truncated, it) },
        )
        seriesBinding.trackingSeriesNote.text = if (detail.seasons.isEmpty()) {
            (listOf(context.getString(R.string.tracking_no_seasons, bidiIsolate(detail.hit.source.site))) + note)
                .joinToString("\n")
        } else {
            (listOf(linked) + note).joinToString("\n")
        }
        TrackingSheetViews.seasons(
            context,
            seriesBinding.trackingSeasons,
            detail.seasons,
            expanded,
            site = detail.hit.source.site,
        )
        dialog.setContentView(seriesBinding.root)
        dialog.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    }
}
