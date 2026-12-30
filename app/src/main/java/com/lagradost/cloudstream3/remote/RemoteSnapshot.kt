package com.lagradost.cloudstream3.remote

/** Which protocol is driving the session that is live right now. */
enum class RemoteProtocol { CHROMECAST, DLNA }

/**
 * What a live session reports, from whichever protocol is up, so one bar and one remote can show
 * either without knowing which it is.
 *
 * Anything the device will not tell us stays null. Nothing here is ever guessed or filled in from
 * what we last sent.
 */
/** mm:ss, or h:mm:ss once it runs past an hour. */
fun formatRemoteTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0) / 1000)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    // ASCII digits on purpose: the default locale writes its own, and an Arabic-locale phone
    // showed «٠١:٠٢» where a time belongs.
    return if (hours > 0) {
        String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(java.util.Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

data class RemoteSnapshot(
    val protocol: RemoteProtocol,
    val deviceName: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long? = null,
    val durationMs: Long? = null,
    val volume: Int? = null,
    val isMuted: Boolean? = null,
    val canSeek: Boolean = false,
    val canVolume: Boolean = false,
    /**
     * The set is still connected but has stopped answering, so the numbers here are the last good
     * ones rather than the current ones. Ported from the Aniyomi bar, which says so instead of
     * showing a frozen position as if it were live.
     */
    val lost: Boolean = false
) {
    /**
     * A session with something in it, which is what puts the bar up. A snapshot only exists when
     * media is actually loaded, so this is a last guard rather than the rule.
     */
    val hasMedia: Boolean get() = title != null || subtitle != null || positionMs != null
}
