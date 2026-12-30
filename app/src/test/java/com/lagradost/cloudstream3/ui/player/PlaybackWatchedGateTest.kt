package com.lagradost.cloudstream3.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackWatchedGateTest {
    @Test
    fun crossesThePointOncePerSession() {
        for (threshold in listOf(90, 95, 100)) {
            val gate = PlaybackWatchedGate()
            val point = threshold * 1_000L
            assertFalse(gate.sample(point - 1_000, 100_000, threshold))
            assertTrue(gate.sample(point, 100_000, threshold))
            assertFalse(gate.sample(point + 1_000, 100_000, threshold))
            gate.discontinuity()
            assertFalse(gate.sample(point - 300, 100_000, threshold))
            assertFalse(gate.sample(point, 100_000, threshold))
        }
    }

    @Test
    fun oneSampleIsNeverACompletion() {
        // A resume position above the point is not a completion on its own.
        assertFalse(PlaybackWatchedGate().sample(96_000, 100_000, 95))
        assertFalse(PlaybackWatchedGate().sample(100_000, 100_000, 95))
    }

    @Test
    fun seekForwardPastThePointDoesNotCount() {
        val gate = PlaybackWatchedGate()
        assertFalse(gate.sample(10_000, 100_000, 95))
        gate.discontinuity() // the seek
        assertFalse(gate.sample(97_000, 100_000, 95))
        assertFalse(gate.sample(98_000, 100_000, 95))
    }

    @Test
    fun resumeAtOrPastThePointCountsWhenPlaybackReachesTheEnd() {
        val gate = PlaybackWatchedGate()
        assertFalse(gate.sample(96_000, 100_000, 95))
        assertFalse(gate.sample(97_000, 100_000, 95))
        assertFalse(gate.sample(98_000, 100_000, 95))
        assertTrue(gate.sample(100_000, 100_000, 95, reachedEnd = true))
        assertFalse(gate.sample(100_000, 100_000, 95, reachedEnd = true))
    }

    @Test
    fun resumePastThePointWithoutTheEndDoesNotCount() {
        val gate = PlaybackWatchedGate()
        assertFalse(gate.sample(96_000, 100_000, 95))
        assertFalse(gate.sample(97_500, 100_000, 95))
        gate.discontinuity()
        assertFalse(gate.sample(98_000, 100_000, 95))
    }

    @Test
    fun aSessionThatStartsBelowThePointStillCrossesAtTheEnd() {
        val gate = PlaybackWatchedGate()
        assertFalse(gate.sample(20_000, 100_000, 95))
        assertTrue(gate.sample(100_000, 100_000, 95, reachedEnd = true))
    }

    @Test
    fun rejectsUnknownDurationAndDoesNotRoundDown() {
        val gate = PlaybackWatchedGate()
        assertFalse(gate.sample(94, -1, 95))
        assertFalse(gate.sample(94, 101, 95))
        assertFalse(gate.sample(95, 101, 95))
        assertTrue(gate.sample(96, 101, 95))
    }
}
