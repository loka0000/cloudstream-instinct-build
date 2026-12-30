package com.lagradost.cloudstream3.network

/**
 * When the launch pass may put a challenge window on screen, and when it takes it away.
 *
 * These were inline conditions in the pass, and both of the review's window defects were in them:
 * a window that gave up ended the windows for every later site of the pass, and a window held for
 * the whole batch blocked the activity behind it. Pure decisions, so a test can call them without
 * an activity, a dialog or a socket.
 */
internal object ChallengeWindowPolicy {
    /**
     * Whether this site gets a window.
     *
     * Never while he is watching video, never after he closed a window himself - the sites left are
     * then his to open one by one - and not when a window is already up for this site.
     */
    fun shouldOpen(watching: Boolean, userClosed: Boolean, windowOpen: Boolean): Boolean =
        !watching && !userClosed && !windowOpen

    /** Whether the window goes as soon as this site is done with it. */
    fun closesAfterSite(watching: Boolean): Boolean = !watching
}
