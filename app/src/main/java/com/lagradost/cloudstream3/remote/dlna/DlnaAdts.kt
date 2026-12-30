package com.lagradost.cloudstream3.remote.dlna

/**
 * The frames inside an AAC elementary stream.
 *
 * An ADTS stream is a run of frames, each with a seven or nine byte header that states its own
 * length. The level works frame by frame, so this reads that length and cuts the stream where the
 * frames say it should be cut - a frame boundary is not something to guess at.
 */
object DlnaAdts {

    /** The frames in [payload], or null when the bytes are not an ADTS stream. */
    fun frames(payload: ByteArray): List<ByteArray>? {
        val frames = mutableListOf<ByteArray>()
        var at = 0
        while (at + 7 <= payload.size) {
            // A frame starts with twelve set bits.
            if (payload[at].toInt() and 0xFF != 0xFF || payload[at + 1].toInt() and 0xF0 != 0xF0) {
                return if (frames.isEmpty()) null else frames
            }
            val protectionAbsent = payload[at + 1].toInt() and 0x01
            val headerSize = if (protectionAbsent == 1) 7 else 9
            val length = ((payload[at + 3].toInt() and 0x03) shl 11) or
                ((payload[at + 4].toInt() and 0xFF) shl 3) or
                ((payload[at + 5].toInt() and 0xE0) shr 5)
            if (length < headerSize || at + length > payload.size) break
            frames.add(payload.copyOfRange(at, at + length))
            at += length
        }
        return if (frames.isEmpty()) null else frames
    }

    /** The raw AAC bytes of a frame, without its ADTS header. */
    fun payloadOf(frame: ByteArray): ByteArray? {
        if (frame.size < 7) return null
        val headerSize = if (frame[1].toInt() and 0x01 == 1) 7 else 9
        if (frame.size <= headerSize) return null
        return frame.copyOfRange(headerSize, frame.size)
    }

    /**
     * The frame again with [payload] as its sound.
     *
     * The header is the source's own - profile, sample rate, channel layout - with only the length
     * changed, so the television decodes it exactly as it decoded the frame before.
     */
    fun frameWith(header: ByteArray, payload: ByteArray): ByteArray {
        val out = header.copyOf()
        val length = out.size + payload.size
        out[3] = ((out[3].toInt() and 0xFC) or ((length shr 11) and 0x03)).toByte()
        out[4] = ((length shr 3) and 0xFF).toByte()
        out[5] = ((out[5].toInt() and 0x1F) or ((length and 0x07) shl 5)).toByte()
        return out + payload
    }

    /** The header of [frame], without its sound. */
    fun headerOf(frame: ByteArray): ByteArray {
        val headerSize = if (frame.size > 1 && frame[1].toInt() and 0x01 == 1) 7 else 9
        return frame.copyOfRange(0, minOf(headerSize, frame.size))
    }
}
