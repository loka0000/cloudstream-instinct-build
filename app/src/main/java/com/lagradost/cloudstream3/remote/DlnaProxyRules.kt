package com.lagradost.cloudstream3.remote

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.net.URI

/**
 * What the cast proxy decides about a URL: its name, its type, whether it is a playlist.
 *
 * These were private inside the server, so nothing could test them and six defects survived a
 * review round. They are pure functions of a URL, a declared type and a content type, and they
 * live here so a test can call them without a socket.
 */
internal object DlnaProxyRules {
    /** The extensions a name is allowed to keep. */
    val knownExtensions = setOf(
        "mp4", "m4v", "mkv", "webm", "ts", "mov", "avi", "flv", "mpg", "mpeg", "m2ts", "m4s",
        "3gp", "mpd", "m3u8", "srt", "vtt", "ass", "ssa", "ttml", "xml"
    )

    /** The extensions a subtitle can carry. */
    val subtitleExtensions = setOf("srt", "vtt", "ass", "ssa", "ttml", "xml")

    /** An extension that only appears in a query, like ?file=ep.mkv. */
    fun queryExtension(query: String?): String? {
        if (query.isNullOrBlank()) return null
        query.split('&').forEach { pair ->
            val value = pair.substringAfter('=', "").substringBefore('#')
            val ext = value.substringAfterLast('.', "").lowercase()
            if (ext.isNotBlank() && ext in knownExtensions) return ext
        }
        return null
    }

    /** The extension a URL carries, in the path first and then in the query. */
    fun extensionOf(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull()
        val path = uri?.path.orEmpty()
        val fromPath = path.substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
        if (fromPath.isNotBlank() && fromPath in knownExtensions) return fromPath
        return queryExtension(uri?.rawQuery)
    }

    fun typeExtension(type: ExtractorLinkType?): String? = when (type) {
        ExtractorLinkType.M3U8 -> "m3u8"
        ExtractorLinkType.DASH -> "mpd"
        else -> null
    }

    fun typeMime(type: ExtractorLinkType?): String? = when (type) {
        ExtractorLinkType.M3U8 -> "application/vnd.apple.mpegurl"
        ExtractorLinkType.DASH -> "application/dash+xml"
        else -> null
    }

    /**
     * The name the renderer sees, which is what a set that reads the end of a URL decides on.
     *
     * The declared type belongs to the root URL only. Applied to every child it named an HLS
     * segment or an AES key with no extension "stream.m3u8", and a set that keys on the extension
     * then tried to read transport-stream bytes as a playlist.
     */
    fun nameFor(
        url: String,
        subtitle: Boolean,
        type: ExtractorLinkType?,
        isRoot: Boolean = true,
        sniffedKind: String? = null,
    ): String {
        // What the first bytes said wins for the root: the declared type and the address both
        // missed a playlist that only answers as one, and the DIDL already says mpegurl by then.
        if (!subtitle && isRoot && sniffedKind != null) return "stream.$sniffedKind"
        val uri = runCatching { URI(url) }.getOrNull()
        val path = uri?.path.orEmpty()
        val name = path.substringAfterLast('/', "")
        val ext = name.substringAfterLast('.', "").lowercase()
        // A subtitle is never a video, whatever the URL ends in: a subtitle served from a path
        // that happens to end .mp4 used to keep that extension and be announced as a video.
        if (subtitle) {
            val subExt = ext.takeIf { it in subtitleExtensions }
                ?: extensionOf(url)?.takeIf { it in subtitleExtensions }
            return if (subExt != null) "stream.$subExt" else "stream.srt"
        }
        // The declared type is what the source says the link is, and for the root it wins over
        // the end of the URL: a master playlist handed over with .mp4 on its URL used to be named
        // .mp4, and a set that reads the extension played the manifest as one chunk of video.
        if (isRoot) typeExtension(type)?.let { return "stream.$it" }
        if (ext in knownExtensions) return name
        extensionOf(url)?.let { return "stream.$it" }
        if (isRoot) typeExtension(type)?.let { return "stream.$it" }
        return "stream.mp4"
    }

    fun mimeForPath(path: String): String {
        val name = path.substringBefore('?').lowercase()
        return when {
            name.endsWith(".mp4") || name.endsWith(".m4v") -> "video/mp4"
            name.endsWith(".mkv") -> "video/x-matroska"
            name.endsWith(".webm") -> "video/webm"
            name.endsWith(".ts") || name.endsWith(".m2ts") -> "video/mp2t"
            name.endsWith(".mov") -> "video/quicktime"
            name.endsWith(".avi") -> "video/x-msvideo"
            name.endsWith(".flv") -> "video/x-flv"
            name.endsWith(".mpg") || name.endsWith(".mpeg") -> "video/mpeg"
            name.endsWith(".3gp") -> "video/3gpp"
            name.endsWith(".m4s") -> "video/iso.segment"
            name.endsWith(".m4a") -> "audio/mp4"
            name.endsWith(".mp3") -> "audio/mpeg"
            name.endsWith(".ogg") || name.endsWith(".oga") -> "audio/ogg"
            name.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
            name.endsWith(".mpd") -> "application/dash+xml"
            name.endsWith(".srt") -> "application/x-subrip"
            name.endsWith(".vtt") -> "text/vtt"
            name.endsWith(".ass") || name.endsWith(".ssa") -> "text/x-ssa"
            // TTML is a real path in this app: CustomSubtitleDecoderFactory has a TtmlParser and
            // PlayerSubtitleHelper maps .ttml and .xml to it. It used to be named .srt and served
            // as application/x-subrip with TTML bytes, so the set had no subtitles at all.
            name.endsWith(".ttml") || name.endsWith(".xml") -> "text/ttml"
            // Nothing at all is worse than a guess the set accepts.
            else -> "video/mp4"
        }
    }

    /**
     * The type the proxy will serve a subtitle as.
     *
     * A subtitle is named by the proxy from its own extension - .ass becomes stream.ass, .ttml
     * becomes stream.srt - and typed from that name, so this is the only answer the set can be
     * given that matches what it will actually download. The source's declared mime is not it: an
     * ASS subtitle announced as application/x-subrip was served as text/x-ssa under an .ass name,
     * and a set that picks its parser from the DIDL type read ASS bytes as subrip.
     */
    fun subtitleMime(url: String): String =
        mimeForPath(nameFor(url, subtitle = true, type = null))

    /** The type the set is told, from the declared type first and then the URL itself. */
    fun mimeFor(url: String, type: ExtractorLinkType? = null): String {
        typeMime(type)?.let { return it }
        val extension = extensionOf(url) ?: return "video/mp4"
        return mimeForPath("stream.$extension")
    }

    /** A playlist is a playlist when the type says so, the content type says so, or the URL does. */
    fun isPlaylist(url: String, contentType: String?, declaredType: ExtractorLinkType?): Boolean {
        // DASH is deliberately not here: its manifest is XML, and the rewriter that turns every
        // line of an HLS playlist into a phone URL destroyed it. It is served untouched instead.
        if (declaredType == ExtractorLinkType.M3U8) return true
        if (contentType != null && contentType.contains("mpegurl", ignoreCase = true)) return true
        return url.lowercase().contains(".m3u")
    }

    /**
     * A DASH manifest, which is XML and is served as it came rather than rewritten.
     *
     * The declared type only describes the top-level URL, exactly as it does for HLS: a child of a
     * manifest is a segment, and calling it a manifest would be the same mistake one layer in.
     */
    fun isDash(url: String, contentType: String?, declaredType: ExtractorLinkType?): Boolean {
        if (declaredType == ExtractorLinkType.DASH) return true
        if (contentType != null && contentType.contains("dash+xml", ignoreCase = true)) return true
        return extensionOf(url) == "mpd"
    }

    /** A playlist line, resolved against the URL the playlist actually came from. */
    fun resolve(base: String, reference: String): String =
        runCatching { URI(base).resolve(reference).toString() }.getOrDefault(reference)

    /** The value of a header, whatever case the caller wrote its name in. */
    fun header(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** The total a Content-Range states, as in "bytes 0-0/12345", or a star where the range was. */
    fun totalFromContentRange(value: String?): Long? =
        value?.substringAfterLast('/')?.trim()?.toLongOrNull()

    /** The extension a mime type implies, for a downloaded file whose name carries none. */
    fun extensionForMime(mime: String?): String? =
        when (mime?.substringBefore(';')?.trim()?.lowercase()) {
            "video/mp4" -> "mp4"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/mp2t" -> "ts"
            "video/quicktime" -> "mov"
            "video/x-msvideo" -> "avi"
            "video/3gpp" -> "3gp"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/mpeg" -> "mp3"
            "application/x-subrip" -> "srt"
            "text/vtt" -> "vtt"
            else -> null
        }

    /**
     * The header block of a HEAD answer that states no length at all.
     *
     * NanoHTTPD writes a Content-Length for every answer it sends, so a source that never said how
     * long the file is went out as -1 on a GET and 0 on a HEAD. A HEAD is allowed to say nothing
     * about the length, and saying nothing is the only honest answer here.
     */
    fun headWithoutLength(
        statusDescription: String,
        mimeType: String?,
        headers: Map<String, String>,
    ): String {
        val out = StringBuilder()
        out.append("HTTP/1.1 ").append(statusDescription).append("\r\n")
        if (mimeType != null) out.append("Content-Type: ").append(mimeType).append("\r\n")
        headers.forEach { (key, value) -> out.append(key).append(": ").append(value).append("\r\n") }
        // Nothing follows, so the connection cannot be reused for another answer.
        out.append("Connection: close\r\n\r\n")
        return out.toString()
    }

    /**
     * The headers a probe is sent with, its own Range first.
     *
     * The renderer's own Range is a separate key once NanoHTTPD has lowercased the incoming
     * names, so a plain map merge left the client's range in front of the probe's and the probe
     * was a full GET whenever the renderer sent one.
     */
    fun withOwnRange(headers: Map<String, String>, range: String): Map<String, String> {
        val out = headers.filterKeys { !it.equals("range", ignoreCase = true) }
        return out + mapOf("Range" to range)
    }

    /**
     * The status and length a HEAD answer carries.
     *
     * A HEAD describes the whole file, so a 206 from the upstream becomes a 200 with the total
     * size: announcing the total beside a 206 said the answer was one range of the file.
     */
    fun headStatusAndLength(upstreamStatus: Int, total: Long?): Pair<Int, Long?> =
        if (upstreamStatus == 206 && total != null) 200 to total
        else upstreamStatus to total
}
