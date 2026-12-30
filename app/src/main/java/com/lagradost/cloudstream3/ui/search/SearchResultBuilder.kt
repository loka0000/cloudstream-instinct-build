package com.lagradost.cloudstream3.ui.search

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.view.isVisible
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LiveSearchResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.metaproviders.ComingSoonCard
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.fixVisual
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.FeatureFlags
import com.lagradost.cloudstream3.utils.SeriesStats
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.getImageFromDrawable

object SearchResultBuilder {
    /**
     * The size the layout gave a badge, remembered on the view itself.
     *
     * The fit shrinks the numbers; without this the next bind shrank the already shrunk size, so a
     * poster that needed it once stayed small and every later poster on that view holder inherited
     * it, through the shared pool as well.
     */
    private fun baseBadgeSize(badge: android.widget.TextView): Float {
        val key = R.id.badge_row
        (badge.getTag(key) as? Float)?.let { return it }
        val size = badge.textSize
        badge.setTag(key, size)
        return size
    }

    /** The size the layout gave the quality note, remembered on the view itself. */
    private fun baseNoteSize(note: android.widget.TextView): Float {
        val key = R.id.text_quality
        (note.getTag(key) as? Float)?.let { return it }
        val size = note.textSize
        note.setTag(key, size)
        return size
    }

    /**
     * The room the layout gave the title at its end, remembered on the view itself. The two compact
     * layouts give it none, so a fixed value put a gap there that the layout never asked for.
     *
     * Called first thing in [bind], before the note branch can set that padding, so what is stored
     * is the layout's own value and not a gap this code put there on an earlier bind.
     */
    private fun baseTitleEndPadding(title: android.widget.TextView): Int {
        val key = R.id.imageText
        (title.getTag(key) as? Int)?.let { return it }
        val padding = title.paddingEnd
        title.setTag(key, padding)
        return padding
    }

    /** Fits the two numbers into the poster, from the size the layout gave them. */
    private fun fitBadgeRow(
        row: android.view.View,
        unwatched: android.widget.TextView?,
        downloaded: android.widget.TextView?,
        poster: android.view.View?,
        column: android.view.View?,
        showUnwatched: Boolean,
        showDownloaded: Boolean,
    ) {
        val density = row.resources.displayMetrics.density
        // Back to the layout's own size before measuring, so this is never a shrink of a shrink.
        listOf(unwatched, downloaded).forEach { badge ->
            badge?.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                baseBadgeSize(badge)
            )
        }
        // Both widths are read now rather than carried in from the bind: on a first bind of a fresh
        // holder every one of them is 0, and a captured 0 for the column is what fitted the numbers
        // to the whole card and ran them under the dub, sub and rating column.
        val cardWidth = poster?.takeIf { it.width > 0 }?.width ?: 0
        // The column is drawn at the card's end edge and the numbers at its start edge, so it is only
        // in their way when both land on the same side. In Arabic the row is at the right and the
        // column at the left, and reserving it there took away room the numbers had.
        val columnWidth = column?.takeIf { it.width > 0 }?.width ?: 0
        val reserved = PosterBadgeLayout.badgeReserved(
            columnWidth,
            rtl = row.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        )
        val available = PosterBadgeLayout.badgeAvailable(cardWidth, density, reserved)
        val unspecified = android.view.View.MeasureSpec.makeMeasureSpec(
            0,
            android.view.View.MeasureSpec.UNSPECIFIED
        )
        unwatched?.isVisible = showUnwatched
        downloaded?.isVisible = showDownloaded
        row.measure(unspecified, unspecified)
        val bothWidth = row.measuredWidth
        // The episodes-left number on its own, measured rather than derived: when the two do not
        // fit even at the floor, this is the one that stays.
        val unwatchedWidth = unwatched?.let { badge ->
            badge.measure(unspecified, unspecified)
            badge.measuredWidth +
                    ((badge.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart
                            ?: 0)
        } ?: 0
        // 4dp of child margins plus 20dp of pill padding: those stay at full size when the text
        // shrinks, so they are not part of what the fit may divide by.
        val fixedBadgeWidth = (24 * density).toInt()
        val fit = PosterBadgeLayout.badgeFit(
            available = available,
            bothWidth = bothWidth,
            unwatchedWidth = unwatchedWidth,
            hasUnwatched = showUnwatched,
            fixedWidth = fixedBadgeWidth,
        )
        if (fit.hideAll) {
            // Nothing fits between the card's edge and the column: showing something unreadable is
            // worse than showing nothing, which is the same rule the note follows.
            row.isVisible = false
            return
        }
        if (fit.dropDownloaded) downloaded?.isVisible = false
        if (fit.scale < 1f) {
            listOf(unwatched, downloaded).forEach { badge ->
                if (badge != null && badge.isVisible) {
                    badge.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_PX,
                        baseBadgeSize(badge) * fit.scale
                    )
                }
            }
        }
    }

    /**
     * Fits the quality note into the poster and gives the title its room.
     *
     * Called at bind and again from the same layout listener the badge row uses, so a fresh holder
     * and a recycled one end up with the same note: the card has no width at bind time, and the fit
     * is against the layouts' own 114dp poster until the real one is known.
     */
    private fun fitNote(
        note: android.widget.TextView,
        title: android.widget.TextView?,
        poster: android.view.View?,
        density: Float,
        showNote: Boolean,
    ) {
        val cardWidth = poster?.width ?: 0
        // Back to the size the layout gave it, so a shrink never compounds the way the badge size
        // did.
        note.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_PX,
            baseNoteSize(note)
        )
        note.isVisible = showNote
        if (showNote) {
            // Measured here, not in a post: a post lands after the frame that drew the card, so
            // every newly bound poster flashed the note over its title first.
            val unspecifiedNote = android.view.View.MeasureSpec.makeMeasureSpec(
                0,
                android.view.View.MeasureSpec.UNSPECIFIED
            )
            note.measure(unspecifiedNote, unspecifiedNote)
            // Capped so a long label at a large font scale cannot take the whole title. He does not
            // accept a label cut off with an ellipsis, so the note shrinks to fit, and when even
            // that cannot fit it whole it is hidden instead of being truncated.
            val cap = PosterBadgeLayout.noteCap(cardWidth, density)
            val noteScale = PosterBadgeLayout.noteScale(note.measuredWidth, cap)
            if (noteScale == null) {
                note.isVisible = false
            } else if (noteScale < 1f) {
                note.setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX,
                    baseNoteSize(note) * noteScale
                )
                note.measure(unspecifiedNote, unspecifiedNote)
                if (note.measuredWidth > cap) note.isVisible = false
            }
        }
        if (title != null) {
            // The room is only taken where the note is actually drawn over the title: a hidden note
            // kept its padding, so the title was pushed off centre and truncated for a label that
            // was not there.
            val sharesCard = poster != null && isInside(title, poster) && isInside(note, poster)
            val room = if (note.isVisible && sharesCard) {
                PosterBadgeLayout.noteRoom(note.measuredWidth, cardWidth, density)
            } else {
                // Back to the room the layout itself gave the title, so a card that had the note and
                // then lost it does not keep a gap for a label that is not there - and the compact
                // layouts, which give it none, do not grow one.
                baseTitleEndPadding(title)
            }
            title.setPaddingRelative(
                title.paddingStart,
                title.paddingTop,
                room,
                title.paddingBottom
            )
        }
    }

    /** Whether [child] sits anywhere under [host] in the view tree. */
    private fun isInside(child: android.view.View, host: android.view.View): Boolean {
        var parent: android.view.ViewParent? = child.parent
        while (parent != null) {
            if (parent === host) return true
            parent = (parent as? android.view.View)?.parent
        }
        return false
    }

    /**
     * The quality a title states, or null when it states none.
     *
     * His item: an extension usually leaves the card's quality field empty and writes the quality
     * into the name - "Film 2024 CAM", "Film HDTS", "Film 1080p HQ" - so the poster showed nothing
     * while the name on the same card said it. Only what the title itself says is used: no year, no
     * site, no language and no guess fills this in, and a title that names nothing leaves the
     * poster as it was. The order matters - "hdcam" is not "cam", and "camrip" is not "cam".
     */
    private val qualityInName: List<Pair<Regex, SearchQuality>> = listOf(
        Regex("\\bhdcam\\b|\\bhd-cam\\b", RegexOption.IGNORE_CASE) to SearchQuality.HdCam,
        Regex("\\bcamrip\\b|\\bcam-rip\\b", RegexOption.IGNORE_CASE) to SearchQuality.CamRip,
        Regex("\\bwebrip\\b|\\bweb-rip\\b", RegexOption.IGNORE_CASE) to SearchQuality.WebRip,
        Regex("\\bbluray\\b|\\bblu-ray\\b|\\bbdrip\\b|\\bbrrip\\b", RegexOption.IGNORE_CASE)
            to SearchQuality.BlueRay,
        Regex("\\bdvdrip\\b|\\bdvd-rip\\b|\\bdvd\\b", RegexOption.IGNORE_CASE) to SearchQuality.DVD,
        Regex("\\bhdts\\b|\\bhd-ts\\b", RegexOption.IGNORE_CASE) to SearchQuality.Telesync,
        Regex("\\bts\\b", RegexOption.IGNORE_CASE) to SearchQuality.Telesync,
        Regex("\\btelecine\\b|\\bhd-?tc\\b", RegexOption.IGNORE_CASE) to SearchQuality.Telecine,
        Regex("\\bworkprint\\b", RegexOption.IGNORE_CASE) to SearchQuality.WorkPrint,
        Regex("\\buhd\\b", RegexOption.IGNORE_CASE) to SearchQuality.UHD,
        Regex("\\b4k\\b", RegexOption.IGNORE_CASE) to SearchQuality.FourK,
        Regex("\\bhdr\\b", RegexOption.IGNORE_CASE) to SearchQuality.HDR,
        Regex("\\bsdr\\b", RegexOption.IGNORE_CASE) to SearchQuality.SDR,
        Regex("\\bhq\\b|\\bhigh quality\\b", RegexOption.IGNORE_CASE) to SearchQuality.HQ,
        Regex("\\bcam\\b", RegexOption.IGNORE_CASE) to SearchQuality.Cam,
        Regex("\\bsd\\b", RegexOption.IGNORE_CASE) to SearchQuality.SD,
        Regex("\\bhd\\b", RegexOption.IGNORE_CASE) to SearchQuality.HD,
        // Arabic: only as a word of its own, because "كام" sits inside "كامل" and "كاميرا".
        Regex("(^|[\\s\\-_.\\[\\]()])كام(\\s|$|[\\-_.\\[\\]()])") to SearchQuality.Cam
    )

    private fun qualityFromName(name: String?): SearchQuality? {
        val text = name?.trim()
        if (text.isNullOrEmpty()) return null
        return qualityInName.firstOrNull { it.first.containsMatchIn(text) }?.second
    }

    private val showCache: MutableMap<String, Boolean> = mutableMapOf()

    fun updateCache(context: Context?) {
        if (context == null) return
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)

        for (k in context.resources.getStringArray(R.array.poster_ui_options_values)) {
            showCache[k] = settingsManager.getBoolean(k, showCache[k] ?: true)
        }
    }

    @SuppressLint("StringFormatInvalid")
    fun bind(
        clickCallback: (SearchClickCallback) -> Unit,
        card: SearchResponse,
        position: Int,
        itemView: View,
        nextFocusUp: Int? = null,
        nextFocusDown: Int? = null,
        colorCallback: ((Palette) -> Unit)? = null
    ) {
        val cardView: ImageView = itemView.findViewById(R.id.imageView)
        val cardText: TextView? = itemView.findViewById(R.id.imageText)
        // Taken here, before anything below sets the title's end padding: the note branch writes it
        // on the very first bind, so a value captured later would record the note's gap as the
        // layout's own and keep it for the life of the holder.
        cardText?.let { baseTitleEndPadding(it) }

        val textIsDub: TextView? = itemView.findViewById(R.id.text_is_dub)
        val textIsSub: TextView? = itemView.findViewById(R.id.text_is_sub)
        val textFlag: TextView? = itemView.findViewById(R.id.text_flag)
        val rating: TextView? = itemView.findViewById(R.id.text_rating)

        val textQuality: TextView? = itemView.findViewById(R.id.text_quality)
        val shadow: View? = itemView.findViewById(R.id.title_shadow)

        val bg: CardView = itemView.findViewById(R.id.background_card)

        val bar: ProgressBar? = itemView.findViewById(R.id.watchProgress)
        val playImg: ImageView? = itemView.findViewById(R.id.search_item_download_play)
        val episodeText: TextView? = itemView.findViewById(R.id.episode_text)

        // Do logic

        bar?.isVisible = false
        playImg?.isVisible = false
        textIsDub?.isVisible = false
        textIsSub?.isVisible = false
        textFlag?.isVisible = false
        rating?.isVisible = false
        episodeText?.isVisible = false

        val showSub = showCache[textIsDub?.context?.getString(R.string.show_sub_key)] ?: false
        val showDub = showCache[textIsDub?.context?.getString(R.string.show_dub_key)] ?: false
        val showTitle = showCache[cardText?.context?.getString(R.string.show_title_key)] ?: false
        val showEpisodeText = showCache[cardText?.context?.getString(R.string.show_episode_text_key)] ?: false
        val showHd = showCache[textQuality?.context?.getString(R.string.show_hd_key)] ?: false
        val showRatingView =
            showCache[textQuality?.context?.getString(R.string.show_rating_key)] ?: false
        if (card is SyncAPI.LibraryItem) {
            val ratingText = card.personalRating?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        } else if (showRatingView) {
            val ratingText = card.score?.toStringNull(0.1, 10, 1)
            val showRating = !ratingText.isNullOrBlank()
            rating?.isVisible = showRating
            if (showRating) {
                rating?.text = ratingText
            }
        }

        shadow?.isVisible = showTitle

        // The card's own quality field first, and the title only when that is empty: an extension
        // that states the quality in its data is right about it, and one that states it in the name
        // ("... 2024 CAM", "... HDTS") is the case his item is about.
        // A «قريبًا» card carries the day it comes out, and that is drawn in the same small pill
        // the quality label uses. It takes the pill over from the quality: a title that is not out
        // yet has no quality to speak of, and the date is what its row promises.
        val comingSoonDate = (card as? ComingSoonCard)?.dateText
        val qualityRes = when (card.quality ?: qualityFromName(card.name)) {
            SearchQuality.BlueRay -> R.string.quality_blueray
            SearchQuality.Cam -> R.string.quality_cam
            SearchQuality.CamRip -> R.string.quality_cam_rip
            SearchQuality.DVD -> R.string.quality_dvd
            SearchQuality.HD -> R.string.quality_hd
            SearchQuality.HQ -> R.string.quality_hq
            SearchQuality.HdCam -> R.string.quality_cam_hd
            SearchQuality.Telecine -> R.string.quality_tc
            SearchQuality.Telesync -> R.string.quality_ts
            SearchQuality.WorkPrint -> R.string.quality_workprint
            SearchQuality.SD -> R.string.quality_sd
            SearchQuality.FourK -> R.string.quality_4k
            SearchQuality.UHD -> R.string.quality_uhd
            SearchQuality.SDR -> R.string.quality_sdr
            SearchQuality.HDR -> R.string.quality_hdr
            SearchQuality.WebRip -> R.string.quality_webrip
            null -> null
        }
        when {
            !comingSoonDate.isNullOrBlank() -> {
                textQuality?.text = comingSoonDate
                textQuality?.isVisible = true
            }

            qualityRes != null -> {
                textQuality?.setText(qualityRes)
                // Item 18: the quality shows on every poster that has one, and the feature switch
                // owns it: off means off even when the poster's own "show hd" option is on.
                textQuality?.isVisible = showHd && FeatureFlags.isOn(FeatureFlags.POSTER_QUALITY)
            }

            else -> textQuality?.isVisible = false
        }

        // Item 17: how many episodes there are, and how many are downloaded, on the poster itself.
        // The first number is the series' own episode count, and with "hide watched" on it is what
        // is left to watch, so the poster agrees with the page he opens and with that switch.
        val badgeRow: View? = itemView.findViewById(R.id.badge_row)
        val badgeUnwatched: TextView? = itemView.findViewById(R.id.badge_unwatched)
        val badgeDownloaded: TextView? = itemView.findViewById(R.id.badge_downloaded)
        // The stats belong to the series, not to the row. On a continue-watching card the id is
        // the episode's and the series is parentId, and SeriesStats is stored under the series, so
        // keying on the id missed on that row every single time.
        // A tracker's library item has no internal id, only the tracker's own: the stored library
        // entry that carries both is what resolves it, and an item nothing matches shows no number.
        val trackerItem = card as? com.lagradost.cloudstream3.syncproviders.SyncAPI.LibraryItem
        val seriesId = (card as? DataStoreHelper.ResumeWatchingResult)?.parentId
            ?: card.id
            ?: trackerItem?.let { SeriesStats.idForTracker(it.apiName, it.syncId) }
            // A site's search result carries no internal id, so every card in the search grid
            // resolved to nothing and drew no numbers even for a series he already had. The
            // stored library entry for the same page carries the id.
            ?: SeriesStats.idForUrl(card.url)
        val totalEpisodes =
            if (FeatureFlags.isOn(FeatureFlags.POSTER_UNWATCHED)) SeriesStats.posterCount(seriesId) else null
        val downloaded =
            if (FeatureFlags.isOn(FeatureFlags.POSTER_DOWNLOADED)) SeriesStats.downloadedCount(seriesId) else 0
        badgeUnwatched?.apply {
            // Hidden, not zero, for a series the app has no total for.
            val label = PosterBadgeLayout.episodeBadgeText(totalEpisodes)
            isVisible = label != null
            if (label != null) text = label
        }
        badgeDownloaded?.apply {
            isVisible = downloaded > 0
            if (isVisible) text = "\u2193 $downloaded"
        }
        // The row is only the two numbers now: the quality label has its own corner, so an empty
        // row would be a strip of nothing across the poster's top-left.
        badgeRow?.isVisible = badgeUnwatched?.isVisible == true ||
                badgeDownloaded?.isVisible == true
        // At a 2.0 font scale two two-digit numbers are wider than a 114dp poster, and the row is
        // wrap_content at the top-left, so the second number was clipped. The row is measured here
        // and both numbers are scaled down together until they fit - always from the size the
        // layout gave them, because scaling the last scaled size compounded on every rebind and
        // spread through the shared view pool.
        val itemRoot = itemView as? android.view.View
        // What the numbers say, not what is currently visible: a fit that hid the downloaded count
        // on a tight card must be able to bring it back when the card has room again.
        val hasTotal = totalEpisodes != null
        val hasDownloaded = downloaded > 0
        // What the note says it should be, not what a previous fit left it as: a note hidden on a
        // fresh holder has to come back when the card turns out to have the room.
        val showNote = textQuality?.isVisible == true
        // The poster card, not the item: in home_result_grid_expanded the item is wrap_content
        // around a 114dp card with a match_parent title, so the item can be wider than the poster
        // the numbers sit on and the fit would think it had room it does not have.
        val posterCard = itemView.findViewById<android.view.View>(R.id.background_card) ?: itemRoot
        // The dub, sub and rating column is drawn at the card's end edge. The numbers are at its
        // start edge, so the column is only their limit on the side it is drawn on; the fit decides
        // that from the layout direction, because in Arabic the two swap ends. Its width is read
        // inside the fit, not carried in from the bind: on the first bind of a fresh holder it is
        // still 0, and a zero reserved is what ran the numbers under that column.
        val statsColumn = (itemView.findViewById<android.view.View>(R.id.text_is_dub)?.parent
                as? android.view.View)
            ?: (itemView.findViewById<android.view.View>(R.id.text_rating)?.parent
                    as? android.view.View)
        badgeRow?.let { row ->
            // Back to the layout's own size even when the row is hidden: a row hidden on a tight
            // card kept the last shrink and showed it again the moment it came back.
            listOf(badgeUnwatched, badgeDownloaded).forEach { badge ->
                badge?.setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX,
                    baseBadgeSize(badge)
                )
            }
            if (row.isVisible) {
                fitBadgeRow(
                    row,
                    badgeUnwatched,
                    badgeDownloaded,
                    posterCard,
                    statsColumn,
                    showUnwatched = hasTotal,
                    showDownloaded = hasDownloaded
                )
            }
        }

        // A bind can run before the card has a width, and a recycled item view can still carry the
        // width of an older poster size. The fit is redone on the next layout and the listener
        // removes itself, so nothing is shrunk or clipped on a guess.
        //
        // Registered whether or not the numbers are there: a poster with a note and no numbers used
        // to keep the first bind's guess at its cap, because this listener lived inside the badge
        // row's own gate, and on the library and search grids - where the card is wider than the
        // 114dp home poster - a long label was shrunk or hidden on a fresh holder and drawn at full
        // size on a recycled one.
        if (itemRoot != null) {
            // One listener per item view, not one per bind: a rebind that changed nothing left the
            // old listener in place, so several piled up on a recycled view and each fired later
            // with its own stale widths.
            (itemRoot.getTag(R.id.badge_row) as? android.view.View.OnLayoutChangeListener)
                ?.let { itemRoot.removeOnLayoutChangeListener(it) }
            val fitListener = object : android.view.View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: android.view.View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                ) {
                    v.removeOnLayoutChangeListener(this)
                    v.setTag(R.id.badge_row, null)
                    badgeRow?.let { row ->
                        if (row.isVisible) {
                            fitBadgeRow(
                                row,
                                badgeUnwatched,
                                badgeDownloaded,
                                posterCard,
                                statsColumn,
                                showUnwatched = hasTotal,
                                showDownloaded = hasDownloaded
                            )
                        }
                    }
                    textQuality?.let { note ->
                        fitNote(
                            note,
                            cardText,
                            posterCard,
                            itemView.resources.displayMetrics.density,
                            showNote
                        )
                    }
                }
            }
            itemRoot.setTag(R.id.badge_row, fitListener)
            itemRoot.addOnLayoutChangeListener(fitListener)
        }

        // The quality note sits in the bottom-end corner the title runs into - but only where the
        // title is inside the same card. In the expanded layouts the title is a sibling below the
        // poster, so padding it by the note's width just pushed every titled poster off centre.
        // The note itself is capped and hidden in every layout: in the expanded ones a long label at
        // a big font scale wrapped to two lines over the poster, because this block used to run
        // only where the note and the title shared a card.
        textQuality?.let { note ->
            fitNote(
                note,
                cardText,
                posterCard,
                itemView.resources.displayMetrics.density,
                showNote
            )
        }

        cardText?.text = card.name
        cardText?.isVisible = showTitle
        cardView.isVisible = true
        if (!card.posterUrl.isNullOrEmpty()) {
            cardView.loadImage(card.posterUrl, card.posterHeaders) {
                error { getImageFromDrawable(itemView.context, R.drawable.default_cover) }
            }
        } else cardView.loadImage(R.drawable.default_cover)

        fun click(view: View?) {
            clickCallback.invoke(
                SearchClickCallback(
                    if (card is DataStoreHelper.ResumeWatchingResult) SEARCH_ACTION_PLAY_FILE else SEARCH_ACTION_LOAD,
                    view ?: return,
                    position,
                    card
                )
            )
        }

        fun longClick(view: View?) {
            clickCallback.invoke(
                SearchClickCallback(
                    SEARCH_ACTION_SHOW_METADATA,
                    view ?: return,
                    position,
                    card
                )
            )
        }

        fun focus(view: View?, focus: Boolean) {
            if (focus) {
                clickCallback.invoke(
                    SearchClickCallback(
                        SEARCH_ACTION_FOCUSED,
                        view ?: return,
                        position,
                        card
                    )
                )
            }
        }

        bg.isFocusable = false
        bg.isFocusableInTouchMode = false
        if (!isLayout(TV)) {
            bg.setOnClickListener {
                click(it)
            }
            bg.setOnLongClickListener {
                longClick(it)
                return@setOnLongClickListener true
            }
        }
        //
        //
        //

        itemView.setOnClickListener {
            click(it)
        }
        if (nextFocusUp != null) {
            itemView.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            itemView.nextFocusDownId = nextFocusDown
        }

        /*when (nextFocusBehavior) {
            true -> itemView.nextFocusLeftId = bg.id
            false -> itemView.nextFocusRightId = bg.id
            null -> {
                bg.nextFocusRightId = -1
                bg.nextFocusLeftId = -1
            }
        }*/

        /*if (nextFocusUp != null) {
            bg.nextFocusUpId = nextFocusUp
        }

        if (nextFocusDown != null) {
            bg.nextFocusDownId = nextFocusDown
        }

        */

        if (isLayout(TV)) {
            // bg.isFocusable = true
            // bg.isFocusableInTouchMode = true
            // bg.touchscreenBlocksFocus = false
            itemView.isFocusableInTouchMode = true
            itemView.isFocusable = true
        }

        /**/

        itemView.setOnLongClickListener {
            longClick(it)
            return@setOnLongClickListener true
        }

        /*bg.setOnFocusChangeListener { view, b ->
            focus(view, b)
        }*/

        itemView.setOnFocusChangeListener { view, b ->
            focus(view, b)
        }

        when (card) {
            is LiveSearchResponse -> {
                SubtitleHelper.getFlagFromIso(card.lang)?.let { flagEmoji ->
                    textFlag?.apply {
                        isVisible = true
                        text = flagEmoji
                    }
                }
            }

            is DataStoreHelper.ResumeWatchingResult -> {
                val pos = card.watchPos?.fixVisual()
                if (pos != null) {
                    bar?.max = (pos.duration / 1000).toInt()
                    bar?.progress = (pos.position / 1000).toInt()
                    bar?.visibility = View.VISIBLE
                }
                playImg?.visibility = View.VISIBLE
                if (card.type?.isMovieType() == false && showEpisodeText) {
                    episodeText?.context?.getShortSeasonText(card.episode, card.season)?.let {text->
                        episodeText.text = text
                        episodeText.isVisible = true
                    }
                }
            }

            is AnimeSearchResponse -> {
                val dubStatus = card.dubStatus
                if (!dubStatus.isNullOrEmpty()) {
                    if (dubStatus.contains(DubStatus.Dubbed)) {
                        textIsDub?.isVisible = showDub
                    }
                    if (dubStatus.contains(DubStatus.Subbed)) {
                        textIsSub?.isVisible = showSub
                    }
                }

                val dubEpisodes = card.episodes[DubStatus.Dubbed]
                val subEpisodes = card.episodes[DubStatus.Subbed]

                textIsDub?.apply {
                    val dubText = context.getString(R.string.app_dubbed_text)
                    text = if (dubEpisodes != null && dubEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(dubText, dubEpisodes)
                    } else {
                        dubText
                    }
                }

                textIsSub?.apply {
                    val subText = context.getString(R.string.app_subbed_text)
                    text = if (subEpisodes != null && subEpisodes > 0) {
                        context.getString(R.string.app_dub_sub_episode_text_format)
                            .format(subText, subEpisodes)
                    } else {
                        subText
                    }
                }
            }
        }

        // This is the logic for making the rounded corners more round on the top and bottom element
        // a bit dirty to do memory allocation, but it makes it more extensible and is easier to reason about
        // then a large if statement

        // Requires that the ordering here is the same as in the xml
        val boxes = arrayListOf<TextView>()
        for (view in arrayOf(textIsDub, textIsSub, rating)) {
            if (view?.isVisible == true) {
                boxes.add(view)
            }
        }
        if (boxes.size == 1) {
            boxes[0].setBackgroundResource(R.drawable.bg_color_both)
        } else if (boxes.size > 1) {
            boxes[0].setBackgroundResource(R.drawable.bg_color_top)
            for (i in 1 until boxes.size) {
                boxes[i].setBackgroundResource(R.drawable.bg_color_center)
            }
            boxes[boxes.size - 1].setBackgroundResource(R.drawable.bg_color_bottom)
        }
        textIsDub?.apply {
            backgroundTintList = ColorStateList.valueOf(context.colorFromAttribute(R.attr.textColor))
        }
    }
}
