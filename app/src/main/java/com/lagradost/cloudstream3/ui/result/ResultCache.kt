package com.lagradost.cloudstream3.ui.result

import android.content.Context
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.NextAiring
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.logError
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The last page the app loaded for a series, kept on disk so it opens with no network.
 *
 * He saves a series from an extension into his list, and offline the page used to answer with a
 * failure because every path to it is a provider request. What is kept here is the page as he was
 * shown it - the name, the poster, the status, the score, the next episode, the season names and
 * the episode list with its own fields - so the page that opens offline is the same page, not a
 * skeleton of one. A page served from here says so on screen, so an old episode list is never
 * passed off as fresh.
 *
 * The shape is ours, not [LoadResponse]'s: that one is polymorphic and would need type information
 * the app does not carry around.
 */
object ResultCache {
    private const val FOLDER = "result_cache"
    private const val LIMIT = 300

    private fun folder(context: Context): File =
        File(context.filesDir, FOLDER).apply { runCatching { mkdirs() } }

    /**
     * Keyed on the address the page was asked for, which is the same address the offline attempt
     * asks for. Keying the write on the page's own url instead meant a provider that rewrites the
     * address it was given stored the page under one name and looked for it under another, and the
     * cache never hit.
     */
    private fun file(context: Context, apiName: String, requestedUrl: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$apiName|$requestedUrl".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(folder(context), "$digest.json")
    }

    /** Remembers what he was shown, replacing what was there for the same series. */
    fun save(context: Context, apiName: String, requestedUrl: String, page: LoadResponse) {
        val series = page as? TvSeriesLoadResponse
        val anime = page as? AnimeLoadResponse
        // A movie page is a different shape with nothing to list; it is left exactly as it was.
        if (series == null && anime == null) return
        runCatching {
            val json = JSONObject()
                .put("name", page.name)
                .put("url", page.url)
                // The id every bookmark, follow, watch state, resume position and download header
                // is keyed on comes from uniqueUrl, and a provider may set it to something other
                // than its url. Dropping it made the cached page a different series.
                .put("uniqueUrl", page.uniqueUrl)
                .put("pageApiName", page.apiName)
                .put("type", page.type.name)
                .put("anime", anime != null)
                .put("posterUrl", page.posterUrl ?: JSONObject.NULL)
                .put("year", page.year ?: JSONObject.NULL)
                .put("plot", page.plot ?: JSONObject.NULL)
                .put("comingSoon", page.comingSoon)
                .put("showStatus", page.showStatus?.name ?: JSONObject.NULL)
                .put("score", page.score?.toLong(Score.MAX) ?: JSONObject.NULL)
                .put("duration", page.duration ?: JSONObject.NULL)
                .put("contentRating", page.contentRating ?: JSONObject.NULL)
                .put("backgroundPosterUrl", page.backgroundPosterUrl ?: JSONObject.NULL)
                .put("logoUrl", page.logoUrl ?: JSONObject.NULL)
                .put("posterHeaders", stringMapToJson(page.posterHeaders))
                .put("syncData", stringMapToJson(page.syncData))
                .put("tags", stringsToJson(page.tags))
                .put("seasonNames", seasonNamesToJson(page.seasonNames))
                .put("nextAiring", nextAiringToJson(page.nextAiring))

            val episodes = JSONArray()
            if (anime != null) {
                anime.episodes.forEach { (dub, list) ->
                    list.forEach { episode -> episodes.put(episodeToJson(episode, dub)) }
                }
            } else {
                series?.episodes?.forEach { episode ->
                    episodes.put(episodeToJson(episode, DubStatus.None))
                }
            }
            json.put("episodes", episodes)

            // A page with nothing in it is not what he saw: a coming-soon series, or a challenge
            // that answered with an empty list, would replace a good page and then shimmer for
            // ever offline. The page already on disk stays.
            if (episodes.length() == 0) return@runCatching

            // Written under the address it was asked for and under the page's own address: the
            // library opens a saved series with the page's address, a retry of the same open uses
            // the requested one, and a provider that rewrites the address it was given would
            // otherwise store the page where the library never looks. Each file names its partner,
            // so the pair is deleted together and cannot be split at the trim boundary.
            val keys = linkedSetOf(requestedUrl, page.url).toList()
            val names = keys.map { key -> file(context, apiName, key).name }
            keys.forEachIndexed { index, key ->
                val other = names.getOrNull(index + 1) ?: names.getOrNull(index - 1)
                json.put("pair", other ?: JSONObject.NULL)
                write(context, apiName, key, json.toString())
            }
            trim(context)
        }.onFailure { logError(it) }
    }

    /** The last page for this series, or null when it was never loaded here. */
    fun load(context: Context, apiName: String, requestedUrl: String): LoadResponse? = runCatching {
        val source = file(context, apiName, requestedUrl)
        if (!source.isFile) return null
        val json = JSONObject(source.readText())
        val name = json.optString("name").takeIf { it.isNotBlank() } ?: return null
        val type = runCatching { TvType.valueOf(json.optString("type")) }.getOrNull()
            ?: TvType.TvSeries
        val episodes = json.optJSONArray("episodes") ?: JSONArray()
        val pageApiName = json.optString("pageApiName").ifBlank { apiName }
        val pageUrl = json.optString("url").ifBlank { requestedUrl }
        val uniqueUrl = json.optString("uniqueUrl").ifBlank { pageUrl }

        @Suppress("DEPRECATION_ERROR")
        val page: LoadResponse = if (json.optBoolean("anime", false)) {
            val byDub = mutableMapOf<DubStatus, List<Episode>>()
            val grouped = mutableMapOf<DubStatus, MutableList<Episode>>()
            for (index in 0 until episodes.length()) {
                val entry = episodes.optJSONObject(index) ?: continue
                val episode = episodeFromJson(entry) ?: continue
                val dub = runCatching { DubStatus.valueOf(entry.optString("dub")) }
                    .getOrDefault(DubStatus.None)
                grouped.getOrPut(dub) { mutableListOf() }.add(episode)
            }
            grouped.forEach { (dub, list) -> byDub[dub] = list }
            AnimeLoadResponse(
                name = name,
                url = pageUrl,
                apiName = pageApiName,
                type = type,
                posterUrl = optString(json, "posterUrl"),
                year = optInt(json, "year"),
                episodes = byDub,
                showStatus = optEnum<ShowStatus>(json, "showStatus"),
                plot = optString(json, "plot"),
                tags = jsonToStrings(json.optJSONArray("tags")),
                score = optScore(json),
                duration = optInt(json, "duration"),
                comingSoon = json.optBoolean("comingSoon", byDub.values.all { it.isEmpty() }),
                syncData = jsonToStringMap(json.optJSONObject("syncData")).toMutableMap(),
                posterHeaders = jsonToStringMap(json.optJSONObject("posterHeaders")),
                nextAiring = jsonToNextAiring(json.optJSONObject("nextAiring")),
                seasonNames = jsonToSeasonNames(json.optJSONArray("seasonNames")),
                backgroundPosterUrl = optString(json, "backgroundPosterUrl"),
                logoUrl = optString(json, "logoUrl"),
                contentRating = optString(json, "contentRating"),
                uniqueUrl = uniqueUrl,
            )
        } else {
            val list = buildList {
                for (index in 0 until episodes.length()) {
                    val entry = episodes.optJSONObject(index) ?: continue
                    episodeFromJson(entry)?.let { add(it) }
                }
            }
            TvSeriesLoadResponse(
                name = name,
                url = pageUrl,
                apiName = pageApiName,
                type = type,
                episodes = list,
                posterUrl = optString(json, "posterUrl"),
                year = optInt(json, "year"),
                plot = optString(json, "plot"),
                showStatus = optEnum<ShowStatus>(json, "showStatus"),
                score = optScore(json),
                duration = optInt(json, "duration"),
                comingSoon = json.optBoolean("comingSoon", list.isEmpty()),
                syncData = jsonToStringMap(json.optJSONObject("syncData")).toMutableMap(),
                posterHeaders = jsonToStringMap(json.optJSONObject("posterHeaders")),
                nextAiring = jsonToNextAiring(json.optJSONObject("nextAiring")),
                seasonNames = jsonToSeasonNames(json.optJSONArray("seasonNames")),
                backgroundPosterUrl = optString(json, "backgroundPosterUrl"),
                logoUrl = optString(json, "logoUrl"),
                contentRating = optString(json, "contentRating"),
                uniqueUrl = uniqueUrl,
            )
        }
        page
    }.onFailure { logError(it) }.getOrNull()

    /**
     * One file, written whole or not at all. The temp name is unique to this write: two saves of
     * the same series - a rotation, or a reopen while a load is in flight - used to share one temp
     * file and could leave a corrupt page behind.
     */
    private fun write(context: Context, apiName: String, url: String, text: String) {
        val target = file(context, apiName, url)
        val temp = File(target.parentFile, target.name + "." + java.util.UUID.randomUUID() + ".tmp")
        try {
            temp.writeText(text)
            if (!temp.renameTo(target)) throw IllegalStateException("could not replace the page")
        } catch (t: Throwable) {
            runCatching { temp.delete() }
            throw t
        }
    }

    /** Keeps the folder from growing for ever: the oldest pages go first. */
    private fun trim(context: Context) {
        val all = folder(context).listFiles()?.filter { it.isFile }.orEmpty()
        // A temp left behind by a process kill during a save is a whole page of dead bytes and
        // nothing else ever removed it. It is only removed once it is clearly abandoned.
        val staleBefore = System.currentTimeMillis() - 60L * 60L * 1000L
        all.filter { it.name.endsWith(".tmp") && it.lastModified() < staleBefore }
            .forEach { runCatching { it.delete() } }
        val files = all.filter { !it.name.endsWith(".tmp") }
        if (files.size <= LIMIT) return
        files.sortedBy { it.lastModified() }
            .take(files.size - LIMIT)
            .forEach { oldest ->
                // A series' two files go together: deleting one and keeping the other could leave
                // only the address the library does not ask for. The partner is only trusted when
                // it points back: an older file can name a key that is current now, and deleting
                // that would take a series he still has off the cache.
                val pair = runCatching {
                    JSONObject(oldest.readText()).optString("pair").takeIf { it.isNotBlank() }
                }.getOrNull()
                val partner = pair?.let { File(oldest.parentFile, it) }
                val mutual = partner != null && runCatching {
                    JSONObject(partner.readText()).optString("pair") == oldest.name
                }.getOrDefault(false)
                runCatching { oldest.delete() }
                if (partner != null && mutual) runCatching { partner.delete() }
            }
    }

    // ---- the pieces of a page, kept and put back ----

    private fun episodeToJson(episode: Episode, dub: DubStatus): JSONObject = JSONObject()
        .put("data", episode.data)
        .put("name", episode.name ?: JSONObject.NULL)
        .put("season", episode.season ?: JSONObject.NULL)
        .put("episode", episode.episode ?: JSONObject.NULL)
        .put("posterUrl", episode.posterUrl ?: JSONObject.NULL)
        .put("score", episode.score?.toLong(Score.MAX) ?: JSONObject.NULL)
        .put("description", episode.description ?: JSONObject.NULL)
        .put("date", episode.date ?: JSONObject.NULL)
        .put("runTime", episode.runTime ?: JSONObject.NULL)
        .put("dub", dub.name)

    @Suppress("DEPRECATION_ERROR")
    private fun episodeFromJson(entry: JSONObject): Episode? {
        val data = entry.optString("data").takeIf { it.isNotBlank() } ?: return null
        return Episode(
            data = data,
            name = optString(entry, "name"),
            season = optInt(entry, "season"),
            episode = optInt(entry, "episode"),
            posterUrl = optString(entry, "posterUrl"),
            score = optScore(entry),
            description = optString(entry, "description"),
            date = optLong(entry, "date"),
            runTime = optInt(entry, "runTime"),
        )
    }

    private fun stringMapToJson(map: Map<String, String>?): JSONObject {
        val json = JSONObject()
        map?.forEach { (key, value) -> runCatching { json.put(key, value) } }
        return json
    }

    private fun jsonToStringMap(json: JSONObject?): Map<String, String> {
        if (json == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        json.keys().forEach { key -> map[key] = json.optString(key) }
        return map
    }

    private fun stringsToJson(list: List<String>?): JSONArray {
        val json = JSONArray()
        list?.forEach { json.put(it) }
        return json
    }

    private fun jsonToStrings(json: JSONArray?): List<String>? {
        if (json == null) return null
        val list = mutableListOf<String>()
        for (index in 0 until json.length()) {
            json.optString(index).takeIf { it.isNotBlank() }?.let { list.add(it) }
        }
        return list
    }

    private fun seasonNamesToJson(list: List<SeasonData>?): JSONArray {
        val json = JSONArray()
        list?.forEach { season ->
            json.put(
                JSONObject()
                    .put("season", season.season)
                    .put("name", season.name ?: JSONObject.NULL)
                    .put("displaySeason", season.displaySeason ?: JSONObject.NULL)
            )
        }
        return json
    }

    private fun jsonToSeasonNames(json: JSONArray?): List<SeasonData>? {
        if (json == null) return null
        val list = mutableListOf<SeasonData>()
        for (index in 0 until json.length()) {
            val entry = json.optJSONObject(index) ?: continue
            list.add(
                SeasonData(
                    season = entry.optInt("season"),
                    name = optString(entry, "name"),
                    displaySeason = optInt(entry, "displaySeason"),
                )
            )
        }
        return list.ifEmpty { null }
    }

    private fun nextAiringToJson(next: NextAiring?): Any = next?.let {
        JSONObject()
            .put("episode", it.episode)
            .put("unixTime", it.unixTime)
            .put("season", it.season ?: JSONObject.NULL)
    } ?: JSONObject.NULL

    private fun jsonToNextAiring(json: JSONObject?): NextAiring? {
        if (json == null) return null
        val episode = optInt(json, "episode") ?: return null
        val unixTime = optLong(json, "unixTime") ?: return null
        return NextAiring(episode = episode, unixTime = unixTime, season = optInt(json, "season"))
    }

    private fun optScore(json: JSONObject): Score? {
        val raw = optLong(json, "score") ?: return null
        return Score.from(raw.toInt(), Score.MAX)
    }

    private fun optString(json: JSONObject, key: String): String? =
        json.opt(key)?.takeIf { it != JSONObject.NULL } as? String

    private fun optInt(json: JSONObject, key: String): Int? =
        json.opt(key)?.takeIf { it != JSONObject.NULL } as? Int

    private fun optLong(json: JSONObject, key: String): Long? = when (val raw = json.opt(key)) {
        is Long -> raw
        is Int -> raw.toLong()
        else -> null
    }

    private inline fun <reified T : Enum<T>> optEnum(json: JSONObject, key: String): T? {
        val raw = optString(json, key) ?: return null
        return runCatching { enumValueOf<T>(raw) }.getOrNull()
    }
}
