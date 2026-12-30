package com.lagradost.cloudstream3.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R

/**
 * Holds the process while a player is up.
 *
 * Without it the app is an ordinary background process the moment he leaves it: playback has a
 * media notification and a media session, and neither of those tells Android the process must
 * stay. Coming back after ten hours therefore meant coming back to a killed app - and, because the
 * player cannot rebuild itself from memory that is gone, to the player throwing him out of the
 * episode. A foreground service of type mediaPlayback is the one thing that says "this process is
 * doing something", so it is started with the player and stopped with it.
 */
class PlaybackService : Service() {

    companion object {
        private const val CHANNEL_ID = "playback_running"
        private const val NOTIFICATION_ID = 2327

        /** Starts it, or does nothing when it is already up: this is called on every player resume. */
        fun start(context: Context) {
            val intent = Intent(context, PlaybackService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        /** Stops it when the last player goes: nothing is left to hold the process for. */
        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = build()
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        // A refused start is not retried in a loop: the player still works, it just is not held
        // against the system's own choice, and pretending otherwise would be worse than saying so.
        return if (started) START_STICKY else START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.playback_running_channel),
                // Minimum: this is a keep-alive, not something to read. The player's own media
                // notification is the one he sees with controls on it.
                NotificationManager.IMPORTANCE_MIN
            )
        )
    }

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_baseline_play_arrow_24)
            .setContentTitle(getString(R.string.playback_running_title))
            .setContentText(getString(R.string.playback_running_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}
