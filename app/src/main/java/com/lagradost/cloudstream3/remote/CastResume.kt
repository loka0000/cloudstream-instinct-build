package com.lagradost.cloudstream3.remote

import com.lagradost.cloudstream3.utils.DataStoreHelper

/**
 * Where a cast should start, by the same rule the player uses for its own resume: a position near
 * the beginning or near the end starts over, and one past the length of the stream starts over
 * too, so a shorter source cannot make an episode look finished the moment it opens.
 */
object CastResume {
    private const val DISCARD_BELOW_PERCENT = 5L
    private const val DISCARD_ABOVE_PERCENT = 95L

    fun position(stored: DataStoreHelper.PosDur?, streamLength: Long?): Long {
        if (stored == null || stored.duration <= 0L || stored.position <= 0L) return 0L
        if (streamLength != null && streamLength > 0L && stored.position >= streamLength) return 0L
        val percent = stored.position * 100L / stored.duration
        if (percent <= DISCARD_BELOW_PERCENT || percent >= DISCARD_ABOVE_PERCENT) return 0L
        return stored.position
    }
}
