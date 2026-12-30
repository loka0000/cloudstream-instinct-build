package com.lagradost.cloudstream3.network

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudflareClassifyTest {
    @Test
    fun anOrdinaryPageIsNormal() {
        assertEquals(
            SiteState.NORMAL,
            classifySite(200, "<html><body>Home</body></html>", emptyMap())
        )
    }

    @Test
    fun aTwoHundredWithTheInterstitialIsNeverAChallenge() {
        // A 2xx is what it says it is: the markers only count on a refusal.
        assertEquals(
            SiteState.NORMAL,
            classifySite(200, "<html><title>Just a moment...</title></html>", emptyMap())
        )
        assertEquals(
            SiteState.NORMAL,
            classifySite(200, "<p>Verifying you are human. This may take a few seconds.</p>", emptyMap())
        )
    }

    @Test
    fun aFourOhThreeWithTheChallengeScriptsIsAChallenge() {
        assertEquals(
            SiteState.CHALLENGE,
            classifySite(403, "<script>window.__cf_chl_opt = {}</script>", emptyMap())
        )
        assertEquals(
            SiteState.CHALLENGE,
            classifySite(503, "<iframe src=\"https://challenges.cloudflare.com/x\"></iframe>", emptyMap())
        )
    }

    @Test
    fun aFourOhThreeWithTheMitigatedHeaderIsAChallenge() {
        assertEquals(
            SiteState.CHALLENGE,
            classifySite(403, "forbidden", mapOf("cf-mitigated" to "challenge"))
        )
    }

    @Test
    fun aPlainForbiddenIsNotAChallenge() {
        assertEquals(SiteState.FAILED, classifySite(403, "Forbidden", emptyMap()))
        assertEquals(SiteState.FAILED, classifySite(503, "Service Unavailable", emptyMap()))
    }

    @Test
    fun aHardBlockIsNeverAChallenge() {
        assertEquals(
            SiteState.BLOCKED,
            classifySite(403, "Sorry, you have been blocked", emptyMap())
        )
        assertEquals(
            SiteState.BLOCKED,
            classifySite(
                403,
                "<div class=\"cf-error-details\">Cloudflare Ray ID</div> __cf_chl_opt",
                emptyMap()
            )
        )
        assertEquals(SiteState.BLOCKED, classifySite(403, "Error 1020 Access denied", emptyMap()))
    }

    @Test
    fun anOrdinaryPageWithTheTurnstileScriptIsNotAChallenge() {
        // Every page that embeds a Turnstile widget carries this host; it must not cost a window.
        assertEquals(
            SiteState.NORMAL,
            classifySite(200, "<script src=\"https://challenges.cloudflare.com/turnstile\"></script>", emptyMap())
        )
    }

    @Test
    fun noTwoHundredIsAChallenge() {
        for (code in listOf(200, 201, 202, 204)) {
            assertEquals(
                "code $code",
                SiteState.NORMAL,
                classifySite(code, "<title>Just a moment...</title>", emptyMap())
            )
        }
        // A block page served with a 2xx is still not something a window can be opened for.
        assertEquals(SiteState.NORMAL, classifySite(200, "you have been blocked", emptyMap()))
        // And a server error is a failure, not a challenge, whatever the body says.
        assertEquals(SiteState.FAILED, classifySite(500, "__cf_chl_opt", emptyMap()))
    }

    @Test
    fun aRedirectIsNormal() {
        assertEquals(SiteState.NORMAL, classifySite(302, "", emptyMap()))
    }

    @Test
    fun noAnswerIsAFailure() {
        assertEquals(SiteState.FAILED, classifySite(0, null, null))
        assertEquals(SiteState.FAILED, classifySite(500, "boom", emptyMap()))
    }
}
