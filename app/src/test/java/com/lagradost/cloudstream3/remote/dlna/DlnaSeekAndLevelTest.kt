package com.lagradost.cloudstream3.remote.dlna

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three numbers a cast remote lives on: the seek target the set is sent, the level written
 * under the set's own volume, and the length of the episode it is playing.
 *
 * All three were wrong on his phone in ways a television shows and code does not: a seek target in
 * Arabic-Indic digits, a level that moved the set instead of the sound, and a total that climbed
 * while the episode played.
 */
class DlnaSeekAndLevelTest {

    private val original: Locale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(original)
    }

    @Test
    fun `the seek target is ascii digits even on an arabic phone`() {
        // His phone. `%02d` in the default locale writes ٠١٢٣, which no renderer can parse, so
        // every seek was refused and the bar snapped back.
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))

        val target = DlnaSoap.formatTime(3_723_000L)

        assertEquals("01:02:03", target)
        assertTrue(target.all { it.code < 128 })
    }

    @Test
    fun `the seek target is what the protocol takes`() {
        Locale.setDefault(Locale.ROOT)
        assertEquals("00:00:00", DlnaSoap.formatTime(0L))
        assertEquals("00:00:59", DlnaSoap.formatTime(59_999L))
        assertEquals("02:00:00", DlnaSoap.formatTime(7_200_000L))
        // A negative position is never sent as one.
        assertEquals("00:00:00", DlnaSoap.formatTime(-5_000L))
    }

    @Test
    fun `a time the set does not know is not a position`() {
        assertNull(DlnaSoap.parseTime(null))
        assertNull(DlnaSoap.parseTime(""))
        assertNull(DlnaSoap.parseTime("NOT_IMPLEMENTED"))
        assertNull(DlnaSoap.parseTime("12:34"))
        assertEquals(3_723_000L, DlnaSoap.parseTime("01:02:03"))
    }

    @Test
    fun `half the level is about minus six dB`() {
        // 20 * log10(0.5) * 256 = -1541 in the set's own 1/256 dB units.
        assertEquals(-1541, dbFor(50))
        assertEquals(0, dbFor(100))
        assertTrue(dbFor(1) < dbFor(50))
    }

    @Test
    fun `the level the set holds reads back as the percentage it was set to`() {
        assertEquals(100, percentFor(0))
        assertEquals(50, percentFor(dbFor(50)))
        assertEquals(25, percentFor(dbFor(25)))
    }

    @Test
    fun `a level is never above the level it started from`() {
        // The set's own dB volume, with the level applied as a relative attenuation.
        val reference = -30 * 256
        assertEquals(reference, (reference + dbFor(100)).coerceAtMost(reference))
        assertTrue((reference + dbFor(40)) < reference)
    }

    @Test
    fun `the first length the set reports is the episode's`() {
        assertEquals(1_440_000L, keepDuration(0L, 1_440_000L))
    }

    @Test
    fun `a length that is really the position so far is not taken`() {
        // A set still opening the file reports the position as the length; taking it made the
        // total climb on the bar while the episode played.
        assertNull(keepDuration(1_440_000L, 20_000L))
        assertNull(keepDuration(1_440_000L, 90_000L))
    }

    @Test
    fun `a length within the band is the episode and is kept`() {
        assertEquals(1_450_000L, keepDuration(1_440_000L, 1_450_000L))
        assertEquals(1_430_000L, keepDuration(1_440_000L, 1_430_000L))
    }

    @Test
    fun `a set that says nothing about the length keeps the one we have`() {
        assertNull(keepDuration(1_440_000L, null))
        assertNull(keepDuration(1_440_000L, 0L))
    }
}
