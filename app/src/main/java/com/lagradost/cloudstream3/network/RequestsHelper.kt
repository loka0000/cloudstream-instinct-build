package com.lagradost.cloudstream3.network

import android.content.Context
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.utils.FeatureFlags
import com.lagradost.nicehttp.Requests
import com.lagradost.nicehttp.ignoreAllSSLErrors
import okhttp3.Cache
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.io.File
import java.security.Security

// Backwards compatible constructor, mark as deprecated later
fun Requests.initClient(context: Context) {
    // The app's own client always carries the Cloudflare work. The no-cloudflare build exists for
    // the image loader, which builds a client per fetch; going through it here dropped the jar and
    // the interceptors for the rest of the session the moment a DNS or auto-download setting
    // rebuilt the client, with nothing in the UI saying the feature had gone.
    this.baseClient = buildDefaultClient(context, false, cloudflare = true)
}

/** Only use ignoreSSL if you know what you are doing*/
fun Requests.initClient(context: Context, ignoreSSL: Boolean = false) {
    this.baseClient = buildDefaultClient(context, ignoreSSL)
}


// Backwards compatible constructor, mark as deprecated later
fun buildDefaultClient(context: Context): OkHttpClient {
    // The image loader builds a client per fetch; the Cloudflare work must not ride on it.
    return buildDefaultClient(context, false, cloudflare = false)
}

/** Only use ignoreSSL if you know what you are doing*/
fun buildDefaultClient(
    context: Context,
    ignoreSSL: Boolean = false,
    cloudflare: Boolean = true,
): OkHttpClient {
    safe { Security.insertProviderAt(Conscrypt.newProvider(), 1) }
    
    val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
    val dns = settingsManager.getInt(context.getString(R.string.dns_key), 0)
    val baseClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .apply {
            if (ignoreSSL) {
                ignoreAllSSLErrors()
            }
            // Cloudflare step 1: the client and the WebViews share one cookie store, so a
            // clearance a window earns is what the app sends. Behind the switch, because it
            // touches every request in the app.
            if (cloudflare) {
                // One jar for both jobs: it saves what a window earns, and the merge interceptor
                // below reads the same store. It is not used for answering requests any more -
                // BridgeInterceptor replaces the Cookie header with whatever a jar returns, which
                // dropped a provider's own session on a managed host.
                val webViewJar = WebViewCookieJar()
                cookieJar(webViewJar)
                // The solve interceptor goes FIRST: it decides whether a host becomes managed,
                // and the agent interceptor behind it then applies to the retry as well. Both
                // read the switch on every request, so turning it off needs no restart.
                addInterceptor(CloudflareSolveInterceptor())
                addInterceptor(CloudflareUserAgent())
                // Last, so it sees the request as the two above left it, and before the bridge,
                // which is the only place the provider's own Cookie header is still visible.
                addInterceptor(CloudflareCookieMerge(webViewJar))
            }
        }
        .cache(
            // Note that you need to add a ResponseInterceptor to make this 100% active.
            // The server response dictates if and when stuff should be cached.
            Cache(
                directory = File(context.cacheDir, "http_cache"),
                maxSize = 50L * 1024L * 1024L // 50 MiB
            )
        ).apply {
            when (dns) {
                1 -> addGoogleDns()
                2 -> addCloudFlareDns()
//                3 -> addOpenDns()
                4 -> addAdGuardDns()
                5 -> addDNSWatchDns()
                6 -> addQuad9Dns()
                7 -> addDnsSbDns()
                8 -> addCanadianShieldDns()
            }
        }
        // Needs to be build as otherwise the other builders will change this object
        .build()
    return baseClient
}

private val DEFAULT_HEADERS = mapOf("user-agent" to USER_AGENT)

/**
 * Set headers > Set cookies > Default headers > Default Cookies
 * TODO REMOVE AND REPLACE WITH NICEHTTP
 */
fun getHeaders(
    headers: Map<String, String>,
    cookie: Map<String, String>
): Headers {
    val cookieMap =
        if (cookie.isNotEmpty()) mapOf(
            "Cookie" to cookie.entries.joinToString(" ") {
                "${it.key}=${it.value};"
            }) else mapOf()
    val tempHeaders = (DEFAULT_HEADERS + headers + cookieMap)
    return tempHeaders.toHeaders()
}