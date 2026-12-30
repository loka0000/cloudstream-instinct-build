package com.lagradost.cloudstream3.remote.dlna

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The streaming half of the phone-side level: a transport stream goes in, the same stream comes
 * out with the sound rebuilt and the picture untouched.
 *
 * The gain here is a stand-in that marks every frame it is given, so the plumbing is proven
 * without a codec: if the video bytes survive, the frames come back changed, and the packets still
 * add up, then a real gain has only its own work left to do.
 */
class DlnaTsStreamGainTest {

    private val pmtPid = 0x1000
    private val videoPid = 0x0100
    private val audioPid = 0x0101

    /** A stand-in for the codec: it flips every payload byte it is handed. */
    private class MarkingGain : DlnaAudioGain {
        var frames = 0
        override fun apply(frame: ByteArray): ByteArray {
            frames++
            val header = DlnaAdts.headerOf(frame)
            val payload = DlnaAdts.payloadOf(frame) ?: return frame
            val flipped = ByteArray(payload.size) { (payload[it].toInt() xor 0xFF).toByte() }
            return DlnaAdts.frameWith(header, flipped)
        }
    }

    /** A stand-in for a re-encode that changes the size of every frame. */
    private class ResizingGain(private val delta: Int) : DlnaAudioGain {
        override fun apply(frame: ByteArray): ByteArray? {
            val header = DlnaAdts.headerOf(frame)
            val payload = DlnaAdts.payloadOf(frame) ?: return frame
            val size = payload.size + delta
            if (size <= 0) return frame
            return DlnaAdts.frameWith(header, ByteArray(size) { 0x99.toByte() })
        }
    }

    private fun section(tableId: Int, body: ByteArray): ByteArray {
        val length = body.size + 4
        return byteArrayOf(
            tableId.toByte(),
            (0xB0 or ((length shr 8) and 0x0F)).toByte(),
            (length and 0xFF).toByte(),
        ) + body + ByteArray(4)
    }

    private fun packet(pid: Int, payload: ByteArray, start: Boolean = true, counter: Int = 0): ByteArray {
        require(payload.size <= 184)
        val out = ByteArray(188) { 0xFF.toByte() }
        out[0] = 0x47
        out[1] = ((if (start) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
        out[2] = (pid and 0xFF).toByte()
        out[3] = (0x10 or (counter and 0x0F)).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    private fun pat(): ByteArray {
        val body = byteArrayOf(
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0x00, 0x01,
            (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte(),
        )
        return packet(0, byteArrayOf(0x00) + section(0x00, body))
    }

    private fun pmt(): ByteArray {
        val body = byteArrayOf(
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0xE0.toByte(), 0x00, 0xF0.toByte(), 0x00,
            0x0F,
            (0xE0 or ((audioPid shr 8) and 0x1F)).toByte(), (audioPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
        )
        return packet(pmtPid, byteArrayOf(0x00) + section(0x02, body))
    }

    /** One ADTS frame of [size] bytes with a recognisable body. */
    private fun frame(size: Int, marker: Int): ByteArray {
        val out = ByteArray(size) { marker.toByte() }
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte()
        out[2] = 0x50
        out[3] = ((size shr 11) and 0x03).toByte()
        out[4] = ((size shr 3) and 0xFF).toByte()
        out[5] = ((size and 0x07) shl 5).toByte()
        out[6] = 0x00
        return out
    }

    private fun pes(frames: ByteArray): ByteArray {
        val length = frames.size + 8
        return byteArrayOf(
            0, 0, 1, 0xC0.toByte(),
            (length shr 8).toByte(), (length and 0xFF).toByte(),
            0x80.toByte(), 0x00, 0x00,
        ) + frames
    }

    private fun stream(): ByteArray {
        val frames = frame(40, 0x33) + frame(40, 0x44)
        return pat() + pmt() +
            packet(videoPid, ByteArray(184) { 0x22 }) +
            packet(audioPid, pes(frames)) +
            packet(audioPid, ByteArray(20) { 0x55 }, start = false, counter = 1)
    }

    @Test
    fun `the picture comes through byte for byte and the sound is rebuilt`() {
        val bytes = stream()
        val video = packet(videoPid, ByteArray(184) { 0x22 })
        val gain = MarkingGain()

        val out = DlnaTsStreamGain(ByteArrayInputStream(bytes), gain).use { it.readBytes() }

        assertEquals(0, out.size % 188)
        // The player was told a byte count before any of this ran.
        assertEquals(bytes.size, out.size)
        for (index in out.indices step 188) {
            assertEquals(0x47, out[index].toInt() and 0xFF)
        }
        assertTrue("the video packet must be untouched", indexOf(out, video) >= 0)
        assertTrue("every frame must be handed to the gain", gain.frames == 2)
        assertTrue("the rebuilt sound must be in the stream", indexOf(out, ByteArray(20) { 0xCC.toByte() }) >= 0)
        assertTrue("the old sound must be gone", indexOf(out, ByteArray(20) { 0x33.toByte() }) < 0)
    }

    @Test
    fun `a stream with nothing the gain can rebuild is passed on as it was`() {
        val bytes = stream()
        val out = DlnaTsStreamGain(ByteArrayInputStream(bytes), object : DlnaAudioGain {
            override fun apply(frame: ByteArray): ByteArray? = null
        }).use { it.readBytes() }

        assertTrue("the sound he had must survive", indexOf(out, ByteArray(20) { 0x33.toByte() }) >= 0)
        assertEquals(0, out.size % 188)
        assertEquals(bytes.size, out.size)
    }

    @Test
    fun `the sound's counter stays in one run even when the sound is rebuilt`() {
        val out = DlnaTsStreamGain(
            ByteArrayInputStream(stream()),
            MarkingGain(),
        ).use { it.readBytes() }
        assertCountersInOneRun(out)
    }

    @Test
    fun `the counter carries on from the packet that carried sound, past the stuffing`() {
        // The first PES spans two packets and is rebuilt into one, so its second packet becomes
        // stuffing; the second PES must then take the counter after the one that carried sound,
        // not after the stuffing packet.
        val first = pes(frame(90, 0x33) + frame(90, 0x44))
        val second = pes(frame(90, 0x55) + frame(90, 0x66))
        // A PES of 189 bytes takes two packets: 184 in the first, the rest in the second.
        val bytes = pat() + pmt() +
            packet(videoPid, ByteArray(184) { 0x22 }) +
            packet(audioPid, first.copyOfRange(0, 184), counter = 0) +
            packet(audioPid, first.copyOfRange(184, first.size), start = false, counter = 1) +
            packet(audioPid, second.copyOfRange(0, 184), counter = 2) +
            packet(audioPid, second.copyOfRange(184, second.size), start = false, counter = 3)

        val out = DlnaTsStreamGain(ByteArrayInputStream(bytes), ResizingGain(-20))
            .use { it.readBytes() }

        assertEquals(0, out.size % 188)
        assertEquals(bytes.size, out.size)
        assertCountersInOneRun(out)
    }

    @Test
    fun `a rebuilt PES that would need one more packet keeps the sound it came with`() {
        // One packet holds 184 bytes of payload, not 188. A PES that grows by a few bytes is a PES
        // that needs a second packet, and a second packet the source never sent is a stream that
        // grew while the player was told the original length.
        val frames = frame(85, 0x33) + frame(85, 0x44)
        val bytes = pat() + pmt() +
            packet(videoPid, ByteArray(184) { 0x22 }) +
            packet(audioPid, pes(frames))
        val out = DlnaTsStreamGain(ByteArrayInputStream(bytes), ResizingGain(4))
            .use { it.readBytes() }

        assertEquals(0, out.size % 188)
        assertEquals(bytes.size, out.size)
        // The frame's own seven header bytes are not 0x33, so the run to look for is its body.
        assertTrue(
            "the sound he had must survive",
            indexOf(out, ByteArray(70) { 0x33.toByte() }) >= 0
        )
    }

    private fun assertCountersInOneRun(out: ByteArray) {
        val counters = mutableListOf<Pair<Boolean, Int>>()
        for (index in out.indices step 188) {
            val pid = ((out[index + 1].toInt() and 0x1F) shl 8) or (out[index + 2].toInt() and 0xFF)
            if (pid != audioPid) continue
            val carriesPayload = out[index + 3].toInt() and 0x10 != 0
            counters.add(carriesPayload to (out[index + 3].toInt() and 0x0F))
        }
        assertTrue("the sound must be in the stream", counters.isNotEmpty())
        // A demuxer drops packets on a counter it cannot follow. Every audio packet that carries
        // sound is one step from the last one that did, and a packet that carries none repeats it -
        // the counter steps only when there is a payload for it to count.
        var next = counters.first().second
        var last = -1
        for ((carriesPayload, counter) in counters) {
            if (carriesPayload) {
                assertEquals("the sound's counter must not jump", next, counter)
                last = counter
                next = (next + 1) and 0x0F
            } else if (last >= 0) {
                assertEquals("a packet with no sound must repeat the counter", last, counter)
            }
        }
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
