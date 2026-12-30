package com.lagradost.cloudstream3.utils

import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import kotlinx.serialization.Serializable

/**
 * Item 35: the new-episode alerts he can see, delete, or keep.
 *
 * One record per episode that came out for something he follows. They are kept as one list so the
 * page can show each day on its own, and an episode he watches deletes its own alert: the page is
 * a thing he clears, not a backlog that grows for ever.
 */
object NewEpisodeAlerts {
    private const val KEY = "new_episode_alerts"

    @Serializable
    data class Alert(
        val id: String,
        val parentId: Int,
        val title: String,
        val episode: Int? = null,
        val season: Int? = null,
        val poster: String? = null,
        val at: Long = 0L,
    )

    private fun prefs() = CloudStreamApp.context?.let {
        PreferenceManager.getDefaultSharedPreferences(it)
    }

    fun all(): List<Alert> {
        val raw = prefs()?.getString(KEY, null) ?: return emptyList()
        return runCatching { parseJson<List<Alert>>(raw) }.getOrDefault(emptyList())
            .sortedByDescending { it.at }
    }

    private fun save(list: List<Alert>) {
        prefs()?.edit()?.putString(KEY, list.toJson())?.apply()
    }

    fun add(alert: Alert) {
        val current = all().filterNot { it.id == alert.id }
        save((current + alert).sortedByDescending { it.at })
        SeriesStats.refreshAlerts()
    }

    fun remove(id: String) {
        save(all().filterNot { it.id == id })
        SeriesStats.refreshAlerts()
    }

    fun removeMany(ids: Collection<String>) {
        save(all().filterNot { it.id in ids })
        SeriesStats.refreshAlerts()
    }

    /**
     * The episode was watched, so its own alert goes. Watching episode 5 of a 7-episode series
     * used to clear the alerts for 6 and 7 as well.
     */
    fun removeForParent(parentId: Int, episode: Int?) {
        save(all().filterNot { it.parentId == parentId && (episode == null || it.episode == episode) })
        SeriesStats.refreshAlerts()
    }

    fun count(): Int = all().size
}
