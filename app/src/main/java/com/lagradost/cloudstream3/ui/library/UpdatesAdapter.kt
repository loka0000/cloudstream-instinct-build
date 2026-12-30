package com.lagradost.cloudstream3.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil3.dispose
import com.lagradost.cloudstream3.databinding.ItemLibraryUpdateBinding
import com.lagradost.cloudstream3.databinding.ItemUpdatesDayBinding
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One row of the updates screen: either a day header or a series that moved that day. */
sealed class UpdatesRow {
    data class Day(val label: String) : UpdatesRow()
    data class Entry(val item: SyncAPI.LibraryItem) : UpdatesRow()
}

/** The fallback day format, for a caller that has no context to translate with. */
private val DAY_FORMAT = SimpleDateFormat("d MMM yyyy", Locale.getDefault())

/**
 * The updates screen, Aniyomi style: the series whose episode count moved, newest first,
 * split by the day it moved. Only series with a recorded episode change are shown; a series
 * that has never moved since the app started counting has no place here.
 */
class UpdatesAdapter(
    private val onEntryClick: (SyncAPI.LibraryItem) -> Unit,
    /**
     * The day header's words. The screen supplies اليوم / أمس / منذ N أيام, the same words the
     * new-episode page uses; the fixed format stays only as the default for another caller.
     */
    private val dayLabel: (Long) -> String = { DAY_FORMAT.format(Date(it)) },
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val rows = ArrayList<UpdatesRow>()

    fun submit(items: List<SyncAPI.LibraryItem>) {
        rows.clear()
        rows.addAll(group(items))
        notifyDataSetChanged()
    }

    private fun group(items: List<SyncAPI.LibraryItem>): List<UpdatesRow> {
        val moved = items
            .filter { it.lastEpisodeUpdateUnixTime != null }
            .sortedByDescending { it.lastEpisodeUpdateUnixTime ?: 0L }

        val out = ArrayList<UpdatesRow>(moved.size + 4)
        var lastDay: String? = null
        for (item in moved) {
            val day = dayLabel(item.lastEpisodeUpdateUnixTime ?: 0L)
            if (day != lastDay) {
                out.add(UpdatesRow.Day(day))
                lastDay = day
            }
            out.add(UpdatesRow.Entry(item))
        }
        return out
    }

    override fun getItemViewType(position: Int): Int =
        if (rows[position] is UpdatesRow.Day) TYPE_DAY else TYPE_ENTRY

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_DAY) {
            DayHolder(ItemUpdatesDayBinding.inflate(inflater, parent, false))
        } else {
            EntryHolder(ItemLibraryUpdateBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is UpdatesRow.Day -> (holder as DayHolder).bind(row.label)
            is UpdatesRow.Entry -> (holder as EntryHolder).bind(row.item)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is EntryHolder) holder.clear()
    }

    private class DayHolder(private val binding: ItemUpdatesDayBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(label: String) {
            binding.updatesDayLabel.text = label
        }
    }

    private inner class EntryHolder(private val binding: ItemLibraryUpdateBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SyncAPI.LibraryItem) {
            binding.updateName.text = item.name

            val done = item.episodesCompleted ?: 0
            val total = item.episodesTotal
            binding.updateEpisode.text =
                if (total != null && total > 0) "$done/$total" else done.toString()

            // The old picture is dropped before the new one is asked for, so a series with no
            // poster cannot keep the poster of whatever row was recycled into this one.
            // Disposing cancels a request but leaves the last picture in place, so the drawable is
            // dropped as well: a series with no poster must not keep the previous row's.
            binding.updatePoster.dispose()
            binding.updatePoster.setImageDrawable(null)
            item.posterUrl?.let { url -> binding.updatePoster.loadImage(url, item.posterHeaders) }
            // The row opens the series; there is no download shortcut on this screen.
            binding.updateDownload.isVisible = false
            binding.root.setOnClickListener { onEntryClick(item) }
        }

        fun clear() {
            binding.updatePoster.dispose()
            binding.updatePoster.setImageDrawable(null)
        }
    }

    companion object {
        private const val TYPE_DAY = 0
        private const val TYPE_ENTRY = 1
    }
}
