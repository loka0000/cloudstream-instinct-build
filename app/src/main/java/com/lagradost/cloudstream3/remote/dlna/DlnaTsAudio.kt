package com.lagradost.cloudstream3.remote.dlna

/**
 * The audio inside an MPEG-TS stream, found and replaced without touching the picture.
 *
 * This is the layer the phone-side level stands on. A television that is loud at its lowest step
 * has no finer volume to give, so the level has to be taken off the bytes on their way through the
 * phone. The picture must not be re-encoded for that: every video packet is copied exactly as it
 * arrived, and only the packets of the audio PID are rebuilt with new sound in them.
 *
 * Nothing here decodes or encodes anything - that is [DlnaAacGain]'s job. This file is the plumbing
 * that finds the audio stream, takes it out of its packets, and puts a replacement back in a way a
 * renderer will play: new PES headers, the packets re-split to 188 bytes, the continuity counter
 * kept right, and the last packet stuffed so the length still adds up.
 */
object DlnaTsAudio {

    /** One packet of a transport stream. */
    const val PACKET_SIZE = 188

    /** The PID a stream's program tables are on. */
    private const val PAT_PID = 0

    /** A stream type of 0x0F is AAC in ADTS, the one this can rebuild. */
    const val STREAM_TYPE_AAC_ADTS = 0x0F

    /** The audio elementary stream a transport stream carries. */
    data class AudioTrack(val pid: Int, val streamType: Int)

    /** True when these bytes begin with transport-stream packets. */
    fun looksLikeTs(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Boolean {
        if (to - from < PACKET_SIZE) return false
        // A sync byte at the start and at least two more packets later: one 0x47 can be a coincidence.
        if (bytes[from].toInt() and 0xFF != 0x47) return false
        var seen = 0
        var index = from
        while (index + PACKET_SIZE <= to && seen < 3) {
            if (bytes[index].toInt() and 0xFF == 0x47) seen++
            index += PACKET_SIZE
        }
        return seen >= 2
    }

    /**
     * The first audio stream the program tables name, or null when the tables are not in [bytes].
     *
     * The tables are small and at the front of a stream, so the first few packets are enough. A
     * stream whose tables have not arrived yet is not a stream without audio: the caller keeps
     * reading until it has an answer.
     */
    fun audioTrack(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): AudioTrack? {
        val pmtPid = programMapPid(bytes, from, to) ?: return null
        var index = from
        while (index + PACKET_SIZE <= to) {
            val packet = index
            index += PACKET_SIZE
            if (bytes[packet].toInt() and 0xFF != 0x47) continue
            val pid = ((bytes[packet + 1].toInt() and 0x1F) shl 8) or (bytes[packet + 2].toInt() and 0xFF)
            if (pid != pmtPid) continue
            val payload = payloadOf(bytes, packet) ?: continue
            // The section starts after the pointer field, which says how many bytes to skip.
            val pointer = bytes[payload.first].toInt() and 0xFF
            return audioInPmt(bytes, payload.first + 1 + pointer, payload.second)
        }
        return null
    }

    /** The PID the PAT says the program's map is on. */
    private fun programMapPid(bytes: ByteArray, from: Int, to: Int): Int? {
        var index = from
        while (index + PACKET_SIZE <= to) {
            val packet = index
            index += PACKET_SIZE
            if (bytes[packet].toInt() and 0xFF != 0x47) continue
            val pid = ((bytes[packet + 1].toInt() and 0x1F) shl 8) or (bytes[packet + 2].toInt() and 0xFF)
            if (pid != PAT_PID) continue
            val payload = payloadOf(bytes, packet) ?: continue
            // The section starts after the pointer field, which says how many bytes to skip.
            val pointer = bytes[payload.first].toInt() and 0xFF
            val section = payload.first + 1 + pointer
            // table id, section length, transport stream id, version, section numbers: eight bytes
            // before the first program entry.
            var at = section + 8
            val end = minOf(payload.second, section + 3 + sectionLength(bytes, section))
            while (at + 4 <= end) {
                val program = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
                val mapPid = ((bytes[at + 2].toInt() and 0x1F) shl 8) or (bytes[at + 3].toInt() and 0xFF)
                if (program != 0) return mapPid
                at += 4
            }
        }
        return null
    }

    /** The section length a table states, at the two bytes after its table id. */
    private fun sectionLength(bytes: ByteArray, section: Int): Int {
        if (section + 2 >= bytes.size) return 0
        return ((bytes[section + 1].toInt() and 0x0F) shl 8) or (bytes[section + 2].toInt() and 0xFF)
    }

    /** The audio stream the program map names, if it names one this can rebuild. */
    private fun audioInPmt(bytes: ByteArray, from: Int, to: Int): AudioTrack? {
        // table id, section length, program number, version, section numbers, PCR PID and the
        // program info length: twelve bytes before the first stream entry.
        var at = from + 12
        val end = minOf(to, from + 3 + sectionLength(bytes, from))
        while (at + 5 <= end) {
            val streamType = bytes[at].toInt() and 0xFF
            val pid = ((bytes[at + 1].toInt() and 0x1F) shl 8) or (bytes[at + 2].toInt() and 0xFF)
            val esInfoLength = ((bytes[at + 3].toInt() and 0x0F) shl 8) or (bytes[at + 4].toInt() and 0xFF)
            if (streamType == STREAM_TYPE_AAC_ADTS) return AudioTrack(pid, streamType)
            at += 5 + esInfoLength
        }
        return null
    }

    /** Where a packet's payload starts and ends, or null for a packet that carries none. */
    internal fun payloadOf(bytes: ByteArray, packet: Int): Pair<Int, Int>? {
        val control = (bytes[packet + 3].toInt() shr 4) and 0x03
        // 1 is payload only, 3 is adaptation field then payload; 0 and 2 carry no payload.
        if (control != 1 && control != 3) return null
        var start = packet + 4
        if (control == 3) start += 1 + (bytes[packet + 4].toInt() and 0xFF)
        if (start >= packet + PACKET_SIZE) return null
        return start to packet + PACKET_SIZE
    }

    /**
     * Rebuilds the stream with [payloads] in place of the audio it carried.
     *
     * [payloads] is one entry per audio PES, in order, each the elementary bytes that replace that
     * PES's own. Video packets are copied byte for byte, including their continuity counters; the
     * audio PID gets new packets with the PES header rebuilt around the replacement and the counter
     * advanced the way a muxer does.
     */
    fun rebuild(
        packets: ByteArray,
        audioPid: Int,
        payloads: List<ByteArray>,
        streamId: Int = 0xC0,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream(packets.size + 188 * payloads.size)
        val audio = java.io.ByteArrayOutputStream()
        var counter = -1
        var nextPayload = 0
        var index = 0
        while (index + PACKET_SIZE <= packets.size) {
            val packet = index
            index += PACKET_SIZE
            if (packets[packet].toInt() and 0xFF != 0x47) continue
            val pid = ((packets[packet + 1].toInt() and 0x1F) shl 8) or (packets[packet + 2].toInt() and 0xFF)
            if (pid != audioPid) {
                out.write(packets, packet, PACKET_SIZE)
                continue
            }
            if (counter < 0) counter = (packets[packet + 3].toInt() and 0x0F)
            val payload = payloadOf(packets, packet)
            if (payload == null) continue
            val start = payload.first
            val end = payload.second
            // A PES starts with 00 00 01: everything up to the next one belongs to this PES.
            if (end - start >= 3 &&
                packets[start] == 0.toByte() && packets[start + 1] == 0.toByte() &&
                packets[start + 2] == 1.toByte()
            ) {
                if (audio.size() > 0) {
                    val replacement = payloads.getOrNull(nextPayload)
                    if (replacement != null) {
                        val written = writePes(out, audioPid, streamId, replacement, counter)
                        counter = (counter + written) and 0x0F
                        nextPayload++
                    } else {
                        out.write(audio.toByteArray())
                    }
                    audio.reset()
                }
            }
            audio.write(packets, start, end - start)
        }
        if (audio.size() > 0) {
            val replacement = payloads.getOrNull(nextPayload)
            if (replacement != null) writePes(out, audioPid, streamId, replacement, counter)
            else out.write(audio.toByteArray())
        }
        return out.toByteArray()
    }

    /** One PES holding [payload], split into as many 188-byte packets as it needs. */
    private fun writePes(
        out: java.io.ByteArrayOutputStream,
        pid: Int,
        streamId: Int,
        payload: ByteArray,
        counter: Int,
    ): Int {
        val header = pesHeader(streamId, payload.size)
        val total = header.size + payload.size
        var sent = 0
        var first = true
        var cc = counter
        var packets = 0
        while (sent < total) {
            val packet = ByteArray(PACKET_SIZE) { 0xFF.toByte() }
            packet[0] = 0x47
            packet[1] = ((if (first) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
            packet[2] = (pid and 0xFF).toByte()
            val room = PACKET_SIZE - 4
            val take = minOf(room, total - sent)
            val stuffing = room - take
            var at = 4
            if (stuffing > 0) {
                // An adaptation field fills the rest of the packet, which is how a muxer pads.
                packet[3] = (0x30 or (cc and 0x0F)).toByte()
                packet[4] = (stuffing - 1).toByte()
                at = 4 + stuffing
            } else {
                packet[3] = (0x10 or (cc and 0x0F)).toByte()
            }
            var copied = 0
            while (copied < take) {
                val absolute = sent + copied
                packet[at + copied] =
                    if (absolute < header.size) header[absolute] else payload[absolute - header.size]
                copied++
            }
            out.write(packet)
            sent += take
            first = false
            cc = (cc + 1) and 0x0F
            packets++
        }
        return packets
    }

    /**
     * Splits a complete PES - its own header included - into 188-byte packets.
     *
     * The header is kept exactly as the source wrote it, PTS and all, because that timestamp is
     * what keeps the sound on the picture. Only the payload after it is new.
     */
    internal fun packetizePes(
        out: java.io.ByteArrayOutputStream,
        pid: Int,
        pes: ByteArray,
        counter: Int,
        limit: Int = -1,
    ): Int {
        var sent = 0
        var first = true
        var cc = counter
        var packets = 0
        var carrying = 0
        while (sent < pes.size) {
            val packet = ByteArray(PACKET_SIZE) { 0xFF.toByte() }
            packet[0] = 0x47
            packet[1] = ((if (first) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
            packet[2] = (pid and 0xFF).toByte()
            val room = PACKET_SIZE - 4
            val take = minOf(room, pes.size - sent)
            val stuffing = room - take
            var at = 4
            if (stuffing > 0) {
                packet[3] = (0x30 or (cc and 0x0F)).toByte()
                packet[4] = (stuffing - 1).toByte()
                at = 4 + stuffing
            } else {
                packet[3] = (0x10 or (cc and 0x0F)).toByte()
            }
            System.arraycopy(pes, sent, packet, at, take)
            out.write(packet)
            sent += take
            first = false
            cc = (cc + 1) and 0x0F
            packets++
            carrying++
        }
        // A caller that has to keep the stream's length - a proxy that told the set how many bytes
        // are coming - gets the difference back as packets that carry nothing but their own
        // adaptation field, which a demuxer skips without a word.
        if (limit > packets * PACKET_SIZE) {
            while (packets * PACKET_SIZE < limit) {
                val stuffing = ByteArray(PACKET_SIZE) { 0xFF.toByte() }
                stuffing[0] = 0x47
                stuffing[1] = ((pid shr 8) and 0x1F).toByte()
                stuffing[2] = (pid and 0xFF).toByte()
                stuffing[3] = (0x20 or ((cc - 1) and 0x0F)).toByte()
                stuffing[4] = (PACKET_SIZE - 5).toByte()
                out.write(stuffing)
                packets++
            }
        }
        // The packets that carry sound, not every packet written: the caller keeps the PID's
        // counter in one run, and a stuffing packet repeats the counter instead of advancing it.
        return carrying
    }

    /** The payload of a PES, after its own header, and where that payload starts. */
    internal fun pesPayloadStart(pes: ByteArray): Int {
        if (pes.size < 9) return 0
        if (pes[0] != 0.toByte() || pes[1] != 0.toByte() || pes[2] != 1.toByte()) return 0
        val headerDataLength = pes[8].toInt() and 0xFF
        return minOf(9 + headerDataLength, pes.size)
    }

    /** A PES header for [size] bytes of payload; length zero when it does not fit in 16 bits. */
    private fun pesHeader(streamId: Int, size: Int): ByteArray {
        val length = size + 8
        val bounded = if (length > 0xFFFF) 0 else length
        return byteArrayOf(
            0, 0, 1,
            streamId.toByte(),
            (bounded shr 8).toByte(), (bounded and 0xFF).toByte(),
            0x80.toByte(), 0x00, 0x00,
        )
    }
}
