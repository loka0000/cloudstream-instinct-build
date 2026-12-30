package com.lagradost.cloudstream3.utils

import android.content.Context
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp

/**
 * Item 27: the servers and the qualities he put away, per extension.
 *
 * One extension's hidden server says nothing about another's: an addon that answers with three
 * servers he does not want must not take the same server away from an addon he does. The list is
 * applied wherever links become a choice, so a hidden server is gone from the player's source list
 * and from the download picker alike, and nothing is ever downloaded from it.
 */
object LinkPreferences {
    private fun prefs(): android.content.SharedPreferences? =
        CloudStreamApp.context?.let { PreferenceManager.getDefaultSharedPreferences(it) }

    private fun serverKey(apiName: String?) = "hidden_servers_" + (apiName ?: "")
    private fun qualityKey(apiName: String?) = "hidden_qualities_" + (apiName ?: "")

    private fun hiddenServers(context: Context?, apiName: String?): Set<String> {
        val ctx = context ?: CloudStreamApp.context ?: return emptySet()
        val stored = PreferenceManager.getDefaultSharedPreferences(ctx)
            .getStringSet(serverKey(apiName), emptySet()) ?: emptySet()
        // The set the preferences hand back belongs to them; it is copied before it is changed.
        return stored.toSet()
    }

    private fun hiddenQualities(context: Context?, apiName: String?): Set<Int> {
        val ctx = context ?: CloudStreamApp.context ?: return emptySet()
        val stored = PreferenceManager.getDefaultSharedPreferences(ctx)
            .getStringSet(qualityKey(apiName), emptySet()) ?: emptySet()
        return stored.mapNotNull { it.toIntOrNull() }.toSet()
    }

    fun hideServer(apiName: String?, server: String) {
        val store = prefs() ?: return
        val current = hiddenServers(null, apiName).toMutableSet()
        if (!current.add(server.trim())) return
        store.edit().putStringSet(serverKey(apiName), current).apply()
    }

    fun hideQuality(apiName: String?, quality: Int) {
        val store = prefs() ?: return
        val current = hiddenQualities(null, apiName).map { it.toString() }.toMutableSet()
        if (!current.add(quality.toString())) return
        store.edit().putStringSet(qualityKey(apiName), current).apply()
    }

    /** Whether this server is one he put away, so a row can show it as checked. */
    fun isServerHidden(apiName: String?, server: String): Boolean =
        server.trim() in hiddenServers(null, apiName)

    fun isQualityHidden(apiName: String?, quality: Int): Boolean =
        quality in hiddenQualities(null, apiName)

    /** Back on the list: the checkbox is a toggle, so hiding has to be undoable from the same row. */
    fun unhideServer(apiName: String?, server: String) {
        val store = prefs() ?: return
        val current = hiddenServers(null, apiName).toMutableSet()
        if (!current.remove(server.trim())) return
        store.edit().putStringSet(serverKey(apiName), current).apply()
    }

    fun unhideQuality(apiName: String?, quality: Int) {
        val store = prefs() ?: return
        val current = hiddenQualities(null, apiName).map { it.toString() }.toMutableSet()
        if (!current.remove(quality.toString())) return
        store.edit().putStringSet(qualityKey(apiName), current).apply()
    }

    /**
     * How many things he has put away for this extension: servers plus qualities. Counted from the
     * stored choices, not from the difference between two lists - the links themselves are filtered
     * before they reach the player, so that difference is zero on a later open and the "N hidden"
     * footer never drew again.
     */
    fun hiddenCount(apiName: String?): Int =
        hiddenServers(null, apiName).size + hiddenQualities(null, apiName).size

    /** Everything back for one extension, so a wrong hide is never permanent. */
    fun clear(apiName: String?) {
        prefs()?.edit()
            ?.remove(serverKey(apiName))
            ?.remove(qualityKey(apiName))
            ?.apply()
    }

    fun isEmpty(context: Context?, apiName: String?): Boolean =
        hiddenServers(context, apiName).isEmpty() && hiddenQualities(context, apiName).isEmpty()

    private fun orderKey(apiName: String?) = "server_order_" + (apiName ?: "")

    /** The servers he put at the top, in his order; anything else keeps the quality order. */
    fun order(context: Context?, apiName: String?): List<String> {
        val ctx = context ?: CloudStreamApp.context ?: return emptyList()
        return PreferenceManager.getDefaultSharedPreferences(ctx)
            .getString(orderKey(apiName), null)
            ?.split('\u0001')
            ?.filter { it.isNotBlank() }
            ?: emptyList()
    }

    /** Moves one server to the front of his order, which is the only reordering that is needed. */
    fun promote(apiName: String?, server: String) {
        val store = prefs() ?: return
        val current = order(null, apiName).toMutableList()
        current.remove(server)
        current.add(0, server)
        store.edit().putString(orderKey(apiName), current.joinToString("\u0001")).apply()
    }

    fun clearOrder(apiName: String?) {
        prefs()?.edit()?.remove(orderKey(apiName))?.apply()
    }

    /**
     * What is left after his choices, in his order: a server he moved up comes first, then the
     * rest by quality as before. Nothing is hidden by ordering; it only changes which row is the
     * one at the top.
     */
    fun apply(context: Context?, apiName: String?, links: List<ExtractorLink>): List<ExtractorLink> {
        if (!FeatureFlags.isOn(FeatureFlags.SERVER_FILTER)) return links
        val servers = hiddenServers(context, apiName)
        val qualities = hiddenQualities(context, apiName)
        val order = order(context, apiName)
        val kept = links.filter { link ->
            link.name.trim() !in servers && link.quality !in qualities
        }
        if (order.isEmpty()) return kept
        // A server with no place in his order sorts after every one that has one.
        return kept.sortedWith(
            compareBy<ExtractorLink> {
                order.indexOf(it.name.trim()).let { index -> if (index < 0) order.size else index }
            }.thenByDescending { it.quality }
        )
    }
}
