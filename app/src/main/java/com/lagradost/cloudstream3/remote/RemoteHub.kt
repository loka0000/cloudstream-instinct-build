package com.lagradost.cloudstream3.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.lagradost.cloudstream3.ui.ControllerActivity
import com.lagradost.cloudstream3.ui.remote.DlnaRemoteActivity

/**
 * The one place that answers "what is playing, and where" for both protocols, so the bar and the
 * remote do not each grow a Cast branch and a DLNA branch.
 */
object RemoteHub {
    /** The live session. DLNA first: starting one is a deliberate act on the series page. */
    suspend fun snapshot(context: Context): RemoteSnapshot? =
        DlnaRemote.snapshot(context) ?: castSnapshot(context)

    @Volatile
    private var heldCastContext: CastContext? = null

    /**
     * The shared context, held once it exists. getSharedInstance returns the instance itself and
     * null before cast is ready, so this answers null until then rather than blocking.
     */
    private fun castContext(context: Context): CastContext? {
        heldCastContext?.let { return it }
        val found = runCatching { CastContext.getSharedInstance(context) }.getOrNull() ?: return null
        heldCastContext = found
        return found
    }

    private fun castSession(context: Context): CastSession? =
        castContext(context)?.sessionManager?.currentCastSession

    private fun castSnapshot(context: Context): RemoteSnapshot? {
        val session = castSession(context) ?: return null
        val client = session.remoteMediaClient ?: return null
        // A session that is merely connected has nothing to show: without media info the bar
        // would read "nothing playing" with a play button that cannot do anything.
        val media = client.mediaInfo ?: return null
        val metadata = media.metadata
        val duration = client.streamDuration
        return RemoteSnapshot(
            protocol = RemoteProtocol.CHROMECAST,
            deviceName = runCatching { session.castDevice?.friendlyName }.getOrNull(),
            title = metadata?.getString(MediaMetadata.KEY_TITLE),
            subtitle = metadata?.getString(MediaMetadata.KEY_SUBTITLE),
            isPlaying = client.isPlaying,
            positionMs = client.approximateStreamPosition,
            durationMs = duration.takeIf { it > 0 },
            canSeek = duration > 0
        )
    }

    /** Opens the remote that belongs to the protocol that is up. */
    fun openRemote(context: Context, protocol: RemoteProtocol) {
        val target = when (protocol) {
            RemoteProtocol.DLNA -> DlnaRemoteActivity::class.java
            RemoteProtocol.CHROMECAST -> ControllerActivity::class.java
        }
        val intent = Intent(context, target)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    suspend fun togglePlay(context: Context, snapshot: RemoteSnapshot): Boolean = when (snapshot.protocol) {
        RemoteProtocol.DLNA -> if (snapshot.isPlaying) DlnaRemote.pause() else DlnaRemote.play()
        RemoteProtocol.CHROMECAST -> {
            val client = castSession(context)?.remoteMediaClient
            if (client == null) {
                false
            } else if (client.isPlaying) {
                runCatching { client.pause() }.isSuccess
            } else {
                runCatching { client.play() }.isSuccess
            }
        }
    }

    /** Stop the session that is up, from the bar, without opening the remote first. */
    suspend fun stop(context: Context, protocol: RemoteProtocol): Boolean = when (protocol) {
        RemoteProtocol.DLNA -> DlnaRemote.stop()
        RemoteProtocol.CHROMECAST -> {
            val client = castSession(context)?.remoteMediaClient
            if (client == null) false else runCatching { client.stop() }.isSuccess
        }
    }

    suspend fun seekTo(context: Context, protocol: RemoteProtocol, positionMs: Long): Boolean =
        when (protocol) {
            RemoteProtocol.DLNA -> DlnaRemote.seekTo(positionMs)
            RemoteProtocol.CHROMECAST -> {
                val client = castSession(context)?.remoteMediaClient
                if (client == null) {
                    false
                } else {
                    runCatching {
                        client.seek(
                            MediaSeekOptions.Builder()
                                .setPosition(positionMs.coerceAtLeast(0))
                                .build()
                        )
                    }.isSuccess
                }
            }
        }
}
