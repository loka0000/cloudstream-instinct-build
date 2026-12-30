package com.lagradost.cloudstream3.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The poster's own arithmetic, tested without a device.
 *
 * Round six found two defects here: the badge scale was applied to the last scaled size, so it
 * compounded, and the note's room was capped while the note itself was not, so a long label printed
 * over the title's reserved space.
 */
class PosterBadgeLayoutTest {
    @Test
    fun `the badge scale is one when the numbers fit and never below the floor`() {
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false),
            PosterBadgeLayout.badgeFit(available = 106, bothWidth = 90, unwatchedWidth = 46, hasUnwatched = true))
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false),
            PosterBadgeLayout.badgeFit(available = 106, bothWidth = 106, unwatchedWidth = 54, hasUnwatched = true))
        // Two two-digit numbers at a 2.0 font scale: about 104dp against 106dp available.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false),
            PosterBadgeLayout.badgeFit(available = 106, bothWidth = 104, unwatchedWidth = 52, hasUnwatched = true))
        // Three digits would not fit even at the floor, so the downloaded count goes and the
        // episode count keeps the row, fitted to the room there actually is rather than to a fixed
        // floor that may not fit either: 106 of 130.
        val single = PosterBadgeLayout.badgeFit(
            available = 106, bothWidth = 260, unwatchedWidth = 130, hasUnwatched = true
        )
        assertTrue(single.dropDownloaded)
        assertEquals(106f / 130f, single.scale, 0.001f)
        // A row that has not been measured yet is not shrunk on a guess.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false),
            PosterBadgeLayout.badgeFit(available = 106, bothWidth = 0, unwatchedWidth = 0, hasUnwatched = true))
        // No room at all: nothing fits between the card's edge and the column, so the row is not
        // drawn at all - absent rather than unreadable.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, true, hideAll = true),
            PosterBadgeLayout.badgeFit(available = 0, bothWidth = 120, unwatchedWidth = 60, hasUnwatched = true))
    }

    @Test
    fun `the same numbers give the same scale every time, so it cannot compound`() {
        val first = PosterBadgeLayout.badgeFit(available = 100, bothWidth = 200, unwatchedWidth = 100, hasUnwatched = true)
        val second = PosterBadgeLayout.badgeFit(available = 100, bothWidth = 200, unwatchedWidth = 100, hasUnwatched = true)
        assertEquals(first, second)
        // 100 of 200 is under the floor, so the downloaded count goes and the remaining number is
        // fitted on its own: 100 of 100 is its full size.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, true), first)
    }

    @Test
    fun `the note takes its own width plus the gap, and never more than the cap`() {
        val density = 2f
        assertEquals(
            59 + 10,
            PosterBadgeLayout.noteRoom(noteWidth = 59, cardWidth = 228, density = density)
        )
        assertEquals(
            (228 * 0.45f).toInt() + 10,
            PosterBadgeLayout.noteRoom(noteWidth = 400, cardWidth = 228, density = density)
        )
        assertEquals((228 * 0.45f).toInt(), PosterBadgeLayout.noteCap(cardWidth = 228, density = density))
        // A card with no width yet is the layouts' own 114dp poster, the same fallback the badge
        // row uses, so a first bind and a recycled one agree.
        assertEquals(
            (114 * density * 0.45f).toInt(),
            PosterBadgeLayout.noteCap(cardWidth = 0, density = density)
        )
    }

    @Test
    fun `the numbers get the poster less the column at its right edge`() {
        // A 114dp poster at 2x, with the dub, sub and rating column at 70dp of it.
        assertEquals(212, PosterBadgeLayout.badgeAvailable(cardWidth = 228, density = 2f, reserved = 0))
        assertEquals(72, PosterBadgeLayout.badgeAvailable(cardWidth = 228, density = 2f, reserved = 140))
        // A first bind, before the poster has been laid out: the 114dp the layouts give it, not zero.
        assertEquals(212, PosterBadgeLayout.badgeAvailable(cardWidth = 0, density = 2f, reserved = 0))
    }

    @Test
    fun `the column is only reserved on the side it is drawn on`() {
        // English: the numbers at the card's start edge, the column at its end edge, so the column
        // is not theirs to use. Arabic: they swap ends, so nothing of the column is over the row.
        assertEquals(140, PosterBadgeLayout.badgeReserved(columnWidth = 140, rtl = false))
        assertEquals(0, PosterBadgeLayout.badgeReserved(columnWidth = 140, rtl = true))
    }

    @Test
    fun `two numbers that cannot fit even at the floor leave the episodes-left one alone`() {
        // 212dp available, the two numbers at 104dp: they fit, nothing is dropped.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false), PosterBadgeLayout.badgeFit(212, 104, 52, hasUnwatched = true))
        // 72dp available and 208dp of numbers: below the floor, so the downloaded count goes and the
        // episodes-left number is fitted on its own.
        val tight = PosterBadgeLayout.badgeFit(72, 208, 72, hasUnwatched = true)
        assertTrue(tight.dropDownloaded)
        assertEquals(1f, tight.scale, 0.001f)
        // A single number wider than the space still shrinks, past the two-number floor, and only
        // as far as the space allows: 36 of 90.
        val tiny = PosterBadgeLayout.badgeFit(36, 208, 90, hasUnwatched = true)
        assertTrue(tiny.dropDownloaded)
        assertEquals(36f / 90f, tiny.scale, 0.001f)
        // The downloaded count on its own is never dropped - that would leave the poster with no
        // number at all - but it is still bounded by the room there is: 36 of 208 is far under the
        // floor, so nothing is drawn rather than a number run under the column.
        val alone = PosterBadgeLayout.badgeFit(36, 208, 0, hasUnwatched = false)
        assertTrue(alone.hideAll)
        // Where the room does allow it, the single number is fitted to it: 100 of 150.
        val aloneFits = PosterBadgeLayout.badgeFit(100, 150, 0, hasUnwatched = false)
        assertEquals(100f / 150f, aloneFits.scale, 0.001f)
        assertEquals(false, aloneFits.dropDownloaded)
        // Nothing measured yet is left alone rather than guessed at.
        assertEquals(PosterBadgeLayout.BadgeFit(1f, false), PosterBadgeLayout.badgeFit(212, 0, 0, hasUnwatched = true))
        // No room at all - the column at the card's edge is wider than the card - draws nothing.
        assertEquals(
            PosterBadgeLayout.BadgeFit(1f, true, hideAll = true),
            PosterBadgeLayout.badgeFit(0, 104, 52, hasUnwatched = true)
        )
        // A single number wider than the space shrinks past the two-number floor, bounded by what
        // there is: 26 of 56.
        val narrow = PosterBadgeLayout.badgeFit(26, 104, 56, hasUnwatched = true)
        assertTrue(narrow.dropDownloaded)
        assertEquals(26f / 56f, narrow.scale, 0.001f)
        // And when even the floor would not fit, nothing is drawn: 20 of 80 is a quarter, under the
        // 0.35 floor, so it is absent rather than run under the column.
        val impossible = PosterBadgeLayout.badgeFit(20, 104, 80, hasUnwatched = true)
        assertTrue(impossible.hideAll)
    }

    @Test
    fun `a note that cannot fit whole is hidden rather than truncated`() {
        // Fits as it is.
        assertEquals(1f, PosterBadgeLayout.noteScale(noteWidth = 40, cap = 102) ?: -1f, 0.001f)
        // Too wide, but above the floor, so it shrinks to exactly the cap.
        assertEquals(0.6375f, PosterBadgeLayout.noteScale(noteWidth = 160, cap = 102) ?: -1f, 0.001f)
        // 200dp of label against a 102dp cap is 0.51, under the floor: hidden, not truncated.
        assertNull(PosterBadgeLayout.noteScale(noteWidth = 200, cap = 102))
        // No cap to work with is not a reason to hide anything.
        assertEquals(1f, PosterBadgeLayout.noteScale(noteWidth = 400, cap = 0) ?: -1f, 0.001f)
    }
}
