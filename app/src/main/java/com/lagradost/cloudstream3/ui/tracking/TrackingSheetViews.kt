package com.lagradost.cloudstream3.ui.tracking

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.bidiIsolate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The parts of the tracking sheet, built in one place so the sheet on the phone and the pictures
 * taken of it off the phone are the same views and not two drawings of the same idea.
 *
 * Nothing here reads the network: it takes what [TrackingSources] returned and lays it out.
 */
object TrackingSheetViews {

    /** The sites to choose from, with "all sites" first, which is the default. */
    fun chips(
        context: Context,
        container: android.view.ViewGroup,
        picked: TrackSource?,
        onPick: (TrackSource?) -> Unit,
    ) {
        container.removeAllViews()
        container.addView(
            pill(context, context.getString(R.string.tracking_all_sites), picked == null) {
                onPick(null)
            }
        )
        // A site this build cannot ask is not drawn at all: a chip whose only answer is «not set
        // up» is a control that can never succeed, and MAL is that chip in every build without its
        // key. The subtitle still says why a site is missing, so it is not a silent absence.
        TrackSource.entries.filter { TrackingSources.isAvailable(it) }.forEach { source ->
            container.addView(pill(context, source.site, picked == source) { onPick(source) })
        }
    }

    /**
     * A filter pill: a plain TextView rather than a Material chip, because a filled chip paints
     * its own label and the chosen one came out blank. This one always shows its name.
     */
    fun pill(
        context: Context,
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
    ): View {
        val view = TextView(context)
        view.text = label
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        view.setTextColor(if (selected) Color.WHITE else textColor(context))
        view.setBackgroundResource(
            if (selected) R.drawable.bg_track_pill_on else R.drawable.bg_track_pill
        )
        view.setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
        view.isClickable = true
        view.setOnClickListener { onClick() }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        params.marginEnd = dp(context, 6)
        view.layoutParams = params
        return view
    }

    /** The rows of a search, each carrying the site it came from. */
    fun results(
        context: Context,
        container: LinearLayout,
        hits: List<TrackHit>,
        onPick: (TrackHit) -> Unit,
    ) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(context)
        hits.forEach { hit ->
            val row = inflater.inflate(R.layout.item_tracking_result, container, false)
            row.findViewById<TextView>(R.id.tracking_item_title).text = hit.title
            row.findViewById<TextView>(R.id.tracking_item_detail).text = hit.detail
            row.findViewById<TextView>(R.id.tracking_item_site).text = bidiIsolate(hit.source.site)
            row.findViewById<android.widget.ImageView>(R.id.tracking_item_poster)
                ?.loadImage(hit.poster)
            row.setOnClickListener { onPick(hit) }
            container.addView(row)
        }
    }

    /** What the line under the search box says while and after a search. */
    fun status(context: Context, found: Int, failed: Int, needsSetup: Int = 0): String {
        val parts = mutableListOf<String>()
        if (found == 0) {
            parts += context.getString(R.string.tracking_no_results)
        } else {
            parts += context.resources.getQuantityString(
                R.plurals.tracking_results_count, found, found
            )
        }
        if (failed > 0) {
            parts += context.resources.getQuantityString(
                R.plurals.tracking_sites_failed, failed, failed
            )
        }
        if (needsSetup > 0) {
            parts += context.resources.getQuantityString(
                R.plurals.tracking_sites_needing_setup, needsSetup, needsSetup
            )
        }
        return parts.joinToString(" · ")
    }

    /**
     * The seasons as stacked bars. The one carrying the next episode comes first and is the red
     * one; the rest keep the order the site gave them. Tapping a bar opens it, tapping again shuts
     * it, and only that bar changes.
     */
    fun seasons(
        context: Context,
        container: LinearLayout,
        seasons: List<TrackSeason>,
        expanded: MutableSet<Int>,
        now: Long = System.currentTimeMillis(),
        /** The tracker the seasons came from, named in the note that says it has no next date. */
        site: String = "",
    ) {
        fun build() {
            container.removeAllViews()
            ordered(seasons, now).forEachIndexed { position, season ->
                val next = position == 0 && upcoming(season.nextAirAt, now)
                container.addView(
                    bar(context, season, next, expanded.contains(season.key), now, site) {
                        if (!expanded.add(season.key)) expanded.remove(season.key)
                        build()
                    }
                )
            }
        }
        build()
    }

    /**
     * True while a date is still to come. An air date is a day, so an episode airing today is still
     * the next one until the day is over - the bar and the sheet have to agree on that, or one
     * keeps the date on the day and the other drops it.
     */
    private fun upcoming(at: Long?, now: Long): Boolean = at != null && at + 86_400_000L > now

    /** The next episode's season first, everything else in the site's own order. */
    fun ordered(seasons: List<TrackSeason>, now: Long): List<TrackSeason> {
        // A part is never the season that airs next: a film or an OVA in the chain carries a date
        // too, and taking it put the next-episode mark on something that is not a season.
        val next = seasons
            .filter { upcoming(it.nextAirAt, now) && it.kind == "series" }
            .minByOrNull { it.nextAirAt ?: Long.MAX_VALUE }
        // Parts of one season stay together and in their own order, the way the bar shows them.
        val rest = seasons.filter { it.key != next?.key }
            .sortedWith(compareBy({ it.number }, { it.partNumber ?: 0 }))
        return if (next == null) rest else listOf(next) + rest
    }

    private fun bar(
        context: Context,
        season: TrackSeason,
        next: Boolean,
        open: Boolean,
        now: Long,
        site: String,
        onTap: () -> Unit,
    ): View {
        val color = if (next) Color.WHITE else textColor(context)
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(if (next) R.drawable.bg_track_bar_next else R.drawable.bg_track_bar)
        card.setPadding(dp(context, 12), dp(context, 9), dp(context, 12), dp(context, 9))
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        params.bottomMargin = dp(context, 6)
        card.layoutParams = params
        card.isClickable = true
        card.setOnClickListener { onTap() }

        val head = LinearLayout(context)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(context)
        title.text = labelOf(context, season)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setTextColor(color)
        if (season.finished) title.paintFlags = title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        head.addView(title)
        // The count takes the rest of the row and sits at the far end of it, so the two never touch.
        val counts = TextView(context)
        counts.text = countsOf(context, season)
        counts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        counts.setTextColor(color)
        counts.gravity = Gravity.END
        head.addView(
            counts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        card.addView(
            head,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        detailOf(context, season, now)?.let { card.addView(line(context, it, color, 12f)) }
        if (open) {
            factsOf(context, season, now, site).forEach { card.addView(line(context, it, color, 12f)) }
        }
        return card
    }

    private fun labelOf(context: Context, season: TrackSeason): String {
        val base = context.getString(R.string.gold_season_prefix, season.number)
        val part = season.partNumber
        // «الموسم ٢ · الجزء ١»: the part rides on the season it belongs to, so the two numbers he
        // reads are the two the tracker gave, and part one is not dressed up as a part of its own.
        return when {
            part != null && part > 1 -> base + " · " +
                context.getString(R.string.gold_part_prefix, part)
            season.part && part == null -> context.getString(R.string.gold_part_prefix, season.number)
            else -> base
        }
    }

    private fun countsOf(context: Context, season: TrackSeason): String {
        val total = season.total
        val released = season.released
        return when {
            total != null && released != null -> context.getString(R.string.gold_count, released, total)
            total != null -> episodes(context, total)
            released != null -> context.resources.getQuantityString(
                R.plurals.tracking_episodes_released, released, released
            )
            else -> context.getString(R.string.tracking_unknown)
        }
    }

    fun episodes(context: Context, count: Int): String =
        context.resources.getQuantityString(R.plurals.tracking_episode_count, count, count)

    /** The one line a closed bar carries: the next episode, the start date, or that it is done. */
    private fun detailOf(context: Context, season: TrackSeason, now: Long): String? {
        val nextAir = season.nextAirAt
        if (nextAir != null && upcoming(nextAir, now)) {
            val bits = mutableListOf<String>()
            val total = season.total
            val nextEpisode = season.nextEpisode
            if (nextEpisode != null && total != null) {
                bits += context.getString(R.string.gold_episode_of, nextEpisode, total)
            }
            bits += dateOf(nextAir)
            countdown(context, nextAir, now, season.dateOnly)?.let { bits += it }
            return bits.joinToString(" · ")
        }
        val starts = season.startsAt
        if (starts != null && upcoming(starts, now)) {
            // A start date is a day on every source: whole days, whatever the season's next date says.
            return context.getString(R.string.gold_starts, dateOf(starts)) +
                    " · " + countdown(context, starts, now, true).orEmpty()
        }
        if (season.finished) return context.getString(R.string.gold_finished)
        val released = season.released
        return if (released != null) context.resources.getQuantityString(
            R.plurals.tracking_episodes_released, released, released
        ) else null
    }

    /** What tapping the bar adds: the dates the site does publish, and which site they came from. */
    private fun factsOf(
        context: Context,
        season: TrackSeason,
        now: Long,
        site: String,
    ): List<String> {
        val facts = mutableListOf<String>()
        season.firstAirAt?.let { facts += context.getString(R.string.tracking_first_episode, dateOf(it)) }
        val total = season.total
        val released = season.released
        if (total != null && released != null && total > released) {
            val left = total - released
            facts += context.resources.getQuantityString(R.plurals.tracking_remaining, left, left)
        }
        if (!season.finished && season.nextAirAt == null && season.startsAt == null) {
            facts += context.getString(R.string.tracking_no_next_known, site)
        }
        return facts
    }

    /**
     * Days and hours under a week, whole days after it. Each part is written with the count the
     * language needs: three days is not "3 يوم", and under an hour is not "0 يوم".
     */
    fun countdown(context: Context, target: Long, now: Long, dateOnly: Boolean = false): String? {
        val diff = target - now
        if (diff <= 0) return null
        // A site that publishes dates and no times never said an hour: counting to its midnight read
        // «in 7 hours» the evening before, a precision the site does not have. Whole days only.
        if (dateOnly) {
            val whole = ((diff + 86_400_000L - 1) / 86_400_000L).toInt()
            return context.resources.getQuantityString(R.plurals.gold_days, whole, whole)
        }
        val days = TimeUnit.MILLISECONDS.toDays(diff).toInt()
        val hours = (TimeUnit.MILLISECONDS.toHours(diff) - days * 24L).toInt()
        val parts = mutableListOf<String>()
        if (days > 0) {
            parts += context.resources.getQuantityString(R.plurals.gold_days, days, days)
        }
        // A season a month away reads in days, not in days and hours.
        if (hours > 0 && days < 7) {
            parts += context.resources.getQuantityString(R.plurals.gold_hours, hours, hours)
        }
        if (parts.isEmpty()) return context.getString(R.string.gold_in_less_than_hour)
        return context.getString(R.string.gold_in_prefix, parts.joinToString(context.getString(R.string.gold_and)))
    }

    /** Day and date, because a date alone does not say whether it is this Sunday or the next. */
    fun dateOf(millis: Long): String =
        SimpleDateFormat("EEEE d MMMM yyyy", Locale.getDefault()).format(Date(millis))

    private fun line(context: Context, text: String, color: Int, size: Float): TextView {
        val view = TextView(context)
        view.text = text
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        view.setTextColor(color)
        view.setPadding(0, dp(context, 2), 0, 0)
        return view
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun textColor(context: Context): Int {
        val value = TypedValue()
        if (!context.theme.resolveAttribute(R.attr.textColor, value, true)) return Color.WHITE
        return if (value.resourceId != 0) context.resources.getColor(value.resourceId) else value.data
    }
}
