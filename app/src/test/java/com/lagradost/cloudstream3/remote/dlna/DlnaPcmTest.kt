package com.lagradost.cloudstream3.remote.dlna

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The level on the samples themselves.
 *
 * A wrong level here is either silence, a click, or a clip, and all three are heard. The samples
 * are two bytes each and little-endian, so the low byte comes first - getting that order wrong
 * turns quiet sound into noise.
 */
class DlnaPcmTest {

    private fun samples(vararg values: Int): ByteArray {
        val out = ByteArray(values.size * 2)
        values.forEachIndexed { index, value ->
            out[index * 2] = (value and 0xFF).toByte()
            out[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun read(bytes: ByteArray): IntArray {
        val out = IntArray(bytes.size / 2)
        for (index in out.indices) {
            val low = bytes[index * 2].toInt() and 0xFF
            val high = bytes[index * 2 + 1].toInt()
            out[index] = (high shl 8) or low
        }
        return out
    }

    @Test
    fun `half the level is half every sample`() {
        val out = DlnaPcm.apply(samples(1000, -1000, 32767, -32768), 0.5f)
        assertArrayEquals(intArrayOf(500, -500, 16383, -16384), read(out))
    }

    @Test
    fun `a level of one leaves the sound exactly as it was`() {
        val source = samples(1234, -4321, 0, 32767)
        assertArrayEquals(source, DlnaPcm.apply(source, 1f))
    }

    @Test
    fun `a louder level stops at the end of the range instead of wrapping`() {
        val out = DlnaPcm.apply(samples(20000, -20000, 100), 2f)
        val values = read(out)
        assertEquals(32767, values[0])
        assertEquals(-32768, values[1])
        assertEquals(200, values[2])
    }

    @Test
    fun `silence stays silence at any level`() {
        val out = DlnaPcm.apply(samples(0, 0, 0, 0), 0.1f)
        assertTrue(read(out).all { it == 0 })
    }

    @Test
    fun `a level that is unity is left alone`() {
        assertTrue(DlnaPcm.isUnity(1f))
        assertTrue(DlnaPcm.isUnity(1.0005f))
        assertTrue(!DlnaPcm.isUnity(0.5f))
        assertTrue(!DlnaPcm.isUnity(1.5f))
    }
}
