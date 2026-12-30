package com.lagradost.cloudstream3.remote

/**
 * What the first bytes of a file say it is.
 *
 * Two defects needed this: a link whose playlist nature only shows up in the answer rather than in
 * its address, and an HLS download, which is a run of MPEG-TS packets saved under an .mp4 name - so
 * a television was handed transport stream bytes announced as video/mp4 and played nothing.
 *
 * The bytes decide only when they identify a container. Anything else is inconclusive, and the name
 * and type stay exactly what they were.
 */
internal object DlnaSniff {
    /** How much of a file is read to identify it. */
    const val BYTES = 2048

    /** The extension the bytes identify, or null when they identify nothing. */
    fun extension(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        // The text containers first: a playlist and a manifest are text, and their signature is a
        // word rather than a byte pattern.
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1)
            .trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (head.startsWith("#EXTM3U")) return "m3u8"
        // A manifest is XML that starts as XML. Matching <MPD anywhere in the first half kilobyte
        // typed any text file that mentioned it as a DASH manifest.
        val looksXml = head.startsWith("<?xml") || head.startsWith("<MPD") || head.startsWith("<mpd")
        if (looksXml && (head.contains("<MPD") || head.contains("<mpd"))) return "mpd"
        if (startsWith(bytes, "ftyp", 4)) return if (isAudioBrand(bytes)) "m4a" else "mp4"
        if (startsWith(bytes, "FLV", 0)) return "flv"
        if (startsWith(bytes, "OggS", 0)) return "ogg"
        if (startsWith(bytes, "ID3", 0)) return "mp3"
        if (startsWith(bytes, "RIFF", 0) && startsWith(bytes, "AVI ", 8)) return "avi"
        if (isMatroska(bytes)) return if (isWebm(bytes)) "webm" else "mkv"
        if (isMpegProgramStream(bytes)) return "mpg"
        if (isTransportStream(bytes)) return "ts"
        if (isMp3Frame(bytes)) return "mp3"
        return null
    }

    /** The type that extension is served as, through the one mapping the proxy already uses. */
    fun mime(extension: String): String = DlnaProxyRules.mimeForPath("stream.$extension")

    private fun startsWith(bytes: ByteArray, text: String, at: Int): Boolean {
        val need = text.toByteArray(Charsets.ISO_8859_1)
        if (bytes.size < at + need.size) return false
        for (i in need.indices) if (bytes[at + i] != need[i]) return false
        return true
    }

    /**
     * A transport stream is packets of 188 bytes that start with 0x47.
     *
     * One 0x47 at the front is a byte, not a container: a second packet boundary has to agree
     * before anything is called a transport stream.
     */
    private fun isTransportStream(bytes: ByteArray): Boolean {
        if (bytes[0] != 0x47.toByte()) return false
        return (bytes.size > 188 && bytes[188] == 0x47.toByte()) ||
            (bytes.size > 376 && bytes[376] == 0x47.toByte())
    }

    private fun isMatroska(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()

    /**
     * An MP4 whose brand is an audio one.
     *
     * The brand sits at bytes 8 to 11. An M4A or M4B download used to be renamed stream.mp4 and
     * announced as video/mp4, which a set then classed as a video item.
     */
    private fun isAudioBrand(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val brand = String(bytes, 8, 4, Charsets.ISO_8859_1)
        return brand.startsWith("M4A") || brand.startsWith("M4B") || brand.startsWith("M4P")
    }

    /** WebM is Matroska with its own doctype, which sits in the header these bytes cover. */
    private fun isWebm(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1)
        return head.contains("webm")
    }

    private fun isMpegProgramStream(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0.toByte() &&
            bytes[1] == 0.toByte() &&
            bytes[2] == 0x01.toByte() &&
            bytes[3] == 0xBA.toByte()

    /**
     * An MP3 frame header, checked field by field.
     *
     * The old test was two bytes - 0xFF and the top three bits set - which is one file in thirty-two:
     * an ADTS AAC download starts 0xFF 0xF1 and was renamed stream.mp3 and typed audio/mpeg. The
     * reserved version and layer values, a free or invalid bitrate, and the reserved sample rate
     * are all rejected here, which is what tells the two apart.
     */
    private fun isMp3Frame(bytes: ByteArray): Boolean {
        if (bytes.size < 3) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return false
        val version = (b1 shr 3) and 0x03
        val layer = (b1 shr 1) and 0x03
        val bitrate = (b2 shr 4) and 0x0F
        val sampleRate = (b2 shr 2) and 0x03
        if (version == 1 || layer == 0) return false
        if (bitrate == 0 || bitrate == 15) return false
        if (sampleRate == 3) return false
        return true
    }
}
