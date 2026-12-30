package com.lagradost.cloudstream3.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The launch pass's window lifecycle, tested without an activity or a dialog.
 *
 * Both defects here were in the pass: a window that gave up ended the windows for every later site
 * of the pass, so only the first challenge ever appeared, and a window kept for the whole batch
 * blocked the activity behind it.
 */
class ChallengeWindowPolicyTest {
    @Test
    fun `a site gets a window unless he is watching, closed one himself, or one is already up`() {
        assertTrue(ChallengeWindowPolicy.shouldOpen(watching = false, userClosed = false, windowOpen = false))
        // The pass runs for minutes after launch: a window over playing video is worse than an
        // unsolved host.
        assertFalse(ChallengeWindowPolicy.shouldOpen(watching = true, userClosed = false, windowOpen = false))
        // Back on the window means the rest of the pass opens none.
        assertFalse(ChallengeWindowPolicy.shouldOpen(watching = false, userClosed = true, windowOpen = false))
        // One window at a time.
        assertFalse(ChallengeWindowPolicy.shouldOpen(watching = false, userClosed = false, windowOpen = true))
    }

    @Test
    fun `the window goes when the site is done, and stays only while he is watching`() {
        assertTrue(ChallengeWindowPolicy.closesAfterSite(watching = false))
        assertFalse(ChallengeWindowPolicy.closesAfterSite(watching = true))
    }

    @Test
    fun `his own close opens no more windows, and a challenged site still gets one`() {
        // userClosed is his own cancel and nothing else: back or the X on a window he was done
        // with. A give-up does not set it - the pass lets the given-up panel go and remembers its
        // host separately - so a true here always means he closed a window, never that one was
        // left for him to solve.
        assertFalse(
            ChallengeWindowPolicy.shouldOpen(
                watching = false,
                userClosed = true,
                windowOpen = false
            )
        )
        // Before any give-up the next challenged site is opened for: this is the defect that was
        // fixed, where every later site was reported as needing a bypass with no window drawn.
        assertTrue(
            ChallengeWindowPolicy.shouldOpen(
                watching = false,
                userClosed = false,
                windowOpen = false
            )
        )
    }
}
