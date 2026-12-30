package com.lagradost.cloudstream3.ui.result

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

/**
 * What the episode list shows: watched episodes hidden, episode images hidden, episode description
 * hidden. The three switches are his, they are remembered, and they are the only state here.
 */
object EpisodeViewOptions {
    private const val FOLDER = "episode_view_options"
    private const val HIDE_WATCHED = "hide_watched"
    private const val HIDE_IMAGES = "hide_images"
    private const val HIDE_DESCRIPTION = "hide_description"

    var hideWatched: Boolean = false
        private set
    var hideImages: Boolean = false
        private set
    var hideDescription: Boolean = false
        private set

    /** True when at least one switch is on, which is what the button shows at a glance. */
    val anyOn: Boolean
        get() = hideWatched || hideImages || hideDescription

    fun load() {
        hideWatched = getKey(FOLDER, HIDE_WATCHED) ?: false
        hideImages = getKey(FOLDER, HIDE_IMAGES) ?: false
        hideDescription = getKey(FOLDER, HIDE_DESCRIPTION) ?: false
    }

    fun save(hideWatched: Boolean, hideImages: Boolean, hideDescription: Boolean) {
        this.hideWatched = hideWatched
        this.hideImages = hideImages
        this.hideDescription = hideDescription
        setKey(FOLDER, HIDE_WATCHED, hideWatched)
        setKey(FOLDER, HIDE_IMAGES, hideImages)
        setKey(FOLDER, HIDE_DESCRIPTION, hideDescription)
        // The posters count differently once this is on or off, and a poster already on screen
        // would otherwise keep the old number until it was rebound.
        com.lagradost.cloudstream3.utils.SeriesStats.refreshPosters()
    }
}
