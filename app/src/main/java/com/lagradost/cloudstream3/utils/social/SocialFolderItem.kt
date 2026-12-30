package com.lagradost.cloudstream3.utils.social

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.syncproviders.SyncAPI

/**
 * Item 19: the folder card he asked for inside the library list, under the watch list.
 *
 * It is a normal library card so it sits in the same grid, and its click opens the social folder
 * screen instead of a series page.
 */
object SocialFolderItem {
    const val URL = "social://folder"

    /**
     * The folder's own id, so its card carries the same numbers as every other card.
     *
     * Without one the badge keys on a null id and the folder showed neither a count nor how many
     * videos it holds, which is half of what he asked the folder card to show.
     */
    val FOLDER_ID: Int = URL.hashCode()

    /**
     * Its poster: the folder's own artwork, as a resource URL the image loader accepts.
     *
     * It used to be the app's 24dp folder glyph scaled up to a card, which read as a placeholder
     * and said nothing about what the card opens. This is drawn as a poster - a folder with a video
     * going into it - so it reads the same in the watch list, the library and search.
     */
    fun posterUrl(packageName: String): String =
        "android.resource://" + packageName + "/" + com.lagradost.cloudstream3.R.drawable.social_folder_poster

    fun card(name: String, poster: String? = null): SyncAPI.LibraryItem = SyncAPI.LibraryItem(
        name = name,
        url = URL,
        syncId = URL,
        episodesCompleted = null,
        episodesTotal = null,
        personalRating = null,
        lastUpdatedUnixTime = null,
        apiName = "social",
        type = TvType.Movie,
        posterUrl = poster,
        posterHeaders = null,
        quality = null,
        releaseDate = null,
        id = FOLDER_ID,
    )

    /**
     * The same folder as a row card, for the home watch list.
     *
     * Home's rows are [SearchResponse]s, not library items, so it needs the other shape. The
     * constructor is the deprecated one every response class keeps; the app's own code suppresses
     * the same warning to build a response by hand.
     */
    @Suppress("DEPRECATION_ERROR")
    fun searchCard(name: String, poster: String? = null): SearchResponse = MovieSearchResponse(
        name = name,
        url = URL,
        apiName = "social",
        type = TvType.Movie,
        posterUrl = poster,
        id = FOLDER_ID,
    )

    /**
     * Whether he took the folder out of continue-watching with a long-press.
     *
     * Stored as a plain "1" rather than a boolean: the key store is read as strings everywhere else
     * in the app, and a type the store does not know would come back null and silently bring the
     * card back.
     */
    private const val HIDDEN_IN_ROW_KEY = "social_folder_hidden_in_row"

    fun isHiddenFromRow(): Boolean = getKey<String>(HIDDEN_IN_ROW_KEY) == "1"

    fun setHiddenFromRow(hidden: Boolean) {
        setKey(HIDDEN_IN_ROW_KEY, if (hidden) "1" else "")
    }

    fun isFolder(url: String?): Boolean = url == URL
}
