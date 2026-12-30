package com.lagradost.cloudstream3.remote

import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.remote.dlna.DlnaAacGain
import com.lagradost.cloudstream3.remote.dlna.DlnaTsStreamGain
import fi.iki.elonen.NanoHTTPD
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone in the middle.
 *
 * A television asks for a bare URL and sends no Referer and no User-Agent, and his sources answer
 * those with a 403 while the renderer still reports that the cast worked. So the chosen link is
 * served from the phone instead: the television asks this server, this server asks the source with
 * the link's own headers, and the bytes come back through it.
 *
 * Playlists are rewritten on the way out, because an HLS source wants the same headers on every
 * segment and key, not only on the playlist. Every child URL is pointed back at this server.
 *
 * One upstream request at a time, and the server is stopped with the session: nothing here
 * outlives the cast it was started for.
 */
object DlnaProxy {
    private const val PATH_PREFIX = "/v/"

    /** The path a finished download is handed out on, so a television can play a local file. */
    private const val FILE_PREFIX = "/f/"
    private const val PORT_START = 8099
    private const val PORT_TRIES = 10
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
    /**
     * How long a second request waits for the one slot.
     *
     * A television fetches one thing at a time, and a playing episode holds the slot for its whole
     * length - so a second connection during playback waited ninety seconds and then got a 503,
     * long after the set's own read timeout had already given up on it. The wait is bounded by the
     * renderer's patience instead: refuse quickly and honestly, and let it ask again.
     */
    private const val LOCK_WAIT_SECONDS = 8L
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/122.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var server: Server? = null

    @Volatile
    private var token: String = ""

    @Volatile
    private var headers: Map<String, String> = emptyMap()

    /**
     * What is being served right now: the file, its segment, its name and its type.
     *
     * One object behind one volatile reference, so a request can never see half of a switch. These
     * were four separate fields, and serveFile read the file and then the segment: a request landing
     * between the writes passed the guard with the new file and the old segment, which is exactly
     * what the guard exists to stop.
     */
    private data class Served(
        val fileUri: String? = null,
        val segment: String? = null,
        val name: String? = null,
        val mime: String? = null,
    )

    @Volatile
    private var served = Served()

    /** The downloaded file this server is handing out, or null when it is proxying a link. */
    private val fileUri: String? get() = served.fileUri

    /**
     * The kind of link being served, as the source declared it. Without it the name and the type
     * had to be guessed from the URL, and a stream behind ?file=ep.mkv or an HLS master with no
     * .m3u8 in the address was handed over as mp4 and then failed to decode on the set.
     */
    @Volatile
    private var linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null

    /** The URL the renderer was given first; every other request is one of its children. */
    @Volatile
    private var rootTarget: String? = null

    @Volatile
    private var baseUrl: String? = null

    /**
     * Held around every publish and every read of the session's identity - the headers, the
     * declared type and the root target - so a saved state cannot mix two casts.
     *
     * They were three separate volatiles: the player and the remote can start a cast at the same
     * time, and a restore could then put one episode's headers back with another's declared type
     * and root, which is the same torn-pair defect the file quad had.
     */
    private val stateLock = Any()

    /**
     * What the first bytes said a URL is, per URL, so every answer about it agrees.
     *
     * The sniff ran only for a GET, so the HEAD probe answered text/plain - or video/mp4 when the
     * source sent no type - for a link the GET then served as a rewritten playlist, and the DIDL
     * announced a third answer before any request at all. One verdict, asked once, kept here.
     */
    private val sniffCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * How long each probed link is, in bytes, so the DIDL can say it.
     *
     * A set that is handed a resource with no size has no length to show and no file to seek in:
     * its total climbs while it plays and a relative seek is refused. The probe already asks the
     * source for its first bytes, and the answer says how many there are, so the number is free.
     */
    private val sizeCache = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The level under the set's own volume, as a fraction of the sound it is given.
     *
     * Some sets have no volume to write under: they answer that they take no volume at all, and
     * the level has nowhere to go. For those the sound itself is lowered on its way through the
     * proxy, frame by frame, so the set plays what it is handed and nothing on it has to move.
     */
    @Volatile
    private var streamLevel: Float = 1f

    /** Puts the level into the sound itself. 100 is the sound as it is. */
    fun setStreamLevel(percent: Int) {
        streamLevel = (percent.coerceIn(0, 100) / 100f)
    }

    /** The level the sound is being lowered to, as a fraction. */
    fun streamLevel(): Float = streamLevel

    /**
     * Whether the sound of what is being served can be lowered on its way through the phone.
     *
     * A transport stream is the one shape where the sound sits in its own frames, and a segment of
     * an HLS playlist is one too - that is the cast the phone makes most often. Whether the frames
     * inside are AAC is decided when the first one arrives, and a stream that is not is passed
     * through untouched; this only says the road exists, which is what the screen needs to know
     * before it offers the level at all.
     */
    fun canLowerSound(): Boolean {
        val mime = served.mime.orEmpty()
        if (mime.startsWith("video/mp2t")) return true
        if (mime.contains("mpegurl")) return true
        if (linkType == com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8) return true
        val root = rootTarget ?: return false
        when (sniffCache[root]) {
            "ts" -> return true
            "m3u8" -> return true
        }
        val path = root.substringBefore('?').substringBefore('#')
        return DlnaProxyRules.mimeForPath(path).startsWith("video/mp2t")
    }

    /**
     * [body] with the level applied to its sound, when it is a transport stream and the level is
     * not already where the set holds it.
     *
     * A transport stream is the one shape this can be done in without decoding the picture: the
     * sound sits in its own frames inside it, each with its own length, and the rest of the bytes
     * are passed on untouched. Anything else is handed over exactly as it arrived - a level that
     * cannot be applied must never cost the picture.
     */
    internal fun leveled(
        body: java.io.InputStream,
        type: String?,
        target: String,
    ): java.io.InputStream {
        val level = streamLevel
        if (level >= 0.999f) return body
        // Only the URL the renderer was given carries a declared type; every other request is one
        // of its children, and a segment is a transport stream by its own extension.
        val effective = type ?: DlnaProxyRules.mimeForPath(
            target.substringBefore('?').substringBefore('#')
        )
        if (!effective.startsWith("video/mp2t")) return body
        return DlnaTsStreamGain(body, DlnaAacGain(level))
    }

    /** The length the probe found for [upstream], or null when the source never said. */
    fun knownSize(upstream: String): Long? = sizeCache[upstream]?.takeIf { it > 0L }

    /** The verdict for a URL, or null when the bytes identify nothing (or could not be read). */
    fun sniffKind(upstream: String): String? = sniffCache[upstream]?.ifEmpty { null }

    /**
     * Reads the first bytes of [upstream] once and remembers what they say.
     *
     * Used before the cast so the DIDL, the HEAD and the GET give one answer, and by the HEAD
     * branch, which has no body of its own to look at.
     */
    fun resolveSniff(upstream: String): String? {
        sniffCache[upstream]?.let { return it.ifEmpty { null } }
        val kind = runCatching {
            val connection = java.net.URL(upstream).openConnection() as java.net.HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            headers.forEach { (key, value) ->
                if (key.isNotBlank()) runCatching { connection.setRequestProperty(key, value) }
            }
            if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                runCatching { connection.setRequestProperty("User-Agent", DEFAULT_UA) }
            }
            runCatching { connection.setRequestProperty("Range", "bytes=0-${DlnaSniff.BYTES - 1}") }
            try {
                // The length is taken from the same probe the verdict comes from, so the DIDL can
                // tell the set how long the file is before it fetches anything. A set that is not
                // told the length can treat the stream as live: its total climbs as it plays and
                // it refuses a relative seek.
                runCatching {
                    val total = DlnaProxyRules.totalFromContentRange(
                        connection.getHeaderField("Content-Range")
                    ) ?: connection.contentLengthLong.takeIf {
                        // A ranged answer's Content-Length is the length of the range, not the file.
                        it > 0L && connection.responseCode == java.net.HttpURLConnection.HTTP_OK
                    }
                    if (total != null && total > 0L) sizeCache[upstream] = total
                }
                val head = ByteArray(DlnaSniff.BYTES)
                val read = connection.inputStream.use { it.read(head) }
                if (read > 0) DlnaSniff.extension(head.copyOf(read)) else null
            } finally {
                runCatching { connection.disconnect() }
            }
        }.getOrNull()
        sniffCache[upstream] = kind ?: ""
        return kind
    }

    /** Remembers the verdict the GET already worked out, so the next HEAD does not ask again. */
    fun rememberSniff(upstream: String, kind: String?) {
        sniffCache[upstream] = kind ?: ""
    }

    fun isRunning(): Boolean = server?.isAlive == true

    /**
     * The phone's own address on the local network. Without one there is nothing for a television
     * to reach, and the cast is refused at the point of choosing rather than sent to fail.
     */
    fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    /** Whether a link can be served from the phone at all. */
    fun canServe(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return localAddress() != null
    }

    /**
     * Start serving with the headers the source wants. Null means the phone has no reachable
     * address or no port could be opened, and the caller must say so instead of casting.
     */
    fun start(
        linkHeaders: Map<String, String>,
        linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null,
        address: String? = null
    ): String? {
        // The caller knows which network the discovery used, and an address picked off the wrong
        // interface is one the television cannot reach; enumeration is only the fallback.
        // Resolved before anything is written: a start that cannot find a host must leave a
        // server that is already serving an episode exactly as it was.
        val host = address ?: localAddress() ?: return null
        // Taken under the lock, like every other read of the session identity: four separate
        // reads could capture two casts, and a failed start then put that mix back.
        val previousHeaders: Map<String, String>
        val previousServed: Served
        val previousType: com.lagradost.cloudstream3.utils.ExtractorLinkType?
        val previousRoot: String?
        synchronized(stateLock) {
            previousHeaders = headers
            previousServed = served
            previousType = this.linkType
            previousRoot = rootTarget
        }
        // One block, one publish. Two blocks let a save land between them and pair the new file
        // quad with the old root, and a failed switch then restored that torn pair.
        synchronized(stateLock) {
            headers = linkHeaders
            this.linkType = linkType
            served = Served()
            // A new cast is a new root. The previous episode's URL used to stay the root, so the
            // next episode's URL was treated as one of its children: the declared type was not
            // applied to it, and a declared M3U8 whose address has no .m3u8 and whose answer is
            // text/plain or octet-stream streamed through unrewritten, so every child got a 403.
            rootTarget = null
        }
        val live = ensureServer()
        if (live == null) {
            // Nothing was started, so nothing may be left looking as if the new link were serving.
            synchronized(stateLock) {
                headers = previousHeaders
                this.linkType = previousType
                served = previousServed
                rootTarget = previousRoot
            }
            return null
        }
        baseUrl = "http://$host:${live.listeningPort}/v/$token"
        return baseUrl
    }

    /**
     * Serve a finished download instead of an upstream URL.
     *
     * A television cannot open a file on the phone and will not read a content URI, so a
     * downloaded episode is handed to it the same way a link is: over this server, with byte
     * ranges so the set can seek. The URL returned here is the file itself, not a proxy entry.
     */
    /** What a started file is served as: the URL, the name the set sees, and its type. */
    data class StartedFile(val url: String, val name: String, val mime: String, val size: Long? = null)

    suspend fun startFile(fileUri: String, address: String? = null): StartedFile? {
        val host = address ?: localAddress() ?: return null
        // Taken under the lock: four separate reads could capture two casts, and a failed start then
        // put that mix back.
        val previousHeaders: Map<String, String>
        val previousType: com.lagradost.cloudstream3.utils.ExtractorLinkType?
        val previousRoot: String?
        val previousServed: Served
        synchronized(stateLock) {
            previousHeaders = headers
            previousType = this.linkType
            previousRoot = rootTarget
            previousServed = served
        }
        // Everything that can be slow or fail happens before anything is published, and off the
        // main thread: the resolver open, the sniff's read and the display-name query used to run
        // on the caller's thread - which is the UI thread - on every cast and every switch.
        val sniffed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            sniffExtension(fileUri)
        }
        val name = if (sniffed != null) "stream.$sniffed" else
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fileNameOf(fileUri) }
        val mime = if (sniffed != null) DlnaSniff.mime(sniffed) else DlnaProxyRules.mimeForPath(name)
        val segment = "${digestOf(fileUri)}-$name"
        // One block, one publish, the same shape start() uses: a save landing between two blocks
        // returned the previous cast's file quad with this cast's headers and root.
        synchronized(stateLock) {
            headers = emptyMap()
            this.linkType = null
            this.rootTarget = null
            served = Served()
        }
        val live = ensureServer()
        if (live == null) {
            synchronized(stateLock) {
                headers = previousHeaders
                this.linkType = previousType
                served = previousServed
                this.rootTarget = previousRoot
            }
            return null
        }
        // The name and type are resolved above, before anything is published; the file itself and
        // its segment are published here together. Publishing the file first and the segment later
        // left a window on a next/previous switch where a Range request for the old segment passed
        // the guard and was served the new file's bytes under the old name - the very thing the
        // guard exists to stop.
        //
        // The first bytes get the first say: a download is named and typed from what is actually in
        // it, so an HLS download - a run of MPEG-TS packets under an .mp4 name - is served as .ts
        // and video/mp2t rather than as an mp4 the set cannot play. A file whose bytes identify
        // nothing keeps its own name, exactly as before.
        synchronized(stateLock) {
            served = Served(fileUri = fileUri, segment = segment, name = name, mime = mime)
        }
        // Encoded as a path segment, exactly like localUrl: a '#' or a '?' in a name used to
        // truncate the URL, so the set asked for a file the server did not have.
        val encoded = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        baseUrl = "http://$host:${live.listeningPort}/f/$token"
        return StartedFile("$baseUrl/$encoded", name, mime, sizeOf(fileUri))
    }

    /**
     * The container the first bytes of a file identify, or null when they identify none.
     *
     * Read through the content resolver so a file on a card works too, and never more than a couple
     * of kilobytes: this runs before the cast is sent, on the thread that asked for it.
     */
    /** How many bytes the file behind [uri] holds, or null when it cannot be asked. */
    private fun sizeOf(uri: String): Long? = runCatching {
        val target = android.net.Uri.parse(uri)
        val fromResolver = com.lagradost.cloudstream3.CloudStreamApp.context?.contentResolver
            ?.openAssetFileDescriptor(target, "r")
            ?.use { it.length }
        fromResolver?.takeIf { it > 0L }
            ?: java.io.File(uri).length().takeIf { it > 0L }
    }.getOrNull()

    private fun sniffExtension(uri: String): String? = runCatching {
        val target = android.net.Uri.parse(uri)
        com.lagradost.cloudstream3.CloudStreamApp.context?.contentResolver
            ?.openInputStream(target)?.use { stream ->
                val buffer = ByteArray(DlnaSniff.BYTES)
                var read = 0
                while (read < buffer.size) {
                    val count = stream.read(buffer, read, buffer.size - read)
                    if (count <= 0) break
                    read += count
                }
                DlnaSniff.extension(buffer.copyOf(read))
            }
    }.getOrNull()

    /** The one server this process serves on, started on the first cast that needs it. */
    private fun ensureServer(): Server? {
        server?.let { if (it.isAlive) return it }
        var started: Server? = null
        for (port in PORT_START until PORT_START + PORT_TRIES) {
            val candidate = Server(port)
            val ok = runCatching {
                candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            }.isSuccess
            if (ok) {
                started = candidate
                break
            }
        }
        val live = started ?: return null
        server = live
        token = UUID.randomUUID().toString().replace("-", "").take(16)
        return live
    }

    /**
     * The URL the television is given for one upstream URL.
     *
     * It ends in a real file name with a media extension. A renderer that only looks at the end
     * of the URL, which Smart_DMR-class sets do, answers "file type is unsupported" to a bare
     * token even when the bytes and the content type behind it are a perfect mp4.
     */
    fun localUrl(
        upstream: String,
        subtitle: Boolean = false,
        sniffedKind: String? = null,
    ): String? {
        val base = baseUrl ?: return null
        // A file session has no upstream URL to wrap, and a wrapped one would be served as a file.
        if (fileUri != null) return null
        // The name is a path segment and is encoded as one: his library and sources are full of
        // Arabic and spaced names, and an unencoded space, ? or # made a URL the set could not
        // request - a # even turned the rest into a fragment and the proxy answered "missing url".
        // Under the same lock as every other write of it: this one was the only unsynchronised
        // write, so a save could read a root that had not been published with its headers yet.
        synchronized(stateLock) { if (rootTarget == null) rootTarget = upstream }
        // The verdict from the first bytes, when there is one: a sniffed playlist named stream.mp4
        // reached a set that picks its player from the extension as an mp4, whatever the DIDL said.
        val name = URLEncoder.encode(nameFor(upstream, subtitle, sniffedKind), "UTF-8")
            .replace("+", "%20")
        return "$base/$name?u=" + URLEncoder.encode(upstream, "UTF-8")
    }

    /**
     * A file name for a link, with the extension the renderer expects to see.
     *
     * The declared type is passed only for the URL the renderer was given first. Every other URL
     * is one of its children, and a child named from the parent's type is a segment called
     * stream.m3u8.
     */
    private fun nameFor(
        upstream: String,
        subtitle: Boolean = false,
        sniffedKind: String? = null,
    ): String =
        DlnaProxyRules.nameFor(
            upstream,
            subtitle,
            linkType,
            isRoot = rootTarget == null || upstream == rootTarget,
            sniffedKind = sniffedKind
        )

    /**
     * The type the television is told in the DIDL, from the same mapping the proxy answers with.
     * Guessed from the URL alone it said video/mp4 for everything UPnPCast does not know, which is
     * the original complaint one layer in.
     */
    fun mimeFor(
        url: String,
        type: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null
    ): String = DlnaProxyRules.mimeFor(url, type)

    /**
     * The type a name implies, for a downloaded file and for a subtitle the source did not type.
     *
     * A download left untyped was declared video/mp4 by UPnPCast whatever the file was, and a
     * subtitle was always announced as text/srt.
     */
    fun mimeOfFile(path: String): String = DlnaProxyRules.mimeForPath(path)

    /** What a running server was started with, so a failed switch can put the old link back. */
    data class SavedState(
        val headers: Map<String, String>,
        val baseUrl: String?,
        val token: String,
        val fileUri: String?,
        val linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null,
        val rootTarget: String? = null,
        /**
         * The file this session handed out. Without it a restore put the URI back but not the
         * segment, so the still-playing episode's requests no longer matched and the /f/ guard
         * answered 404 for a file that was playing.
         */
        val servedSegment: String? = null,
        val servedName: String? = null,
        val servedMime: String? = null,
    )

    fun savedState(): SavedState? {
        if (!isRunning()) return null
        // One read of the holder, not four: taken separately, two casts in flight could capture the
        // URI of one file with the segment of another, and a failed switch then put that torn quad
        // back - the episode still playing was 404'd by the guard that exists to protect it.
        return synchronized(stateLock) {
            val snapshot = served
            SavedState(
                headers, baseUrl, token, snapshot.fileUri, linkType, rootTarget,
                snapshot.segment, snapshot.name, snapshot.mime
            )
        }
    }

    /**
     * Puts back what a running server was serving before a switch replaced its headers. Without
     * this a failed switch leaves the episode that is still playing asking the source with the
     * next episode's Referer, which the source answers with a 403 and a frozen picture.
     */
    fun restore(state: SavedState?) {
        if (state == null || !isRunning()) return
        synchronized(stateLock) {
            headers = state.headers
            baseUrl = state.baseUrl
            token = state.token
            served = Served(
                fileUri = state.fileUri,
                segment = state.servedSegment,
                name = state.servedName,
                mime = state.servedMime,
            )
            linkType = state.linkType
            rootTarget = state.rootTarget
        }
    }

    /** Stop serving. Called when the session ends, never later. */
    fun stop() {
        runCatching { server?.stop() }
        server = null
        // The next cast starts at the sound as it is: a level left behind would quietly quieten
        // an episode nobody asked it to touch.
        streamLevel = 1f
        synchronized(stateLock) {
            baseUrl = null
            token = ""
            headers = emptyMap()
            served = Served()
            linkType = null
            rootTarget = null
        }
    }

    /**
     * The path segment a file is served under: a digest of the URI, then the file's real name.
     *
     * Two downloads called episode.mp4 in different folders used to be one name on this server,
     * so a request still in flight for the old episode was answered with the new one's bytes.
     */
    private fun fileSegment(uri: String): String = "${digestOf(uri)}-${fileNameOf(uri)}"

    /**
     * The segment this session actually handed out, remembered when the file was started.
     *
     * The guard used to recompute the name through the content resolver on every request, so one
     * transient query failure changed the name and 404'd the file that was already playing.
     */
    private val servedSegment: String? get() = served.segment

    /**
     * The file's name and type, resolved once when the file was started.
     *
     * The DIDL the set is given and the answer the proxy sends were worked out separately - the
     * DIDL from the content URI, the proxy from the name it resolved - so one file could be
     * announced as video/mp4 and served as something else. Both now come from this pair.
     */
    private val servedName: String? get() = served.name

    private val servedMime: String? get() = served.mime

    /** A short digest of the URI, which is what makes the segment identify the file itself. */
    private fun digestOf(uri: String): String = runCatching {
        java.security.MessageDigest.getInstance("SHA-1")
            .digest(uri.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(8)
    }.getOrDefault("file")

    /**
     * The name of a downloaded file, as a person would recognise it.
     *
     * A content:// URI's own path is a number, so File(uri).name was a bare number with no
     * extension and the set refused a file it could not type. The provider knows the real name
     * under DISPLAY_NAME, and the mime type supplies the extension when the name has none.
     */
    private fun fileNameOf(uri: String): String {
        val parsed = runCatching { android.net.Uri.parse(uri) }.getOrNull()
        val fromResolver = parsed?.let { target ->
            runCatching {
                com.lagradost.cloudstream3.CloudStreamApp.context?.contentResolver
                    ?.query(
                        target,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
        }
        val name = (fromResolver ?: runCatching { java.io.File(uri).name }.getOrNull())
            .orEmpty()
            .substringAfterLast('/')
            .ifBlank { "stream" }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotBlank() && ext in DlnaProxyRules.knownExtensions) return name
        val mime = parsed?.let { target ->
            runCatching {
                com.lagradost.cloudstream3.CloudStreamApp.context?.contentResolver?.getType(target)
            }.getOrNull()
        }
        return "$name.${DlnaProxyRules.extensionForMime(mime) ?: "mp4"}"
    }

    private class Server(port: Int) : NanoHTTPD(port) {
        /** A television fetches one thing at a time; this keeps the phone to the same pace. */
        private val oneAtATime = Semaphore(1, true)

        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri ?: return plain(Response.Status.BAD_REQUEST, "bad request")
            if (uri.startsWith(FILE_PREFIX)) {
                if (!uri.removePrefix(FILE_PREFIX).startsWith(DlnaProxy.token)) {
                    return plain(Response.Status.NOT_FOUND, "not found")
                }
                return serveFile(session)
            }
            if (!uri.startsWith(PATH_PREFIX) || !uri.removePrefix(PATH_PREFIX).startsWith(DlnaProxy.token)) {
                return plain(Response.Status.NOT_FOUND, "not found")
            }
            val target = session.parameters["u"]?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: return plain(Response.Status.BAD_REQUEST, "missing url")
            if (!DlnaProxy.canServe(target)) return plain(Response.Status.BAD_REQUEST, "bad url")

            if (!oneAtATime.tryAcquire(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                return plain(Response.Status.SERVICE_UNAVAILABLE, "busy")
            }
            var handedOff = false
            try {
                var connection = open(target, session.headers, session.method == Method.HEAD)
                var status = connection.responseCode
                // A redirect the platform would not follow - https to http on a token'd CDN link
                // is the usual shape - used to fall into the normal branch as a 3xx below 400, so
                // the set was handed the redirect page and nothing said so. Followed here instead.
                var hops = 0
                while (status in 300..399 && hops < 3) {
                    val location = connection.getHeaderField("Location") ?: break
                    // Resolved against the address that answered, not against the one the set
                    // asked for: a second relative hop is relative to the first one, and resolving
                    // it against the original sent the request to a path that never existed.
                    val next = runCatching {
                        java.net.URI(connection.url.toString()).resolve(location).toString()
                    }.getOrNull() ?: break
                    if (!DlnaProxy.canServe(next)) break
                    runCatching { connection.disconnect() }
                    connection = open(next, session.headers, session.method == Method.HEAD)
                    status = connection.responseCode
                    hops++
                }
                var rangeProbe = false
                if (status >= 400 && session.method == Method.HEAD && status != 404) {
                    // Some CDNs refuse HEAD outright. The renderer only asked for the headers, so
                    // the probe is answered from a one-byte GET rather than failed.
                    runCatching { connection.errorStream?.close() }
                    runCatching { connection.disconnect() }
                    connection = open(
                        target,
                        DlnaProxyRules.withOwnRange(session.headers, "bytes=0-0"),
                        false
                    )
                    status = connection.responseCode
                    rangeProbe = true
                }
                if (status in 300..399) {
                    // A redirect with no Location, or one pointing somewhere this proxy refuses to
                    // follow. Handing the set a 302 with nothing to follow left it reading the
                    // redirect itself as the episode; the honest answer is that upstream failed.
                    runCatching { connection.errorStream?.close() }
                    runCatching { connection.disconnect() }
                    return plain(Response.Status.INTERNAL_ERROR, "upstream redirect")
                }
                if (status >= 400) {
                    runCatching { connection.errorStream?.close() }
                    runCatching { connection.disconnect() }
                    if (rangeProbe && session.method == Method.HEAD) {
                        // The source refused the one-byte probe as well. That says nothing about
                        // whether the file is playable, so the HEAD is answered without a length
                        // instead of telling the set the episode is unavailable.
                        val guessed = (if (target == DlnaProxy.rootTarget) {
                            DlnaProxyRules.typeMime(DlnaProxy.linkType)
                        } else null) ?: mimeOf(session.uri ?: target)
                        // No ranges behind a refusal: promising them is what made the set ask
                        // for one it could not get.
                        return NoLengthHeadResponse(Response.Status.OK, guessed, emptyMap())
                    }
                    if (status == 416) {
                        // The same answer the file path gives: the set asked past the end, and the
                        // total it needs to correct itself comes back with the refusal instead of a
                        // bare text body it cannot use.
                        val refused = newFixedLengthResponse(
                            Response.Status.RANGE_NOT_SATISFIABLE,
                            "text/plain",
                            ""
                        )
                        connection.getHeaderField("Content-Range")?.let {
                            refused.addHeader("Content-Range", it)
                        }
                        return refused
                    }
                    return plain(
                        Response.Status.lookup(status) ?: Response.Status.INTERNAL_ERROR,
                        "upstream $status"
                    )
                }
                // A source that sends application/octet-stream has told us nothing; passing that
                // on is exactly what the set refuses, and it is what direct file hosts and several
                // CDNs send.
                val contentType = usableType(connection.contentType)
                // The link's declared type describes the video itself, not its segments, keys or
                // subtitles: applied to every child it answered .ts segments and AES keys as
                // playlists.
                val isRoot = target == DlnaProxy.rootTarget
                // The declared type first for the root: a declared playlist whose source answers
                // text/plain was HEADed as text/plain while the GET answered m3u8, and a set that
                // probes with HEAD decided on that.
                val answerType = (if (isRoot) DlnaProxyRules.typeMime(DlnaProxy.linkType) else null)
                    ?: contentType
                    // The name the set asked for says what the thing is: a subtitle is named
                    // .srt and a segment .ts, and answering the first as video/mp4 is what made a
                    // subtitle unreadable.
                    ?: mimeOf(session.uri ?: target)
                // A DASH manifest is XML. It used to go through the HLS rewriter, whose else-branch
                // turns every line that is not a tag into a phone URL, so the manifest arrived as
                // nonsense under an m3u8 type and the cast died. Served as what it is instead: the
                // source's own bytes with its own type. The segment URLs inside it still point at
                // the source, so a set that needs our headers on every segment cannot play it -
                // that is the honest limit of a DASH cast through this proxy.
                val dash = DlnaProxyRules.isDash(
                    target,
                    contentType,
                    if (isRoot) DlnaProxy.linkType else null
                )
                // The declared type describes the top-level URL only: applied to a child it would
                // call every segment and key a playlist.
                val playlist = DlnaProxyRules.isPlaylist(
                    target,
                    contentType,
                    if (isRoot) DlnaProxy.linkType else null
                )
                // A playlist whose address does not say so and whose type the CDN reports as
                // text/plain - a tokenized master.m3u8 is the normal shape - was passed through
                // unrewritten and typed as an mp4, so every child it named pointed at the source
                // without the link's headers. The first bytes decide here too, with the same
                // detector the download path uses, and only for an answer that is text at all: a
                // real video never answers text/plain.
                var isDash = dash
                var isPlaylist = playlist
                var sniffedBody: java.io.BufferedInputStream? = null
                // The verdict this URL already has, from the DIDL's resolveSniff or an earlier
                // request: used here so a HEAD answers what the GET will answer.
                val known = if (!dash && !playlist) DlnaProxy.sniffKind(target) else null
                if (known != null) {
                    isDash = known == "mpd"
                    isPlaylist = known == "m3u8"
                }
                val ambiguous = !dash && !playlist && known == null &&
                        (contentType == null || contentType.startsWith("text/"))
                if (ambiguous && session.method == Method.HEAD) {
                    // A HEAD has no body to look at, and the probe used to answer text/plain for a
                    // link the GET served as a rewritten playlist. The bytes are read once, on
                    // their own connection, and every later answer about this URL uses them.
                    val kind = DlnaProxy.resolveSniff(target)
                    isDash = kind == "mpd"
                    isPlaylist = kind == "m3u8"
                }
                if (ambiguous && session.method == Method.GET) {
                    val buffered = java.io.BufferedInputStream(connection.inputStream)
                    val head = ByteArray(DlnaSniff.BYTES)
                    var read = 0
                    runCatching {
                        buffered.mark(DlnaSniff.BYTES)
                        read = buffered.read(head)
                        buffered.reset()
                    }
                    val kind = if (read > 0) DlnaSniff.extension(head.copyOf(read)) else null
                    isDash = kind == "mpd"
                    isPlaylist = kind == "m3u8"
                    // Kept, so a HEAD that comes after this GET answers the same thing.
                    DlnaProxy.rememberSniff(target, kind)
                    // The same stream carries on: the bytes that were read are pushed back, so the
                    // body below is the whole answer and not the rest of it.
                    sniffedBody = buffered
                }
                // Decided before the HEAD, and answered the same way by both: a set that probes with
                // HEAD was told text/plain - the CDN's type for an .m3u8 or an .mpd - and then
                // served a playlist, and one that trusts the probe refused the variant. The GET
                // below uses these same two decisions.
                val servedType = when {
                    isDash -> "application/dash+xml"
                    isPlaylist -> "application/vnd.apple.mpegurl"
                    else -> answerType
                }
                if (session.method == Method.HEAD && (isPlaylist || isDash)) {
                    // A rewritten playlist or manifest is not the source's body: every proxied line
                    // grows, so the source's Content-Length is a length the GET will not honour, and
                    // a set that reads exactly that many bytes truncates the playlist. No length,
                    // and no ranges: a playlist is served whole.
                    runCatching { connection.disconnect() }
                    return NoLengthHeadResponse(Response.Status.OK, servedType, emptyMap())
                }
                if (session.method == Method.HEAD) {
                    // Headers only. NanoHTTPD writes the body of a fixed-length response, so a
                    // renderer probing with HEAD was handed the whole episode, held the single slot
                    // for its duration, and the real GET then waited and got 503 busy.
                    // The probe's answer is one byte long and carries the whole size in its
                    // Content-Range; announcing Content-Length 1 beside "bytes 0-0/N" is two
                    // answers for one file, and a set that trusts the length reads a one-byte
                    // episode.
                    val declared = status
                    var probed = rangeProbe
                    var headLength = lengthOf(connection)
                    if (headLength <= 0 && !probed) {
                        // A source that states no size leaves the set guessing, and the answer
                        // used to be 0 - an empty episode. One byte of the file is asked for
                        // instead, because its Content-Range carries the total.
                        runCatching { connection.errorStream?.close() }
                        runCatching { connection.disconnect() }
                        connection = open(
                            target,
                            DlnaProxyRules.withOwnRange(session.headers, "bytes=0-0"),
                            false
                        )
                        status = connection.responseCode
                        probed = true
                        headLength = lengthOf(connection)
                    }
                    if (status >= 400) {
                        runCatching { connection.errorStream?.close() }
                        runCatching { connection.disconnect() }
                        // The length probe was refused. That says nothing about whether the file
                        // plays - the earlier probe path answers the same refusal with an honest
                        // no-length 200 - so this one does too, instead of telling the set the
                        // episode failed when the GET would have played it.
                        return NoLengthHeadResponse(Response.Status.OK, servedType, emptyMap())
                    }
                    // A probe answered with 206 is still an answer about the whole file.
                    val (statusCode, lengthForHead) =
                        DlnaProxyRules.headStatusAndLength(declared, headLength)
                    headLength = lengthForHead ?: headLength
                    val headStatus = Response.Status.lookup(statusCode) ?: Response.Status.OK
                    val head = if (headLength >= 0) {
                        // An empty body with the real length: NanoHTTPD takes a String only for a
                        // body of exactly that length, so a stream is what says "headers only".
                        newFixedLengthResponse(
                            headStatus,
                            servedType,
                            java.io.ByteArrayInputStream(ByteArray(0)),
                            headLength
                        )
                    } else {
                        // Nothing said how long it is. NanoHTTPD writes a Content-Length for every
                        // answer, so this one writes its own headers and leaves the length out.
                        NoLengthHeadResponse(headStatus, servedType)
                    }
                    head.addHeader("Accept-Ranges", "bytes")
                    // No Content-Range on a HEAD: a HEAD describes the whole file, and a
                    // Content-Range beside a 200 told the set the answer was one range of it.
                    runCatching { connection.disconnect() }
                    return head
                }
                if (isDash) {
                    val manifest = readPlaylist(sniffedBody ?: connection.inputStream) ?: return plain(
                        Response.Status.INTERNAL_ERROR,
                        "upstream read failed"
                    )
                    // Always 200: a manifest is served whole, and a 206 with no Content-Range
                    // left the set expecting a range it was never given.
                    return newFixedLengthResponse(
                        Response.Status.OK,
                        "application/dash+xml",
                        manifest
                    )
                }
                if (isPlaylist) {
                    // NanoHTTPD has no 502 constant; a playlist we could not read is reported as
                    // the upstream failure it is.
                    val body = readPlaylist(sniffedBody ?: connection.inputStream) ?: return plain(
                        Response.Status.INTERNAL_ERROR,
                        "upstream read failed"
                    )
                    // The response may have been redirected: a token'd CDN master.m3u8 is the
                    // normal shape, and resolving its relative lines against the address that was
                    // asked for sent every segment and key to the wrong host.
                    val playlistBase = runCatching { connection.url.toString() }
                        .getOrDefault(target)
                    val rewritten = rewritePlaylist(body, playlistBase)
                    // Always 200, for the same reason: the playlist is rewritten whole, so a 206
                    // would promise a range this answer does not describe.
                    return newFixedLengthResponse(
                        Response.Status.OK,
                        "application/vnd.apple.mpegurl",
                        rewritten
                    )
                }

                val length = connection.contentLengthLong
                val lease = SlotLease(oneAtATime)
                // The stream the sniff already read from when it read one: the bytes it pushed
                // back are the start of this body.
                val body = lease.wrap(
                    leveled(
                        sniffedBody ?: BufferedInputStream(connection.inputStream),
                        answerType,
                        target,
                    )
                )
                val response = lease.response(
                    Response.Status.lookup(status) ?: Response.Status.OK,
                    answerType,
                    body,
                    length
                )
                // Handed off only now: set before the response existed, a throw while it was
                // built left the one slot unreleased.
                handedOff = true
                if (length < 0) {
                    // Nothing said how long the file is, and NanoHTTPD writes -1 as a
                    // Content-Length, which a set reads as a broken file. Chunked says "unknown"
                    // without stating a number that is not true.
                    response.setChunkedTransfer(true)
                }
                response.addHeader("Accept-Ranges", "bytes")
                connection.getHeaderField("Content-Range")?.let {
                    response.addHeader("Content-Range", it)
                }
                return response
            } catch (t: Throwable) {
                logError(t)
                return plain(Response.Status.INTERNAL_ERROR, "proxy failed")
            } finally {
                // A streamed body keeps the slot until the response is written and closed.
                if (!handedOff) oneAtATime.release()
            }
        }

        private fun open(
            target: String,
            incoming: Map<String, String>,
            headOnly: Boolean = false
        ): HttpURLConnection {
            val connection = URL(target).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            // A probe is answered from the headers; there is no reason to pull the body for it.
            if (headOnly) runCatching { connection.requestMethod = "HEAD" }
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            DlnaProxy.headers.forEach { (key, value) ->
                if (key.isNotBlank()) runCatching { connection.setRequestProperty(key, value) }
            }
            if (DlnaProxy.headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                connection.setRequestProperty("User-Agent", DEFAULT_UA)
            }
            // The probe passes "Range" while a renderer's own header arrives as "range", and the
            // lookup used to be exact: the probe never sent its Range, so every probe was a full
            // GET of the whole episode, holding the one slot for its duration.
            DlnaProxyRules.header(incoming, "range")?.let {
                runCatching { connection.setRequestProperty("Range", it) }
            }
            return connection
        }

        /** Whether the URL and the content type say playlist; the declared type is added in serve. */
        private fun isPlaylist(target: String, contentType: String?): Boolean =
            DlnaProxyRules.isPlaylist(target, contentType, null)

        /**
         * The whole body, read from the stream the caller hands in.
         *
         * Not from the connection: the sniff reads the first bytes through a BufferedInputStream
         * and resets it, and the reset only rewinds the buffer - the connection's own stream has
         * already advanced. Reading the connection here returned an empty body for every sniffed
         * playlist, which is a cast that goes black right after the master.
         */
        private fun readPlaylist(input: java.io.InputStream): String? = runCatching {
            val out = ByteArrayOutputStream()
            input.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    if (out.size() + read > MAX_PLAYLIST_BYTES) {
                        // Half a manifest served as a 200 is a manifest whose last children are
                        // missing or cut in half. Refusing is the honest answer.
                        return@runCatching null
                    }
                    out.write(buffer, 0, read)
                }
            }
            out.toString("UTF-8")
        }.onFailure { logError(it) }.getOrNull()

        /** Every URI in the playlist goes back through this server, so headers apply to all of it. */
        private fun rewritePlaylist(body: String, base: String): String {
            val out = StringBuilder(body.length + 256)
            body.lineSequence().forEach { line ->
                val trimmed = line.trim()
                when {
                    trimmed.isEmpty() -> out.append(line).append('\n')
                    trimmed.startsWith("#") -> out.append(rewriteTag(line, base)).append('\n')
                    else -> out.append(proxied(trimmed, base)).append('\n')
                }
            }
            return out.toString()
        }

        private val uriAttribute = Regex("URI=\"([^\"]+)\"")

        private fun rewriteTag(line: String, base: String): String {
            if (!line.contains("URI=\"")) return line
            return uriAttribute.replace(line) { match ->
                "URI=\"" + proxied(match.groupValues[1], base) + "\""
            }
        }

        private fun proxied(reference: String, base: String): String {
            val absolute = DlnaProxyRules.resolve(base, reference)
            return DlnaProxy.localUrl(absolute) ?: absolute
        }

        /**
         * One request's hold on the single-request slot, given back exactly once.
         *
         * It is given back from two places on purpose. The body gives it back at its end, on a read
         * failure or when it is closed, so the next request does not wait for a stream that is
         * already finished. And the response gives it back when NanoHTTPD has finished writing it,
         * because that is the only thing that runs when a renderer hangs up in the middle of a
         * body: NanoHTTPD 2.3.1 closes a response's data stream only after a successful write, so a
         * slot released from the stream alone was never released at all after a seek, a stop or a
         * dropped connection, and everything after it waited thirty seconds and got 503.
         */
        /** The size a source states, from the header it states it in. */
        private fun lengthOf(connection: HttpURLConnection): Long =
            DlnaProxyRules.totalFromContentRange(connection.getHeaderField("Content-Range"))
                ?: connection.contentLengthLong

        /**
         * A HEAD answer that states no length.
         *
         * NanoHTTPD writes a Content-Length for every answer it sends, so a source that never said
         * how long the file is went out as -1 on a GET and 0 on a HEAD, and a set that trusts
         * either reads an empty episode. A HEAD is allowed to say nothing about the length, so
         * this answer writes its own headers.
         */
        private class NoLengthHeadResponse(
            private val answerStatus: NanoHTTPD.Response.IStatus,
            private val answerType: String?,
            /**
             * Only the headers that are true for this answer. Accept-Ranges is stated when the
             * thing behind it can honour a range; a download the provider cannot even stat cannot.
             */
            private val answerHeaders: Map<String, String> = mapOf("Accept-Ranges" to "bytes"),
        ) : NanoHTTPD.Response(
            answerStatus,
            answerType,
            java.io.ByteArrayInputStream(ByteArray(0)),
            -1
        ) {
            override fun send(outputStream: java.io.OutputStream) {
                val text = DlnaProxyRules.headWithoutLength(
                    answerStatus.description,
                    answerType,
                    answerHeaders
                )
                runCatching {
                    outputStream.write(text.toByteArray())
                    outputStream.flush()
                }
            }
        }

        private class SlotLease(private val lock: Semaphore) {
            private val released = AtomicBoolean(false)

            fun giveBack() {
                if (released.compareAndSet(false, true)) lock.release()
            }

            /** The body, giving the slot back at its end, on failure, or when it is closed. */
            fun wrap(input: InputStream): InputStream = object : FilterInputStream(input) {
                override fun read(): Int {
                    val byte = try {
                        super.read()
                    } catch (t: Throwable) {
                        giveBack()
                        throw t
                    }
                    if (byte < 0) giveBack()
                    return byte
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = try {
                        super.read(buffer, offset, length)
                    } catch (t: Throwable) {
                        giveBack()
                        throw t
                    }
                    if (count < 0) giveBack()
                    return count
                }

                override fun close() {
                    runCatching { super.close() }
                    giveBack()
                }
            }

            /**
             * The response carrying the body. A negative length is the chunked case, which is the
             * only thing NanoHTTPD's own fixed/chunked helpers decide for us.
             */
            fun response(
                status: Response.IStatus,
                mimeType: String?,
                body: InputStream,
                totalBytes: Long,
            ): Response = SlotResponse(status, mimeType, body, totalBytes, this)
        }

        /** Gives the slot back when NanoHTTPD is done with the response, however that ended. */
        private class SlotResponse(
            status: Response.IStatus,
            mimeType: String?,
            data: InputStream,
            totalBytes: Long,
            private val lease: SlotLease,
        ) : NanoHTTPD.Response(status, mimeType, data, totalBytes) {
            override fun send(outputStream: java.io.OutputStream) {
                try {
                    super.send(outputStream)
                } finally {
                    lease.giveBack()
                }
            }
        }

        /**
         * A finished download, byte for byte, with the ranges a television seeks with. Read
         * through the content resolver so a file on a card the app only reaches by URI works too.
         */
        private fun serveFile(session: IHTTPSession): Response {
            // Read once: the file and its segment have to belong to the same moment.
            val snapshot = DlnaProxy.served
            val target = snapshot.fileUri ?: return plain(Response.Status.NOT_FOUND, "no file")
            // The name in the path is the file. On a next/previous switch the current file is
            // replaced before the new cast is sent, so a request still in flight for the old
            // episode would otherwise be answered with the new file's bytes.
            // NanoHTTPD has already percent-decoded the path, so it is used exactly as it comes.
            // Decoding it a second time turned a '+' in a name into a space, so the name never
            // matched and every request for that file got 404, and a '%' made the decoder throw,
            // which left the name null and skipped the guard entirely: the request was then
            // answered with whatever file happened to be current.
            val requested = session.uri
                ?.removePrefix(FILE_PREFIX)
                ?.removePrefix(DlnaProxy.token)
                ?.trimStart('/')
            // What was handed out, not a fresh resolver query: a transient failure there changed
            // the name and 404'd a file that was playing.
            val currentName = snapshot.segment ?: runCatching { fileSegment(target) }.getOrNull()
            if (requested.isNullOrBlank() || currentName == null || requested != currentName) {
                return plain(Response.Status.NOT_FOUND, "not this file")
            }
            if (!oneAtATime.tryAcquire(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                return plain(Response.Status.SERVICE_UNAVAILABLE, "busy")
            }
            var handedOff = false
            try {
            val app = com.lagradost.cloudstream3.CloudStreamApp.context
                ?: return plain(Response.Status.INTERNAL_ERROR, "no context")
            val resolver = app.contentResolver
            val uri = android.net.Uri.parse(target)
            val total = runCatching {
                resolver.openFileDescriptor(uri, "r")?.use { it.statSize }?.takeIf { it > 0 }
            }.getOrNull()
            // The pair resolved when this file was started, so the DIDL the set was handed and
            // the answers it gets here are the same name and the same type.
            // From the same snapshot: a name from one file and a type from the next would be
            // the split this pair exists to stop.
            val mime = snapshot.mime ?: runCatching {
                DlnaProxyRules.mimeForPath(fileNameOf(target))
            }.getOrDefault(mimeOf(target))

            var start = 0L
            var end = (total ?: 0L) - 1
            var partial = false
            val rangeHeader = session.headers["range"]
            if (rangeHeader != null && total != null) {
                val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val fromText = spec.substringBefore('-').trim()
                val toText = spec.substringAfter('-', "").trim()
                val from = fromText.toLongOrNull()
                val to = toText.toLongOrNull()
                when {
                    // bytes=-N is how a player reads an MP4's moov atom from the end.
                    from == null && to != null && to > 0 -> {
                        start = (total - to).coerceAtLeast(0)
                        end = total - 1
                        partial = true
                    }
                    from != null && from in 0 until total -> {
                        start = from
                        end = (to ?: (total - 1)).coerceAtMost(total - 1)
                        if (end < start) end = total - 1
                        partial = true
                    }
                    from != null && from >= total -> {
                        // Past the end is 416, not a whole file pretending to be a range.
                        val refused = newFixedLengthResponse(
                            Response.Status.RANGE_NOT_SATISFIABLE,
                            mime,
                            ""
                        )
                        refused.addHeader("Content-Range", "bytes */$total")
                        return refused
                    }
                }
            }

            if (session.method == Method.HEAD) {
                // Nothing is opened and nothing is pushed: a set that probes a download must not
                // be sent the whole file.
                val headLength = if (total != null) end - start + 1 else -1L
                val head: Response = if (headLength > 0) {
                    newFixedLengthResponse(
                        if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK,
                        mime,
                        java.io.ByteArrayInputStream(ByteArray(0)),
                        headLength
                    )
                } else {
                    // A provider that cannot stat its file leaves the size unknown, and 0 said the
                    // episode was empty. The answer states no length instead, and promises no
                    // ranges: nothing here can honour one without a size.
                    NoLengthHeadResponse(Response.Status.OK, mime, emptyMap())
                }
                if (partial && total != null) {
                    head.addHeader("Content-Range", "bytes $start-$end/$total")
                }
                // Only promised when the size is known, exactly as the GET below does.
                if (total != null) head.addHeader("Accept-Ranges", "bytes")
                return head
            }

            // A seek is a seek: opening at 0 and skipping read half a gigabyte through the
            // resolver for a seek into the middle of a big episode, holding the one slot while it
            // did. The descriptor is positioned instead, and the stream is taken from it.
            val input = runCatching {
                val pfd = resolver.openFileDescriptor(uri, "r") ?: return@runCatching null
                try {
                    val stream = java.io.FileInputStream(pfd.fileDescriptor)
                    // Positioned, not read and discarded. The descriptor is kept beside the stream
                    // and closed with it: the old code dropped the ParcelFileDescriptor and built
                    // the stream from its raw fd, so closing the response closed one of the two and
                    // every seek leaked the other.
                    if (start > 0) stream.channel.position(start)
                    DescriptorStream(stream, pfd)
                } catch (t: Throwable) {
                    runCatching { pfd.close() }
                    throw t
                }
            }.getOrNull()
                ?: runCatching { resolver.openInputStream(uri) }.getOrNull()?.let { stream ->
                    // No descriptor available: the old skip is the only way left.
                    if (start > 0 && !skipFully(stream, start)) {
                        runCatching { stream.close() }
                        null
                    } else stream
                }
                ?: return plain(Response.Status.INTERNAL_ERROR, "no stream")
            val length = if (total != null) end - start + 1 else -1L
            val lease = SlotLease(oneAtATime)
            // The wrapper is what the response is given. Handing the raw stream over instead left
            // the slot held for the life of the process: the first successful GET of a download
            // took the only permit and every later request, a seek's next Range and the next
            // episode alike, waited thirty seconds and got 503 busy.
            val body = lease.wrap(input)
            val response = lease.response(
                if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK,
                mime,
                body,
                if (length > 0) length else -1L
            )
            if (partial && total != null) {
                response.addHeader("Content-Range", "bytes $start-$end/$total")
            }
            // Only promised when the size is known: an unknown size means a range was ignored.
            if (total != null) response.addHeader("Accept-Ranges", "bytes")
            // Handed off only now: set before the response existed, a throw in lease.response or
            // in the header calls above left the one slot unreleased.
            handedOff = true
            return response
            } finally {
                if (!handedOff) oneAtATime.release()
            }
        }

        /** A stream over a descriptor, closing both when the response closes it. */
        private class DescriptorStream(
            private val stream: java.io.FileInputStream,
            private val descriptor: android.os.ParcelFileDescriptor,
        ) : java.io.InputStream() {
            override fun read(): Int = stream.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = stream.read(b, off, len)
            override fun skip(n: Long): Long = stream.skip(n)
            override fun available(): Int = stream.available()
            override fun close() {
                runCatching { stream.close() }
                runCatching { descriptor.close() }
            }
        }

        /**
         * Content streams are allowed to skip fewer bytes than asked, so this asks until it is
         * there. A byte at a time made a 300MB seek three hundred million single-byte reads.
         */
        private fun skipFully(input: InputStream, count: Long): Boolean {
            var remaining = count
            val scratch = ByteArray(64 * 1024)
            while (remaining > 0) {
                val skipped = runCatching { input.skip(remaining) }.getOrDefault(0L)
                if (skipped > 0) {
                    remaining -= skipped
                    continue
                }
                val want = minOf(remaining, scratch.size.toLong()).toInt()
                val read = runCatching { input.read(scratch, 0, want) }.getOrDefault(-1)
                if (read <= 0) return false
                remaining -= read
            }
            return true
        }

        /**
         * The type to answer with when the source did not give one. A renderer refuses
         * application/octet-stream on a link it was asked to play, so a link with no extension is
         * answered as mp4 rather than as an unknown file.
         */
        /** The source's own type, unless it is the generic one no renderer accepts. */
        private fun usableType(contentType: String?): String? =
            contentType?.trim()?.takeIf {
                it.isNotEmpty() && !it.contains("octet-stream", ignoreCase = true)
            }

        private fun mimeOf(path: String): String = DlnaProxyRules.mimeForPath(path)

        private fun plain(status: Response.Status, text: String): Response =
            newFixedLengthResponse(status, "text/plain", text)
    }
}
