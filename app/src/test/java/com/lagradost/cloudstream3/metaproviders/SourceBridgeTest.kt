package com.lagradost.cloudstream3.metaproviders

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.ProviderType
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The sweep, pinned without a network: which source opens the title, which episode it lands on, and
 * what one broken source costs the others.
 *
 * Everything goes through [sweepSources], the one entry point the provider calls, so a change that
 * breaks the episode matching or the memo shows up here rather than on his phone.
 */
class SourceBridgeTest {

    private val target = LatestTarget(
        imdbId = "tt1234567",
        tmdbId = 42,
        title = "الاختيار",
        originalTitle = "The Choice",
        year = 2020,
        season = 2,
        episode = 3,
    )

    private val self = object : MainAPI() {
        override var name = "آخر التحديثات"
        override var mainUrl = "latest-updates"
    }

    @Before
    fun clear() {
        clearSourceBridgeCaches()
    }

    private class FakeSource(
        override var name: String,
        private val hits: List<SearchResponse>,
        private val page: LoadResponse?,
        private val links: Int = 1,
        private val throws: Boolean = false,
    ) : MainAPI() {
        override var mainUrl = "https://fake.example"
        override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)
        override val providerType = ProviderType.DirectProvider
        var searched = 0

        override suspend fun search(query: String, page: Int): SearchResponseList? {
            searched += 1
            return newSearchResponseList(hits)
        }

        override suspend fun load(url: String): LoadResponse? = page

        override suspend fun loadLinks(
            data: String,
            isCasting: Boolean,
            subtitleCallback: (SubtitleFile) -> Unit,
            callback: (ExtractorLink) -> Unit,
        ): Boolean {
            if (throws) throw IllegalStateException("this source is broken")
            repeat(links) { index ->
                callback(newExtractorLink(name, name, "https://cdn/$data/$index"))
            }
            return links > 0
        }
    }

    private fun hit(name: String): SearchResponse =
        self.newMovieSearchResponse(name, "https://fake/$name", TvType.TvSeries)

    private suspend fun pageFor(
        source: MainAPI,
        name: String,
        episodes: List<Pair<Int?, Int?>>,
    ): LoadResponse {
        val list = episodes.map { (season, episode) ->
            source.newEpisode("data-$season-$episode") {
                this.season = season
                this.episode = episode
            }
        }
        return source.newTvSeriesLoadResponse(name, "https://fake/$name", TvType.TvSeries, list)
    }

    private suspend fun flatPage(source: MainAPI, name: String, count: Int): LoadResponse {
        val list = (1..count).map { index -> source.newEpisode("flat-$index") }
        return source.newTvSeriesLoadResponse(name, "https://fake/$name", TvType.TvSeries, list)
    }

    @Test
    fun `a source that carries the episode hands its links over`() = runBlocking {
        val page = pageFor(self, "الاختيار", listOf(1 to 1, 2 to 3, 2 to 4))
        val source = FakeSource("Anime4up", listOf(hit("الاختيار")), page)
        val got = mutableListOf<String>()
        val found = sweepSources(target, self, false, { got += it.url }, {}, listOf(source))
        assertTrue(found)
        assertEquals(1, got.size)
        // The blob of the matching episode, not the first one in the list.
        assertTrue(got.first(), got.first().contains("data-2-3"))
    }

    @Test
    fun `a first season is matched by position in a list with no season numbers`() = runBlocking {
        val page = flatPage(self, "الاختيار", 5)
        val source = FakeSource("Flat", listOf(hit("الاختيار")), page)
        val got = mutableListOf<String>()
        assertTrue(
            sweepSources(target.copy(season = 1), self, false, { got += it.url }, {}, listOf(source))
        )
        assertTrue(got.first(), got.first().contains("flat-3"))
    }

    @Test
    fun `a flat list cannot answer a second season, so nothing is played`() = runBlocking {
        val page = flatPage(self, "الاختيار", 5)
        val source = FakeSource("Flat", listOf(hit("الاختيار")), page)
        val got = mutableListOf<String>()
        // The row is S2E3. Position three in a list that names no seasons is season one's third
        // episode, and playing that is worse than playing nothing.
        assertFalse(sweepSources(target, self, false, { got += it.url }, {}, listOf(source)))
        assertTrue("nothing may be played", got.isEmpty())
    }

    @Test
    fun `one broken source does not take the other's links with it`() = runBlocking {
        val broken = FakeSource("Broken", listOf(hit("الاختيار")), null, throws = true)
        val page = pageFor(self, "الاختيار", listOf(2 to 3))
        val working = FakeSource("Working", listOf(hit("الاختيار")), page)
        val got = mutableListOf<String>()
        val found = sweepSources(target, self, false, { got += it.url }, {}, listOf(broken, working))
        assertTrue(found)
        assertEquals(1, got.size)
    }

    @Test
    fun `a title nobody carries is remembered instead of swept again`() = runBlocking {
        val empty = FakeSource("Nothing", emptyList(), null)
        assertFalse(sweepSources(target, self, false, { _ -> }, { _ -> }, listOf(empty)))
        // Both titles are tried - the Arabic one and TMDB's original - so a miss costs two searches.
        val afterFirst = empty.searched
        assertTrue(afterFirst > 0)
        assertFalse(sweepSources(target, self, false, { _ -> }, { _ -> }, listOf(empty)))
        // The second ask was answered from the memo, so nothing was searched again.
        assertEquals(afterFirst, empty.searched)
    }

    @Test
    fun `a source whose title does not match is not opened`() = runBlocking {
        val other = FakeSource("Other", listOf(hit("شيء آخر تماماً")), null)
        assertFalse(sweepSources(target, self, false, { _ -> }, { _ -> }, listOf(other)))
        assertTrue(other.searched > 0)
    }

    @Test
    fun `a season zero row sweeps nothing`() = runBlocking {
        val source = FakeSource("Anime4up", listOf(hit("الاختيار")), null)
        assertFalse(sweepSources(target.copy(season = 0), self, false, {}, {}, listOf(source)))
        assertEquals(0, source.searched)
    }
}
