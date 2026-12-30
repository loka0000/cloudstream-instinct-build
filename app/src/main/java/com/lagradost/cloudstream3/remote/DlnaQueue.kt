package com.lagradost.cloudstream3.remote

import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink

/**
 * The episodes around the one that was cast, so the DLNA remote can move between them.
 *
 * The library has no Next or Previous of its own, so pressing one resolves that episode's link on
 * demand, through the same generator the cast flow uses, and hands the television the new URL. No
 * page is needed for that: the generator works from the episode alone, which is why this holds
 * only the episode list and where he is in it.
 */
object DlnaQueue {

    data class Item(val episode: ResultEpisode, val title: String)

    data class Resolved(
        val item: Item,
        val url: String,
        val subtitleUrl: String?,
        val subtitleMime: String?,
        val subtitleName: String?,
        val source: String,
        val name: String,
        val quality: Int,
        val headers: Map<String, String>,
        val linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null
    )

    @Volatile
    private var items: List<Item> = emptyList()

    @Volatile
    private var index: Int = -1

    /** What he is watching on now, so the next episode does not move him off it. */
    @Volatile
    private var currentSource: String? = null

    @Volatile
    private var currentName: String? = null

    @Volatile
    private var currentQuality: Int? = null

    /** The subtitle he started with, so a switch keeps the same one when the episode has it. */
    @Volatile
    private var currentSubtitle: String? = null

    fun set(newItems: List<Item>, at: Int, chosen: ExtractorLink?, subtitleName: String? = null) {
        items = newItems
        index = at.coerceIn(0, newItems.lastIndex.coerceAtLeast(0))
        currentSubtitle = subtitleName
        chosen?.let {
            currentSource = it.source
            currentName = it.name
            currentQuality = it.quality
        }
    }

    fun clear() {
        items = emptyList()
        index = -1
        currentSource = null
        currentName = null
        currentQuality = null
        currentSubtitle = null
    }

    /** The episode that is on the television now, so the cast sheet can mark it. */
    fun currentEpisode(): ResultEpisode? = items.getOrNull(index)?.episode

    /** The queued episode by id, so a cast can bind the session to what it is actually playing. */
    fun episodeById(id: Int?): ResultEpisode? =
        if (id == null) null else items.firstOrNull { it.episode.id == id }?.episode

    /** The queued item at an offset, without asking any provider anything. */
    fun itemAt(offset: Int): Item? = items.getOrNull(index + offset)

    /**
     * A5: an episode that is already on the phone is cast from its file, so a provider that is
     * down, or slow, has nothing to do with whether he can watch what he downloaded.
     */
    fun resolvedForFile(item: Item, path: String): Resolved = Resolved(
        item = item,
        url = path,
        subtitleUrl = null,
        subtitleMime = null,
        subtitleName = null,
        source = "download",
        name = "download",
        quality = 0,
        headers = emptyMap()
    )

    /** The episode after the one on now, so a finished one can hand the resume card on. */
    fun nextEpisode(): ResultEpisode? = items.getOrNull(index + 1)?.episode

    fun hasNext(): Boolean = index >= 0 && index < items.lastIndex

    fun hasPrevious(): Boolean = index > 0

    /** The episode that was just sent, and the row it went out on. */
    fun advanceTo(item: Item, resolved: Resolved) {
        val found = items.indexOfFirst { it.episode.id == item.episode.id }
        if (found >= 0) index = found
        currentSource = resolved.source
        currentName = resolved.name
        currentQuality = resolved.quality
        resolved.subtitleName?.let { currentSubtitle = it }
    }

    suspend fun next(): Resolved? = resolve(index + 1)

    suspend fun previous(): Resolved? = resolve(index - 1)

    private suspend fun resolve(target: Int): Resolved? {
        val item = items.getOrNull(target) ?: return null
        val links = mutableSetOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleData>()
        val loaded = runCatching {
            RepoLinkGenerator(listOf(item.episode)).generateLinks(
                clearCache = false,
                sourceTypes = LOADTYPE_CHROMECAST,
                callback = { (link, _) -> link?.let { links.add(it) } },
                subtitleCallback = { subtitles.add(it) },
                offset = 0,
                // The same question the first cast asks: an extension that answers differently
                // when casting would otherwise hand the set a link only this phone can play.
                isCasting = true
            )
        }.getOrDefault(false)
        if (!loaded || links.isEmpty()) return null
        // The same rule as the pickers: what he put away is never chosen for the television.
        val offered = com.lagradost.cloudstream3.utils.LinkPreferences
            .apply(null, item.episode.apiName, links.toList()).toSet()
        val chosen = choose(offered) ?: return null
        val subtitle = matchSubtitle(subtitles)
        return Resolved(
            item = item,
            url = chosen.url,
            subtitleUrl = subtitle?.url,
            subtitleMime = subtitle?.mimeType,
            subtitleName = subtitle?.name,
            source = chosen.source,
            name = chosen.name,
            quality = chosen.quality,
            headers = chosen.getAllHeaders(),
            linkType = chosen.type
        )
    }

    /**
     * The same subtitle he started with, by its own name, so switching episodes does not quietly
     * change the language. Nothing when this episode does not offer it: a wrong subtitle is worse
     * than none.
     */
    private fun matchSubtitle(subtitles: List<SubtitleData>): SubtitleData? {
        val wanted = currentSubtitle ?: return null
        subtitles.firstOrNull { it.name == wanted }?.let { return it }
        val wantedName = wanted.substringBeforeLast(' ').trim()
        if (wantedName.isEmpty()) return null
        return subtitles.firstOrNull { it.name.substringBeforeLast(' ').trim() == wantedName }
    }

    /**
     * The row he is on, not the best row: the same server at the same quality, then the same
     * server at the nearest quality, and only then the best anything offers. Pressing next must
     * not quietly move him off the server he chose.
     */
    private fun choose(links: Set<ExtractorLink>): ExtractorLink? {
        if (links.isEmpty()) return null
        val quality = currentQuality
        val source = currentSource
        val name = currentName

        if (quality != null) {
            links.firstOrNull {
                it.quality == quality && (it.name == name || (name == null && it.source == source))
            }?.let { return it }
            links.firstOrNull { it.quality == quality && it.source == source }?.let { return it }
        }

        val sameServer = links.filter { it.source == source || (name != null && it.name == name) }
        if (sameServer.isNotEmpty()) {
            val anchor = quality ?: sameServer.first().quality
            sameServer.minByOrNull { kotlin.math.abs(it.quality - anchor) }?.let { return it }
        }

        return sortUrls(links).firstOrNull()
    }
}
