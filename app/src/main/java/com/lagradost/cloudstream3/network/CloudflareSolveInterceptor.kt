package com.lagradost.cloudstream3.network

import android.os.Looper
import com.lagradost.cloudstream3.utils.FeatureFlags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A challenge met while he is using the app, not only at launch.
 *
 * This runs before [CloudflareUserAgent], so a host it decides to manage gets the WebView agent on
 * the retry rather than the provider's. It only ever acts on a 403 or 503 that carries a challenge
 * marker: a 2xx is never a challenge here, because ordinary pages embed the Turnstile script and
 * "just a moment" is ordinary prose.
 *
 * Everything about the wait is bounded. A solve is single-flight per host across the whole process,
 * followers wait for the leader's answer and then retry rather than being handed a challenge page as
 * if it were content, and the whole thing gives up after [SOLVE_TIMEOUT_MS].
 */
class CloudflareSolveInterceptor : Interceptor {
    companion object {
        private const val SOLVE_TIMEOUT_MS = 40_000L

        /**
         * The page each host's window was on when it passed, so the confirm below saves on the
         * path the clearance was actually earned on.
         *
         * The confirm runs in its own function, where the panel is out of scope: without this it
         * saved at "/" and overwrote the correct entry the solve had just written.
         */
        private val earnedOnByHost = java.util.concurrent.ConcurrentHashMap<String, String>()

        /**
         * How long a follower waits for the leader. Longer than the leader's own budget: at 40 s a
         * slow leader left its panel up while the follower threw, which is a failed row under a
         * live panel again.
         */
        private const val FOLLOW_WAIT_MS = 90_000L

        /**
         * How long a request waits for a window that is already up for its host.
         *
         * The pass holds its host for the whole site, not for the solve alone: a 20 s probe, up to
         * 45 s of solve, and a 20 s confirm probe, so about 85 s before the body read of a slow
         * site is even counted. This bound is that worst case rounded up. One number, not the old
         * pair of 12 s and 20 s, both of which were shorter than the window itself and let the
         * request through to a challenge it was always going to meet.
         *
         * A give-up window is deliberately not waited on: it is his to solve, it lives five
         * minutes, and a home row that hangs for five minutes is worse than one that fails and is
         * then corrected. That request fails honestly instead of being handed the challenge page.
         */
        private const val HOST_SETTLE_MS = 90_000L
        private const val SLOT_POLL_MS = 250L

        /**
         * How long this path waits for the one-window slot before giving up on opening a window of
         * its own. Not the same question as HOST_SETTLE_MS: that one is about a window somebody else
         * already has, this one is about getting one at all.
         */
        private const val SLOT_WAIT_MS = 12_000L
        private const val PEEK_BYTES = 64L * 1024L

        /** One solve per host, process-wide: a new client per image fetch cannot multiply windows. */
        private val solving = ConcurrentHashMap<String, CompletableFuture<Boolean>>()

        /**
         * Whether a window for this host is up somewhere, and it is someone else's to finish.
         *
         * A give-up window is not included: it is his to solve, it lives for five minutes, and
         * blocking a request that long would be worse than the honest failure it gets now.
         */
        private fun busyWith(host: String): Boolean =
            CloudflarePass.probingHost == host || solving.containsKey(host)

    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Off at runtime, not only at build time: the switch is read on every request.
        if (!FeatureFlags.isOn(FeatureFlags.CLOUDFLARE_CHECK)) return chain.proceed(request)
        val host = cloudflareHostKey(request.url)
        // The pass's own probe: it must see the site's real answer and must never start a second
        // solve, so it goes straight out. The marker is dropped before the request is sent, so the
        // site never sees it.
        if (request.header(CloudflarePass.PROBE_HEADER) != null) {
            return chain.proceed(request.newBuilder().removeHeader(CloudflarePass.PROBE_HEADER).build())
        }
        // The pass is probing this host and opens its own window for it; a second one here would
        // double it. Returning the raw challenge, which this used to do, meant a page that loaded
        // mid-pass showed the site as failed underneath the panel and was never reloaded once the
        // site cleared - which is his complaint, in its narrow form. The request waits for the
        // probe to settle instead, bounded, and is then sent once with whatever clearance the pass
        // earned for it.
        // A window that is up for this host is worked by whoever opened it: the launch pass, or the
        // on-demand solver in the single-flight map. The request waits for that window to settle and
        // is then sent once and returned as it is. Proceeding while one is up was the whole class of
        // this defect - a 403 under a live panel - and falling into the solve path after the wait
        // was the other half of it: a second window for the same host, its own 35 s, a give-up, and
        // a hand-solve window left over a site that already worked.
        // Nothing here may block the main thread, and that guard belongs before the wait, not
        // after it: the wait is up to 90 seconds of sleep on whatever thread the caller used.
        if (Looper.myLooper() == Looper.getMainLooper()) return chain.proceed(request)
        var waitedForWindow = false
        val settleDeadline = System.currentTimeMillis() + HOST_SETTLE_MS
        while (busyWith(host) && System.currentTimeMillis() < settleDeadline) {
            waitedForWindow = true
            runCatching { Thread.sleep(SLOT_POLL_MS) }
        }
        if (waitedForWindow) {
            val settled = chain.proceed(request)
            // Classified, not trusted: a pass that gave up leaves a challenge here, and handing it
            // to the caller as content made the provider fail parsing instead of failing honestly.
            val body = runCatching { settled.peekBody(PEEK_BYTES).string() }.getOrNull()
            if (classifySite(settled.code, body, settled.headers.toMap()) == SiteState.CHALLENGE) {
                SiteMemory.markFailed(host, System.currentTimeMillis())
                settled.close()
                throw challengeNotPassed(host)
            }
            return settled
        }
        val response = chain.proceed(request)
        // A window that gave up is his to solve: a request to that host is not sent on to be
        // parsed as content. Failing honestly here is the point - the row says the site failed,
        // and the panel closing with a clearance is what puts it right.
        if (ChallengePanel.giveUpHost == host) {
            response.close()
            throw challengeNotPassed(host)
        }
        if (SiteMemory.isRecentFailure(host, System.currentTimeMillis())) {
            // The same answer for a host that just failed: not the challenge page as content.
            response.close()
            throw challengeNotPassed(host)
        }
        if (request.method != "GET") return response
        // The player's data source is built from the same client. A media read is never a page a
        // window can help, and blocking it for forty seconds stalls the video.
        if (request.header("Range") != null) return response
        // Asked of the player fragments themselves: online playback is GeneratorPlayer or
        // FullScreenPlayer inside MainActivity, and the only activity with Player in its name is
        // the offline one, so an activity name never matched the player he is actually watching.
        // An HLS playlist carries no Range header, so a challenged manifest used to hold the
        // player's loader for the whole give-up and then throw.
        // A picture-in-picture video is covered without naming it: no window can open without a
        // resumed activity, and an activity in picture-in-picture is paused.
        if (com.lagradost.cloudstream3.ui.player.PlayerPresence.isUp) return response
        // Nothing here may block the main thread on a window that needs the main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) return response

        // A 2xx is never a challenge here, and only a challenge is worth reading a body for.
        if (response.code != 403 && response.code != 503) return response
        val body = runCatching { response.peekBody(PEEK_BYTES).string() }.getOrNull()
        if (classifySite(response.code, body, response.headers.toMap()) != SiteState.CHALLENGE) {
            return response
        }

        val activity = VisibleActivity.current ?: return response

        // Single flight: the first request solves, the rest wait for that answer.
        val leader = solving.putIfAbsent(host, CompletableFuture())
        if (leader != null) {
            val solved = runCatching { leader.get(FOLLOW_WAIT_MS, TimeUnit.MILLISECONDS) }
                .getOrDefault(false)
            response.close()
            // A follower that is handed a challenge page would parse it as data; failing is the
            // honest answer, and it is the same failure the leader got.
            if (!solved) throw challengeNotPassed(host)
            return retry(chain, request, host)
        }
        var solved = false
        // Captured before the panel is let go: the finally below used to ask myPanel?.gaveUp, and
        // the give-up branch has already set myPanel to null by then, so the check was always true
        // and the host was stamped as a failure anyway.
        var gaveUpWindow = false
        // The window this attempt opened, if any: an attempt that never got one must not close
        // somebody else's.
        var myPanel: ChallengePanel? = null
        try {
            solved = runBlocking {
                // The slot wait is spent before the solve budget starts, not inside it. Inside, a
                // solve that had to wait for the slot got 28 of its 40 seconds, the timeout fired
                // before the window had shown its 35-second give-up line, and the finally below saw
                // gaveUp still false and closed the window: the box appeared, skipped and vanished,
                // and the row failed. A caller's budget may never cut a window off before it has
                // shown its own give-up.
                val url = request.url.toString()
                var panel = withContext(Dispatchers.Main) {
                    ChallengePanel.open(activity, host)
                }
                if (panel == null) {
                    // The slot is held: the launch pass has a window up for another site, and this
                    // request used to fail at once for a site that pass is about to fix.
                    val deadline = System.currentTimeMillis() + SLOT_WAIT_MS
                    while (panel == null && System.currentTimeMillis() < deadline) {
                        kotlinx.coroutines.delay(SLOT_POLL_MS)
                        panel = withContext(Dispatchers.Main) {
                            ChallengePanel.open(activity, host)
                        }
                    }
                }
                val opened = panel ?: return@runBlocking false
                myPanel = opened
                withTimeoutOrNull(SOLVE_TIMEOUT_MS) {
                    try {
                        val passed = opened.solve(url, host)
                        if (passed) {
                            // The clearance belongs to the WebView agent, and it has to outlive
                            // the process like any other.
                            CloudflareClearanceStore.save(
                                host = host,
                                // The page the window is actually on: a clearance is set on the
                                // path it was earned on, and the URL we asked for is not that page
                                // when the site redirects.
                                cookieHeader = runCatching {
                                    android.webkit.CookieManager.getInstance()
                                        .getCookie(opened.currentPage ?: request.url.toString())
                                }.getOrNull(),
                                userAgent = opened.userAgent,
                                scheme = request.url.scheme,
                                path = CloudflareClearanceStore.pathFor(
                                    opened.currentPage ?: request.url.toString()
                                ),
                            )
                            // Kept for the confirm below, which runs after this panel is gone.
                            earnedOnByHost[host] =
                                opened.currentPage ?: request.url.toString()
                        }
                        passed
                    } finally {
                        // A window that gave up is the one telling him to solve it by hand: it
                        // stays up for him and releases its slot when he closes it.
                        if (opened.gaveUp) {
                            gaveUpWindow = true
                            myPanel = null
                            ChallengePanel.giveUpHost = host
                            // The pass marks the host at its own give-up; this path did not, so the
                            // host he then solved by hand was not managed: the jar answered nothing
                            // for it and the agent rewrite skipped it, and the clearance he earned
                            // was never used. The save is the same guarded one the pass does: it
                            // only writes a clearance that differs from the one the wait started
                            // with, and the real one is written when the window he solved closes.
                            CloudflareHosts.markSession(host)
                            runCatching { opened.saveEarnedClearance() }
                        } else {
                            opened.close()
                        }
                    }
                } ?: false
            }
        } catch (t: Throwable) {
            solved = false
        } finally {
            // The open may have been cancelled on the main thread after the window was built:
            // it is closed here so it cannot sit on screen holding the one-window slot.
            // Only a window this attempt built is closed here. Passing null used to mean "close
            // whatever is up", which closed the pass's window when this attempt never got one.
            if (!solved) myPanel?.let { ChallengePanel.dismissOrphan(it) }
            // A failure the memory can act on. It was read but never written on this path, so a
            // host that just gave up went the whole route again on the next request: 12 s waiting
            // for the slot, a fresh window, 35 s, another give-up, five more minutes on screen.
            // Not when he closed the window himself: that host is not a failure, it is a site he
            // declined to solve just now, and marking it failed made tapping it again show a
            // failure for ten seconds instead of a fresh window.
            // A window that gave up is his to solve, exactly as in the pass: the host is not a
            // failure, it is a site waiting for him, and stamping it made the site he had just
            // solved fail once more for ten seconds.
            if (!solved && myPanel?.closedByUser != true && !gaveUpWindow) {
                SiteMemory.markFailed(host, System.currentTimeMillis())
            }
            // The host is marked before anyone is let go, so a follower's retry is already on a
            // managed host, and the host is released whatever happened.
            if (solved) CloudflareHosts.markSession(host)
            solving.remove(host)?.complete(solved)
        }

        response.close()
        if (!solved) throw challengeNotPassed(host)
        return retry(chain, request, host)
    }

    /** One retry, with the WebView agent the clearance belongs to, and classified like any other. */
    private fun retry(chain: Interceptor.Chain, request: okhttp3.Request, host: String): Response {
        val agent = CloudflareClearanceStore.userAgentFor(host) ?: WebViewResolver.webViewUserAgent
        WebViewCookieJar.invalidate(request.url.toString())
        val retried = chain.proceed(
            if (agent.isNullOrBlank()) request
            else request.newBuilder().header("user-agent", agent).build()
        )
        // The retry is read, not trusted: a clearance that was refused must not go back to the
        // caller as if it were content.
        val body = runCatching { retried.peekBody(PEEK_BYTES).string() }.getOrNull()
        if (classifySite(retried.code, body, retried.headers.toMap()) != SiteState.CHALLENGE) {
            // The confirm, and the only place an on-demand solve becomes permanent: this request
            // came back with content, so the clearance behind it works. Without it the host was
            // managed for one session only, the next launch's jar sent no cf_clearance, and every
            // launch opened a window for a clearance the window already held: fifteen dead
            // seconds and then a failure, for ever.
            runCatching {
                // The page the window was on, and the path it set the cookie on: "/" here
                // overwrote the correct entry the solve had just written.
                val earnedOn = earnedOnByHost[host] ?: request.url.toString()
                CloudflareClearanceStore.save(
                    host = host,
                    cookieHeader = runCatching {
                        android.webkit.CookieManager.getInstance()
                            .getCookie(earnedOn)
                    }.getOrNull(),
                    userAgent = agent ?: WebViewResolver.webViewUserAgent,
                    scheme = request.url.scheme,
                    path = CloudflareClearanceStore.pathFor(earnedOn),
                )
            }
            CloudflareHosts.persistConfirmed(host)
            return retried
        }
        // The clearance did not hold: drop it and the host with it, so the next launch neither
        // sends it again nor rewrites the host's agent with nothing behind it.
        CloudflareHosts.remove(host)
        retried.close()
        throw challengeNotPassed(host)
    }

    private fun challengeNotPassed(host: String) =
        java.io.IOException("Cloudflare challenge not passed for $host")
}
