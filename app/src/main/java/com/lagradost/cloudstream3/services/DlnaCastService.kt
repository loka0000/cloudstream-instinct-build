package com.lagradost.cloudstream3.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.lagradost.cloudstream3.remote.DlnaNotification
import com.lagradost.cloudstream3.remote.DlnaRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A2: the cast is watched from a service, not from whichever screen happens to be open.
 *
 * Everything that makes a cast behave - the episode marked watched, its download deleted at the
 * end of the session, the resume position saved, and a session that died noticed - ran inside a
 * screen's poll loop. With the app in the background or the phone locked, which is how he actually
 * casts, none of it happened. This service runs the same poll and owns the notification that was
 * already there, so the two can never disagree about whether a session is live.
 */
class DlnaCastService : Service() {
    companion object {
        /** The same cadence the remote screen polls at. */
        private const val POLL_MS = 3_000L
        private const val ACTION_STOP = "com.lagradost.cloudstream3.DLNA_SERVICE_STOP"

        fun start(context: Context) {
            val intent = Intent(context, DlnaCastService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, DlnaCastService::class.java)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var polling = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            DlnaRemote.endSession(this)
            stopSelf()
            return START_NOT_STICKY
        }

        // The notification is the one the cast already shows; the service just keeps it alive.
        val notification = DlnaNotification.build(this, DlnaRemote.title, DlnaRemote.deviceLabel)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    DlnaNotification.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(DlnaNotification.NOTIFICATION_ID, notification)
            }
        }

        if (!polling) {
            polling = true
            scope.launch {
                while (isActive) {
                    val state = runCatching { DlnaRemote.snapshot(this@DlnaCastService) }.getOrNull()
                    // Nothing of ours is playing any more: the session ended itself or was
                    // stopped, so there is nothing left to watch.
                    if (state == null) {
                        stopSelf()
                        break
                    }
                    delay(POLL_MS)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        polling = false
        scope.cancel()
        super.onDestroy()
    }
}
