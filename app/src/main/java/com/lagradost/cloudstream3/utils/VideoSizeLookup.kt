package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.app

/**
 * Item 28's size behind a picker row. A plain HEAD only answers for a direct video file, which is
 * not what anime extensions usually hand over, so an HLS playlist is summed from its segments.
 */
object VideoSizeLookup {
    suspend fun of(link: ExtractorLink, timeoutSeconds: Long = 3L): Long? = when (link.type) {
        ExtractorLinkType.VIDEO -> link.getVideoSize(timeoutSeconds)
        ExtractorLinkType.M3U8 -> hlsSize(link, timeoutSeconds)
        // DASH has no single length either, and its manifest does not carry one.
        else -> null
    }

    /** Sums the segments of a media playlist; a master playlist has no one size to report. */
    private suspend fun hlsSize(link: ExtractorLink, timeoutSeconds: Long): Long? {
        val playlist = runCatching {
            app.get(
                link.url,
                headers = link.headers,
                referer = link.referer,
                timeout = timeoutSeconds
            ).text
        }.getOrNull() ?: return null
        if (playlist.contains("#EXT-X-STREAM-INF")) return null
        val base = link.url.substringBeforeLast('/', "")
        val segments = playlist.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { if (it.startsWith("http")) it else "$base/$it" }
            .toList()
        // A live or very long playlist is a stream, not a file with a size.
        if (segments.isEmpty() || segments.size > 60) return null
        var total = 0L
        for (segment in segments) {
            val length = runCatching {
                app.head(
                    segment,
                    headers = link.headers,
                    referer = link.referer,
                    timeout = timeoutSeconds
                ).headers["Content-Length"]?.toLong()
            }.getOrNull() ?: return null
            total += length
        }
        return total
    }
}
