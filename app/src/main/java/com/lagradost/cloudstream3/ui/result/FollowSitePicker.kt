package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.DialogFollowSiteBinding
import com.lagradost.cloudstream3.databinding.FollowResultItemBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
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

/** One row of the picker: a result and the site that returned it. */
private data class FollowRow(val site: String, val result: SearchResponse)

/** How long a single site gets to answer the picker's search before it counts as unanswered. */
private const val SEARCH_DEADLINE_MS = 20_000L

/**
 * What the follow button opens: every site in the app, a search that asks all of them at once in
 * the order they are listed, and one save that writes the chosen series into the local followed
 * state. The chips narrow the search to a single site; "all sites" is the default.
 *
 * Everything here is local. No tracker is logged into, and nothing leaves the phone except the
 * search requests to the sites themselves.
 */
class FollowSitePicker(
    private val context: Context,
    private val initialQuery: String?,
    /** Sites this series is already followed on, site name to entry id, and their unfollow. */
    private val followedSites: MutableMap<String, Int>,
    private val unfollow: (Int, (Boolean) -> Unit) -> Unit,
    /** Called with the chosen result and a callback that reports whether it was saved. */
    private val save: (SearchResponse, (Boolean) -> Unit) -> Unit,
    /**
     * «بحث في الإضافات»: the same dialog with nothing to save.
     *
     * When this is set the save row is gone and a tapped result opens at once, so the button that
     * only searches never asks him to save a series he did not ask to follow.
     */
    private val onPick: ((SearchResponse) -> Unit)? = null,
) {
    private val binding = DialogFollowSiteBinding.inflate(LayoutInflater.from(context))
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val sites: List<MainAPI> = apis.withLock { apis.toList() }.sortedBy { it.name }
    private var searchJob: Job? = null
    private var pickedSite: MainAPI? = null
    private var pickedResult: SearchResponse? = null
    private val adapter = FollowResultAdapter { result ->
        val open = onPick
        if (open != null) {
            runCatching { dialog.dismiss() }
            open(result)
            return@FollowResultAdapter
        }
        pickedResult = result
        binding.followSave.isEnabled = true
    }

    private val dialog: AlertDialog = AlertDialog.Builder(context)
        .setTitle(R.string.follow_pick_site_title)
        .setView(binding.root)
        .setNegativeButton(R.string.cancel, null)
        .create()

    fun show() {
        binding.followSearchInput.setText(initialQuery)
        binding.followResults.layoutManager = LinearLayoutManager(context)
        binding.followResults.adapter = adapter
        buildSiteChips()
        binding.followSearchButton.setOnClickListener { startSearch() }
        binding.followSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch()
                true
            } else false
        }
        binding.followSave.setOnClickListener { savePicked() }
        // Search-only: the row that saves is not part of what this button does.
        binding.followSave.isVisible = onPick == null
        dialog.setOnDismissListener {
            searchJob?.cancel()
            scope.cancel()
        }
        dialog.show()
    }

    /**
     * Ends the picker and its search together, for the page that opened it going away.
     *
     * The dismiss listener already cancels both, but a page torn down while the picker is up does
     * not always dismiss it first: the picker then stayed on screen tied to a dead activity, and a
     * search still running wrote into views that no longer had a window.
     */
    fun dismiss() {
        searchJob?.cancel()
        searchJob = null
        scope.cancel()
        runCatching { dialog.dismiss() }
    }

    /**
     * One chip per site, "all sites" first and checked, so the whole list is visible at once. A
     * site this series is already followed on is marked, and long-pressing that site stops
     * following on it alone.
     */
    private fun buildSiteChips() {
        val group = binding.followSiteChips
        group.removeAllViews()
        addChip(group, context.getString(R.string.follow_all_sites), pickedSite == null) {
            pickedSite = null
            buildSiteChips()
        }
        sites.forEach { api ->
            val entryId = followedSites[api.name]
            val label = if (entryId == null) api.name else "✓ ${api.name}"
            addChip(group, label, pickedSite == api, entryId) {
                pickedSite = api
                buildSiteChips()
            }
        }
        binding.followStatus.text = when {
            followedSites.isEmpty() -> ""
            else -> context.getString(
                R.string.follow_followed_on,
                followedSites.keys.joinToString(", ")
            ) + " · " + context.getString(R.string.follow_unfollow_hint)
        }
    }

    /** Long-press on a followed site stops following this series on that site only. */
    private fun confirmUnfollow(site: String, entryId: Int) {
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.follow_unfollow_title, site))
            .setPositiveButton(R.string.gold_delete_season_ok) { _, _ ->
                unfollow(entryId) { ok ->
                    if (ok) {
                        followedSites.remove(site)
                        buildSiteChips()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addChip(
        group: com.google.android.material.chip.ChipGroup,
        label: String,
        checked: Boolean,
        followedEntryId: Int? = null,
        onClick: () -> Unit,
    ) {
        // The same pill the tracking sheet uses: a Material chip's checked label came out blank.
        val pill = com.lagradost.cloudstream3.ui.tracking.TrackingSheetViews.pill(
            context, label, checked
        ) { onClick() }
        if (followedEntryId != null) {
            val site = label.removePrefix("✓ ")
            pill.setOnLongClickListener {
                confirmUnfollow(site, followedEntryId)
                true
            }
        }
        group.addView(pill)
    }

    /**
     * Asks every chosen site at once and merges the answers in the order the sites are listed.
     * Each site runs under its own timeout, so one slow or broken site only costs its own rows and
     * is counted in the status line; the rest of the results still arrive.
     */
    private fun startSearch() {
        val query = binding.followSearchInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) return

        val searchIn = pickedSite?.let { listOf(it) } ?: sites
        searchJob?.cancel()
        pickedResult = null
        binding.followSave.isEnabled = false
        adapter.submit(emptyList())
        binding.followStatus.text =
            context.getString(R.string.follow_searching_sites, searchIn.size)

        searchJob = scope.launch {
            val answers = withContext(Dispatchers.IO) {
                searchIn.map { api ->
                    async {
                        // A site that is slow gets this long and no longer: its rows are dropped
                        // and counted in the status line, and the other sites still answer.
                        val found = withTimeoutOrNull(SEARCH_DEADLINE_MS) {
                            APIRepository(api).search(query, 1)
                        }
                        api.name to when (found) {
                            is Resource.Success -> found.value.items
                            else -> null
                        }
                    }
                }.awaitAll()
            }

            val rows = mutableListOf<FollowRow>()
            val failed = mutableListOf<String>()
            answers.forEach { (siteName, items) ->
                if (items == null) {
                    failed += siteName
                } else {
                    items.forEach { rows += FollowRow(siteName, it) }
                }
            }

            adapter.submit(rows)
            binding.followStatus.text = statusText(rows.size, failed.size)
        }
    }

    private fun statusText(found: Int, failed: Int): String {
        if (found == 0) {
            return if (failed == 0) {
                context.getString(R.string.follow_search_no_results)
            } else {
                context.getString(R.string.follow_search_sites_failed, failed)
            }
        }
        val text = context.getString(R.string.follow_search_results, found)
        return if (failed == 0) text
        else "$text · ${context.getString(R.string.follow_search_sites_failed, failed)}"
    }

    private fun savePicked() {
        val result = pickedResult ?: return
        binding.followSave.isEnabled = false
        binding.followStatus.text = context.getString(R.string.follow_saving)
        save(result) { saved ->
            if (saved) {
                dialog.dismiss()
            } else {
                binding.followStatus.text = context.getString(R.string.follow_save_failed)
                binding.followSave.isEnabled = true
            }
        }
    }
}

private class FollowResultAdapter(
    private val onPicked: (SearchResponse) -> Unit,
) : RecyclerView.Adapter<FollowResultAdapter.ViewHolder>() {
    private val rows = mutableListOf<FollowRow>()
    private var pickedIndex = -1

    fun submit(items: List<FollowRow>) {
        rows.clear()
        rows.addAll(items)
        pickedIndex = -1
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        FollowResultItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(rows[position], position == pickedIndex) {
            pickedIndex = position
            notifyDataSetChanged()
            onPicked(rows[position].result)
        }
    }

    class ViewHolder(private val binding: FollowResultItemBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: FollowRow, isPicked: Boolean, onClick: () -> Unit) {
            binding.followItemTitle.text = row.result.name
            binding.followItemSite.text = row.site
            binding.followItemPoster.loadImage(row.result.posterUrl, row.result.posterHeaders)
            binding.followItemCheck.isVisible = isPicked
            binding.root.setOnClickListener { onClick() }
        }
    }
}
