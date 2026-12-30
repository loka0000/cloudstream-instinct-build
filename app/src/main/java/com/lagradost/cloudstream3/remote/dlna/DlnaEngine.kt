package com.lagradost.cloudstream3.remote.dlna

import android.content.Context
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * What the cast path asks of one link: the type it is served as, and the subtitle that goes with it.
 *
 * The type is the one the proxy will really answer with, not the one the source declared, so the
 * DIDL and the bytes the set fetches agree.
 */
data class CastOptions(
    val subtitleUri: String? = null,
    val subtitleMimeType: String? = null,
    val mimeType: String = "video/mp4",
    val upnpClass: String = "object.item.videoItem",
    /**
     * How long the resource is, when the phone knows.
     *
     * A set that is not told the length can treat the stream as live: the total climbs while it
     * plays and a relative seek is refused. The proxy has the number from its own probe, so it is
     * passed on rather than left out.
     */
    val sizeBytes: Long? = null,
)

/**
 * The DLNA transport: one television, the calls it accepts, and where it really is.
 *
 * This replaces the UPnPCast library the app used to hand a link to. That library sent
 * SetAVTransportURI and Play in the same breath, and a set that was still loading when the Play
 * arrived ended up loaded and stopped - the television loaded and then sat there. Here the link is
 * handed over, the set is given the time it takes to load it, and only then is it told to play.
 *
 * Every answer comes from the television itself: nothing here reports a position or a state it was
 * not told, so the bar shows what the set is doing rather than what was asked of it.
 */
object DlnaEngine {

    /** The transport states the rest of the app already reasons about. */
    enum class PlaybackState { PLAYING, PAUSED, STOPPED, IDLE, BUFFERING, ERROR }

    /** Whether there is a set at all, which one, and whether it has itself muted. */
    data class State(
        val isConnected: Boolean,
        val currentDevice: DlnaDevice?,
        val isMuted: Boolean = false,
    )

    /**
     * A client of our own, not the app's: these are SOAP posts to a box on the same network, and
     * the app's client carries interceptors and timeouts meant for the open internet. A set that
     * stops answering has to fail in seconds, because every one of these calls sits inside a poll.
     */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var renderer: DlnaRenderer? = null
    @Volatile private var device: DlnaDevice? = null
    @Volatile private var connected = false
    @Volatile private var muted = false

    // Where the set was the last time it was read, and when: a poll between two reads still shows
    // a moving position, and a pause freezes it where it was.
    @Volatile private var cachedPositionMs = 0L
    @Volatile private var cachedDurationMs = 0L
    @Volatile private var cachedAtMs = 0L
    @Volatile private var cachedPlaying = false

    // When the set last answered anything at all. A session whose set has gone quiet has to look
    // silent to the poll, exactly as it did when the library mapped a failed query to nothing.
    @Volatile private var lastAnswerAtMs = 0L

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun getState(): State = State(connected, device, muted)

    /** One search window: the renderers that answered, with the control URLs a cast needs. */
    suspend fun search(timeoutMs: Long): List<DlnaDevice> = DlnaDiscovery.discover(client, timeoutMs)

    /**
     * Hands [url] to [dev] and starts it.
     *
     * The order is the whole point: SetAVTransportURI, then wait for the set to stop loading, then
     * Play. A set refuses both a seek and a play while it is still loading the link, so a play sent
     * with the link is a play that is thrown away - the television loads and stops.
     */
    suspend fun castToDevice(
        dev: DlnaDevice,
        url: String,
        title: String?,
        options: CastOptions,
    ): Boolean {
        val target = DlnaRenderer(dev, client)
        renderer = target
        device = dev
        connected = true
        clearProgressCache()
        if (!target.setStream(
                url = url,
                mimeType = options.mimeType,
                title = title.orEmpty(),
                sizeBytes = options.sizeBytes,
                subtitleUri = options.subtitleUri,
                subtitleMimeType = options.subtitleMimeType,
            )
        ) {
            reset()
            return false
        }
        awaitReady(target)
        if (!target.play()) {
            reset()
            return false
        }
        // A set that was still busy takes the play later, so one that is not playing a moment
        // later is asked once more rather than reported as failed.
        if (!playing(target)) target.play()
        cachedPlaying = true
        cachedAtMs = System.currentTimeMillis()
        return true
    }

    suspend fun play(): Boolean {
        val target = renderer ?: return false
        val ok = target.play()
        if (ok) {
            cachedPlaying = true
            cachedAtMs = System.currentTimeMillis()
        }
        return ok
    }

    suspend fun pause(): Boolean {
        val target = renderer ?: return false
        val ok = target.pause()
        if (ok) {
            // Freeze the number where it was when the pause landed, not where it started.
            cachedPositionMs = interpolatedPosition()
            cachedPlaying = false
            cachedAtMs = System.currentTimeMillis()
        }
        return ok
    }

    suspend fun stop(): Boolean {
        val target = renderer ?: return false
        val ok = target.stop()
        reset()
        return ok
    }

    suspend fun seek(positionMs: Long): Boolean {
        val target = renderer ?: return false
        // Accepted is not moved: the set's own position is read back, and asked once more when the
        // first seek was dropped because the set was still opening the file.
        val ok = target.seekAndVerify(positionMs)
        if (ok) {
            cachedPositionMs = positionMs.coerceAtLeast(0L)
            cachedAtMs = System.currentTimeMillis()
        }
        return ok
    }

    /**
     * Where the set is, as far as the last reading plus the time since it was taken.
     *
     * Null when the set has not answered anything for a while: the poll reads null as silence, and
     * silence is the only sign that a renderer is gone.
     */
    fun getProgress(): Pair<Long, Long>? {
        if (!connected || renderer == null) return null
        val since = System.currentTimeMillis() - lastAnswerAtMs
        if (lastAnswerAtMs <= 0L || since > SILENT_AFTER_MS) return null
        return Pair(interpolatedPosition(), cachedDurationMs)
    }

    /** The set asked directly, and the cache moved to what it said. */
    suspend fun getProgressRealtime(): Pair<Long, Long>? {
        val target = renderer ?: return null
        val position = target.position() ?: return null
        lastAnswerAtMs = System.currentTimeMillis()
        position.positionMs?.let {
            cachedPositionMs = it
            cachedAtMs = System.currentTimeMillis()
        }
        // One source for the length, with a band: a set that is still opening the file reports a
        // length that is really the position so far, and taking it made the total climb on the
        // bar while the episode played.
        position.durationMs?.let { reported ->
            keepDuration(cachedDurationMs, reported)?.let { cachedDurationMs = it }
        }
        return Pair(cachedPositionMs, cachedDurationMs)
    }

    suspend fun getPlaybackState(): PlaybackState {
        val target = renderer ?: return PlaybackState.IDLE
        val state = target.transportState() ?: return PlaybackState.IDLE
        lastAnswerAtMs = System.currentTimeMillis()
        val mapped = when (state.uppercase()) {
            "PLAYING" -> PlaybackState.PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING", "PAUSED" -> PlaybackState.PAUSED
            "STOPPED" -> PlaybackState.STOPPED
            "TRANSITIONING" -> PlaybackState.BUFFERING
            "NO_MEDIA_PRESENT" -> PlaybackState.IDLE
            else -> PlaybackState.IDLE
        }
        if (mapped == PlaybackState.PLAYING && !cachedPlaying) {
            cachedPlaying = true
            cachedAtMs = System.currentTimeMillis()
        } else if (mapped != PlaybackState.PLAYING && cachedPlaying) {
            cachedPositionMs = interpolatedPosition()
            cachedPlaying = false
            cachedAtMs = System.currentTimeMillis()
        }
        return mapped
    }

    /** The set's volume from 0 to 100 and its own mute, or null when it did not answer. */
    suspend fun getVolume(): Pair<Int, Boolean>? {
        val target = renderer ?: return null
        val volume = target.volume() ?: return null
        lastAnswerAtMs = System.currentTimeMillis()
        val isMuted = target.muted() ?: muted
        muted = isMuted
        return Pair((volume.coerceIn(0f, 1f) * 100f).roundToInt(), isMuted)
    }

    /**
     * Whether this set has a volume under its own steps, and the range that volume may take.
     * Null when it has none - the two dB buttons then simply do not exist.
     */
    suspend fun volumeSupport(): DlnaVolumeSupport? {
        val target = renderer ?: return null
        return runCatching { target.volumeSupport() }.getOrNull()
    }

    /** The set's dB volume right now, or null when it does not say. */
    suspend fun volumeDb(): Int? {
        val target = renderer ?: return null
        return runCatching { target.volumeDb() }.getOrNull()
    }

    /** The set's volume under its own steps, in the set's own dB units. */
    suspend fun setVolumeDb(value: Int): Boolean {
        val target = renderer ?: return false
        return runCatching { target.setVolumeDb(value) }.getOrDefault(false)
    }

    suspend fun setVolume(volume: Int): Boolean {
        val target = renderer ?: return false
        return target.setVolume(volume.coerceIn(0, 100).toFloat() / 100f)
    }

    suspend fun setMute(value: Boolean): Boolean {
        val target = renderer ?: return false
        val ok = target.setMuted(value)
        if (ok) muted = value
        return ok
    }

    /** Nothing is cached between reads here, so there is nothing to refresh. */
    fun refreshVolumeCache() = Unit

    fun clearProgressCache() {
        cachedPositionMs = 0L
        cachedDurationMs = 0L
        cachedAtMs = System.currentTimeMillis()
        cachedPlaying = false
    }

    /** Gives the engine back: nothing is connected afterwards, and nothing is reported. */
    fun cleanup() {
        reset()
        appContext = null
    }

    private fun reset() {
        connected = false
        lastAnswerAtMs = 0L
        renderer = null
        device = null
        muted = false
        clearProgressCache()
    }

    private fun interpolatedPosition(): Long {
        if (!cachedPlaying) return cachedPositionMs
        val elapsed = System.currentTimeMillis() - cachedAtMs
        return (cachedPositionMs + elapsed).coerceAtLeast(0L)
    }

    /** Waits for the set to stop loading the link it was handed. */
    private suspend fun awaitReady(target: DlnaRenderer) {
        val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val state = target.transportState()
            if (state != TRANSITIONING) return
            delay(POLL_MS)
        }
    }

    /** Whether the set is playing by now. */
    private suspend fun playing(target: DlnaRenderer): Boolean {
        repeat(PLAY_CHECKS) {
            if (target.transportState() == PLAYING) return true
            delay(POLL_MS)
        }
        return false
    }
}

/** How long a set is given to finish loading a link before it is asked to play anyway. */
private const val READY_TIMEOUT_MS = 10_000L

/** How often the set is asked what it is doing while a cast starts. */
private const val POLL_MS = 300L

/** How many times a play is re-asked before the set is taken to have refused it. */
private const val PLAY_CHECKS = 6

/** How long the set may go without answering before the poll is told nothing is there. */
private const val SILENT_AFTER_MS = 20_000L

private const val TRANSITIONING = "TRANSITIONING"
private const val PLAYING = "PLAYING"
