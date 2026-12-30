package com.lagradost.cloudstream3.services

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_NAVIGATE_TO
import com.lagradost.cloudstream3.utils.AppContextUtils.createNotificationChannel
import com.lagradost.cloudstream3.utils.downloader.DOWNLOAD_CHANNEL_ID
import com.lagradost.cloudstream3.utils.downloader.DOWNLOAD_CHANNEL_NAME
import com.lagradost.cloudstream3.utils.social.SocialDownloadTask

/**
 * The foreground service a social download runs under.
 *
 * His ruling is that the transfer keeps going until he presses Cancel. A coroutine in a
 * process-level scope is best-effort: with nothing on screen Android is free to kill the process,
 * and a long transfer died with it and said nothing. This is the same shape the app's own downloads
 * use - the same channel, the same notification type, the same navigation entry - so the system
 * keeps the process alive for as long as the transfer runs.
 *
 * The transfer itself stays in SocialDownloadTask; this only holds the process up and shows what is
 * happening while the app is not on screen.
 */
class SocialDownloadService : Service() {
    companion object {
        /** Its own id, so it cannot replace or be replaced by a queue notification. */
        private const val NOTIFICATION_ID = 917194233
        private const val EXTRA_TITLE = "title"
        private const val ACTION_CANCEL = "com.lagradost.cloudstream3.SOCIAL_DOWNLOAD_CANCEL"

        /**
         * Started, never bound. From Android 8 the service has to be told to run in the foreground
         * through startForegroundService, and from 12 a background start is refused outright -
         * every start here comes from a tap, so the app is in the foreground.
         */
        fun start(context: Context, title: String): Boolean = runCatching {
            ContextCompat.startForegroundService(
                context.applicationContext,
                Intent(context.applicationContext, SocialDownloadService::class.java)
                    .putExtra(EXTRA_TITLE, title)
            )
        }.isSuccess

        /** Only the percentage moves; the notification is not re-alerted for it. */
        fun progress(context: Context, title: String, percent: Int) {
            runCatching {
                val app = context.applicationContext
                NotificationManagerCompat.from(app)
                    .notify(NOTIFICATION_ID, build(app, title, percent))
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, SocialDownloadService::class.java)
                )
            }
        }

        private fun build(ctx: Context, title: String, percent: Int): Notification {
            // The same navigation entry the app's own download notifications use.
            val open = android.app.PendingIntent.getActivity(
                ctx,
                NOTIFICATION_ID,
                android.content.Intent(ctx, MainActivity::class.java)
                    .setData(Uri.parse(DOWNLOAD_NAVIGATE_TO))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_IMMUTABLE or
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
            )
            return NotificationCompat
                .Builder(ctx, DOWNLOAD_CHANNEL_ID)
                .setSmallIcon(R.drawable.download_icon_load)
                .setContentTitle(ctx.getString(R.string.social_download_title))
                .setContentText(
                    if (title.isBlank()) ctx.getString(R.string.social_downloading_percent, percent)
                    else "$title - ${ctx.getString(R.string.social_downloading_percent, percent)}"
                )
                .setContentIntent(open)
                // His ruling, reachable from where he actually is: the sheet is gone and the
                // downloads page does not list the transfer until it finishes, so without this
                // there was no way to stop it from inside the app.
                .addAction(
                    R.drawable.ic_baseline_close_24,
                    ctx.getString(R.string.cancel),
                    android.app.PendingIntent.getService(
                        ctx,
                        NOTIFICATION_ID + 1,
                        Intent(ctx, SocialDownloadService::class.java)
                            .setAction(ACTION_CANCEL),
                        android.app.PendingIntent.FLAG_IMMUTABLE or
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                .setProgress(100, percent.coerceIn(0, 100), false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // The same channel the app's downloads post on: it exists on a fresh install only once
        // something has posted on it, and startForeground needs it now.
        runCatching {
            this.createNotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                DOWNLOAD_CHANNEL_NAME,
                DOWNLOAD_CHANNEL_NAME
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The notification's Cancel: the one thing that stops the transfer, and it goes through
        // the same task cancel the sheet and the paste screen use.
        if (intent?.action == ACTION_CANCEL) {
            SocialDownloadTask.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        val notification = build(this, title, 0)
        // Typed on 29 and later, which is where a type is required and where a wrong one is
        // refused; below that the two-argument form is the only one there is. Not wrapped: a
        // startForeground that throws is swallowed by nothing here, because swallowing it left the
        // app to be killed about five seconds later with no trace of the reason.
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        if (!started) {
            // Left unwrapped, a system refusal threw out of here and closed the app. Caught and
            // told instead: the transfer ends with the same message a refused service start gives.
            SocialDownloadTask.failWith(getString(R.string.social_service_failed))
            stopSelf()
            return START_NOT_STICKY
        }
        // Not sticky: a restarted service has no transfer behind it, and a notification claiming
        // one that no longer exists is worse than no notification.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { stopForeground(true) }
        super.onDestroy()
    }
}
