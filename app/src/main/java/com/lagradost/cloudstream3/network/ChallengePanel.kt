package com.lagradost.cloudstream3.network

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import com.lagradost.cloudstream3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/** The cf_clearance value in a store's cookie header, or null when it holds none. */
internal fun clearanceValue(cookieHeader: String?): String? =
    cookieHeader?.split(';')?.mapNotNull { part ->
        val split = part.indexOf('=')
        if (split <= 0) return@mapNotNull null
        part.substring(0, split).trim() to part.substring(split + 1).trim()
    }?.firstOrNull { it.first == CLEARANCE && it.second.isNotEmpty() }?.second

private const val CLEARANCE = "cf_clearance"

/**
 * Decides when a challenge is over. It is over when the clearance in the store is not the one the
 * wait started with, which is the only thing a passed challenge actually leaves behind.
 */
internal class ChallengeWait(
    private val before: String?,
    private val startedAt: Long,
    private val giveUpMs: Long = GIVE_UP_MS,
) {
    enum class State { WAITING, SOLVED, GAVE_UP }

    fun check(cookieHeader: String?, now: Long): State {
        val current = clearanceValue(cookieHeader)
        if (current != null && current != before) return State.SOLVED
        if (now - startedAt >= giveUpMs) return State.GAVE_UP
        return State.WAITING
    }
}

// Shorter than every caller's budget on purpose. The pass allows a site 45s and the interceptor
// 40s, and both start their clock before the window starts its own - loadUrl has to return first -
// so a window that gave up at the same 45s never reached its own give-up line and was torn down
// mid-tap instead. 35s is inside every caller, so the honest "solve it yourself" line is shown
// before anyone closes the window.
internal const val GIVE_UP_MS = 35_000L

/** How long a window left for him may hold the one window slot before it closes itself. */
internal const val GIVE_UP_HOLD_MS = 5 * 60_000L
internal const val POLL_MS = 250L

/**
 * The challenge window: a real dialog, bottom-end, 360dp wide and at most half the screen tall,
 * with a title, one status line and the site's challenge page in a laid-out WebView.
 *
 * It is the window Aniyomi shows, and it exists because the check is not something to fake: the
 * page is drawn for him, and the clearance it leaves in the shared cookie store is what makes the
 * site work afterwards. One window belongs to one site: the caller opens it for the site that
 * answered with a challenge and closes it as soon as that site is done with it.
 *
 * Nothing here is scripted. When the Turnstile box is drawn it gets one real tap at its own place
 * on the page, and no more.
 */
class ChallengePanel private constructor(
    private val dialog: Dialog,
    private val web: WebView,
    private val title: TextView,
    private val status: TextView,
    /**
     * The User-Agent this window is really running with. A clearance is bound to the agent that
     * earned it, and on a fresh install nothing has set the resolver's copy yet, so it is read
     * back from the window itself rather than taken from a field that may still be null.
     */
    val userAgent: String,
) {
    /** Set when he closes the window himself, which ends whatever wait is running. */
    @Volatile
    private var dismissed = false

    /**
     * Set only when he cancelled the window himself - a back press or a tap outside - and never
     * when the system took it away with the activity.
     *
     * The dismiss listener fires for every dismissal, so reading it as "he closed it" ended the
     * windows for every remaining site of the launch after an activity recreation.
     */
    @Volatile
    var closedByUser = false

    /**
     * Set when the automatic attempts are over and the window is his to solve by hand.
     *
     * The caller must leave the window up then: the line it shows offers him the window, and it
     * used to be closed in the same breath, so he never saw it.
     */
    @Volatile
    var gaveUp = false

    /** The host this window is on, so a give-up can be recorded against it. */
    @Volatile
    var hostKey: String? = null

    /** The clearance the current wait started with, so a tap can tell whether it is still needed. */
    @Volatile
    private var before: String? = null

    /** The scheme this window was loaded with, so a clearance saved from it is stored for it. */
    @Volatile
    private var scheme: String = "https"

    /**
     * The exact URL this window was opened for.
     *
     * The wait reads the clearance from it, and the hand-solved save reads it from the same place:
     * a clearance scoped to a sub-path is not visible on the bare host.
     */
    private var pageUrl: String? = null

    /** False once he has closed the window; a batch must not load another site into it. */
    val isOpen: Boolean get() = !dismissed

    /** The page this window is on right now: the redirect target once it has loaded. */
    val currentPage: String? get() = pageUrl

    private val slotReleased = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Gives the one-window slot back, once, whether he closed it or the caller did. */
    private fun release() {
        if (slotReleased.compareAndSet(false, true)) releaseSlot()
    }

    companion object {
        private const val WIDTH_DP = 360

        /**
         * One window at a time in the whole app. The home screen asks every provider at once, so
         * several challenged hosts used to stack several windows, each with its own WebView and a
         * blocked request behind it.
         */
        private val oneAtATime = java.util.concurrent.Semaphore(1)

        private fun releaseSlot() = oneAtATime.release()

        /**
         * The host a window that gave up is up for, so a request to it fails fast instead of
         * waiting twelve seconds for a slot the window he is solving holds.
         */
        @Volatile
        var giveUpHost: String? = null

        /**
         * Whether a challenge window is up at all.
         *
         * The one-window slot is shared with the alerts-page browser sheet, which is no site's
         * challenge window, so a site that could not get a window must not be told a challenge
         * window was open when the thing in the slot was that sheet.
         */
        fun anyOpen(): Boolean = created?.isOpen == true || giveUpHost != null

        /** The panel that exists right now, so an abandoned open can still be closed. */
        @Volatile
        private var created: ChallengePanel? = null

        /** Takes the one-window slot for another window, so one window at a time is true. */
        internal fun takeWindowSlot(): Boolean = oneAtATime.tryAcquire()

        /**
         * A ticket for one release, so a window can give its slot back exactly once.
         *
         * A bare release let a sheet that threw after it was added give the slot back twice, and
         * the semaphore then had a count of two, which let two challenge windows stack.
         */
        internal fun windowSlotTicket(): Runnable {
            val once = java.util.concurrent.atomic.AtomicBoolean(false)
            return Runnable {
                if (once.compareAndSet(false, true)) oneAtATime.release()
            }
        }

        /**
         * Closes a window whose open never finished, and gives its slot back - but only when it is
         * the window the caller opened. Whoever opened it last owns it: an attempt whose own open
         * was refused used to close the pass's window, and the pass then had no window for any
         * further site for the rest of its run.
         */
        fun dismissOrphan(only: ChallengePanel) {
            val panel = created ?: return
            // Only the caller that built this window may clean it up. A null "mine" used to skip
            // this test, so an attempt that never got a window closed the pass's window instead:
            // the pass then saw it dismissed and no later site got one for the rest of the run.
            if (panel !== only) return
            created = null
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                panel.dismissed = true
                runCatching { panel.dialog.dismiss() }
                runCatching { panel.web.destroy() }
                panel.release()
            }
        }

        /**
         * When the box is tapped, counted from the moment the page finished drawing. The box can
         * appear late, and it can move, so every attempt reads its place again.
         */
        private val TAP_ATTEMPTS_MS = longArrayOf(700L, 2_500L, 5_000L)

        /** Opens the panel. Must be called from the main thread. Null when a window is already up. */
        fun open(context: Context, title: String): ChallengePanel? {
            if (!oneAtATime.tryAcquire()) return null
            val panel = runCatching { build(context, title) }.getOrNull()
            if (panel == null) oneAtATime.release()
            return panel
        }

        private fun build(context: Context, title: String): ChallengePanel {
            val density = context.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()

            val header = TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(dp(16), dp(14), dp(16), dp(2))
            }
            val status = TextView(context).apply {
                text = context.getString(R.string.cloudflare_panel_waiting)
                setTextColor(0xFFB3B3B3.toInt())
                textSize = 12f
                setPadding(dp(16), 0, dp(16), dp(10))
            }
            val web = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.javaScriptCanOpenWindowsAutomatically = false
                WebViewResolver.webViewUserAgent?.let { settings.userAgentString = it }
            }
            // A visible way out: the window can be the one telling him to solve it by hand, and
            // then the back gesture must not be the only thing that closes it.
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    header,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(TextView(context).apply {
                    text = "\u2715"
                    textSize = 16f
                    setTextColor(0xFFFFFFFF.toInt())
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    contentDescription = context.getString(R.string.sort_close)
                    isClickable = true
                    isFocusable = true
                    tag = "close"
                })
            }
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(0xF21C1C1C.toInt())
                }
                addView(headerRow)
                addView(status)
                addView(
                    web,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                )
            }

            val dialog = Dialog(context)
            dialog.setContentView(column)
            dialog.setCanceledOnTouchOutside(false)
            val screenHeight = context.resources.displayMetrics.heightPixels
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                // Bottom-end, the corner a phone can reach.
                setGravity(Gravity.BOTTOM or Gravity.END)
                setLayout(dp(WIDTH_DP), screenHeight / 2)
            }
            (headerRow.getChildAt(1) as? TextView)?.setOnClickListener {
                // The X is him closing the window, exactly like back: without this the pass kept
                // opening a fresh window for every later site right after he dismissed one.
                runCatching { created?.closedByUser = true }
                runCatching { dialog.dismiss() }
            }
            val panel = ChallengePanel(dialog, web, header, status, web.settings.userAgentString.orEmpty())
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    // The page the window is actually on, which is not the one it was opened with
                    // when the site redirects to /en/ or a sub-path. The clearance is set on that
                    // page's path, so reading it from the URL we asked for missed it entirely.
                    if (!url.isNullOrBlank()) panel.pageUrl = url
                    panel.scheduleTaps(view, url)
                }
            }
            dialog.setOnCancelListener {
                // His own back press, which is the only thing that may stop the rest of the pass.
                panel.closedByUser = true
            }
            val host = context as? android.app.Activity
            val app = host?.application
            // A dialog attached to an activity that is destroyed is removed without dismiss(), so
            // nothing set dismissed and nothing released the one-window slot: after that no
            // challenge window could open anywhere until the app restarted.
            val lifecycle = if (host == null || app == null) null else
                object : android.app.Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
                    override fun onActivityStarted(a: android.app.Activity) = Unit
                    override fun onActivityResumed(a: android.app.Activity) = Unit
                    override fun onActivityPaused(a: android.app.Activity) = Unit
                    override fun onActivityStopped(a: android.app.Activity) = Unit
                    override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
                    override fun onActivityDestroyed(a: android.app.Activity) {
                        if (a !== host) return
                        runCatching { app?.unregisterActivityLifecycleCallbacks(this) }
                        runCatching { dialog.dismiss() }
                        panel.dismissed = true
                        if (created === panel) created = null
                        panel.release()
                    }
                }
            lifecycle?.let { runCatching { app?.registerActivityLifecycleCallbacks(it) } }
            dialog.setOnDismissListener {
                panel.dismissed = true
                // A window he closed is not the orphan record any more: left there, a later
                // clean-up would dismiss a dead panel.
                if (created === panel) created = null
                // A window that was left for him is the only place a hand-solved clearance is
                // earned, and this is the moment it exists: keep it before the host is forgotten.
                if (panel.gaveUp) {
                    val saved = runCatching { panel.saveEarnedClearance() }.getOrDefault(false)
                    // A give-up host with no clearance behind it stops being managed here: left in
                    // the set, the jar answers for it and the agent interceptor rewrites its
                    // User-Agent for the rest of the session with nothing to show for either.
                    if (!saved) {
                        panel.hostKey?.let { runCatching { CloudflareHosts.unmarkSession(it) } }
                    }
                }
                if (giveUpHost == panel.hostKey) giveUpHost = null
                // Destroyed on every path - close() was the only one that did - and last, after
                // the clearance was read out of the WebView: a destroyed WebView can take an
                // unflushed cookie with it.
                runCatching { web.stopLoading() }
                runCatching { web.destroy() }
                panel.release()
                lifecycle?.let { runCatching { app?.unregisterActivityLifecycleCallbacks(it) } }
            }
            // A window left for him must not sit over a video: the moment a player comes up it
            // goes, and it gives its slot back.
            val playerWatch = object : Runnable {
                override fun run() {
                    if (panel.dismissed) return
                    if (com.lagradost.cloudstream3.ui.player.PlayerPresence.isUp) {
                        runCatching { dialog.dismiss() }
                        return
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this, 500)
                }
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(playerWatch, 500)
            try {
                dialog.show()
            } catch (t: Throwable) {
                // A window that never appeared must not leave its WebView behind, and must not be
                // left in created: a dead panel there was dismissed later and released the
                // one-window slot a second time, so two windows could stack.
                created = null
                // The player watcher was already posted and only stops on this flag: left false, it
                // re-posted itself every 500ms for the life of the process.
                panel.dismissed = true
                // The lifecycle callback is registered before show(), and it releases the slot from
                // its own ticket: left registered, its later release gave the semaphore a second
                // permit and two windows could stack for the rest of the process.
                lifecycle?.let { runCatching { app?.unregisterActivityLifecycleCallbacks(it) } }
                runCatching { web.destroy() }
                throw t
            }
            // Only a window that is really on screen is one an orphan clean-up may close.
            created = panel
            return panel
        }

        private const val TURNSTILE_JS = """
(function(){
  var el = document.querySelector('.cf-turnstile') ||
           document.querySelector('iframe[src*="challenges.cloudflare.com"]');
  if (!el) return '';
  var r = el.getBoundingClientRect();
  if (r.width <= 0 || r.height <= 0) return '';
  return JSON.stringify({x: r.left + r.width / 2, y: r.top + r.height / 2});
})()
"""

        /** One real tap on the Turnstile box, at the box's own place on the page. */
        private fun tapTurnstile(web: WebView) {
            val density = web.resources.displayMetrics.density
            web.evaluateJavascript(TURNSTILE_JS) { result ->
                val payload = runCatching { JSONTokener(result.orEmpty()).nextValue() as? String }
                    .getOrNull()
                if (payload.isNullOrBlank()) return@evaluateJavascript
                val point = runCatching { JSONObject(payload) }.getOrNull()
                    ?: return@evaluateJavascript
                // getBoundingClientRect is already relative to the viewport, so the scroll
                // offset must not be added again: on a scrolled page the tap landed off the box.
                val x = (point.optDouble("x", -1.0) * density).toFloat()
                val y = (point.optDouble("y", -1.0) * density).toFloat()
                if (x < 0f || y < 0f) return@evaluateJavascript
                val down = android.os.SystemClock.uptimeMillis()
                runCatching {
                    web.dispatchTouchEvent(
                        MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
                    )
                    web.dispatchTouchEvent(
                        MotionEvent.obtain(down, down + 80, MotionEvent.ACTION_UP, x, y, 0)
                    )
                }
            }
        }
    }

    /**
     * Keeps the clearance he earned in a window that was left for him, if it changed.
     *
     * Both callers let go of a give-up window, so nothing else ever looks at it: the clearance he
     * solved by hand was never written, the next launch sent none, answered with a challenge and
     * ran the whole give-up wait again. Only a clearance that differs from the one the wait started
     * with is kept - the one that was already there is the one the site just refused, and writing
     * that back is what made the expiry repeat for ever.
     */
    fun saveEarnedClearance(): Boolean {
        val key = hostKey ?: return false
        // The URL the wait itself read from. A clearance scoped to a sub-path is invisible to a
        // read of the bare host, so the comparison never saw it and the clearance was dropped.
        val url = pageUrl ?: "$scheme://$key/"
        val now = storeCookie(url) ?: return false
        // The value, not the whole header: before holds only the cf_clearance value, so comparing
        // it with "cf_clearance=abc; __cf_bm=..." never matched and this guard was dead code - which
        // meant both give-up points wrote the refused clearance back.
        val earned = clearanceValue(now)
        if (earned == null || earned == before) return false
        runCatching {
            CloudflareClearanceStore.save(
                host = key,
                cookieHeader = now,
                userAgent = userAgent,
                scheme = scheme,
                // The path the clearance was earned on, not the root: a site that scopes it to a
                // redirect target never saw it again.
                path = CloudflareClearanceStore.pathFor(url),
            )
        }
        // And the host becomes permanent. Saved without this, the next launch does not manage the
        // host, sends no clearance, is answered with a challenge, deletes the clearance that was
        // just saved and asks him to solve a site he already solved - every launch, for ever.
        runCatching { CloudflareHosts.persistConfirmed(key) }
        // The page that showed this host as failed is looking at it: its row is redrawn now,
        // instead of reading failed until he leaves the screen or the next launch.
        runCatching { com.lagradost.cloudstream3.network.CloudflarePass.markSolved(key) }
        return true
    }

    /**
     * Bounds how long a window left for him may hold the one window slot.
     *
     * He may leave it up for as long as he likes, and while it is up no other challenged site can
     * get a window at all: they wait the interceptor's twelve seconds and then fail, and the pass
     * defers or skips them. Nothing bounded that, so one forgotten window cost every other site
     * its chance for the rest of the launch. After this it closes itself, the way the player watch
     * closes it, and the host stays marked so the site is left for him.
     */
    private fun watchHandSolve(url: String) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val check = object : Runnable {
            override fun run() {
                if (dismissed || !gaveUp) return
                val now = clearanceValue(storeCookie(url))
                if (now != null && now != before) {
                    status.setText(R.string.cloudflare_panel_solved)
                    // Closing it is what saves the clearance and gives the slot back; the dismiss
                    // listener does both.
                    handler.postDelayed({ runCatching { dialog.dismiss() } }, 600)
                    return
                }
                handler.postDelayed(this, 1000)
            }
        }
        handler.postDelayed(check, 1000)
    }

    private fun scheduleGiveUpHold() {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (dismissed || !gaveUp) return@postDelayed
            runCatching { dialog.dismiss() }
        }, GIVE_UP_HOLD_MS)
    }

    /**
     * Loads [url] and waits for its clearance to change. True when it did, false when the wait
     * gave up. Must be called off the main thread; the panel's own work is moved there.
     */
    suspend fun solve(url: String, siteName: String = ""): Boolean {
        // The port belongs in the key: the pass keys its own hosts with a non-default port kept, and
        // a key without one left the give-up host set for the rest of the process after the window
        // was gone, so every request to that site failed fast with no window to solve.
        hostKey = runCatching {
            val uri = java.net.URI(url)
            val name = uri.host?.lowercase() ?: return@runCatching hostKey
            val port = uri.port
            val default = if (uri.scheme.equals("http", true)) 80 else 443
            if (port <= 0 || port == default) name else "$name:$port"
        }.getOrNull() ?: hostKey
        scheme = runCatching { java.net.URI(url).scheme }.getOrNull() ?: "https"
        pageUrl = url
        val started = clearanceValue(storeCookie(url))
        before = started
        withContext(Dispatchers.Main) {
            // The header names the site this window is on, not the first one of the pass.
            if (siteName.isNotBlank()) title.text = siteName
            status.setText(R.string.cloudflare_panel_waiting)
            web.loadUrl(url)
        }
        val wait = ChallengeWait(started, System.currentTimeMillis())
        var byHand = false
        while (true) {
            if (dismissed) return false
            delay(POLL_MS)
            if (dismissed) return false
            // From the page the window is on, not the URL it was opened with: a clearance the
            // site scopes to a redirect target is invisible at the original address, and the wait
            // then reported that nothing was cleared about a page that had already passed.
            when (wait.check(storeCookie(pageUrl ?: url), System.currentTimeMillis())) {
                ChallengeWait.State.SOLVED -> {
                    withContext(Dispatchers.Main) {
                        status.setText(R.string.cloudflare_panel_solved)
                    }
                    return true
                }
                ChallengeWait.State.GAVE_UP -> {
                    // No shortcut here. A clearance in the store at this point is by construction
                    // the one the wait started with - check() answers SOLVED the moment it changes -
                    // and that is the clearance the site just refused, or one earned before this
                    // window opened. Reading it as a solve reported success after the full wait,
                    // wrote the refused clearance back to disk and closed the window, so the hosts
                    // whose clearance had expired never saw the solve-it-by-hand window at all and
                    // repeated the whole wait on every launch.
                    //
                    // Nothing automatic is left to try, and the caller is about to let this window
                    // go: it says so plainly instead of waiting for a solve it will abandon.
                    if (!byHand) {
                        byHand = true
                        withContext(Dispatchers.Main) {
                            // This block runs whole on the main thread with no suspension point in
                            // it, so the flag, the status line and the hold are set together or not
                            // at all: nothing can tear the pass down half way through and leave
                            // gaveUp true over a window with no hold behind it.
                            gaveUp = true
                            // The honest line: nothing more is tried automatically, and opening
                            // the site again would only produce another window that closes.
                            status.setText(R.string.cloudflare_panel_solve_by_hand)
                            scheduleGiveUpHold()
                            // Nothing else looks at this window any more - solve() returns below and
                            // both callers let go of it - so the moment he passes the challenge
                            // would go unnoticed and the window would sit there telling him to
                            // solve a site that is already solved. Watch the store from here.
                            watchHandSolve(url)
                        }
                    }
                    return false
                }
                ChallengeWait.State.WAITING -> Unit
            }
        }
    }

    /**
     * The tap attempts for one page load: each one looks again at where the box is, and skips
     * quietly when it is not there or the clearance has already changed.
     */
    private fun scheduleTaps(web: WebView, pageUrl: String?) {
        val url = pageUrl ?: return
        val started = before
        for (attempt in TAP_ATTEMPTS_MS) {
            web.postDelayed({
                if (dismissed) return@postDelayed
                if (clearanceValue(storeCookie(url)) != started) return@postDelayed
                tapTurnstile(web)
            }, attempt)
        }
    }

    /** Closes the panel for good. Called as soon as the site it was opened for is done. */
    suspend fun close() {
        // NonCancellable: close runs from a finally that can fire after the coroutine was already
        // cancelled (the interceptor's timeout, the pass job cancelled on a relaunch), and
        // withContext throws on entry when it is cancelled, which left the window on screen with a
        // live WebView and stacked the next challenge on top of it.
        withContext(NonCancellable + Dispatchers.Main) {
            runCatching { dialog.dismiss() }
            runCatching { web.destroy() }
        }
        // Only this window's own record: cleared unconditionally, a window built in the gap while
        // this one was closing became invisible to dismissOrphan, which is the only thing that can
        // close a window nobody owns any more.
        if (created === this) created = null
        release()
        // What the windows left behind has to survive the process for the sites to work.
        runCatching { CookieManager.getInstance().flush() }
    }

    private fun storeCookie(url: String): String? =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
}
