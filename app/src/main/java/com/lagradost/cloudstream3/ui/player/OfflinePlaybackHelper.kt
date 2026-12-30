package com.lagradost.cloudstream3.ui.player

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat.getString
import androidx.navigation.NavOptions
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.actions.temp.CloudStreamPackage
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.safefile.SafeFile

object OfflinePlaybackHelper {
    /**
     * The id a downloaded file's records are stored under, for callers that know it. A file name
     * does not carry the id, and a wrong one means the watched file is never deleted.
     */
    const val EPISODE_ID_EXTRA = "offline_episode_id"

    /** The header the id above belongs to; the watched handler needs it to find the record. */
    const val EPISODE_PARENT_ID_EXTRA = "offline_episode_parent_id"

    /**
     * A whole folder of files, one "path|childId|parentId" per entry, and which of them to start
     * on. The social folder hands its videos over this way so the player has a next to play when
     * one ends; a single file in the data uri alone left it with nothing to move on to.
     */
    const val FILES_EXTRA = "offline_files"
    const val FILES_INDEX_EXTRA = "offline_files_index"

    /**
     * Pop any existing player off the nav back stack before pushing the new one,
     * keeping the stack flat (at most one player at a time). This prevents an
     * OOM when many files are opened in sequence via DownloadedPlayerActivity.
     */
    private val replacePlayerNavOptions = NavOptions.Builder()
        .setPopUpTo(R.id.navigation_player, inclusive = true, saveState = false)
        .build()

    fun playLink(activity: Activity, url: String) {
        activity.navigate(
            R.id.global_to_navigation_player, GeneratorPlayer.newInstance(
                LinkGenerator(
                    listOf(
                        BasicLink(url)
                    ), id = url.hashCode()
                ), 0
            ),
            replacePlayerNavOptions
        )
    }

    // See CloudStreamPackage
    fun playIntent(activity: Activity, intent: Intent?): Boolean {
        if (intent == null) return false
        val links = intent.getStringArrayExtra(CloudStreamPackage.LINKS_EXTRA)
            ?.mapNotNull { tryParseJson<CloudStreamPackage.MinimalVideoLink>(it) } ?: emptyList()
        if (links.isEmpty()) return false
        val subs = intent.getStringArrayExtra(CloudStreamPackage.SUBTITLE_EXTRA)
            ?.mapNotNull { tryParseJson<CloudStreamPackage.MinimalSubtitleLink>(it) } ?: emptyList()

        val id = intent.getIntExtra(CloudStreamPackage.ID_EXTRA, -1)
        //val title = intent.getStringExtra(CloudStreamPackage.TITLE_EXTRA) // unused
        val pos = intent.getLongExtra(CloudStreamPackage.POSITION_EXTRA, -1L)
        val dur = intent.getLongExtra(CloudStreamPackage.DURATION_EXTRA, -1L)

        if (id != -1 && pos != -1L) {
            val duration = if (dur != -1L) {
                dur
            } else DataStoreHelper.getViewPos(id)?.duration ?: pos
            DataStoreHelper.setViewPos(id, pos, duration)
        }

        activity.navigate(
            R.id.global_to_navigation_player, GeneratorPlayer.newInstance(
                MinimalLinkGenerator(
                    links,
                    subs,
                    if (id != -1) id else null,
                ), 0
            ),
            replacePlayerNavOptions
        )
        return true
    }

    /**
     * Plays a list of local files as one queue, starting at [startIndex].
     *
     * Every entry keeps its own id and header, so the file being played is still the one the watch
     * list and the watched handler know, and the player's own next moves to the file after it.
     */
    fun playFiles(activity: Activity, entries: List<String>, startIndex: Int): Boolean {
        val videos = entries.mapNotNull { raw ->
            val parts = raw.split("|")
            val path = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val file = java.io.File(path)
            if (!file.isFile) return@mapNotNull null
            val childId = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it != -1 }
            val parentId = parts.getOrNull(2)?.toIntOrNull()?.takeIf { it != -1 }
            ExtractorUri(
                uri = Uri.fromFile(file),
                name = file.name,
                id = childId,
                parentId = parentId,
                episode = 1,
            )
        }
        if (videos.isEmpty()) return false
        val index = startIndex.coerceIn(0, videos.lastIndex)
        activity.navigate(
            R.id.global_to_navigation_player,
            GeneratorPlayer.newInstance(DownloadFileGenerator(videos), index),
            replacePlayerNavOptions
        )
        return true
    }

    fun playUri(
        activity: Activity,
        uri: Uri,
        episodeId: Int? = null,
        parentId: Int? = null,
    ) {
        if (uri.scheme == "magnet") {
            playLink(activity, uri.toString())
            return
        }
        val name = SafeFile.fromUri(activity, uri)?.name()
        activity.navigate(
            R.id.global_to_navigation_player, GeneratorPlayer.newInstance(
                DownloadFileGenerator(
                    listOf(
                        ExtractorUri(
                            uri = uri,
                            name = name ?: getString(activity, R.string.downloaded_file),
                            // well not the same as a normal id, but we take it as users may want to
                            // play downloaded files and save the location
                            id = episodeId
                                ?: uri.lastPathSegment?.toLongOrNull()?.hashCode()
                                ?: uri.lastPathSegment?.hashCode(),
                            parentId = parentId
                        )
                    )
                ), 0
            ),
            replacePlayerNavOptions
        )
    }
}