package com.lagradost.cloudstream3.ui.tracking

/**
 * What a tracker's own titles say about seasons and parts.
 *
 * A franchise is one chain of entries, and the entry titles are the only place many of them say
 * which season or which part they are: «الموسم الثاني», «Part 2», «2nd Season». Read here, as pure
 * functions, so the rule can be tested without a site, a network or a phone.
 *
 * Nothing here decides a season number on its own: [TrackingSources] folds the entries with these
 * answers and keeps the numbers the titles give, falling back to the walk's own count only when no
 * title names one.
 */
object TrackTitles {

    /** Latin digits for Arabic-Indic (٠-٩) and Eastern Arabic-Indic (۰-۹) ones. */
    fun digitsToLatin(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            out.append(
                when (ch) {
                    in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                    in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                    else -> ch
                }
            )
        }
        return out.toString()
    }

    /** The ordinals the titles use, Arabic first because that is what his sites publish. */
    private val ORDINALS = listOf(
        "الأول" to 1, "الاول" to 1, "الثاني" to 2, "الثالث" to 3, "الرابع" to 4,
        "الخامس" to 5, "السادس" to 6, "السابع" to 7, "الثامن" to 8, "التاسع" to 9,
        "العاشر" to 10,
    )

    /** The ordinals as one alternation, so each keyword can be anchored to its own word. */
    private val ORDINAL_WORDS =
        "(الأول|الاول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع|العاشر)"

    private val SEASON_WORD = Regex("""(?:الموسم|موسم)\s*$ORDINAL_WORDS""")
    private val PART_WORD = Regex("""(?:الجزء|جزء)\s*$ORDINAL_WORDS""")

    private val SEASON_DIGITS = listOf(
        Regex("""(?i)\bseason\s*(\d{1,3})\b"""),
        Regex("""(?i)\b(\d{1,3})(?:st|nd|rd|th)\s+season\b"""),
        Regex("""(?i)\bs\s*(\d{1,3})\b"""),
        Regex("""الموسم\s*(\d{1,3})"""),
        Regex("""موسم\s*(\d{1,3})"""),
    )

    private val PART_DIGITS = listOf(
        Regex("""(?i)\bpart\s*(\d{1,3})\b"""),
        Regex("""(?i)\b(\d{1,3})(?:st|nd|rd|th)\s+part\b"""),
        Regex("""الجزء\s*(\d{1,3})"""),
        Regex("""جزء\s*(\d{1,3})"""),
    )

    /**
     * The season a title names, or null when it names none.
     *
     * Digits first, then the Arabic ordinals: «الموسم الثاني» is season 2 and «الموسم ٢» is the
     * same answer written differently.
     */
    fun seasonInTitle(title: String?): Int? {
        if (title.isNullOrBlank()) return null
        val text = digitsToLatin(title)
        for (pattern in SEASON_DIGITS) {
            val found = pattern.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (found != null && found > 0) return found
        }
        // The ordinal belongs to its own keyword: a title that names both a season and a part
        // («الموسم الثاني - الجزء الأول») otherwise answered with the lowest ordinal anywhere in it.
        val word = SEASON_WORD.find(text)?.groupValues?.getOrNull(1) ?: return null
        return ORDINALS.firstOrNull { it.first == word }?.second
    }

    /**
     * The part a title names, or null when it names none.
     *
     * A part is not a season: «Part 2» continues the season before it rather than opening a new one,
     * which is the whole difference between the two numbers.
     */
    fun partInTitle(title: String?): Int? {
        if (title.isNullOrBlank()) return null
        val text = digitsToLatin(title)
        for (pattern in PART_DIGITS) {
            val found = pattern.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (found != null && found > 0) return found
        }
        val word = PART_WORD.find(text)?.groupValues?.getOrNull(1) ?: return null
        return ORDINALS.firstOrNull { it.first == word }?.second
    }

    /**
     * What kind of thing an entry is, in one vocabulary for every site.
     *
     * A film, an OVA, a special or a music video is not a season: it must never take a box that
     * stands for one, and never the next-episode box.
     */
    fun kindOf(format: String?): String {
        val upper = format?.trim()?.uppercase() ?: return "series"
        return when (upper) {
            "MOVIE" -> "movie"
            "OVA", "OAD" -> "ova"
            "SPECIAL", "TV SPECIAL" -> "special"
            "MUSIC" -> "music"
            else -> "series"
        }
    }

    /**
     * The year of a millis timestamp, in UTC, counted from the epoch day.
     *
     * A season's key is its year, and TMDB gives the season a timestamp rather than a date string.
     * Counting days here keeps it off the calendar classes, which is what makes it testable.
     */
    fun yearOfMillis(millis: Long?): String {
        if (millis == null) return ""
        var days = Math.floorDiv(millis, 86_400_000L)
        var year = 1970
        while (year < 2200) {
            val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
            val length = if (leap) 366 else 365
            if (days < length) return year.toString()
            days -= length
            year++
        }
        return ""
    }

    /** The year a date string starts with, for a season's own key: "2024-01-11" gives "2024". */
    fun yearOf(date: String?): String =
        date?.trim()?.take(4)?.takeIf { it.length == 4 && it.all { ch -> ch.isDigit() } } ?: ""
}
