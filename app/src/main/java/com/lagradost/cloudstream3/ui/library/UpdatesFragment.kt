package com.lagradost.cloudstream3.ui.library

import android.content.Context
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentUpdatesBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding

/**
 * The updates screen: what moved in the library, newest first, split by day.
 *
 * It reads the same library the library screen reads, so it needs no second fetch path -
 * the pages the library already loaded are what it groups.
 */
class UpdatesFragment : BaseFragment<FragmentUpdatesBinding>(
    BaseFragment.BindingCreator.Bind(FragmentUpdatesBinding::bind)
) {
    companion object {
        fun newInstance() = UpdatesFragment()
    }

    private val libraryViewModel: LibraryViewModel by activityViewModels()
    private val updatesAdapter = UpdatesAdapter(
        onEntryClick = { item -> activity?.loadSearchResult(item) },
        dayLabel = { ts -> updatesDayLabel(ts) }
    )

    private fun updatesDayLabel(ts: Long): String {
        val ctx = context ?: return ""
        return updatesDayLabel(ctx, ts)
    }

    override fun pickLayout(): Int? = R.layout.fragment_updates

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = !isLayout(PHONE)
        )
    }

    override fun onBindingCreated(binding: FragmentUpdatesBinding) {
        // There is no history screen behind this icon yet, so it is not shown.
        binding.updatesHistory.isVisible = false

        binding.updatesList.layoutManager = LinearLayoutManager(requireContext())
        binding.updatesList.adapter = updatesAdapter

        binding.updatesRefresh.setOnClickListener {
            libraryViewModel.reloadPages(true)
        }

        libraryViewModel.pages.observe(viewLifecycleOwner) { resource ->
            val pages = (resource as? Resource.Success)?.value ?: return@observe
            val items = pages.flatMap { it.items }
            updatesAdapter.submit(items)
            // A tracker's library carries no local episode-change history, so this screen can
            // legitimately have nothing to show. Say so instead of drawing an empty page.
            binding.updatesEmpty.isVisible = updatesAdapter.itemCount == 0
        }
    }
}

/** The midnight that starts the day [ms] falls in, in his own timezone. */
internal fun startOfDay(ms: Long): Long {
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = ms
    cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
    cal.set(java.util.Calendar.MINUTE, 0)
    cal.set(java.util.Calendar.SECOND, 0)
    cal.set(java.util.Calendar.MILLISECOND, 0)
    return cal.timeInMillis
}

/**
 * اليوم / أمس / منذ N أيام. A fixed "d MMM yyyy" made him read a date and work out how long ago it
 * was; the strings already existed and were never used. Midnights are compared and the difference
 * is rounded, so a clock change cannot turn one day into two.
 *
 * The bell page draws its days with the same words, so the two lists read alike.
 */
internal fun updatesDayLabel(context: Context, ts: Long): String {
    val days = Math.round(
        (startOfDay(System.currentTimeMillis()) - startOfDay(ts)) / 86_400_000.0
    ).toInt()
    return when {
        days <= 0 -> context.getString(R.string.updates_today)
        days == 1 -> context.getString(R.string.updates_yesterday)
        else -> context.getString(R.string.updates_days_ago, days)
    }
}
