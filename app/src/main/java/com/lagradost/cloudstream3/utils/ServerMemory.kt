package com.lagradost.cloudstream3.utils

import android.content.Context
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp

/**
 * Which server played this episode last time.
 *
 * Item 30: when he picks a server for an episode, the next time that same episode is opened the
 * player starts on that server instead of the highest quality one. It is per episode, not per
 * extension - the extension-wide order he set by long-press still decides what comes first for
 * everything else.
 */
object ServerMemory {
    private const val PREFIX = "episode_server_"

    private fun prefs(context: Context?): android.content.SharedPreferences? {
        val ctx = context ?: CloudStreamApp.context ?: return null
        return PreferenceManager.getDefaultSharedPreferences(ctx)
    }

    private fun key(
        apiName: String?,
        seriesUrl: String?,
        season: Int?,
        episode: Int?
    ): String = PREFIX + (apiName ?: "") + "|" + (seriesUrl ?: "") + "|" +
            (season ?: -1) + "|" + (episode ?: -1)

    fun remember(
        apiName: String?,
        seriesUrl: String?,
        season: Int?,
        episode: Int?,
        server: String
    ) {
        val name = server.trim()
        if (name.isEmpty()) return
        prefs(null)?.edit()?.putString(key(apiName, seriesUrl, season, episode), name)?.apply()
    }

    fun serverFor(
        apiName: String?,
        seriesUrl: String?,
        season: Int?,
        episode: Int?
    ): String? = prefs(null)?.getString(key(apiName, seriesUrl, season, episode), null)

    fun forget(apiName: String?, seriesUrl: String?, season: Int?, episode: Int?) {
        prefs(null)?.edit()?.remove(key(apiName, seriesUrl, season, episode))?.apply()
    }
}
