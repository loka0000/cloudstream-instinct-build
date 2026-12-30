package com.lagradost.cloudstream3.remote

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.remote.DlnaRemoteActivity

/**
 * The notification for a DLNA cast, which is the only way back to the television when the app is
 * not on screen. The Chromecast side gets this from the Cast SDK; this is the same idea by hand.
 */
object DlnaNotification {
    private const val CHANNEL_ID = "dlna_playback"
    const val NOTIFICATION_ID = 4711
    const val ACTION_STOP = "com.lagradost.cloudstream3.DLNA_STOP"

    @SuppressLint("MissingPermission") // POST_NOTIFICATIONS is declared; a refusal is caught below.
    fun show(context: Context, title: String?, device: String?) {
        val manager = NotificationManagerCompat.from(context)
        runCatching { manager.notify(NOTIFICATION_ID, build(context, title, device)) }
            .onFailure { logError(it) }
    }

    /**
     * A2: the same notification, handed to the foreground service that keeps the poll running
     * while the app is not on screen. One notification, one channel, one id.
     */
    fun build(context: Context, title: String?, device: String?): Notification {
        ensureChannel(context)

        val open = PendingIntent.getActivity(
            context,
            0,
            DlnaRemoteActivity.intent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, DlnaStopReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val text = device?.let { context.getString(R.string.dlna_casting_to, it) }
            ?: context.getString(R.string.dlna_pick_device)

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cloudstream_monochrome_big)
            .setContentTitle(title ?: context.getString(R.string.remote_unknown_media))
            .setContentText(text)
            .setContentIntent(open)
            // Tapping it opens the remote screen. It is not dismissible: dismissing used to
            // deliver the delete intent, which ended the session and deleted the downloads it
            // was holding. Stopping is the explicit action only.
            .setOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, context.getString(R.string.remote_stop), stop)
            .build()
    }

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.dlna_notification_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.dlna_notification_channel_des)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
