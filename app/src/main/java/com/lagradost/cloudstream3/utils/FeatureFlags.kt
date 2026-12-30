package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

/**
 * One switch per change we made, so every one of them can be turned off again from
 * Settings -> Features. Everything is on until he turns it off, and the choice is remembered.
 *
 * The keys are the ones the Features screen writes and the features themselves read.
 */
object FeatureFlags {
    private const val FOLDER = "feature_flags"

    const val FOLLOW = "follow"
    const val GOLD_BAR = "gold_bar"
    const val TRACKING = "tracking"
    const val TRAILER = "trailer"
    const val EPISODE_ORDER = "episode_order"
    const val PLAYER_BUFFER = "player_buffer"
    /** The master switch: off means no cookie jar, no agent rewrite, no solving at all. */
    const val CLOUDFLARE_CHECK = "cloudflare_check"
    /** Whether the pass runs when the app opens, kept separate from the feature itself. */
    const val CLOUDFLARE_ON_OPEN = "cloudflare_on_open"
    /** Whether a site that needs a check adds itself, unless he removed it by hand. */
    const val CLOUDFLARE_AUTO_ADD = "cloudflare_auto_add"
    const val POSTER_UNWATCHED = "poster_unwatched"
    const val POSTER_DOWNLOADED = "poster_downloaded"
    const val POSTER_QUALITY = "poster_quality"

    // Today's features, each one with a switch that actually gates it.
    const val BLACKOUT = "blackout"
    const val SUBTITLE_PAIR = "subtitle_pair"
    const val NEW_EPISODES = "new_episodes"
    const val SERVER_FILTER = "server_filter"
    const val CAST_BATCH = "cast_batch"
    const val SOCIAL_DOWNLOAD = "social_download"
    const val PLAYER_NO_LABELS = "player_no_labels"
    /** The display-size slider: off means the app runs at the device's own density. */
    const val DENSITY_SCALE = "density_scale"

    // The player and screen changes that had no switch of their own.
    /** The chip that jumps past the intro, with the length he set. */
    const val SKIP_INTRO_CHIP = "skip_intro_chip"
    /** The watched-point marker on the bar, and marking an episode watched at that point. */
    const val WATCH_POINT = "watch_point"
    /** Asking each link for its size so the list can show it. */
    const val EPISODE_SIZES = "episode_sizes"
    /** Playing a downloaded file instead of streaming the same episode again. */
    const val DOWNLOADED_PLAYBACK = "downloaded_playback"
    /** The DLNA remote screen that plays on a TV. */
    const val DLNA_REMOTE = "dlna_remote"
    /** The screen that lists what moved in the library. */
    const val UPDATES_SCREEN = "updates_screen"
    /** The library's display sheet: columns, list mode, the count line and the continue button. */
    const val LIBRARY_DISPLAY_SHEET = "library_display_sheet"
    /** The app's own browser; off hands the link back to the phone's browser. */
    const val IN_APP_BROWSER = "in_app_browser"

    // Read on every request from OkHttp's threads while the settings screen writes: a plain map
    // can be corrupted by that, a concurrent one cannot.
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** On unless he turned it off. */
    fun isOn(key: String): Boolean = cache.getOrPut(key) {
        getKey(FOLDER, key) ?: true
    }

    fun set(key: String, on: Boolean) {
        cache[key] = on
        setKey(FOLDER, key, on)
    }

    /** Drops the memory copy so the next read comes from what is stored. */
    fun reload() {
        cache.clear()
    }
}
