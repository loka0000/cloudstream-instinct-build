package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute

/**
 * The rows of the cast sheet, kept apart from the sheet itself so the screenshot test can draw
 * them from the same code the phone runs.
 *
 * Numbering is the series', not the site's, and never the order the source happened to send.
 */
object CastEpisodeSheetViews {

    /**
     * Fills the sheet and answers how many rows it wrote.
     *
     * [base] is the first numbered episode of the whole season, not of [episodes]: the sheet is
     * handed the current range, and a forty-episode season split in two would otherwise number its
     * second half from one again.
     */
    fun rows(
        context: Context,
        list: LinearLayout,
        scroll: View?,
        empty: TextView?,
        episodes: List<ResultEpisode>,
        base: Int?,
        hideWatched: Boolean,
        onNow: Int?,
        onPick: (ResultEpisode) -> Unit
    ): Int {
        val accent = context.colorFromAttribute(androidx.appcompat.R.attr.colorAccent)
        val normal = context.colorFromAttribute(R.attr.textColor)
        val padding = (14 * context.resources.displayMetrics.density).toInt()
        val gap = (10 * context.resources.displayMetrics.density).toInt()
        val selectable = TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId

        list.removeAllViews()
        // Ordered by the episode number, specials last: a source that lists newest first would
        // otherwise have the season numbered backwards.
        val ordered = episodes.sortedWith(compareBy({ it.episode <= 0 }, { it.episode }))
        // A page with one episode is a film, a live stream or a torrent, and it is named by its
        // title alone: there is nothing to number it against.
        val single = episodes.size == 1
        val shown = ordered.filter { visible(it, onNow, hideWatched, episodes.size) }

        shown.forEach { episode ->
            val current = episode.id == onNow
            val colour = if (current) accent else normal
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(padding, padding, padding, padding)
                isClickable = true
                setBackgroundResource(selectable)
                setOnClickListener { onPick(episode) }
            }
            if (!single) row.addView(TextView(context).apply {
                // The app's own wording for a season and an episode, the same one the new-episode
                // page uses - «الموسم 1 · الحلقة 3» in Arabic. The Latin "S1:E3" was the only place
                // that numbered an episode differently from every other screen, and the row has
                // room for the words: the new-episode list draws the same line in the same width.
                text = marker(context, episode, base)
                textSize = 16f
                setTextColor(colour)
                if (current) setTypeface(typeface, Typeface.BOLD)
            })
            row.addView(TextView(context).apply {
                text = episode.name ?: ""
                textSize = 16f
                setPaddingRelative(gap, 0, 0, 0)
                setTextColor(colour)
                if (current) setTypeface(typeface, Typeface.BOLD)
            })
            list.addView(row)
        }

        // With nothing to show, the sentence stands alone rather than under an empty box.
        scroll?.isVisible = shown.isNotEmpty()
        empty?.isVisible = shown.isEmpty()
        return shown.size
    }

    /**
     * The number a season is numbered from: its smallest real episode, never its first in the
     * list. A source that sends newest first would otherwise hand back its highest number as the
     * base and the whole season would read backwards, with negative episodes at the end.
     */
    fun base(season: List<ResultEpisode>?, range: List<ResultEpisode>): Int? =
        (season?.takeIf { it.isNotEmpty() } ?: range)
            .asSequence().map { it.episode }.filter { it > 0 }.minOrNull()

    /**
     * The one rule the hide-watched switch obeys, wherever it is seen from: the cast sheet and the
     * episode list behind it must never disagree about which rows there are.
     */
    fun visible(
        episode: ResultEpisode,
        onNow: Int?,
        hideWatched: Boolean,
        pageSize: Int
    ): Boolean {
        // A page with a single row keeps it: a finished film is not "everything watched".
        if (pageSize <= 1) return true
        if (!hideWatched) return true
        // Where he is is never hidden, even if he is rewatching something already marked watched.
        if (episode.id == onNow) return true
        return episode.videoWatchState != VideoWatchState.Watched
    }

    /**
     * How a row is numbered: the series' own place, never the site's.
     *
     * The season's first real episode is number one and the rest follow their own numbers, so a
     * season the site numbers 13..24 reads 1..12, one numbered 1..12 is left as it is, and a site
     * that skips a number keeps the gap instead of closing it. A zero-numbered special reads SP
     * and is not counted at all.
     *
     * The app's own wording, from resources, so Arabic reads «الموسم 1 · الحلقة 3» here as it does
     * on the new-episode page instead of the Latin "S1:E3". The pair is a whole string with its
     * digits inside it, which is what keeps the bidi algorithm from reordering it.
     */
    fun marker(context: android.content.Context, episode: ResultEpisode, firstNumber: Int?): String {
        if (episode.episode <= 0) return context.getString(R.string.cast_episode_special)
        val number = episode.episode - (firstNumber ?: episode.episode) + 1
        val season = episode.season
        return if (season != null && season > 0) {
            context.getString(R.string.alerts_episode_season, season, number)
        } else {
            context.getString(R.string.cast_episode_only, number)
        }
    }
}
