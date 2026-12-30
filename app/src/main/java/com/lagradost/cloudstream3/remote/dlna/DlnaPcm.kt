package com.lagradost.cloudstream3.remote.dlna

/**
 * The level itself, in the one place the sound is a number.
 *
 * The codec hands back samples as two-byte little-endian integers, one after another for each
 * channel. A level is a multiplication on each of them, and a sample that would go past the end of
 * the range stops at the end instead of wrapping round - a wrap is a click, and a click is worse
 * than a quiet frame.
 */
object DlnaPcm {

    /** [pcm] with every sample multiplied by [level], held to the range a sample has. */
    fun apply(pcm: ByteArray, level: Float): ByteArray {
        val out = pcm.copyOf()
        if (level == 1f) return out
        var at = 0
        while (at + 1 < out.size) {
            val low = out[at].toInt() and 0xFF
            val high = out[at + 1].toInt()
            val sample = (high shl 8) or low
            val scaled = (sample * level).toInt().coerceIn(-32768, 32767)
            out[at] = (scaled and 0xFF).toByte()
            out[at + 1] = ((scaled shr 8) and 0xFF).toByte()
            at += 2
        }
        return out
    }

    /** True when [level] leaves the sound as it is. */
    fun isUnity(level: Float): Boolean = level >= 0.999f && level <= 1.001f
}
