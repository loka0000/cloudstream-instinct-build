package com.lagradost.cloudstream3.remote.dlna

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plumbing under the phone-side level: find the audio in a transport stream, and put a
 * replacement back without disturbing the picture.
 *
 * The stream here is built to the spec rather than typed by hand: a section states its own length,
 * so the tables the test writes are the tables a real muxer writes, and a parser that disagrees
 * with them is wrong.
 */
class DlnaTsAudioTest {

    private val pmtPid = 0x1000
    private val videoPid = 0x0100
    private val audioPid = 0x0101

    /** A table section: the id, its own length, the body, and the CRC the parser skips. */
    private fun section(tableId: Int, body: ByteArray): ByteArray {
        val length = body.size + 4
        return byteArrayOf(
            tableId.toByte(),
            (0xB0 or ((length shr 8) and 0x0F)).toByte(),
            (length and 0xFF).toByte(),
        ) + body + ByteArray(4)
    }

    private fun packet(pid: Int, payload: ByteArray, start: Boolean, counter: Int = 0): ByteArray {
        require(payload.size <= 184)
        val out = ByteArray(188) { 0xFF.toByte() }
        out[0] = 0x47
        out[1] = ((if (start) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
        out[2] = (pid and 0xFF).toByte()
        out[3] = (0x10 or (counter and 0x0F)).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    /** A PAT naming one program and the PID its map is on. */
    private fun pat(): ByteArray {
        val body = byteArrayOf(
            0x00, 0x01, // transport stream id
            0xC1.toByte(), 0x00, 0x00, // version and current, section numbers
            0x00, 0x01, // program 1
            (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte(),
        )
        return packet(0, byteArrayOf(0x00) + section(0x00, body), start = true)
    }

    /** A PMT naming one AAC audio stream. */
    private fun pmt(): ByteArray {
        val body = byteArrayOf(
            0x00, 0x01, // program number
            0xC1.toByte(), 0x00, 0x00, // version and current, section numbers
            0xE0.toByte(), 0x00, // PCR pid
            0xF0.toByte(), 0x00, // program info length 0
            0x0F, // AAC in ADTS
            (0xE0 or ((audioPid shr 8) and 0x1F)).toByte(), (audioPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00, // ES info length 0
        )
        return packet(pmtPid, byteArrayOf(0x00) + section(0x02, body), start = true)
    }

    private fun videoPacket(): ByteArray = packet(videoPid, ByteArray(184) { 0x22 }, start = true)

    private fun stream(): ByteArray {
        val audio = packet(
            audioPid,
            byteArrayOf(0, 0, 1, 0xC0.toByte(), 0, 8, 0x80.toByte(), 0, 0) + ByteArray(40) { 0x33 },
            start = true,
        )
        return pat() + pmt() + videoPacket() + audio
    }

    @Test
    fun `the stream is recognised as a transport stream`() {
        assertTrue(DlnaTsAudio.looksLikeTs(stream()))
    }

    @Test
    fun `the audio stream is the one the tables name`() {
        val track = DlnaTsAudio.audioTrack(stream())

        assertNotNull(track)
        assertEquals(audioPid, track!!.pid)
        assertEquals(DlnaTsAudio.STREAM_TYPE_AAC_ADTS, track.streamType)
    }

    @Test
    fun `a stream whose tables are not there yet names no audio`() {
        val videoOnly = videoPacket() + packet(videoPid, ByteArray(184) { 0x22 }, start = false)
        assertEquals(null, DlnaTsAudio.audioTrack(videoOnly))
    }

    @Test
    fun `the replacement is written and the picture is untouched`() {
        val video = videoPacket()
        val replacement = ByteArray(300) { 0x11 }

        val rebuilt = DlnaTsAudio.rebuild(stream(), audioPid, listOf(replacement))

        assertEquals(0, rebuilt.size % 188)
        for (index in rebuilt.indices step 188) {
            assertEquals(0x47, rebuilt[index].toInt() and 0xFF)
        }
        assertTrue("the video packet must come through unchanged", indexOf(rebuilt, video) >= 0)
        var carried = 0
        for (index in rebuilt.indices step 188) {
            val pid = ((rebuilt[index + 1].toInt() and 0x1F) shl 8) or (rebuilt[index + 2].toInt() and 0xFF)
            if (pid != audioPid) continue
            for (at in index + 4 until index + 188) {
                if (rebuilt[at].toInt() and 0xFF == 0x11) carried++
            }
        }
        assertTrue("the new sound must be on the audio packets, carried=$carried", carried >= 300)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > haystack.size) return -1
        outer@ for (index in 0..haystack.size - needle.size) {
            for (offset in needle.indices) {
                if (haystack[index + offset] != needle[offset]) continue@outer
            }
            return index
        }
        return -1
    }
}
