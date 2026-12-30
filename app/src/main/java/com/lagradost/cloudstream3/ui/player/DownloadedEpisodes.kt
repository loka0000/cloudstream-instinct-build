package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.DownloadedFile
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager

/**
 * Playing a downloaded episode from the file, wherever he taps it.
 *
 * The downloads page has always done this for itself. A tap on the same episode in the series page
 * went to the providers instead, so the app streamed an episode it already had. The queue is the
 * downloaded episodes of that show, in order, so next and previous stay offline too; an episode
 * that was never downloaded is not in it and is not played from here.
 */
object DownloadedEpisodes {
    /** The downloaded episodes of one show, as the player's own generator wants them. */
    fun items(context: Context, parentId: Int?): List<ExtractorUri> {
        if (parentId == null) return emptyList()
        val parent = getKey<DownloadObjects.DownloadHeaderCached>(
            DOWNLOAD_HEADER_CACHE,
            parentId.toString()
        ) ?: return emptyList()
        val episodes = getKeys(DOWNLOAD_EPISODE_CACHE)
            ?.mapNotNull { getKey<DownloadObjects.DownloadEpisodeCached>(it) }
            ?.filter { it.parentId == parentId }
            ?: return emptyList()
        return episodes
            .sortedWith(
                compareBy<DownloadObjects.DownloadEpisodeCached> { it.season ?: 0 }
                    .thenBy { it.episode }
            )
            .mapNotNull { cached ->
                val info = getKey<DownloadObjects.DownloadedFileInfo>(
                    VideoDownloadManager.KEY_DOWNLOAD_INFO,
                    cached.id.toString()
                ) ?: return@mapNotNull null
                ExtractorUri(
                    // A placeholder: the real path is read when the episode is the one played.
                    uri = Uri.EMPTY,
                    id = cached.id,
                    parentId = cached.parentId,
                    name = cached.name ?: context.getString(R.string.downloaded_file),
                    season = cached.season,
                    episode = cached.episode,
                    headerName = parent.name,
                    tvType = parent.type,
                    basePath = info.basePath,
                    displayName = info.displayName,
                    relativePath = info.relativePath,
                )
            }
    }

    /**
     * Opens the player on this episode's download. False when there is no finished download, which
     * leaves the ordinary path to play it from a source.
     */
    fun play(activity: Activity, episode: ResultEpisode): Boolean {
        // Off in the switches means the download is not played in place of the source, so the
        // ordinary path takes the episode exactly as it would with no download on disk.
        if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.DOWNLOADED_PLAYBACK
            )
        ) return false
        if (DownloadedFile.finishedUri(activity, episode.id) == null) return false
        // A film's own row is its download: the header is keyed by the show for a series, and by
        // the film itself when there is no parent to speak of.
        val items = items(activity, episode.parentId ?: episode.id)
        val at = items.indexOfFirst { it.id == episode.id }
        if (at < 0) return false
        activity.navigate(
            R.id.global_to_navigation_player,
            GeneratorPlayer.newInstance(DownloadFileGenerator(items), at)
        )
        return true
    }
}
