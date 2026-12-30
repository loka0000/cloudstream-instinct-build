package com.lagradost.cloudstream3.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * One User-Agent per managed host, and the same one the challenge window used.
 *
 * A clearance is tied to the User-Agent that earned it: the same cookie from a different agent is
 * refused, and the site asks again. So for the hosts the Cloudflare work manages, every request
 * carries the agent the clearance was saved with, or the WebView's own agent when this host has
 * not been saved yet. Every other host keeps whatever its provider set.
 */
class CloudflareUserAgent : Interceptor {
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
        val agent = CloudflareClearanceStore.userAgentFor(host)
            ?: WebViewResolver.webViewUserAgent
            ?: return chain.proceed(request)
        if (agent.isBlank()) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("user-agent", agent).build())
    }
}
