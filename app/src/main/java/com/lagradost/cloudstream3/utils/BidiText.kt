package com.lagradost.cloudstream3.utils

/**
 * A run of text marked off as its own island, so a Latin name inside an Arabic line keeps its
 * letters in order and stays where the sentence put it.
 *
 * U+2068 (first strong isolate) opens the island and U+2069 (pop directional isolate) closes it.
 * Both are invisible. Without the pair, a name like "AniList" sitting in an Arabic sentence can
 * pull the separator or the space beside it into the Latin run, so the line reads with the name on
 * the wrong side of the word next to it. This is the same fault that was reported on the alerts
 * screen, so it is fixed the same way wherever a site's own Latin name is written into a sentence.
 *
 * The pair is added together, always, so no call can leave one of the two behind.
 */
fun bidiIsolate(text: String): String = "\u2068$text\u2069"
