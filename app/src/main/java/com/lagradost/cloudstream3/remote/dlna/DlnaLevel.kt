package com.lagradost.cloudstream3.remote.dlna

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/**
 * The level under the set's own volume, and the length of the episode it is playing.
 *
 * Both are arithmetic that the screen depends on, so both live here where they can be tested
 * without a television: the dB a percentage of the sound means, the percentage a dB means back, and
 * whether a length the set reports is the episode's or a file it is still opening.
 */

/**
 * A percentage of the set's own level as the dB volume that means the same thing.
 *
 * The dB volume is a relative attenuation, never an absolute number: sending the value for 40% as
 * if it were absolute made a set sitting at -30 dB about 22 dB louder.
 */
internal fun dbFor(percent: Int): Int =
    (20.0 * log10(percent.coerceIn(1, 100) / 100.0) * 256.0).toInt()

/** The percentage a dB attenuation means, so the screen can show what the set really holds. */
internal fun percentFor(db: Int): Int =
    (100.0 * 10.0.pow(db / (20.0 * 256.0))).toInt().coerceIn(1, 100)

/**
 * The length to keep, given what the set has been reporting and what it says now.
 *
 * A set still opening the file reports the position so far as the length, and a set playing a
 * stream the phone is making reports how much of the playlist exists. Both are smaller than the
 * episode and both move, which is the total climbing on the bar. A length within five percent of
 * the known one is the episode; anything else is the set talking about a file it has not opened.
 */
internal fun keepDuration(knownMs: Long, reportedMs: Long?): Long? {
    if (reportedMs == null || reportedMs <= 0L) return null
    if (knownMs <= 0L) return reportedMs
    val band = knownMs / 20
    return if (abs(reportedMs - knownMs) <= band) reportedMs else null
}
