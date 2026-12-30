package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

/**
 * The series the player was on, kept where a killed process cannot take it.
 *
 * The player itself is not restorable from memory: its generator lives in a map in the process, and
 * the fragment only saves a random id into that map. After a kill the id points at nothing, the
 * player closes itself and he lands on the page behind it - "out of the episode, as if it crashed".
 * What is kept here is the small part that survives: which series, on which site, under which name.
 * On a restore the app opens that series page and lets its own resume path put him back on the
 * episode he was on, at the place he was in it, because the watch position is already stored.
 */
object PlaybackResume {
    private const val KEY = "playback_resume_series"

    /** Ten hours he mentioned is nothing; a day is a day, and older than that is a stale page. */
    private const val FRESH_MS = 24L * 60L * 60L * 1000L

    data class Series(val apiName: String, val url: String, val name: String)

    /** Called where the player is opened, before it is opened. */
    fun remember(apiName: String?, url: String?, name: String?) {
        if (apiName.isNullOrBlank() || url.isNullOrBlank()) return
        setKey(
            KEY,
            "$apiName\u0001$url\u0001${name.orEmpty()}\u0001${System.currentTimeMillis()}"
        )
    }

    /** Called when he leaves the player himself: there is nothing to come back to. */
    fun forget() {
        setKey(KEY, "")
    }

    /**
     * The series to reopen after a restart, once. Null when there is none, when it is too old to be
     * what he was doing, or when the app was not restarted from a kill (the caller decides that).
     */
    fun takeAfterRestart(): Series? {
        val raw = getKey<String>(KEY) ?: return null
        if (raw.isBlank()) return null
        val parts = raw.split('\u0001')
        if (parts.size < 4) return null
        val at = parts[3].toLongOrNull() ?: return null
        // One shot: a second restore must not reopen a page he has already left.
        forget()
        if (System.currentTimeMillis() - at > FRESH_MS) return null
        if (parts[0].isBlank() || parts[1].isBlank()) return null
        return Series(parts[0], parts[1], parts[2])
    }
}
