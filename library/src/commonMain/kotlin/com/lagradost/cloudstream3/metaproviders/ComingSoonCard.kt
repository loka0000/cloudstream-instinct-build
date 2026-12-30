package com.lagradost.cloudstream3.metaproviders

import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.TvType

/**
 * One card of a «قريبًا» row: a film, series or anime that is not out yet.
 *
 * A [SearchResponse] carries a title, a poster, a score and a year, and no date - so the day it
 * comes out had nowhere to live and the coming-soon rows could not show what their name promises.
 * This card carries it, and the poster draws it in the same small pill the quality label uses.
 *
 * It is a data class so the home's diff sees two cards for the same title as the same card and does
 * not rebind the whole row on every refresh.
 */
data class ComingSoonCard(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType?,
    override var posterUrl: String?,
    override var id: Int? = null,
    override var score: Score? = null,
    override var posterHeaders: Map<String, String>? = null,
    override var quality: SearchQuality? = null,
    /** The day it comes out, already written for the screen: «١٥ يناير». */
    val dateText: String,
) : SearchResponse
