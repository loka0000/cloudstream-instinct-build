package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.ui.player.PlayerButtonStrip.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two things he asked of the strip, and nothing else: a button he hid stays hidden after a
 * restart, and a button the player gains in a later build still shows.
 *
 * What is stored is the set of buttons he took out, so these two are the whole contract: the hidden
 * ones must not come back, and the ones the store has never heard of must not be hidden by it.
 */
class PlayerButtonStripTest {

    @Test
    fun `a button he hid stays hidden after a restart`() {
        // What a restart does: the hidden set is written to the preference and read back.
        val stored = PlayerButtonStrip.encode(listOf(Button.SPEED, Button.TRANSLATE))
        val strip = PlayerButtonStrip.decode(stored)

        assertFalse(strip.contains(Button.SPEED))
        assertFalse(strip.contains(Button.TRANSLATE))
        assertEquals(Button.entries.size - 2, strip.size)
    }

    @Test
    fun `a button the player gains later still shows`() {
        // A choice saved before the player had this button: the store cannot name it, so the strip
        // must not hide it.
        val storedBeforeItExisted =
            Button.entries.dropLast(1).map { it.key }.joinToString(",")
        val strip = PlayerButtonStrip.decode(storedBeforeItExisted)

        assertTrue(strip.contains(Button.entries.last()))
    }
}
