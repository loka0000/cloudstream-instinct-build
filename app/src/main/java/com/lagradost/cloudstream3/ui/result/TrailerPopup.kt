package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/** Where the popup's height is remembered, and the range the handle can drag it between. */
private const val PREFS = "trailer_popup"
private const val KEY_HEIGHT_DP = "trailer_popup_height_dp"
private const val MIN_HEIGHT_DP = 140
private const val MAX_HEIGHT_FRACTION = 0.75f

/**
 * The trailer button: tapping it looks the series up on the trailer source he picked and plays the
 * trailer in a sheet that opens expanded and closes on a drag down; long-pressing changes which
 * source does the lookup.
 *
 * The default is the automatic order he chose: the extension's own trailer, then AniList, then TMDB's
 * ranked videos, and the sheet lands on a search page only when no tracker has one, so he can pick a
 * video himself rather than being told there is nothing. A source picked by long-press is asked for
 * that source alone, and «تلقائي» puts the automatic order back.
 *
 * The lookups are anonymous searches: the title he is watching goes to the source he picked,
 * nothing else, and the YouTube embed page itself is not loaded. The TMDB source was removed
 * because it needed a key that belongs to somebody else.
 */
object TrailerPopup {
    /** The popup on screen, so the page that opened it can close it when its view goes. */
    @Volatile
    private var current: BottomSheetDialog? = null

    /** Closes the popup, if one is up. Called when the page that opened it is destroyed. */
    fun dismissCurrent() {
        val sheet = current ?: return
        current = null
        runCatching { sheet.dismiss() }
    }

    private const val SOURCE_KEY = "trailer_source"
    const val SOURCE_YOUTUBE = "youtube"
    const val SOURCE_ANILIST = "anilist"

    /**
     * No source picked: the automatic order his choice set - the extension's own trailer, then
     * AniList, then TMDB - with the search page only when no tracker has one.
     *
     * It is the default, and it is not in the long-press list: that list is the manual override, and
     * a source he picks there is asked for that source and nothing else.
     */
    const val SOURCE_DEFAULT = "auto"

    private const val ANILIST = "https://graphql.anilist.co"
    private const val TMDB_API = "https://api.themoviedb.org/3"

    /** The source that does the lookup: the automatic order until he picks one by long-press. */
    fun currentSource(): String = getKey<String>(SOURCE_KEY) ?: SOURCE_DEFAULT

    fun setSource(source: String) {
        setKey(SOURCE_KEY, source)
    }

    /** The sources that can actually produce a trailer, in the order they are offered. */
    private val playableSources = listOf(
        // First, because it is the default and the way back: without this row a single long-press on
        // YouTube left the scrape in the path for good, and the automatic order could never return.
        SOURCE_DEFAULT to R.string.trailer_source_auto,
        SOURCE_YOUTUBE to R.string.trailer_source_youtube,
        SOURCE_ANILIST to R.string.trailer_source_anilist,
    )

    /**
     * The sites that carry the entry but no trailer of their own. Their rows open that site's own
     * search for this title rather than sitting there as six rows that do nothing.
     */
    private val entryOnlySources = listOf(
        R.string.trailer_source_shikimori to "https://shikimori.one/animes?search=",
        R.string.trailer_source_mal to "https://myanimelist.net/anime.php?q=",
        R.string.trailer_source_anidb to "https://anidb.net/anime/?adb.search=",
        R.string.trailer_source_kitsu to "https://kitsu.app/explore/anime?text=",
        R.string.trailer_source_trakt to "https://trakt.tv/search?query=",
        R.string.trailer_source_imdb to "https://www.imdb.com/find/?q=",
    )

    /**
     * The link to open for this title on this source: the trailer when it resolves, otherwise the
     * source's own search page, which the sheet shows so he can pick a video.
     */
    /** The source could not be reached at all, which is not the same as finding nothing there. */
    class LookupUnreachable(message: String) : Exception(message)

    /**
     * The trailer for this title.
     *
     * His order: the extension's own trailer first, because it is the one the site itself attached to
     * what he is watching; then AniList; then TMDB, ranked official Trailer, Trailer, Teaser. Only
     * when no tracker has one does the sheet land on a search page, so he can pick a video himself.
     *
     * The YouTube scrape is not in this path: it used to be the default, and a scrape of a search
     * page is the one source that can hand back a clip that is not the show. It stays only for the
     * manual pick, where he has asked for YouTube by name.
     */
    suspend fun resolve(
        title: String,
        source: String,
        year: Int? = null,
        own: List<String> = emptyList(),
        movie: Boolean? = null,
    ): String {
        // A tracker that could not be reached is not a reason to stop the chain, but it is a reason
        // to say so at the end: with no network every step fails, and the search page cannot load
        // either, so opening it silently was a regression - he used to get the offline toast.
        var unreachable = false
        if (source == SOURCE_DEFAULT) {
            // The extension's own trailer comes first only when the popup can actually play it. A raw
            // mp4 or m3u8 has no embed, showTrailerInline refuses it, and the player then loaded the
            // file into a WebView as an empty black panel - with AniList and TMDB never asked.
            own.firstOrNull { embedUrl(it) != null }?.let { return it }
            anilistAnswer(title, year).let { answer ->
                answer.url?.let { return it }
                if (answer.unreachable) unreachable = true
            }
            tmdbAnswer(title, year, movie).let { answer ->
                answer.url?.let { return it }
                if (answer.unreachable) unreachable = true
            }
        } else {
            when (source) {
                SOURCE_YOUTUBE -> youtubeTrailer(title, year)?.let { return it }
                SOURCE_ANILIST -> anilistAnswer(title, year).let { answer ->
                    answer.url?.let { return it }
                    if (answer.unreachable) unreachable = true
                }
            }
            // A manual source that found nothing still asks the tracker before a search page.
            tmdbAnswer(title, year, movie).let { answer ->
                answer.url?.let { return it }
                if (answer.unreachable) unreachable = true
            }
        }
        if (unreachable) throw LookupUnreachable("no tracker answered")
        return searchPage(title, source, year)
    }

    /** What a tracker answered: a trailer, nothing, or nothing because it could not be reached. */
    private class TrackerAnswer(val url: String?, val unreachable: Boolean = false)

    /**
     * AniList's answer, with an unreachable tracker marked rather than thrown.
     *
     * A tracker that cannot be reached must not stop the chain - the next one may have the trailer,
     * and stopping there sent him to a search page while TMDB had the video - but the page still has
     * to be told when nothing answered at all.
     */
    private suspend fun anilistAnswer(title: String, year: Int?): TrackerAnswer = try {
        TrackerAnswer(anilistTrailer(title, year))
    } catch (t: LookupUnreachable) {
        TrackerAnswer(null, unreachable = true)
    }

    /** TMDB's answer, marked the same way: a lookup that never reached TMDB is not "no trailer". */
    private suspend fun tmdbAnswer(title: String, year: Int?, movie: Boolean?): TrackerAnswer = try {
        TrackerAnswer(tmdbTrailer(title, year, movie))
    } catch (t: LookupUnreachable) {
        TrackerAnswer(null, unreachable = true)
    }

    /**
     * TMDB's own trailer, ranked the way he asked: an official Trailer, then a Trailer, then a
     * Teaser, official first inside each.
     *
     * The show is found by name and, when the page knows it, by year, so the trailer of a remake is
     * not what plays. Both kinds are searched: TMDB files an anime season as a tv entry and a film
     * as a movie entry.
     */
    private suspend fun tmdbTrailer(title: String, year: Int?, movie: Boolean?): String? {
        val key = com.lagradost.cloudstream3.BuildConfig.TMDB_KEY
        if (key.isBlank() || key == "null") return null
        // The page's own kind, and only that kind when the page knows it: a film whose title also
        // matches a TV show used to play the TV show's trailer, because tv was always asked first.
        val kinds = when (movie) {
            true -> listOf("movie")
            false -> listOf("tv")
            null -> listOf("tv", "movie")
        }
        for (kind in kinds) {
            val id = tmdbId(title, year, kind, key) ?: continue
            val videos = tmdbGet("/$kind/$id/videos", key) ?: continue
            val results = videos.optJSONArray("results") ?: continue
            var best: Pair<Int, String>? = null
            for (index in 0 until results.length()) {
                val video = results.optJSONObject(index) ?: continue
                if (!video.optString("site").equals("YouTube", ignoreCase = true)) continue
                val rank = tmdbRank(video.optString("type"), video.optBoolean("official"))
                    ?: continue
                val videoKey = video.optString("key")
                if (videoKey.length != 11) continue
                if (best == null || rank < best.first) best = rank to videoKey
            }
            best?.let { return "https://www.youtube.com/watch?v=${it.second}" }
        }
        return null
    }

    /**
     * His ranking of TMDB's own videos: an official Trailer first, then a Trailer, then an official
     * Teaser, then a Teaser. Anything else TMDB lists - a featurette, a clip, a behind-the-scenes -
     * is not a trailer and is never chosen.
     */
    internal fun tmdbRank(type: String, official: Boolean): Int? = when (type.lowercase()) {
        "trailer" -> if (official) 0 else 1
        "teaser" -> if (official) 2 else 3
        else -> null
    }

    /**
     * The TMDB id whose own name is this title, and whose year matches when the page knows one.
     *
     * Nothing is guessed here: the same name on a remake is a different show, and its trailer is the
     * wrong video. With the year known, an exact year wins; a lone same-name result is taken, and so
     * is a lone one within a year, because a page and a tracker can disagree by one at a new year.
     * With no year at all only a single same-name result is accepted. Anything else falls through to
     * the search page rather than playing a stranger's trailer.
     */
    private suspend fun tmdbId(title: String, year: Int?, kind: String, key: String): Int? {
        val body = tmdbGet(
            "/search/$kind",
            key,
            mapOf("query" to title, "language" to "en-US", "include_adult" to "false"),
        ) ?: return null
        val results = body.optJSONArray("results") ?: return null
        val wanted = title.lowercase().trim()
        val sameName = mutableListOf<Pair<Int, Int?>>()
        for (index in 0 until results.length()) {
            val entry = results.optJSONObject(index) ?: continue
            val id = entry.optInt("id", 0)
            if (id == 0) continue
            // Both of TMDB's names are the title: a page in Arabic asks with the Arabic name, and
            // TMDB answers with the English one and files the Arabic one as original_name. Comparing
            // only the English field matched nothing for every Arabic page, the chain fell through
            // to a search page, and what he got was not a trailer at all. «عالم افتراضي» is exactly
            // this case: TMDB calls it "Virtual World" and its original name is the query.
            val names = listOf(
                entry.optString("name"),
                entry.optString("title"),
                entry.optString("original_name"),
                entry.optString("original_title"),
            ).map { it.lowercase().trim() }.filter { it.isNotEmpty() }
            if (names.none { it == wanted }) continue
            val date = entry.optString("first_air_date")
                .ifBlank { entry.optString("release_date") }
            sameName += id to date.take(4).toIntOrNull()
        }
        if (sameName.isEmpty()) return null
        if (year == null) return sameName.singleOrNull()?.first
        sameName.firstOrNull { it.second == year }?.let { return it.first }
        // One year either way, and nothing else: a 2024 reboot whose only TMDB entry is the 1995
        // original is a different show, and its trailer is exactly the wrong video.
        return sameName.singleOrNull { candidate ->
            candidate.second != null && kotlin.math.abs((candidate.second ?: 0) - year) <= 1
        }?.first
    }

    private suspend fun tmdbGet(
        path: String,
        key: String,
        params: Map<String, String> = emptyMap(),
    ): org.json.JSONObject? = withContext(Dispatchers.IO) {
        try {
            val body = app.get(
                "$TMDB_API$path",
                params = params + mapOf("api_key" to key),
            ).text
            org.json.JSONObject(body)
        } catch (t: Throwable) {
            // Told apart from "nothing found": a tracker that could not be reached leaves the chain
            // with nothing but a search page, and that is what has to be reported to the page.
            throw LookupUnreachable(t.message ?: "no network")
        }
    }

    private fun searchPage(title: String, source: String, year: Int?): String {
        // The year narrows the search page too, so the remake is not the first row.
        val withYear = if (year == null) title else "$title $year"
        val query = URLEncoder.encode(withYear, "UTF-8")
        return when (source) {
            SOURCE_ANILIST -> "https://anilist.co/search/anime?search=$query"
            else -> "https://www.youtube.com/results?search_query=$query%20trailer"
        }
    }

    /** YouTube's own search, taking the first video it lists for "<title> trailer". */
    private suspend fun youtubeTrailer(title: String, year: Int?): String? {
        val text = withContext(Dispatchers.IO) {
            try {
                app.get(
                    "https://www.youtube.com/results",
                    params = mapOf("search_query" to "$title trailer")
                ).text
            } catch (t: Throwable) {
                // With no network this used to fall through to the search page, which cannot load
                // either: the sheet opened at 62 percent on the browser's own error page and said
                // nothing at all. The page is told the lookup never reached the source instead.
                throw LookupUnreachable(t.message ?: "no network")
            }
        } ?: return null
        // The first hit is not necessarily the show: a search for a common title returns clips,
        // reactions and other shows. The id is only taken when the text around it carries the
        // whole title, not one word of it ("piece" was enough for One Piece).
        val words = title.lowercase().trim().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        val id = Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"")
            .findAll(text)
            .firstOrNull { match ->
                val window = text.substring(
                    match.range.first,
                    (match.range.first + 400).coerceAtMost(text.length)
                ).lowercase()
                // The whole title, not one word of it. The year is not required: YouTube's
                // payload carries "3 years ago", not the year, so demanding it made almost every
                // lookup fail and land on a search page.
                words.all { window.contains(it) }
            }
            ?.groupValues
            ?.getOrNull(1)
            ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /** AniList's own trailer for the title, when it has one and it is on YouTube. */
    private suspend fun anilistTrailer(title: String, year: Int?): String? {
        val query = "query (\$search: String) { Media(search: \$search, type: ANIME) " +
                "{ title { romaji english } seasonYear trailer { id site } } }"
        val text = withContext(Dispatchers.IO) {
            try {
                // AniList refuses its own GraphQL endpoint on GET, so the query is posted.
                app.post(
                    ANILIST,
                    json = mapOf(
                        "query" to query,
                        "variables" to mapOf("search" to title.replace("\"", ""))
                    )
                ).text
            } catch (t: Throwable) {
                throw LookupUnreachable(t.message ?: "no network")
            }
        } ?: return null
        val parsed = try {
            parseJson<AniTrailerResponse>(text)
        } catch (t: Throwable) {
            return null
        }
        val media = parsed?.data?.media ?: return null
        // Whatever ranks first is not necessarily the show: the title and the year are checked
        // before its trailer is taken.
        val names = listOfNotNull(media.title?.romaji, media.title?.english)
            .map { it.lowercase().trim() }
        if (names.isEmpty() || names.none { it == title.lowercase().trim() }) return null
        if (year != null && media.seasonYear != null && media.seasonYear != year) return null
        val trailer = media.trailer ?: return null
        return if (trailer.site.equals("youtube", ignoreCase = true)) {
            "https://www.youtube.com/watch?v=${trailer.id}"
        } else null
    }

    /**
     * The sheet: the player at a fixed height, opened expanded, closed by dragging down or by the
     * sheet's own dismissal. A trailer plays by its video id; anything else (a search page) loads
     * as it is, so he can pick a video there.
     */
    /**
     * The identity YouTube accepts: the application id written as an https origin, lower case.
     *
     * In one place because the sheet and the page's own player must send the same thing; two
     * copies of this string is how one of them ends up back on android-app:// and refuses again.
     */
    fun identity(context: Context): String = "https://" + context.packageName.lowercase()

    /**
     * True for YouTube's own results page, which is what a lookup resolves to when no tracker has a
     * trailer for the title.
     */
    fun isYoutubeSearch(url: String): Boolean =
        url.contains("youtube.com/results") || url.contains("m.youtube.com/results")

    /** The embed URL for a YouTube link, or null when the link is not a YouTube video id. */
    fun embedUrl(url: String): String? {
        val id = youtubeId(url) ?: return null
        // The control bar is asked for by name rather than left to the default: his report is that
        // inside the trailer he could not play, pause or seek. `controls=1` is the player's own bar
        // with its play button and its scrubber, and `fs=0` keeps YouTube's fullscreen button out of
        // a WebView that has nowhere to go fullscreen.
        return "https://www.youtube.com/embed/$id" +
                "?autoplay=1&playsinline=1&controls=1&rel=0&modestbranding=1&fs=0&iv_load_policy=3"
    }

    fun showPlayer(context: Context, url: String) {
        // One popup: a second tap must not stack a second WebView behind the first.
        dismissCurrent()
        val videoId = youtubeId(url)
        val target = embedUrl(url) ?: url
        // YouTube refuses an embed that cannot say who is embedding it: error 153, which it added
        // in July 2025. What it accepts is the app's own id written as an https origin -
        // https://<applicationId>, lower case - and nothing else: android-app://<package>, which
        // this used to send, is a valid Android identity but not a valid Referer for YouTube, so
        // every trailer answered 153. See YouTube's API Client Identity rules and the WebView
        // answers to error 153: the Referer is https:// plus the application id, and for a page
        // loaded from a string the same value is the base URL.
        val identity = identity(context)

        val density = context.resources.displayMetrics.density
        val screenHeight = context.resources.displayMetrics.heightPixels
        val web = WebView(context)
        // The sheet is wrap_content, so a zero-height WebView measures from content it does not
        // have yet and the popup can open looking like a strip. This is its floor.
        web.minimumHeight = (density * 220).toInt()
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        // A WebView with no chrome client does not play video at all: the page's own player in the
        // result page has one for exactly this reason, and the sheet's WebView did not. Without it
        // the embed could come up with no working player, which is the "I cannot play, pause or
        // seek in the trailer" he reported.
        web.webChromeClient = android.webkit.WebChromeClient()
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // A fixed player height, not a weight: the sheet measures wrap_content, and a zero-height
        // WebView measures as nothing before its document has loaded, which is what made the
        // popup open looking like a strip.
        // The size he last chose, in dp so a change of density or a rotation keeps the same shape.
        val sizePrefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (density * 260).toInt()
        )
        // His words: "small resizable popup inside the app". The handle below is the resize, and
        // the player starts at the size he left it at rather than always at 260dp.
        val handle = android.view.View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x66FFFFFF)
                cornerRadius = 3 * density
            }
        }
        content.addView(
            handle,
            LinearLayout.LayoutParams((44 * density).toInt(), (5 * density).toInt()).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = (6 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
        )
        content.addView(web, params)

        /**
         * The page the sheet shows when the embed refuses, or when there was no video id at all,
         * is a page he has to read and tap in, so it gets most of the screen rather than 260dp.
         */
        // True once the sheet has grown for a page he has to read. From then on the height follows
        // the screen: MainActivity handles orientation in configChanges, so a rotation recreates
        // nothing and a height worked out once at creation stayed at the portrait size - about
        // 1488px of content inside a 1080px window, with the escape rows below it.
        var tallPage = videoId == null
        fun applyHeight() {
            val metrics = context.resources.displayMetrics
            params.height = if (tallPage) {
                (metrics.heightPixels * 0.62f).toInt()
            } else {
                // His last drag, or the old fixed height the first time.
                (metrics.density * sizePrefs.getInt(KEY_HEIGHT_DP, 260)).toInt()
            }
            web.layoutParams = params
            web.requestLayout()
        }

        // Applied once here, so a normal trailer opens at the size he last dragged it to instead of
        // always at the fixed 260dp.
        applyHeight()

        fun useMostOfTheScreen() {
            tallPage = true
            applyHeight()
        }

        // An embed that refuses answers with its own error page inside the player: 200, no error
        // callback, and nothing he can use, with no way out because the escape row is gone by
        // design. One fallback, in the app: the plain watch page in the same WebView.
        val watchUrl = if (videoId != null) "https://www.youtube.com/watch?v=$videoId" else null
        // The last resort, and the one he allowed: when the embed and the watch page both refuse,
        // the sheet offers YouTube itself rather than leaving him on a dead player with nothing but
        // the way out. It is a row he taps, never an automatic hand-off.
        val openInYouTube = TextView(context).apply {
            text = context.getString(R.string.trailer_open_in_youtube)
            textSize = 15f
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener {
                // A sheet opened on a search page has no video id of its own; the page that
                // refused is the video he tapped, so that is what the row opens.
                val next = watchUrl ?: web.url?.takeIf {
                    it.startsWith("https://www.youtube.com/") || it.startsWith("https://m.youtube.com/")
                } ?: return@setOnClickListener
                runCatching {
                    context.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(next)
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        content.addView(openInYouTube)

        // A sheet showing a source's own search page has no watch page behind it, so a page that
        // fails to load left him on Chromium's own error with no message and no way back. This
        // says it did not load and takes a tap to try again.
        var paused = false
        var pendingAsk = -1
        val loadFailed = TextView(context).apply {
            text = context.getString(R.string.trailer_offline)
            textSize = 15f
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener {
                visibility = View.GONE
                paused = false
                runCatching { web.loadUrl(target, mapOf("Referer" to identity)) }
            }
        }
        content.addView(loadFailed)

        var fellBack = false

        /** Both in-app pages refused: offer the one way out that he allowed. */
        fun showExternalFallback() {
            if (openInYouTube.visibility == View.VISIBLE) return
            openInYouTube.visibility = View.VISIBLE
        }

        fun showLoadFailed() {
            loadFailed.visibility = View.VISIBLE
        }

        fun fallBack() {
            val next = watchUrl ?: return
            if (fellBack) {
                // A second fallback has nowhere left to go: the watch page loaded and refused too.
                showExternalFallback()
                return
            }
            fellBack = true
            useMostOfTheScreen()
            runCatching { web.loadUrl(next, mapOf("Referer" to identity)) }
        }

        /**
         * Asks the page what it is showing, and moves the chain on.
         *
         * A refused embed is a 200, so nothing reports it: the page has to be asked. A real player
         * is a video element that has data; a refusal is the player's own error text. The old check
         * looked for a .ytp-error element, which YouTube no longer renders at all - a live page
         * shows "Error code: 153" and no such element - so it never matched and the fallback never
         * ran. One shot at onPageFinished is also too early for a working embed, so it is asked a
         * few times.
         *
         * Both error codes are matched, 152 for a video that is gone and 153 for a refused embed,
         * plus the words a disabled, removed or age-gated video shows, because the page's own text
         * is the only signal either way. A page that shows no player and none of these words is
         * asked again for a few seconds and then falls back as well.
         *
         * The chain keeps running after the fallback, because the watch page can load and still
         * refuse - which is the case the Open-in-YouTube row exists for.
         */
        fun ask(attempt: Int) {
            // A dismissed sheet detaches the WebView; asking it anything after that is asking a
            // view that is on its way out.
            if (web.parent == null) return
            if (paused) {
                // Asked again when he comes back instead of being left half-answered.
                pendingAsk = attempt
                return
            }
            web.evaluateJavascript(
                "(function(){" +
                    "var t=(document.body&&document.body.innerText)||'';" +
                    "if(t.indexOf('Error 152')>=0||t.indexOf('Error code: 152')>=0" +
                    "||t.indexOf('Error 153')>=0||t.indexOf('Error code: 153')>=0" +
                    "||t.indexOf('Video player configuration error')>=0" +
                    "||t.indexOf('This video is unavailable')>=0" +
                    "||t.indexOf('Video unavailable')>=0" +
                    "||t.indexOf('Playback on other websites has been disabled')>=0" +
                    "||t.indexOf('Sign in to confirm your age')>=0" +
                    // The player speaks his language: on an Arabic phone the same refusal reads
                    // «خطأ في إعدادات مشغل الفيديو», and matching only the English words meant the
                    // fallback never ran on his own screen.
                    "||t.indexOf('\u062e\u0637\u0623 \u0641\u064a \u0625\u0639\u062f\u0627\u062f\u0627\u062a \u0645\u0634\u063a\u0644 \u0627\u0644\u0641\u064a\u062f\u064a\u0648')>=0" +
                    "||t.indexOf('\u0627\u0644\u0641\u064a\u062f\u064a\u0648 \u063a\u064a\u0631 \u0645\u062a\u0627\u062d')>=0" +
                    "||document.querySelector('.ytp-error')!==null)return 'refused';" +
                    "var v=document.querySelector('video.html5-main-video');" +
                    "if(v)return v.readyState>0?'ok':'player';" +
                    "return 'none';})()"
            ) { result ->
                // The sheet can be dismissed while this callback is in flight, and the answer would
                // then resize and load a destroyed view.
                if (web.parent == null) return@evaluateJavascript
                val answer = result.orEmpty()
                when {
                    answer.contains("refused") -> when {
                        // No watch page of our own to fall back to - he is on a search page - so
                        // the row offers the page that refused, which is the video he tapped.
                        watchUrl == null -> showExternalFallback()
                        fellBack -> showExternalFallback()
                        else -> fallBack()
                    }
                    answer.contains("ok") -> Unit
                    // A player that has not started is left alone for a while, because a slow embed
                    // is still the embed. After the last try it falls back like every other answer:
                    // this was the one branch that stayed stuck.
                    answer.contains("player") -> if (attempt < 12) {
                        web.postDelayed({ ask(attempt + 1) }, 800)
                    } else {
                        fallBack()
                    }
                    attempt < 8 -> web.postDelayed({ ask(attempt + 1) }, 800)
                    else -> fallBack()
                }
            }
        }

        web.webViewClient = object : WebViewClient() {
            /**
             * The popup is the whole point: one press on the button opens it here. YouTube's
             * player tries to hand itself to the YouTube app through an intent URL, and that is
             * what took him out of the app. The hand-off is refused; nothing in this sheet leaves
             * the app on its own.
             */
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: android.webkit.WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                val staysInside = url.startsWith("http://", true) || url.startsWith("https://", true)
                return !staysInside
            }

            override fun onReceivedError(
                view: WebView,
                request: android.webkit.WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                if (!request.isForMainFrame) return
                // A callback arriving after the sheet is gone has nothing to act on.
                if (web.parent == null) return
                // No watch page behind this sheet - a source's own search page - so there is
                // nothing to fall back to: say it did not load instead.
                if (watchUrl == null) {
                    showLoadFailed()
                    return
                }
                // The watch page failing too is the end of the in-app road, not another fallback.
                if (fellBack) showExternalFallback() else fallBack()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                // Asked on every page, including a source's own search page: a video he taps there
                // loads in this same WebView, and a watch page that refuses has to reach the way
                // out like any other.
                ask(0)
            }

            /**
             * minSdk is 23, so on Android 6 this deprecated overload is the one that runs: without
             * it an intent:// link in the sheet would take him out of the app.
             */
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
                val target = url.orEmpty()
                val staysInside = target.startsWith("http://", true) || target.startsWith("https://", true)
                return !staysInside
            }
        }

        // A trailer kept its audio going while he was in another app, and the retry chain kept
        // running too, so the sheet could swap itself to the watch page and grow behind his back.
        val lifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onPause(owner: androidx.lifecycle.LifecycleOwner) {
                paused = true
                // onPause and pauseTimers do not stop an HTML5 media element, so a trailer kept
                // talking in another app. The element itself is paused. Coming back does not resume
                // it: restarting playback behind his back is worse than one tap on play.
                runCatching {
                    web.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');" +
                            "if(v&&!v.paused){v.pause();}})()",
                        null
                    )
                }
                runCatching { web.onPause() }
                runCatching { web.pauseTimers() }
            }

            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                paused = false
                runCatching { web.resumeTimers() }
                runCatching { web.onResume() }
                val next = pendingAsk
                pendingAsk = -1
                if (next >= 0 && videoId != null) ask(next)
            }
        }
        lifecycle?.addObserver(observer)

        // A component callback is what an activity with configChanges in its manifest still
        // receives, so this is the rotation hook.
        val configWatcher = object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                runCatching { applyHeight() }
            }

            override fun onLowMemory() = Unit
        }
        runCatching { context.registerComponentCallbacks(configWatcher) }

        if (videoId == null) useMostOfTheScreen()
        web.loadUrl(target, mapOf("Referer" to identity))

        // The content scrolls. A tall page, or a large font scale, must never put the escape rows
        // below the window with no way to reach them.
        val scroller = android.widget.ScrollView(context).apply {
            isFillViewport = true
            addView(content)
        }
        // The handle drags the player's height. While it does, the sheet itself must not read the
        // same gesture as a dismissal, so its own dragging is off for the length of the drag.
        var downRawY = 0f
        var startHeight = params.height
        var behavior: com.google.android.material.bottomsheet.BottomSheetBehavior<*>? = null
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    startHeight = params.height
                    behavior?.isDraggable = false
                    // The gesture is the handle's, not the scroller's: without this the ScrollView
                    // takes the drag and the player never resizes.
                    handle.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val min = (density * MIN_HEIGHT_DP).toInt()
                    val max = (screenHeight * MAX_HEIGHT_FRACTION).toInt()
                    params.height = (startHeight + (downRawY - event.rawY))
                        .toInt()
                        .coerceIn(min, max)
                    web.layoutParams = params
                    web.requestLayout()
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    behavior?.isDraggable = true
                    handle.parent?.requestDisallowInterceptTouchEvent(false)
                    // Remembered in dp: the next opening is the size he left it at, on any screen.
                    sizePrefs.edit()
                        .putInt(KEY_HEIGHT_DP, (params.height / density).toInt())
                        .apply()
                    true
                }
                else -> true
            }
        }

        val sheet = BottomSheetDialog(context)
        sheet.setContentView(scroller)
        behavior = sheet.behavior
        // Opened expanded, and there is no collapsed resting state: a drag down closes it instead
        // of landing him back in the strip he asked to be rid of.
        sheet.behavior.peekHeight = (screenHeight * 0.35).toInt()
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnDismissListener {
            lifecycle?.removeObserver(observer)
            runCatching { context.unregisterComponentCallbacks(configWatcher) }
            // pauseTimers is process-wide and sticky: a sheet dismissed while the app was paused
            // left every WebView in this process with frozen timers, and the Cloudflare window
            // then sat on a page whose script never ran.
            if (paused) runCatching { web.resumeTimers() }
            // A load in flight when the view is destroyed is a known WebView crash source.
            runCatching { web.stopLoading() }
            // Detached before it is destroyed: a WebView destroyed while still in a hierarchy
            // leaves its window behind.
            runCatching { (web.parent as? android.view.ViewGroup)?.removeView(web) }
            runCatching { web.destroy() }
            if (current === sheet) current = null
        }
        current = sheet
        try {
            sheet.show()
        } catch (t: Throwable) {
            current = null
            // The dismiss listener never runs on this path, so the observer and the config
            // callbacks would outlive the sheet for the life of the process.
            runCatching { lifecycle?.removeObserver(observer) }
            runCatching { context.unregisterComponentCallbacks(configWatcher) }
            runCatching { web.stopLoading() }
            runCatching { (web.parent as? android.view.ViewGroup)?.removeView(web) }
            runCatching { web.destroy() }
            throw t
        }
    }

    fun youtubeId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val markers = listOf("v=", "youtu.be/", "/embed/", "/shorts/", "/v/")
        markers.forEach { marker ->
            val at = url.indexOf(marker)
            if (at >= 0) {
                val rest = url.substring(at + marker.length)
                val id = rest.takeWhile { it.isLetterOrDigit() || it == '_' || it == '-' }
                // A YouTube id is 11 characters; a shorter match is a word, not an id.
                if (id.length == 11) return id
            }
        }
        return null
    }

    /**
     * What a row of the picker asks for: a source to look the trailer up on, or a page to open.
     *
     * One shape for every row, so a row can never do its own thing behind the page's back: the
     * entry-only rows used to call showPlayer themselves with a captured context, which could open
     * a WebView on a page that had already gone and could throw where nothing caught it.
     */
    data class TrailerPick(val source: String? = null, val url: String? = null)

    /**
     * Long-press: which source looks the trailer up. The two that can produce a trailer are
     * selectable and the current one is marked; the rest open that site's own search page.
     *
     * The dialog is handed back so the page that opened it can dismiss it with the view. Null means
     * no picker was opened, and the caller must not wait on one.
     */
    fun showSources(
        context: Context,
        title: String = "",
        onPicked: (TrailerPick) -> Unit,
    ): AlertDialog? {
        val current = currentSource()
        val dialog = runCatching {
            AlertDialog.Builder(context)
                .setTitle(R.string.trailer_sources_title)
                .setNegativeButton(R.string.cancel, null)
                .create()
        }.getOrNull() ?: return null

        val density = context.resources.displayMetrics.density
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Scaled like everything else here: raw pixels were half a centimetre on one screen
            // and a hairline on another.
            setPadding(
                (16 * density).toInt(),
                (8 * density).toInt(),
                (16 * density).toInt(),
                (8 * density).toInt()
            )
        }
        val scroll = ScrollView(context).apply { addView(rows) }
        dialog.setView(scroll)

        playableSources.forEach { (source, nameRes) ->
            addRow(
                context, rows,
                context.getString(nameRes),
                if (source == current) context.getString(R.string.trailer_source_current)
                else context.getString(R.string.trailer_ready)
            ) {
                // The choice comes first: dismiss runs the dismiss listener synchronously, and the
                // page's listener cleared its busy flag while the choice was still unknown - which
                // left the page free for the whole length of the lookup it had just started, so a
                // second pick could replace the source he had just chosen.
                onPicked(TrailerPick(source = source))
                dialog.dismiss()
            }
        }

        entryOnlySources.forEach { (nameRes, base) ->
            addRow(
                context, rows,
                context.getString(nameRes),
                context.getString(R.string.trailer_search_page)
            ) {
                onPicked(TrailerPick(url = base + android.net.Uri.encode(title)))
                dialog.dismiss()
            }
        }

        return runCatching { dialog.show(); dialog }.getOrNull()
    }

    private fun rowText(name: String, status: String) = "$name · $status"

    private fun addRow(
        context: Context,
        parent: LinearLayout,
        name: String,
        status: String,
        onClick: () -> Unit,
    ): TextView {
        val density = context.resources.displayMetrics.density
        val row = TextView(context)
        row.text = rowText(name, status)
        row.textSize = 14f
        row.gravity = Gravity.START
        // The whole row is the target, not only the letters in it.
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        row.setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
        row.setOnClickListener { onClick() }
        parent.addView(row)
        return row
    }
}

@Serializable
private data class AniTrailerResponse(
    @SerialName("data") val data: AniTrailerData? = null,
)

@Serializable
private data class AniTrailerData(
    @SerialName("Media") val media: AniTrailerMedia? = null,
)

@Serializable
private data class AniTrailerMedia(
    @SerialName("title") val title: AniTrailerTitle? = null,
    @SerialName("seasonYear") val seasonYear: Int? = null,
    @SerialName("trailer") val trailer: AniTrailer? = null,
)

@Serializable
private data class AniTrailerTitle(
    @SerialName("romaji") val romaji: String? = null,
    @SerialName("english") val english: String? = null,
)

@Serializable
private data class AniTrailer(
    @SerialName("id") val id: String? = null,
    @SerialName("site") val site: String? = null,
)
