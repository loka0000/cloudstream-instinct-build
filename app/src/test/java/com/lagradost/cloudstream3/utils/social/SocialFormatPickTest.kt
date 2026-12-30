package com.lagradost.cloudstream3.utils.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the download sheet offers, from the answers the extractor really gives.
 *
 * Facebook is the case that matters: its extractor returns sd and hd as progressive mp4s and says
 * nothing about their codecs, so a filter that insists on seeing "video" threw both away and the
 * sheet said there was nothing to download. The shapes below are copied from live yt-dlp answers.
 */
class SocialFormatPickTest {
    private fun facebook() = listOf(
        SocialDownloader.RawFormat(
            formatId = "sd", ext = "mp4", vcodec = null, acodec = null,
            fileSize = null, fileSizeApproximate = null, formatNote = null
        ),
        SocialDownloader.RawFormat(
            formatId = "hd", ext = "mp4", vcodec = null, acodec = null,
            fileSize = null, fileSizeApproximate = null, formatNote = null
        ),
    )

    @Test
    fun facebookFormatsAreOfferedEvenWithNoCodecFields() {
        val qualities = SocialDownloader.pickQualities(facebook(), audioBytes = null)
        // sorted(): "hd" before "sd". The list is sorted by id, not by quality order.
        assertEquals(listOf("hd", "sd"), qualities.map { it.formatId }.sorted())
        // Facebook gives no size, so the row says "size unknown" rather than a made-up number.
        assertTrue(qualities.all { it.bytes == null })
        // And each one is the whole file: requesting it with "+ba" would merge a second audio
        // track into a file that already has sound.
        assertTrue(qualities.all { it.hasOwnAudio })
    }

    @Test
    fun aFacebookVideoWithDashTracksStillOffersSdAndHd() {
        val formats = listOf(
            SocialDownloader.RawFormat(
                formatId = "1406037693452367a", ext = "m4a", vcodec = "none", acodec = "mp4a.40.29",
                fileSize = 900_000L, fileSizeApproximate = null, formatNote = null
            ),
        ) + facebook() + listOf(
            SocialDownloader.RawFormat(
                formatId = "1740195447241844v", ext = "mp4",
                vcodec = "vp09.00.21.08.01.02.02.02.00", acodec = "none",
                fileSize = 5_000_000L, fileSizeApproximate = null, formatNote = null
            ),
        )
        val qualities = SocialDownloader.pickQualities(formats, audioBytes = 900_000L)
        assertEquals(listOf("hd", "sd"), qualities.map { it.formatId }.sorted())
    }

    @Test
    fun anAnswerThatDeclaresVideoIsReadExactlyAsBefore() {
        val formats = listOf(
            SocialDownloader.RawFormat(
                formatId = "18", ext = "mp4", vcodec = "avc1.42001E", acodec = "mp4a.40.2",
                fileSize = 8_000_000L, fileSizeApproximate = null, formatNote = "360p"
            ),
            SocialDownloader.RawFormat(
                formatId = "140", ext = "m4a", vcodec = "none", acodec = "mp4a.40.2",
                fileSize = 1_000_000L, fileSizeApproximate = null, formatNote = null
            ),
        )
        val qualities = SocialDownloader.pickQualities(formats, audioBytes = 1_000_000L)
        assertEquals(listOf("18"), qualities.map { it.formatId })
        // It carries its own audio, so the size is the file's own and not the file plus a track.
        assertEquals(8_000_000L, qualities.single().bytes)
        assertFalse(qualities.single().approximate)
        assertTrue(qualities.single().hasOwnAudio)
        assertEquals("360p", qualities.single().label)
    }

    @Test
    fun anAudioOnlyAnswerOffersNothing() {
        val formats = listOf(
            SocialDownloader.RawFormat(
                formatId = "140", ext = "m4a", vcodec = null, acodec = null,
                fileSize = 1_000_000L, fileSizeApproximate = null, formatNote = null
            ),
        )
        assertTrue(SocialDownloader.pickQualities(formats, audioBytes = 1_000_000L).isEmpty())
    }

    @Test
    fun aWebmOnlyAnswerStaysOutOfTheList() {
        val formats = listOf(
            SocialDownloader.RawFormat(
                formatId = "webm-720", ext = "webm", vcodec = "vp9", acodec = "opus",
                fileSize = 9_000_000L, fileSizeApproximate = null, formatNote = null
            ),
        )
        assertTrue(SocialDownloader.pickQualities(formats, audioBytes = null).isEmpty())
    }

    @Test
    fun aFormatWithNoIdIsNeverOffered() {
        val formats = listOf(
            SocialDownloader.RawFormat(
                formatId = null, ext = "mp4", vcodec = "avc1", acodec = "mp4a",
                fileSize = 1_000_000L, fileSizeApproximate = null, formatNote = null
            ),
        )
        assertTrue(SocialDownloader.pickQualities(formats, audioBytes = null).isEmpty())
    }
}
