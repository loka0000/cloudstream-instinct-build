package com.lagradost.cloudstream3.ui.player

/**
 * A completion belongs to forward playback, not a resume position or a seek.
 *
 * A session counts in either of two ways:
 *  - it started below the watched point and crossed it while playing forward;
 *  - it started at or past the watched point, which is where an episode he left near the end sits,
 *    and played through to the end of the file. Without this the position is above the point for
 *    the whole session, nothing ever crosses, and an episode watched to the end stays unwatched.
 *
 * A seek never counts: the caller reports a discontinuity, and the first position after it is a
 * fresh start rather than a forward step.
 */
internal class PlaybackWatchedGate {
    private var previousPosition: Long? = null
    private var startPosition: Long? = null
    private var emitted = false

    fun discontinuity() {
        previousPosition = null
    }

    /**
     * @param reachedEnd the player says playback ran out, so this position is the end of the file
     * even when the last poll landed a moment before it.
     */
    fun sample(
        position: Long,
        duration: Long,
        threshold: Int,
        reachedEnd: Boolean = false,
    ): Boolean {
        if (emitted || duration <= 0L || position < 0L) return false
        val previous = previousPosition
        previousPosition = position
        val start = startPosition ?: position.also { startPosition = it }
        val watchedAt = (duration * threshold.coerceIn(1, 100) + 99) / 100
        val atEnd = reachedEnd || position.isEndOf(duration)

        // Resumed at or past the point: the only thing that can still finish it is the end, and
        // only after this session has been seen to move. One sample on its own is never a
        // completion, which is what keeps a resume or a seek from marking an episode watched.
        if (previous != null && atEnd && start >= watchedAt && position >= watchedAt) {
            emitted = true
            return true
        }
        if (previous == null || previous >= watchedAt || position < watchedAt || position <= previous) return false
        emitted = true
        return true
    }

    private fun Long.isEndOf(duration: Long): Boolean {
        val slack = minOf(END_TOLERANCE_MS, duration / 100)
        return this >= duration - slack
    }

    private companion object {
        const val END_TOLERANCE_MS = 500L
    }
}
