package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType

/**
 * Hands the player the season it was cast from, pinned to the one server and quality that was
 * already chosen.
 *
 * The chosen episode plays the chosen row without being asked again; any other episode the player
 * moves to, through its own next and previous, resolves normally, so those buttons keep working
 * inside the player as well.
 */
class FixedLinkGenerator(
    private val episodes: List<ResultEpisode>,
    private val chosenIndex: Int,
    private val chosen: ExtractorLink,
    private val subtitles: List<SubtitleData>
) : VideoGenerator<ResultEpisode>(episodes) {

    override val hasCache = false
    override val canSkipLoading = false

    override fun getId(index: Int): Int? = episodes.getOrNull(index)?.id

    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean
    ): Boolean {
        if (offset == chosenIndex) {
            callback(chosen to null)
            subtitles.forEach { subtitleCallback(it) }
            return true
        }
        return RepoLinkGenerator(episodes).generateLinks(
            clearCache = clearCache,
            sourceTypes = sourceTypes,
            callback = callback,
            subtitleCallback = subtitleCallback,
            offset = offset,
            isCasting = isCasting
        )
    }
}
