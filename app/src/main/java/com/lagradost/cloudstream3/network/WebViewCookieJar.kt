package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * The three calls the jar makes on a WebView cookie store. Behind an interface so the jar's
 * parsing and writing can be tested without a WebView.
 */
interface WebViewCookieStore {
    fun getCookie(url: String): String?
    fun setCookie(url: String, header: String)
    fun flush()
}

/** The real store: the one every WebView in the app already reads and writes. */
object AndroidWebViewCookieStore : WebViewCookieStore {
    override fun getCookie(url: String): String? =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()

    override fun setCookie(url: String, header: String) {
        runCatching { CookieManager.getInstance().setCookie(url, header) }
    }

    override fun flush() {
        runCatching { CookieManager.getInstance().flush() }
    }
}

/**
 * One cookie store for the HTTP client and the WebViews.
 *
 * A clearance earned in a WebView has to reach the request that needs it. The store here is the
 * CookieManager every WebView in the app uses, so what a window earns is what the app sends.
 *
 * What OkHttp actually does matters here: its BridgeInterceptor asks this jar for a host, and when
 * the jar returns any cookies it replaces the request's own Cookie header with them. So this jar
 * answers nothing at all - see [loadForRequest] - and the cookies are merged onto the request by
 * [CloudflareCookieMerge], which is the only layer that can still see the header the provider set.
 * Saving is unchanged: what a window earns is written into the store here.
 */
class WebViewCookieJar(
    private val store: WebViewCookieStore = AndroidWebViewCookieStore,
) : CookieJar {
    private data class Cached(val header: String, val at: Long)


    /**
     * Nothing is answered here, on purpose.
     *
     * OkHttp's BridgeInterceptor asks this jar and, when it answers, sets the request's Cookie
     * header to exactly what came back - a replace, not a merge. Answering here therefore dropped
     * a provider's own session cookies on every managed host, which is the one kind of site that
     * both hides behind Cloudflare and needs a login. What a window earns is still saved through
     * [saveFromResponse]; the sending is done by [CloudflareCookieMerge], which can see the header
     * the request came with and merges the two.
     */
    override fun loadForRequest(url: HttpUrl): List<Cookie> = emptyList()

    /**
     * The cookies the shared WebView store holds for [url], de-duplicated by name.
     *
     * Only the managed hosts are answered for, so a provider's own cookies on any other host are
     * never touched by anything here.
     */
    internal fun webViewCookies(url: HttpUrl): List<Cookie> {
        // The switch is read here, not only when the client was built.
        if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_CHECK
            )
        ) {
            return emptyList()
        }
        // A host nobody is managing for Cloudflare gets nothing, so its provider keeps its own
        // cookies and its own session.
        val host = cloudflareHostKey(url)
        if (!CloudflareHosts.isManaged(host)) return emptyList()
        val header = cookieHeader(url)
        if (header.isEmpty()) return emptyList()
        // De-duplicated by name: a clearance can be in the store twice, at the root from our own
        // save and at the sub-path from the WebView's copy, and two cf_clearance cookies on one
        // request is a header no site should have to make sense of.
        val seen = mutableSetOf<String>()
        return header.split(';')
            .mapNotNull { part -> parse(url, part) }
            .filter { cookie -> seen.add(cookie.name) }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        // Ordinary browsing does not write into the store: only the managed hosts do.
        val host = cloudflareHostKey(url)
        if (!CloudflareHosts.isManaged(host)) return
        val now = System.currentTimeMillis()
        var clearance = false
        for (cookie in cookies) {
            store.setCookie(url.toString(), setCookieHeader(cookie, now))
            if (cookie.name == CLEARANCE) {
                clearance = true
                // A clearance seen here is the newest one there is, and it has to reach the copy
                // the next launch restores, or that copy puts an older one back over it. It is
                // only worth keeping with the agent that earned it, which a managed host already
                // has; without one there is nothing to write.
                CloudflareClearanceStore.userAgentFor(host)?.let { knownAgent ->
                    CloudflareClearanceStore.save(
                        host = host,
                        cookieHeader = "$CLEARANCE=${cookie.value}",
                        userAgent = knownAgent,
                        scheme = url.scheme,
                        // The cookie's own Path, which is the only place it is stated. Left out,
                        // it was written as Path=/ and a scoped clearance came back widened.
                        path = cookie.path.ifBlank { "/" },
                    )
                }
            }
        }
        // What the store now holds is what the next request must see.
        cache.remove(url.toString())
        // The clearance is the one cookie that has to outlive the process, so it is written
        // through now rather than waiting for whatever flush comes next.
        if (clearance) store.flush()
    }

    private fun cookieHeader(url: HttpUrl): String {
        val key = url.toString()
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now - it.at < CACHE_MS) return it.header }
        val fresh = runCatching { store.getCookie(key) }.getOrNull().orEmpty()
        // A long browse asks about thousands of URLs; the cache is a short cut, not a record.
        if (cache.size > CACHE_LIMIT) cache.clear()
        cache[key] = Cached(fresh, now)
        return fresh
    }

    private fun parse(url: HttpUrl, part: String): Cookie? {
        val trimmed = part.trim()
        if (trimmed.isEmpty()) return null
        val split = trimmed.indexOf('=')
        if (split <= 0) return null
        val name = trimmed.substring(0, split).trim()
        val value = trimmed.substring(split + 1).trim()
        if (name.isEmpty() || value.isEmpty()) return null
        return runCatching {
            Cookie.Builder()
                .name(name)
                .value(value)
                // The store hands back a flat name=value list, with no domain or expiry on it.
                .hostOnlyDomain(url.host)
                .path("/")
                .apply { if (url.isHttps) secure() }
                .expiresAt(Long.MAX_VALUE)
                .build()
        }.getOrNull()
    }

    private fun setCookieHeader(cookie: Cookie, now: Long): String = buildString {
        append(cookie.name).append('=').append(cookie.value)
        append("; Path=").append(cookie.path.ifEmpty { "/" })
        if (!cookie.hostOnly && cookie.domain.isNotBlank()) {
            append("; Domain=").append(cookie.domain)
        }
        // A session cookie stays a session cookie. OkHttp gives a Set-Cookie with no expiry a
        // Long.MAX_VALUE expiresAt and persistent = false, and writing Max-Age from that turned
        // every cookie a managed host set into a disk cookie lasting about 292 million years.
        if (!cookie.persistent) {
            // No Max-Age: the store keeps it for the life of the process, as the server asked.
        } else if (cookie.expiresAt <= now) {
            append("; Max-Age=0")
        } else {
            append("; Max-Age=").append(((cookie.expiresAt - now) / 1000L).coerceAtLeast(1L))
        }
        if (cookie.secure) append("; Secure")
        if (cookie.httpOnly) append("; HttpOnly")
    }

    companion object {
        /** Shared by every client, so a solve can drop what the store said a moment ago. */
        private val cache = ConcurrentHashMap<String, Cached>()

        /** Forget what the store said about this URL, so the next request reads it again. */
        fun invalidate(url: String) {
            // The cache is keyed by the canonical HttpUrl string, so a raw mainUrl such as
            // "https://site.com" missed the entry "https://site.com/" and left a pre-solve header
            // in place for up to a second.
            val key = runCatching { url.toHttpUrl().toString() }.getOrNull() ?: url
            cache.remove(key)
        }

        const val CLEARANCE = "cf_clearance"

        /** How long a host's cookie header is reused before the store is asked again. */
        const val CACHE_MS = 1_000L
        const val CACHE_LIMIT = 512
    }
}
