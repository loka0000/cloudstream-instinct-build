package com.lagradost.cloudstream3.ui.player

import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether a player is on screen right now, which the network layer has to be able to ask.
 *
 * A challenge window is never worth opening over playback: a media read is not a page a window can
 * help, and an HLS playlist carries no Range header to protect it, so a challenged manifest held
 * the player's loader for the whole give-up and then threw.
 *
 * The player is a fragment - GeneratorPlayer and FullScreenPlayer, inside MainActivity or inside
 * DownloadedPlayerActivity - so no activity's class name answers this. The fragments count
 * themselves in and out instead, and the count is a number rather than a flag so a fragment that is
 * replaced before its predecessor pauses cannot leave the guard stuck on.
 */
object PlayerPresence {
    private val live = AtomicInteger(0)

    /** True while any player fragment is resumed. */
    val isUp: Boolean get() = live.get() > 0


    internal fun enter() {
        live.incrementAndGet()
    }

    internal fun leave() {
        while (true) {
            val now = live.get()
            if (now <= 0) return
            if (live.compareAndSet(now, now - 1)) return
        }
    }
}
