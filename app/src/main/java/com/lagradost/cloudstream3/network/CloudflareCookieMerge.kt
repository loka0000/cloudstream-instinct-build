package com.lagradost.cloudstream3.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Puts the WebView's cookies on the request without throwing the provider's own away.
 *
 * OkHttp's BridgeInterceptor asks the CookieJar and, when the jar answers, sets the request's
 * Cookie header to exactly what the jar returned - a replace, not a merge. A jar that answered for
 * a managed host therefore dropped the provider's session cookie on that host, and a site that
 * hides behind Cloudflare and needs a login is exactly where that shows up as "the site stopped
 * working" with nothing in the UI to explain it.
 *
 * So the jar only saves now, and this does the sending. It is an application interceptor, which is
 * the only layer that still sees the header the request came with: everything below it has already
 * been through the bridge. The provider's own value wins a clash by name, because it is the session
 * the site's own page was opened with - except for cf_clearance, which only the store can hold a
 * valid copy of; the store's cookies are added once each.
 *
 * Only managed hosts are touched. Every other host leaves here exactly as it arrived, with no
 * header of any kind rewritten.
 */
/** The one cookie name the store is authoritative about; see the merge below. */
private const val CLEARANCE = "cf_clearance"

class CloudflareCookieMerge(
    private val jar: WebViewCookieJar = WebViewCookieJar(),
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Read on every request: turning the feature off must not need a restart.
        if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.CLOUDFLARE_CHECK
            )
        ) {
            return chain.proceed(request)
        }
        val host = cloudflareHostKey(request.url)
        if (!CloudflareHosts.isManaged(host)) return chain.proceed(request)

        val fromStore = jar.webViewCookies(request.url)
        if (fromStore.isEmpty()) return chain.proceed(request)

        // A clearance is bound to the User-Agent that earned it, and on a managed host the agent is
        // rewritten to the WebView's, so a provider-supplied cf_clearance cannot be valid here while
        // the store's is the one that works. The store's therefore always wins that one name; every
        // other name keeps the provider's value. The provider's header is also split and rejoined,
        // because NiceHttp writes it with a trailing ';' and appending to that produced "a=1; b=2;;".
        val storeHasClearance = fromStore.any { it.name == CLEARANCE }
        val own = request.header("Cookie").orEmpty()
            .split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { part ->
                !(storeHasClearance && part.substringBefore('=').trim() == CLEARANCE)
            }
            .joinToString("; ")
        // The names the provider already sends: a cookie of the same name is not added twice, and
        // the provider's value is the one that goes.
        val ownNames = own.split(';')
            .mapNotNull { part -> part.substringBefore('=').trim().ifEmpty { null } }
            .toSet()

        val merged = buildString {
            if (own.isNotBlank()) append(own)
            for (cookie in fromStore) {
                if (cookie.name in ownNames) continue
                if (isNotEmpty()) append("; ")
                append(cookie.name).append('=').append(cookie.value)
            }
        }
        if (merged.isBlank()) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Cookie", merged).build())
    }
}
