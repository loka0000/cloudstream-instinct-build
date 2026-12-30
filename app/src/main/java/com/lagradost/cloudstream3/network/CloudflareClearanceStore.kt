package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.lagradost.cloudstream3.CloudStreamApp
import org.json.JSONObject

/**
 * The clearances, kept on disk with the User-Agent they were earned with.
 *
 * A clearance is tied to the User-Agent that passed the challenge, so it is no use without it.
 * They are restored into the shared cookie store at start, before anything can make a request,
 * and they are dropped for a host only when that host just refused one.
 */
object CloudflareClearanceStore {
    /**
     * The directory of a URL, which is the path a cookie set on that page carries.
     *
     * A clearance is scoped to the path the window was on when the site set it, so saving every
     * one at "/" made the site's own check miss it on a sub-path and tell him to solve a page that
     * had already passed.
     */
    fun pathFor(url: String): String {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty()
        if (path.isEmpty() || !path.startsWith("/")) return "/"
        val cut = path.lastIndexOf('/')
        return if (cut <= 0) "/" else path.substring(0, cut)
    }

    private const val KEY = "cloudflare_clearances"

    /**
     * Its own preferences file, not the app's default one, so the backup rules can exclude this
     * one file: a cf_clearance is a credential and has no business in a cloud backup.
     */
    private const val FILE = "cloudflare_state"

    private data class Saved(
        val cookie: String,
        val userAgent: String,
        val at: Long,
        val scheme: String = "https",
        /**
         * The path it was earned on. Restoring it at "/" widened a clearance the site had scoped
         * to a sub-path, which is a different cookie as far as the site is concerned: it was sent
         * where it did not belong and not sent where it did.
         */
        val path: String = "/",
    )

    private fun prefs() = CloudStreamApp.context?.let {
        it.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE)
    }

    private fun read(): MutableMap<String, Saved> {
        val out = mutableMapOf<String, Saved>()
        val raw = prefs()?.getString(KEY, null) ?: return out
        runCatching {
            val json = JSONObject(raw)
            for (host in json.keys()) {
                val entry = json.optJSONObject(host) ?: continue
                val cookie = entry.optString("cookie")
                if (cookie.isBlank()) continue
                out[host] = Saved(
                    cookie = cookie,
                    userAgent = entry.optString("ua"),
                    at = entry.optLong("at"),
                    scheme = entry.optString("scheme").ifBlank { "https" },
                    path = entry.optString("path").ifBlank { "/" },
                )
            }
        }
        return out
    }

    private fun write(map: Map<String, Saved>) {
        val json = JSONObject()
        for ((host, entry) in map) {
            json.put(
                host,
                JSONObject()
                    .put("cookie", entry.cookie)
                    .put("ua", entry.userAgent)
                    .put("at", entry.at)
                    .put("scheme", entry.scheme)
                    .put("path", entry.path)
            )
        }
        prefs()?.edit()?.putString(KEY, json.toString())?.apply()
        invalidate()
    }

    /**
     * The parsed store, kept in memory.
     *
     * userAgentFor runs on the hot path of every request to a managed host, from the agent
     * interceptor and from the jar, and reading and parsing the whole JSON store there was disk
     * work on every provider request. The memory copy is dropped whenever the file is written.
     */
    @Volatile
    private var cached: Map<String, Saved>? = null

    private fun store(): Map<String, Saved> {
        // A reader waits for the start-up restore instead of seeing an empty store and answering
        // a request with a challenge it did not need.
        restoreOnce()
        return cached ?: read().also { cached = it }
    }

    private fun invalidate() {
        cached = null
    }

    /** The User-Agent this host's clearance was earned with, or null when there is none. */
    fun userAgentFor(host: String): String? =
        store()[host.lowercase()]?.userAgent?.takeIf { it.isNotBlank() }

    /** True when a clearance is remembered for this host. */
    fun has(host: String): Boolean = store().containsKey(host.lowercase())

    /** Remembers a clearance for a host, with the User-Agent the window was using. */
    fun save(
        host: String,
        cookieHeader: String?,
        userAgent: String?,
        scheme: String = "https",
        path: String = "/",
        now: Long = System.currentTimeMillis(),
    ) {
        val clearance = clearanceValue(cookieHeader) ?: return
        val map = read()
        map[host.lowercase()] = Saved(
            cookie = "cf_clearance=$clearance",
            userAgent = userAgent.orEmpty(),
            at = now,
            scheme = scheme.lowercase(),
            path = path.ifBlank { "/" },
        )
        write(map)
    }

    /** Forgets a host's clearance, for the one case that justifies it: the site just refused it. */
    fun remove(host: String) {
        val map = read()
        if (map.remove(host.lowercase()) != null) write(map)
    }

    /**
     * Puts the saved clearances back, once, and lets a reader wait for it.
     *
     * The restore runs on its own thread at start, so a request that beat it saw no clearance and
     * got a challenge it did not need. A reader calls this first and is answered once it is done.
     */
    fun restoreOnce() {
        if (!restoreStarted.compareAndSet(false, true)) {
            runCatching { restoreDone.await(2, java.util.concurrent.TimeUnit.SECONDS) }
            return
        }
        try {
            runCatching { restore() }
        } finally {
            restoreDone.countDown()
        }
    }

    private val restoreStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val restoreDone = java.util.concurrent.CountDownLatch(1)

    fun restore(): Int {
        val map = read()
        if (map.isEmpty()) return 0
        var restored = 0
        for ((host, entry) in map) {
            runCatching {
                // The store is the newer copy when it already holds a clearance for this host:
                // writing the one from disk over it would undo a rotation the app has seen.
                // Restored over the scheme it was earned on: a Secure cookie on an http-only
                // site is never sent, so the clearance would look saved and never work.
                // Over the path it was earned on, and with that path on the cookie: restoring it
                // at "/" widened a sub-path clearance into a different cookie.
                val origin = "${entry.scheme}://$host${entry.path}"
                val current = CookieManager.getInstance().getCookie(origin)
                if (current?.contains("cf_clearance=") != true) {
                    val secure = if (entry.scheme == "https") "; Secure" else ""
                    CookieManager.getInstance()
                        .setCookie(origin, "${entry.cookie}; Path=${entry.path}$secure")
                }
                restored++
            }
        }
        runCatching { CookieManager.getInstance().flush() }
        return restored
    }
}
