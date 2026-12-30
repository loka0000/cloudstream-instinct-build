package com.lagradost.cloudstream3.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The first-bytes identification, tested on bytes alone.
 *
 * A television was handed an HLS download - a run of MPEG-TS packets saved under an .mp4 name - as
 * video/mp4, and played nothing. The name and type now come from what the file actually starts
 * with, and stay as they were whenever the bytes identify nothing.
 */
class DlnaSniffTest {
    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { values[it].toByte() }

    private fun text(value: String): ByteArray = value.toByteArray(Charsets.ISO_8859_1)

    private fun transportStream(packets: Int): ByteArray {
        val out = ByteArray(packets * 188)
        for (i in 0 until packets) out[i * 188] = 0x47
        return out
    }

    @Test
    fun `a run of transport stream packets is a transport stream whatever it is called`() {
        assertEquals("ts", DlnaSniff.extension(transportStream(3)))
        assertEquals("video/mp2t", DlnaSniff.mime("ts"))
    }

    @Test
    fun `one sync byte on its own is not a container`() {
        // A single 0x47 at the front is a byte, not a container: nothing is decided from it.
        val single = ByteArray(64)
        single[0] = 0x47
        assertNull(DlnaSniff.extension(single))
    }

    @Test
    fun `the mp4 brand is read where it sits`() {
        val mp4 = bytes(0, 0, 0, 0x18) + text("ftypisom") + ByteArray(32)
        assertEquals("mp4", DlnaSniff.extension(mp4))
        assertEquals("video/mp4", DlnaSniff.mime("mp4"))
    }

    @Test
    fun `matroska and webm are told apart by their doctype`() {
        val header = bytes(0x1A, 0x45, 0xDF, 0xA3) + ByteArray(28)
        assertEquals("mkv", DlnaSniff.extension(header))
        assertEquals("webm", DlnaSniff.extension(header + text("webm") + ByteArray(20)))
        assertEquals("video/webm", DlnaSniff.mime("webm"))
    }

    @Test
    fun `flv, ogg, avi and mpeg program streams are identified`() {
        assertEquals("flv", DlnaSniff.extension(text("FLV") + ByteArray(32)))
        assertEquals("ogg", DlnaSniff.extension(text("OggS") + ByteArray(32)))
        assertEquals("avi", DlnaSniff.extension(text("RIFF") + ByteArray(4) + text("AVI ") + ByteArray(32)))
        assertEquals("mpg", DlnaSniff.extension(bytes(0, 0, 1, 0xBA) + ByteArray(32)))
        assertEquals("audio/ogg", DlnaSniff.mime("ogg"))
    }

    @Test
    fun `a playlist and a manifest are read as text`() {
        assertEquals("m3u8", DlnaSniff.extension(text("#EXTM3U\n#EXT-X-VERSION:3\n")))
        assertEquals("application/vnd.apple.mpegurl", DlnaSniff.mime("m3u8"))
        assertEquals(
            "mpd",
            DlnaSniff.extension(text("<?xml version=\"1.0\"?><MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\">"))
        )
        assertEquals("application/dash+xml", DlnaSniff.mime("mpd"))
    }

    @Test
    fun `mp3 is identified by its tag or by its frame`() {
        assertEquals("mp3", DlnaSniff.extension(text("ID3") + ByteArray(32)))
        assertEquals("mp3", DlnaSniff.extension(bytes(0xFF, 0xFB, 0x90) + ByteArray(32)))
        assertEquals("audio/mpeg", DlnaSniff.mime("mp3"))
    }

    @Test
    fun `nothing recognisable decides nothing`() {
        assertNull(DlnaSniff.extension(ByteArray(0)))
        assertNull(DlnaSniff.extension(text("this is a subtitle, not a video")))
        assertNull(DlnaSniff.extension(bytes(1, 2, 3, 4, 5, 6, 7, 8)))
    }

    @Test
    fun `an audio brand is not called a video`() {
        // The brand sits at bytes 8 to 11. An M4A download used to be renamed stream.mp4 and
        // announced as video/mp4, which a set classed as a video item.
        val m4a = bytes(0, 0, 0, 0x20) + text("ftypM4A ") + ByteArray(32)
        assertEquals("m4a", DlnaSniff.extension(m4a))
        assertEquals("audio/mp4", DlnaSniff.mime("m4a"))
        val video = bytes(0, 0, 0, 0x18) + text("ftypisom") + ByteArray(32)
        assertEquals("mp4", DlnaSniff.extension(video))
    }

    @Test
    fun `an ADTS aac file is not an mp3 frame`() {
        // 0xFF 0xF1 is ADTS AAC: the layer bits are zero, so it is not an MP3 frame. The old
        // two-byte test called it one and renamed the download stream.mp3.
        assertNull(DlnaSniff.extension(bytes(0xFF, 0xF1, 0x50, 0x80) + ByteArray(32)))
        // A real MPEG-1 Layer III frame is still an mp3.
        assertEquals("mp3", DlnaSniff.extension(bytes(0xFF, 0xFB, 0x90) + ByteArray(32)))
    }

    @Test
    fun `text that merely mentions a manifest is not a manifest`() {
        val notes = text("Subtitle notes: this file explains what an <MPD> element is.")
        assertNull(DlnaSniff.extension(notes))
        // One that starts as XML and carries the element is.
        assertEquals("mpd", DlnaSniff.extension(text("<?xml version=\"1.0\"?><MPD>")))
    }
}
