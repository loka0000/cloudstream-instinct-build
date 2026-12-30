package com.lagradost.cloudstream3.remote

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cast proxy's decisions, tested without a socket.
 *
 * Every case here is one a review round found broken: the playlist base after a redirect, playlist
 * detection from the declared type, the type answered for a child, the name a subtitle gets, and
 * an extension that only appears in a query.
 */
class DlnaProxyRulesTest {
    @Test
    fun `a playlist line resolves against the url it came from, not the one asked for`() {
        val asked = "https://source.example/play.php?id=42"
        val redirected = "https://cdn.example/token/master.m3u8"
        assertEquals(
            "https://cdn.example/token/720p/index.m3u8",
            DlnaProxyRules.resolve(redirected, "720p/index.m3u8")
        )
        // Resolving against the address that was asked for is the defect: it invents a path.
        assertEquals(
            "https://source.example/720p/index.m3u8",
            DlnaProxyRules.resolve(asked, "720p/index.m3u8")
        )
    }

    @Test
    fun `a declared playlist is a playlist even when the url and the type say nothing`() {
        val url = "https://cdn.example/token/stream"
        assertTrue(DlnaProxyRules.isPlaylist(url, null, ExtractorLinkType.M3U8))
        assertTrue(DlnaProxyRules.isPlaylist(url, "text/plain", ExtractorLinkType.M3U8))
        // A child of that playlist is not one.
        assertFalse(DlnaProxyRules.isPlaylist("https://cdn.example/token/seg1.ts", null, null))
        // The URL alone can still say so.
        assertTrue(DlnaProxyRules.isPlaylist("https://cdn.example/a/master.m3u8", null, null))
    }

    @Test
    fun `a dash manifest is not an hls playlist`() {
        val manifest = "https://cdn.example/token/stream"
        // It used to be called a playlist and rewritten line by line, which destroyed the XML.
        assertFalse(DlnaProxyRules.isPlaylist(manifest, null, ExtractorLinkType.DASH))
        assertTrue(DlnaProxyRules.isDash(manifest, null, ExtractorLinkType.DASH))
        assertTrue(DlnaProxyRules.isDash("https://cdn.example/a/manifest.mpd", null, null))
        assertTrue(DlnaProxyRules.isDash(manifest, "application/dash+xml", null))
        // A segment of that manifest is neither.
        assertFalse(DlnaProxyRules.isDash("https://cdn.example/token/seg1.m4s", null, null))
        assertFalse(DlnaProxyRules.isDash("https://cdn.example/token/seg1.ts", null, null))
    }

    @Test
    fun `a child keeps its own type and the top level keeps the declared one`() {
        val segment = "https://cdn.example/token/seg1.ts"
        assertEquals("video/mp2t", DlnaProxyRules.mimeFor(segment))
        val master = "https://cdn.example/token/stream"
        assertEquals("application/vnd.apple.mpegurl", DlnaProxyRules.mimeFor(master, ExtractorLinkType.M3U8))
        // The declared type must not leak onto the segment's own name.
        assertEquals("video/mp2t", DlnaProxyRules.mimeFor("https://cdn.example/token/seg1.ts"))
    }

    @Test
    fun `the declared type names the root and never a child`() {
        val root = "https://cdn.example/token/stream"
        assertEquals("stream.m3u8", DlnaProxyRules.nameFor(root, false, ExtractorLinkType.M3U8))
        // A segment and a key have no extension of their own, and the declared type is not theirs.
        assertEquals(
            "stream.mp4",
            DlnaProxyRules.nameFor("https://cdn.example/token/seg1", false, ExtractorLinkType.M3U8, isRoot = false)
        )
        assertEquals(
            "stream.mp4",
            DlnaProxyRules.nameFor("https://cdn.example/key/7", false, ExtractorLinkType.M3U8, isRoot = false)
        )
        // A child that carries its own extension keeps it whatever the parent declared.
        assertEquals(
            "seg1.ts",
            DlnaProxyRules.nameFor("https://cdn.example/token/seg1.ts", false, ExtractorLinkType.M3U8, isRoot = false)
        )
    }

    @Test
    fun `an extension in the query names and types the file`() {
        val url = "https://host.example/play?file=ep.mkv&t=1"
        assertEquals("stream.mkv", DlnaProxyRules.nameFor(url, subtitle = false, type = null))
        assertEquals("video/x-matroska", DlnaProxyRules.mimeFor(url))
    }

    @Test
    fun `a subtitle is named as a subtitle`() {
        val url = "https://host.example/subtitle?id=9"
        assertEquals("stream.srt", DlnaProxyRules.nameFor(url, subtitle = true, type = null))
        // Without the flag it is the video it looks like, which is the defect this covers.
        assertEquals("stream.mp4", DlnaProxyRules.nameFor(url, subtitle = false, type = null))
    }

    @Test
    fun `a known extension is kept and an unknown one falls back to the declared type`() {
        assertEquals(
            "episode.webm",
            DlnaProxyRules.nameFor("https://host.example/v/episode.webm", false, null)
        )
        assertEquals(
            "stream.m3u8",
            DlnaProxyRules.nameFor("https://host.example/v/play", false, ExtractorLinkType.M3U8)
        )
    }

    @Test
    fun `the file path type follows the name`() {
        assertEquals("video/mp4", DlnaProxyRules.mimeForPath("stream.mp4"))
        assertEquals("video/x-flv", DlnaProxyRules.mimeForPath("stream.flv"))
        assertEquals("application/x-subrip", DlnaProxyRules.mimeForPath("stream.srt"))
        // A file with no extension is answered as mp4 rather than as an unknown file.
        assertEquals("video/mp4", DlnaProxyRules.mimeForPath("episode"))
    }

    @Test
    fun `a root declared a playlist is named a playlist even when the url ends in mp4`() {
        // The source said master playlist and the URL said .mp4: the extension used to win and the
        // set played the manifest as one chunk of video.
        assertEquals(
            "stream.m3u8",
            DlnaProxyRules.nameFor(
                "https://cdn.example/live/playlist.mp4",
                false,
                ExtractorLinkType.M3U8
            )
        )
        assertEquals(
            "stream.mpd",
            DlnaProxyRules.nameFor(
                "https://cdn.example/live/manifest.mp4",
                false,
                ExtractorLinkType.DASH
            )
        )
        // A child keeps its own extension: the declared type is the root's.
        assertEquals(
            "seg1.ts",
            DlnaProxyRules.nameFor(
                "https://cdn.example/live/seg1.ts",
                false,
                ExtractorLinkType.M3U8,
                isRoot = false
            )
        )
        // A plain video URL with a plain type is untouched.
        assertEquals(
            "episode.mp4",
            DlnaProxyRules.nameFor("https://cdn.example/v/episode.mp4", false, null)
        )
    }

    @Test
    fun `a range header is found whatever case the caller wrote it in`() {
        // The probe passed "Range" while open() looked for "range", so the probe never sent its
        // Range and every probe was a full GET of the whole episode.
        assertEquals("bytes=0-0", DlnaProxyRules.header(mapOf("Range" to "bytes=0-0"), "range"))
        assertEquals("bytes=5-", DlnaProxyRules.header(mapOf("range" to "bytes=5-"), "Range"))
        assertEquals(null, DlnaProxyRules.header(mapOf("Accept" to "*/*"), "range"))
    }

    @Test
    fun `a content range carries the total, and a head answer can leave the length out`() {
        assertEquals(12345L, DlnaProxyRules.totalFromContentRange("bytes 0-0/12345"))
        assertEquals(12345L, DlnaProxyRules.totalFromContentRange("bytes */12345"))
        // No total stated: nothing is known, which is not the same as zero.
        assertEquals(null, DlnaProxyRules.totalFromContentRange("bytes 0-0/*"))
        assertEquals(null, DlnaProxyRules.totalFromContentRange(null))

        val head = DlnaProxyRules.headWithoutLength(
            "OK",
            "video/mp4",
            mapOf("Accept-Ranges" to "bytes")
        )
        assertTrue(head.startsWith("HTTP/1.1 OK\r\n"))
        assertTrue(head.contains("Content-Type: video/mp4\r\n"))
        assertTrue(head.contains("Accept-Ranges: bytes\r\n"))
        // The whole point: no length is claimed, so no set reads -1 or 0 as the file's size.
        assertFalse(head.contains("Content-Length", ignoreCase = true))
        assertTrue(head.endsWith("\r\n\r\n"))
    }

    @Test
    fun `a downloaded file with no extension in its name gets one from its mime type`() {
        assertEquals("mp4", DlnaProxyRules.extensionForMime("video/mp4"))
        assertEquals("mkv", DlnaProxyRules.extensionForMime("video/x-matroska; charset=binary"))
        assertEquals("srt", DlnaProxyRules.extensionForMime("application/x-subrip"))
        assertEquals(null, DlnaProxyRules.extensionForMime("application/octet-stream"))
        assertEquals(null, DlnaProxyRules.extensionForMime(null))
    }

    @Test
    fun `a probe keeps its own range whatever the renderer sent`() {
        // NanoHTTPD lowercases incoming header names, so the client's range is a separate key and
        // a plain merge put it in front of the probe's: the probe was a full GET whenever the set
        // sent a Range of its own.
        val probe = DlnaProxyRules.withOwnRange(mapOf("range" to "bytes=500-", "accept" to "*/*"), "bytes=0-0")
        assertEquals("bytes=0-0", probe["Range"])
        assertEquals(1, probe.keys.count { it.equals("range", ignoreCase = true) })
        assertEquals("*/*", probe["accept"])
        // Nothing of the renderer's range is left behind.
        assertEquals(null, probe["range"])
    }

    @Test
    fun `a HEAD answer to a range is a whole-file answer`() {
        // The upstream answers a HEAD carrying a Range with 206 and the total in Content-Range;
        // announcing that total beside a 206 said the answer was one range of the file.
        assertEquals(200 to 12345L, DlnaProxyRules.headStatusAndLength(206, 12345L))
        // A plain 200 stays as it is.
        assertEquals(200 to 12345L, DlnaProxyRules.headStatusAndLength(200, 12345L))
        // An unknown size stays unknown, so the answer can state no length at all.
        assertEquals(200 to null, DlnaProxyRules.headStatusAndLength(200, null))
    }

    @Test
    fun `a length-less HEAD states only the headers it was given`() {
        // A download the provider cannot stat cannot honour a range either, so it promises none;
        // the old answer stated Accept-Ranges: bytes on every length-less HEAD.
        val bare = DlnaProxyRules.headWithoutLength("OK", "video/mp4", emptyMap())
        assertEquals(false, bare.contains("Accept-Ranges"))
        assertEquals(true, bare.contains("Content-Type: video/mp4"))
        // The streaming path still promises ranges, because upstream can honour them.
        val ranged = DlnaProxyRules.headWithoutLength("OK", null, mapOf("Accept-Ranges" to "bytes"))
        assertEquals(true, ranged.contains("Accept-Ranges: bytes"))
        // Neither states a length.
        assertEquals(false, bare.contains("Content-Length"))
        assertEquals(false, ranged.contains("Content-Length"))
    }
}
