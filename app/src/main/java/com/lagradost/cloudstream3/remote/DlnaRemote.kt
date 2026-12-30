package com.lagradost.cloudstream3.remote

import android.content.Context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.VideoWatchState
import com.lagradost.cloudstream3.utils.AppContextUtils.watchedPercentage
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.lagradost.cloudstream3.remote.dlna.CastOptions
import com.lagradost.cloudstream3.remote.dlna.DlnaDevice
import com.lagradost.cloudstream3.remote.dlna.DlnaEngine as DLNACast

/** How many stopped answers running end a session that has played. More than two, on purpose. */
private const val STOPPED_ANSWERS_TO_END = 3

/**
 * Consecutive polls the renderer answered nothing to before its session is treated as over.
 * Counted in polls, not in wall-clock time: a poll that happens after a gap proves nothing about
 * what the television did while nobody was watching it. One poll a second, so about half a minute.
 */
private const val MISSED_ANSWERS_TO_END = 30

/**
 * How long a cast may sit unstarted before it is called a failed switch. Time, not polls: the
 * library maps a failed transport query to IDLE and TRANSITIONING to BUFFERING, so a renderer that
 * plays perfectly well can report neither for a while, and a poll budget would cut it early.
 */
private const val SWITCH_BUDGET_MS = 90_000L

/** How often the television's position is written to the episode it belongs to. */
private const val SAVE_EVERY_MS = 15_000L

/** How long the renderer gets to answer the liveness question before the answer is unknown. */
private const val CHECK_ANSWER_MS = 9_000L

/**
 * How long a cast may sit neither playing, paused nor stopped before it is treated as stuck. A
 * transport query the library cannot run is mapped to IDLE, so a session can answer every poll
 * and still never play or end.
 */
private const val STUCK_CEILING_MS = 5 * 60_000L

/**
 * A ceiling on continuous silence, because a poll against a renderer that has dropped off costs
 * its own timeouts: thirty of those is minutes of a frozen bar. Silence that runs this long ends
 * the session whatever the count says.
 */
private const val SILENT_CEILING_MS = 60_000L

/**
 * The DLNA half of the remote, and the one owner of the library's lifetime.
 *
 * Every read here comes from the renderer. When the television will not report a volume, the
 * answer is null and the UI says so; we never echo back a value we merely sent.
 *
 * The library keeps its own "connected" state longer than the session lasts, so this object keeps
 * its own flag: a session exists only between a cast that landed and a stop, or until the
 * television stops answering.
 *
 * The stream itself goes through [DlnaProxy], because a television sends no Referer and no
 * User-Agent and his sources refuse those. The proxy lives and dies with the session.
 */
object DlnaRemote {
    @Volatile
    private var initialized = false

    /** The application context, kept so the search can pick the network it sends on. */
    @Volatile
    private var context: Context? = null

    @Volatile
    private var sessionLive = false

    /** What we asked the television to play, for the bar and the notification. */
    @Volatile
    var title: String? = null
        private set

    @Volatile
    var deviceLabel: String? = null

    /**
     * The set being connected to, while the handshake is still running.
     *
     * A cast is not instant: the link is handed over, the set loads it, and only then is it told to
     * play. The screen used to have nothing to show for that window and closed itself as if the
     * cast had failed. This is what it shows instead - «بيوصل إلى …» - and it is cleared the moment
     * the session is real, or when the cast is given up on.
     */
    @Volatile
    var connectingDevice: String? = null
        private set

    /** How the television has been answering, so a dead session can end itself. */
    @Volatile
    private var stoppedAnswers = 0

    /** Consecutive polls the renderer answered nothing to, and when that run began. */
    @Volatile
    private var missedAnswers = 0

    @Volatile
    private var silentSince = 0L

    /** When the renderer last stopped reporting a state it can act on. */
    @Volatile
    private var stuckSince = 0L

    /** Only a session that has actually played can be ended by a stopped transport. */
    @Volatile
    private var sawPlayback = false

    /** A cast the television accepted but has not started playing yet, counted in polls. */
    @Volatile
    private var awaitingPlayback = false

    /** When the last cast was sent, while we wait for the television to show it playing. */
    @Volatile
    private var awaitingSince = 0L

    /** The position the last poll reported, so an advancing one counts as proof of playback. */
    @Volatile
    private var lastPositionMs = -1L

    /** The television's own position and length, as the last poll read them. */
    @Volatile
    private var tvPosition = 0L

    @Volatile
    private var tvDuration = 0L

    /** The episode this session was claimed for, so a position is never written to another one. */
    @Volatile
    private var sessionEpisodeId: Int? = null

    /** The same episode with the rest of what the app records about it, bound at the claim. */
    @Volatile
    private var sessionEpisode: ResultEpisode? = null

    /** Set once this session's episode crossed the watched point, so it is marked once. */
    @Volatile
    private var watchedHandled = false

    /**
     * Downloads whose episode reached the watched point on the television. They are deleted when
     * the session ends, not when the point is crossed: the set may be playing that very file.
     */
    private val pendingDeletes: MutableSet<Int> =
        java.util.Collections.synchronizedSet(mutableSetOf<Int>())

    /** Below this, a position is the stream starting over rather than the television playing. */
    @Volatile
    private var resumeFloor = 0L

    /** The last position the cast actually moved through, for the forward-progress rule. */
    private var watchedProgressMs = -1L

    @Volatile
    private var lastSavedAt = 0L

    @Volatile
    private var lastSavedPosition = 0L

    /**
     * Bumped by every [endSession]. A cast reads it before the handshake and compares after, so a
     * session that ended while the television was being handed the URL is not brought back to life.
     */
    @Volatile
    private var sessionGeneration = 0L

    /** Guards the generation check against the flag writes: they must be one decision. */
    private val sessionLock = Any()

    /**
     * Casts in flight. A renderer reports STOPPED or nothing at all while it is being handed a new
     * URL, so a poller must not judge a session that is deliberately being replaced.
     */
    private val handshakes = java.util.concurrent.atomic.AtomicInteger(0)

    /** Set when a cast was accepted but never started, so the remote can say why it went. */
    @Volatile
    private var switchFailed = false

    /** Set when the stop was asked for, so an ending session is not reported as a fault. */
    @Volatile
    private var deliberateStop = false

    fun isLive(): Boolean = sessionLive

    /** The television's own position, while a session is live: the number the app follows. */
    fun tvPositionMs(): Long? = if (sessionLive && tvPosition > 0L) tvPosition else null

    /** The length the television reports, while a session is live. */
    fun tvDurationMs(): Long? = if (sessionLive && tvDuration > 0L) tvDuration else null

    /**
     * Says where a cast is meant to resume. Until the television is seen playing at or past that
     * point, a smaller position is the stream starting over and is not written, so a refused seek
     * cannot overwrite the resume point with two seconds.
     */
    fun markResumeTarget(positionMs: Long) {
        resumeFloor = positionMs.coerceAtLeast(0L)
    }

    /**
     * Writes the television's position into the episode this session was claimed for, at most every
     * fifteen seconds and only when the number has actually moved. Called from [snapshot], so every
     * screen that already polls the television keeps the app's resume point in step with it.
     */
    private fun saveTvPositionIfDue() {
        val position = tvPositionMs() ?: return
        val duration = tvDurationMs() ?: return
        val episode = sessionEpisodeId ?: return
        if (resumeFloor > 0L) {
            // The seek has taken effect once the television plays at or past it.
            if (position < resumeFloor) return
            resumeFloor = 0L
        }
        if (position == lastSavedPosition) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSavedAt < SAVE_EVERY_MS) return
        lastSavedAt = now
        lastSavedPosition = position
        runCatching { com.lagradost.cloudstream3.utils.DataStoreHelper.setViewPos(episode, position, duration) }
    }

    /**
     * Marks the episode watched once the television crosses the watched point, the same point the
     * player uses, and remembers its download for the end of the session.
     *
     * The mark is the app's own, not the library's: the set reports a position and nothing else,
     * so this is where a cast episode becomes a watched one. The resume card moves on exactly as
     * it does when the player crosses the point, and an NSFW episode keeps its position out of
     * the app's history the same way the player leaves it alone.
     */
    private fun markWatchedIfReached() {
        if (watchedHandled) return
        val position = tvPositionMs() ?: return
        val duration = tvDurationMs() ?: return
        val episode = sessionEpisode ?: return
        val id = episode.id ?: return
        val ctx = context ?: return
        // A seek past the point is not watching: the resume seek after a cast lands at up to 94%
        // and the first poll would otherwise mark the episode watched and delete its download.
        // The player requires forward progress before it marks one, and so does this.
        val previous = watchedProgressMs
        watchedProgressMs = position
        if (previous < 0L || position <= previous) return
        val threshold = ctx.watchedPercentage()
        if (position * 100L / duration < threshold) return
        watchedHandled = true
        val wasWatched = DataStoreHelper.getVideoWatchState(id) == VideoWatchState.Watched
        if (!wasWatched) {
            // The download is not deleted here: the set may still be reading the file.
            DataStoreHelper.setVideoWatchState(id, VideoWatchState.Watched, deleteSocialFile = false)
        }
        // Item 35: an episode watched on the television takes its own alert off the page too, and
        // the poster's count moves with it rather than waiting for the series page to be opened.
        episode.parentId?.let {
            runCatching {
                com.lagradost.cloudstream3.utils.NewEpisodeAlerts.removeForParent(it, episode.episode)
            }
            if (!wasWatched) {
                runCatching { com.lagradost.cloudstream3.utils.SeriesStats.markWatched(it) }
            }
        }
        if (episode.tvType != com.lagradost.cloudstream3.TvType.NSFW) {
            runCatching {
                DataStoreHelper.setViewPosAndResume(
                    id,
                    position,
                    duration,
                    episode,
                    DlnaQueue.nextEpisode(),
                    true
                )
            }
        }
        pendingDeletes.add(id)
    }

    /**
     * Removes the download of an episode the television finished, with the same preference the
     * player obeys. Anything uncertain is left alone: a file is never deleted on a guess.
     */
    private fun deleteWatchedDownload(ctx: Context, id: Int) {
        val uri = runCatching { VideoDownloadManager.getDownloadFileInfo(ctx, id)?.path }.getOrNull()
            ?: return
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
        if (!prefs.getBoolean(ctx.getString(R.string.auto_delete_watched_download_key), true)) return
        VideoDownloadManager.deleteFilesAndUpdateSettings(
            ctx,
            setOf(id),
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO),
            expectedFinishedFile = uri
        ) { deleted ->
            if (deleted.isNotEmpty()) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        android.widget.Toast.makeText(
                            ctx,
                            R.string.watched_download_deleted,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    /**
     * Called when a screen starts polling again. A gap in polling proves nothing about the
     * television, so the counters start over here rather than from elapsed time: one poll can
     * itself take ten seconds against a renderer that has dropped off, and a clock would then
     * reset them on every pass and never end a dead session at all.
     */
    fun onPollingEntered() {
        missedAnswers = 0
        silentSince = 0L
        stuckSince = 0L
        // A gap in polling is not the television's fault: the startup budget starts again here.
        if (awaitingSince != 0L) awaitingSince = android.os.SystemClock.elapsedRealtime()
    }

    /**
     * One queue for everything that changes the engine's life. Cleanup waits up to five seconds
     * for the old engine to finish, and a cleanup and a restart racing each other can leave a
     * search running against an engine that has just been shut down.
     */
    private val engineQueue = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Start the engine once per process; starting it again would drop a live session. */
    fun ensure(context: Context): Boolean {
        this.context = context.applicationContext
        if (initialized) return true
        val ok = runCatching { DLNACast.init(context.applicationContext) }
            .onFailure { logError(it) }
            .isSuccess
        synchronized(sessionLock) {
            // A new engine invalidates any cleanup that was queued before it, and the flag is
            // written here so an endSession landing during init() cannot leave the two disagreeing.
            if (ok) sessionGeneration++
            initialized = ok
        }
        return ok
    }

    /**
     * Start over with a clean device map. The library never clears the devices it found, so a
     * second search would otherwise list televisions that have since gone.
     */
    fun restart(context: Context): Boolean = engineQueue.submit<Boolean> {
        // A cast in flight is using the engine; taking it away underneath would leave a session
        // nobody can reach, with no stop and no retry.
        if (sessionLive || handshakes.get() > 0) return@submit false
        // The generation is bumped before the cleanup so a cast in flight can no longer claim a
        // session on an engine that is about to go, and the flags are cleared first so nothing
        // reads them as a live engine while it is being torn down.
        synchronized(sessionLock) {
            sessionGeneration++
            initialized = false
        }
        val cleaned = runCatching { DLNACast.cleanup() }.isSuccess
        // A cleanup that threw leaves the old engine, its socket and its multicast lock alive;
        // saying the restart worked would put a search on top of a dead engine and lose them.
        if (!cleaned) return@submit false
        title = null
        deviceLabel = null
        // The queue is deliberately kept: it was filled by the flow that is about to cast, and a
        // restart here is only about the device list.
        ensure(context)
    }.get()

    /** The same, without waiting: for a screen that is going away and must not block on it. */
    fun releaseIfIdleAsync() {
        engineQueue.execute {
            val idle = synchronized(sessionLock) {
                if (!initialized || sessionLive) return@execute
                sessionGeneration++
                initialized = false
                true
            }
            if (!idle) return@execute
            runCatching { DLNACast.cleanup() }
            title = null
            deviceLabel = null
            connectingDevice = null
        }
    }

    fun deviceName(): String? = deviceLabel

    /**
     * The level he last set on the bar, so a cast starts where he left it instead of at the set's
     * own idea of loud. His Aniyomi bar remembers it the same way («حفظ آخر درجة»).
     */
    private fun savedVolume(ctx: Context?): Int? =
        ctx?.getSharedPreferences(DLNA_PREFS, Context.MODE_PRIVATE)
            ?.getInt(DLNA_VOLUME_KEY, -1)
            ?.takeIf { it in 0..100 }

    private fun rememberVolume(ctx: Context?, level: Int) {
        if (level !in 0..100) return
        ctx?.getSharedPreferences(DLNA_PREFS, Context.MODE_PRIVATE)
            ?.edit()
            ?.putInt(DLNA_VOLUME_KEY, level)
            ?.apply()
    }

    fun currentDevice(): DlnaDevice? =
        runCatching { DLNACast.getState().currentDevice }.getOrNull()

    /**
     * One search window. Null means the search could not run at all, which is a different thing
     * from a window that ran and heard nothing, and the screen has to be able to tell them apart.
     *
     * The network is not chosen here: the caller holds [bindLocalNetwork] across the whole
     * discovery sequence, description fetches included, because binding per window let a
     * television that answered at the end of a window be fetched after the unbind.
     */
    suspend fun search(timeoutMs: Long): List<DlnaDevice>? {
        if (!initialized) return null
        return try {
            DLNACast.search(timeoutMs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A cancelled search is not a failed one: swallowing this would have the cancelled
            // screen say the search could not start over a newer one that is already running.
            throw e
        } catch (e: Throwable) {
            logError(e)
            null
        }
    }

    /**
     * The local network a search should go out on, or null when there is none.
     *
     * A saved network that is not connected still reports a Wi-Fi transport, so the transport
     * alone is not enough: binding to a disconnected interface sends nothing and takes the rest of
     * the app off the network for the window. The default network wins when it is already local,
     * because that is where the television has always been reachable; failing that, any connected
     * local one, since with mobile data also up the television does not have to be on the default.
     */
    private fun localNetwork(manager: android.net.ConnectivityManager): android.net.Network? {
        fun isLocal(network: android.net.Network): Boolean {
            val caps = manager.getNetworkCapabilities(network) ?: return false
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            ) return false
            // getNetworkInfo(Network) is deprecated and only exists from API 23; where it is
            // missing the transport check above is all we have to go on.
            val info = runCatching { manager.getNetworkInfo(network) }.getOrNull()
            return info == null || info.isConnected
        }
        val default = manager.activeNetwork
        if (default != null && isLocal(default)) return default
        return manager.allNetworks.firstOrNull { isLocal(it) }
    }

    private val bindLock = Any()
    private var bindOwners = 0
    private var boundManager: android.net.ConnectivityManager? = null
    private var boundNetwork: android.net.Network? = null

    /**
     * Hold the process on the local network until [unbindLocalNetwork] is called once per call
     * here. Counted, not switched per search: a search is cancellable and the next one can bind
     * before the old one's cleanup runs, so an uncounted unbind could drop the live search's bind
     * and put it back on the default network, which is the fault this exists to fix.
     *
     * The library joins its multicast group with no interface and sends on a plain socket, so its
     * traffic follows the process default network. With a VPN up that is the tunnel and the search
     * hears nothing.
     */
    fun bindLocalNetwork(): Boolean {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return false
        val network = localNetwork(manager) ?: return false
        synchronized(bindLock) {
            // Also when the network itself changed: later owners only add to the count, so a hold
            // taken on the Wi-Fi he has since left would keep the process on a dropped network
            // and the next search would bind nothing at all.
            if (bindOwners == 0 || network != boundNetwork) {
                val ok = runCatching { manager.bindProcessToNetwork(network) }.getOrDefault(false)
                if (!ok) return false
                boundManager = manager
                boundNetwork = network
            }
            bindOwners++
        }
        return true
    }

    /** Gives back one [bindLocalNetwork]; the process is let go when the last owner does. */
    fun unbindLocalNetwork() {
        synchronized(bindLock) {
            if (bindOwners == 0) return
            bindOwners--
            if (bindOwners > 0) return
            runCatching { boundManager?.bindProcessToNetwork(null) }
            boundManager = null
            boundNetwork = null
        }
    }

    /**
     * The phone's own address on the network the cast will use, or null when there is none.
     *
     * Walking the interfaces and taking the first private IPv4 picks the wrong one as soon as
     * mobile data is also up: the television would be handed a cellular address it cannot reach
     * and would sit loading forever, which is the complaint this work started from.
     */
    fun localAddress(): String? {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager
        val network = synchronized(bindLock) { boundNetwork }
            ?: manager?.let { localNetwork(it) }
        val fromNetwork = network?.let { chosen ->
            runCatching {
                manager?.getLinkProperties(chosen)?.linkAddresses
                    ?.map { it.address }
                    ?.filterIsInstance<java.net.Inet4Address>()
                    ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress
            }.getOrNull()
        }
        // Only when the chosen network cannot say: an enumerated address still beats none.
        return fromNetwork ?: DlnaProxy.localAddress()
    }

    /** Whether a link can be served from the phone at all, on the network the cast will use. */
    fun canServe(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return localAddress() != null
    }

    /**
     * True when any connected network is a Wi-Fi or Ethernet one, not only the default one: with
     * mobile data also up, the default is the cellular network while the television is still
     * reachable over Wi-Fi, and with a VPN the default is the tunnel.
     */
    fun onLocalNetwork(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return true
        // The same rule the search binds by: a saved network that is not connected is not a
        // network the television can be reached on, so it must not pass for one here either.
        return manager.allNetworks.any { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@any false
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            ) return@any false
            val info = runCatching { manager.getNetworkInfo(network) }.getOrNull()
            info == null || info.isConnected
        }
    }

    /**
     * Hand the television a URL this phone serves, not the source's own, so the source's headers
     * go out with every request. The subtitle goes through the same server for the same reason.
     *
     * [linkHeaders] are the chosen link's own headers, including its Referer.
     */
    suspend fun cast(
        device: DlnaDevice,
        url: String,
        mediaTitle: String?,
        subtitleUrl: String?,
        subtitleMime: String?,
        linkHeaders: Map<String, String>,
        localFile: String? = null,
        /** The kind of stream the source declared, so the name and type are not guessed. */
        linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null,
        /** The episode this cast is for; on a switch the queue index has not moved yet. */
        episodeId: Int? = null
    ): Boolean {
        if (!initialized) return false
        // A next/previous switch casts onto a session that is already playing through the shared
        // proxy. If it fails, that episode has to keep playing, with its own link's headers.
        val hadSession = sessionLive
        val previous = if (hadSession) DlnaProxy.savedState() else null
        // No server, no cast: a bare URL would be refused by the source while the television
        // reported a success that shows nothing.
        // A downloaded episode is served from the file, so no source is asked for anything and
        // the set gets the same bytes the phone would play on its own.
        // What a started file is served as, not just its URL: the name and the type come back
        // with it, so the DIDL below and the proxy's own answers are the same pair.
        val started = if (localFile != null) DlnaProxy.startFile(localFile, localAddress()) else null
        val base = if (localFile != null) {
            started?.url
        } else {
            DlnaProxy.start(linkHeaders, linkType, localAddress())
        } ?: return false
        // The DIDL protocolInfo is what the set reads before it fetches anything, and UPnPCast
        // only knows mp4, mkv, m3u8 and mp3, defaulting to video/mp4.
        // A downloaded episode is typed from the name the proxy resolved when it started the file,
        // which is the same name its own answers use. It used to be typed from the content URI, so
        // every download was announced video/mp4 while the proxy served the file's real type, and
        // the set had two answers for one file.
        // For a link, the first bytes decide once and the proxy keeps that verdict: the DIDL, the
        // HEAD probe and the GET all answer from it, so a link whose address looks like an mp4 and
        // whose answer is a playlist is announced as the playlist it is. The source's declared type
        // cannot do this job - an extractor that calls an HLS link VIDEO is the shape this exists
        // for - so it is only the fallback when the bytes identify nothing.
        // Off the main thread: this is one ranged request, and the caller starts a cast from
        // lifecycleScope, which is the main dispatcher.
        val sniffed = if (localFile == null) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                DlnaProxy.sniffKind(url) ?: DlnaProxy.resolveSniff(url)
            }
        } else null
        // The name the set is handed carries the verdict too: named before the sniff, a sniffed
        // playlist reached a set that picks its player from the extension as stream.mp4 while the
        // DIDL said mpegurl.
        val localUrl = if (localFile != null) base else (DlnaProxy.localUrl(url, sniffedKind = sniffed) ?: url)
        // A download carries no subtitle the set could fetch: the source's is a URL, not a file.
        val localSubtitle = if (localFile != null) {
            null
        } else {
            // A subtitle is handed over as a subtitle, so its name says .srt rather than .mp4.
            subtitleUrl?.let { DlnaProxy.localUrl(it, subtitle = true) ?: it }
        }
        val linkMime = started?.mime ?: when (sniffed) {
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mpd" -> "application/dash+xml"
            else -> DlnaProxy.mimeFor(url, linkType)
        }
        // The type the proxy will really serve, from the same rule it names and types the subtitle
        // with. The source's declared type is not that rule: a .ass subtitle announced as subrip
        // was served as text/x-ssa, and a set that trusts the DIDL picked the wrong parser. A .vtt
        // subtitle still goes out as text/vtt rather than always text/srt.
        val subMime = DlnaProxyRules.subtitleMime(localSubtitle ?: subtitleMime.orEmpty())
        val options = CastOptions(
            subtitleUri = localSubtitle,
            subtitleMimeType = subMime,
            mimeType = linkMime,
            // The library picks the class from the type: videoItem for anything starting with
            // "video" or containing mpegurl, audioItem.musicTrack otherwise. A DASH manifest is
            // application/dash+xml, which matched neither, so the set was told the cast was music
            // and a set that chooses its player from upnp:class would not open the video.
            upnpClass = "object.item.videoItem",
            // What the proxy already knows about the length: a downloaded file's own size, or the
            // total its probe read out of the source's answer. The set is told before it fetches,
            // so it has a length to show and a file to seek in.
            sizeBytes = started?.size ?: DlnaProxy.knownSize(url)
        )
        // A cancelled caller (a rotation, a closed screen) must not cut the command in half, and
        // must not leave a half-made session behind either: everything from the handshake to the
        // notification is one cast, and it is kept only if the session it started still exists.
        val generation = sessionGeneration
        connectingDevice = device.name
        handshakes.incrementAndGet()
        try {
            return withContext(kotlinx.coroutines.NonCancellable) {
                val sent = runCatching { DLNACast.castToDevice(device, localUrl, mediaTitle, options) }
                    .getOrElse { false }
                if (!sent) {
                    // Only a cast that started the server may stop it: on a switch the old
                    // episode is still being served through it.
                    connectingDevice = null
                    if (hadSession) DlnaProxy.restore(previous) else DlnaProxy.stop()
                    return@withContext false
                }
                // The check and the claim are one decision: an endSession that slipped between
                // them would leave a live flag on an engine that is already being cleaned up.
                val claimed = synchronized(sessionLock) {
                    if (generation != sessionGeneration || !initialized) {
                        false
                    } else {
                        title = mediaTitle
                        deviceLabel = device.name
                        connectingDevice = null
                        sessionLive = true
                        sawPlayback = false
                        stoppedAnswers = 0
                        missedAnswers = 0
                        silentSince = 0L
                        stuckSince = 0L
                        // lastPositionMs is deliberately kept: on a switch it holds the old
                        // episode's tail from the last poll, which is exactly the baseline the new
                        // one must beat. A fresh cast starts from -1 because endSession clears it.
                        switchFailed = false
                        deliberateStop = false
                        awaitingPlayback = true
                        awaitingSince = android.os.SystemClock.elapsedRealtime()
                        // The episode is bound to the session here, at the claim: reading the queue
                        // at write time would let a cast flow that never landed point this session
                        // at an episode it is not playing.
                        // Bound to the episode being cast. On next/previous the queue index has
                        // not moved yet, so reading the index here bound the session to the
                        // episode he had just left: that one was marked watched and its download
                        // was deleted, and the new one's position was saved onto it.
                        sessionEpisode = DlnaQueue.episodeById(episodeId)
                            ?: DlnaQueue.currentEpisode()
                        sessionEpisodeId = sessionEpisode?.id
                        watchedProgressMs = -1L
                        watchedHandled = false
                        resumeFloor = 0L
                        lastSavedAt = 0L
                        lastSavedPosition = 0L
                        // The engine a session was claimed on is not the one a queued cleanup
                        // was written for, whatever order the two land in.
                        sessionGeneration++
                        // A2: the poll that marks watched, deletes the finished episode's
                        // download and saves the position runs in a service from here, so it
                        // keeps working with the app backgrounded or the phone locked.
                        this@DlnaRemote.context?.let {
                            runCatching {
                                com.lagradost.cloudstream3.services.DlnaCastService.start(it)
                            }
                        }
                        true
                    }
                }
                if (!claimed) {
                    // The session ended while the television was being handed the URL, so it is
                    // opening a stream nothing serves. Take the command back, do not pretend.
                    connectingDevice = null
                    runCatching { DLNACast.stop() }
                    DlnaProxy.stop()
                    return@withContext false
                }
                // The library keeps the last position around; a new URL must not inherit it.
                runCatching { DLNACast.clearProgressCache() }
                // Raised here rather than by the screen, so a rotation during the handshake cannot
                // leave a live session with no notification to come back to.
                context?.let { DlnaNotification.show(it, mediaTitle, device.name) }
                // The remembered level is put on the set once it is playing, so the episode does
                // not start loud and get turned down under him.
                savedVolume(context)?.let { runCatching { DLNACast.setVolume(it) } }
                true
            }
        } finally {
            handshakes.decrementAndGet()
        }
    }

    /** A cast that was accepted and never started: the remote says so instead of going quiet. */
    fun consumeSwitchFailure(): Boolean {
        val failed = switchFailed
        switchFailed = false
        return failed
    }

    /** What a liveness check found: it answered, it did not answer in time, or there is no session. */
    enum class Liveness { ANSWERED, UNKNOWN, ENDED }

    /**
     * Whether a session that is flagged live is really still there.
     *
     * The flag alone is not evidence: the library keeps a current device until shutdown(), so a
     * session can look connected while the television is in standby with its services closed.
     * Only the library having no device at all ends a session here. A query that goes unanswered
     * is unknown, not dead: one GetPositionInfo is allowed eight seconds, and ending a working
     * cast because a set was busy would cut the stream for nothing. The poll loop already owns
     * the rule for deciding a session is gone.
     *
     * Runs uncancellable with its own deadline, so a screen going away can neither cut the check
     * in half nor turn its cancellation into an answer.
     */
    suspend fun checkAlive(context: Context?): Liveness = withContext(kotlinx.coroutines.NonCancellable) {
        if (!initialized || !sessionLive) return@withContext Liveness.ENDED
        val state = runCatching { DLNACast.getState() }.getOrNull()
        if (state?.isConnected != true) {
            endSession(context)
            return@withContext Liveness.ENDED
        }
        val answered = withTimeoutOrNull(CHECK_ANSWER_MS) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { DLNACast.getProgress() }.getOrNull() != null
            }
        }
        if (answered == true) Liveness.ANSWERED else Liveness.UNKNOWN
    }

    /** True when he asked for the stop, so the screen does not call it a failure. */
    fun consumeDeliberateStop(): Boolean {
        val deliberate = deliberateStop
        deliberateStop = false
        return deliberate
    }

    /**
     * The live session as one snapshot, or null when nothing of ours is playing.
     *
     * Silence is the only signal that a renderer is gone: the library maps every failed query to
     * IDLE, so a busy or unreachable television would otherwise look stopped. Only a progress
     * query that answers nothing counts as silence, and only after a long one. A real STOPPED
     * answer ends a session that has played, after more than two of them running.
     */
    suspend fun snapshot(context: Context? = null): RemoteSnapshot? {
        if (!initialized || !sessionLive) return null
        val state = runCatching { DLNACast.getState() }.getOrNull() ?: return null
        if (!state.isConnected && handshakes.get() == 0) {
            endSession(context)
            return null
        }
        val transport = runCatching { DLNACast.getPlaybackState() }.getOrNull()
        val progress = runCatching { DLNACast.getProgress() }.getOrNull()
        // A cast in flight is deliberately replacing what is playing, and a renderer says STOPPED
        // or nothing while it is being handed the new URL. Nothing here may judge it until the
        // handshake is done, or a working switch is reported as a failed one.
        if (handshakes.get() > 0) {
            val during = runCatching { DLNACast.getVolume() }.getOrNull()
            val duringVolume = during?.first?.takeIf { it in 0..100 }
            return RemoteSnapshot(
                protocol = RemoteProtocol.DLNA,
                deviceName = deviceLabel ?: state.currentDevice?.name,
                title = title,
                isPlaying = transport == DLNACast.PlaybackState.PLAYING,
                positionMs = progress?.first,
                durationMs = progress?.second?.takeIf { it > 0 },
                volume = duringVolume,
                isMuted = during?.second ?: state.isMuted,
                canSeek = progress != null,
                canVolume = duringVolume != null,
                lost = false
            )
        }

        // An advancing position is proof the television is playing, whatever its transport query
        // says: the library maps a query it cannot run to IDLE, and TRANSITIONING to BUFFERING.
        // The number has to be the renderer's own: getProgress() returns its cache plus elapsed
        // time, interpolated only while the library's own cached transport state is PLAYING, so a
        // stale PLAYING next to a frozen position would still look like an advance.
        // Only paid for when the transport query cannot be trusted: a healthy PLAYING poll is
        // already the answer, and every poll here is three or four SOAP requests to the television.
        val realtime = if (transport != DLNACast.PlaybackState.PLAYING || awaitingPlayback) {
            runCatching { DLNACast.getProgressRealtime() }.getOrNull()
        } else {
            null
        }
        val position = realtime?.first
        val advanced = position != null && lastPositionMs >= 0L && position > lastPositionMs
        if (position != null) lastPositionMs = position
        if (advanced) {
            stuckSince = 0L
            stoppedAnswers = 0
            awaitingPlayback = false
            awaitingSince = 0L
            // Proof it played, so a STOPPED answer later is an ending and not a start-up state.
            sawPlayback = true
        }

        // A cast the television accepted but never started: the bar must not sit at zero forever.
        if (awaitingPlayback) {
            val waited = android.os.SystemClock.elapsedRealtime() - awaitingSince
            if (transport == DLNACast.PlaybackState.PLAYING) {
                awaitingPlayback = false
                awaitingSince = 0L
            } else if (awaitingSince > 0L && waited >= SWITCH_BUDGET_MS) {
                awaitingPlayback = false
                awaitingSince = 0L
                switchFailed = true
                endSession(context)
                return null
            }
        }

        // A renderer that answers every poll but never reports playing, paused or stopped is
        // stuck: the library maps a transport query it cannot run to IDLE, so the session would
        // otherwise live for ever with the bar, the notification and the proxy open. An advancing
        // position is what keeps this from ending a cast that is working.
        val stuck = transport == null ||
                transport == DLNACast.PlaybackState.IDLE ||
                transport == DLNACast.PlaybackState.BUFFERING ||
                transport == DLNACast.PlaybackState.ERROR
        if (stuck) {
            if (stuckSince == 0L) stuckSince = android.os.SystemClock.elapsedRealtime()
            if (android.os.SystemClock.elapsedRealtime() - stuckSince >= STUCK_CEILING_MS) {
                endSession(context)
                return null
            }
        } else {
            stuckSince = 0L
        }

        if (progress != null) {
            // What the app follows while this session is up: the television's minute, not the
            // phone's. Written where the poll can see it and read back by tvPositionMs().
            tvPosition = progress.first
            tvDuration = progress.second
        }

        if (progress == null) {
            // Nothing answered at all: only a long run of silence ends this, never one miss.
            missedAnswers++
            if (silentSince == 0L) silentSince = android.os.SystemClock.elapsedRealtime()
            val silence = android.os.SystemClock.elapsedRealtime() - silentSince
            if (missedAnswers >= MISSED_ANSWERS_TO_END || silence >= SILENT_CEILING_MS) {
                endSession(context)
                return null
            }
        } else {
            missedAnswers = 0
            silentSince = 0L
            when (transport) {
                DLNACast.PlaybackState.STOPPED -> {
                    if (sawPlayback) {
                        stoppedAnswers++
                        if (stoppedAnswers >= STOPPED_ANSWERS_TO_END) {
                            endSession(context)
                            return null
                        }
                    }
                }
                DLNACast.PlaybackState.PLAYING -> {
                    sawPlayback = true
                    stoppedAnswers = 0
                }
                // Paused, buffering or idle: a pause is not an ending, and start-up is idle.
                else -> stoppedAnswers = 0
            }
        }

        // The renderer's own reading, and nothing else: the library's cached state can hold a
        // number the television has long since left, and an old number shown as the current one
        // is worse than saying it is unknown.
        // Every screen that polls the television keeps the app's resume point in step with it,
        // and marks the episode watched when the set crosses the watched point.
        markWatchedIfReached()
        saveTvPositionIfDue()

        val fresh = runCatching { DLNACast.getVolume() }.getOrNull()
        val volume = fresh?.first?.takeIf { it in 0..100 }
        val muted = fresh?.second ?: state.isMuted
        return RemoteSnapshot(
            protocol = RemoteProtocol.DLNA,
            deviceName = deviceLabel ?: state.currentDevice?.name,
            title = title,
            isPlaying = transport == DLNACast.PlaybackState.PLAYING,
            positionMs = progress?.first,
            durationMs = progress?.second?.takeIf { it > 0 },
            volume = volume,
            isMuted = muted,
            canSeek = progress != null,
            canVolume = volume != null,
            // Nothing answered this poll, but the session is not over yet: the bar keeps the last
            // good numbers and says they are old.
            lost = progress == null || missedAnswers > 0
        )
    }

    suspend fun play(): Boolean = runCatching { DLNACast.play() }.getOrDefault(false)

    suspend fun pause(): Boolean = runCatching { DLNACast.pause() }.getOrDefault(false)

    suspend fun stop(): Boolean {
        deliberateStop = true
        val ok = runCatching { DLNACast.stop() }.getOrDefault(false)
        endSession(null)
        return ok
    }

    /** Ends the session and gives everything back: the notification, the queue, the engine. */
    fun endSession(context: Context?) {
        var endedAt = 0L
        var downloads: Set<Int> = emptySet()
        synchronized(sessionLock) {
            sessionGeneration++
            endedAt = sessionGeneration
            sessionLive = false
            initialized = false
            title = null
            deviceLabel = null
            stoppedAnswers = 0
            missedAnswers = 0
            silentSince = 0L
            stuckSince = 0L
            lastPositionMs = -1L
            tvPosition = 0L
            tvDuration = 0L
            sessionEpisodeId = null
            sessionEpisode = null
            watchedHandled = false
            downloads = synchronized(pendingDeletes) {
                val copy = pendingDeletes.toSet()
                pendingDeletes.clear()
                copy
            }
            resumeFloor = 0L
            lastSavedAt = 0L
            watchedProgressMs = -1L
            lastSavedPosition = 0L
            sawPlayback = false
            awaitingPlayback = false
            awaitingSince = 0L
        }
        DlnaProxy.stop()
        // Only now: a file that reached the watched point may have been the one being served.
        downloads.forEach { id ->
            (context ?: this.context)?.let { deleteWatchedDownload(it, id) }
        }
        DlnaQueue.clear()
        // The service that was watching this session has nothing left to watch.
        (context ?: this.context)?.let {
            runCatching { com.lagradost.cloudstream3.services.DlnaCastService.stop(it) }
        }
        // The screen that started the session may be long gone, so the notification is cleared
        // here with the application context rather than by whichever caller happens to have one.
        (context ?: this.context)?.let { runCatching { DlnaNotification.cancel(it) } }
        // The flags above are already false, so isLive() answers at once; the engine itself is
        // given back on the queue, because cleanup waits for the old engine to finish and this is
        // called from the one-second snapshot poll on the main thread as well as from stop.
        engineQueue.execute {
            // A restart may have run first and created a new engine, which bumps the generation;
            // tearing that down here would leave `initialized` claiming an engine that no longer
            // exists and the next search would come back empty rather than saying it could not run.
            // The lock only takes the decision: cleanup blocks for seconds and must never be held
            // under it, or a cast starting meanwhile would wait on the main thread inside it.
            val stale = synchronized(sessionLock) { sessionGeneration == endedAt }
            if (stale) runCatching { DLNACast.cleanup() }
        }
    }

    suspend fun seekTo(positionMs: Long): Boolean = runCatching {
        // A seek starts the progress over: the jump itself must never count as watching, so the
        // next poll only records where it landed and the mark waits for forward progress from it.
        watchedProgressMs = -1L
        DLNACast.seek(positionMs.coerceAtLeast(0))
    }.getOrDefault(false)

    /**
     * One volume command, answered by the renderer: it returns what the television says its volume
     * is afterwards, not what we asked for. Null means the renderer would not answer at all.
     */
    suspend fun setVolume(volume: Int): Int? {
        val target = volume.coerceIn(0, 100)
        rememberVolume(context, target)
        runCatching { DLNACast.setVolume(target) }
        return readVolume()
    }

    /**
     * The renderer's own reading, forced rather than taken from the library's ten second cache, so
     * a second press a moment later sees the result of the first.
     */
    suspend fun readVolume(): Int? {
        runCatching { DLNACast.refreshVolumeCache() }
        val fresh = runCatching { DLNACast.getVolume() }.getOrNull()
        // No fallback to the cached state: a stale number read back as current is a lie.
        return fresh?.first?.takeIf { it in 0..100 }
    }

    suspend fun setMuted(muted: Boolean): Boolean =
        runCatching { DLNACast.setMute(muted) }.getOrDefault(false)
}

/** Where the bar keeps the level he last set. */
private const val DLNA_PREFS = "dlna_remote"

private const val DLNA_VOLUME_KEY = "volume"
