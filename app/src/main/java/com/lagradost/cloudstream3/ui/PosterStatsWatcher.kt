package com.lagradost.cloudstream3.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import com.lagradost.cloudstream3.utils.SeriesStats

/**
 * Rebinds a poster list when the numbers on the posters change.
 *
 * The counts are scanned on a background thread after the first grid is already on screen, so a
 * poster that bound before the scan finished kept its old number until it was scrolled away. An
 * adapter listens only while its list is on screen: a list that is gone is not rebound, and the
 * listener is released with it, because RecyclerView never calls onDetachedFromRecyclerView for a
 * destroyed fragment view and a listener left in the global list held the adapter, its views and
 * its RecyclerView for the life of the process.
 */
class PosterStatsWatcher(private val refresh: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var host: java.lang.ref.WeakReference<View>? = null
    private var started = false

    /**
     * The last change this watcher has acted on, or null before it has looked once.
     *
     * Null rather than -1: the counter starts at 0, so -1 made the first start of every list rebind
     * every visible poster for a change that had not happened - about forty extra binds on home.
     * Main thread only, and everything that touches it now runs there.
     */
    private var seenVersion: Int? = null

    /**
     * The scan calls this from the thread that finished scanning.
     *
     * The whole body is posted, not just the rebind: the attachment check and the version both
     * belong to the main thread, and reading one and writing the other from the scanner's thread
     * was the hazard, not only the rebind that followed.
     */
    private val listener: () -> Unit = {
        handler.post { onStatsChanged() }
    }

    /** A change landed: rebind if the list is on screen. Main thread. */
    private fun onStatsChanged() {
        // A burst of starts in one layout queues one rebind each, and every one after the first has
        // nothing left to do. The version is compared again here, so a change that lands while a
        // rebind is already queued still gets its own.
        if (seenVersion == SeriesStats.version) return
        val view = host?.get()
        if (view == null || view.isAttachedToWindow) {
            val version = SeriesStats.version
            // Recorded only once the rebind has actually run. It used to be advanced first, so a
            // rebind that threw was swallowed with the version already moved on and the change was
            // never tried again.
            if (runCatching { refresh() }.isSuccess) seenVersion = version
        }
        // Off screen: nothing to rebind, and the version stays behind, so the next start rebinds
        // once. A flag here could not work - the adapter removes this listener while the list is
        // gone, so nothing would be left to set it.
    }

    /**
     * Starts listening for [attachedTo], the list this rebinds.
     *
     * The host is the RecyclerView itself, never a row: a row can be bound by a prefetch and never
     * attached, and a guard asking that row skipped the refresh while the list was on screen - the
     * scan's rebind was dropped and nothing asked again, so the poster kept the old number until he
     * scrolled. Only a start that names a view replaces the host; a start from a bind names none.
     */
    /**
     * Records the list and where the counter is, without listening.
     *
     * A bind or a holder attach on a list that is already registered has nothing to add, and a
     * RecyclerView that is handed an adapter but never reaches the screen must not hold a listener
     * and an adapter for the life of the process: only the attach event registers.
     */
    fun note(attachedTo: View? = null) {
        if (attachedTo != null) host = java.lang.ref.WeakReference(attachedTo)
        if (seenVersion == null) seenVersion = SeriesStats.version
    }

    fun start(attachedTo: View? = null) {
        if (attachedTo != null) host = java.lang.ref.WeakReference(attachedTo)
        if (!started) {
            started = true
            SeriesStats.addListener(listener)
        }
        // Compared on every start, not only the first one. Both the bind and the attach call this,
        // and returning early when already started meant a change landing between them was never
        // compared: seenVersion already equalled the version and nothing rebound. The first start
        // only records where the counter is, because a list that is being built reads the numbers
        // it needs as it binds them.
        val version = SeriesStats.version
        if (seenVersion == null) {
            seenVersion = version
        } else if (seenVersion != version) {
            handler.post { onStatsChanged() }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        SeriesStats.removeListener(listener)
    }
}
