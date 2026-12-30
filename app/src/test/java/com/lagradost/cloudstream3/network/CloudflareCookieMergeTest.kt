package com.lagradost.cloudstream3.network

import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * The provider's own cookies and the clearance, on one request.
 *
 * OkHttp's BridgeInterceptor replaces a request's Cookie header with whatever the CookieJar
 * returns, so a jar that answered for a managed host silently dropped the provider's session there.
 * The jar saves now and [CloudflareCookieMerge] sends, and these are the three things that has to
 * mean: the provider's cookie survives, the store's cookies ride along once each, and a host nobody
 * manages is untouched.
 */
class CloudflareCookieMergeTest {
    private class FakeStore(private val header: String) : WebViewCookieStore {
        override fun getCookie(url: String): String = header
        override fun setCookie(url: String, header: String) = Unit
        override fun flush() = Unit
    }

    /** Records the request that would have gone out, without a socket. */
    private class RecordingChain(private val request: Request) : Interceptor.Chain {
        var sent: Request? = null

        override fun request(): Request = request

        override fun proceed(request: Request): Response {
            sent = request
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("".toResponseBody(null))
                .build()
        }

        override fun connection(): Connection? = null

        override fun call(): okhttp3.Call = throw UnsupportedOperationException("not used")

        override fun connectTimeoutMillis(): Int = 0

        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun readTimeoutMillis(): Int = 0

        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this

        override fun writeTimeoutMillis(): Int = 0

        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    private fun request(url: String, cookie: String?): Request =
        Request.Builder()
            .url(url)
            .apply { if (cookie != null) header("Cookie", cookie) }
            .build()

    private fun cookieNames(header: String?): List<String> =
        header.orEmpty().split(';').mapNotNull { part ->
            part.substringBefore('=').trim().ifEmpty { null }
        }

    @Test
    fun theProvidersCookieSurvivesAndTheClearanceRidesAlong() {
        val host = "merge-managed.example"
        CloudflareHosts.markSession(host)
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("cf_clearance=abc")))
        val chain = RecordingChain(request("https://$host/player", "session=xyz"))

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertTrue("the provider's own cookie must survive, got: $sent", sent.contains("session=xyz"))
        assertTrue("the clearance must ride along, got: $sent", sent.contains("cf_clearance=abc"))
        assertEquals("one of each and nothing repeated, got: $sent", 2, cookieNames(sent).size)
    }

    @Test
    fun theProvidersValueWinsAClashByName() {
        val host = "merge-clash.example"
        CloudflareHosts.markSession(host)
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("session=old; cf_clearance=abc")))
        val chain = RecordingChain(request("https://$host/player", "session=xyz"))

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertTrue("the provider's value wins, got: $sent", sent.contains("session=xyz"))
        assertFalse("the store's copy of the same name is not sent, got: $sent", sent.contains("session=old"))
        assertTrue("the clearance is still there, got: $sent", sent.contains("cf_clearance=abc"))
        assertEquals("no duplicate names, got: $sent", 2, cookieNames(sent).size)
    }

    @Test
    fun aRequestWithNoCookieGetsTheStoresCookies() {
        val host = "merge-empty.example"
        CloudflareHosts.markSession(host)
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("cf_clearance=abc")))
        val chain = RecordingChain(request("https://$host/player", null))

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertTrue("the clearance is sent on its own, got: $sent", sent.contains("cf_clearance=abc"))
        assertEquals("exactly one cookie, got: $sent", 1, cookieNames(sent).size)
    }

    @Test
    fun aHostNobodyManagesIsLeftExactlyAsItWas() {
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("cf_clearance=abc")))
        val chain = RecordingChain(request("https://merge-unmanaged.example/player", "session=xyz"))

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertEquals("the header is untouched, got: $sent", "session=xyz", sent)
    }

    @Test
    fun theStoresClearanceWinsOverOneTheProviderCarries() {
        // A clearance is bound to the User-Agent that earned it, and on a managed host the app
        // rewrites the agent to the WebView's, so a provider-supplied clearance cannot be valid
        // while the store's is. The store's replaces it, and every other name still goes the
        // provider's way.
        val host = "merge-clearance-clash.example"
        CloudflareHosts.markSession(host)
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("cf_clearance=fresh")))
        val chain = RecordingChain(
            request("https://$host/player", "cf_clearance=stale; session=xyz")
        )

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertTrue("the store's clearance is the one sent, got: $sent", sent.contains("cf_clearance=fresh"))
        assertFalse("the provider's stale clearance is dropped, got: $sent", sent.contains("stale"))
        assertTrue("the provider's other cookie survives, got: $sent", sent.contains("session=xyz"))
        assertEquals("no duplicate names, got: $sent", 2, cookieNames(sent).size)
    }

    @Test
    fun aTrailingSemicolonInTheProvidersHeaderDoesNotDouble() {
        // NiceHttp builds the provider's header as "a=1; b=2;", and appending to that produced
        // "a=1; b=2;; cf_clearance=abc" - a header with an empty cookie in it.
        val host = "merge-semicolon.example"
        CloudflareHosts.markSession(host)
        val merge = CloudflareCookieMerge(WebViewCookieJar(FakeStore("cf_clearance=abc")))
        val chain = RecordingChain(request("https://$host/player", "a=1; b=2;"))

        merge.intercept(chain)

        val sent = chain.sent?.header("Cookie").orEmpty()
        assertFalse("no empty cookie from a trailing semicolon, got: $sent", sent.contains(";;"))
        assertEquals(
            "the provider's two and the clearance, got: $sent",
            listOf("a", "b", "cf_clearance"),
            cookieNames(sent)
        )
    }
}
