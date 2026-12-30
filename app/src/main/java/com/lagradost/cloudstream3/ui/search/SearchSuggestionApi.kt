package com.lagradost.cloudstream3.ui.search

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.nicehttp.NiceResponse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * API for fetching search suggestions from external sources.
 * Uses TheMovieDB API to provide movie/show/anime related suggestions.
 */
object SearchSuggestionApi {
    private const val TMDB_API_URL = "https://api.themoviedb.org/3/search/multi"

    /**
     * What a suggestion fetch produced: the suggestions, and whether TMDB refused the app at all.
     * An empty list and a service the app was not allowed to ask are different things, and they
     * must not look the same to him.
     */
    data class Suggestions(val items: List<String>, val unavailable: Boolean = false)

    /** True when the build has a TMDB key to ask with at all. */
    fun isAvailable(): Boolean =
        BuildConfig.TMDB_KEY.isNotBlank() && BuildConfig.TMDB_KEY != "null"
    
    @Serializable
    data class TmdbSearchResult(
        @JsonProperty("results") @SerialName("results") val results: List<TmdbSearchItem>?,
    )
    
    @Serializable
    data class TmdbSearchItem(
        @JsonProperty("media_type") @SerialName("media_type") val mediaType: String?,
        @JsonProperty("title") @SerialName("title") val title: String?,
        @JsonProperty("name") @SerialName("name") val name: String?,
        @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String?,
        @JsonProperty("original_name") @SerialName("original_name") val originalName: String?,
    )
    
    /**
     * Fetches search suggestions from TheMovieDB multi search API.
     * Returns suggestions for movies, TV series, and anime.
     * 
     * @param query The search query to get suggestions for
     * @return List of suggestion strings, empty list on failure
     */
    suspend fun getSuggestions(query: String, language: String? = null): Suggestions {
        if (query.isBlank() || query.length < 2) return Suggestions(emptyList())
        // No key to ask with: said out loud rather than drawn as "nothing to suggest".
        if (!isAvailable()) return Suggestions(emptyList(), unavailable = true)

        return try {
            val response = app.get(
                TMDB_API_URL,
                params = mapOf(
                    "api_key" to BuildConfig.TMDB_KEY,
                    "query" to query,
                    // The app's own language: this used to be hardcoded to en-US, so an Arabic
                    // query came back with English titles or none at all.
                    "language" to (language?.takeIf { it.isNotBlank() } ?: "en-US")
                ),
                cacheTime = 60 * 24  // Cache for 1 day (cacheUnit default is Minutes)
            )
            
            // The HTTP layer hands back the body of a refused key or a rate limit rather than
            // throwing, so the status is read here: "TMDB would not answer" is not "nothing to
            // suggest", and the suggestion list says which it is.
            if (response.code == 401 || response.code == 403 || response.code == 429) {
                Suggestions(emptyList(), unavailable = true)
            } else {
                Suggestions(parseSuggestions(response))
            }
        } catch (e: Exception) {
            logError(e)
            Suggestions(emptyList())
        }
    }
    
    /**
     * Whether a suggestion is written in the same script as what he typed. Tapping a suggestion
     * replaces the query, and replacing Arabic with a Latin title sends the Arabic sites looking
     * for an English name, so a suggestion in another script must not replace his text.
     */
    fun isSameScript(typed: String, suggestion: String): Boolean {
        val typedHasNonLatin = typed.any { it.isLetter() && !it.isLatin() }
        val suggestionHasNonLatin = suggestion.any { it.isLetter() && !it.isLatin() }
        if (!typed.any { it.isLetter() } || !suggestion.any { it.isLetter() }) return true
        return typedHasNonLatin == suggestionHasNonLatin
    }

    private fun Char.isLatin(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' ||
                this in '\u00C0'..'\u024F' || this in '\u1E00'..'\u1EFF'

    /**
     * Parses the TMDB search response and extracts movie/TV show titles.
     * Filters to only include movies, TV shows, and anime.
     */
    private suspend fun parseSuggestions(response: NiceResponse): List<String> {
        return try {
            val parsed = response.parsed<TmdbSearchResult>()
            parsed.results
                ?.filter { it.mediaType == "movie" || it.mediaType == "tv" }
                ?.mapNotNull { it.title ?: it.name }
                ?.distinct()
                ?.take(10)
                ?: emptyList()
        } catch (e: Exception) {
            logError(e)
            emptyList()
        }
    }
}
