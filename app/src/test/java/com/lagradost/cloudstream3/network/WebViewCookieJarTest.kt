package com.lagradost.cloudstream3.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebViewCookieJarTest {
    private class FakeStore : WebViewCookieStore {
        val held = mutableMapOf<String, String>()
        val written = mutableListOf<Pair<String, String>>()
        var flushes = 0

        override fun getCookie(url: String): String? = held[url]

        override fun setCookie(url: String, header: String) {
            written += url to header
        }

        override fun flush() {
            flushes++
        }
    }

    @Before
    fun theJarOnlyAnswersForManagedHosts() {
        // The jar is scoped to the hosts the Cloudflare work manages, so a test about cookies
        // has to say which host is managed.
        CloudflareHosts.replaceAll(setOf("site.example"))
        // Every test below uses its own path on that host. The jar caches what the store said for
        // a URL for a second, in a map shared by every client, so two tests on one URL answer each
        // other's question - and one of them then passes or fails on the order they ran in.
    }

    private fun cookie(
        name: String,
        value: String,
        host: String = "site.example",
        expiresAt: Long = System.currentTimeMillis() + 86_400_000L,
    ) = Cookie.Builder()
        .name(name)
        .value(value)
        .hostOnlyDomain(host)
        .path("/")
        .expiresAt(expiresAt)
        .build()

    @Test
    fun theCookieJarItselfAnswersNothing() {
        // OkHttp's BridgeInterceptor replaces a request's Cookie header with whatever the jar
        // returns, so answering here dropped a provider's own session on a managed host. The jar
        // only saves now; CloudflareCookieMerge sends, and these tests exercise the same store
        // through the entry point that is left.
        val store = FakeStore()
        store.held["https://site.example/t-theCookieJarItselfAnswersNothing"] = "cf_clearance=abc"
        val jar = WebViewCookieJar(store)

        assertTrue(
            "the jar must not answer for a request any more",
            jar.loadForRequest("https://site.example/t-theCookieJarItselfAnswersNothing".toHttpUrl()).isEmpty()
        )
        assertEquals(
            "the store is still read through webViewCookies",
            "abc",
            jar.webViewCookies("https://site.example/t-theCookieJarItselfAnswersNothing".toHttpUrl()).single().value
        )
    }

    @Test
    fun whatTheStoreHoldsIsWhatTheRequestSends() {
        val store = FakeStore()
        store.held["https://site.example/t-whatTheStoreHoldsIsWhatTheRequestSends"] = "cf_clearance=abc; session=1"
        val sent = WebViewCookieJar(store).webViewCookies("https://site.example/t-whatTheStoreHoldsIsWhatTheRequestSends".toHttpUrl())

        assertEquals(listOf("cf_clearance", "session"), sent.map { it.name })
        assertEquals(listOf("abc", "1"), sent.map { it.value })
        assertTrue(sent.all { it.secure })
    }

    @Test
    fun aPlainHttpRequestGetsNoSecureCookie() {
        val store = FakeStore()
        store.held["http://site.example/t-aPlainHttpRequestGetsNoSecureCookie"] = "a=1"
        val sent = WebViewCookieJar(store).webViewCookies("http://site.example/t-aPlainHttpRequestGetsNoSecureCookie".toHttpUrl())

        assertEquals(1, sent.size)
        assertTrue(!sent[0].secure)
    }

    @Test
    fun aClearanceFromAResponseIsWrittenThroughAtOnce() {
        val store = FakeStore()
        val jar = WebViewCookieJar(store)
        val url = "https://site.example/t-aClearanceFromAResponseIsWrittenThroughAtOnce/".toHttpUrl()
        jar.saveFromResponse(url, listOf(cookie("cf_clearance", "abc")))

        assertEquals(1, store.written.size)
        assertEquals(url.toString(), store.written[0].first)
        assertTrue(store.written[0].second.startsWith("cf_clearance=abc; Path=/"))
        assertEquals(1, store.flushes)
    }

    @Test
    fun anyOtherCookieIsWrittenWithoutAFlush() {
        val store = FakeStore()
        WebViewCookieJar(store).saveFromResponse(
            "https://site.example/t-anyOtherCookieIsWrittenWithoutAFlush/".toHttpUrl(),
            listOf(cookie("session", "1"))
        )

        assertEquals(1, store.written.size)
        assertEquals(0, store.flushes)
    }

    @Test
    fun anExpiredCookieIsWrittenAsMaxAgeZero() {
        val store = FakeStore()
        WebViewCookieJar(store).saveFromResponse(
            "https://site.example/t-anExpiredCookieIsWrittenAsMaxAgeZero/".toHttpUrl(),
            listOf(cookie("cf_clearance", "old", expiresAt = 1L))
        )

        assertTrue(store.written[0].second.contains("Max-Age=0"))
    }

    @Test
    fun aCookieJustSavedIsSentOnTheNextRequest() {
        val store = FakeStore()
        val jar = WebViewCookieJar(store)
        val url = "https://site.example/t-aCookieJustSavedIsSentOnTheNextRequest/".toHttpUrl()

        assertTrue(jar.webViewCookies(url).isEmpty())
        jar.saveFromResponse(url, listOf(cookie("cf_clearance", "abc")))
        store.held[url.toString()] = "cf_clearance=abc"

        assertEquals("abc", jar.webViewCookies(url).single().value)
    }

    @Test
    fun nothingIsSentToAnotherHost() {
        val store = FakeStore()
        store.held["https://site.example/t-nothingIsSentToAnotherHost/"] = "cf_clearance=abc"
        val jar = WebViewCookieJar(store)

        assertTrue(jar.webViewCookies("https://other.example/".toHttpUrl()).isEmpty())
    }

    @Test
    fun aBrokenStoreEntryIsSkippedInsteadOfFailingTheRequest() {
        val store = FakeStore()
        store.held["https://site.example/t-aBrokenStoreEntryIsSkippedInsteadOfFailingTheRequest/"] = "garbage; =empty; good=1"
        val sent = WebViewCookieJar(store).webViewCookies("https://site.example/t-aBrokenStoreEntryIsSkippedInsteadOfFailingTheRequest/".toHttpUrl())

        assertEquals(listOf("good"), sent.map { it.name })
        assertNull(sent.firstOrNull { it.name.isEmpty() })
    }
}
