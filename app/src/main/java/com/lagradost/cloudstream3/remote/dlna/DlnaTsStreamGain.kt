package com.lagradost.cloudstream3.remote.dlna

import java.io.InputStream

/**
 * Something that takes the level off one audio frame and hands it back.
 *
 * The frames are the elementary stream's own: for AAC, one ADTS frame at a time. A frame that
 * cannot be rebuilt comes back null and the stream keeps the one it had - a level that fails must
 * never cost him the sound of the episode.
 */
interface DlnaAudioGain {
    fun apply(frame: ByteArray): ByteArray?

    /**
     * Asks for a smaller frame next time: true when the gain had room to give.
     *
     * A level that makes the sound longer than the frame it replaces changes the stream's length,
     * so the stream asks for less before it keeps the frame as it came.
     */
    fun shrink(): Boolean = false

    fun close() {}
}

/**
 * A transport stream with its sound rebuilt on the way through.
 *
 * Everything that is not the audio PID is passed on byte for byte and in order, so the picture
 * cannot be affected by the level. The audio PID's packets are held only until its PES is
 * complete: the frames are taken out, [gain] is applied to each, and the PES is written again with
 * the source's own header - PTS and all - so the sound stays on the picture.
 *
 * A PES that cannot be rebuilt is written out exactly as it arrived, in its own packets.
 */
class DlnaTsStreamGain(
    private val source: InputStream,
    private val gain: DlnaAudioGain,
) : InputStream() {

    private val packet = ByteArray(DlnaTsAudio.PACKET_SIZE)
    private var packetFill = 0

    /** The audio PID, once the tables have named it, and the front of the stream they live in. */
    private var audioPid = -1
    private val trackBuffer = java.io.ByteArrayOutputStream()

    /** What has been read from the source and not yet handed to the caller. */
    private val out = java.io.ByteArrayOutputStream()
    private var outBytes = ByteArray(0)
    private var outPosition = 0

    /** The audio PID's own counter, kept in one run across every packet this stream writes. */
    private var audioCounter = 0

    /**
     * True until the first PES has taken its counter from the source's own first packet.
     *
     * A run that starts at zero over a stream whose first audio packet is counter 7 is a jump on a
     * PID the set is already following. From then on the run is this stream's own: every packet
     * written - rebuilt, stuffed or passed on - takes its counter from here, so re-seeding from the
     * source later would jump by the stuffing it wrote.
     */
    private var seedCounterFromSource = true

    /** The PES being collected: its packets as they arrived, and its payload. */
    private val pendingPackets = java.io.ByteArrayOutputStream()
    private val pendingPayload = java.io.ByteArrayOutputStream()
    private var pendingCounter = -1

    private var finished = false

    /** How much of the stream's front is kept while looking for the program tables. */
    private val TRACK_SEARCH_BYTES = 16 * DlnaTsAudio.PACKET_SIZE

    override fun read(): Int {
        if (!fill()) return -1
        return outBytes[outPosition++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val take = minOf(len, outBytes.size - outPosition)
        System.arraycopy(outBytes, outPosition, b, off, take)
        outPosition += take
        return take
    }

    override fun close() {
        runCatching { gain.close() }
        source.close()
    }

    /** Puts at least one byte in the output, or says the stream is done. */
    private fun fill(): Boolean {
        while (outPosition >= outBytes.size) {
            out.reset()
            outBytes = ByteArray(0)
            outPosition = 0
            if (finished) return false
            if (!readPacket()) {
                // The source ended: a PES still open is written out before the end is reported.
                flushPending()
                finished = true
                outBytes = out.toByteArray()
                if (outBytes.isEmpty()) return false
                continue
            }
            handlePacket()
            outBytes = out.toByteArray()
        }
        return true
    }

    /** Reads one whole 188-byte packet, or reports the end of the stream. */
    private fun readPacket(): Boolean {
        while (packetFill < DlnaTsAudio.PACKET_SIZE) {
            val read = source.read(packet, packetFill, DlnaTsAudio.PACKET_SIZE - packetFill)
            if (read < 0) return false
            packetFill += read
        }
        packetFill = 0
        return true
    }

    private fun handlePacket() {
        if (packet[0].toInt() and 0xFF != 0x47) {
            // Not a packet boundary: the bytes are passed on exactly as they came.
            out.write(packet)
            return
        }
        if (audioPid < 0 && trackBuffer.size() < TRACK_SEARCH_BYTES) {
            // The tables are not in one packet: the PAT names the map, the map names the sound, and
            // they arrive in that order. The front of the stream is kept until both have been read.
            trackBuffer.write(packet)
            DlnaTsAudio.audioTrack(trackBuffer.toByteArray())?.let { audioPid = it.pid }
        }
        val pid = ((packet[1].toInt() and 0x1F) shl 8) or (packet[2].toInt() and 0xFF)
        if (audioPid < 0 || pid != audioPid) {
            out.write(packet)
            return
        }
        val payload = DlnaTsAudio.payloadOf(packet, 0)
        if (payload == null) {
            // An audio packet with no payload carries an adaptation field - a clock or a
            // discontinuity - and is passed on, in order, with only its counter kept in the run.
            pendingPackets.write(packet)
            return
        }
        val start = payload.first
        val end = payload.second
        val startsPes = end - start >= 3 &&
            packet[start] == 0.toByte() && packet[start + 1] == 0.toByte() &&
            packet[start + 2] == 1.toByte()
        if (startsPes && pendingPackets.size() > 0) {
            flushPending()
        }
        if (pendingCounter < 0) pendingCounter = packet[3].toInt() and 0x0F
        pendingPackets.write(packet)
        pendingPayload.write(packet, start, end - start)
    }

    /** Rebuilds the PES held in [pending] and writes it to the output. */
    private fun flushPending() {
        if (pendingPackets.size() == 0) return
        val startCounter = pendingCounter
        if (seedCounterFromSource && startCounter >= 0) {
            // The first PES continues the source's own counter instead of starting a new run.
            audioCounter = startCounter
            seedCounterFromSource = false
        }
        if (pendingPayload.size() == 0) {
            val only = pendingPackets.toByteArray()
            pendingPackets.reset()
            pendingCounter = -1
            var at = 0
            while (at + DlnaTsAudio.PACKET_SIZE <= only.size) {
                writeAudioPacket(only.copyOfRange(at, at + DlnaTsAudio.PACKET_SIZE))
                at += DlnaTsAudio.PACKET_SIZE
            }
            return
        }
        val packets = pendingPackets.toByteArray()
        val payload = pendingPayload.toByteArray()
        pendingPackets.reset()
        pendingPayload.reset()
        pendingCounter = -1

        // The room the source gave this PES: its own packets, each carrying 184 bytes of payload.
        // N packets hold N*184, not N*188 - comparing against the packet bytes let a PES a few
        // bytes too long through, packetizePes then wrote one more packet than the source had, and
        // the stream grew by 188 bytes each time while the player had been told the original length.
        val room = packets.size / DlnaTsAudio.PACKET_SIZE * (DlnaTsAudio.PACKET_SIZE - 4)
        var rebuilt = rebuildPayload(payload)
        var pes = rebuilt?.let { withLength(it) }
        if (pes != null && pes.size > room && gain.shrink()) {
            // The level made the PES longer than the room it has: ask for a smaller frame and build
            // the same sound again before keeping the source's own.
            rebuilt = rebuildPayload(payload)
            pes = rebuilt?.let { withLength(it) }
        }
        if (pes == null || pes.size > room) {
            // Nothing could be rebuilt, or the rebuilt sound still does not fit: this PES keeps the
            // sound it came with rather than change the stream's length.
            var at = 0
            while (at + DlnaTsAudio.PACKET_SIZE <= packets.size) {
                writeAudioPacket(packets.copyOfRange(at, at + DlnaTsAudio.PACKET_SIZE))
                at += DlnaTsAudio.PACKET_SIZE
            }
            return
        }
        // The stream comes out exactly as long as it went in: the player was told a byte count
        // before any of this ran, and a byte count that changes is a player that stops early.
        val sent = DlnaTsAudio.packetizePes(out, audioPid, pes, audioCounter, packets.size)
        // Only the packets that carry sound move the counter: a stuffing packet repeats the last
        // one, so advancing by every packet written is a jump on the next PES's first packet.
        audioCounter = (audioCounter + sent) and 0x0F
    }

    /** The frames of [payload] with the level applied, or null when nothing changed. */
    private fun rebuildPayload(payload: ByteArray): ByteArray? {
        val start = DlnaTsAudio.pesPayloadStart(payload)
        val header = payload.copyOfRange(0, start)
        val frames = DlnaAdts.frames(payload.copyOfRange(start, payload.size)) ?: return null
        val rebuilt = java.io.ByteArrayOutputStream()
        var changed = false
        for (frame in frames) {
            val level = gain.apply(frame)
            if (level == null) {
                rebuilt.write(frame)
            } else {
                rebuilt.write(level)
                changed = true
            }
        }
        return if (changed) header + rebuilt.toByteArray() else null
    }

    /**
     * An audio packet written on unchanged, with the counter the PID is now on.
     *
     * The rebuilt PES does not have the source's packet count, so the counters the source put on
     * the packets after it no longer continue the run. Every audio packet this stream writes takes
     * its counter from here instead, and the television sees one unbroken run for the PID.
     */
    private fun writeAudioPacket(packet: ByteArray) {
        if (packet.size < 4) return
        val copy = packet.copyOf()
        val carriesPayload = copy[3].toInt() and 0x10 != 0
        // A packet with no payload repeats the counter of the last one that had it: the counter
        // steps only when there is something for it to count.
        val counter = if (carriesPayload) audioCounter else (audioCounter - 1) and 0x0F
        copy[3] = ((copy[3].toInt() and 0xF0) or counter).toByte()
        if (carriesPayload) audioCounter = (audioCounter + 1) and 0x0F
        out.write(copy)
    }

    /** The PES again with its own two-byte length corrected for the new sound. */
    private fun withLength(pes: ByteArray): ByteArray {
        if (pes.size < 6) return pes
        val out = pes.copyOf()
        val length = pes.size - 6
        if (length in 0..0xFFFF) {
            out[4] = ((length shr 8) and 0xFF).toByte()
            out[5] = (length and 0xFF).toByte()
        }
        return out
    }
}
