package com.lagradost.cloudstream3.utils.downloader

import android.content.Context
import android.net.Uri

/**
 * The file a finished download left on the phone, if there is one.
 *
 * A download that is still running, paused or failed is not a file that can be played or served:
 * half an episode is worse than the stream it came from. Only a file the download manager itself
 * calls finished counts, so the player and the television are decided by one rule.
 */
object DownloadedFile {
    fun finishedUri(context: Context?, episodeId: Int?): Uri? {
        if (context == null || episodeId == null) return null
        val info = runCatching { VideoDownloadManager.getDownloadFileInfo(context, episodeId) }
            .getOrNull() ?: return null
        val finished = runCatching {
            VideoDownloadManager.isFinishedDownload(context, episodeId, info.path)
        }.getOrDefault(false)
        return if (finished) info.path else null
    }

    fun finishedPath(context: Context?, episodeId: Int?): String? =
        finishedUri(context, episodeId)?.toString()
}
