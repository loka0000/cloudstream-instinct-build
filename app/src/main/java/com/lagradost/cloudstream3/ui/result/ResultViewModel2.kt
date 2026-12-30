package com.lagradost.cloudstream3.ui.result

import android.app.Activity
import android.content.Context
import android.text.format.Formatter.formatFileSize
import android.content.DialogInterface
import android.util.Log
import android.view.LayoutInflater
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastState
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.getCastSession
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.IDownloadableMinimum
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.LoadResponse.Companion.getAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.getKitsuId
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.isMovie
import com.lagradost.cloudstream3.LoadResponse.Companion.readIdFromString
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.ProviderType
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TorrentLoadResponse
import com.lagradost.cloudstream3.TrackerType
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.VPNStatus
import com.lagradost.cloudstream3.actions.AlwaysAskAction
import com.lagradost.cloudstream3.actions.VideoClickActionHolder
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.metaproviders.SyncRedirector
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugException
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.runAllAsync
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.secondsToReadable
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.providers.Kitsu
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.player.FixedLinkGenerator
import com.lagradost.cloudstream3.ui.player.DownloadedEpisodes
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.PlaybackResume
import com.lagradost.cloudstream3.ui.player.LOADTYPE_ALL
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP
import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP_DOWNLOAD
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.remote.DlnaRemote
import com.lagradost.cloudstream3.services.SubscriptionWorkManager
import com.lagradost.cloudstream3.remote.DlnaQueue
import com.lagradost.cloudstream3.ui.remote.DlnaDiscoveryActivity
import com.lagradost.cloudstream3.ui.result.EpisodeAdapter.Companion.getPlayerAction
import com.lagradost.cloudstream3.utils.LinkPreferences
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.isConnectedToChromecast
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.ui.MetadataHolder
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.CastHelper.startCast
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.ioWork
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DataStore
import com.lagradost.cloudstream3.utils.DataStore.editor
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.DataStore.setKey
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.ui.tracking.TrackHit
import com.lagradost.cloudstream3.ui.tracking.TrackSource
import com.lagradost.cloudstream3.ui.tracking.TrackLink
import com.lagradost.cloudstream3.ui.tracking.TrackingLinks
import com.lagradost.cloudstream3.ui.tracking.TrackSeason
import com.lagradost.cloudstream3.ui.tracking.TrackingSources
import com.lagradost.cloudstream3.utils.DataStoreHelper.deleteBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllFavorites
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllSubscriptions
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getDub
import com.lagradost.cloudstream3.utils.DataStoreHelper.getFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getLastWatched
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultEpisode
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultSeason
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getVideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.DataStoreHelper.removeFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.removeSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setDub
import com.lagradost.cloudstream3.utils.DataStoreHelper.setFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultEpisode
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultSeason
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.setSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setVideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.updateSubscribedData
import com.lagradost.cloudstream3.utils.Editor
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.FillerEpisodeCheck
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.NewEpisodeAlerts
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.VideoSizeLookup
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.VIDEO_WATCH_STATE
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.sanitizeFilename
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.DownloadedFile
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.downloadSubtitle
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.metaproviders.PLOT_NEEDS_ARABIC
import com.lagradost.cloudstream3.ui.player.translation.PlainTextTranslator
import com.lagradost.cloudstream3.utils.txt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** This starts at 1 */
data class EpisodeRange(
    // used to index data
    val startIndex: Int,
    val length: Int,
    // used to display data
    val startEpisode: Int,
    val endEpisode: Int,
)

data class AutoResume(
    val season: Int?,
    val episode: Int?,
    val id: Int?,
    val startAction: Int,
)

data class ResultData(
    val url: String,
    val tags: List<String>,
    val actors: List<ActorData>?,
    val actorsText: UiText?,

    val comingSoon: Boolean,
    val backgroundPosterUrl: String?,
    val title: String,
    var syncData: Map<String, String>,

    val posterImage: String?,
    val posterBackgroundImage: String?,
    val logoUrl: String?,
    val plotText: UiText,
    val apiName: UiText,
    val ratingText: UiText?,
    val contentRatingText: UiText?,
    val vpnText: UiText?,
    val metaText: UiText?,
    val durationText: UiText?,
    val onGoingText: UiText?,
    val noEpisodesFoundText: UiText?,
    val titleText: UiText,
    val typeText: UiText,
    val yearText: UiText?,
    val nextAiringDate: UiText?,
    val nextAiringEpisode: UiText?,
    val plotHeaderText: UiText,
    val posterHeaders: Map<String, String>? = null,
)

data class CheckDuplicateData(
    val name: String,
    val year: Int?,
    val syncData: Map<String, String>?
)

enum class LibraryListType {
    BOOKMARKS,
    FAVORITES,
    SUBSCRIPTIONS
}

enum class EpisodeSortType {
    NUMBER_ASC,
    NUMBER_DESC,
    RATING_HIGH_LOW,
    RATING_LOW_HIGH,
    DATE_NEWEST,
    DATE_OLDEST
}

fun txt(status: DubStatus?): UiText? {
    return txt(
        when (status) {
            DubStatus.Dubbed -> R.string.app_dubbed_text
            DubStatus.Subbed -> R.string.app_subbed_text
            else -> null
        }
    )
}

fun LoadResponse.toResultData(repo: APIRepository): ResultData {
    debugAssert({ repo.name != apiName }) {
        "Api returned wrong apiName"
    }

    val hasActorImages = actors?.firstOrNull()?.actor?.image?.isNotBlank() == true

    var nextAiringEpisode: UiText? = null
    var nextAiringDate: UiText? = null

    if (this is EpisodeResponse) {
        val airing = this.nextAiring
        if (airing != null && airing.unixTime > unixTime) {
            val seconds = airing.unixTime - unixTime
            val days = TimeUnit.SECONDS.toDays(seconds)
            val hours: Long = TimeUnit.SECONDS.toHours(seconds) - days * 24
            val minute =
                TimeUnit.SECONDS.toMinutes(seconds) - TimeUnit.SECONDS.toHours(seconds) * 60
            nextAiringDate = when {
                days > 0 -> {
                    txt(
                        R.string.next_episode_time_day_format,
                        days,
                        hours,
                        minute
                    )
                }

                hours > 0 -> txt(
                    R.string.next_episode_time_hour_format,
                    hours,
                    minute
                )

                minute > 0 -> txt(
                    R.string.next_episode_time_min_format,
                    minute
                )

                else -> null
            }?.also {
                nextAiringEpisode = when (airing.season) {

                    null -> txt(R.string.next_episode_format, airing.episode)
                    else -> txt(R.string.next_season_episode_format, airing.season, airing.episode)
                }
            }
        }
    }
    val dur = duration
    return ResultData(
        syncData = syncData,
        plotHeaderText = txt(
            when (this.type) {
                TvType.Torrent -> R.string.torrent_plot
                else -> R.string.result_plot
            }
        ),
        nextAiringDate = nextAiringDate,
        nextAiringEpisode = nextAiringEpisode,
        posterImage = posterUrl ?: backgroundPosterUrl,
        posterHeaders = posterHeaders,
        posterBackgroundImage = backgroundPosterUrl ?: posterUrl,
        titleText = txt(name),
        url = url,
        tags = tags ?: emptyList(),
        comingSoon = comingSoon,
        actors = if (hasActorImages) actors else null,
        actorsText = if (hasActorImages || actors.isNullOrEmpty()) null else txt(
            R.string.cast_format,
            actors?.joinToString { it.actor.name }),
        plotText =
            if (plot.isNullOrBlank()) txt(if (this is TorrentLoadResponse) R.string.torrent_no_plot else R.string.normal_no_plot) else txt(
                plot!!
            ),
        backgroundPosterUrl = backgroundPosterUrl,
        logoUrl = logoUrl,
        title = name,
        typeText = txt(
            when (type) {
                TvType.TvSeries -> R.string.tv_series_singular
                TvType.Anime -> R.string.anime_singular
                TvType.OVA -> R.string.ova_singular
                TvType.AnimeMovie -> R.string.movies_singular
                TvType.Cartoon -> R.string.cartoons_singular
                TvType.Documentary -> R.string.documentaries_singular
                TvType.Movie -> R.string.movies_singular
                TvType.Torrent -> R.string.torrent_singular
                TvType.AsianDrama -> R.string.asian_drama_singular
                TvType.Live -> R.string.live_singular
                TvType.Others -> R.string.other_singular
                TvType.NSFW -> R.string.nsfw_singular
                TvType.Music -> R.string.music_singular
                TvType.AudioBook -> R.string.audio_book_singular
                TvType.CustomMedia -> R.string.custom_media_singular
                TvType.Audio -> R.string.audio_singular
                TvType.Podcast -> R.string.podcast_singular
                TvType.Video -> R.string.video_singular
            }
        ),
        yearText = txt(year?.toString()),
        apiName = txt(apiName),
        ratingText = score?.toStringNull(0.1, 10, 1, false, '.')
            ?.let { txt(R.string.rating_format, it) },
        contentRatingText = txt(contentRating),
        vpnText = txt(
            when (repo.vpnStatus) {
                VPNStatus.None -> null
                VPNStatus.Torrent -> R.string.vpn_torrent
                VPNStatus.MightBeNeeded -> R.string.vpn_might_be_needed
            }
        ),
        metaText =
            if (repo.providerType == ProviderType.MetaProvider) txt(R.string.provider_info_meta) else null,
        durationText = if (dur == null || dur <= 0) null else txt(
            secondsToReadable(dur * 60, "0 mins")
        ),
        onGoingText = if (this is EpisodeResponse) {
            txt(
                when (showStatus) {
                    ShowStatus.Ongoing -> R.string.status_ongoing
                    ShowStatus.Completed -> R.string.status_completed
                    else -> null
                }
            )
        } else null,
        noEpisodesFoundText =
            if ((this is TvSeriesLoadResponse && this.episodes.isEmpty()) || (this is AnimeLoadResponse && !this.episodes.any { it.value.isNotEmpty() })) txt(
                R.string.no_episodes_found
            ) else null
    )
}

data class ExtractorSubtitleLink(
    val name: String,
    override val url: String,
    override val referer: String,
    override val headers: Map<String, String> = mapOf()
) : IDownloadableMinimum

fun LoadResponse.getId(): Int {
    // this fixes an issue with outdated api as getLoadResponseIdFromUrl might be fucked
    return (if (this is ResultViewModel2.LoadResponseFromSearch) this.id else null)
        ?: getLoadResponseIdFromUrl(uniqueUrl, apiName)
}

private fun getLoadResponseIdFromUrl(url: String, apiName: String): Int {
    return url.replace(getApiFromNameNull(apiName)?.mainUrl ?: "", "").replace("/", "")
        .hashCode()
}

data class LinkProgress(
    val linksLoaded: Int,
    val subsLoaded: Int,
)

data class ResumeProgress(
    val progress: Int,
    val maxProgress: Int,
    val progressLeft: UiText,
)

data class ResumeWatchingStatus(
    val progress: ResumeProgress?,
    val isMovie: Boolean,
    val result: ResultEpisode,
)

data class LinkLoadingResult(
    val links: List<ExtractorLink>,
    val subs: List<SubtitleData>,
    val syncData: HashMap<String, String>
)

sealed class SelectPopup {
    data class SelectText(
        val text: UiText,
        val options: List<UiText>,
        val callback: (Int?) -> Unit
    ) : SelectPopup()

    data class SelectArray(
        val text: UiText,
        val options: List<Pair<UiText, Int>>,
        val callback: (Int?) -> Unit
    ) : SelectPopup()
}

fun SelectPopup.callback(index: Int?) {
    val ret = transformResult(index)
    return when (this) {
        is SelectPopup.SelectArray -> callback(ret)
        is SelectPopup.SelectText -> callback(ret)
    }
}

fun SelectPopup.transformResult(input: Int?): Int? {
    if (input == null) return null
    return when (this) {
        is SelectPopup.SelectArray -> options.getOrNull(input)?.second
        is SelectPopup.SelectText -> input
    }
}

fun SelectPopup.getTitle(context: Context): String {
    return when (this) {
        is SelectPopup.SelectArray -> text.asString(context)
        is SelectPopup.SelectText -> text.asString(context)
    }
}

fun SelectPopup.getOptions(context: Context): List<String> {
    return when (this) {
        is SelectPopup.SelectArray -> {
            this.options.map { it.first.asString(context) }
        }

        is SelectPopup.SelectText -> options.map { it.asString(context) }
    }
}

data class ExtractedTrailerData(
    var mirros: List<Pair<ExtractorLink, String>>,//Pair of extracted trailer link and original trailer link
    var subtitles: List<SubtitleFile> = emptyList(),
)

class ResultViewModel2 : ViewModel() {
    private var currentResponse: LoadResponse? = null

    /** The year the page was loaded with, for the trailer lookup. ResultData has no number. */
    val pageYear: Int? get() = currentResponse?.year

    /**
     * Whether the page on screen is a film, or null when the site does not say.
     *
     * The trailer lookup asks TMDB for the kind the page is: a film whose title also matches a TV
     * show used to play the show's trailer, because tv was always asked first.
     */
    val pageIsMovie: Boolean? get() = currentResponse?.type?.isMovieType()
    var EPISODE_RANGE_SIZE: Int = 20
    fun clear() {
        currentResponse = null
        _page.postValue(null)
    }

    data class EpisodeIndexer(
        val dubStatus: DubStatus,
        val season: Int,
    )

    /** map<dub, map<season, List<episode>>> */
    private var currentEpisodes: Map<EpisodeIndexer, List<ResultEpisode>> = mapOf()
    private var currentRanges: Map<EpisodeIndexer, List<EpisodeRange>> = mapOf()
    private var currentSeasons: List<Int> = listOf()
    private var currentDubStatus: List<DubStatus> = listOf()
    private var currentMeta: SyncAPI.SyncResult? = null
    private var currentSync: Map<String, String>? = null
    private var currentIndex: EpisodeIndexer? = null
    private var currentSorting: EpisodeSortType? = null
    private var currentRange: EpisodeRange? = null
    private var currentShowFillers: Boolean = false
    var currentRepo: APIRepository? = null
    private var currentId: Int? = null
    private var fillers: HashSet<Int> = hashSetOf()
    private var generator: RepoLinkGenerator? = null
    private var preferDubStatus: DubStatus? = null
    private var preferStartEpisode: Int? = null
    private var preferStartSeason: Int? = null
    //private val currentIsMovie get() = currentResponse?.isEpisodeBased() == false
    //private val currentHeaderName get() = currentResponse?.name


    private val _page: MutableLiveData<Resource<ResultData>?> =
        MutableLiveData(null)
    val page: LiveData<Resource<ResultData>?> = _page

    private val _episodes: MutableLiveData<Resource<List<ResultEpisode>>?> =
        MutableLiveData(Resource.Loading())
    val episodes: LiveData<Resource<List<ResultEpisode>>?> = _episodes

    private val _movie: MutableLiveData<Resource<Pair<UiText, ResultEpisode>>?> =
        MutableLiveData(null)
    val movie: LiveData<Resource<Pair<UiText, ResultEpisode>>?> = _movie

    private val _episodesCountText: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val episodesCountText: LiveData<UiText?> = _episodesCountText

    private val _trailers: MutableLiveData<List<ExtractedTrailerData>> =
        MutableLiveData(mutableListOf())
    val trailers: LiveData<List<ExtractedTrailerData>> = _trailers

    private val _dubSubSelections: MutableLiveData<List<Pair<UiText?, DubStatus>>> =
        MutableLiveData(emptyList())
    val dubSubSelections: LiveData<List<Pair<UiText?, DubStatus>>> = _dubSubSelections

    private val _rangeSelections: MutableLiveData<List<Pair<UiText?, EpisodeRange>>> =
        MutableLiveData(emptyList())
    val rangeSelections: LiveData<List<Pair<UiText?, EpisodeRange>>> = _rangeSelections

    private val _seasonSelections: MutableLiveData<List<Pair<UiText?, Int>>> =
        MutableLiveData(emptyList())
    val seasonSelections: LiveData<List<Pair<UiText?, Int>>> = _seasonSelections

    private val _recommendations: MutableLiveData<List<SearchResponse>> =
        MutableLiveData(emptyList())
    val recommendations: LiveData<List<SearchResponse>> = _recommendations

    private val _selectedRange: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedRange: LiveData<UiText?> = _selectedRange

    private val _selectedSorting: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedSorting: LiveData<UiText?> = _selectedSorting

    private val _selectedSortingIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedSortingIndex: LiveData<Int> = _selectedSortingIndex

    private val _sortSelections: MutableLiveData<List<Pair<UiText, EpisodeSortType>>> =
        MutableLiveData(emptyList())
    val sortSelections: LiveData<List<Pair<UiText, EpisodeSortType>>> = _sortSelections

    private val _selectedSeason: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedSeason: LiveData<UiText?> = _selectedSeason

    private val _selectedDubStatus: MutableLiveData<UiText?> = MutableLiveData(null)
    val selectedDubStatus: LiveData<UiText?> = _selectedDubStatus

    private val _selectedRangeIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedRangeIndex: LiveData<Int> = _selectedRangeIndex

    private val _selectedSeasonIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedSeasonIndex: LiveData<Int> = _selectedSeasonIndex

    private val _selectedDubStatusIndex: MutableLiveData<Int> = MutableLiveData(-1)
    val selectedDubStatusIndex: LiveData<Int> = _selectedDubStatusIndex

    private val _loadedLinks: MutableLiveData<LinkProgress?> = MutableLiveData(null)
    val loadedLinks: LiveData<LinkProgress?> = _loadedLinks

    private val _resumeWatching: MutableLiveData<ResumeWatchingStatus?> =
        MutableLiveData(null)
    val resumeWatching: LiveData<ResumeWatchingStatus?> = _resumeWatching

    private val _episodeSynopsis: MutableLiveData<String?> = MutableLiveData(null)
    val episodeSynopsis: LiveData<String?> = _episodeSynopsis

    private val _subscribeStatus: MutableLiveData<Boolean?> = MutableLiveData(null)
    val subscribeStatus: LiveData<Boolean?> = _subscribeStatus

    private val _favoriteStatus: MutableLiveData<Boolean?> = MutableLiveData(null)
    val favoriteStatus: LiveData<Boolean?> = _favoriteStatus

    companion object {
        const val TAG = "RVM2"
        //private const val EPISODE_RANGE_SIZE = 20
        //private const val EPISODE_RANGE_OVERLOAD = 30

        private fun List<SeasonData>?.getSeason(season: Int?): SeasonData? {
            if (season == null) return null
            return this?.firstOrNull { it.season == season }
        }

        fun seasonToTxt(seasonData: SeasonData?, season: Int?): UiText? {
            if (season == 0) {
                return txt(R.string.no_season)
            }

            // If displaySeason is null then only show the name!
            return if (seasonData?.name != null && seasonData.displaySeason == null) {
                txt(seasonData.name)
            } else {
                val suffix = seasonData?.name?.let { " $it" } ?: ""
                txt(
                    R.string.season_format,
                    txt(R.string.season),
                    seasonData?.displaySeason ?: season,
                    suffix
                )
            }
        }

        private fun List<SeasonData>?.getSeasonTxt(season: Int?): UiText? =
            seasonToTxt(getSeason(season), season)


        private fun filterName(name: String?): String? {
            if (name == null) return null
            Regex("^[eE]pisode [0-9]*(.*)").find(name)?.groupValues?.get(1)?.let {
                if (it.isEmpty())
                    return null
            }
            return name
        }

        fun singleMap(ep: ResultEpisode): Map<EpisodeIndexer, List<ResultEpisode>> =
            mapOf(
                EpisodeIndexer(DubStatus.None, 0) to listOf(
                    ep
                )
            )

        private fun getRanges(
            allEpisodes: Map<EpisodeIndexer, List<ResultEpisode>>,
            EPISODE_RANGE_SIZE: Int
        ): Map<EpisodeIndexer, List<EpisodeRange>> {
            return allEpisodes.keys.mapNotNull { index ->
                val episodes =
                    allEpisodes[index] ?: return@mapNotNull null // this should never happened

                // fast case
                val EPISODE_RANGE_OVERLOAD = EPISODE_RANGE_SIZE + 10
                if (episodes.size <= EPISODE_RANGE_OVERLOAD) {
                    return@mapNotNull index to listOf(
                        EpisodeRange(
                            0,
                            episodes.size,
                            episodes.minOf { it.episode },
                            episodes.maxOf { it.episode })
                    )
                }

                if (episodes.isEmpty()) {
                    return@mapNotNull null
                }

                val list = mutableListOf<EpisodeRange>()

                val currentEpisode = episodes.first()
                var currentIndex = 0
                val maxIndex = episodes.size
                var targetEpisode = 0
                var currentMin = currentEpisode.episode
                var currentMax = currentEpisode.episode

                while (currentIndex < maxIndex) {
                    val startIndex = currentIndex
                    targetEpisode += EPISODE_RANGE_SIZE
                    while (currentIndex < maxIndex && episodes[currentIndex].episode <= targetEpisode) {
                        val episodeNumber = episodes[currentIndex].episode
                        if (episodeNumber < currentMin) {
                            currentMin = episodeNumber
                        }
                        if (episodeNumber > currentMax) {
                            currentMax = episodeNumber
                        }
                        ++currentIndex
                    }

                    val length = currentIndex - startIndex
                    if (length <= 0) continue
                    list.add(
                        EpisodeRange(
                            startIndex,
                            length,
                            currentMin,
                            currentMax
                        )
                    )
                    currentMin = Int.MAX_VALUE
                    currentMax = Int.MIN_VALUE
                }

                /*var currentMin = Int.MAX_VALUE
                var currentMax = Int.MIN_VALUE
                var currentStartIndex = 0
                var currentLength = 0
                for (ep in episodes) {
                    val episodeNumber = ep.episode
                    if (episodeNumber < currentMin) {
                        currentMin = episodeNumber
                    } else if (episodeNumber > currentMax) {
                        currentMax = episodeNumber
                    }

                    if (++currentLength >= EPISODE_RANGE_SIZE) {
                        list.add(
                            EpisodeRange(
                                currentStartIndex,
                                currentLength,
                                currentMin,
                                currentMax
                            )
                        )
                        currentMin = Int.MAX_VALUE
                        currentMax = Int.MIN_VALUE
                        currentStartIndex += currentLength
                        currentLength = 0
                    }
                }
                if (currentLength > 0) {
                    list.add(
                        EpisodeRange(
                            currentStartIndex,
                            currentLength,
                            currentMin,
                            currentMax
                        )
                    )
                }*/

                index to list
            }.toMap()
        }
    }

    private val _watchStatus: MutableLiveData<WatchType> = MutableLiveData(WatchType.NONE)
    val watchStatus: LiveData<WatchType> get() = _watchStatus

    /**
     * The one follow state the page shows, built from the two places it is actually kept: the
     * watch status in his bookmarks, and the subscription that makes new episodes notify.
     * Following means both, so the button, the bookmark and the bell cannot disagree.
     */
    private val _followStatus = MediatorLiveData<Boolean?>()
    val followStatus: LiveData<Boolean?> get() = _followStatus

    init {
        _followStatus.addSource(_watchStatus) { publishFollowStatus() }
        _followStatus.addSource(_subscribeStatus) { publishFollowStatus() }
    }

    private fun publishFollowStatus() {
        val watch = _watchStatus.value
        if (watch == null) {
            _followStatus.postValue(null)
            return
        }
        // The bookmark is what he sees as "in my list", so it is what the button says. The
        // subscription that makes new episodes notify is written alongside it, never instead.
        _followStatus.postValue(watch != WatchType.NONE)
    }

    /**
     * The follow button's one action, and it is entirely local: it writes the watch status and the
     * subscription together, which is what the bookmark and the bell already read. Nothing in it
     * talks to a tracker, so it works in a build that cannot log into any of them.
     */
    fun setFollowing(
        following: Boolean,
        context: Context?,
        callback: ((Boolean) -> Unit)? = null
    ) {
        val id = currentId ?: return
        val episodeBased = currentResponse?.isEpisodeBased() == true
        if (following) {
            val afterBookmark: (Boolean) -> Unit = {
                if (!episodeBased || _subscribeStatus.value == true) {
                    callback?.invoke(true)
                } else {
                    toggleSubscriptionStatus(context) { subscribed ->
                        callback?.invoke(subscribed == true)
                    }
                }
            }
            if (getResultWatchState(id) == WatchType.NONE) {
                updateWatchStatus(
                    WatchType.WATCHING,
                    context,
                    statusChangedCallback = afterBookmark
                )
            } else {
                afterBookmark(true)
            }
        } else {
            val afterBookmark: (Boolean) -> Unit = {
                if (!episodeBased || _subscribeStatus.value != true) {
                    callback?.invoke(false)
                } else {
                    toggleSubscriptionStatus(context) { callback?.invoke(false) }
                }
            }
            if (getResultWatchState(id) != WatchType.NONE) {
                updateWatchStatus(
                    WatchType.NONE,
                    context,
                    statusChangedCallback = afterBookmark
                )
            } else {
                afterBookmark(true)
            }
        }
    }

    /**
     * The picker's save. The series he chose from the site search becomes the same followed entry
     * the page writes, so the library, the bell and the release bar all read one thing: the
     * bookmark with its watch status, and the subscription that checks for new episodes.
     *
     * The chosen site's page is loaded first, so the new-episode baseline is that site's latest
     * episode and the first background check does not announce the whole back catalogue. Local
     * only: no tracker is logged into.
     */
    fun saveFollowedSeries(
        picked: SearchResponse,
        context: Context?,
        callback: (Boolean) -> Unit
    ) = viewModelScope.launchSafe {
        val saved = try {
            val api = getApiFromNameNull(picked.apiName) ?: APIHolder.getApiFromUrlNull(picked.url)
            // The page is read with a deadline: if the site does not answer, the series is still
            // saved in his list, but without a subscription, because a subscription needs the
            // site's own latest episode as its baseline or its first check would announce the
            // whole back catalogue.
            val loaded = withTimeoutOrNull(30_000) {
                api?.let { APIRepository(it).load(picked.url) }
            }
            val response: LoadResponse =
                when (loaded) {
                    is Resource.Success -> loaded.value
                    else -> LoadResponseFromSearch(
                        name = picked.name,
                        url = picked.url,
                        apiName = picked.apiName,
                        type = picked.type ?: TvType.Movie,
                        posterUrl = picked.posterUrl,
                        score = picked.score,
                        posterHeaders = picked.posterHeaders,
                        uniqueUrl = picked.url,
                        id = picked.id
                    )
                }

            val id = response.getId()
            setResultWatchState(id, WatchType.WATCHING.internalId)
            setBookmarkedData(
                id,
                DataStoreHelper.BookmarkedData(
                    getBookmarkedData(id)?.bookmarkedTime ?: unixTimeMS,
                    id,
                    unixTimeMS,
                    response.name,
                    response.url,
                    response.apiName,
                    response.type,
                    response.posterUrl,
                    response.year,
                    response.syncData,
                    plot = response.plot,
                    score = response.score,
                    tags = response.tags
                )
            )

            if (response is EpisodeResponse) {
                setSubscribedData(
                    id,
                    DataStoreHelper.SubscribedData(
                        getSubscribedData(id)?.subscribedTime ?: unixTimeMS,
                        response.getLatestEpisodes(),
                        id,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        score = response.score,
                        tags = response.tags
                    )
                )
                if (id == currentId) _subscribeStatus.postValue(true)
            }

            if (id == currentId) _watchStatus.postValue(WatchType.WATCHING)
            SubscriptionWorkManager.enqueuePeriodicWork(context)
            MainActivity.reloadLibraryEvent(true)
            true
        } catch (t: Exception) {
            logError(t)
            false
        }
        callback(saved)
    }

    /**
     * The gold bar's boxes for the series on screen: one per season, read from TMDB with no login.
     * The seasons he removed from the bar are kept here, per series, so a removed box stays gone.
     */
    private val _goldBar = MutableLiveData<List<GoldBox>?>(null)
    val goldBar: LiveData<List<GoldBox>?> get() = _goldBar
    private var goldBarJob: Job? = null

    /**
     * Seasons as the information source describes them. A streaming site that lists only one
     * season used to be the whole answer, which shrank a two-season series into one; these keep
     * the real seasons, each with its own count.
     */
    private var linkedSeasons: List<TrackSeason> = emptyList()

    /** The link the seasons above came from, so a new link never inherits the old one's seasons. */
    private var linkedSeasonsFor: String? = null

    private fun seasonLabel(seasonNumber: Int): UiText? {
        val fromSite = (currentResponse as? EpisodeResponse)?.seasonNames.getSeasonTxt(seasonNumber)
        if (fromSite != null) return fromSite
        // One entry per season number: a season the site splits into parts is still one season in
        // this list, so its name is the season's, never a part's.
        val linked = linkedSeasons.firstOrNull { it.number == seasonNumber } ?: return null
        // A season the streaming site does not carry is named, and said to be unavailable here, so
        // its count is never read as episodes he can play on this site.
        val name = txt(R.string.gold_season_prefix, linked.number)
        return txt(R.string.tracking_season_here_format, name, txt(R.string.tracking_not_on_site))
    }

    /** The site's own seasons plus the ones the link knows, each kept on its own. */
    private fun applySeasonSelections() {
        if (currentResponse !is EpisodeResponse) return
        val all = (currentEpisodes.keys.map { it.season } + linkedSeasons.map { it.number })
            .distinct()
            .sorted()
        if (all.isEmpty()) return
        currentSeasons = all
        _seasonSelections.postValue(all.map { seasonLabel(it) to it })
        val indexer = currentIndex ?: return
        _selectedSeasonIndex.postValue(all.indexOf(indexer.season))
        _selectedSeason.postValue(
            if (currentResponse?.isMovie() == true || all.size <= 1) null
            else seasonLabel(indexer.season)
        )
    }

    fun clearGoldBar() {
        goldBarJob?.cancel()
        _goldBar.postValue(null)
    }

    /** The bar already on screen, kept so a site that stops answering does not empty it. */
    private var goldBarKey: String? = null
    private var goldBarContext: android.content.Context? = null
    private var goldBarLoadingFor: String? = null
    private val lastBoxes = mutableMapOf<String, List<GoldBox>>()

    private fun hiddenKey(showKey: String) = "$currentAccount/$GOLD_HIDDEN_SEASONS_KEY/$showKey"

    private fun hiddenSeasons(showKey: String): Set<Int> =
        getKey<String>(hiddenKey(showKey), "seasons")
            ?.split(",")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.toSet()
            ?: emptySet()

    /**
     * The one key this page's tracking is stored under. The bar, the hide and the sheet all ask
     * this, so a hide can never be written under a key the bar does not read.
     */
    private fun showKeyForPage(): String? {
        val response = currentResponse ?: return null
        val id = currentId ?: return null
        val yearfulKey = TrackingLinks.key(id, response.name, response.year) ?: return null
        return TrackingLinks.forPage(id, response.name, response.year)?.first ?: yearfulKey
    }

    /**
     * The extension's own season list, per season: how many episodes the page has for it, and the
     * next one it carries a date for. The bar counts with these, because this is the season he can
     * open; the tracker adds air dates and a finish state on top.
     */
    /**
     * Fills the show-wide episode number where the extension left it out.
     *
     * The offset is the episodes of every season before this one, counted the way the bar counts
     * them: per season, the longest list - a dub is the same episodes again, not a second season.
     * An episode that already carries the number keeps it: the extension knows its own show better
     * than this count does.
     */
    private fun fillTotalEpisodeIndexes(
        episodes: Map<EpisodeIndexer, List<ResultEpisode>>,
    ): Map<EpisodeIndexer, List<ResultEpisode>> {
        if (episodes.values.all { list -> list.all { it.totalEpisodeIndex != null } }) return episodes
        val sizes = HashMap<Int, Int>()
        val firsts = HashMap<Int, Int>()
        episodes.values.forEach { list ->
            list.groupBy { ep -> ep.season ?: ep.seasonIndex ?: 0 }.forEach { (season, eps) ->
                sizes[season] = maxOf(sizes[season] ?: 0, eps.maxOf { it.episode })
                firsts[season] = minOf(firsts[season] ?: Int.MAX_VALUE, eps.minOf { it.episode })
            }
        }
        return episodes.mapValues { (_, list) ->
            list.map { ep ->
                if (ep.totalEpisodeIndex != null) ep
                else {
                    val season = ep.season ?: ep.seasonIndex ?: 0
                    // Two shapes, and the page's own numbers say which one it is. A season whose
                    // numbering starts at 1 counts each season from 1, so the show-wide number is
                    // the earlier seasons plus this one. A page that numbers the whole show in one
                    // run only tags the seasons - season 2 running 25..44 - and its numbers are
                    // already show-wide: adding the earlier seasons read 49 for episode 25.
                    val offset = if ((firsts[season] ?: 1) > 1) 0
                    else sizes.filterKeys { it < season }.values.sum()
                    ep.copy(totalEpisodeIndex = offset + ep.episode)
                }
            }
        }
    }

    /**
     * Episode to season for the page's own episodes, only where the page gives one answer.
     *
     * Two maps: the episode with its name, which tells the seasons apart when both restart at 1,
     * and the episode number alone, which is enough on a one-season page. A number two seasons
     * both use is left out of the second map, and the first map is what saves it.
     */
    private fun seasonOfEpisodeKeys(
        episodes: Map<EpisodeIndexer, List<ResultEpisode>>,
    ): Pair<Map<Pair<Int, String?>, Int>, Map<Int, Int>> {
        val byPair = HashMap<Pair<Int, String?>, MutableSet<Int>>()
        val byNumber = HashMap<Int, MutableSet<Int>>()
        episodes.values.flatten().forEach { ep ->
            val season = ep.season ?: ep.seasonIndex ?: 0
            byPair.getOrPut(ep.episode to ep.name) { mutableSetOf() } += season
            byNumber.getOrPut(ep.episode) { mutableSetOf() } += season
        }
        return byPair.filterValues { it.size == 1 }.mapValues { it.value.first() } to
                byNumber.filterValues { it.size == 1 }.mapValues { it.value.first() }
    }

    /**
     * The whole show's episodes and how many of them are watched, every season together, in one
     * scope.
     *
     * The poster's number is the series' number, and the poster subtracts the watched ones from it
     * when the switch that hides watched episodes is on. Taken from whatever list the page is
     * showing, a season picker left on season 1 gave the poster season 1's count - and pairing that
     * with the open season's watched count read «32 left» on a 22+22 show with 20 left. Both numbers
     * are summed the same way here: per season, the longest list, a dub not being a second season.
     */
    fun seriesEpisodeCounts(): Pair<Int, Int> {
        val totals = HashMap<Int, Int>()
        val watched = HashMap<Int, Int>()
        // The same rule pageSeasons uses: a season-0 list beside a numbered season is the same
        // episodes again, not a season, so the poster must not count it a second time.
        val hasNumberedSeason = currentEpisodes.values.any { list ->
            list.any { (it.season ?: it.seasonIndex ?: 0) > 0 }
        }
        currentEpisodes.values.forEach { list ->
            list.groupBy { ep -> ep.season ?: ep.seasonIndex ?: 0 }.forEach { (season, eps) ->
                if (season > 0 || !hasNumberedSeason) {
                    totals[season] = maxOf(totals[season] ?: 0, eps.size)
                    watched[season] = maxOf(
                        watched[season] ?: 0,
                        eps.count { it.videoWatchState == VideoWatchState.Watched },
                    )
                }
            }
        }
        return totals.values.sum() to watched.values.sum()
    }

    private fun pageSeasons(): Map<Int, PageSeason> {
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<Int, PageSeason>()
        // Each dub is its own list of the same episodes, so every list is counted on its own and
        // the largest wins. Flattened first, a season of 45 in two dubs counted as 90.
        val lists = currentEpisodes.values.toList()
        // Season 0 is "no season" here, and it is season 1 only when the page has no numbered
        // season at all. Folded in beside a real season 1, a specials list larger than the season
        // would inflate it - the count he reads would belong to something he cannot watch as one.
        val hasNumberedSeason = lists.any { list ->
            list.any { (it.season ?: it.seasonIndex ?: 0) > 0 }
        }
        // The episode numbers the numbered lists already carry a date for. An unnumbered list beside
        // a numbered season is usually the same episodes again and was dropped whole - but that is
        // also where a site files the next episode, and dropping it left the bar with no date at all
        // while another series on the same site showed one.
        val numberedDated = lists.flatten()
            .filter { (it.season ?: it.seasonIndex ?: 0) > 0 }
            .mapNotNull { ep -> ep.airDate?.let { ep.episode } }
            .toSet()
        for (list in lists) {
            // Grouped by the season the episode displays, not by the index the extension used to fit
            // several seasons into one list: that index is "something random", and numbering the box
            // by it showed «موسم ٣» where the season picker shows «موسم ١». The display season is
            // also the value the download record stores, so the box's label, its total and his own
            // count all describe one season.
            for ((rawNumber, episodes) in list.groupBy { ep -> ep.season ?: ep.seasonIndex ?: 0 }) {
                if (rawNumber <= 0 && hasNumberedSeason) {
                    // Kept only when it holds the next episode: a dated episode, still ahead, that
                    // the numbered lists do not have. Otherwise it is the same episodes again and
                    // folding it in would inflate a season he can watch as one.
                    val carriesNext = episodes.any { ep ->
                        val at = ep.airDate
                        at != null && at + 86_400_000L > now &&
                                (ep.episode == null || ep.episode !in numberedDated)
                    }
                    if (!carriesNext) continue
                }
                val number = if (rawNumber > 0) rawNumber else 1
                val before = out[number]
                // A date is a day: an episode airing today is still the next one until the day is
                // over, and the box must keep its date on the day it airs.
                val next = episodes
                    .filter { ep -> ep.airDate?.let { it + 86_400_000L > now } == true }
                    .minByOrNull { ep -> ep.airDate ?: Long.MAX_VALUE }
                // The episode and its date travel together. Taking the earliest date of one list and
                // the last episode number of another read «الحلقة ٣ من ٢٢» with episode 5's date.
                val nextPair = listOfNotNull(
                    before?.nextAt?.let { at -> before.nextEpisode to at },
                    next?.let { ep -> ep.episode to ep.airDate },
                ).minByOrNull { it.second ?: Long.MAX_VALUE }
                out[number] = PageSeason(
                    count = maxOf(before?.count ?: 0, episodes.size),
                    nextEpisode = nextPair?.first,
                    nextAt = nextPair?.second,
                    raw = rawNumber,
                    // The number the download record files this season under, decided by the same
                    // helper the record uses: the season the episode itself carries. The record
                    // stores that number and the bar looks the season up by it, so a page whose
                    // extension sets a display season no longer reads «0/24».
                    downloadKey = episodes.firstNotNullOfOrNull { it.season ?: it.seasonIndex }
                        ?: before?.downloadKey
                        ?: com.lagradost.cloudstream3.utils.SeriesStats.downloadSeasonKey(null),
                    // How many of them have aired, so a box with no tracker season behind it can
                    // tell a finished season from one that is still going.
                    // Aired means that day is over, not that its midnight has passed: today's
                    // episode has not aired yet, and a season whose last episode airs today must not
                    // be struck for the whole day.
                    aired = maxOf(
                        before?.aired ?: 0,
                        episodes.count { (it.airDate ?: Long.MAX_VALUE) + 86_400_000L <= now },
                    ),
                )
            }
        }
        return out
    }

    /** True when the read now running could see the page's own episodes. */
    private var goldBarCountedPage = false

    fun loadGoldBar(context: Context?) {
        val response = currentResponse ?: return clearGoldBar()
        val id = currentId ?: return clearGoldBar()
        val ctx = context ?: return clearGoldBar()
        if (!response.isEpisodeBased()) return clearGoldBar()
        // One show, one key: the same series on another site reads the same link and the same
        // hidden seasons, instead of starting over.
        // The yearful key first, then the yearless one, then whatever the yearless name points at.
        val found = TrackingLinks.forPage(id, response.name, response.year)
        val showKey = showKeyForPage() ?: return clearGoldBar()
        val link = found?.second
        // A link he made in the tracking sheet carries the summary on its own, even before any
        // streaming site is followed. Without one the bar stays what it was: for a series he follows.
        if (link == null && followStatus.value != true) return clearGoldBar()
        // A title no site knew is not asked again by this path either; the miss is the whole point.
        if (link == null && TrackingLinks.isMiss(showKey)) return clearGoldBar()
        // The page asks for the bar several times while it fills itself; one load is enough - but a
        // read that began before the page's own episodes arrived cannot count them, so a request
        // that arrives after they are here is a different read and must run.
        val pageReady = currentEpisodes.isNotEmpty()
        if (goldBarLoadingFor == showKey && goldBarJob?.isActive == true &&
            !(pageReady && !goldBarCountedPage)
        ) {
            return
        }

        goldBarJob?.cancel()
        goldBarLoadingFor = showKey
        goldBarJob = viewModelScope.launchSafe {
            // What this read could see when it started, so a later request knows whether it is a
            // repeat or the first read with the page's seasons in hand.
            goldBarCountedPage = currentEpisodes.isNotEmpty()
            val hidden = hiddenSeasons(showKey)
            // No link yet: the pair he asked for links it by itself, Shikimori first and TMDB when
            // Shikimori has nothing. A link he made in the sheet is never replaced, and a title no
            // site knew is left alone for a while instead of being asked on every open.
            val resolved = link ?: if (TrackingLinks.isMiss(showKey)) {
                null
            } else {
                val auto = TrackingSources.autoLink(response.name, response.year)
                auto.link?.also {
                    TrackingLinks.save(showKey, it, TrackingLinks.key(id, response.name, null))
                    removeKey(hiddenKey(showKey), "seasons")
                } ?: run {
                    // Only a real answer that knew nothing is worth remembering; an outage or a
                    // rate limit must not shut the automatic link off for days.
                    if (auto.answered) TrackingLinks.saveMiss(showKey)
                    null
                }
            }
            val linkNow = resolved?.let { "${it.source}:${it.id}" }
            if (linkNow != null && linkNow != linkedSeasonsFor) {
                // A different link: the seasons of the old one are not this show's seasons, and
                // keeping them offered a season this site does not carry.
                linkedSeasonsFor = linkNow
                if (linkedSeasons.isNotEmpty()) {
                    linkedSeasons = emptyList()
                    applySeasonSelections()
                }
            }
            val seasons = if (resolved != null) TrackingSources.seasonsOf(resolved) else emptyList()
            // An empty read is not evidence of no seasons: keep what the link already told us.
            if (seasons.isNotEmpty() && seasons != linkedSeasons) {
                linkedSeasons = seasons
                applySeasonSelections()
            }
            goldBarContext = ctx
            // The seasons on the page are the reference: they are the ones he can open, so they
            // are what the boxes count, whichever site the bar reads.
            val fromPage = pageSeasons()
            // The page's own word on the show, which is the only positive evidence that a season of
            // a show the site still calls returning has really ended.
            val pageEnded = (response as? EpisodeResponse)?.showStatus?.let {
                it == ShowStatus.Completed
            }
            val fresh = if (resolved != null) {
                GoldBarData.boxesForLink(ctx, resolved, hidden, id, fromPage, pageEnded)
            } else emptyList()
            // The poster on this series' card shows the same episode count the bar does: the
            // tracker's own total when the bar has one, the recorded site list otherwise. Recorded
            // here because this is the one place that holds both the page's id and the bar's read.
            runCatching {
                com.lagradost.cloudstream3.utils.SeriesStats.recordTrackerTotal(
                    id,
                    resolved?.let { GoldBarData.totalFor(it) }
                )
            }
            val boxes = if (resolved != null) {
                fresh.ifEmpty {
                    // The site did not answer: the bar keeps what it last showed, marked as the
                    // last thing we knew rather than passed off as current.
                    lastBoxes[showKey]
                        ?.filter { it.key != STALE_BOX_KEY && it.key !in hidden }
                        ?.takeIf { it.isNotEmpty() }
                        ?.plus(
                        GoldBox(
                            key = STALE_BOX_KEY,
                            text = ctx.getString(R.string.tracking_stale_bar),
                            next = false,
                            finished = false,
                            tmdb = resolved.source == TrackSource.TMDB,
                        )
                    ) ?: emptyList()
                }
            } else {
                GoldBarData.boxes(ctx, response.name, response.year, hidden, id, fromPage, pageEnded)
            }
            // Only a real reading is kept; the marked fallback must not become the new truth, or
            // every failed refresh would add another «آخر قراءة معروفة» box.
            // The TMDB note is a message, not a reading: kept here it would come back later as the
            // last known reading while TMDB is answering fine.
            if (fresh.isNotEmpty() && fresh.none { it.isNoteBox }) {
                lastBoxes[showKey] = fresh
            }
            goldBarKey = showKey
            _goldBar.postValue(boxes)
            goldBarLoadingFor = null
        }
    }

    /** The series on screen, so the tracking sheet can search for it by the name he sees. */
    fun currentSeriesName(): String? = currentResponse?.name

    /** He picked an entry in the tracking sheet: from now on the summary reads from that entry. */
    fun saveTrackingLink(hit: TrackHit) {
        val showKey = showKeyForPage() ?: return
        val before = TrackingLinks.of(showKey)
        val link = TrackLink(hit.source, hit.id, hit.title)
        TrackingLinks.save(showKey, link, TrackingLinks.key(currentId, currentResponse?.name, null))
        // Picking an entry is a deliberate act, so whatever he had hidden on this show comes back -
        // a different entry's seasons are not this one's, and picking the same entry again has to
        // bring the bar back: hiding the last box was otherwise a one-way door, with nothing left on
        // screen to undo it.
        if (before?.encode() != link.encode() || hiddenSeasons(showKey).isNotEmpty()) {
            removeKey(hiddenKey(showKey), "seasons")
        }
        lastBoxes.remove(showKey)
        goldBarKey = null
    }

    /**
     * Which sites this series is already followed on, as site name to the entry id. The picker
     * marks those sites and offers to stop following on that one site only.
     */
    fun followedSitesForCurrent(): Map<String, Int> {
        val response = currentResponse ?: return emptyMap()
        val name = response.name.trim()
        return getAllBookmarkedData()
            .filter { entry ->
                entry.id != null &&
                        entry.name.trim().equals(name, ignoreCase = true) &&
                        // A remake with the same name is a different show, so the year has to
                        // agree; a page without one falls back to the name alone.
                        (response.year == null || entry.year == null || entry.year == response.year)
            }
            .mapNotNull { entry -> entry.id?.let { entry.apiName to it } }
            .toMap()
    }

    /** Stops following on one site: that site's bookmark and its subscription, nothing else. */
    fun unfollowOnSite(id: Int, callback: (Boolean) -> Unit) {
        deleteBookmarkedData(id)
        removeSubscribedData(id)
        if (id == currentId) {
            _watchStatus.postValue(WatchType.NONE)
            _subscribeStatus.postValue(false)
        }
        MainActivity.reloadLibraryEvent(true)
        callback(true)
    }

    /** Removes one season's box from the bar, and only that one. */
    fun hideGoldSeason(key: Int) {
        val showKey = showKeyForPage() ?: return
        // The cut and stale boxes are notes, not seasons; hiding one would only bring it back.
        // Every real season's key is positive, TMDB's and Kitsu's included.
        if (isNoteKey(key)) return
        val hidden = hiddenSeasons(showKey).toMutableSet()
        hidden += key
        setKey(hiddenKey(showKey), "seasons", hidden.joinToString(","))
        lastBoxes[showKey] = lastBoxes[showKey]?.filter { it.key != key } ?: emptyList()
        // The red box belongs to whichever season airs next among the ones still shown, so hiding
        // the airing season has to hand it over straight away - the flag and the position both. The
        // list is drawn airing box first, and posting it in its old order showed a struck season at
        // the front of the collapsed bar until the reload landed, and for good if that reload failed.
        val now = System.currentTimeMillis()
        val left = _goldBar.value?.filter { it.key != key } ?: emptyList()
        // The same box the rebuilt bar colours: the one that airs next. A season that has not
        // started carries a highlight instead, and the bar never gives it the red, so neither does
        // this - for a moment it did.
        val nextKey = left
            .filter { it.countdownAt != null && (it.countdownAt ?: 0L) > now && it.highlight == null }
            .minByOrNull { it.countdownAt ?: Long.MAX_VALUE }
            ?.key
        _goldBar.postValue(
            left.sortedBy { if (it.key == nextKey) 0 else 1 }
                .map { it.copy(next = it.key == nextKey) }
        )
        goldBarLoadingFor = null
        goldBarContext?.let { loadGoldBar(it) }
    }

    private val _selectPopup: MutableLiveData<SelectPopup?> = MutableLiveData(null)
    val selectPopup: LiveData<SelectPopup?> = _selectPopup

    fun updateWatchStatus(
        status: WatchType,
        context: Context?,
        loadResponse: LoadResponse? = null,
        statusChangedCallback: ((statusChanged: Boolean) -> Unit)? = null
    ) {
        val (response, currentId) = loadResponse?.let { load ->
            (load to load.getId())
        } ?: ((currentResponse ?: return) to (currentId ?: return))

        val currentStatus = getResultWatchState(currentId)

        // If the current status is "NONE" and the new status is not "NONE",
        // fetch the bookmarked data to check for duplicates, otherwise set this
        // to an empty list, so that we don't show the duplicate warning dialog,
        // but we still want to update the current bookmark and refresh the data anyway.
        val bookmarkedData = if (currentStatus == WatchType.NONE && status != WatchType.NONE) {
            getAllBookmarkedData()
        } else emptyList()

        checkAndWarnDuplicates(
            context,
            LibraryListType.BOOKMARKS,
            CheckDuplicateData(
                name = response.name,
                year = response.year,
                syncData = response.syncData,
            ),
            bookmarkedData
        ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
            if (!shouldContinue) return@checkAndWarnDuplicates

            if (duplicateIds.isNotEmpty()) {
                duplicateIds.forEach { duplicateId ->
                    deleteBookmarkedData(duplicateId)
                }
            }

            setResultWatchState(currentId, status.internalId)

            // We don't need to store if WatchType.NONE.
            // The key is removed in setResultWatchState, we don't want to
            // re-add it again here if it was just removed.
            if (status != WatchType.NONE) {
                val current = getBookmarkedData(currentId)

                setBookmarkedData(
                    currentId,
                    DataStoreHelper.BookmarkedData(
                        current?.bookmarkedTime ?: unixTimeMS,
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        tags = response.tags,
                        score = response.score
                    )
                )
            }

            if (currentStatus != status) {
                MainActivity.bookmarksUpdatedEvent(true)
                MainActivity.reloadLibraryEvent(true)
            }

            _watchStatus.postValue(status)

            statusChangedCallback?.invoke(true)
        }
    }

    private fun startChromecast(
        activity: Activity?,
        result: ResultEpisode,
        isVisible: Boolean = true
    ) {
        if (activity == null) return
        loadLinks(
            result,
            isVisible = isVisible,
            sourceTypes = LOADTYPE_CHROMECAST,
            isCasting = true
        ) { data ->
            startChromecast(activity, result, data.links, data.subs, 0)
        }
    }

    /**
     * Toggles the subscription status of an item.
     *
     * @param context The context to use for operations.
     * @param statusChangedCallback A callback that is invoked when the subscription status changes.
     *        It provides the new subscription status (true if subscribed, false if unsubscribed, null if action was canceled).
     */
    fun toggleSubscriptionStatus(
        context: Context?,
        statusChangedCallback: ((newStatus: Boolean?) -> Unit)? = null
    ) {
        val isSubscribed = _subscribeStatus.value ?: return
        val response = currentResponse ?: return
        val currentId = currentId ?: return

        // This might be a bit confusing, but even if the loadresponse is not a EpisodeResponse
        // _subscribeStatus might be true.

        if (isSubscribed) {
            removeSubscribedData(currentId)
            statusChangedCallback?.invoke(false)
            _subscribeStatus.postValue(if (response is EpisodeResponse) false else null)
            MainActivity.reloadLibraryEvent(true)
        } else {
            if (response !is EpisodeResponse) {
                return
            }
            checkAndWarnDuplicates(
                context,
                LibraryListType.SUBSCRIPTIONS,
                CheckDuplicateData(
                    name = response.name,
                    year = response.year,
                    syncData = response.syncData,
                ),
                getAllSubscriptions(),
            ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
                if (!shouldContinue) {
                    statusChangedCallback?.invoke(null)
                    return@checkAndWarnDuplicates
                }

                if (duplicateIds.isNotEmpty()) {
                    duplicateIds.forEach { duplicateId ->
                        removeSubscribedData(duplicateId)
                    }
                }

                val current = getSubscribedData(currentId)

                setSubscribedData(
                    currentId,
                    DataStoreHelper.SubscribedData(
                        current?.subscribedTime ?: unixTimeMS,
                        response.getLatestEpisodes(),
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        score = response.score,
                        tags = response.tags
                    )
                )

                _subscribeStatus.postValue(true)
                statusChangedCallback?.invoke(true)
                MainActivity.reloadLibraryEvent(true)
            }
        }
    }

    private fun getMeta(
        episode: ResultEpisode,
        titleName: String,
        apiName: String,
        currentPoster: String?,
        currentIsMovie: Boolean,
        tvType: TvType,
    ): DownloadObjects.DownloadEpisodeMetadata {
        return DownloadObjects.DownloadEpisodeMetadata(
            episode.id,
            episode.parentId,
            sanitizeFilename(titleName),
            apiName,
            episode.poster ?: currentPoster,
            episode.name,
            if (currentIsMovie) null else episode.season,
            if (currentIsMovie) null else episode.episode,
            tvType,
        )
    }


    /**
     * Toggles the favorite status of an item.
     *
     * @param context The context to use.
     * @param statusChangedCallback A callback that is invoked when the favorite status changes.
     *        It provides the new favorite status (true if added to favorites, false if removed, null if action was canceled).
     */
    fun toggleFavoriteStatus(
        context: Context?,
        statusChangedCallback: ((newStatus: Boolean?) -> Unit)? = null
    ) {
        val isFavorite = _favoriteStatus.value ?: return
        val response = currentResponse ?: return

        val currentId = currentId ?: return

        if (isFavorite) {
            removeFavoritesData(currentId)
            statusChangedCallback?.invoke(false)
            _favoriteStatus.postValue(false)
            MainActivity.reloadLibraryEvent(true)
        } else {
            checkAndWarnDuplicates(
                context,
                LibraryListType.FAVORITES,
                CheckDuplicateData(
                    name = response.name,
                    year = response.year,
                    syncData = response.syncData,
                ),
                getAllFavorites(),
            ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
                if (!shouldContinue) {
                    statusChangedCallback?.invoke(null)
                    return@checkAndWarnDuplicates
                }

                if (duplicateIds.isNotEmpty()) {
                    duplicateIds.forEach { duplicateId ->
                        removeFavoritesData(duplicateId)
                    }
                }

                val current = getFavoritesData(currentId)

                setFavoritesData(
                    currentId,
                    DataStoreHelper.FavoritesData(
                        current?.favoritesTime ?: unixTimeMS,
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        score = response.score,
                        tags = response.tags
                    )
                )

                _favoriteStatus.postValue(true)
                statusChangedCallback?.invoke(true)
                MainActivity.reloadLibraryEvent(true)
            }
        }
    }

    @MainThread
    private fun checkAndWarnDuplicates(
        context: Context?,
        listType: LibraryListType,
        checkDuplicateData: CheckDuplicateData,
        data: List<DataStoreHelper.LibrarySearchResponse>,
        checkDuplicatesCallback: (shouldContinue: Boolean, duplicateIds: List<Int?>) -> Unit
    ) {
        val whitespaceRegex = "\\s+".toRegex()
        fun normalizeString(input: String): String {
            /**
             * Trim the input string and replace consecutive spaces with a single space.
             * This covers some edge-cases where the title does not match exactly across providers,
             * and one provider has the title with an extra whitespace. This is minor enough that
             * it should still match in this case.
             */
            return input.trim().replace(whitespaceRegex, " ")
        }

        val syncData = checkDuplicateData.syncData

        val imdbId = getImdbIdFromSyncData(syncData)
        val tmdbId = getTMDbIdFromSyncData(syncData)
        val malId = syncData?.get(AccountManager.malApi.idPrefix)
        val aniListId = syncData?.get(AccountManager.aniListApi.idPrefix)
        val normalizedName = normalizeString(checkDuplicateData.name)
        val year = checkDuplicateData.year

        val duplicateEntries = data.filter { it: DataStoreHelper.LibrarySearchResponse ->
            val librarySyncData = it.syncData
            val yearCheck = year == it.year || year == null || it.year == null

            val checks = listOf(
                { imdbId != null && getImdbIdFromSyncData(librarySyncData) == imdbId },
                { tmdbId != null && getTMDbIdFromSyncData(librarySyncData) == tmdbId },
                { malId != null && librarySyncData?.get(AccountManager.malApi.idPrefix) == malId },
                { aniListId != null && librarySyncData?.get(AccountManager.aniListApi.idPrefix) == aniListId },
                { normalizedName == normalizeString(it.name) && yearCheck }
            )

            checks.any { it() }
        }

        if (duplicateEntries.isEmpty() || context == null) {
            checkDuplicatesCallback.invoke(true, emptyList())
            return
        }

        val replaceMessage = if (duplicateEntries.size > 1) {
            R.string.duplicate_replace_all
        } else R.string.duplicate_replace

        val message = if (duplicateEntries.size == 1) {
            val list = when (listType) {
                LibraryListType.BOOKMARKS -> getResultWatchState(
                    duplicateEntries[0].id ?: 0
                ).stringRes

                LibraryListType.FAVORITES -> R.string.favorites_list_name
                LibraryListType.SUBSCRIPTIONS -> R.string.subscription_list_name
            }

            context.getString(
                R.string.duplicate_message_single,
                "${normalizeString(duplicateEntries[0].name)} (${context.getString(list)}) — ${duplicateEntries[0].apiName}"
            )
        } else {
            val bulletPoints = duplicateEntries.joinToString("\n") {
                val list = when (listType) {
                    LibraryListType.BOOKMARKS -> getResultWatchState(it.id ?: 0).stringRes
                    LibraryListType.FAVORITES -> R.string.favorites_list_name
                    LibraryListType.SUBSCRIPTIONS -> R.string.subscription_list_name
                }

                "• ${it.apiName}: ${normalizeString(it.name)} (${context.getString(list)})"
            }

            context.getString(R.string.duplicate_message_multiple, bulletPoints)
        }

        val builder: AlertDialog.Builder = AlertDialog.Builder(context)

        val dialogClickListener =
            DialogInterface.OnClickListener { _, which ->
                when (which) {
                    DialogInterface.BUTTON_POSITIVE -> {
                        checkDuplicatesCallback.invoke(true, emptyList())
                    }

                    DialogInterface.BUTTON_NEGATIVE -> {
                        checkDuplicatesCallback.invoke(false, emptyList())
                    }

                    DialogInterface.BUTTON_NEUTRAL -> {
                        checkDuplicatesCallback.invoke(true, duplicateEntries.map { it.id })
                    }
                }
            }

        builder.setTitle(R.string.duplicate_title)
            .setMessage(message)
            .setPositiveButton(R.string.duplicate_add, dialogClickListener)
            .setNegativeButton(R.string.duplicate_cancel, dialogClickListener)
            .setNeutralButton(replaceMessage, dialogClickListener)
            .show().setDefaultFocus()
    }

    private fun getImdbIdFromSyncData(syncData: Map<String, String>?): String? {
        return safe {
            val imdbId = readIdFromString(
                syncData?.get(AccountManager.simklApi.idPrefix)
            )[SimklSyncServices.Imdb]
            if (imdbId == "null") null else imdbId
        }
    }

    private fun getTMDbIdFromSyncData(syncData: Map<String, String>?): String? {
        return safe {
            val tmdbId = readIdFromString(
                syncData?.get(AccountManager.simklApi.idPrefix)
            )[SimklSyncServices.Tmdb]
            if (tmdbId == "null") null else tmdbId
        }
    }

    private fun startChromecast(
        activity: Activity?,
        result: ResultEpisode,
        links: List<ExtractorLink>,
        subs: List<SubtitleData>,
        startIndex: Int,
    ) {
        if (activity == null) return
        val response = currentResponse ?: return
        val eps = currentEpisodes[currentIndex ?: return] ?: return
        // ResultEpisode.index spans all seasons; Cast indexes this season's list.
        val castEpisodeIndex = eps.indexOfFirst { it.id == result.id }
        if (castEpisodeIndex < 0) return

        // Main needed because getCastSession needs to be on main thread
        main {
            activity.getCastSession()?.startCast(
                response.apiName,
                response.isMovie(),
                response.name,
                response.posterUrl,
                castEpisodeIndex,
                eps,
                links,
                subs,
                startTime = result.getRealPosition(),
                startIndex = startIndex
            )
        }
    }

    /** What the flow already picked, kept while the device list is up. */
    private data class PendingCast(
        val episode: ResultEpisode,
        val links: List<ExtractorLink>,
        val subs: List<SubtitleData>,
        val index: Int
    )

    private var pendingCast: PendingCast? = null
    private var pendingCastTimeout: Job? = null

    /** True while the device list is the thing on screen, so a cast state change is not a failure. */
    private var awaitingDevicePicker = false

    private val _castDevicePickerRequest = MutableLiveData<Boolean>()
    val castDevicePickerRequest: LiveData<Boolean> = _castDevicePickerRequest

    /**
     * The ordered cast flow: pick the episode, pick the server and quality, then pick where it
     * goes. Every step reuses a picker the app already has, and the link row is already a server
     * and a quality in one tap. None of it needs a session: only the last step does.
     */
    fun startCastFlow() {
        viewModelScope.launchSafe {
            // The list on screen is the freshest watch state there is: currentEpisodes still holds
            // what the page was loaded with, so a sheet built from it would show an episode he has
            // since watched as unwatched, which is the disagreement this sheet exists to avoid.
            val shown = (episodes.value as? Resource.Success)?.value
            val seasonIndex = currentIndex
            val list = shown?.takeIf { it.isNotEmpty() } ?: seasonIndex?.let { currentEpisodes[it] }
            if (list.isNullOrEmpty()) {
                // Nothing to cast from this page: say so instead of doing nothing.
                showToast(activity, R.string.cast_nothing_to_cast)
                return@launchSafe
            }

            // The season's own first episode, not the first of the range on screen: a season
            // split into ranges would otherwise number its second half from one again.
            val season = seasonIndex?.let { currentEpisodes[it] }
            val base = CastEpisodeSheetViews.base(season, list)
            showCastEpisodeSheet(list, base) { episode ->
                // Downloaded: the file is the source, so there is no server and no quality to
                // pick and the chooser is not opened at all. The television is fed the file over
                // the phone's own server, and nothing is fetched from the site.
                if (activity?.let { DownloadedFile.finishedPath(it, episode.id) } != null) {
                    startDlnaCast(episode, emptyList(), emptyList(), 0)
                    return@showCastEpisodeSheet
                }
                acquireSingleLink(
                    episode,
                    LOADTYPE_CHROMECAST,
                    txt(R.string.cast_pick_source),
                    isCasting = true
                ) { (linkResult, linkIndex) ->
                    // A5: nothing from the source, but the episode is on the phone, so the cast
                    // is still offered: it plays from the file.
                    if (linkResult.links.isEmpty()) {
                        if (activity?.let { DownloadedFile.finishedPath(it, episode.id) } != null) {
                            startDlnaCast(episode, emptyList(), emptyList(), 0)
                        } else {
                            // Nothing to cast at all: the output sheet would only offer choices
                            // that fail inside the receiver, so it is not opened.
                            showToast(activity, R.string.cast_nothing_to_cast)
                        }
                    } else {
                        showCastOutputChoice(episode, linkResult.links, linkResult.subs, linkIndex)
                    }
                }
            }
        }
    }

    /**
     * The episode list the cast flow starts from.
     *
     * Numbered by the series, not by the site: the position inside the season is the number he
     * thinks in, while a site's own number can be absolute, offset or missing. The switch hides
     * the episodes already watched and opens where the list's own switch is, and the episode he
     * is on, on the television when a cast is up and otherwise where he left off, is the row in
     * colour.
     */
    private fun showCastEpisodeSheet(
        episodes: List<ResultEpisode>,
        base: Int?,
        onPick: (ResultEpisode) -> Unit
    ) {
        val act = activity ?: return
        val view = LayoutInflater.from(act).inflate(R.layout.dialog_cast_episodes, null)
        val list = view.findViewById<LinearLayout>(R.id.cast_episode_list)
        val empty = view.findViewById<TextView>(R.id.cast_episode_empty)
        val hideWatched = view.findViewById<CheckBox>(R.id.cast_episode_hide_watched)
        val scroll = view.findViewById<android.view.View>(R.id.cast_episode_scroll)
        val onNow = episodeOnNowId()

        val dialog = AlertDialog.Builder(act)
            .setTitle(R.string.cast_pick_episode)
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .create()

        fun render() {
            CastEpisodeSheetViews.rows(
                context = act,
                list = list,
                scroll = scroll,
                empty = empty,
                episodes = episodes,
                base = base,
                hideWatched = hideWatched.isChecked,
                onNow = onNow
            ) { episode ->
                dialog.dismiss()
                onPick(episode)
            }
        }

        // The list's own switch, seen from here: toggling either place changes both, and the list
        // behind the sheet re-renders through setEpisodeOptions rather than quietly disagreeing.
        hideWatched.isChecked = EpisodeViewOptions.hideWatched
        hideWatched.setOnCheckedChangeListener { _, checked ->
            setEpisodeOptions(
                checked,
                EpisodeViewOptions.hideImages,
                EpisodeViewOptions.hideDescription
            )
            render()
        }
        render()
        dialog.show()
    }

    /**
     * The episode he is on, by the same rule everywhere: the one on the television when a cast is
     * live, otherwise the one the page would resume from. Nothing is guessed: a Chromecast session
     * whose data cannot be read colours nothing rather than the wrong row.
     */
    fun episodeOnNowId(): Int? {
        if (activity?.getCastSession() != null) return chromecastEpisodeId()
        if (DlnaRemote.isLive()) return DlnaQueue.currentEpisode()?.id
        return resumeWatching.value?.result?.id
    }

    /**
     * The episode on the Chromecast, read from the session's own custom data: the app already
     * writes the episode list and the current index there, so this is the same answer the
     * notification's controls use rather than a second guess.
     */
    private fun chromecastEpisodeId(): Int? = runCatching {
        val act = activity ?: return@runCatching null
        val client = CastContext.getSharedInstance(act).sessionManager.currentCastSession
            ?.remoteMediaClient ?: return@runCatching null
        val data = client.mediaInfo?.customData?.toString() ?: return@runCatching null
        val holder = parseJson<MetadataHolder>(data)
        holder.episodes.getOrNull(holder.currentEpisodeIndex)?.id
    }.getOrNull()

    /**
     * The episode list's switches, changed from the list itself or from the cast sheet. One place
     * saves them and tells the screen, so the two views of the same setting cannot drift apart.
     */
    fun setEpisodeOptions(hideWatched: Boolean, hideImages: Boolean, hideDescription: Boolean) {
        EpisodeViewOptions.save(hideWatched, hideImages, hideDescription)
        _episodeOptionsChanged.value = System.currentTimeMillis()
    }

    private val _episodeOptionsChanged = MutableLiveData(0L)
    val episodeOptionsChanged: LiveData<Long> = _episodeOptionsChanged

    /**
     * Where it plays. Chromecast goes out at once when there is a session; when there is none the
     * app's device list does the connecting and the cast follows the session up. DLNA has its own
     * television list. While a session is up, this step also offers disconnecting from it, which
     * is otherwise unreachable from inside the app.
     */
    private fun showCastOutputChoice(
        episode: ResultEpisode,
        links: List<ExtractorLink>,
        subs: List<SubtitleData>,
        index: Int
    ) {
        val connected = activity?.getCastSession() != null
        val options = mutableListOf(
            txt(R.string.cast_output_chromecast),
            txt(R.string.cast_output_dlna),
            txt(R.string.cast_output_play_here)
        )
        if (connected) options.add(txt(R.string.cast_output_disconnect))

        postPopup(txt(R.string.cast_pick_output), options) { outputChoice ->
            when (outputChoice) {
                0 -> {
                    val act = activity
                    if (act != null && !isCastAvailable(act)) {
                        // No Cast on this device: say so instead of dropping back to this menu.
                        showToast(act, R.string.cast_unavailable)
                    } else if (act?.getCastSession() != null) {
                        startChromecast(act, episode, links, subs, index)
                    } else {
                        pendingCast = PendingCast(episode, links, subs, index)
                        awaitingDevicePicker = true
                        armPendingCastTimeout()
                        _castDevicePickerRequest.postValue(true)
                    }
                }
                1 -> startDlnaCast(episode, links, subs, index)
                2 -> playHere(episode, links, subs, index)
                3 -> disconnectCast()
                // Dismissed: nothing plays, the same as closing any other picker here.
                else -> Unit
            }
        }
    }

    /** Whether this device can cast at all, which is not the same as having a session up. */
    private fun isCastAvailable(act: Activity): Boolean =
        runCatching { CastContext.getSharedInstance(act) }.getOrNull() != null

    /** The television list for DLNA, with the row he already chose travelling with it. */
    private fun startDlnaCast(
        episode: ResultEpisode,
        links: List<ExtractorLink>,
        subs: List<SubtitleData>,
        index: Int
    ) {
        val act = activity ?: return
        // The DLNA remote has its own switch: off means the remote is never opened, so the
        // episode plays on the phone as it would with no TV on the network. The picker still
        // offers the row, and this says why it did nothing rather than dropping it silently.
        if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.DLNA_REMOTE
            )
        ) {
            showToast(act, R.string.dlna_remote_off)
            return
        }
        val link = links.getOrNull(index)
        // A5: an episode already downloaded is offered to the television even when the source
        // gave nothing at all, because the file is here and no source is needed to play it.
        val downloaded = DownloadedFile.finishedPath(act, episode.id)
        if (link == null && downloaded == null) return
        val queueLink = link ?: ExtractorLink(
            source = "download",
            name = "download",
            url = downloaded ?: return,
            referer = "",
            quality = Qualities.Unknown.value,
            type = ExtractorLinkType.VIDEO
        )
        // A downloaded episode goes to the television from the file on the phone, so no source is
        // asked for anything. Otherwise: a television sends no Referer and no User-Agent and his
        // sources refuse those, so the stream is served from this phone. Without an address on the
        // local network there is nothing to serve it on, and that is said here rather than sent to
        // fail.
        val localFile = downloaded
        if (localFile == null && link != null && !DlnaRemote.canServe(link.url)) {
            showToast(act, R.string.dlna_link_not_castable)
            return
        }
        // One subtitle: the first the source offered. The flow has no language step, and a cast
        // with none at all cannot be changed from the remote afterwards.
        val subtitle = subs.firstOrNull()
        // The television has no Next of its own, so the episodes around this one travel with it.
        val indexNow = currentIndex
        if (indexNow == null) {
            // The queue is built from the episode list, and there is no current row: pressing the
            // television used to do nothing at all and say nothing, which reads as a broken button.
            showToast(act, R.string.dlna_episode_unknown)
            return
        }
        currentEpisodes[indexNow]?.let { season ->
            val queue = season.map { queued ->
                DlnaQueue.Item(
                    queued,
                    act.getNameFull(queued.name, queued.episode, queued.season)
                        ?: queued.name ?: "Episode ${queued.episode}"
                )
            }
            DlnaQueue.set(
                queue,
                season.indexOfFirst { it.id == episode.id },
                queueLink,
                subtitle?.name
            )
        }
        act.startActivity(
            DlnaDiscoveryActivity.intent(
                act,
                link?.url ?: localFile ?: return,
                act.getNameFull(episode.name, episode.episode, episode.season),
                subtitle?.url,
                subtitle?.mimeType,
                link?.getAllHeaders() ?: emptyMap(),
                localFile,
                // The link's own type travels with the cast: the set is told what it is instead of
                // being handed an mp4 name and an mp4 type for whatever the source served.
                link?.type
            )
        )
    }

    /** Play here, with the server and quality he already picked, so the player does not ask twice. */
    private fun playHere(
        episode: ResultEpisode,
        links: List<ExtractorLink>,
        subs: List<SubtitleData>,
        index: Int
    ) {
        val link = links.getOrNull(index) ?: return
        val act = activity ?: return
        // The player gets the whole season pinned on this row, so its own next and previous work.
        val season = currentEpisodes[currentIndex ?: return] ?: return
        val at = season.indexOfFirst { it.id == episode.id }.takeIf { it >= 0 } ?: return
        val generator = FixedLinkGenerator(season, at, link, subs)
        // Kept before the player opens: if the process is killed while he is away, this is what
        // puts him back on this series instead of on the page behind the player.
        PlaybackResume.remember(currentResponse?.apiName, currentResponse?.url, currentResponse?.name)
        act.navigate(
            R.id.global_to_navigation_player,
            GeneratorPlayer.newInstance(
                generator,
                at,
                HashMap(currentResponse?.syncData ?: emptyMap())
            )
        )
    }

    /** Drop the session he is on, and say what actually happened rather than assuming it. */
    private fun disconnectCast() {
        val act = activity ?: return
        val session = act.getCastSession() ?: return
        runCatching {
            CastContext.getSharedInstance(act)?.sessionManager?.endCurrentSession(true)
        }
        viewModelScope.launchSafe {
            var ended = false
            var waited = 0L
            while (waited < 3_000L) {
                if (act.getCastSession() == null) {
                    ended = true
                    break
                }
                delay(150L)
                waited += 150L
            }
            showToast(
                act,
                if (ended) R.string.cast_disconnected else R.string.cast_disconnect_failed
            )
        }
    }

    /**
     * A pending cast is only worth keeping while he is picking a device: it expires, and it goes
     * when the page goes, so a later connection cannot fire an episode he chose long ago.
     */
    private fun armPendingCastTimeout() {
        pendingCastTimeout?.cancel()
        pendingCastTimeout = viewModelScope.launchSafe {
            delay(90_000L)
            pendingCast = null
        }
    }

    private fun clearPendingCast() {
        pendingCast = null
        awaitingDevicePicker = false
        pendingCastTimeout?.cancel()
        pendingCastTimeout = null
    }

    /** The page put the device list up. */
    fun consumeCastDevicePickerRequest() {
        _castDevicePickerRequest.postValue(false)
    }

    /**
     * The device list closed. [picked] says whether a device was chosen; when he backed out, the
     * flow goes back to the same question with the same episode and source.
     */
    fun onCastDevicePickerClosed(picked: Boolean) {
        awaitingDevicePicker = false
        val pending = pendingCast ?: return
        if (picked) return // the session coming up sends it
        clearPendingCast()
        showCastOutputChoice(pending.episode, pending.links, pending.subs, pending.index)
    }

    /**
     * A session came up: if the flow was waiting for one, it goes now. A state that is neither
     * connected nor on its way means the connection is dead, so a pending cast goes with it rather
     * than firing hours later on some other television. While the device list is open that is not
     * a failure, it is the state the list is in.
     */
    fun onCastStateChanged(state: Int) {
        when (state) {
            CastState.CONNECTED -> {
                val pending = pendingCast ?: return
                clearPendingCast()
                startChromecast(activity, pending.episode, pending.links, pending.subs, pending.index)
            }
            CastState.NOT_CONNECTED, CastState.NO_DEVICES_AVAILABLE -> {
                if (!awaitingDevicePicker) clearPendingCast()
            }
        }
    }

    /** The connection failed, so the pending cast is dead rather than waiting forever. */
    fun onCastSessionFailed() {
        if (pendingCast == null) return
        clearPendingCast()
        showToast(activity, R.string.cast_connect_failed)
    }

    override fun onCleared() {
        clearPendingCast()
        super.onCleared()
    }

    fun cancelLinks() {
        currentLoadLinkJob?.cancel()
        currentLoadLinkJob = null
        _loadedLinks.postValue(null)
    }

    fun postPopup(text: UiText, options: List<UiText>, callback: suspend (Int?) -> Unit) {
        _selectPopup.postValue(
            SelectPopup.SelectText(
                text,
                options
            ) { value ->
                viewModelScope.launchSafe {
                    _selectPopup.postValue(null)
                    callback.invoke(value)
                }
            }
        )
    }

    @JvmName("postPopupArray")
    private fun postPopup(
        text: UiText,
        options: List<Pair<UiText, Int>>,
        callback: suspend (Int?) -> Unit
    ) {
        _selectPopup.postValue(
            SelectPopup.SelectArray(
                text,
                options,
            ) { value ->
                viewModelScope.launchSafe {
                    _selectPopup.postValue(null)
                    callback.invoke(value)
                }
            }
        )
    }

    private fun loadLinks(
        result: ResultEpisode,
        isVisible: Boolean,
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_ALL,
        clearCache: Boolean = false,
        isCasting: Boolean = false,
        work: suspend (CoroutineScope.(LinkLoadingResult) -> Unit)
    ) {
        currentLoadLinkJob?.cancel()
        currentLoadLinkJob = ioSafe {
            val parentJob = this.coroutineContext.job
            launch {
                val links = loadLinks(
                    result,
                    isVisible = isVisible,
                    sourceTypes = sourceTypes,
                    clearCache = clearCache,
                    isCasting = isCasting
                )
                // Cancel child = skip link loading
                // Cancel parent = dismiss dialog
                if (parentJob.isCancelled) {
                    return@launch
                }
                work(links)
            }
        }
    }

    private var currentLoadLinkJob: Job? = null

    /** How long one server gets to answer with a file size in the download picker. */
    private val SIZE_LOOKUP_MS = 6_000L

    /** Sizes already learned, so a row keeps its number without asking again. */
    private val knownLinkSizes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The sizes for these rows. A short bounded wait so the first open has its numbers, and
     * whatever is slower than that keeps running in the background and is there next time. The
     * lookups are not cancelled by a later open, so a slow host still lands eventually.
     */
    private suspend fun linkSizes(
        links: List<ExtractorLink>,
        waitMs: Long = 1_500L
    ): List<Long?> {
        // The switch is about the lookup itself: off means no request per link is made, so the
        // list shows no sizes rather than showing them and hiding the switch.
        if (!com.lagradost.cloudstream3.utils.FeatureFlags.isOn(com.lagradost.cloudstream3.utils.FeatureFlags.EPISODE_SIZES)) return links.map { null }
        val job = viewModelScope.launch(Dispatchers.IO) {
            coroutineScope {
                links.filter { !knownLinkSizes.containsKey(it.url) }.map { link ->
                    async {
                        val size = runCatching {
                            withTimeoutOrNull(SIZE_LOOKUP_MS) { VideoSizeLookup.of(link) }
                        }.getOrNull()
                        if (size != null && size > 0) knownLinkSizes[link.url] = size
                    }
                }.awaitAll()
            }
        }
        withTimeoutOrNull(waitMs) { job.join() }
        return links.map { knownLinkSizes[it.url] }
    }
    private fun acquireSingleLink(
        result: ResultEpisode,
        sourceTypes: Set<ExtractorLinkType>,
        text: UiText,
        isCasting: Boolean = false,
        callback: (Pair<LinkLoadingResult, Int>) -> Unit
    ) {
        // TODO Add skip loading here
        loadLinks(result, isVisible = true, sourceTypes, isCasting = isCasting) { links ->
            // The size behind each server, in the download picker and in the play picker alike -
            // his wording: episode size in the player and beside each server/quality when known,
            // and do not wait for it. The download picker can afford the full first pass because
            // he is already waiting on a file; the play picker gets a much shorter one, so the
            // list opens at once and the rest keeps running in the background and is remembered
            // for the next open. Nothing here blocks on a HEAD.
            val sizes: List<Long?> = linkSizes(
                links.links,
                waitMs = if (sourceTypes == LOADTYPE_INAPP_DOWNLOAD) 1_500L else 250L
            )
            val sizeCtx = context
            postPopup(
                text,
                links.links.mapIndexed { index, link ->
                    val size = sizes.getOrNull(index)
                    txt(
                        buildString {
                            append(link.name)
                            append(' ')
                            append(Qualities.getStringByInt(link.quality))
                            if (sizeCtx != null && size != null && size > 0) {
                                append(" · ")
                                append(formatFileSize(sizeCtx, size))
                            }
                        }
                    )
                    // Item 27: the way to put a server or a quality away, from the same list
                    // the choice is made in, so it is never offered again in either place.
                    } + buildList {
                        add(txt(R.string.link_hide_option))
                        add(txt(R.string.link_order_option))
                        // Only offered when there is something to undo.
                        if (!LinkPreferences.isEmpty(context, currentResponse?.apiName) ||
                            LinkPreferences.order(context, currentResponse?.apiName).isNotEmpty()
                        ) {
                            add(txt(R.string.link_reset_option))
                        }
                    }
                ) { picked ->
                    if (picked == null) return@postPopup
                    if (picked < links.links.size) {
                        callback.invoke(links to picked)
                        return@postPopup
                    }
                    when (picked - links.links.size) {
                        0 -> hideLinkChoice(links.links, currentResponse?.apiName) {
                            acquireSingleLink(result, sourceTypes, text, isCasting, callback)
                        }

                        1 -> orderLinkChoice(links.links, currentResponse?.apiName) {
                            acquireSingleLink(result, sourceTypes, text, isCasting, callback)
                        }

                        2 -> resetLinkChoice(currentResponse?.apiName) {
                            acquireSingleLink(result, sourceTypes, text, isCasting, callback)
                        }
                    }
                }
        }
    }

    /**
     * Item 27's hide step: the same rows, and picking one puts that server and that quality away
     * for this extension only. The picker is opened again afterwards, so he sees what is left.
     */
    private fun hideLinkChoice(
        links: List<ExtractorLink>,
        apiName: String?,
        onHidden: () -> Unit
    ) {
        val options = links.map { txt("${it.name} · ${Qualities.getStringByInt(it.quality)}") }
        postPopup(txt(R.string.link_hide_option), options) { index ->
            val link = index?.let { links.getOrNull(it) } ?: return@postPopup
            // One at a time: the server, or the quality. Hiding both at once took a whole
            // quality away from every server of the extension on one tap.
            postPopup(
                txt(R.string.link_hide_what),
                listOf(
                    txt(R.string.link_hide_server, link.name),
                    txt(R.string.link_hide_quality, Qualities.getStringByInt(link.quality))
                )
            ) { what ->
                when (what) {
                    0 -> LinkPreferences.hideServer(apiName, link.name)
                    1 -> LinkPreferences.hideQuality(apiName, link.quality)
                    else -> return@postPopup
                }
                showToast(R.string.link_hidden)
                onHidden()
            }
        }
    }

    /** Item 27's way back: nothing hidden and nothing ordered, for this extension only. */
    private fun resetLinkChoice(apiName: String?, onReset: () -> Unit) {
        LinkPreferences.clear(apiName)
        LinkPreferences.clearOrder(apiName)
        showToast(R.string.link_reset_done)
        onReset()
    }

    /**
     * Item 27's ordering step: the servers in the order they are offered, and picking one puts it
     * at the top for this extension. Nothing is hidden by this, it only decides what comes first.
     */
    private fun orderLinkChoice(
        links: List<ExtractorLink>,
        apiName: String?,
        onOrdered: () -> Unit
    ) {
        val servers = links.map { it.name.trim() }.distinct()
        postPopup(txt(R.string.link_order_option), servers.map { txt(it) }) { index ->
            val server = index?.let { servers.getOrNull(it) } ?: return@postPopup
            LinkPreferences.promote(apiName, server)
            showToast(R.string.link_ordered)
            onOrdered()
        }
    }

    private fun acquireSingleSubtitle(
        result: ResultEpisode,
        text: UiText,
        callback: (Pair<LinkLoadingResult, Int>) -> Unit,
    ) {
        loadLinks(result, isVisible = true) { links ->
            postPopup(
                text,
                links.subs.map { txt(it.name) })
            {
                callback.invoke(links to (it ?: return@postPopup))
            }
        }
    }

    fun skipLoading() {
        currentLoadLinkJob?.cancelChildren()
        currentLoadLinkJob = null
    }

    private suspend fun CoroutineScope.loadLinks(
        result: ResultEpisode,
        isVisible: Boolean,
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_ALL,
        clearCache: Boolean = false,
        isCasting: Boolean = false
    ): LinkLoadingResult {
        val tempGenerator = RepoLinkGenerator(listOf(result))

        val links: MutableSet<ExtractorLink> = mutableSetOf()
        val subs: MutableSet<SubtitleData> = mutableSetOf()
        fun updatePage() {
            if (isVisible && isActive) {
                _loadedLinks.postValue(LinkProgress(links.size, subs.size))
            }
        }
        try {
            updatePage()
            tempGenerator.generateLinks(
                clearCache,
                sourceTypes = sourceTypes,
                callback = { (link, _) ->
                    if (link != null) {
                        links += link
                        updatePage()
                    }
                },
                subtitleCallback = { sub ->
                    subs += sub
                    updatePage()
                },
                isCasting = isCasting,
                offset = 0
            )
        } catch (_: CancellationException) {
            // Do nothing
        } catch (e: Exception) {
            logError(e)
        } finally {
            _loadedLinks.postValue(null)
        }

        // Item 27: a server or a quality he put away is not offered anywhere, and the picker
        // behind the player and the one behind a download are the same list.
        val offered = LinkPreferences.apply(
            context,
            currentResponse?.apiName,
            sortUrls(links.toSet())
        )

        return LinkLoadingResult(
            offered,
            sortSubs(subs),
            HashMap(currentResponse?.syncData ?: emptyMap())
        )
    }

    fun handleAction(click: EpisodeClickEvent) =
        viewModelScope.launchSafe {
            handleEpisodeClickEvent(click)
        }

    fun releaseEpisodeSynopsis() {
        _episodeSynopsis.postValue(null)
    }

    /**
     * The tap on a downloaded episode, and only the tap: an explicit pick of a source, a download
     * or a cast keeps its own path. A Chromecast session is left to the cast path, which has its
     * own rule for what a downloaded episode does.
     */
    private fun playDownloadedIfPossible(click: EpisodeClickEvent): Boolean {
        if (click.action != ACTION_CLICK_DEFAULT && click.action != ACTION_PLAY_EPISODE_IN_PLAYER) {
            return false
        }
        val act = activity ?: return false
        if (act.isConnectedToChromecast()) return false
        return DownloadedEpisodes.play(act, click.data)
    }

    private fun markEpisodes(
        editor: Editor,
        episodeIds: Array<String>,
        watchState: VideoWatchState
    ) {
        val watchStateString = watchState.toJson()
        episodeIds.forEach {
            if (getVideoWatchState(it.toInt()) != watchState) {
                editor.setKeyRaw(
                    getFolderName("$currentAccount/$VIDEO_WATCH_STATE", it),
                    watchStateString
                )
            }
        }
    }

    private fun getEpisodesIdsBySeason(season: Int): HashMap<Int, Array<String>> {
        val result = currentEpisodes.entries
            .asSequence()
            .filter { it.key.season <= season && it.key.dubStatus == preferDubStatus }
            .flatMap { entry ->
                entry.value.asSequence().map { entry.key.season to it.id.toString() }
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, ids) -> ids.toTypedArray() }
            .toMap(HashMap())

        if (season != 0) {
            result.remove(0)
        }
        return result
    }


    private suspend fun handleEpisodeClickEvent(click: EpisodeClickEvent) {
        // A downloaded episode is played from its file, before any provider is asked for a link:
        // the app should not stream an episode it already has on the phone.
        if (playDownloadedIfPossible(click)) return
        when (click.action) {
            ACTION_SHOW_OPTIONS -> {
                val options = mutableListOf<Pair<UiText, Int>>()

                if (activity?.isConnectedToChromecast() == true) {
                    options.addAll(
                        listOf(
                            txt(R.string.episode_action_chromecast_episode) to ACTION_CHROME_CAST_EPISODE,
                            txt(R.string.episode_action_chromecast_mirror) to ACTION_CHROME_CAST_MIRROR,
                        )
                    )
                }

                options.add(txt(R.string.episode_action_play_in_app) to ACTION_PLAY_EPISODE_IN_PLAYER)
                options.addAll(
                    listOf(
                        txt(R.string.episode_action_auto_download) to ACTION_DOWNLOAD_EPISODE,
                        txt(R.string.episode_action_download_mirror) to ACTION_DOWNLOAD_MIRROR,
                        txt(R.string.episode_action_download_subtitle) to ACTION_DOWNLOAD_EPISODE_SUBTITLE_MIRROR,
                        txt(R.string.episode_action_reload_links) to ACTION_RELOAD_EPISODE,
                    )
                )

                options.addAll(
                    VideoClickActionHolder.makeOptionMap(activity, click.data)
                )

                // Do not add mark as watched on movies
                if (!listOf(TvType.Movie, TvType.AnimeMovie).contains(click.data.tvType)) {
                    val isWatched =
                        getVideoWatchState(click.data.id) == VideoWatchState.Watched

                    val watchedText = if (isWatched) R.string.action_remove_from_watched
                    else R.string.action_mark_as_watched

                    val markUpToText =
                        if (isWatched) R.string.action_remove_mark_watched_up_to_this_episode
                        else R.string.action_mark_watched_up_to_this_episode

                    options.add(txt(watchedText) to ACTION_MARK_AS_WATCHED)

                    options.add(txt(markUpToText) to ACTION_MARK_WATCHED_UP_TO_THIS_EPISODE)
                }
                postPopup(
                    txt(
                        activity?.getNameFull(
                            click.data.name,
                            click.data.episode,
                            click.data.season
                        ) ?: ""
                    ), // TODO FIX
                    options
                ) { result ->
                    handleEpisodeClickEvent(
                        click.copy(action = result ?: return@postPopup)
                    )
                }
            }

            ACTION_CLICK_DEFAULT -> {
                activity?.let { ctx ->
                    if (ctx.isConnectedToChromecast()) {
                        handleEpisodeClickEvent(
                            click.copy(action = ACTION_CHROME_CAST_EPISODE)
                        )
                    } else {
                        val action = getPlayerAction(ctx)
                        handleEpisodeClickEvent(
                            click.copy(action = action)
                        )
                    }
                }
            }

            ACTION_SHOW_DESCRIPTION -> {
                _episodeSynopsis.postValue(click.data.description)
            }

            /* not implemented, not used
            ACTION_DOWNLOAD_EPISODE_SUBTITLE -> {
                loadLinks(click.data, isVisible =  false, isCasting = false) { links ->
                    downloadSubtitle(activity,links.subs,)
                }
            }*/
            ACTION_DOWNLOAD_EPISODE_SUBTITLE_MIRROR -> {
                val response = currentResponse ?: return

                acquireSingleSubtitle(
                    click.data,
                    txt(R.string.episode_action_download_subtitle)
                ) { (links, index) ->
                    downloadSubtitle(
                        activity,
                        links.subs[index],
                        getMeta(
                            click.data,
                            response.name,
                            response.apiName,
                            response.posterUrl,
                            response.isMovie(),
                            response.type
                        )
                    )
                    showToast(
                        R.string.download_started,
                        Toast.LENGTH_SHORT
                    )
                }
            }

            ACTION_SHOW_TOAST -> {
                showToast(R.string.play_episode_toast, Toast.LENGTH_SHORT)
            }

            ACTION_DOWNLOAD_EPISODE -> {
                val response = currentResponse ?: return
                DownloadQueueManager.addToQueue(
                    DownloadObjects.DownloadQueueItem(
                        click.data,
                        response.isMovie(),
                        response.name,
                        response.type,
                        response.posterUrl,
                        response.apiName,
                        response.getId(),
                        response.url,
                    ).toWrapper()
                )
            }

            ACTION_DOWNLOAD_MIRROR -> {
                val response = currentResponse ?: return
                acquireSingleLink(
                    click.data,
                    LOADTYPE_INAPP_DOWNLOAD,
                    txt(R.string.episode_action_download_mirror)
                ) { (result, index) ->
                    DownloadQueueManager.addToQueue(
                        DownloadObjects.DownloadQueueItem(
                            click.data,
                            response.isMovie(),
                            response.name,
                            response.type,
                            response.posterUrl,
                            response.apiName,
                            response.getId(),
                            response.url,
                            listOf(result.links[index]),
                            result.subs,
                        ).toWrapper()
                    )
                    showToast(
                        R.string.download_started,
                        Toast.LENGTH_SHORT
                    )
                }
            }

            ACTION_RELOAD_EPISODE -> {
                ioSafe {
                    loadLinks(
                        click.data,
                        isVisible = false,
                        LOADTYPE_INAPP,
                        clearCache = true
                    )
                }
                showToast(
                    R.string.links_reloaded_toast,
                    Toast.LENGTH_SHORT
                )
            }

            ACTION_CHROME_CAST_MIRROR -> {
                acquireSingleLink(
                    click.data,
                    LOADTYPE_CHROMECAST,
                    txt(R.string.episode_action_chromecast_mirror),
                    isCasting = true
                ) { (result, index) ->
                    startChromecast(activity, click.data, result.links, result.subs, index)
                }
            }

            ACTION_CHROME_CAST_EPISODE -> {
                startChromecast(activity, click.data)
            }

            ACTION_PLAY_EPISODE_IN_PLAYER -> {
                val list = HashMap<String, String>(currentResponse?.syncData ?: emptyMap())
                val generator = generator ?: return

                // I know kinda shit to iterate all, but it is 100% sure to work
                val index = generator.videos.indexOfFirst { value -> value.id == click.data.id }

                if (currentResponse?.type == TvType.CustomMedia) {
                    generator.generateLinks(
                        offset = index,
                        clearCache = true,
                        isCasting = false,
                        sourceTypes = LOADTYPE_ALL,
                        callback = {},
                        subtitleCallback = {})
                } else {
                    PlaybackResume.remember(
                        currentResponse?.apiName,
                        currentResponse?.url,
                        currentResponse?.name
                    )
                    activity?.navigate(
                        R.id.global_to_navigation_player,
                        GeneratorPlayer.newInstance(
                            generator, index,list
                        )
                    )
                }
            }

            ACTION_MARK_AS_WATCHED -> {
                val isWatched =
                    getVideoWatchState(click.data.id) == VideoWatchState.Watched
                if (isWatched) {
                    setVideoWatchState(click.data.id, VideoWatchState.None)
                } else {
                    setVideoWatchState(click.data.id, VideoWatchState.Watched)
                    // Item 35: the same rule as the player, from the other side: an episode he
                    // marks watched by hand takes its own alert off the page.
                    NewEpisodeAlerts.removeForParent(click.data.parentId, click.data.episode)
                }
                // Kinda dirty to reload all episodes :(
                reloadEpisodes()
                // The reload replaces the data; the page's own filter has to run again on it, or a
                // watched episode stays on the list with its check mark until the hide-watched
                // switch is toggled. That switch's path already tells the screen; this one did not.
                _episodeOptionsChanged.value = System.currentTimeMillis()
            }

            ACTION_MARK_WATCHED_UP_TO_THIS_EPISODE -> ioSafe {
                val editor = context?.let { it1 -> editor(it1, false) }

                if (editor != null) {
                    // The map getEpisodesIdsBySeason builds is keyed by the episode's own season
                    // index, not by the season it displays: a display season above the real one
                    // missed the key, the slice was skipped, and the action marked every season up
                    // to that number - the whole show.
                    val (clickSeason, clickEpisode) = click.data.let {
                        (it.seasonIndex ?: 0) to it.episode
                    }
                    val watchState =
                        if (getVideoWatchState(click.data.id) == VideoWatchState.Watched) VideoWatchState.None else VideoWatchState.Watched
                    val seasons = getEpisodesIdsBySeason(clickSeason)
                    // L5: the position inside the season, not the site's own number: a season
                    // numbered 13..24 has twelve items, and slicing to 24 runs off its end.
                    val clickedAt = seasons[clickSeason]?.indexOf(click.data.id.toString()) ?: -1

                    seasons.keys.forEach { currentSeason ->
                        var episodeIds = seasons[currentSeason] ?: emptyArray()
                        if (currentSeason == clickSeason && clickedAt >= 0) episodeIds =
                            episodeIds.sliceArray(0..clickedAt)
                        markEpisodes(editor, episodeIds, watchState)
                    }
                    editor.apply()
                    reloadEpisodes()
                }
            }

            else -> {
                val action = VideoClickActionHolder.getActionById(click.action) ?: return

                // Special handling for AlwaysAskAction - show player selection dialog
                if (action is AlwaysAskAction) {
                    activity?.let { ctx ->
                        // Show player selection dialog
                        val players = VideoClickActionHolder.getPlayers(ctx)
                        val options = mutableListOf<Pair<UiText, Int>>()

                        // Add internal player option
                        options.add(txt(R.string.episode_action_play_in_app) to ACTION_PLAY_EPISODE_IN_PLAYER)

                        // Add external player options 
                        options.addAll(players.filter { it !is AlwaysAskAction }.map { player ->
                            player.name to (VideoClickActionHolder.uniqueIdToId(player.uniqueId())
                                ?: ACTION_PLAY_EPISODE_IN_PLAYER)
                        })

                        postPopup(
                            txt(R.string.player_pref),
                            options
                        ) { selectedAction ->
                            if (selectedAction != null) {
                                handleEpisodeClickEvent(
                                    click.copy(action = selectedAction)
                                )
                            }
                        }
                    }
                    return
                }

                activity?.setKey("last_click_action", action.uniqueId())
                if (action.oneSource) {
                    acquireSingleLink(
                        click.data,
                        action.sourceTypes,
                        action.name
                    ) { (result, index) ->
                        action.runActionSafe(
                            activity,
                            click.data,
                            result,
                            index
                        )
                    }
                } else {
                    loadLinks(click.data, isVisible = true, action.sourceTypes) { links ->
                        action.runActionSafe(
                            activity,
                            click.data,
                            links,
                            null
                        )
                    }
                }
            }
        }
    }

    private suspend fun applyMeta(
        resp: LoadResponse,
        meta: SyncAPI.SyncResult?,
        syncs: Map<String, String>? = null
    ): Pair<LoadResponse, Boolean> {
        //if (meta == null) return resp to false
        var updateEpisodes = false
        val out = resp.apply {
            Log.i(TAG, "applyMeta")

            if (meta != null) {
                duration = duration ?: meta.duration
                score = score ?: meta.publicScore
                tags = tags ?: meta.genres
                plot = if (plot.isNullOrBlank()) meta.synopsis else plot
                posterUrl = posterUrl ?: meta.posterUrl ?: meta.backgroundPosterUrl
                actors = actors ?: meta.actors

                if (this is EpisodeResponse) {
                    nextAiring = nextAiring ?: meta.nextAiring
                }

                val realRecommendations = ArrayList<SearchResponse>()
                val apiNames = apis.filter {
                    it.name.contains("gogoanime", true) ||
                        it.name.contains("9anime", true)
                }.map {
                    it.name
                }

                meta.recommendations?.forEach { rec ->
                    apiNames.forEach { name ->
                        realRecommendations.add(rec.copy(apiName = name))
                    }
                }

                recommendations = recommendations?.union(realRecommendations)?.toList()
                    ?: realRecommendations
            }

            for ((k, v) in syncs ?: emptyMap()) {
                syncData[k] = v
            }

            runAllAsync(
                {
                    if (this !is AnimeLoadResponse) return@runAllAsync
                    // already exist, no need to run getTracker
                    if (this.getAniListId() != null && this.getKitsuId() != null && this.getMalId() != null) return@runAllAsync

                    val res = APIHolder.getTracker(
                        listOfNotNull(
                            this.engName,
                            this.name,
                            this.japName
                        ).filter { it.length > 2 }
                            .distinct().map {
                                // this actually would be nice if we improved a bit as 3rd season == season 3 == III ect
                                // right now it just removes the dubbed status
                                it.lowercase().replace(Regex("""\(?[ds]ub(bed)?\)?(\s|$)"""), "")
                                    .trim()
                            },
                        TrackerType.getTypes(this.type),
                        this.year
                    )

                    val kitsuId = AccountManager.kitsuApi.getAnimeIdByTitle(this.name)

                    val ids = arrayOf(
                        AccountManager.malApi.idPrefix to res?.malId?.toString(),
                        AccountManager.aniListApi.idPrefix to res?.aniId,
                        AccountManager.kitsuApi.idPrefix to kitsuId
                    )

                    if (ids.any { (id, new) ->
                            val current = syncData[id]
                            new != null && current != null && current != new
                        }
                    ) {
                        // getTracker fucked up as it conflicts with current implementation
                        return@runAllAsync
                    }

                    // set all the new data, prioritise old correct data
                    ids.forEach { (id, new) ->
                        new?.let {
                            syncData[id] = syncData[id] ?: it
                        }
                    }

                    // set posters, might fuck up due to headers idk
                    posterUrl = posterUrl ?: res?.image
                    backgroundPosterUrl = backgroundPosterUrl ?: res?.cover
                    logoUrl = logoUrl
                },
                {
                    if (meta == null) return@runAllAsync
                    addTrailer(meta.trailers)
                }, {
                    if (this !is AnimeLoadResponse) return@runAllAsync
                    val map =
                        Kitsu.getEpisodesDetails(
                            getMalId(),
                            getAniListId(),
                            isResponseRequired = false
                        )
                    if (map.isNullOrEmpty()) return@runAllAsync
                    updateEpisodes = DubStatus.entries.map { dubStatus ->
                        val current =
                            this.episodes[dubStatus]?.mapIndexed { index, episode ->
                                episode.apply {
                                    this.episode = this.episode ?: (index + 1)
                                }
                            }?.sortedBy { it.episode ?: 0 }?.toMutableList()
                        if (current.isNullOrEmpty()) return@map false
                        val episodeNumbers = current.map { ep -> ep.episode!! }
                        var updateCount = 0
                        map.forEach { (episode, node) ->
                            episodeNumbers.binarySearch(episode).let { index ->
                                current.getOrNull(index)?.let { currentEp ->
                                    current[index] = currentEp.apply {
                                        updateCount++
                                        this.description = this.description ?: node.description?.en
                                        this.name = this.name ?: node.titles?.canonical
                                        this.episode =
                                            this.episode ?: node.num ?: episodeNumbers[index]
                                        this.posterUrl =
                                            this.posterUrl ?: node.thumbnail?.original?.url
                                    }
                                }
                            }
                        }
                        this.episodes[dubStatus] = current
                        updateCount > 0
                    }.any { it }
                })
        }
        return out to updateEpisodes
    }

    fun setMeta(meta: SyncAPI.SyncResult, syncs: Map<String, String>?) {
        // I dont want to update everything if the metadata is not relevant
        if (currentMeta == meta && currentSync == syncs) {
            Log.i(TAG, "setMeta same")
            return
        }
        Log.i(TAG, "setMeta")
        viewModelScope.launchSafe {
            currentMeta = meta
            currentSync = syncs
            val (value, updateEpisodes) = ioWork {
                currentResponse?.let { resp ->
                    return@ioWork applyMeta(resp, meta, syncs)
                }
                return@ioWork null to null
            }

            postSuccessful(
                value ?: return@launchSafe,
                currentId ?: return@launchSafe,
                currentRepo ?: return@launchSafe,
                updateEpisodes ?: return@launchSafe,
                false
            )
        }
    }


    private suspend fun updateFillers(data: LoadResponse) {
        fillers = ioWorkSafe {
            FillerEpisodeCheck.getFillerEpisodes(data)
        } ?: hashSetOf()
    }

    fun changeDubStatus(status: DubStatus) {
        postEpisodeRange(
            currentIndex?.copy(dubStatus = status),
            currentRange,
            currentSorting ?: DataStoreHelper.resultsSortingMode
        )
    }

    fun changeRange(range: EpisodeRange) {
        postEpisodeRange(currentIndex, range, currentSorting ?: DataStoreHelper.resultsSortingMode)
    }

    fun changeSeason(season: Int) {
        postEpisodeRange(
            currentIndex?.copy(season = season),
            currentRange,
            currentSorting ?: DataStoreHelper.resultsSortingMode
        )
    }

    fun setSort(sortType: EpisodeSortType) {
        // we only update here as postEpisodeRange might change the sorting mode if it does not fit
        DataStoreHelper.resultsSortingMode = sortType
        postEpisodeRange(currentIndex, currentRange, sortType)
    }

    private fun getMovie(): ResultEpisode? {
        return currentEpisodes.entries.firstOrNull()?.value?.firstOrNull()?.let { ep ->
            val posDur = getViewPos(ep.id)
            ep.copy(position = posDur?.position ?: 0, duration = posDur?.duration ?: 0)
        }
    }

    private fun getEpisodes(
        indexer: EpisodeIndexer,
        range: EpisodeRange,
    ): List<ResultEpisode> {
        return currentEpisodes[indexer]?.let { list ->
            val start = minOf(list.size, range.startIndex)
            val end = minOf(list.size, start + range.length)
            list.subList(start, end).map {
                val posDur = getViewPos(it.id)
                val watchState = getVideoWatchState(it.id) ?: VideoWatchState.None
                it.copy(
                    position = posDur?.position ?: 0,
                    duration = posDur?.duration ?: 0,
                    videoWatchState = watchState
                )
            }
        } ?: emptyList()
    }

    private fun getSortedEpisodes(
        episodes: List<ResultEpisode>,
        sorting: EpisodeSortType
    ): List<ResultEpisode> {
        return when (sorting) {
            EpisodeSortType.NUMBER_ASC -> episodes.sortedBy { it.episode }
            EpisodeSortType.NUMBER_DESC -> episodes.sortedByDescending { it.episode }
            EpisodeSortType.RATING_HIGH_LOW -> episodes.sortedByDescending {
                it.score?.toDouble() ?: 0.0
            }

            EpisodeSortType.RATING_LOW_HIGH -> episodes.sortedBy { it.score?.toDouble() ?: 0.0 }
            EpisodeSortType.DATE_NEWEST -> episodes.sortedByDescending { it.airDate }
            EpisodeSortType.DATE_OLDEST -> episodes.sortedBy { it.airDate }
        }
    }

    private fun postMovie() {
        val response = currentResponse
        _episodes.postValue(null)

        if (response == null) {
            _movie.postValue(null)
            return
        }

        val text = txt(
            when (response.type) {
                TvType.Torrent -> R.string.play_torrent_button
                TvType.TvSeries -> R.string.play_full_series_button
                else -> {
                    if (response.type.isLiveStream())
                        R.string.play_livestream_button
                    else if (response.isMovie()) // this wont break compatibility as you only need to override isMovieType
                        R.string.play_movie_button
                    else null
                }
            }
        )
        val data = getMovie()
        _episodes.postValue(null)
        if (text == null || data == null) {
            _movie.postValue(null)
        } else {
            _movie.postValue(Resource.Success(text to data))
        }
    }

    fun reloadEpisodes() {
        if (currentResponse?.isMovie() == true) {
            postMovie()
        } else {
            _episodes.postValue(
                Resource.Success(
                    getSortedEpisodes(
                        getEpisodes(
                            currentIndex ?: return,
                            currentRange ?: return,
                        ), currentSorting ?: return
                    )
                )
            )
            _movie.postValue(null)
        }
        postResume()
    }

    private fun postSubscription(loadResponse: LoadResponse) {
        val id = loadResponse.getId()
        val data = getSubscribedData(id)
        if (loadResponse.isEpisodeBased()) {
            updateSubscribedData(id, data, loadResponse as? EpisodeResponse)
            _subscribeStatus.postValue(data != null)
        }
        // lets say that we have subscribed, then we must be able to unsubscribe no matter what
        else if (data != null) {
            _subscribeStatus.postValue(true)
        } else _subscribeStatus.postValue(null)
    }

    private fun postFavorites(loadResponse: LoadResponse) {
        val id = loadResponse.getId()
        val isFavorite = getFavoritesData(id) != null
        _favoriteStatus.postValue(isFavorite)
    }

    private fun shouldEnableSort(type: EpisodeSortType, episodes: List<ResultEpisode>?): Boolean {
        if (episodes.isNullOrEmpty()) return false
        return when (type) {
            EpisodeSortType.NUMBER_ASC, EpisodeSortType.NUMBER_DESC -> true
            EpisodeSortType.RATING_HIGH_LOW, EpisodeSortType.RATING_LOW_HIGH ->
                episodes.any { it.score != null }

            EpisodeSortType.DATE_NEWEST, EpisodeSortType.DATE_OLDEST ->
                episodes.any { it.airDate != null }
        }
    }

    private fun postEpisodeRange(
        indexer: EpisodeIndexer?,
        range: EpisodeRange?,
        sorting: EpisodeSortType?
    ) {
        if (range == null || indexer == null || sorting == null) {
            return
        }

        val ranges = currentRanges[indexer]

        if (ranges?.contains(range) != true) {
            // if the current ranges does not include the range then select the range with the closest matching start episode
            // this usually happens when dub has less episodes then sub -> the range does not exist
            ranges?.minByOrNull { kotlin.math.abs(it.startEpisode - range.startEpisode) }
                ?.let { r ->
                    postEpisodeRange(indexer, r, sorting)
                    return
                }
        }

        val isMovie = currentResponse?.isMovie() == true
        currentIndex = indexer
        currentRange = range

        _rangeSelections.postValue(ranges?.map { r ->
            val text = txt(R.string.episodes_range, r.startEpisode, r.endEpisode)
            text to r
        } ?: emptyList())

        val siteSize = currentEpisodes[indexer]?.size
        // A season this site does not carry still shows the count the information source gives.
        // A season the site splits into parts is one season here: its count is the parts added up,
        // because he reads the season, not the part. A part without a count leaves the season
        // without one rather than showing a sum that is short.
        val partsOfSeason = linkedSeasons.filter { it.number == indexer.season }
        val linkedSize = partsOfSeason.mapNotNull { it.total }
            .takeIf { it.isNotEmpty() && it.size == partsOfSeason.size }
            ?.sum()
        val size = if ((siteSize ?: 0) > 0) siteSize else linkedSize
        _episodesCountText.postValue(

            if (isMovie) null else
                txt(
                    R.string.episode_format,
                    size,
                    txt(if (size == 1) R.string.episode else R.string.episodes),
                )

        )

        _selectedSeasonIndex.postValue(
            currentSeasons.indexOf(indexer.season)
        )

        _selectedSeason.postValue(
            if (isMovie || currentSeasons.size <= 1) null else
                (currentResponse as? EpisodeResponse)?.seasonNames.getSeasonTxt(indexer.season)
        )

        _selectedRangeIndex.postValue(
            ranges?.indexOf(range) ?: -1
        )

        _selectedRange.postValue(

            if (isMovie) null else if ((currentRanges[indexer]?.size ?: 0) > 1) {
                txt(R.string.episodes_range, range.startEpisode, range.endEpisode)
            } else {
                null
            }

        )

        _selectedDubStatusIndex.postValue(
            currentDubStatus.indexOf(indexer.dubStatus)
        )

        _selectedDubStatus.postValue(

            if (isMovie || currentDubStatus.size <= 1) null else
                txt(indexer.dubStatus)

        )

        // A restored page only reads his position; it never writes it back.
        if (!restoringFromCache) currentId?.let { id ->
            setDub(id, indexer.dubStatus)
            setResultSeason(id, indexer.season)
            setResultEpisode(id, range.startEpisode)
        }

        preferStartEpisode = range.startEpisode
        preferStartSeason = indexer.season
        preferDubStatus = indexer.dubStatus

        generator = if (isMovie) {
            getMovie()?.let { RepoLinkGenerator(listOf(it), page = currentResponse) }
        } else {
            val episodes = currentEpisodes.filter { it.key.dubStatus == indexer.dubStatus }
                .toList()
                .sortedBy { it.first.season }
                .flatMap { it.second }

            RepoLinkGenerator(episodes, page = currentResponse)
        }

        if (isMovie) {
            _sortSelections.postValue(emptyList())
            _selectedSortingIndex.postValue(-1)
            _selectedSorting.postValue(null)

            postMovie()
        } else {
            val ret = getEpisodes(indexer, range)

            if (ret.size <= 1) {
                // we cant sort on an empty list or a list with only 1 episode
                _sortSelections.postValue(emptyList())
                _selectedSortingIndex.postValue(-1)
                _selectedSorting.postValue(null)
                _episodes.postValue(Resource.Success(ret))
            } else {
                val sortOptions = mutableListOf<Pair<UiText, EpisodeSortType>>().apply {
                    // Episode number sorting is always available
                    add(txt(R.string.sort_episodes_number_asc) to EpisodeSortType.NUMBER_ASC)
                    add(txt(R.string.sort_episodes_number_desc) to EpisodeSortType.NUMBER_DESC)

                    // Only add rating options if any episodes have ratings
                    if (shouldEnableSort(EpisodeSortType.RATING_HIGH_LOW, ret)) {
                        add(txt(R.string.sort_episodes_rating_high_low) to EpisodeSortType.RATING_HIGH_LOW)
                        add(txt(R.string.sort_episodes_rating_low_high) to EpisodeSortType.RATING_LOW_HIGH)
                    }

                    // Only add air date options if any episodes have air dates
                    if (shouldEnableSort(EpisodeSortType.DATE_NEWEST, ret)) {
                        add(txt(R.string.sort_episodes_date_newest) to EpisodeSortType.DATE_NEWEST)
                        add(txt(R.string.sort_episodes_date_oldest) to EpisodeSortType.DATE_OLDEST)
                    }
                }

                var sortIndex = sortOptions.indexOfFirst { it.second == sorting }

                // correct the sorting order so if we have a selected that is not possible we just choose the default NUMBER_ASC
                val correctedSorting = if (sortIndex == -1) {
                    sortIndex = 0
                    EpisodeSortType.NUMBER_ASC
                } else {
                    sorting
                }

                currentSorting = correctedSorting
                _sortSelections.postValue(sortOptions)
                _selectedSortingIndex.postValue(sortIndex)
                _selectedSorting.postValue(
                    when (correctedSorting) {
                        EpisodeSortType.NUMBER_ASC -> txt(R.string.sort_button_episode, "↑")
                        EpisodeSortType.NUMBER_DESC -> txt(R.string.sort_button_episode, "↓")
                        EpisodeSortType.RATING_HIGH_LOW -> txt(R.string.sort_button_rating, "↓")
                        EpisodeSortType.RATING_LOW_HIGH -> txt(R.string.sort_button_rating, "↑")
                        EpisodeSortType.DATE_NEWEST -> txt(R.string.sort_button_date, "↓")
                        EpisodeSortType.DATE_OLDEST -> txt(R.string.sort_button_date, "↑")
                    }
                )
                _episodes.postValue(Resource.Success(getSortedEpisodes(ret, correctedSorting)))
            }
        }
    }

    private suspend fun postSuccessful(
        loadResponse: LoadResponse,
        mainId: Int,
        apiRepository: APIRepository,
        updateEpisodes: Boolean,
        updateFillers: Boolean,
    ) {
        currentId = mainId
        currentResponse = loadResponse
        postPage(loadResponse, apiRepository)
        postSubscription(loadResponse)
        postFavorites(loadResponse)
        _watchStatus.postValue(getResultWatchState(mainId))

        if (updateEpisodes)
            postEpisodes(loadResponse, mainId, updateFillers)
    }

    private suspend fun postEpisodes(
        loadResponse: LoadResponse,
        mainId: Int,
        updateFillers: Boolean
    ) {
        _episodes.postValue(Resource.Loading())

        if (updateFillers) {
            updateFillers(loadResponse)
        }

        val allEpisodes = when (loadResponse) {
            is AnimeLoadResponse -> {
                val existingEpisodes = HashSet<Int>()
                val episodes: MutableMap<EpisodeIndexer, MutableList<ResultEpisode>> =
                    mutableMapOf()
                loadResponse.episodes.map { ep ->
                    val idIndex = ep.key.id
                    for ((index, i) in ep.value.withIndex()) {
                        val episode = i.episode ?: (index + 1)
                        val id =
                            mainId + episode + idIndex * 1_000_000 + (i.season?.times(10_000)
                                ?: 0)

                        val totalIndex =
                            i.season?.let { season ->
                                loadResponse.getTotalEpisodeIndex(
                                    episode,
                                    season
                                )
                            }

                        if (!existingEpisodes.contains(id)) {
                            existingEpisodes.add(id)
                            val seasonData = loadResponse.seasonNames.getSeason(i.season)
                            val eps =
                                buildResultEpisode(
                                    loadResponse.name,
                                    filterName(i.name),
                                    i.posterUrl,
                                    episode,
                                    i.season,
                                    if (seasonData != null) seasonData.displaySeason else i.season,
                                    i.data,
                                    loadResponse.apiName,
                                    id,
                                    index,
                                    i.score,
                                    i.description,
                                    fillers.contains(episode),
                                    loadResponse.type,
                                    mainId,
                                    totalIndex,
                                    airDate = i.date,
                                    runTime = i.runTime,
                                    seasonData = seasonData,
                                )

                            val season = eps.seasonIndex ?: 0
                            val indexer = EpisodeIndexer(ep.key, season)
                            episodes[indexer]?.add(eps) ?: run {
                                episodes[indexer] = mutableListOf(eps)
                            }
                        }
                    }
                }
                episodes
            }

            is TvSeriesLoadResponse -> {
                val episodes: MutableMap<EpisodeIndexer, MutableList<ResultEpisode>> =
                    mutableMapOf()
                val existingEpisodes = HashSet<Int>()
                for ((index, episode) in loadResponse.episodes.sortedBy {
                    (it.season?.times(10_000) ?: 0) + (it.episode ?: 0)
                }.withIndex()) {
                    val episodeIndex = episode.episode ?: (index + 1)
                    val id =
                        mainId + (episode.season?.times(100_000) ?: 0) + episodeIndex + 1
                    if (!existingEpisodes.contains(id)) {
                        existingEpisodes.add(id)
                        val seasonData =
                            loadResponse.seasonNames.getSeason(episode.season)

                        val totalIndex =
                            episode.season?.let { season ->
                                loadResponse.getTotalEpisodeIndex(
                                    episodeIndex,
                                    season
                                )
                            }

                        val ep =
                            buildResultEpisode(
                                loadResponse.name,
                                filterName(episode.name),
                                episode.posterUrl,
                                episodeIndex,
                                episode.season,
                                if (seasonData != null) seasonData.displaySeason else episode.season,
                                episode.data,
                                loadResponse.apiName,
                                id,
                                index,
                                episode.score,
                                episode.description,
                                null,
                                loadResponse.type,
                                mainId,
                                totalIndex,
                                airDate = episode.date,
                                runTime = episode.runTime,
                                seasonData = seasonData,
                            )

                        val season = ep.seasonIndex ?: 0
                        val indexer = EpisodeIndexer(DubStatus.None, season)

                        episodes[indexer]?.add(ep) ?: kotlin.run {
                            episodes[indexer] = mutableListOf(ep)
                        }
                    }
                }
                episodes
            }

            is MovieLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.dataUrl,
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null,
                    )
                )
            }

            is LiveStreamLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.dataUrl,
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null
                    )
                )
            }

            is TorrentLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.torrent ?: loadResponse.magnet ?: "",
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null
                    )
                )
            }

            else -> {
                mapOf()
            }
        }

        // The show-wide episode number, filled in for the extensions that never set it: a season's
        // own numbers restart at 1, so season 2's episode 5 written to a tracker that holds the
        // whole show as one list says he watched 5 when he watched 50.
        val indexedEpisodes = fillTotalEpisodeIndexes(allEpisodes)

        val dubSelection = mutableSetOf<DubStatus>()
        indexedEpisodes.keys.forEach { key ->
            dubSelection += key.dubStatus
        }
        currentDubStatus = dubSelection.toList()
        _dubSubSelections.postValue(dubSelection.map { txt(it) to it })

        currentEpisodes = indexedEpisodes
        // Seasons come from the link as well as the site, so one visible season is never the whole
        // series: each season keeps its own count, even the ones this site does not list.
        applySeasonSelections()
        // A record from before the bar counted by the page's season carries no season when the
        // extension numbers its seasons by index. The page is the only place that can say what the
        // season is, so it is filled here, for the numbers the page answers once.
        val seasonKeys = seasonOfEpisodeKeys(indexedEpisodes)
        com.lagradost.cloudstream3.utils.SeriesStats.attributeMissingSeasons(
            mainId,
            seasonKeys.first,
            seasonKeys.second,
        )

        val ranges = getRanges(indexedEpisodes, EPISODE_RANGE_SIZE)
        currentRanges = ranges


        // this takes the indexer most preferable by the user given the current sorting
        val min = ranges.keys.minByOrNull { index ->
            kotlin.math.abs(
                index.season - (preferStartSeason ?: 1)
            ) + if (index.dubStatus == preferDubStatus) 0 else 100000
        }

        // this takes the range most preferable by the user given the current sorting
        val ranger = ranges[min]
        val range = ranger?.firstOrNull {
            it.startEpisode >= (preferStartEpisode ?: 0)
        } ?: ranger?.lastOrNull()

        postEpisodeRange(min, range, DataStoreHelper.resultsSortingMode)
        postResume()
    }

    private fun postResume() {
        _resumeWatching.postValue(resume())
    }

    private fun resume(): ResumeWatchingStatus? {
        val correctId = currentId ?: return null
        val resume = getLastWatched(correctId)
        val resumeParentId = resume?.parentId
        if (resumeParentId != correctId) return null // is null or smth went wrong with getLastWatched
        val resumeId = resume.episodeId ?: return null// invalid episode id
        val response = currentResponse ?: return null
        // kinda ugly ik
        val episode =
            currentEpisodes.values.flatten().firstOrNull { it.id == resumeId } ?: return null

        val isMovie = response.isMovie()

        val progress = getViewPos(resume.episodeId)?.let { viewPos ->
            ResumeProgress(
                progress = (viewPos.position / 1000).toInt(),
                maxProgress = (viewPos.duration / 1000).toInt(),
                txt(
                    R.string.resume_remaining,
                    secondsToReadable(
                        ((viewPos.duration - viewPos.position) / 1_000).toInt(),
                        "0 mins"
                    )
                )
            )
        }

        return ResumeWatchingStatus(progress = progress, isMovie = isMovie, result = episode)
    }

    private fun loadTrailers(loadResponse: LoadResponse) = ioSafe {
        _trailers.postValue(
            getTrailers(
                loadResponse,
                3
            )
        ) // we dont want to fetch too many trailers
    }

    private suspend fun getTrailers(
        loadResponse: LoadResponse,
        limit: Int = 0
    ): List<ExtractedTrailerData> =
        coroutineScope {
            val returnlist = ArrayList<ExtractedTrailerData>()
            loadResponse.trailers.windowed(limit, limit, true).takeWhile { list ->
                list.amap { trailerData ->
                    try {
                        val links = arrayListOf<Pair<ExtractorLink, String>>()
                        val subs = arrayListOf<SubtitleFile>()
                        if (!loadExtractor(
                                trailerData.extractorUrl,
                                trailerData.referer,
                                { subs.add(it) },
                                {
                                    links.add(
                                        Pair(
                                            it,
                                            trailerData.extractorUrl
                                        )
                                    )
                                }) && trailerData.raw
                        ) {
                            arrayListOf(
                                Pair(
                                    newExtractorLink(
                                        "",
                                        "Trailer",
                                        trailerData.extractorUrl,
                                        type = INFER_TYPE
                                    ) {
                                        this.referer = trailerData.referer ?: ""
                                        this.quality = Qualities.Unknown.value
                                        this.headers = trailerData.headers
                                    }, trailerData.extractorUrl
                                )
                            ) to arrayListOf()
                        } else {
                            links to subs
                        }
                    } catch (e: Throwable) {
                        logError(e)
                        null
                    }
                }.filterNotNull().map { (links, subs) -> ExtractedTrailerData(links, subs) }.let {
                    returnlist.addAll(it)
                }

                returnlist.size < limit
            }
            return@coroutineScope returnlist
        }


    // this instantly updates the metadata on the page
    /** True while the page on screen came from disk because the network could not answer. */
    /**
     * True while the page on screen is being restored from disk. Nothing on that path may write
     * his position back: the store already holds it, and writing what the cached page happens to
     * open on replaces the season, episode and dub he was actually on.
     */
    private var restoringFromCache = false

    private val _servedFromCache = androidx.lifecycle.MutableLiveData(false)
    val servedFromCache: androidx.lifecycle.LiveData<Boolean> = _servedFromCache

    /**
     * The page from disk, when the network could not give one. Returns false when there is nothing
     * kept for this series, so the caller posts the honest failure instead.
     */
    private suspend fun showCachedPage(apiName: String, url: String): Boolean {
        val context = activity?.applicationContext ?: return false
        val cached = ResultCache.load(context, apiName, url) ?: return false
        val api = APIHolder.getApiFromNameNull(apiName) ?: APIHolder.getApiFromUrlNull(url)
            ?: return false
        val repo = APIRepository(api)
        currentRepo = repo
        // Filler marks are looked up online; the set from the series opened before this one must
        // not carry over and mark these episodes as filler.
        fillers = hashSetOf()
        val mainId = cached.getId()
        _servedFromCache.postValue(true)
        // Everything a live page posts, in the same order, except the subscription write: the
        // bookmark, the follow button, the watch state, the gold bar and the tracker link all come
        // from these, and posting only the page left a saved series looking unsaved with a dead
        // bookmark and an episode list that shimmered for ever.
        currentId = mainId
        currentResponse = cached
        postPage(cached, repo)
        // The follow state is read here, never written. postSubscription writes the seen-episode
        // baseline and the update time, so doing that from a cached page rolls the baseline back
        // and the next library check announces episodes he already has as new.
        _subscribeStatus.postValue(
            if (cached.isEpisodeBased()) getSubscribedData(mainId) != null
            else if (getSubscribedData(mainId) != null) true else null
        )
        postFavorites(cached)
        _watchStatus.postValue(getResultWatchState(mainId))
        // Which season, episode and dub he was on comes from the store, exactly as the live path
        // reads it. Without this the saved page opened on season 1 in the settings default dub.
        preferDubStatus = getDub(mainId) ?: preferDubStatus
        preferStartEpisode = getResultEpisode(mainId)
        preferStartSeason = getResultSeason(mainId) ?: 1
        restoringFromCache = true
        try {
            // Fillers are a network lookup; nothing on this path may wait for one.
            postEpisodes(cached, mainId, updateFillers = false)
        } finally {
            restoringFromCache = false
        }
        runCatching {
            setKey(
                DOWNLOAD_HEADER_CACHE,
                mainId.toString(),
                DownloadObjects.DownloadHeaderCached(
                    apiName = apiName,
                    url = cached.url,
                    type = cached.type,
                    name = cached.name,
                    poster = cached.posterUrl,
                    id = mainId,
                    cacheTime = System.currentTimeMillis(),
                )
            )
        }
        return true
    }

    private fun postPage(loadResponse: LoadResponse, apiRepository: APIRepository) {
        _recommendations.postValue(loadResponse.recommendations ?: emptyList())
        _page.postValue(Resource.Success(loadResponse.toResultData(apiRepository)))
        translatePlotIfNeeded(loadResponse)
    }

    /**
     * The description in Arabic, when the site could only give it in English.
     *
     * The English page is drawn first and the Arabic replaces its text when the on-device model
     * answers: a page that waits on a model download before it draws is worse than a page that shows
     * English for a moment. Every failure - no engine, no model, no network - leaves the English
     * where it is and changes nothing else.
     */
    private fun translatePlotIfNeeded(loadResponse: LoadResponse) {
        if (loadResponse.syncData[PLOT_NEEDS_ARABIC] != "1") return
        val english = loadResponse.plot?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launchSafe {
            val arabic = PlainTextTranslator.toArabic(english) ?: return@launchSafe
            val shown = (_page.value as? Resource.Success<*>)?.value as? ResultData
                ?: return@launchSafe
            // Only the page still on screen: he may have opened another title meanwhile.
            if (shown.url != loadResponse.url) return@launchSafe
            _page.postValue(Resource.Success(shown.copy(plotText = txt(arabic))))
        }
    }

    fun hasLoaded() = currentResponse != null

    private fun handleAutoStart(activity: Activity?, autostart: AutoResume?) =
        viewModelScope.launchSafe {
            if (autostart == null || activity == null) return@launchSafe

            when (autostart.startAction) {
                START_ACTION_RESUME_LATEST -> {
                    currentEpisodes[currentIndex]?.let { currentRange ->
                        for (ep in currentRange) {
                            if (ep.getWatchProgress() > 0.9) continue
                            handleAction(
                                EpisodeClickEvent(
                                    getPlayerAction(activity),
                                    ep
                                )
                            )
                            break
                        }
                    }
                }

                START_ACTION_LOAD_EP -> {
                    val all = currentEpisodes.values.flatten()
                    val episode =
                        autostart.id?.let { id -> all.firstOrNull { it.id == id } }
                            ?: autostart.episode?.let { ep ->
                                currentEpisodes[currentIndex]?.firstOrNull { it.episode == ep && it.season == autostart.episode }
                                    ?: all.firstOrNull { it.episode == ep && it.season == autostart.episode }
                            }
                            ?: return@launchSafe
                    handleAction(
                        EpisodeClickEvent(
                            getPlayerAction(activity),
                            episode
                        )
                    )
                }
            }
        }

    data class LoadResponseFromSearch(
        override var name: String,
        override var url: String,
        override var apiName: String,
        override var type: TvType,
        override var posterUrl: String?,
        override var year: Int? = null,
        override var plot: String? = null,
        override var score: Score? = null,
        override var tags: List<String>? = null,
        override var duration: Int? = null,
        override var trailers: MutableList<TrailerData> = mutableListOf(),
        override var recommendations: List<SearchResponse>? = null,
        override var actors: List<ActorData>? = null,
        override var comingSoon: Boolean = false,
        override var syncData: MutableMap<String, String> = mutableMapOf(),
        override var posterHeaders: Map<String, String>? = null,
        override var backgroundPosterUrl: String? = null,
        override var logoUrl: String? = null,
        override var contentRating: String? = null,
        override var uniqueUrl: String = url,
        val id: Int?,
    ) : LoadResponse

    fun loadSmall(searchResponse: SearchResponse) = ioSafe {
        val url = searchResponse.url
        _page.postValue(Resource.Loading(url))
        _episodes.postValue(Resource.Loading())
        val api =
            APIHolder.getApiFromNameNull(searchResponse.apiName) ?: APIHolder.getApiFromUrlNull(
                searchResponse.url
            ) ?: APIRepository.noneApi
        val repo = APIRepository(api)
        val response = LoadResponseFromSearch(
            name = searchResponse.name,
            url = searchResponse.url,
            apiName = api.name,
            type = searchResponse.type ?: TvType.Others,
            posterUrl = searchResponse.posterUrl,
            id = searchResponse.id
        ).apply {
            if (searchResponse is SyncAPI.LibraryItem) {
                this.plot = searchResponse.plot
                this.score = searchResponse.personalRating ?: searchResponse.score
                this.tags = searchResponse.tags
            }
            if (searchResponse is DataStoreHelper.BookmarkedData) {
                this.plot = searchResponse.plot
                this.score = searchResponse.score
                this.tags = searchResponse.tags
            }
        }
        val mainId = response.getId()

        postSuccessful(
            loadResponse = response,
            mainId = mainId,
            apiRepository = repo,
            updateEpisodes = false,
            updateFillers = false
        )
    }

    fun load(
        activity: Activity?,
        url: String,
        apiName: String,
        showFillers: Boolean,
        dubStatus: DubStatus,
        autostart: AutoResume?,
        loadTrailers: Boolean = true,
    ) =
        ioSafe {
            _page.postValue(Resource.Loading(url))
            _episodes.postValue(Resource.Loading())
            // Reset where a load starts, not only where one succeeds: otherwise a failure later in
            // the same screen still carried the flag and showed the saved-page line beside an error.
            _servedFromCache.postValue(false)

            preferDubStatus = dubStatus
            currentShowFillers = showFillers

            // set api
            val api = APIHolder.getApiFromNameNull(apiName) ?: APIHolder.getApiFromUrlNull(url)
            if (api == null) {
                _page.postValue(
                    Resource.Failure(
                        false,
                        "This provider does not exist"
                    )
                )
                return@ioSafe
            }


            // validate url
            val validUrlResource = safeApiCall {
                SyncRedirector.redirect(
                    url,
                    api
                )
            }

            if (validUrlResource !is Resource.Success) {
                if (validUrlResource is Resource.Failure) {
                    if (showCachedPage(apiName, url)) return@ioSafe
                    _page.postValue(validUrlResource)
                }

                return@ioSafe
            }

            val validUrl = validUrlResource.value
            val repo = APIRepository(api)
            currentRepo = repo

            when (val data = repo.load(validUrl)) {
                is Resource.Failure -> {
                    // Offline, or the site is down: the page he saw last time is better than a
                    // failure, as long as it says it is the old one.
                    if (showCachedPage(apiName, url)) return@ioSafe
                    _page.postValue(data)
                }

                is Resource.Success -> {
                    if (!isActive) return@ioSafe
                    val loadResponse = ioWork {
                        applyMeta(data.value, currentMeta, currentSync).first
                    }
                    // Opening the series is him having seen it: every alert for it goes, not only
                    // the episode that came out last. The new-episode page is a thing he clears,
                    // and a series he has just opened has nothing left to tell him about.
                    runCatching { NewEpisodeAlerts.removeForParent(loadResponse.getId(), null) }
                    // What he was shown, kept for the next time there is no network.
                    _servedFromCache.postValue(false)
                    activity?.applicationContext?.let { context ->
                        runCatching { ResultCache.save(context, apiName, url, loadResponse) }
                    }
                    if (!isActive) return@ioSafe
                    val mainId = loadResponse.getId()

                    preferDubStatus = getDub(mainId) ?: preferDubStatus
                    preferStartEpisode = getResultEpisode(mainId)
                    preferStartSeason = getResultSeason(mainId) ?: 1

                    setKey(
                        DOWNLOAD_HEADER_CACHE,
                        mainId.toString(),
                        DownloadObjects.DownloadHeaderCached(
                            apiName = apiName,
                            url = validUrl,
                            type = loadResponse.type,
                            name = loadResponse.name,
                            poster = loadResponse.posterUrl,
                            id = mainId,
                            cacheTime = System.currentTimeMillis(),
                        )
                    )
                    if (loadTrailers)
                        loadTrailers(data.value)
                    postSuccessful(
                        data.value,
                        mainId,
                        updateEpisodes = true,
                        updateFillers = showFillers,
                        apiRepository = repo
                    )
                    if (!isActive) return@ioSafe
                    handleAutoStart(activity, autostart)
                }

                is Resource.Loading -> {
                    debugException { "Invalid load result" }
                }
            }
        }
}
