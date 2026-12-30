package com.lagradost.cloudstream3.ui.tracking

/**
 * One season that aired as two cours, told apart by the dates of its own episodes.
 *
 * A 24-episode season that ran 12 weeks, stopped for a season, and ran 12 more is two parts to him,
 * not one block: the second half has its own start, its own count and its own next episode, and the
 * red box belongs on the half that is actually airing. Aniyomi splits it the same way, with the same
 * sixty-day break, and the gates are kept exactly as they are there.
 */
object CoursSplit {
    /** A gap this long between two episodes is a break between cours, not a weekly skip. */
    const val COUR_BREAK_DAYS = 60L

    /** A season of twelve or fewer episodes is one cour by definition. */
    const val MIN_EPISODES_TO_SPLIT = 12

    /**
     * How many entries of one franchise get a schedule lookup for the split.
     *
     * The dates are what the split is made of, and on AniList, MyAnimeList and Kitsu they are a
     * second request. A franchise can hold twelve seasons; asking for every one of them would spend
     * a minute of the sheet's time to split a season he is not looking at. Four covers the season he
     * linked and the two or three around it.
     */
    const val MAX_SPLIT_LOOKUPS = 4

    private const val DAY_MS = 86_400_000L

    /** The episode dates cut into runs, in episode order, a long gap starting a new run. */
    fun runs(dated: List<Pair<Int, Long>>): List<List<Pair<Int, Long>>> {
        if (dated.isEmpty()) return emptyList()
        val sorted = dated.sortedBy { it.first }
        val out = mutableListOf<MutableList<Pair<Int, Long>>>()
        var current = mutableListOf(sorted.first())
        out += current
        for (index in 1 until sorted.size) {
            val gapDays = (sorted[index].second - sorted[index - 1].second) / DAY_MS
            if (gapDays >= COUR_BREAK_DAYS) {
                current = mutableListOf(sorted[index])
                out += current
            } else {
                current += sorted[index]
            }
        }
        return out
    }

    /**
     * The runs when the season really is more than one cours, or null when it is one.
     *
     * Both gates from Aniyomi: a title that already names a part is not split again, and the runs
     * have to account for at least the season's own episode count - a gap in the middle of a
     * half-published list would otherwise cut a season into two boxes with half counts each, which
     * is the exact thing he complained about.
     */
    fun split(
        dated: List<Pair<Int, Long>>,
        total: Int?,
        titleNamesPart: Boolean,
    ): List<List<Pair<Int, Long>>>? {
        if (titleNamesPart) return null
        val size = total ?: dated.size
        if (size <= MIN_EPISODES_TO_SPLIT) return null
        val runs = runs(dated)
        if (runs.size < 2) return null
        if (runs.sumOf { it.size } < size) return null
        return runs
    }

    /** True when a published instant has passed, counting a published day as the whole day. */
    private fun aired(at: Long, now: Long, dayOnly: Boolean): Boolean =
        if (dayOnly) at + DAY_MS <= now else at <= now

    /**
     * The parts of one season, from the dates of its own episodes, or null when it is one cours.
     *
     * Each run becomes a box of its own with its own count, its own start and its own next episode,
     * which is the whole point: the half that has finished says finished, and the red box sits on the
     * half that is airing. Episodes are numbered within the part, the way Aniyomi does it and the way
     * he asked for: a 23-episode season split 12 + 11 reads «الحلقة ١ من ١١» on its second part, never
     * «الحلقة ١٣ من ١٢». The season's own number is untouched - the download key and the page match
     * are the season's, not the part's.
     */
    fun partsOf(
        season: TrackSeason,
        dated: List<Pair<Int, Long>>,
        now: Long,
        dayOnly: Boolean,
        keyFor: (Int) -> Int = { season.key },
    ): List<TrackSeason>? {
        val runs = split(dated, season.total, TrackTitles.partInTitle(season.title) != null)
            ?: return null
        return runs.mapIndexed { index, run ->
            val ordered = run.sortedBy { it.first }
            val airedCount = ordered.count { aired(it.second, now, dayOnly) }
            val next = ordered.firstOrNull { !aired(it.second, now, dayOnly) }
            val first = ordered.minOf { it.second }
            // Every episode of this part is dated - the split's own gate requires the runs to cover
            // the season - so a part with nothing left to air is finished, whatever the site says
            // about the season as a whole.
            val finished = next == null
            season.copy(
                key = keyFor(index + 1),
                part = true,
                partNumber = index + 1,
                total = ordered.size,
                released = airedCount,
                nextEpisode = if (finished) null else airedCount + 1,
                nextAirAt = if (finished) null else next?.second,
                firstAirAt = first,
                startsAt = if (airedCount == 0) first else null,
                finished = finished,
                // The episodes this part holds, so the bar can tell it from the other part of the
                // same page season: which of them the page's next date is for, which of them the
                // page's count judges, and which of his files belong to each.
                firstEpisode = ordered.first().first,
                lastEpisode = ordered.last().first,
                // The fold groups a season by the site's own season key, and a site that gave none
                // would number the two parts as two seasons - two boxes, half a count each, which
                // is the defect the split exists to fix. A key made from the entry's own key keeps
                // the parts of one season together and cannot collide with a real "WINTER 2024".
                seasonKey = season.seasonKey.ifBlank { "part:${season.key}" },
            )
        }
    }
}
