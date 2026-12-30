package com.lagradost.cloudstream3.ui.search

/**
 * The arithmetic behind the two things a poster does to fit its own text: the room the quality
 * note takes from the title, and how far the badge numbers shrink to fit the card.
 *
 * Pure functions, so a test can check them without a layout, a view holder or a device. Both were
 * wrong in a way only arithmetic shows: the badge scale compounded because it was applied to the
 * last scaled size, and the note's room was capped without the note itself being capped.
 */
internal object PosterBadgeLayout {
    /** How much of the card's width the note may take from the title, at most. */
    const val NOTE_CAP_FRACTION = 0.45f

    /** The smallest the badge numbers may shrink to. */
    const val MIN_BADGE_SCALE = 0.55f

    /**
     * The room a note takes from the title: its own width, capped, plus the gap after it.
     *
     * The cap is why a long label cannot take the whole title. The note is capped to the same
     * width, so what it loses is ellipsized instead of printed over the title.
     */
    fun noteRoom(noteWidth: Int, cardWidth: Int, density: Float): Int {
        // The gap is the note's own marginEnd in the layouts, so the title's box ends where the
        // note's box begins: 4dp left it one dp inside.
        return noteWidth.coerceAtMost(noteCap(cardWidth, density)) + (5 * density).toInt()
    }

    /**
     * The width the note itself may use, which is the same cap.
     *
     * A card with no width yet falls back to the same 114dp poster [badgeAvailable] uses, so a first
     * bind and a recycled one agree: the 44dp this used to fall back to capped the note at less than
     * half its real room, and a label that fits the real card was hidden on a fresh holder.
     */
    fun noteCap(cardWidth: Int, density: Float): Int {
        val width = if (cardWidth > 0) cardWidth else (114 * density).toInt()
        return (width * NOTE_CAP_FRACTION).toInt()
    }

    /** The smallest a single badge may shrink to once the other number has gone. */
    const val MIN_SINGLE_BADGE_SCALE = 0.35f

    /** The smallest the note may shrink to before it is hidden instead of truncated. */
    const val MIN_NOTE_SCALE = 0.6f

    /**
     * How much of the badge row's room the column at the card's end edge takes.
     *
     * The numbers sit at the card's start edge and the dub, sub and rating column at its end edge,
     * so they are on opposite sides and the column is never in the numbers' way - not in English and
     * not in Arabic, where the row moves to the right and the column to the left. Subtracting the
     * column in Arabic took away room the numbers had, and at a large font scale it shrank or hid
     * numbers that fitted the card.
     */
    fun badgeReserved(columnWidth: Int, rtl: Boolean): Int {
        return if (rtl) 0 else columnWidth
    }

    /** The width the numbers have: the poster, less the row's own insets, less the column at its
     * right edge.
     *
     * A card with no width yet falls back to the 114dp poster the layouts give it, so a first bind
     * is fitted to the real poster size instead of to zero.
     */
    fun badgeAvailable(cardWidth: Int, density: Float, reserved: Int): Int {
        val width = if (cardWidth > 0) cardWidth else (114 * density).toInt()
        return width - (8 * density).toInt() - reserved
    }

    /** What the badge row does with the space it has. */
    data class BadgeFit(
        val scale: Float,
        val dropDownloaded: Boolean,
        /** Nothing fits at all, so the row is not drawn: absent rather than unreadable. */
        val hideAll: Boolean = false,
    )

    /**
     * How far to shrink the two numbers, or whether one of them has to go.
     *
     * At a large font scale the column at the card's right edge can leave less room than the two
     * numbers need even at [MIN_BADGE_SCALE]. Below that the numbers are unreadable anyway, so the
     * downloaded count goes and the episodes-left number keeps the row: it is the one he asked for,
     * and a number that cannot be read is worse than a number that is not there.
     */
    fun badgeFit(
        available: Int,
        bothWidth: Int,
        unwatchedWidth: Int,
        hasUnwatched: Boolean,
        /**
         * The part of those widths that does not shrink with the text: the row's child margins and
         * each pill's own padding. Dividing the whole row by the whole space counted that part as
         * shrinkable, so the row was fitted to a width it could not reach and slid under the
         * column at the card's right edge at any scale below 0.75.
         */
        fixedWidth: Int = 0,
    ): BadgeFit {
        if (bothWidth <= 0 || bothWidth <= available) return BadgeFit(1f, false)
        // No room at all: the column at the card's edge is wider than the card itself, which a long
        // rating or a flag at a 2.0 font scale can do. Leaving the numbers alone here drew both of
        // them at full size under that column, one over the other and neither readable, so the
        // downloaded count goes and what is left is fitted like any other tight case.
        if (available <= 0) return BadgeFit(1f, true, hideAll = true)
        val bothText = (bothWidth - fixedWidth).coerceAtLeast(1)
        val scale = (available - fixedWidth).toFloat() / bothText
        if (scale >= 1f) return BadgeFit(1f, false)
        if (scale >= MIN_BADGE_SCALE) return BadgeFit(scale, false)
        // Nothing to fall back to: when the downloaded count is the only number the poster has,
        // dropping it left the poster showing nothing instead of a number at the floor scale. The
        // floor is not a promise that it fits, though: the room is still checked, and a number that
        // cannot be drawn inside it is absent rather than run under the column at the card's edge.
        if (!hasUnwatched) {
            val alone = (bothWidth - fixedWidth).coerceAtLeast(1)
            val aloneScale = (available - fixedWidth).toFloat() / alone
            if (aloneScale < MIN_BADGE_SCALE) {
                return BadgeFit(MIN_BADGE_SCALE, false, hideAll = true)
            }
            return BadgeFit(aloneScale.coerceAtMost(1f), false)
        }
        // One number is left: it shrinks past the two-number floor, which exists for exactly this,
        // instead of running under the column at 0.55. It is still bounded by the room there is -
        // 0.35 was returned whatever the space, which is the same overrun the two-number path had.
        val singleText = (unwatchedWidth - fixedWidth).coerceAtLeast(1)
        val singleScale = (available - fixedWidth).toFloat() / singleText
        if (singleScale < MIN_SINGLE_BADGE_SCALE) {
            // Not even the floor fits: showing it would run it under the column, so nothing is.
            return BadgeFit(MIN_SINGLE_BADGE_SCALE, true, hideAll = true)
        }
        return BadgeFit(singleScale.coerceAtMost(1f), true)
    }

    /**
     * The episode number a poster shows, or null when it shows none.
     *
     * It is the episode COUNT, not the count he has left: he asked for the number of episodes
     * beside the number of downloaded ones. Null - not a zero and not a dash - for a series the app
     * has no total for, which is the only case where the badge is absent.
     */
    fun episodeBadgeText(total: Int?): String? {
        val count = total ?: return null
        if (count <= 0) return null
        return "\u25B6 $count"
    }

    /**
     * How far to shrink a note so it fits [cap], or null when it cannot fit even at the floor.
     *
     * Null is the signal to hide it: a label cut off with an ellipsis is not acceptable, so a note
     * that cannot fit whole is not drawn at all.
     */
    fun noteScale(noteWidth: Int, cap: Int): Float? {
        if (cap <= 0 || noteWidth <= 0 || noteWidth <= cap) return 1f
        val scale = cap.toFloat() / noteWidth.toFloat()
        return if (scale >= MIN_NOTE_SCALE) scale else null
    }
}
