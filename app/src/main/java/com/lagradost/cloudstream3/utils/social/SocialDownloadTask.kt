package com.lagradost.cloudstream3.utils.social

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.services.SocialDownloadService
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_NAVIGATE_TO
import com.lagradost.cloudstream3.utils.downloader.DOWNLOAD_CHANNEL_ID
import com.lagradost.cloudstream3.utils.downloader.DOWNLOAD_CHANNEL_NAME
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * One social download, owned by the app rather than by the screen that started it.
 *
 * It used to run in the popup's own lifecycleScope, so back, a tap outside the sheet, or swiping the
 * task away finished the activity and took the transfer with it - a long download ended with no
 * file and no word. His ruling: the download continues, and only Cancel stops it.
 *
 * So the transfer lives here, in a scope that belongs to the process, and the popup only draws what
 * this reports. Cancel is the one thing that stops it, and it goes through the same cancellation
 * path as before, which kills the yt-dlp process and deletes the work folder.
 */
object SocialDownloadTask {
    /** What the popup draws, and what a reopen can show. */
    data class State(
        /** Identifies this transfer, so a sheet only draws the download it started. */
        val id: Long = 0,
        val running: Boolean = false,
        val title: String = "",
        val percent: Int = 0,
        val fileName: String? = null,
        val sizeBytes: Long = 0,
        val error: String? = null,
        /** False when the notification could not be posted, so the sheet says why. */
        val notified: Boolean = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private val counter = java.util.concurrent.atomic.AtomicLong(0)
    /** The last percentage the service notification was given, so it is not updated needlessly. */
    private var lastNotifiedPercent = -1

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Whether a transfer is running right now. One at a time: one yt-dlp process, one slot. */
    val running: Boolean get() = job?.isActive == true

    /**
     * Starts a download and returns its id, or null when one is already running.
     *
     * Only the application context is kept: nothing here may hold an activity, or a download would
     * still be tied to the screen that started it.
     */
    fun start(
        context: Context,
        video: SocialDownloader.Video,
        quality: SocialDownloader.Quality,
    ): Long? {
        if (running) return null
        val app = context.applicationContext
        val id = counter.incrementAndGet()
        lastNotifiedPercent = -1
        _state.value = State(id = id, running = true, title = video.title)
        // The transfer is on a foreground service for as long as it runs: a process-scope coroutine
        // alone is best-effort, and "it continues" is not best-effort. A refused start used to be
        // swallowed and the transfer ran unprotected, which is exactly the case this exists to
        // prevent - so it is a failure he is told about, and the transfer is not started.
        if (!SocialDownloadService.start(app, video.title)) {
            val reason = app.getString(R.string.social_service_failed)
            notifyFailed(app, reason, id)
            _state.value = State(
                id = id,
                running = false,
                title = video.title,
                error = reason,
            )
            return null
        }
        // Set from inside the download's non-cancellable tail, so a cancel that lands after the
        // file is in his folder reports what happened instead of saying cancelled.
        var savedFile: File? = null
        job = scope.launch {
            try {
                val file = SocialDownloader.download(
                    app,
                    video,
                    quality.formatId,
                    mergeAudio = !quality.hasOwnAudio,
                    onProgress = { progress ->
                    val percent = progress.toInt().coerceIn(0, 100)
                    val current = _state.value
                    // Only this transfer may move the numbers: a late callback from a cancelled one
                    // must not paint over the next download.
                    if (current.id == id && current.running) {
                        _state.value = current.copy(percent = percent)
                        // Only when the number really moved: a notification update per callback
                        // was hundreds of them for one file.
                        if (percent != lastNotifiedPercent) {
                            lastNotifiedPercent = percent
                            SocialDownloadService.progress(app, video.title, percent)
                        }
                    }
                    },
                    onSaved = { saved -> savedFile = saved },
                )
                // The file is saved either way, so he is told either way - and now even when the
                // sheet is long gone, which is exactly when the notification is all he has.
                SocialDownloadService.stop(app)
                // A finished download is new content: a folder he took out of continue-watching
                // with «مسح» comes back to that row, so removing it is never a one-way door.
                runCatching {
                    com.lagradost.cloudstream3.utils.social.SocialFolderItem.setHiddenFromRow(false)
                }
                val notified = notifyDone(app, file.name, id)
                _state.value = State(
                    id = id,
                    running = false,
                    title = video.title,
                    percent = 100,
                    fileName = file.name,
                    sizeBytes = file.length(),
                    notified = notified,
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) {
                    // Cancel: the transfer stopped, the work folder was swept by the downloader, and
                    // there is nothing to report.
                    SocialDownloadService.stop(app)
                    val failure = pendingFailure
                    pendingFailure = null
                    val landed = savedFile
                    if (landed != null) {
                        // The file made it: say so, with the notification, instead of reporting a
                        // cancel over a download that finished.
                        val notified = notifyDone(app, landed.name, id)
                        _state.value = State(
                            id = id,
                            running = false,
                            title = video.title,
                            percent = 100,
                            fileName = landed.name,
                            sizeBytes = landed.length(),
                            notified = notified,
                        )
                        return@launch
                    }
                    _state.value = State(
                        id = id,
                        running = false,
                        title = video.title,
                        error = failure,
                    )
                    return@launch
                }
                logError(t)
                val reason = t.message?.trim()?.takeIf { it.isNotEmpty() }
                val message = reason ?: app.getString(R.string.social_failed)
                SocialDownloadService.stop(app)
                // Now that a transfer can outlive the sheet, a failure with only the state set was
                // completely silent: the file never appeared and nothing said why.
                notifyFailed(app, message, id)
                _state.value = State(
                    id = id,
                    running = false,
                    title = video.title,
                    error = message,
                )
            }
        }
        return id
    }

    /** A failure raised from outside the job, so it survives the cancellation it causes. */
    private var pendingFailure: String? = null

    /**
     * Ends the current transfer with a message he can read.
     *
     * Used when the system refuses the foreground service: the transfer cannot be kept alive, so
     * it is stopped and said out loud rather than left running unprotected or closing the app.
     */
    fun failWith(message: String) {
        pendingFailure = message
        job?.cancel()
        _state.value = _state.value.copy(running = false, error = message)
    }

    /** The one way to stop a transfer, from the transfer's own sheet or screen. */
    fun cancel() {
        job?.cancel()
    }

    /**
     * Cancel only the transfer this caller started.
     *
     * The sheet's Cancel was wired straight to [cancel], so a second sheet - opened after the first
     * was dismissed while its transfer ran - cancelled the transfer the first one had started, a
     * transfer the second sheet never began and had not even shown. He did press Cancel, but not on
     * that download, which breaks the same ruling from the other side.
     */
    fun cancel(id: Long) {
        if (_state.value.id == id && _state.value.running) job?.cancel()
    }

    /** A failed transfer, said out loud on the same channel as a finished one. */
    private fun notifyFailed(ctx: Context, reason: String, id: Long = 0L): Boolean {
        var posted = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    ctx,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return@runCatching
            }
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                return@runCatching
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    DOWNLOAD_CHANNEL_ID,
                    DOWNLOAD_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.createNotificationChannel(channel)
            }
            val open = PendingIntent.getActivity(
                ctx,
                // The transfer's own id: a hash of the reason meant two failures with the same
                // message were one notification.
                id.toInt(),
                android.content.Intent(ctx, MainActivity::class.java)
                    .setData(Uri.parse(DOWNLOAD_NAVIGATE_TO))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat
                .Builder(ctx, DOWNLOAD_CHANNEL_ID)
                .setSmallIcon(R.drawable.download_icon_error)
                .setContentTitle(ctx.getString(R.string.social_download_title))
                .setContentText(reason)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(ctx).notify(id.toInt(), notification)
            posted = true
        }
        return posted
    }

    /**
     * The same channel the downloads page posts on, so it sits with the rest of his downloads.
     *
     * It asks whether it may post at all first: on Android 13 and later with notifications denied
     * this was a silent no-op, and the channel was built on versions that have no channels, where
     * the constructor throws and the runCatching swallowed the whole notification.
     *
     * Tapping it opens the downloads page, through the same entry the app's own download
     * notifications use, so the finished file is where he expects it.
     */
    private fun notifyDone(ctx: Context, name: String, id: Long = 0L): Boolean {
        var posted = false
        runCatching {
            val channelId = DOWNLOAD_CHANNEL_ID
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    ctx,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return@runCatching
            }
            // The permission is not the whole answer: below Android 13 there is none to hold, and
            // on 13 and later he can turn the app's notifications off in settings without
            // revoking it. notify() is then a silent no-op, and the popup claimed it had posted.
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
                return@runCatching
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    DOWNLOAD_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.createNotificationChannel(channel)
            }
            val open = PendingIntent.getActivity(
                ctx,
                // The transfer's own id: a hash of the file name meant two finished downloads of
                // the same title replaced each other instead of stacking.
                id.toInt(),
                android.content.Intent(ctx, MainActivity::class.java)
                    .setData(Uri.parse(DOWNLOAD_NAVIGATE_TO))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat
                .Builder(ctx, channelId)
                .setSmallIcon(R.drawable.download_icon_done)
                .setContentTitle(ctx.getString(R.string.social_download_title))
                .setContentText(name)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(ctx).notify(id.toInt(), notification)
            posted = true
        }
        return posted
    }
}
