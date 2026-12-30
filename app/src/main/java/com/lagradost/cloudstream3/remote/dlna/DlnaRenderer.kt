package com.lagradost.cloudstream3.remote.dlna

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.roundToInt

/**
 * The calls one DLNA renderer accepts: play, pause, seek, stop, where it is, and its volume.
 *
 * Everything is asked of the TV and answered by the TV; nothing here assumes a position or a state,
 * so the cast bar shows what the set is really doing.
 */
class DlnaRenderer(private val device: DlnaDevice, private val client: OkHttpClient) {

    private val xmlType = "text/xml; charset=\"utf-8\"".toMediaType()

    /** The set's own words the last time it refused a call, for the screen that reports it. */
    var lastError: String? = null
        private set

    val hasVolume: Boolean get() = device.renderingControlControlUrl != null

    /** Hands the TV a stream to play, with the title its own screen shows. */
    suspend fun setStream(
        url: String,
        mimeType: String,
        title: String,
        sizeBytes: Long? = null,
        subtitleUri: String? = null,
        subtitleMimeType: String? = null,
    ): Boolean {
        val metadata = didl(url, mimeType, title, sizeBytes, subtitleUri, subtitleMimeType)
        val arguments = "<InstanceID>0</InstanceID>" +
            "<CurrentURI>${DlnaSoap.escape(url)}</CurrentURI>" +
            "<CurrentURIMetaData>${DlnaSoap.escape(metadata)}</CurrentURIMetaData>"
        return call(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "SetAVTransportURI", arguments)
    }

    suspend fun play(): Boolean =
        call(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

    suspend fun pause(): Boolean =
        call(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "Pause", "<InstanceID>0</InstanceID>")

    suspend fun stop(): Boolean =
        call(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "Stop", "<InstanceID>0</InstanceID>")

    suspend fun seekTo(positionMs: Long): Boolean {
        val arguments = "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit>" +
            "<Target>${DlnaSoap.formatTime(positionMs)}</Target>"
        return call(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "Seek", arguments)
    }

    /**
     * Seeks, then asks the set where it is until it agrees it moved.
     *
     * A 200 from Seek means the set accepted the request, not that it went anywhere: a set that is
     * still opening the file drops it. The position is read back a few times, and the seek is asked
     * once more when it did not take - which is what a press at the start of a cast needs.
     */
    suspend fun seekAndVerify(positionMs: Long): Boolean {
        val target = positionMs.coerceAtLeast(0L)
        if (!seekTo(target)) return false
        if (reached(target)) return true
        seekTo(target)
        return reached(target)
    }

    /** Whether the set's own position has come within [SEEK_TOLERANCE_MS] of [target]. */
    private suspend fun reached(target: Long): Boolean {
        repeat(SEEK_CHECKS) {
            val position = position()?.positionMs
            if (position != null && kotlin.math.abs(position - target) <= SEEK_TOLERANCE_MS) return true
            kotlinx.coroutines.delay(SEEK_POLL_MS)
        }
        return false
    }

    /** PLAYING, PAUSED_PLAYBACK, STOPPED, TRANSITIONING or NO_MEDIA_PRESENT, or null if it did not answer. */
    suspend fun transportState(): String? {
        val body =
            query(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "GetTransportInfo", "<InstanceID>0</InstanceID>")
                ?: return null
        return DlnaSoap.valuesOf(body, setOf("CurrentTransportState"))["CurrentTransportState"]
    }

    /** Where the TV is and how long the stream is; either can be null when the set does not say. */
    suspend fun position(): DlnaPosition? {
        val body =
            query(device.avTransportControlUrl, DlnaSoap.AV_TRANSPORT, "GetPositionInfo", "<InstanceID>0</InstanceID>")
                ?: return null
        // RelTime only. AbsTime is broadcast time, not where the set is in the file, and using it
        // as the position made the bar count up from a number that has nothing to do with the
        // episode. A set that does not implement RelTime says so, and that is a position we do not
        // have rather than one we invent.
        val values = DlnaSoap.valuesOf(body, setOf("RelTime", "TrackDuration"))
        val position = DlnaSoap.parseTime(values["RelTime"])
        return DlnaPosition(positionMs = position, durationMs = DlnaSoap.parseTime(values["TrackDuration"]))
    }

    /** The TV's volume from 0 to 1, or null when the set has no volume control or did not answer. */
    suspend fun volume(): Float? {
        val control = device.renderingControlControlUrl ?: return null
        val body =
            query(
                control,
                DlnaSoap.RENDERING_CONTROL,
                "GetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>",
            )
                ?: return null
        val value = DlnaSoap.valuesOf(body, setOf("CurrentVolume"))["CurrentVolume"]?.toIntOrNull() ?: return null
        // The set's own declared range, not an assumed 0 to 100: a set that states 0 to 40 was
        // read as if 40 were 40% and written back the same way, so one press moved it several of
        // its own steps.
        val range = volumeRange()
        val min = range?.first ?: 0
        val max = range?.last ?: 100
        if (max <= min) return null
        return (value.coerceIn(min, max) - min).toFloat() / (max - min).toFloat()
    }

    /** True when the set is muted, or null when it has no volume control or did not answer. */
    suspend fun muted(): Boolean? {
        val control = device.renderingControlControlUrl ?: return null
        val body =
            query(
                control,
                DlnaSoap.RENDERING_CONTROL,
                "GetMute",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>",
            )
                ?: return null
        return DlnaSoap.valuesOf(body, setOf("CurrentMute"))["CurrentMute"]?.let {
            it == "1" || it.equals("true", ignoreCase = true)
        }
    }

    /**
     * Mutes or unmutes the set itself.
     *
     * This is what silence has to use: a set whose own range starts at one does not go quiet at a
     * volume of zero, it clamps back to one, so asking for zero can never silence it.
     */
    suspend fun setMuted(muted: Boolean): Boolean {
        val control = device.renderingControlControlUrl ?: return false
        val arguments = "<InstanceID>0</InstanceID><Channel>Master</Channel>" +
            "<DesiredMute>${if (muted) 1 else 0}</DesiredMute>"
        return call(control, DlnaSoap.RENDERING_CONTROL, "SetMute", arguments)
    }

    /**
     * Whether this set has a volume under its own volume steps, and where that volume may go.
     *
     * Two questions, both optional in the protocol: the set's description states the range its
     * volume may take, and GetVolumeDBRange states the range of the dB volume that sits under it.
     * A set that answers neither, or answers the description but not the range, gets null here and
     * the two extra buttons simply never exist.
     */
    suspend fun volumeSupport(): DlnaVolumeSupport? {
        val range = volumeDbRange() ?: return null
        val floor = volumeFloor() ?: DEFAULT_VOLUME_FLOOR
        // A set that already goes down to zero has nothing under its own floor to reach.
        if (floor <= 0) return null
        return DlnaVolumeSupport(floor = floor, dbMin = range.first, dbMax = range.last)
    }

    /**
     * The lowest volume the set says it takes, from its own RenderingControl description.
     *
     * A set whose floor is above zero cannot be silenced by volume at all, and one whose floor is
     * zero has nothing under it to reach, so the dB buttons are only worth having above zero.
     */
    private suspend fun volumeFloor(): Int? =
        volumeBlock()?.let { block -> MINIMUM.find(block)?.groupValues?.get(1)?.toIntOrNull() }

    /** Both ends of the Volume state variable the set declares, or null when it does not say. */
    private suspend fun volumeLimits(): IntRange? {
        val block = volumeBlock() ?: return null
        val min = MINIMUM.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val max = MAXIMUM.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (max <= min) null else min..max
    }

    /** The Volume state variable out of the set's RenderingControl description. */
    private suspend fun volumeBlock(): String? = withContext(Dispatchers.IO) {
        val url = device.renderingControlScpdUrl ?: return@withContext null
        val xml = runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.peekBody(SCPD_BYTES).string()
            }
        }.getOrNull()
        if (xml.isNullOrBlank()) return@withContext null
        // The state variable is named Volume; VolumeDB is a different one and must not match.
        STATE_VARIABLE.findAll(xml)
            .map { it.groupValues[1] }
            .firstOrNull { it.contains("<name>Volume</name>") }
    }

    /** The range of the dB volume, in 1/256 dB, or null when the set does not implement it. */
    private suspend fun volumeDbRange(): IntRange? {
        val control = device.renderingControlControlUrl ?: return null
        val body = query(
            control,
            DlnaSoap.RENDERING_CONTROL,
            "GetVolumeDBRange",
            "<InstanceID>0</InstanceID><Channel>Master</Channel>",
        ) ?: return null
        val values = DlnaSoap.valuesOf(body, setOf("MinValue", "MaxValue"))
        val min = values["MinValue"]?.toIntOrNull() ?: return null
        val max = values["MaxValue"]?.toIntOrNull() ?: return null
        return if (min < max) min..max else null
    }

    /** The set's dB volume right now, in 1/256 dB, or null when it does not say. */
    suspend fun volumeDb(): Int? {
        val control = device.renderingControlControlUrl ?: return null
        val body = query(
            control,
            DlnaSoap.RENDERING_CONTROL,
            "GetVolumeDB",
            "<InstanceID>0</InstanceID><Channel>Master</Channel>",
        ) ?: return null
        return DlnaSoap.valuesOf(body, setOf("CurrentVolume"))["CurrentVolume"]?.toIntOrNull()
    }

    /** Sets the dB volume, which is the only volume that goes below the set's own floor. */
    suspend fun setVolumeDb(value: Int): Boolean {
        val control = device.renderingControlControlUrl ?: return false
        val arguments = "<InstanceID>0</InstanceID><Channel>Master</Channel>" +
            "<DesiredVolume>$value</DesiredVolume>"
        return call(control, DlnaSoap.RENDERING_CONTROL, "SetVolumeDB", arguments)
    }

    suspend fun setVolume(volume: Float): Boolean {
        val control = device.renderingControlControlUrl ?: return false
        // Written through the range the set declares, rounded rather than truncated: a set whose
        // own range is 0 to 40 is sent 0 to 40, and a press lands on the step that was asked for.
        val range = volumeRange()
        val min = range?.first ?: 0
        val max = range?.last ?: 100
        if (max <= min) return false
        val level = (min + volume.coerceIn(0f, 1f) * (max - min)).roundToInt().coerceIn(min, max)
        val arguments = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$level</DesiredVolume>"
        return call(control, DlnaSoap.RENDERING_CONTROL, "SetVolume", arguments)
    }

    /**
     * The range the set's own volume may take, from its RenderingControl description.
     *
     * Asked once per cast and kept; a failed fetch is not kept, so a set that was slow the first
     * time is asked again rather than assumed to have no range for the rest of the session.
     */
    private suspend fun volumeRange(): IntRange? {
        cachedVolumeRange?.let { return it }
        val range = volumeLimits() ?: return null
        cachedVolumeRange = range
        return range
    }

    private var cachedVolumeRange: IntRange? = null

    private suspend fun call(url: String, service: String, action: String, arguments: String): Boolean =
        query(url, service, action, arguments) != null

    private suspend fun query(url: String, service: String, action: String, arguments: String): String? =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("SOAPACTION", "\"$service#$action\"")
                .header("Content-Type", "text/xml; charset=\"utf-8\"")
                .post(DlnaSoap.envelope(service, action, arguments).toRequestBody(xmlType))
                .build()
            runCatching {
                client.newCall(request).execute().use { response ->
                    val text = response.peekBody(64L * 1024L).string()
                    if (text.isBlank()) {
                        if (!response.isSuccessful) lastError = "HTTP ${response.code}"
                        return@use null
                    }
                    if (DlnaSoap.isFault(text)) {
                        lastError = DlnaSoap.faultOf(text) ?: "the TV refused the request"
                        return@use null
                    }
                    lastError = null
                    text
                }
            }.getOrNull()
        }

    /** The metadata a renderer needs before it will show a title and play a link. */
    private fun didl(
        url: String,
        mimeType: String,
        title: String,
        sizeBytes: Long?,
        subtitleUri: String?,
        subtitleMimeType: String?,
    ): String = buildString {
        append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
        append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
        append("xmlns:sec=\"http://www.sec.co.kr/dlna\" ")
        append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
        append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
        append("<dc:title>").append(DlnaSoap.escape(title)).append("</dc:title>")
        append("<upnp:class>object.item.videoItem</upnp:class>")
        append("<res protocolInfo=\"http-get:*:").append(mimeType).append(":*\"")
        sizeBytes?.takeIf { it > 0L }?.let { append(" size=\"").append(it).append('"') }
        append(">")
        append(DlnaSoap.escape(url))
        append("</res>")
        // A set that takes a subtitle takes it from the metadata, and only some sets read the
        // Samsung form. Both are given, and a set that reads neither simply plays without it.
        subtitleUri?.takeIf { it.isNotBlank() }?.let { subtitle ->
            val type = subtitleMimeType?.takeIf { it.isNotBlank() } ?: "text/srt"
            append("<res protocolInfo=\"http-get:*:").append(type).append(":*\">")
            append(DlnaSoap.escape(subtitle))
            append("</res>")
            append("<sec:CaptionInfoEx sec:type=\"srt\">")
            append(DlnaSoap.escape(subtitle))
            append("</sec:CaptionInfoEx>")
        }
        append("</item></DIDL-Lite>")
    }
}

/** What the TV says about the stream it is playing. */
data class DlnaPosition(
    val positionMs: Long?,
    val durationMs: Long?,
)

/** A set that states no volume floor is taken to keep one, which is the common case. */
private const val DEFAULT_VOLUME_FLOOR = 1

/** The RenderingControl description is a few kilobytes; nothing here should read more. */
private const val SCPD_BYTES = 256L * 1024L

private val STATE_VARIABLE = Regex("<stateVariable[^>]*>(.*?)</stateVariable>", RegexOption.DOT_MATCHES_ALL)
private val MINIMUM = Regex("<minimum>\\s*(-?\\d+)\\s*</minimum>")
private val MAXIMUM = Regex("<maximum>\\s*(-?\\d+)\\s*</maximum>")

/** How many times the set is asked whether it moved, and how long between the asks. */
private const val SEEK_CHECKS = 4
private const val SEEK_POLL_MS = 300L

/** How far the set's own position may be from the target and still count as moved there. */
private const val SEEK_TOLERANCE_MS = 1_500L


/** Whether a set has a volume under its own steps, and the range that volume may take. */
data class DlnaVolumeSupport(val floor: Int, val dbMin: Int, val dbMax: Int)
