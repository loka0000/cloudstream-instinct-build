package com.lagradost.cloudstream3.utils.social

import android.content.Context
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Item 19: downloading a video from YouTube, TikTok or Instagram.
 *
 * The extractor is yt-dlp, wrapped by youtubedl-android (io.github.junkfood02.youtubedl-android).
 * It is the maintained wrapper that covers all three sites he named; NewPipe's extractor is smaller
 * and pure Java but knows YouTube only. yt-dlp is updated from inside the app because YouTube
 * breaks its own URLs regularly.
 */
object SocialDownloader {
    private const val FOLDER = "social"

    /** The name a copy carries until it is whole. */
    private const val PART_SUFFIX = ".part"

    /** What the downloads page shows as the source of these entries. */
    private const val SOCIAL_API = "social"

    /** One choice in the quality list: the yt-dlp format id and what to show next to it. */
    data class Quality(
        val formatId: String,
        val label: String,
        val bytes: Long?,
        /** True when the size came from filesize_approx, so the label says so. */
        val approximate: Boolean = false,
        /**
         * True when this format already carries an audio track of its own, so asking for it alone
         * is the whole file. Requesting it with "+ba" on top fetched the best audio-only track as
         * well and merged it over the audio it already had: a file larger than the size beside the
         * row, carrying a second audio track.
         */
        val hasOwnAudio: Boolean = false,
    )

    data class Video(
        val url: String,
        val title: String,
        val thumbnail: String?,
        val description: String?,
        val qualities: List<Quality>,
    )

    /**
     * A merged file first, a single file only when there is nothing to merge.
     *
     * The old order asked for mp4 video plus m4a audio and fell back to a single mp4, so a site
     * whose audio is not m4a produced one silent file and a successful exit.
     */
    private const val DEFAULT_FORMAT = "bv*+ba/b"

    @Volatile
    private var ready = false

    /**
     * D2: work folders a download in this process owns right now. The sweep cannot tell a slow
     * download from a dead one by the clock alone, so it is told which ones are in use.
     */
    /** D3: one download at a time may choose a name and put its file in place. */
    private val saveLock = Any()

    private val liveWork: MutableSet<String> =
        java.util.Collections.newSetFromMap(
            java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        )


    /** FFmpeg is a separate native module and its init can fail; it is retried, not latched. */
    @Volatile
    private var ffmpegReady = false

    /**
     * Any link goes to the extractor, not just the three sites first named: yt-dlp supports well
     * over a thousand sites, Facebook and X among them. When it cannot handle one it says so, and
     * that message is what he sees.
     */
    /** Whether a downloads-page entry came from here, so the page does not treat it as a site. */
    fun isSocial(apiName: String?): Boolean = apiName == SOCIAL_API

    /**
     * The first link in a shared text, or null when there is none.
     *
     * A share from TikTok or Instagram is a sentence with the link inside it, Facebook adds what he
     * typed, and a leading space is enough to fail a startsWith test. All of those used to fall
     * through to the player with the whole sentence as the link.
     */
    fun firstUrl(text: String?): String? {
        val raw = text?.trim() ?: return null
        val match = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(raw) ?: return null
        // The full set, Arabic and Latin: a YouTube link followed by an Arabic question mark kept
        // the ؟ inside the URL and the extractor failed on it instead of downloading the video.
        return match.value.trimEnd(
            '.', ',', ')', ']', '}', '"', '\'', '?', '!', ';', ':', '»', '«', '…',
            '،', '؛', '؟', '۔'
        )
    }

    fun isSupported(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    /** The folder the videos land in, under the app's own storage. */
    fun folder(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, FOLDER)
    }

    private fun basePath(context: Context): String =
        (context.getExternalFilesDir(null) ?: context.filesDir).absolutePath

    fun downloaded(context: Context): List<File> {
        return folder(context).listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            // D4: a ".part" is a copy that never landed. Listing it made it a row that played
            // nothing, had no record and could not be deleted from anywhere.
            ?.filter { !it.name.endsWith(PART_SUFFIX) && !it.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    /**
     * Deletes work folders left behind by a download that died with the process. Nothing else can
     * reach them: they are folders, so the folder listing never shows them.
     */
    private fun sweepLeftovers(context: Context) {
        val folder = folder(context)
        val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L
        folder.listFiles()?.forEach { file ->
            if (file.isDirectory && file.name.startsWith(".work-") && file.lastModified() < cutoff &&
                file.absolutePath !in liveWork
            ) {
                runCatching { file.deleteRecursively() }
            }
            // A copy that died mid-way leaves a part file; it is never a finished download.
            if (file.isFile && file.name.endsWith(PART_SUFFIX) && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    suspend fun ensureReady(context: Context) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        runCatching { sweepLeftovers(context) }
        if (!ready) {
            YoutubeDL.getInstance().init(appContext)
            ready = true
        }
        // FFmpeg is what lets yt-dlp put a video stream and an audio stream into one file. It is a
        // separate native module with its own init, and without it a site that serves the two
        // streams apart, like Facebook, is saved as two files: one with picture and no sound, one
        // with sound and no picture. Its init is idempotent, so a failure is retried next time
        // rather than disabling merging for the rest of the process.
        if (!ffmpegReady) {
            FFmpeg.getInstance().init(appContext)
            ffmpegReady = true
        }
    }

    /** A browser's own user agent: the share page answers a crawler with a login wall. */
    private const val SHARE_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Hosts whose shared links carry no video id of their own. */
    private fun isShareLink(host: String): Boolean = listOf(
        "facebook.com", "fb.watch", "fb.com", "fb.me", "instagram.com", "instagr.am", "tiktok.com"
    ).any { host == it || host.endsWith(".$it") }

    /**
     * Where a share link lands, and the page it lands on, or null when it could not be reached.
     *
     * Facebook's share/v/<token> form is a redirect to the real video and nothing else: the token
     * is not a video id, so the extractor rejects the link as unsupported and the post comes back
     * with a thumbnail and no qualities. Following the redirect is the only way to the video.
     */
    private fun fetchSharePage(url: String): Pair<String, String>? {
        var connection: java.net.HttpURLConnection? = null
        return try {
            val opened = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            connection = opened
            opened.instanceFollowRedirects = true
            opened.connectTimeout = 15000
            opened.readTimeout = 15000
            opened.setRequestProperty("User-Agent", SHARE_UA)
            opened.setRequestProperty("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
            opened.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            val code = opened.responseCode
            if (code < 200 || code >= 400) return null
            // The page is a few hundred KB of script and the id is near the top of it: reading the
            // whole thing over his data to fill one sheet is not worth it.
            val text = opened.inputStream.bufferedReader().use { reader ->
                val buffer = CharArray(64 * 1024)
                val out = StringBuilder()
                while (out.length < 512 * 1024) {
                    val read = reader.read(buffer)
                    if (read <= 0) break
                    out.append(buffer, 0, read)
                }
                out.toString()
            }
            (opened.url?.toString() ?: url) to text
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    /** The video id in a URL or in the page's own data, or null when neither names one. */
    private fun videoIdIn(text: String): String? {
        val patterns = listOf(
            """facebook\.com/(?:reel|videos?)/(?:[^"'/?#]+/)?(\d{6,})""",
            """[?&](?:v|video_id)=(\d{6,})""",
            """"video_id"\s*:\s*"(\d{6,})"""",
            """"videoId"\s*:\s*"(\d{6,})"""",
            """"video_owner_id"\s*:\s*"(\d{6,})""""
        )
        for (pattern in patterns) {
            val found = Regex(pattern).find(text)?.groupValues?.getOrNull(1)
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    /**
     * The URLs worth asking the extractor about for a shared link, best first.
     *
     * Empty for an ordinary video URL: those are read as they are. For a share link this is the
     * page the redirect landed on plus the canonical forms of the video it names, because the
     * extractor reads a video page and not a share token.
     */
    private fun shareCandidates(url: String): List<String> {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()
            ?: return emptyList()
        if (!isShareLink(host)) return emptyList()
        // A link that already names its video is read as it is; the fetch is only for the forms
        // that carry a token instead of an id.
        if (videoIdIn(url) != null) return emptyList()
        val page = fetchSharePage(url) ?: return emptyList()
        val (finalUrl, body) = page
        val id = videoIdIn(finalUrl) ?: videoIdIn(body)
        val out = LinkedHashSet<String>()
        // The URL the redirect landed on: for a short form that is the whole answer, and it costs
        // one attempt to find out.
        if (finalUrl != url && finalUrl.startsWith("http")) out.add(finalUrl)
        if (id != null) {
            if (host.contains("facebook") || host.contains("fb.")) {
                out.add("https://www.facebook.com/reel/$id")
                out.add("https://www.facebook.com/watch/?v=$id")
                out.add("https://m.facebook.com/videos/$id")
            }
        }
        return out.filter { it != url }
    }

    /**
     * The video's real name, its own thumbnail and the qualities it offers, with their sizes.
     *
     * A share link is tried as it is first, and then as the video it points at. A post that
     * resolves with no stream is kept, but only as the last answer: it means the extractor read
     * the page and found nothing to download, which is exactly what a share token looks like.
     */
    suspend fun info(context: Context, url: String): Video = withContext(Dispatchers.IO) {
        ensureReady(context)
        val candidates = runCatching { shareCandidates(url) }.getOrDefault(emptyList())
        var failure: Throwable? = null
        var resolved: Video? = null
        for (candidate in listOf(url) + candidates) {
            val video = try {
                read(context, candidate)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                if (failure == null) failure = t
                continue
            }
            if (video.qualities.isNotEmpty()) return@withContext video
            if (resolved == null) resolved = video
        }
        resolved ?: throw (failure ?: IllegalStateException("no info"))
    }

    /**
     * One format as the extractor described it, in the few fields the quality list needs.
     *
     * A plain data class rather than the wrapper's own type so the choice of formats can be tested
     * without a running extractor: Facebook's answer is what the test feeds it.
     */
    internal data class RawFormat(
        val formatId: String?,
        val ext: String?,
        val vcodec: String?,
        val acodec: String?,
        val fileSize: Long?,
        val fileSizeApproximate: Long?,
        val formatNote: String?,
    )

    /**
     * The qualities to offer for one extractor answer, best first.
     *
     * The strict pass asks the extractor to say the stream is video. The loose pass, which runs
     * only when the strict one found nothing, accepts a format that says nothing about its codecs
     * at all - and that is Facebook: its extractor reports sd and hd with no vcodec and no acodec,
     * so the strict test dropped both and the sheet said there was nothing to download while the
     * title and the thumbnail came through fine.
     */
    internal fun pickQualities(formats: List<RawFormat>, audioBytes: Long?): List<Quality> {
        fun candidates(strict: Boolean) = formats
            .filter { !it.formatId.isNullOrBlank() }
            // Every video format, not only mp4 and m4a: a webm-only link reported nothing
            // downloadable while the downloader would have fetched it happily.
            .filter { if (strict) it.vcodec != null && it.vcodec != "none" else it.vcodec != "none" }
            // Everything is merged into an mp4 below, and a vp9 or av01 video track inside an mp4
            // may not decode on his phone. A webm-only format is left out of the list rather than
            // offered as something that might not play.
            .filter { format ->
                val ext = format.ext?.lowercase()
                val codec = format.vcodec?.lowercase()
                ext != "webm" && codec?.startsWith("vp9") != true &&
                    codec?.startsWith("vp09") != true && codec?.startsWith("av01") != true
            }
            // With no codec to read, the container is the only thing left to go on: a file in an
            // audio container is an audio track, not a quality.
            .filter { format ->
                strict || format.ext?.lowercase() !in setOf("m4a", "mp3", "aac", "ogg", "opus", "weba")
            }
            .distinctBy { it.formatId }

        return candidates(true).ifEmpty { candidates(false) }
            .map { format ->
                val own = format.fileSize ?: format.fileSizeApproximate
                // A format that already carries its own audio - YouTube's 360p mp4, Facebook's sd
                // and hd - is the whole file: adding the best audio-only track on top counted the
                // same audio twice and overstated the row by a few MB.
                // A format whose codecs are all unknown, in a video container, is a progressive
                // file with sound: Facebook's sd and hd are exactly that, and asking for "sd+ba"
                // on top of one merged a second audio track into a file that already had one.
                val unknownButWhole = format.acodec == null && format.vcodec == null &&
                    format.ext?.lowercase() !in setOf("m4a", "mp3", "aac", "ogg", "opus", "weba")
                val hasOwnAudio = (format.acodec != null && format.acodec != "none") || unknownButWhole
                val total = own?.let { it + if (hasOwnAudio) 0L else (audioBytes ?: 0L) }
                // A total that had to have audio added is an estimate: yt-dlp merges with its own
                // best-audio pick, which is not always the largest audio-only format added here, so
                // the file can come out a few MB off. A format that carries its own audio is as
                // exact as the number the source gave.
                val approximate = if (hasOwnAudio) format.fileSize == null else true
                Quality(
                    formatId = format.formatId ?: "",
                    label = format.formatNote ?: (format.formatId ?: ""),
                    bytes = total,
                    approximate = approximate,
                    hasOwnAudio = hasOwnAudio
                )
            }
            .sortedByDescending { it.bytes ?: 0L }
    }

    /** One URL, read by the extractor, with no share-link handling on top of it. */
    private suspend fun read(context: Context, url: String): Video = withContext(Dispatchers.IO) {
        ensureReady(context)
        val info = YoutubeDL.getInstance().getInfo(url)
            ?: throw IllegalStateException("no info")
        val formats = (info.formats ?: emptyList()).map {
            RawFormat(
                formatId = it.formatId,
                ext = it.ext,
                vcodec = it.vcodec,
                acodec = it.acodec,
                fileSize = it.fileSize,
                fileSizeApproximate = it.fileSizeApproximate,
                formatNote = it.formatNote,
            )
        }
        // The saved file is the video plus the best audio merged, so the size beside a quality is
        // that total, not the video stream's own: it used to promise the smaller number and then
        // write a larger file.
        val bestAudio = formats
            .filter { it.vcodec == null || it.vcodec == "none" }
            .filter { it.acodec != null && it.acodec != "none" }
            .maxByOrNull { it.fileSize ?: it.fileSizeApproximate ?: 0L }
        val audioBytes = bestAudio?.fileSize ?: bestAudio?.fileSizeApproximate
        Video(
            url = url,
            title = info.title ?: "video",
            thumbnail = info.thumbnail,
            description = info.description,
            qualities = pickQualities(formats, audioBytes)
        )
    }

    /**
     * Downloads one quality and returns the finished file.
     *
     * The work happens in a folder of its own, named after this download, so the parts yt-dlp
     * leaves behind are the only files that can be cleaned up and a second download in the same
     * place is never touched. The file yt-dlp says it merged is the answer; a file with no audio
     * track is not, because that is the bug he reported. A failure is thrown with the extractor's
     * own reason, so the screen can show it instead of a blank "failed".
     */
    suspend fun download(
        context: Context,
        video: Video,
        formatId: String?,
        /**
         * Whether the best audio-only track has to be merged in. False for a format that already
         * carries its own audio: asking for that format alone is the whole file.
         */
        mergeAudio: Boolean = true,
        onProgress: (Float) -> Unit,
        /**
         * Called once the file is in his folder and registered.
         *
         * The result of this function cannot be relied on for that: it runs inside a withContext,
         * and a cancelled job discards a withContext's value, so a cancel that landed after the
         * move made the caller report cancelled over a file that was already saved. This is the
         * channel that survives it.
         */
        onSaved: (File) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        ensureReady(context)
        val target = folder(context)
        target.mkdirs()
        val work = File(target, ".work-${java.util.UUID.randomUUID()}")
        work.mkdirs()
        liveWork.add(work.absolutePath)
        // Named here rather than inside execute, because killing it needs the id: yt-dlp blocks in
        // its own process, so a cancelled coroutine is only noticed when the call returns - by then
        // the transfer has run to completion and spent his data.
        val processId = java.util.UUID.randomUUID().toString()
        val processDone = java.util.concurrent.atomic.AtomicBoolean(false)
        // True once the file has been handed to the save step: from there the work folder may hold
        // the only copy, so it is never deleted by the cleanup below.
        var reachedSave = false
        // Cancelled with the caller, so closing the popup kills the process from here instead of
        // waiting for the transfer to finish and then discovering the job is gone.
        val killer = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                if (!processDone.get()) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                }
            }
        }
        try {
            val request = YoutubeDLRequest(video.url)
            // A site that only plays for someone signed in answers yt-dlp with a sign-in page.
            // The session he already has in the app's own web view is the same one, so its cookies
            // are handed over as they are; a site he never signed in to gives no cookie.
            cookiesFile(context, video.url)?.let { request.addOption("--cookies", it.absolutePath) }
            request.addOption("-o", File(work, "%(title).120B.%(ext)s").absolutePath)
            request.addOption(
                "-f",
                when {
                    formatId.isNullOrBlank() -> DEFAULT_FORMAT
                    // A format with its own audio is fetched alone: merging the best audio-only
                    // track on top of it wrote a second audio track into the file.
                    mergeAudio -> "$formatId+ba/$DEFAULT_FORMAT"
                    else -> formatId
                }
            )
            request.addOption("--merge-output-format", "mp4")
            // A link that carries a list must not write a dozen files into his folder.
            request.addOption("--no-playlist")

            var mergedPath: String? = null
            var lastLine = ""
            val failure = runCatching {
                YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                    if (line.contains("Merging formats into")) mergedPath = quotedPath(line)
                    if (line.isNotBlank()) lastLine = line
                    // Appending to a file does not change its folder's time, so a long download
                    // looked abandoned to the sweep and could be deleted under itself. Touch it.
                    runCatching { work.setLastModified(System.currentTimeMillis()) }
                    // The wrapper starts at -1f; a bar cannot show -1%.
                    onProgress(progress.coerceAtLeast(0f))
                }
            }.exceptionOrNull()

            val produced = work.listFiles()?.filter { it.isFile && it.length() > 0 }.orEmpty()
            // Not a val: a silent file from a wrong own-audio guess is replaced by a merged retry.
            var chosen = mergedPath?.let { File(it) }?.takeIf { it.isFile }
                ?: produced.maxByOrNull { it.length() }
            // The extractor is done with the process: a later cancel must not kill an id that has
            // already been reused.
            processDone.set(true)
            runCatching { killer.cancel() }
            val failureReason = failure?.message?.trim()?.takeIf { it.isNotEmpty() }
                ?: lastLine.takeIf { it.isNotBlank() }

            if (failure != null || chosen == null) {
                work.deleteRecursively()
                throw IllegalStateException(failureReason ?: context.getString(R.string.social_failed))
            }
            // A cancelled screen must not turn a download that really finished into a failure: the
            // process cannot be interrupted mid-execute, so the file is complete here and it is
            // finished and registered like any other. Cancellation only decides what the screen
            // says, and the fragment already treats it as "not a failure".
            // Only a file that was read and really has no audio track fails here: a file the platform
            // cannot parse is not evidence of anything, and deleting it would throw away a good video.
            // Whether a format carries its own audio is a guess from the extractor's codec string,
            // and "unknown" guesses wrong. Asking for the video stream alone then produced a silent
            // file, and deleting it meant that link could never be downloaded at all. One retry
            // with the best audio merged in, before that verdict.
            if (chosen != null && !mergeAudio && !formatId.isNullOrBlank() &&
                audioState(chosen) == AudioState.NONE
            ) {
                val retryId = java.util.UUID.randomUUID().toString()
                val retryDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val retryKiller = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        if (!retryDone.get()) {
                            runCatching { YoutubeDL.getInstance().destroyProcessById(retryId) }
                        }
                    }
                }
                val retry = YoutubeDLRequest(video.url)
                retry.addOption("-o", File(work, "%(title).120B.%(ext)s").absolutePath)
                retry.addOption("-f", "$formatId+ba/$DEFAULT_FORMAT")
                retry.addOption("--merge-output-format", "mp4")
                cookiesFile(context, video.url)?.let { retry.addOption("--cookies", it.absolutePath) }
                retry.addOption("--no-playlist")
                var retryMerged: String? = null
                runCatching {
                    YoutubeDL.getInstance().execute(retry, retryId) { progress, _, line ->
                        if (line.contains("Merging formats into")) retryMerged = quotedPath(line)
                        runCatching { work.setLastModified(System.currentTimeMillis()) }
                        onProgress(progress.coerceAtLeast(0f))
                    }
                }
                retryDone.set(true)
                runCatching { retryKiller.cancel() }
                val retryFile = retryMerged?.let { File(it) }?.takeIf { it.isFile }
                    ?: work.listFiles()?.filter { it.isFile && it.length() > 0 }
                        ?.maxByOrNull { it.length() }
                if (retryFile != null && audioState(retryFile) != AudioState.NONE) {
                    chosen = retryFile
                }
            }
            val finished: File = chosen ?: run {
                work.deleteRecursively()
                throw IllegalStateException(context.getString(R.string.social_no_sound))
            }
            if (audioState(finished) == AudioState.NONE) {
                work.deleteRecursively()
                throw IllegalStateException(context.getString(R.string.social_no_sound))
            }
            // The finished file takes the video's own name in his folder. A file of the same name that
            // is a different download is not overwritten: it gets its own name beside it.
            val baseName = finished.name.substringBeforeLast('.', finished.name)
            val extension = finished.name.substringAfterLast('.', "mp4")
            // D3: choosing the name and putting the file there happen under one lock. Two downloads
            // can run at once - the fetch button stays live while one is going - and both used to
            // see the same free name and then rename onto it, so the second silently took the first
            // video's place. The lock is the whole process, not this screen.
            // A popup he closed must not finish the job behind him, and this is the check that
            // does it: it runs before the file is moved into his folder. Once the move has happened
            // the job finishes whatever the caller did, because a file with no record is worse than
            // a file he did not ask for.
            reachedSave = true
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val out = try {
            synchronized(saveLock) {
                var candidate = File(target, finished.name)
                var counter = 2
                // Only this same download may take the place of the file already there. Comparing
                // lengths let a different video with the same title and the same byte count
                // replace it, and the replaced file's record then pointed at the other video.
                // A different quality of the same link is a different download, so it gets its own
                // name beside the first file instead of taking its place.
                while (candidate.exists() &&
                    !isOwnDownload(context, video.url, candidate.name, formatId)
                ) {
                    candidate = File(target, "$baseName ($counter).$extension")
                    counter++
                }
                // The move replaces the destination in one step, so the file it replaces is never
                // deleted first: a failed move can no longer cost him the copy he already had.
                if (finished.renameTo(candidate)) return@synchronized candidate
                // Copied to a temporary name, checked, and only then put in place.
                val temp = File(target, candidate.name + ".part")
                val copied = runCatching { finished.copyTo(temp, overwrite = true) }.getOrNull()
                val whole =
                    copied != null && copied.length() == finished.length() && copied.length() > 0
                if (!whole || !temp.renameTo(candidate) || !candidate.isFile ||
                    candidate.length() != finished.length()
                ) {
                    // D4: a part file left behind shows up as a video and cannot be deleted, so it
                    // is removed here rather than left in his folder.
                    runCatching { temp.delete() }
                    throw IllegalStateException(context.getString(R.string.social_save_failed))
                }
                candidate
            }
            } catch (t: Throwable) {
                // The work folder is left alone here on purpose. Deleting it took the only copy of a
                // download that had already finished with it, and that is the one moment he can
                // least afford it - a save fails when the storage is tight. He is told the save
                // failed; the file is still there for the sweep's own age limit to deal with.
                throw t
            }
            // The file is already in his folder, so from here the job finishes whatever the
            // caller did: a cancel observed at this point used to throw with the file in place and
            // no card, no watched record and no auto-delete, which showed up as a video in the
            // folder screen that nothing could delete.
            // Returned under NonCancellable: a cancel that lands after the move has not cancelled
            // the download - the file is in his folder and its record exists - so the caller is
            // told what happened instead of saying cancelled over a file that is there.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                work.deleteRecursively()
                register(context, video, out, formatId)
                // Told here, where a cancellation cannot take it away: the caller learns the file
                // landed even when its own coroutine was cancelled mid-save.
                runCatching { onSaved(out) }
                out
            }
        } finally {
            processDone.set(true)
            runCatching { killer.cancel() }
            liveWork.remove(work.absolutePath)
            // A cancelled or failed download leaves its work folder behind, where the sweep only
            // reaches it once it is an hour old: it held his bytes and his space until then. The
            // save step is the one exception - past it the folder may hold the only copy.
            if (!reachedSave) runCatching { work.deleteRecursively() }
        }
    }

    /** The path yt-dlp printed, between its own quotes. */
    private fun quotedPath(line: String): String? {
        val first = line.indexOf('"')
        val last = line.lastIndexOf('"')
        return if (first in 0 until last) line.substring(first + 1, last) else null
    }

    /** What the platform could say about a file's sound: yes, no, or that it could not read it. */
    private enum class AudioState { PRESENT, NONE, UNREADABLE }

    private fun audioState(file: File): AudioState = runCatching {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val hasAudio = (0 until extractor.trackCount).any { track ->
                extractor.getTrackFormat(track)
                    .getString(android.media.MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            }
            if (hasAudio) AudioState.PRESENT else AudioState.NONE
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrDefault(AudioState.UNREADABLE)

    private fun headerId(url: String): Int = url.hashCode()

    /**
     * The identity of one downloaded file: the link, the file's name, and the quality it was
     * fetched at.
     *
     * Without the quality, two qualities of one link produced the same yt-dlp name (title plus
     * extension), so the second download found the first one's record, treated it as its own, and
     * replaced the file and the record. He shared a link, downloaded 720p, shared it again and
     * downloaded 1080p, and the 720p file was gone with nothing said.
     */
    private fun childId(url: String, fileName: String, quality: String?): Int =
        (url + "|" + fileName + "|" + (quality ?: "")).hashCode()

    /**
     * The key the downloads page reads a child under: "<parentId>/<childId>". Written as
     * "<childId>/<childId>" it could never be matched by the page's prune, which looks the pair up
     * by the child's own parentId, so a social record outlived its file for ever.
     */
    private fun childKey(parentId: Int, child: Int): String =
        // No folder constant here: setKey/removeKey add it themselves, and passing it again wrote
        // the record under "download_episode_cache/download_episode_cache/<parent>/<child>", where
        // neither the page's lookup nor its prune could ever see it.
        getFolderName(parentId.toString(), child.toString())

    /** Every child record of one social card, in the order they were written. */
    fun childrenForHeader(context: Context, headerId: Int): List<DownloadObjects.DownloadEpisodeCached> {
        val folder = getFolderName(DOWNLOAD_EPISODE_CACHE, headerId.toString())
        // getKeys returns whole preference paths, not bare child names, so each one goes straight
        // back into getKey - the way every other caller does it. Wrapping it in getFolderName
        // again asked for "download_episode_cache/<h>/download_episode_cache/<h>/<c>", which never
        // exists: every social card had no children at all, so its row was a dead tap and its
        // delete deleted nothing.
        return getKeys(folder)
            ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
            ?.filter { it.parentId == headerId }
            ?: emptyList()
    }

    /**
     * The records CloudStream's own downloads page reads. Without them the file sits on disk and
     * the page stays empty, which is why he asked for this.
     */
    /**
     * Fires after a social download is registered, so an open downloads page can rebuild its list.
     *
     * A popup download does not go through the download service, so nothing else told the page
     * that a new card exists: it appeared only after leaving the page and coming back.
     */
    val registered = androidx.lifecycle.MutableLiveData<Long>()

    fun register(context: Context, video: Video, file: File, quality: String? = null) {
        try {
            val now = System.currentTimeMillis()
            val header = headerId(video.url)
            // D5: the child record belongs to the file, not to the link. Keyed on the link alone,
            // a second download of the same link at another quality overwrote the first file's
            // record, and that file was left on disk with nothing pointing at it.
            val child = childId(video.url, file.name, quality)
            // The poster is a frame from the file itself, not the link's thumbnail: a shared link
            // often carries none, and the card then drew the app's placeholder. The same picture
            // is what the watch list shows for a video being watched, so the two agree.
            val poster = SocialThumbnails.posterUri(context, file)?.toString() ?: video.thumbnail
            setKey(
                DOWNLOAD_HEADER_CACHE, header.toString(),
                DownloadObjects.DownloadHeaderCached(
                    apiName = SOCIAL_API,
                    url = video.url,
                    // Episode-based, so the downloads page treats the link as a folder: the card
                    // opens a child screen holding one row per quality, each played and deleted on
                    // its own, and the delete from the page goes through the episode branch that
                    // already deletes every child. As a Movie it could only ever play one file,
                    // the second quality was unreachable from the page, and its delete removed
                    // nothing because a movie's child is expected to carry the header's own id.
                    type = TvType.Anime,
                    name = video.title,
                    poster = poster,
                    cacheTime = now,
                    id = header,
                )
            )
            setKey(
                DOWNLOAD_EPISODE_CACHE, childKey(header, child),
                DownloadObjects.DownloadEpisodeCached(
                    name = file.name,
                    poster = poster,
                    episode = 1,
                    season = null,
                    parentId = header,
                    score = null,
                    description = video.description,
                    cacheTime = now,
                    id = child,
                    quality = quality,
                )
            )
            setKey(
                VideoDownloadManager.KEY_DOWNLOAD_INFO, child.toString(),
                DownloadObjects.DownloadedFileInfo(
                    totalBytes = file.length(),
                    relativePath = FOLDER,
                    displayName = file.name,
                    extraInfo = null,
                    basePath = basePath(context),
                    linkHash = video.url.hashCode(),
                )
            )
        } catch (t: Throwable) {
            logError(t)
        } finally {
            runCatching { registered.postValue(System.currentTimeMillis()) }
        }
    }

    /**
     * Points a downloaded video's own records at the frame taken from the file.
     *
     * Files downloaded before the picture came from the file still carry the link's thumbnail, or
     * none at all, so the watch list drew a placeholder for a video the folder itself can show.
     * Idempotent: a record that already carries the picture is left alone, and a file with no
     * usable frame keeps what it had.
     */
    fun refreshPosters(context: Context, files: List<File>) {
        files.forEach { file ->
            try {
                val record = recordOf(context, file) ?: return@forEach
                val poster = SocialThumbnails.posterUri(context, file)?.toString() ?: return@forEach
                val header = getKey<DownloadObjects.DownloadHeaderCached>(
                    DOWNLOAD_HEADER_CACHE, record.headerId.toString()
                )
                if (header != null && header.poster != poster) {
                    setKey(
                        DOWNLOAD_HEADER_CACHE, record.headerId.toString(),
                        header.copy(poster = poster)
                    )
                }
                val child = getKey<DownloadObjects.DownloadEpisodeCached>(
                    DOWNLOAD_EPISODE_CACHE, childKey(record.headerId, record.childId)
                )
                if (child != null && child.poster != poster) {
                    setKey(
                        DOWNLOAD_EPISODE_CACHE, childKey(record.headerId, record.childId),
                        child.copy(poster = poster)
                    )
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    /**
     * Marking the video watched in the player deletes the file and its records, so a watched video
     * does not sit in his storage. Only this app's own social folder is touched.
     */
    fun deleteWatched(context: Context?, episodeId: Int) {
        if (context == null) return
        try {
            val key = episodeId.toString()
            val info = getKey<DownloadObjects.DownloadedFileInfo>(
                VideoDownloadManager.KEY_DOWNLOAD_INFO, key
            ) ?: return
            if (info.basePath != basePath(context) || info.relativePath != FOLDER) return
            val name = info.displayName
            val file = File(folder(context), name)
            if (file.exists()) file.delete()
            val episode = childById(context, episodeId)
            removeKey(VideoDownloadManager.KEY_DOWNLOAD_INFO, key)
            if (episode != null) {
                removeKey(DOWNLOAD_EPISODE_CACHE, childKey(episode.parentId, episode.id))
                // Same rule as delete(): the header is shared by every file of the same link, so
                // it only goes when nothing else still points at it.
                if (!headerStillUsed(context, episode.parentId, episode.id)) {
                    removeKey(DOWNLOAD_HEADER_CACHE, episode.parentId.toString())
                }
            }
        } catch (t: Throwable) {
            logError(t)
        }
    }

    /**
     * The ids a downloaded social file's records are stored under: its own id and the header's.
     * The player needs both, because the watched handler ignores a downloaded item whose header
     * is unknown, and the file name cannot tell it either one. Null when the file has no records.
     */
    /** A downloaded social file's records: its id, its header's id, and the uri they hold. */
    data class Record(val childId: Int, val headerId: Int, val path: android.net.Uri)

    fun recordOf(context: Context, file: File): Record? {
        return try {
            getKeys(DOWNLOAD_EPISODE_CACHE)
                ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
                ?.filter { episode ->
                    episode.name == file.name && getKey<DownloadObjects.DownloadHeaderCached>(
                        DOWNLOAD_HEADER_CACHE, episode.parentId.toString()
                    )?.apiName == SOCIAL_API
                }
                // A record whose file is gone must not answer: it used to be taken first and
                // returned null, so a playable file of the same link sat there and nothing played.
                ?.firstNotNullOfOrNull { episode ->
                    // The same lookup the downloads page plays from, so the uri is the one the
                    // watched check will compare against.
                    VideoDownloadManager.getDownloadFileInfo(context, episode.id)
                        ?.let { info -> Record(episode.id, episode.parentId, info.path) }
                }
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    private fun childById(
        context: Context,
        childId: Int
    ): DownloadObjects.DownloadEpisodeCached? = getKeys(DOWNLOAD_EPISODE_CACHE)
        ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
        ?.firstOrNull { it.id == childId }

    /** Whether this exact download already has a record, so its file may be replaced. */
    private fun isOwnDownload(
        context: Context,
        url: String,
        fileName: String,
        quality: String?,
    ): Boolean =
        getKey<DownloadObjects.DownloadEpisodeCached>(
            DOWNLOAD_EPISODE_CACHE, childKey(headerId(url), childId(url, fileName, quality))
        ) != null

    private fun headerStillUsed(context: Context, headerId: Int, childId: Int): Boolean =
        getKeys(DOWNLOAD_EPISODE_CACHE)
            ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
            ?.any { it.parentId == headerId && it.id != childId } == true

    /**
     * D4: deletes a downloaded social file and the records that point at it, so nothing is left
     * either way - a file with no record that can never be deleted, or a record with no file.
     */
    fun delete(context: Context, file: File) {
        try {
            val record = recordOf(context, file)
            if (record != null) {
                removeKey(VideoDownloadManager.KEY_DOWNLOAD_INFO, record.childId.toString())
                removeKey(DOWNLOAD_EPISODE_CACHE, childKey(record.headerId, record.childId))
                // The header is shared by every file of the same link, so it only goes when
                // nothing else still points at it.
                if (!headerStillUsed(context, record.headerId, record.childId)) {
                    removeKey(DOWNLOAD_HEADER_CACHE, record.headerId.toString())
                }
            }
            if (file.exists()) file.delete()
        } catch (t: Throwable) {
            logError(t)
        }
    }

    /**
     * D6: the record of whichever file belongs to a downloads-page card. The card's click used to
     * open a result page for a provider named "social", which does not exist, so it was a dead end.
     */
    fun recordForHeader(context: Context, headerId: Int): Record? {
        return try {
            getKeys(DOWNLOAD_EPISODE_CACHE)
                ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
                ?.filter { it.parentId == headerId }
                // The first record may point at a file that is already gone; the next one may be
                // the file he can actually play.
                ?.firstNotNullOfOrNull { episode ->
                    VideoDownloadManager.getDownloadFileInfo(context, episode.id)
                        ?.let { info -> Record(episode.id, episode.parentId, info.path) }
                }
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    /** A size as a file manager would show it. */
    /**
     * The cookies this app's web view already holds for the link's site, written where yt-dlp can
     * read them. Ported from the Aniyomi feature this was asked to match.
     */
    fun cookiesFile(context: Context, url: String): File? {
        val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (cookies.isNullOrBlank()) return null
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val lines = cookies.split(";").mapNotNull { part ->
            val name = part.substringBefore("=").trim()
            val value = part.substringAfter("=", "").trim()
            if (name.isEmpty()) null else "$host\tFALSE\t/\tFALSE\t0\t$name\t$value"
        }
        if (lines.isEmpty()) return null
        return runCatching {
            File(context.cacheDir, "social-cookies.txt").apply {
                writeText("# Netscape HTTP Cookie File\n" + lines.joinToString("\n") + "\n")
            }
        }.getOrNull()
    }

    fun sizeText(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(java.util.Locale.US, "%.1f MB", mb)
        } else {
            String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
        }
    }
}
