package com.lagradost.cloudstream3.network

import android.content.SharedPreferences
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI

/**
 * The key the managed set, the cookie jar and the agent interceptor all use for a host.
 *
 * The port is part of it when it is not the default one, because a clearance for site.com:8443 is
 * a different cookie from the one for site.com, and a key without the port wrote it to 443 and
 * never sent it.
 */
internal fun cloudflareHostKey(url: okhttp3.HttpUrl): String {
    val host = url.host.lowercase()
    return if (url.port == okhttp3.HttpUrl.defaultPort(url.scheme)) host else "$host:${url.port}"
}

/** What one site's answer actually means. */
enum class SiteState {
    /** Answered without a challenge. */
    NORMAL,

    /** A Cloudflare interstitial or challenge page: worth a window. */
    CHALLENGE,

    /** A hard block ("you have been blocked", cf-error-details, Error 1020): a window cannot help. */
    BLOCKED,

    /** No answer, or an error that is not Cloudflare's. */
    FAILED,
}

/**
 * The body markers of an interstitial page.
 *
 * They are only ever read on a 403 or a 503. A 2xx is never a challenge: every ordinary page that
 * embeds a Turnstile widget carries "challenges.cloudflare.com", and "just a moment" is ordinary
 * prose. Reading those on a 2xx would cost a window per site at startup, and a window, a blocked
 * thread and a retry on every request to such a page.
 */
private val CHALLENGE_BODY = listOf(
    "just a moment",
    "verifying you are human",
    "__cf_chl",
    "cf_chl_opt",
    "challenges.cloudflare.com",
)

/** The markers of a hard block, which no window can pass. */
private val BLOCK_BODY = listOf(
    "you have been blocked",
    "cf-error-details",
    "error 1020",
    "error 1023",
)

/**
 * Reads one answer the way the other app does: the body decides, not the status alone.
 *
 * Only a refusal can be a challenge or a block. A 2xx, a redirect and everything else are what
 * they say they are, which is what stops a false positive from opening a window or widening the
 * managed set.
 */
fun classifySite(code: Int, body: String?, headers: Map<String, String>?): SiteState {
    if (code in 200..399) return SiteState.NORMAL
    // A challenge and a hard block are both refusals: 403 or 503, and nothing else.
    if (code != 403 && code != 503) return SiteState.FAILED
    val text = body?.lowercase().orEmpty()
    if (BLOCK_BODY.any { text.contains(it) }) return SiteState.BLOCKED
    if (CHALLENGE_BODY.any { text.contains(it) }) return SiteState.CHALLENGE
    val mitigated = headers?.keys?.any { it.equals("cf-mitigated", true) } == true
    if (mitigated) return SiteState.CHALLENGE
    return SiteState.FAILED
}

/**
 * The hosts the Cloudflare work manages, which is the only set the cookie jar answers for.
 *
 * A host joins when a challenge is met on it, and the set is rewritten at the end of each pass.
 */
object CloudflareHosts {
    private const val KEY = "cloudflare_bypass_hosts"
    private const val REMOVED_KEY = "cloudflare_removed_hosts"

    @Volatile
    private var cached: Set<String>? = null

    /**
     * Hosts this session manages without a pass having confirmed them. They are never written to
     * disk from a single hit, so one false positive cannot widen the set for ever.
     */
    private val session = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun prefs(): SharedPreferences? =
        com.lagradost.cloudstream3.CloudStreamApp.context?.let {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(it)
        }

    fun managed(): Set<String> = cached ?: (prefs()?.getStringSet(KEY, emptySet())
        ?.map { it.lowercase() }?.toSet() ?: emptySet()).also { cached = it }

    fun isManaged(host: String): Boolean =
        host.lowercase() in managed() || host.lowercase() in session

    /** Manages a host for this session only; a pass decides what is written to disk. */
    fun markSession(host: String) {
        session += host.lowercase()
    }

    /**
     * Drops a session mark. A host whose confirm failed has nothing behind it, so it has to stop
     * being managed at once: otherwise the jar answers for it and the agent interceptor rewrites
     * its User-Agent for the rest of the session with no clearance to show for either.
     */
    fun unmarkSession(host: String) {
        session -= host.lowercase()
    }

    /**
     * One lock over every write to the set.
     *
     * The writes arrive from two threads: a pass replaces the whole set when it finishes, while a
     * window he closed on his own writes a single host from the main thread. Two read-modify-writes
     * interleaved, and one of them was lost.
     */
    private val lock = Any()

    /**
     * Adds a host.
     *
     * [auto] marks a host the pass found on its own. Such a host is added only while the automatic
     * switch is on and only if he has not removed it by hand - removing a site has to mean
     * something, and before this the next challenge put it straight back. A host he adds himself
     * goes in whatever the switch says, and clears its removal mark.
     */
    fun add(host: String, auto: Boolean = false): Boolean {
        val key = host.lowercase()
        if (auto && (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_AUTO_ADD
            ) || key in removed())
        ) return false
        synchronized(lock) {
            val next = managed() + key
            cached = next
            prefs()?.edit()?.putStringSet(KEY, next)?.apply()
        }
        return true
    }

    /** The hosts he removed by hand: the pass must never add them back on its own. */
    @Volatile
    private var removedCache: Set<String>? = null

    fun removed(): Set<String> = removedCache ?: (prefs()?.getStringSet(REMOVED_KEY, emptySet())
        ?.map { it.lowercase() }?.toSet() ?: emptySet()).also { removedCache = it }

    fun isRemoved(host: String): Boolean = host.lowercase() in removed()

    /** A host typed in on the settings page: it is wanted, so any removal mark goes. */
    fun addManual(host: String) {
        val key = host.lowercase().trim()
        if (key.isBlank()) return
        synchronized(lock) {
            val nextRemoved = removed() - key
            removedCache = nextRemoved
            prefs()?.edit()?.putStringSet(REMOVED_KEY, nextRemoved)?.apply()
        }
        add(key)
    }

    /**
     * Writes a host that an on-demand solve has just passed.
     *
     * It is reached only after a request to that host came back with content, and only while its
     * clearance is on disk: a host persisted with nothing behind it is the defect this guards,
     * because the next launch is then managed, sends no cf_clearance, and opens a window for a
     * clearance the window already holds.
     */
    fun persistConfirmed(host: String) {
        val key = host.lowercase()
        if (key in managed()) return
        // He removed this site on purpose: a clearance earned by visiting it does not undo that.
        if (key in removed()) return
        if (!CloudflareClearanceStore.has(key)) return
        add(key)
    }

    /** Stops managing a host, which also forgets the clearance it earned. */
    fun remove(host: String) {
        synchronized(lock) {
        val key = host.lowercase()
        // Remembered as removed, so a pass that meets the challenge again cannot put it back.
        val nextRemoved = removed() + key
        removedCache = nextRemoved
        prefs()?.edit()?.putStringSet(REMOVED_KEY, nextRemoved)?.apply()
        // The session set goes with it. It used to outlive this, so a site he forgot came straight
        // back on the next request and replaceAll wrote it to disk again.
        session -= key
        val next = managed() - key
        cached = next
        prefs()?.edit()?.putStringSet(KEY, next)?.apply()
        CloudflareClearanceStore.remove(key)
        }
    }

    fun replaceAll(hosts: Set<String>) {
        synchronized(lock) {
        // What this pass confirmed, plus a host that answered normally this pass while still
        // holding a clearance: it was solved in an earlier session, the restore put that
        // clearance in the store, and dropping the host here is what stopped it being sent.
        //
        // The session set is deliberately not folded in. It holds hosts marked for one confirm,
        // including a confirm that failed, and writing those to disk is what left a host managed
        // with no clearance behind it. An on-demand solve persists itself once it is confirmed.
        val kept = managed().filter { CloudflareClearanceStore.has(it) }
        val next = (hosts.map { it.lowercase() }.toSet() + kept) - removed()
        cached = next
        prefs()?.edit()?.putStringSet(KEY, next)?.apply()
        }
    }
}

/**
 * One thing remembered between launches: a host that just failed is not asked again in the same
 * breath. Nothing is remembered about a host that passed, because every launch checks every site.
 */
object SiteMemory {
    private const val KEY = "cloudflare_site_memory"
    private const val FAILED_MS = 10_000L
    private const val LIMIT = 200

    private data class Entry(val good: Long, val failed: Long)

    private fun prefs(): SharedPreferences? =
        com.lagradost.cloudstream3.CloudStreamApp.context?.let {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(it)
        }

    private fun read(): MutableMap<String, Entry> {
        val out = mutableMapOf<String, Entry>()
        prefs()?.getStringSet(KEY, emptySet())?.forEach { line ->
            val parts = line.split('|')
            if (parts.size == 3) {
                val good = parts[1].toLongOrNull() ?: 0L
                val failed = parts[2].toLongOrNull() ?: 0L
                out[parts[0]] = Entry(good, failed)
            }
        }
        return out
    }

    private fun write(map: Map<String, Entry>) {
        val lines = map.entries
            .sortedByDescending { maxOf(it.value.good, it.value.failed) }
            .take(LIMIT)
            .map { "${it.key}|${it.value.good}|${it.value.failed}" }
            .toSet()
        prefs()?.edit()?.putStringSet(KEY, lines)?.apply()
    }

    /** True when this host failed so recently that asking again would only cost time. */
    fun isRecentFailure(host: String, now: Long): Boolean =
        (read()[host]?.failed ?: 0L).let { it > 0L && now - it < FAILED_MS }

    fun markFailed(host: String, now: Long) {
        val map = read()
        map[host] = Entry(good = map[host]?.good ?: 0L, failed = now)
        write(map)
    }

    /**
     * This host works now, so a failure it was stamped with no longer stands.
     *
     * The stamp is what makes the app refuse a host for ten seconds without trying it, so a site
     * he has just solved by hand would still fail once for nothing.
     */
    fun markGood(host: String, now: Long) {
        val map = read()
        if (map[host]?.failed == 0L) return
        map[host] = Entry(good = now, failed = 0L)
        write(map)
    }
}

private data class Probe(
    val code: Int,
    val body: String?,
    val headers: Map<String, String>?,
)

/**
 * The pass: every installed site, one at a time, deduped by host.
 *
 * The window is opened only when a site actually answers with a challenge, and it belongs to that
 * site: it is closed as soon as the site is done, solved or not, and the next challenged site gets
 * a fresh one. A pass where nothing is challenged draws nothing at all.
 */
object CloudflarePass {
    private const val GAP_MS = 250L
    private const val SITE_TIMEOUT_MS = 20_000L
    /** The longest a pass waits on one window, so one site cannot hold the whole pass open. */
    private const val PASS_SOLVE_TIMEOUT_MS = 45_000L

    /**
     * What a window needs out of the pass budget to be worth opening.
     *
     * A window shows its own give-up at GIVE_UP_MS 35 s, plus one poll. A retry started with less
     * than that was cancelled by the pass budget first, and the window vanished with no line at
     * all - the defect the on-demand path was already fixed for by spending its slot wait outside
     * its solve budget.
     */
    private const val WINDOW_NEEDS_MS = GIVE_UP_MS + 5_000L

    /**
     * The whole pass's budget.
     *
     * Twenty seconds a probe and forty-five a challenged site is minutes on an install with many
     * slow providers, and every window it opens blocks the activity behind it. Past this the pass
     * stops and leaves the rest for the next launch.
     */
    private const val PASS_TOTAL_MS = 180_000L

    /** One site's answer in a pass. */
    data class SiteResult(
        val name: String,
        val host: String,
        val ok: Boolean,
        val code: Int?,
        val url: String = "",
        /** False for a site the pass never reached, so the page can say so instead of hiding it. */
        val checked: Boolean = true,
        /** True when the pass stopped because he turned the switch off, not because of the clock. */
        val stoppedBySwitch: Boolean = false,
        /** True when the pass stopped because the app left the foreground, not because of the clock. */
        val interrupted: Boolean = false,
        /** True when a window for another site still held the one slot, so this site was never tried. */
        val slotHeld: Boolean = false,
        /** True when the retry stopped because a video was up, so no window could be opened. */
        val stoppedByPlayer: Boolean = false,
        /** True when he closed the solve window himself, so the pass opened no more. */
        val stoppedByUser: Boolean = false,
        /** True when the pass spent its whole budget, so these sites were never tried. */
        val ranOutOfTime: Boolean = false,
        /** True when the challenge window itself could not be built for this site. */
        val windowFailed: Boolean = false,
    )

    /**
     * The marker the pass puts on its own probe requests, so the solver interceptor lets them
     * through untouched: a probe has to see the site's real answer, and it must never open a
     * second window for a host the pass is already working on.
     */
    const val PROBE_HEADER = "X-Instinct-Probe"

    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Whether a pass has already begun in this process.
     *
     * The launch pass belongs to the app, not to one MainActivity. A locale change recreates the
     * activity - orientation and uiMode are handled in the manifest, locale is not - and the new
     * instance started a second full pass over every site in the same process.
     */
    private val ranThisProcess = java.util.concurrent.atomic.AtomicBoolean(false)

    fun hasRunThisProcess(): Boolean = ranThisProcess.get()

    /** What the last pass found, so the Features page can say what the check did. */
    @Volatile
    var lastResults: List<SiteResult> = emptyList()
        private set

    /**
     * The screens showing [lastResults], so a row can be redrawn when its host is solved.
     *
     * The page built its rows once, when it was created, so a site he solved by hand after a
     * give-up kept reading as failed until he left the screen and came back - and on the launch
     * pass, until the next launch. Copied on write and never held by the pass.
     */
    private val rowWatchers = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun watchRows(watcher: () -> Unit) {
        rowWatchers += watcher
    }

    fun unwatchRows(watcher: () -> Unit) {
        rowWatchers -= watcher
    }

    /**
     * A host earned a clearance after the last pass had already marked its row failed.
     *
     * Only the rows of that host change, and only from failed to solved: a row that was fine stays
     * as it was, and a pass that is running keeps its own results, which replace these at the end.
     */
    fun markSolved(host: String) {
        val key = host.lowercase()
        // These two do not depend on a row existing. They used to sit after both early returns, so
        // a hand solve during a running pass - when lastResults is still the previous pass's list -
        // and a host the pass never listed cleared neither the stamp nor the page underneath.
        runCatching { SiteMemory.markGood(key, System.currentTimeMillis()) }
        runCatching {
            com.lagradost.cloudstream3.MainActivity.reloadHomeEvent(true)
        }
        val rows = lastResults
        if (rows.isEmpty()) return
        if (rows.none { it.host.equals(key, true) && !it.ok }) return
        lastResults = rows.map {
            if (it.host.equals(key, true)) it.copy(
                ok = true,
                checked = true,
                stoppedBySwitch = false,
                interrupted = false,
                slotHeld = false,
                stoppedByUser = false,
                stoppedByPlayer = false,
            ) else it
        }
        rowWatchers.forEach { runCatching { it() } }
    }

    /**
     * The host a pass is probing right now, so the interceptor leaves that one request alone
     * without switching the on-demand solver off for every other host in the app.
     */
    @Volatile
    var probingHost: String? = null

    suspend fun runPass(onProgress: (List<SiteResult>) -> Unit, force: Boolean = false): Boolean {
        // One pass per launch, whatever calls it: the app open asks, and a second activity that
        // has already spent the process gate does not run another. A refresh from the settings
        // page is him asking now, so it goes past both gates - they exist to stop the automatic
        // pass running twice, not to refuse him.
        if (force) {
            started.set(true)
            ranThisProcess.set(true)
        } else if (!started.compareAndSet(false, true)) return false
        try {
        val providers = try {
            APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
        } catch (t: Throwable) {
            logError(t)
            return false
        }
        if (providers.isEmpty()) return false
        // One pass per process, whatever calls it: the app open, the weekly worker, and a second
        // MainActivity after a configuration change all ask, and only the first may run. The gate
        // is spent here, with a real provider list in hand, and given back by the catch below if
        // the loop throws - a spent gate after a crash left the process with no pass at all.
        if (!force && !ranThisProcess.compareAndSet(false, true)) {
            started.set(false)
            return false
        }

        val targets = providers
            .filter { it.mainUrl.isNotBlank() }
            .distinctBy { hostOf(it.mainUrl) }

        val done = mutableListOf<SiteResult>()
        val managed = mutableSetOf<String>()
        var panel: ChallengePanel? = null
        // Set only when he closed a window himself: then the rest of the sites are left for him to
        // open one by one. A window that merely gave up is not that.
        var userClosed = false
        // Sites that could not get the window while the pass was busy, retried once at the end.
        val deferred = mutableListOf<Pair<Int, Triple<String, String, String>>>()
        // Which sites the loop really reached, so the sites it never reached can be named instead
        // of guessed from the number of results.
        val reached = mutableSetOf<Int>()
        // Why the loop stopped, so the page does not say "out of time" when he turned it off.
        var stoppedBySwitch = false
        // Why the retry loop stopped. Neither of these is "a window held the slot": a video being
        // up and his own close both end the pass with the slot free, and saying it was held named a
        // reason that was not true for every site the retry never reached.
        var stoppedOnPlayer = false
        var stoppedOnUserClose = false
        var stoppedOnTime = false
        // Whether the app was in the background at the moment the pass stopped, so a pass that ran
        // out of time in the background can say so instead of blaming the clock alone.
        var stoppedInBackground = false
        try {
            val passStartedAt = android.os.SystemClock.elapsedRealtime()
            for ((index, api) in targets.withIndex()) {
                if (android.os.SystemClock.elapsedRealtime() - passStartedAt > PASS_TOTAL_MS) break
                // The switch can be turned off while the pass runs: it stops there, rather than
                // probing and opening windows for a feature he just turned off.
                if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                        com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_CHECK
                    ) ||
                    !com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                        com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_ON_OPEN
                    )
                ) {
                    stoppedBySwitch = true
                    break
                }
                if (index > 0) delay(GAP_MS)
                val url = api.mainUrl
                val host = hostOf(url)
                val now = System.currentTimeMillis()

                // Every launch checks every site: a clearance can be refused at any time, and a
                // tick from an hour ago is not a promise. There is no skip here for a recent
                // failure: each host appears once per pass, so the only thing it could skip was a
                // site whose on-demand solve had just failed - and it skipped it silently, with no
                // row, so the site was neither counted nor named and the check read as complete.
                reached += index

                // The whole site is the pass's own: its probe, its window and its confirm, so a
                // request of his to the same host does not open a second window beside it.
                probingHost = host
                // Reset per site: whether this site was skipped because no window could be opened
                // for it, so its row says skipped instead of failed.
                var slotSkipped = false
                // Reset per site: whether this site answered with a challenge while a video was up,
                // so the pass opened no window for it on purpose. Its row has to say it was not
                // checked and name the video, instead of drawing it as a site that refused.
                var playerSkipped = false
                try {
                    val first = probe(url)
                    var ok = false
                    when (classifySite(first.code, first.body, first.headers)) {
                        SiteState.NORMAL -> ok = true
                        SiteState.BLOCKED, SiteState.FAILED -> SiteMemory.markFailed(host, now)
                        SiteState.CHALLENGE -> {
                            // The clearance this host had was sent and refused: drop it, and drop
                            // the host with it. A managed host with no clearance behind it sends
                            // nothing and has its agent rewritten for ever; it is re-added below
                            // only if the confirm really passes.
                            // Only a managed host had a clearance that was actually sent, so only
                            // it can be the one the site refused. An unmanaged host is being probed
                            // with no clearance at all, and dropping its stored one here threw away
                            // the clearance he had just solved by hand.
                            if (CloudflareHosts.isManaged(host)) CloudflareHosts.remove(host)
                            // A window he closed himself ends the windows for this pass: the
                            // sites left are left for him to open one by one, when he wants them.
                            if (panel != null && panel?.isOpen != true) {
                                val closing = panel
                                runCatching { closing?.close() }
                                panel = null
                                // Only his own cancel stops the rest of the pass: the window going
                                // away with the activity is not him saying no.
                                userClosed = closing?.closedByUser == true
                            }
                            // The pass runs for minutes after launch, so he can be watching an
                            // episode when a later site answers with a challenge. A 360dp window
                            // over the player, held for up to forty-five seconds, is worse than an
                            // unsolved host: that site is left exactly as it is for a later pass.
                            // A picture-in-picture video is covered by the same guard without
                            // naming it: no window can open without a resumed activity, and an
                            // activity in picture-in-picture is paused, so openPanel returns null.
                            val watching = com.lagradost.cloudstream3.ui.player.PlayerPresence.isUp
                            // A challenge with a video up is not a refusal: no window was opened
                            // for this site, so its row says it was never checked and why.
                            if (watching) playerSkipped = true
                            // A window per site, opened when this site needs it and closed as
                            // soon as this site is done. One window held for the whole batch
                            // blocked the activity behind it for as long as the pass kept finding
                            // challenged sites, and a window that gave up used to end the window
                            // for every later site of the pass - so only the first challenge ever
                            // appeared.
                            if (ChallengeWindowPolicy.shouldOpen(
                                    watching,
                                    userClosed,
                                    panel?.isOpen == true
                                )
                            ) {
                                runCatching { panel?.close() }
                                panel = openPanel()
                            }
                            // Nothing else loads into the window while he is solving this site: the
                            // pass is sequential and this call does not return until it is over. The
                            // wait is bounded, because while it runs the rest of the app is waiting
                            // for this pass to finish.
                            if (!watching && panel == null) {
                                if (ChallengePanel.giveUpHost != null) {
                                    // A window that already gave up is his to solve and it holds the
                                    // one slot, so no window can be opened for this site at all in
                                    // this pass - and the retry at the end could not open one
                                    // either, because that window is still up. One give-up used to
                                    // cost every later challenged site its check, each of them
                                    // queued and then failed for a reason that was not its own.
                                    // The site is skipped here, with its own row saying so.
                                    slotSkipped = true
                                } else {
                                    // No window could be opened for this site - an on-demand solve
                                    // held the slot - so it is queued and tried once more at the end
                                    // of the pass instead of losing its only chance this launch.
                                    deferred += done.size to Triple(api.name, url, host)
                                }
                            }
                            val solved = if (watching || panel == null || panel?.gaveUp == true) {
                                false
                            } else withTimeoutOrNull(PASS_SOLVE_TIMEOUT_MS) {
                                // A dead WebView or a failed loadUrl must not unwind the whole
                                // pass: the interceptor guards the same call.
                                runCatching { panel?.solve(url, api.name) }.getOrDefault(false)
                            } == true
                            if (solved) {
                                // The page the window is actually on: a clearance is set on the
                                // path it was earned on, and this is the most common solved path.
                                val earnedOn = panel?.currentPage ?: url
                                // Keep the clearance with the User-Agent that earned it, so the next
                                // launch starts with it already in the store.
                                CloudflareClearanceStore.save(
                                    host = host,
                                    // From the URL the window was opened on: a clearance scoped to
                                    // a sub-path is invisible on the bare host and was never saved,
                                    // so the site worked for one session and re-challenged every
                                    // launch after it.
                                    // The page the window is on, which is where the site set the
                                    // cookie: the requested URL misses a clearance scoped to a
                                    // redirect target, and that is the most common solved path.
                                    cookieHeader = runCatching {
                                        android.webkit.CookieManager.getInstance()
                                            .getCookie(earnedOn)
                                    }.getOrNull(),
                                    userAgent = panel?.userAgent,
                                    scheme = if (earnedOn.startsWith("http://", true)) "http" else "https",
                                    path = CloudflareClearanceStore.pathFor(earnedOn),
                                )
                                // The confirm has to be able to use what was just earned: the jar
                                // answers only for a managed host, and the agent interceptor only
                                // rewrites one, so the host is managed for this session here.
                                // Persisting it still waits for the confirm to pass.
                                CloudflareHosts.markSession(host)
                                // The confirm must read the store, not a header cached before the
                                // solve finished.
                                WebViewCookieJar.invalidate(url)
                                val confirmed = probe(url)
                                ok = classifySite(confirmed.code, confirmed.body, confirmed.headers) ==
                                        SiteState.NORMAL
                                // A host joins the managed set only once it really has a
                                // clearance. An unsolved host kept there would rewrite its agent
                                // and replace its own Cookie header for ever with nothing behind it.
                                if (ok && CloudflareClearanceStore.has(host)) {
                                    // The switch and the removed set decide persistence only.
                                    // The clearance is real either way, so the site counts as
                                    // solved now and for this session; what the switch stops is
                                    // the host being written for the next launch.
                                    if (CloudflareHosts.add(host, auto = true)) managed += host
                                } else {
                                    // Nothing to carry for this host: it leaves the session set
                                    // too, so the jar stops answering for it and the agent
                                    // interceptor stops rewriting it until it really passes.
                                    CloudflareHosts.unmarkSession(host)
                                    SiteMemory.markFailed(host, now)
                                }
                            } else if (!watching && panel != null && panel?.gaveUp != true) {
                                // Nothing automatic is left for this site: the window goes, and
                                // the next challenged site gets a fresh one instead of loading
                                // over a page he is half way through. A site that could not get a
                                // window at all - an on-demand solve held the slot in the gap
                                // between two sites - is left alone instead of being marked
                                // failed for a window that never appeared.
                                SiteMemory.markFailed(host, now)
                            }
                            // He closed this window himself: the rest of the pass opens none.
                            if (panel != null && panel?.isOpen != true) {
                                val closing = panel
                                userClosed = closing?.closedByUser == true
                            }
                            // A window that gave up is his to solve, and it belongs to its own
                            // host. The panel is let go here so no later site inherits the give-up:
                            // left in place, this branch ran again for every later challenged site
                            // - shouldOpen is false for the same panel, the site is not deferred
                            // because that needs a null panel, and solved is false - so that site
                            // became the give-up host with no clearance behind it and never got a
                            // window again for the rest of the process.
                            if (panel?.gaveUp == true) {
                                val givingUp = panel
                                if (givingUp?.hostKey == host) {
                                    ChallengePanel.giveUpHost = host
                                    // The window is his now: the jar answers only for managed hosts
                                    // and the agent rewrite only applies to one, so without this his
                                    // hand solve earned a clearance the app then refused to use.
                                    CloudflareHosts.markSession(host)
                                    // The same guarded save the solved branch does; the clearance he
                                    // earns by hand is written when the window closes.
                                    runCatching { givingUp?.saveEarnedClearance() }
                                }
                                // The pass carries on for every other site as if nothing had
                                // happened. This window holds the one slot until he closes it or
                                // its five minutes run out, so the sites it blocks are deferred
                                // rather than reported as failures.
                                panel = null
                            } else if (ChallengeWindowPolicy.closesAfterSite(watching)) {
                                // The window belongs to this site, so it goes as soon as the site
                                // is done with it.
                                runCatching { panel?.close() }
                                panel = null
                            }
                        }
                    }
                    done += SiteResult(
                        name = api.name,
                        host = host,
                        ok = ok,
                        code = first.code,
                        url = url,
                        // Skipped, not checked: it was never tried, and its own line says why. The
                        // same for a challenge that arrived while a video was up: the pass opened no
                        // window for it on purpose, so the row is not a refusal.
                        checked = !slotSkipped && !playerSkipped,
                        slotHeld = slotSkipped,
                        stoppedByPlayer = playerSkipped,
                    )
                    onProgress(done.toList())
                } finally {
                    probingHost = null
                }
            }
        // Which deferred sites the retry loop really reached. A site it never reached was not
        // checked - it was never tried - and counting it as failed said the site was broken when
        // the pass simply ran out of room for it.
        val retried = mutableSetOf<Int>()
        // Sites that lost the slot are tried once more now that the rest of the pass is done.
        for ((index, site) in deferred) {
            if (userClosed) {
                stoppedOnUserClose = true
                break
            }
            // The retry obeys the same rules as the loop: the budget, the switch, and never a
            // window over a video.
            val left = PASS_TOTAL_MS - (android.os.SystemClock.elapsedRealtime() - passStartedAt)
            // Not enough budget for a window to reach its own give-up: the retry is skipped and
            // the row says the pass ran out of time, which is what happened.
            if (left in 1 until WINDOW_NEEDS_MS) {
                stoppedOnTime = true
                break
            }
            if (left <= 0) {
                // The pass spent its whole budget. Its own reason, not the slot: the sites it
                // never reached were never tried, and nothing was holding a window for them.
                stoppedOnTime = true
                break
            }
            if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                    com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_CHECK
                ) || !com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                    com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_ON_OPEN
                )
            ) {
                // The sites left over were stopped by the switch, not by the clock: the page has to
                // say the check is off, not that the time ran out.
                stoppedBySwitch = true
                break
            }
            if (com.lagradost.cloudstream3.ui.player.PlayerPresence.isUp) {
                stoppedOnPlayer = true
                break
            }
            retried += index
            val (name, url, host) = site
            probingHost = host
            try {
                val again = probe(url)
                val state = classifySite(again.code, again.body, again.headers)
                if (state != SiteState.CHALLENGE) {
                    // It answered normally on the retry, so the row must stop saying it failed: the
                    // page reads these results straight after the pass.
                    done.getOrNull(index)?.let {
                        done[index] = it.copy(
                            ok = state == SiteState.NORMAL,
                            code = again.code,
                            checked = true,
                        )
                        onProgress(done.toList())
                    }
                    continue
                }
                val retryPanel = withContext(Dispatchers.Main) { openPanel() }
                if (retryPanel == null) {
                    // No window could be opened - an on-demand solve holds the slot, or there is no
                    // activity to hang one on at all. The second is the case the page has its own
                    // line for: the pass was interrupted by the app going to the background, and
                    // saying it ran out of time named a reason that was not true.
                    val why = lastNoWindow
                    done.getOrNull(index)?.let {
                        done[index] = it.copy(
                            ok = false,
                            checked = false,
                            interrupted = why == NoWindow.ACTIVITY,
                            // A window that failed to build is not the slot, and saying it was
                            // named a window that never existed.
                            windowFailed = why == NoWindow.ERROR,
                            // In the foreground the slot was simply still held - by a give-up
                            // window left for him, or by an on-demand solve - and that is neither
                            // "ran out of time" nor "the app went to the background".
                            slotHeld = why == NoWindow.SLOT,
                        )
                        onProgress(done.toList())
                    }
                    continue
                }
                val solved = withTimeoutOrNull(
                    PASS_SOLVE_TIMEOUT_MS.coerceAtMost(left)
                ) {
                    runCatching { retryPanel.solve(url, name) }.getOrDefault(false)
                } == true
                if (solved) {
                    // The same bookkeeping as the loop: the clearance is kept with the agent that
                    // earned it, and the host only joins the managed set once a confirm probe
                    // really passes and there is a clearance behind it.
                    // The page the window is actually on, which is where the site set the cookie:
                    // the URL we asked for misses a clearance scoped to a redirect target.
                    val earnedOn = retryPanel.currentPage ?: url
                    CloudflareClearanceStore.save(
                        host = host,
                        cookieHeader = runCatching {
                            android.webkit.CookieManager.getInstance().getCookie(earnedOn)
                        }.getOrNull(),
                        userAgent = retryPanel.userAgent,
                        scheme = if (earnedOn.startsWith("http://", true)) "http" else "https",
                        path = CloudflareClearanceStore.pathFor(earnedOn),
                    )
                    CloudflareHosts.markSession(host)
                    WebViewCookieJar.invalidate(url)
                    val confirmed = probe(url)
                    val ok = classifySite(confirmed.code, confirmed.body, confirmed.headers) ==
                            SiteState.NORMAL
                    if (ok && CloudflareClearanceStore.has(host)) {
                        // Persistence only: a switched-off auto-add must not turn a solved site
                        // into a failed one.
                        if (CloudflareHosts.add(host, auto = true)) managed += host
                        done.getOrNull(index)?.let {
                            done[index] = it.copy(ok = true)
                            // The page is looking at this site's row right now: without this it kept
                            // showing it as failed until the pass ended and the results were
                            // replaced, which for a long pass is minutes.
                            onProgress(done.toList())
                        }
                    } else {
                        CloudflareHosts.unmarkSession(host)
                    }
                }
                // He can close the retry's window too, and that must end the windows for this
                // pass exactly as it does in the main loop: it used to open the next one.
                if (retryPanel.closedByUser == true) {
                    stoppedOnUserClose = true
                    runCatching { retryPanel.close() }
                    break
                }
                if (retryPanel.gaveUp) {
                    // The same rule as the loop: only the host whose window it is becomes the
                    // give-up host, and the window is left up for him.
                    if (retryPanel.hostKey == host) {
                        ChallengePanel.giveUpHost = host
                        CloudflareHosts.markSession(host)
                    }
                } else {
                    runCatching { retryPanel.close() }
                }
            } finally {
                probingHost = null
            }
        }
        // A deferred site the retry loop never reached was not tried at all: it is reported as not
        // checked, with the reason the pass stopped, instead of as a failed site.
        for ((index, site) in deferred) {
            if (index in retried) continue
            val (name, url, host) = site
            done.getOrNull(index)?.let {
                done[index] = it.copy(
                    ok = false,
                    code = null,
                    url = url,
                    checked = false,
                    stoppedBySwitch = stoppedBySwitch,
                    stoppedByUser = !stoppedBySwitch && stoppedOnUserClose,
                    stoppedByPlayer = !stoppedBySwitch && !stoppedOnUserClose && stoppedOnPlayer,
                    ranOutOfTime = !stoppedBySwitch && !stoppedOnUserClose && !stoppedOnPlayer &&
                            stoppedOnTime,
                    windowFailed = !stoppedBySwitch && !stoppedOnUserClose && !stoppedOnPlayer &&
                            !stoppedOnTime && lastNoWindow == NoWindow.ERROR,
                    // The slot is only named when nothing else explains it: a window that could
                    // not be built, a pass that ran out of time and a backgrounded app all have
                    // their own line now.
                    slotHeld = !stoppedBySwitch && !stoppedOnUserClose && !stoppedOnPlayer &&
                            !stoppedOnTime && lastNoWindow != NoWindow.ERROR &&
                            VisibleActivity.current != null,
                    interrupted = !stoppedBySwitch && !stoppedOnUserClose && !stoppedOnPlayer &&
                            !stoppedOnTime && lastNoWindow != NoWindow.ERROR &&
                            VisibleActivity.current == null,
                )
            }
        }
        // Why the sites that were never reached were not reached. The clock is only one reason: a
        // pass that ended with time to spare and not on the switch ended because the app left the
        // foreground, where no window can be opened, and the page saying "ran out of time" told him
        // the wrong thing.
        // Sites the loop never reached were left by the clock or by the switch: it has no other
        // way to stop before the end of the list, so there is no interrupted case here. The field
        // said something that could never be true, and a field that cannot be true is a lie in
        // waiting.
        val interrupted = false
        // A pass that ran out of time reports the sites it never reached, instead of leaving them
        // out of the count the page shows and reading as a complete check.
        targets.forEachIndexed { index, api ->
            if (index in reached) return@forEachIndexed
            done += SiteResult(
                name = api.name,
                host = hostOf(api.mainUrl),
                ok = false,
                code = null,
                url = api.mainUrl,
                checked = false,
                stoppedBySwitch = stoppedBySwitch,
                ranOutOfTime = !stoppedBySwitch,
            )
        }
        } finally {
            // The last window, if one is still up: each site closes its own as soon as it is done,
            // and a window that gave up is his, so the pass has already let go of it.
            panel?.close()
        }
        // The managed set is what this pass actually solved: those are the hosts whose clearance
        // has to be carried for the rest of the session.
        CloudflareHosts.replaceAll(managed)
        lastResults = done.toList()
        return true
        } catch (t: Throwable) {
            // A pass that threw has not done its work: the gate goes back so a later attempt in
            // this process can still run one, instead of the process being left with none.
            ranThisProcess.set(false)
            throw t
        } finally {
            probingHost = null
            started.set(false)
        }
    }

    /** Why a window could not be opened, so a row never blames the slot for something else. */
    enum class NoWindow {
        /** Another window holds the one slot: an on-demand solve, or a give-up left for him. */
        SLOT,

        /** No resumed activity to hang a window on: the app is in the background. */
        ACTIVITY,

        /** Building the window itself failed. */
        ERROR,
    }

    /** Why the last [openPanel] returned null. Only meaningful right after it did. */
    @Volatile
    var lastNoWindow: NoWindow? = null

    /** The window, opened on the main thread the first time a site needs one. */
    private suspend fun openPanel(): ChallengePanel? = withContext(Dispatchers.Main) {
        val activity = VisibleActivity.current
        if (activity == null) {
            lastNoWindow = NoWindow.ACTIVITY
            return@withContext null
        }
        val built = runCatching { ChallengePanel.open(activity, "") }
        val panel = built.getOrNull()
        // Null without an exception is the slot: ChallengePanel.open refuses while another window
        // is up. An exception is the window failing to build, which is not the slot at all.
        lastNoWindow = when {
            panel != null -> null
            built.isFailure -> NoWindow.ERROR
            // The one slot is also taken by the alerts-page browser sheet, which is no site's
            // challenge window: only claim a challenge window when one is actually up.
            ChallengePanel.anyOpen() -> NoWindow.SLOT
            else -> NoWindow.ERROR
        }
        panel
    }

    private suspend fun probe(url: String): Probe = try {
        val response = withTimeoutOrNull(SITE_TIMEOUT_MS) {
            app.get(url, headers = mapOf(PROBE_HEADER to "1"), cacheTime = 0)
        }
        Probe(
            code = response?.code ?: 0,
            // Only a 403 or a 503 is ever classified by its body: the parser reads the body when
            // text is asked for, so a site that answered normally is never downloaded at all.
            body = runCatching {
                if (response != null && (response.code == 403 || response.code == 503)) {
                    response.text
                } else null
            }.getOrNull(),
            headers = runCatching { response?.headers?.toMap() }.getOrNull(),
        )
    } catch (t: Throwable) {
        Probe(0, null, null)
    }

    private fun hostOf(url: String): String = runCatching {
        val uri = URI(url)
        val host = uri.host?.lowercase() ?: return@runCatching url.trimEnd('/')
        val port = uri.port
        val default = if (uri.scheme.equals("http", true)) 80 else 443
        if (port <= 0 || port == default) host else "$host:$port"
    }.getOrNull() ?: url.trimEnd('/')
}
