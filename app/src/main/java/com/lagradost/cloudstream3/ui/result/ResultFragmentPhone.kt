package com.lagradost.cloudstream3.ui.result

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.mediarouter.app.MediaRouteChooserDialogFragment
import androidx.mediarouter.app.MediaRouteDialogFactory
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.discord.panels.OverlappingPanelsLayout
import com.discord.panels.PanelState
import com.discord.panels.PanelsChildGestureRegionObserver
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastState
import com.google.android.gms.cast.framework.CastStateListener
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.base64Encode
import com.lagradost.cloudstream3.databinding.FragmentResultBinding
import com.lagradost.cloudstream3.databinding.FragmentResultSwipeBinding
import com.lagradost.cloudstream3.databinding.ResultRecommendationsBinding
import com.lagradost.cloudstream3.databinding.ResultSyncBinding
import com.lagradost.cloudstream3.databinding.TrailerCustomLayoutBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.ui.tracking.TrackingSheet
import com.lagradost.cloudstream3.ui.tracking.TrackingSheetViews
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.remote.RemoteHub
import com.lagradost.cloudstream3.remote.RemoteSnapshot
import com.lagradost.cloudstream3.remote.formatRemoteTime
import com.lagradost.cloudstream3.services.SubscriptionWorkManager
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.APP_STRING_SHARE
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_DOWNLOAD
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_LONG_CLICK
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.ui.player.CSPlayerEvent
import com.lagradost.cloudstream3.ui.player.IPlayer
import com.lagradost.cloudstream3.ui.player.PlayerView
import com.lagradost.cloudstream3.ui.player.source_priority.QualityProfileDialog
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultFragment.getStoredData
import com.lagradost.cloudstream3.ui.result.ResultFragment.updateUIEvent
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.SettingsGeneral.Companion.pickDownloadPath
import com.lagradost.cloudstream3.ui.settings.utils.getChooseFolderLauncher
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.loadCache
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.AppContextUtils.updateHasTrailers
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.BatteryOptimizationChecker.openBatteryOptimizationSettings
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.FeatureFlags
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SeriesStats
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialogInstant
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.populateChips
import com.lagradost.cloudstream3.utils.UIHelper.popupMenuNoIconsAndNoStringRes
import com.lagradost.cloudstream3.utils.UIHelper.setListViewHeightBasedOnItems
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.setTextHtml
import com.lagradost.cloudstream3.utils.txt
import java.net.URLEncoder
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The device list's fragment tag, so a second one is never stacked on the first. */
private const val CAST_CHOOSER_TAG = "cast_device_chooser"

/** Where the device list puts its answer, and the key its answer is under. */
private const val CAST_CHOOSER_RESULT = "cast_device_chooser_result"
private const val CAST_CHOOSER_PICKED = "cast_device_chooser_picked"

/** The bar refreshes once a second, and its slider is a thousand steps wide. */
private const val BAR_REFRESH_MS = 1000L

/**
 * The colour of a new season's release date inside its gold box: the app's own red, which is what
 * "not aired yet" is drawn in everywhere else, on a gold box it reads without being mistaken for
 * the red next-episode box.
 */
private const val NEW_SEASON_DATE_COLOR = 0xFFB3261E.toInt()
private const val BAR_SEEK_RESOLUTION = 1000

open class ResultFragmentPhone : BaseFragment<FragmentResultSwipeBinding>(
    BindingCreator.Inflate(FragmentResultSwipeBinding::inflate)
), PlayerView.Callbacks {
    private val gestureRegionsListener =
        object : PanelsChildGestureRegionObserver.GestureRegionsListener {
            override fun onGestureRegionsUpdate(gestureRegions: List<Rect>) {
                binding?.resultOverlappingPanels?.setChildGestureRegions(gestureRegions)
            }
        }

    /** Queue of pending actions that is deferred to after a custom path is set */
    private val pendingPathActions = ConcurrentLinkedDeque<Pair<Int, ResultEpisode>>()

    /**
     * Appends all actions to a queue, and asks for a user to enter the download folder if not already set up.
     *
     * Then processes the queue in the given order, only after the user has selected a folder.
     * This is to defer the download to after a file path is set, due to perms.
     * */
    private fun requirePathForActions(list: Collection<Pair<Int, ResultEpisode>>) {
        pendingPathActions.addAll(list)
        val (_, path) = context?.getBasePath() ?: return
        if (path == null) {
            /** If we have not set any download path, then ask the user for it before we download it */
            try {
                /** Give the user some info of what we are doing and why, even if it may be missed */
                showToast(R.string.download_path_pref)
                pathPicker.launch(Uri.EMPTY)
            } catch (t: Throwable) {
                logError(t)
                /** Something went wrong, TV Device?
                 * Use the fallback behavior of just downloading it even if no path is selected,
                 * and hope it works */
                processPendingActions()
            }
        } else {
            /**
             * Otherwise dispatch everything, as we already have a valid download path
             * Even if this is "wrong", we do not care as the user has entered something
             * */
            processPendingActions()
        }
    }

    /** Clear all the items in the queue and dispatch them to the viewmodel in order */
    private fun processPendingActions() = viewModel.viewModelScope.launchSafe {
        while (!pendingPathActions.isEmpty()) {
            try {
                val (action, data) = pendingPathActions.pop()
                viewModel.handleAction(
                    EpisodeClickEvent(
                        action,
                        data
                    )
                )
            } catch (_: NoSuchElementException) {
                /** In case of a race */
            }
        }
    }

    private val pathPicker = getChooseFolderLauncher { uri, path ->
        if (uri == null) {
            /** No path selected, clear the list without acting on it, canceling */
            if (!pendingPathActions.isEmpty()) {
                /** Only show on non-empty, just in case */
                showToast(R.string.download_canceled)
                pendingPathActions.clear()
            }
        } else {
            /** Select the folder, and dispatch everything */
            pickDownloadPath(uri, path)
            processPendingActions()
        }
    }

    protected lateinit var viewModel: ResultViewModel2
    protected lateinit var syncModel: SyncViewModel

    protected var resultBinding: FragmentResultBinding? = null

    /** Whether the gold bar is showing every season box or only the next-episode box. */
    private var goldBarExpanded = false

    /** Kept so the page can stop listening for cast state changes when it goes away. */
    private var castStateListener: CastStateListener? = null
    private var sessionListener: SessionManagerListener<CastSession>? = null
    private var castContextRef: CastContext? = null

    /** What the bar is showing, and whether he is dragging its slider. */
    private var remoteBarSnapshot: RemoteSnapshot? = null
    private var remoteBarSeeking = false
    protected var recommendationBinding: ResultRecommendationsBinding? = null
    protected var syncBinding: ResultSyncBinding? = null

    var player: IPlayer = CS3IPlayer()
    protected open var hasPipModeSupport: Boolean = false
    protected open var isFullScreenPlayer: Boolean = true
    protected open var lockRotation: Boolean = true
    protected var playerBinding: TrailerCustomLayoutBinding? = null
    protected var isShowing: Boolean = false

    protected var playerHostView: PlayerView? = null

    open fun updateUIVisibility() {}

    protected fun uiReset() {
        isShowing = false
        updateUIVisibility()
    }

    open fun showMirrorsDialogue() {}
    open fun showTracksDialogue() {}
    open fun openOnlineSubPicker(
        context: android.content.Context,
        loadResponse: LoadResponse?,
        dismissCallback: () -> Unit
    ) {}

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PanelsChildGestureRegionObserver.Provider.get().apply {
            resultBinding?.resultCastItems?.let { register(it) }
        }
    }

    var currentTrailers: List<Pair<ExtractorLink, String>> = emptyList()
    var currentTrailerIndex = 0

    override fun nextMirror() {
        currentTrailerIndex++
        loadTrailer()
    }

    override fun hasNextMirror(): Boolean {
        return currentTrailerIndex + 1 < currentTrailers.size
    }

    override fun playerError(exception: Throwable) {
        if (player.getIsPlaying()) { // because we don't want random toasts in player
            playerHostView?.playerError(exception)
        } else {
            nextMirror()
        }
    }

    private fun loadTrailer(index: Int? = null) {

        val isSuccess =
            currentTrailers.getOrNull(index ?: currentTrailerIndex)
                ?.let { (extractedTrailerLink, _) ->
                    context?.let { ctx ->
                        player.onPause()
                        player.loadPlayer(
                            ctx,
                            false,
                            extractedTrailerLink,
                            null,
                            startPosition = 0L,
                            subtitles = emptySet(),
                            subtitle = null,
                            autoPlay = false,
                            preview = false
                        )
                        true
                    } ?: run {
                        false
                    }
                } ?: run {
                false
            }
        //result_trailer_thumbnail?.setImageBitmap(result_poster_background?.drawable?.toBitmap())


        // result_trailer_loading?.isVisible = isSuccess
        val turnVis = !isSuccess && !isFullScreenPlayer
        resultBinding?.apply {
            // If we load a trailer, then cancel the big logo and only show the small title
            if (isSuccess) {
                // This is still a bit of a race condition, but it should work if we have the
                // trailers observe after the page observe!
                bindLogo(
                    url = null,
                    headers = null,
                    logoView = backgroundPosterWatermarkBadge,
                    titleView = resultTitle
                )
            }
            resultSmallscreenHolder.isVisible = turnVis
            resultPosterBackgroundHolder.apply {
                val fadeIn: Animation = AlphaAnimation(alpha, if (turnVis) 1.0f else 0.0f).apply {
                    interpolator = DecelerateInterpolator()
                    duration = 200
                    fillAfter = true
                }
                clearAnimation()
                startAnimation(fadeIn)
            }

            // We don't want the trailer to be focusable if it's not visible
            resultSmallscreenHolder.descendantFocusability = if (isSuccess) {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            } else {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            binding?.resultFullscreenHolder?.isVisible = !isSuccess && isFullScreenPlayer
        }
        //player_view?.apply {
        //alpha = 0.0f
        //ObjectAnimator.ofFloat(player_view, "alpha", 1f).apply {
        //    duration = 200
        //    start()
        //}

        //val fadeIn: Animation = AlphaAnimation(0.0f, 1f).apply {
        //    interpolator = DecelerateInterpolator()
        //    duration = 2000
        //    fillAfter = true
        //}
        //startAnimation(fadeIn)
        //}
    }

    private fun setTrailers(trailers: List<Pair<ExtractorLink, String>>?) {
        context?.updateHasTrailers()
        if (!LoadResponse.isTrailersEnabled) return
        currentTrailers = trailers?.sortedBy { -it.first.quality } ?: emptyList()
        loadTrailer()
    }

    /**
     * One tap, one state. Following writes the watch status and the subscription together, so the
     * top button, the bookmark FAB and the bell always say the same thing, and none of it needs a
     * tracker login.
     */
    private fun toggleFollowing() {
        val following = viewModel.followStatus.value ?: return
        viewModel.setFollowing(!following, context) { now ->
            if (now) {
                // The same two things subscribing did before: the periodic new-episode check, and
                // the battery exemption that lets it run in the background.
                SubscriptionWorkManager.enqueuePeriodicWork(context)
                context?.let { openBatteryOptimizationSettings(it) }
            }
            showFollowToast(if (now) R.string.follow_added else R.string.follow_removed)
        }
    }

    /**
     * The follow button opens the picker instead of toggling blindly: every site, a search across
     * all of them, and one save. The series he picks is saved as followed and opened, so the page
     * he lands on is the one the release bar will read.
     */
    /** «التتبع»: the sheet that searches the information sites and links the entry he picks. */
    /** The sheet on screen, so the page can end it - and its search - when its view goes away. */
    private var trackingSheet: TrackingSheet? = null

    /** The follow picker on screen, kept for the same reason: its search must end with the view. */
    private var followPicker: FollowSitePicker? = null

    private fun showTrackingSheet() {
        if (!FeatureFlags.isOn(FeatureFlags.TRACKING)) return
        val ctx = context ?: return
        trackingSheet = TrackingSheet(
            context = ctx,
            initialQuery = viewModel.currentSeriesName(),
            onLink = { hit ->
                viewModel.saveTrackingLink(hit)
                viewModel.loadGoldBar(ctx)
            },
        ).also { it.show() }
    }

    private fun showFollowPicker() {
        val title = (viewModel.page.value as? Resource.Success)?.value?.title
        followPicker = FollowSitePicker(
            requireContext(),
            title,
            viewModel.followedSitesForCurrent().toMutableMap(),
            { entryId, done -> viewModel.unfollowOnSite(entryId, done) }
        ) { picked, done ->
            viewModel.saveFollowedSeries(picked, context) { saved ->
                if (saved) {
                    showToast(
                        com.lagradost.cloudstream3.utils.txt(R.string.follow_added, picked.name),
                        Toast.LENGTH_SHORT
                    )
                    activity?.loadSearchResult(picked)
                }
                done(saved)
            }
        }.also { it.show() }
    }

    /**
     * «بحث في الإضافات»: the same dialog as the follow button, search only.
     *
     * His answer when he tried «متابعة المسلسل» was that it only puts the series in his list. So the
     * follow button is left exactly as it is, and this is the one that searches: every extension or
     * one of them, and the row he picks opens the series on that extension. Nothing is saved.
     */
    private fun showExtensionSearch() {
        val ctx = context ?: return
        val title = (viewModel.page.value as? Resource.Success)?.value?.title
        followPicker?.dismiss()
        followPicker = FollowSitePicker(
            context = ctx,
            initialQuery = title,
            followedSites = mutableMapOf(),
            unfollow = { _, done -> done(false) },
            save = { _, done -> done(false) },
            onPick = { picked -> activity?.loadSearchResult(picked) },
        ).also { it.show() }
    }

    /** The three switches over the episode list; each change applies at once and is remembered. */
    private fun showEpisodeOrderDialog() {
        val ctx = context ?: return
        val labels = arrayOf(
            ctx.getString(R.string.episode_order_hide_watched),
            ctx.getString(R.string.episode_order_hide_images),
            ctx.getString(R.string.episode_order_hide_description)
        )
        val checked = booleanArrayOf(
            EpisodeViewOptions.hideWatched,
            EpisodeViewOptions.hideImages,
            EpisodeViewOptions.hideDescription
        )
        AlertDialog.Builder(ctx)
            .setTitle(R.string.episode_order_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.episode_order_apply) { _, _ ->
                // One place saves and tells: the cast sheet reads the same option, and this
                // observer below redraws the list.
                viewModel.setEpisodeOptions(checked[0], checked[1], checked[2])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * The list the switch produces, with the same exception the cast sheet makes: the episode he
     * is on is never hidden, because a rewatch would otherwise disappear from the only row that
     * says where he is.
     */
    private fun visibleEpisodes(all: List<ResultEpisode>): List<ResultEpisode> {
        // The same predicate the cast sheet calls, so the two can never disagree about a row.
        val onNow = viewModel.episodeOnNowId()
        return all.filter {
            CastEpisodeSheetViews.visible(it, onNow, EpisodeViewOptions.hideWatched, all.size)
        }
    }

    /** The button says at a glance whether any of the three switches is on. */
    private fun updateEpisodeOrderIcon() {
        resultBinding?.resultEpisodeOrderButton?.setImageResource(
            if (EpisodeViewOptions.anyOn) R.drawable.ic_baseline_filter_list_24
            else R.drawable.ic_baseline_tune_24
        )
    }

    /**
     * True while the trailer work on this page is busy, whichever of the three ways started it: a
     * tap looking a video up, the picker standing open, or a lookup the picker started. The three
     * used to run independently, so a tap result could open a player over the picker and an older
     * tap result could replace a source he had just chosen.
     */
    private var trailerBusy = false

    /** The source picker this page opened, so it goes with the page rather than outliving it. */
    private var trailerSources: AlertDialog? = null

    /** The "opening" toast, cancelled at teardown so it cannot linger across a page exit. */
    private var trailerToast: Toast? = null

    /** True while this page can still show something: view alive, not finishing, still started. */
    private fun trailerPageAlive(): Boolean =
        isAdded && view != null && activity?.isFinishing != true &&
                viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** A toast that belongs to this page: nothing on a page that is finishing, and it can be cancelled. */
    private fun trailerSay(message: Int, duration: Int) {
        if (!trailerPageAlive()) return
        val toast = runCatching {
            Toast.makeText(requireContext().applicationContext, message, duration)
        }.getOrNull() ?: return
        trailerToast?.cancel()
        trailerToast = toast
        toast.show()
    }

    private fun showTrailerPopup() {
        val ctx = context ?: return
        // One piece of trailer work at a time, whichever way it was started - and the second tap
        // answers too, since a tap that does nothing is the one thing this path must not do.
        if (trailerBusy) {
            trailerSay(R.string.trailer_busy, Toast.LENGTH_SHORT)
            return
        }
        // A tap always answers: a toast while it looks the video up, the sheet when it has one,
        // and the reason when it does not. Nothing here may end in silence.
        val page = (viewModel.page.value as? Resource.Success)?.value
        val title = page?.title
        if (title.isNullOrBlank()) {
            trailerSay(R.string.trailer_page_missing, Toast.LENGTH_SHORT)
            return
        }
        trailerBusy = true
        trailerSay(R.string.trailer_opening, Toast.LENGTH_SHORT)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // A source that could not be reached says so, and says a tap retries: opening the
                // search page for a link that never resolved put him on a page that could not load
                // either, with nothing said.
                var unreachable = false
                val url = try {
                    // The extension's own trailers go in first: they are the site's own video for
                    // this entry, and the one that cannot be about a different show.
                    TrailerPopup.resolve(
                        title,
                        TrailerPopup.currentSource(),
                        viewModel.pageYear,
                        currentTrailers.map { it.first.url },
                        viewModel.pageIsMovie,
                    )
                } catch (t: kotlinx.coroutines.CancellationException) {
                    // The page went away; this is not a failure and must not become a toast.
                    throw t
                } catch (t: TrailerPopup.LookupUnreachable) {
                    logError(t)
                    unreachable = true
                    null
                } catch (t: Throwable) {
                    logError(t)
                    null
                }
                // He may have left the page while the lookup ran: no toast, no sheet on a dead view.
                if (!trailerPageAlive()) return@launch
                if (url.isNullOrBlank()) {
                    trailerSay(
                        if (unreachable) R.string.trailer_offline else R.string.trailer_failed,
                        Toast.LENGTH_LONG
                    )
                    return@launch
                }
                try {
                    // His item: the trailer plays in the page, at the top where the poster is,
                    // with an X that puts the poster back. A link that is not a YouTube video has
                    // no embed to play, so that one still opens the sheet - the only place a
                    // source's own search page can be read and picked from.
                    if (!showTrailerInline(url)) TrailerPopup.showPlayer(ctx, url)
                    // Whatever opened: the "opening" toast has done its job and must not sit over
                    // the player for its remaining second.
                    trailerToast?.cancel()
                    trailerToast = null
                } catch (t: Throwable) {
                    logError(t)
                    trailerSay(R.string.trailer_failed, Toast.LENGTH_LONG)
                }
            } finally {
                // Cancellation used to skip this, and a cancelled lookup left the page unable to
                // open another trailer until the view was rebuilt.
                trailerBusy = false
            }
        }
    }

    /** The trailer playing inside this page, and the black box it lives in. */
    private var trailerInline: android.webkit.WebView? = null
    private var trailerInlineHolder: android.widget.FrameLayout? = null
    /**
     * pauseTimers is process-wide and sticky. A page destroyed while the app was stopped would
     * leave every WebView in the process with frozen script, the Cloudflare window included.
     */
    private var trailerInlineTimersPaused = false

    /**
     * Plays the trailer in the page, in the poster's own area at the top.
     *
     * Returns false when the link has no YouTube video behind it, so the caller can open the sheet
     * instead. The video is a WebView over the top block, added last so it covers the poster, the
     * title and the action row exactly as the poster's own area does; the X takes it away again and
     * the page underneath is untouched, because nothing under it was ever removed.
     */
    private fun showTrailerInline(url: String): Boolean {
        val ctx = context ?: return false
        val binding = resultBinding ?: return false
        val embed = TrailerPopup.embedUrl(url)
        // His rule when no tracker has a trailer: a YouTube search opens here in the page at half the
        // screen height, he picks a result, and that video plays in this same spot - not a hand-off
        // to the YouTube app and not an automatic first hit. Any other page (an AniList search, a
        // site's own page) still goes to the sheet, which is the only place it can be read.
        val search = embed == null && TrailerPopup.isYoutubeSearch(url)
        if (embed == null && !search) return false
        val top = binding.resultTopHolder
        closeTrailerInline()
        val density = resources.displayMetrics.density
        val screenHeight = resources.displayMetrics.heightPixels
        val holder = android.widget.FrameLayout(ctx).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            isClickable = true
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                if (search) screenHeight / 2
                else android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val web = android.webkit.WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // The player starts itself, which is the whole point of a trailer button.
            settings.mediaPlaybackRequiresUserGesture = false
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        // A WebView with no chrome client does not play video at all.
        web.webChromeClient = android.webkit.WebChromeClient()

        /**
         * The video he picked, played in the trailer's own place.
         *
         * The search box gives the whole top block back and the embed loads there, so what he ends
         * up watching is exactly the surface a tracker's trailer uses, with the same X over it.
         */
        fun playPicked(id: String) {
            holder.post {
                val params = holder.layoutParams
                params.height = android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                holder.layoutParams = params
                holder.requestLayout()
                val picked = TrailerPopup.embedUrl("https://www.youtube.com/watch?v=$id")
                if (picked != null) {
                    runCatching {
                        web.loadUrl(picked, mapOf("Referer" to TrailerPopup.identity(ctx)))
                    }
                }
            }
        }

        if (search) {
            // The page calls this from its own script thread, so it hands the id to the main thread
            // rather than touching a view from there.
            web.addJavascriptInterface(object {
                @android.webkit.JavascriptInterface
                fun pick(id: String) {
                    playPicked(id)
                }
            }, "InstinctTrailer")
        }

        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: android.webkit.WebView, pageUrl: String?) {
                super.onPageFinished(view, pageUrl)
                if (!search) return
                // YouTube keeps its own taps inside its page, so the tap is read before it gets
                // there: a link carrying a video id is taken, everything else is left alone.
                runCatching {
                    view.evaluateJavascript(
                        "(function(){if(window.__instinctPick)return;window.__instinctPick=1;" +
                            "document.addEventListener('click',function(e){" +
                            "var n=e.target;while(n&&n.tagName!=='A'){n=n.parentElement}" +
                            "if(!n||!n.href)return;" +
                            "var m=/[?&]v=([A-Za-z0-9_-]{11})/.exec(n.href);" +
                            "if(!m)return;e.preventDefault();e.stopPropagation();" +
                            "try{InstinctTrailer.pick(m[1])}catch(x){}" +
                            "},true);})()",
                        null
                    )
                }
            }
        }
        holder.addView(web)
        val size = (40 * density).toInt()
        holder.addView(android.widget.ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_baseline_close_24)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setColorFilter(android.graphics.Color.WHITE)
            contentDescription = getString(R.string.trailer_close)
            layoutParams = android.widget.FrameLayout.LayoutParams(
                size, size, android.view.Gravity.TOP or android.view.Gravity.END
            ).apply {
                topMargin = (6 * density).toInt()
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener { closeTrailerInline() }
        })
        top.addView(holder)
        trailerInlineHolder = holder
        trailerInline = web
        // The same identity the sheet sends: without it YouTube answers 153 and nothing plays.
        runCatching {
            web.loadUrl(embed ?: url, mapOf("Referer" to TrailerPopup.identity(ctx)))
        }
        return true
    }

    /**
     * The page left the screen: the trailer must not keep playing behind another app.
     *
     * A WebView runs its media on its own, so pressing Home with the trailer open left the sound
     * playing with nothing on screen to stop it. Pausing the view and its timers stops it where it
     * is; onResume picks it up from the same place.
     */
    private fun pauseTrailerInline() {
        val web = trailerInline ?: return
        // onPause alone does not stop a playing video: the media runs in the renderer, not in the
        // page's timers, so the sound carries on behind whatever he opened. Asking the player
        // itself to pause is the part that actually silences it; onPause and pauseTimers then
        // freeze the rest of the page so it does not decode in the background either.
        runCatching {
            web.evaluateJavascript(
                "(function(){try{document.querySelectorAll('video,audio')" +
                    ".forEach(function(m){try{m.pause()}catch(e){}})}catch(e){}})()",
                null
            )
        }
        runCatching { web.onPause() }
        runCatching { web.pauseTimers() }
        trailerInlineTimersPaused = true
    }

    private fun resumeTrailerInline() {
        val web = trailerInline ?: return
        runCatching { web.onResume() }
        runCatching { web.resumeTimers() }
        trailerInlineTimersPaused = false
    }

    /** Takes the player away and gives the poster back: nothing under it was ever changed. */
    private fun closeTrailerInline() {
        val holder = trailerInlineHolder
        val web = trailerInline
        trailerInlineHolder = null
        trailerInline = null
        if (holder == null && web == null) return
        // The page can be destroyed while the app is stopped, with no onResume ever coming to
        // un-pause the timers this view paused. Hand them back here, or the next WebView in the
        // process gets a frozen page.
        if (trailerInlineTimersPaused) {
            trailerInlineTimersPaused = false
            runCatching { web?.resumeTimers() }
        }
        runCatching { web?.stopLoading() }
        runCatching { web?.loadUrl("about:blank") }
        runCatching { (holder?.parent as? ViewGroup)?.removeView(holder) }
        runCatching { web?.destroy() }
    }

    /** Long-press: change which source looks the trailer up; the choice is remembered. */
    private fun showTrailerSources() {
        val ctx = context ?: return
        if (trailerBusy) return
        val page = (viewModel.page.value as? Resource.Success)?.value
        val title = page?.title
        if (title.isNullOrBlank()) {
            trailerSay(R.string.trailer_page_missing, Toast.LENGTH_SHORT)
            return
        }
        trailerBusy = true
        // Whether a row was actually chosen. A picker he closed has to give the page back, while a
        // picker whose row started a lookup keeps it until that lookup is done.
        var picked = false
        val picker = TrailerPopup.showSources(ctx, title) { pick ->
            picked = true
            // Nothing is saved and nothing opens after the page is gone: the choice used to be
            // written to the settings first and checked afterwards.
            if (!trailerPageAlive()) {
                trailerBusy = false
                return@showSources
            }
            val openUrl = pick.url
            if (openUrl != null) {
                // An entry-only row is the page's to open, under the same guard and the same catch
                // as everything else, instead of the picker opening a WebView on its own.
                try {
                    TrailerPopup.showPlayer(requireContext(), openUrl)
                    trailerToast?.cancel()
                    trailerToast = null
                } catch (t: Throwable) {
                    logError(t)
                    trailerSay(R.string.trailer_failed, Toast.LENGTH_LONG)
                } finally {
                    trailerBusy = false
                }
                return@showSources
            }
            val source = pick.source ?: run {
                trailerBusy = false
                return@showSources
            }
            TrailerPopup.setSource(source)
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    // The long-press path used to be the one that could crash: a throw here had
                    // nothing to catch it, where the tap path answers with a toast.
                    var unreachable = false
                    val url = try {
                        // The same arguments as the tap: «تلقائي» promises the automatic order, and
                        // that order starts with the extension's own trailer.
                        TrailerPopup.resolve(
                            title,
                            source,
                            viewModel.pageYear,
                            currentTrailers.map { it.first.url },
                            viewModel.pageIsMovie,
                        )
                    } catch (t: kotlinx.coroutines.CancellationException) {
                        throw t
                    } catch (t: TrailerPopup.LookupUnreachable) {
                        logError(t)
                        unreachable = true
                        null
                    } catch (t: Throwable) {
                        logError(t)
                        null
                    }
                    // Re-checked inside the coroutine: the lookup takes time and he can leave.
                    if (!trailerPageAlive()) return@launch
                    if (url.isNullOrBlank()) {
                        trailerSay(
                            if (unreachable) R.string.trailer_offline else R.string.trailer_failed,
                            Toast.LENGTH_LONG
                        )
                        return@launch
                    }
                    try {
                        TrailerPopup.showPlayer(requireContext(), url)
                        trailerToast?.cancel()
                        trailerToast = null
                    } catch (t: kotlinx.coroutines.CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        logError(t)
                        trailerSay(R.string.trailer_failed, Toast.LENGTH_LONG)
                    }
                } finally {
                    trailerBusy = false
                }
            }
        }
        if (picker == null) {
            // No picker was opened: the page must not stay busy because of a window that failed.
            trailerBusy = false
            return
        }
        trailerSources = picker
        picker.setOnDismissListener {
            if (trailerSources === picker) trailerSources = null
            if (!picked) trailerBusy = false
        }
    }

    /** What the bar is showing, so its countdown can be redrawn without fetching it again. */
    private var goldBarBoxes: List<GoldBox>? = null

    /**
     * Re-reads the bar's counts when the download scan changes.
     *
     * The scan runs off the main thread and lands after the bar was drawn, so the count has to be
     * re-read; the reload is cheap because the tracker's own read is cached for ten minutes.
     */
    private val goldBarCountsListener: () -> Unit = {
        if (goldBarBoxes?.isNotEmpty() == true) {
            view?.postDelayed({
                if (goldBarBoxes?.isNotEmpty() == true) viewModel.loadGoldBar(context)
            }, 500L)
        }
    }

    /** How often the countdown is redrawn. A minute is finer than the text it writes. */
    private val goldBarTickMs = 60_000L

    /**
     * The countdown in each box was worked out once, when the bar was fetched, so a page left open
     * kept saying the same hours. This redraws the boxes that are on screen from the target time
     * each one carries; a box he has collapsed is not touched, and the ticker stops when the bar
     * has nothing to show or the view is gone.
     */
    private val goldBarTicker = object : Runnable {
        override fun run() {
            val bar = resultBinding?.resultGoldBar ?: return
            if (goldBarBoxes.isNullOrEmpty()) return
            tickGoldBarCountdown()
            bar.postDelayed(this, goldBarTickMs)
        }
    }

    private fun tickGoldBarCountdown() {
        val bar = resultBinding?.resultGoldBar ?: return
        val boxes = goldBarBoxes ?: return
        val ctx = context ?: return
        val now = System.currentTimeMillis()
        for (index in 0 until minOf(bar.childCount, boxes.size)) {
            val box = boxes[index]
            val target = box.countdownAt ?: continue
            val child = bar.getChildAt(index) as? TextView ?: continue
            // A collapsed box is not on screen, so there is nothing to redraw in it.
            if (!child.isVisible) continue
            val countdown = TrackingSheetViews.countdown(ctx, target, now, box.dateOnly)
            applyBoxText(child, box, countdown)
        }
    }

    /**
     * One thin box per season under the poster. The first box is the next episode and the only one
     * shown until it is tapped; tapping it again collapses the rest.
     */
    private fun renderGoldBar(boxes: List<GoldBox>?) {
        val bar = resultBinding?.resultGoldBar ?: return
        val scroll = resultBinding?.resultGoldBarScroll ?: return
        // Item 16: the switch in Settings -> Features can take the whole bar away.
        if (!FeatureFlags.isOn(FeatureFlags.GOLD_BAR)) {
            bar.removeCallbacks(goldBarTicker)
            goldBarBoxes = null
            bar.removeAllViews()
            scroll.isVisible = false
            resultBinding?.resultGoldTmdbNotice?.isVisible = false
            return
        }
        bar.removeAllViews()
        val ctx = context
        val notice = resultBinding?.resultGoldTmdbNotice
        if (boxes.isNullOrEmpty() || ctx == null) {
            bar.removeCallbacks(goldBarTicker)
            goldBarBoxes = null
            scroll.isVisible = false
            notice?.isVisible = false
            goldBarExpanded = false
            return
        }
        // Closed, the bar is the red box on one line. Open, the seasons stack one under another
        // from the first to the last, which is the order he reads them in; the red box keeps its
        // own colour wherever it falls in that order.
        val stacked = goldBarExpanded && boxes.size > 1
        val shown = if (!stacked) boxes else boxes.sortedWith(
            compareBy(
                { if (it.isNoteBox) 1 else 0 },
                { it.number }
            )
        )
        // The countdown redraws child by child against this list, so it is the list that was drawn.
        goldBarBoxes = shown
        bar.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        scroll.isHorizontalScrollBarEnabled = !stacked
        (bar.layoutParams as? ViewGroup.LayoutParams)?.let { params ->
            val width = if (stacked) ViewGroup.LayoutParams.MATCH_PARENT
            else ViewGroup.LayoutParams.WRAP_CONTENT
            if (params.width != width) {
                params.width = width
                bar.layoutParams = params
            }
        }
        // One ticker per bar: a re-render replaces the schedule instead of adding a second one.
        bar.removeCallbacks(goldBarTicker)
        bar.postDelayed(goldBarTicker, goldBarTickMs)
        scroll.isVisible = true
        notice?.isVisible = boxes.any { it.tmdb }
        val density = resources.displayMetrics.density
        shown.forEachIndexed { index, box ->
            val view = TextView(ctx)
            applyBoxText(view, box, null)
            view.textSize = 11f
            view.setTextColor(if (box.next) Color.WHITE else Color.BLACK)
            view.setBackgroundResource(
                if (box.next) R.drawable.bg_gold_box_next else R.drawable.bg_gold_box
            )
            if (box.finished) view.paintFlags = view.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            view.setPadding(
                (6 * density).toInt(),
                (2 * density).toInt(),
                (6 * density).toInt(),
                (2 * density).toInt()
            )
            val params = LinearLayout.LayoutParams(
                if (stacked) LinearLayout.LayoutParams.MATCH_PARENT
                else LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (stacked) params.bottomMargin = (3 * density).toInt()
            else params.marginEnd = (4 * density).toInt()
            view.layoutParams = params
            if (index > 0) view.isVisible = goldBarExpanded
            // L2: every box is drawn as pressable, so every box answers a tap the way the red
            // one does instead of only the first.
            view.setOnClickListener {
                goldBarExpanded = !goldBarExpanded
                renderGoldBar(boxes)
            }
            // L3: the cut and stale boxes are notes, not seasons, and the remove dialog would do
            // nothing for them, so they do not offer it.
            if (!box.isNoteBox) {
                view.setOnLongClickListener {
                    confirmRemoveGoldSeason(box.key)
                    true
                }
            }
            bar.addView(view)
        }
        // The first draw carries the countdown too: the ticker is a minute away, and the boxes are
        // built from base, which is the text without it, so the red box opened with no "بعد ..."
        // line at all and grew one a minute later.
        tickGoldBarCountdown()
    }

    /**
     * The text of one box, with the date of a season that has not started in its own colour.
     *
     * Used by the first draw and by every countdown tick: a plain string written over the top on
     * the next tick would drop the colour, which is exactly the case where the box stays on screen
     * for hours.
     */
    private fun applyBoxText(view: TextView, box: GoldBox, countdown: String?) {
        // The note boxes (the cut list, the stale bar) are built with their whole message in text
        // and no base, so reading base alone drew them as empty gold pills.
        val base = box.base.ifBlank { box.text }
        val text = if (countdown != null) base + " · " + countdown else base
        val highlight = box.highlight
        // The next-episode box is red with white text, so the dark red date would be invisible on
        // it. Its own date is already part of the text that box carries.
        if (box.next || highlight.isNullOrEmpty()) {
            view.text = text
            return
        }
        val start = text.indexOf(highlight)
        if (start < 0) {
            view.text = text
            return
        }
        val spanned = android.text.SpannableStringBuilder(text)
        spanned.setSpan(
            android.text.style.ForegroundColorSpan(NEW_SEASON_DATE_COLOR),
            start,
            start + highlight.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        view.text = spanned
    }

    /** Long-press on a box removes that season from the bar, and only that one. */
    private fun confirmRemoveGoldSeason(key: Int) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.gold_delete_season_title)
            .setPositiveButton(R.string.gold_delete_season_ok) { _, _ ->
                viewModel.hideGoldSeason(key)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The one toast shape for every path that writes the follow state. */
    private fun showFollowToast(message: Int) {
        val name = (viewModel.page.value as? Resource.Success)?.value?.title
            ?: com.lagradost.cloudstream3.utils.txt(R.string.no_data)
                .asStringNull(context) ?: ""
        showToast(
            com.lagradost.cloudstream3.utils.txt(message, name),
            Toast.LENGTH_SHORT
        )
    }

    /**
     * The one bar for both protocols. It shows whatever RemoteHub reports is live, so it comes up
     * when media actually starts and goes when the session ends, and it does not care whether the
     * television is on Chromecast or DLNA.
     */
    private fun setupRemoteBar() {
        val bar = binding?.remoteBar ?: return
        bar.root.setOnClickListener {
            val protocol = remoteBarSnapshot?.protocol ?: return@setOnClickListener
            RemoteHub.openRemote(requireContext(), protocol)
        }
        bar.remoteBarPlayPause.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val current = remoteBarSnapshot ?: return@launch
                RemoteHub.togglePlay(requireContext().applicationContext, current)
            }
        }
        // Stopping from the bar, without opening the remote first.
        bar.remoteBarStop.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val current = remoteBarSnapshot ?: return@launch
                RemoteHub.stop(requireContext().applicationContext, current.protocol)
                renderRemoteBar()
            }
        }
        bar.remoteBarSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val total = remoteBarSnapshot?.durationMs ?: return
                bar.remoteBarPosition.text =
                    formatRemoteTime(progress.toLong() * total / BAR_SEEK_RESOLUTION)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                remoteBarSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                remoteBarSeeking = false
                val snapshot = remoteBarSnapshot ?: return
                val total = snapshot.durationMs ?: return
                val target = (seekBar?.progress ?: return).toLong() * total / BAR_SEEK_RESOLUTION
                viewLifecycleOwner.lifecycleScope.launch {
                    RemoteHub.seekTo(requireContext().applicationContext, snapshot.protocol, target)
                }
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            // Only while this screen is actually up: a page in the background has no bar to redraw.
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    renderRemoteBar()
                    delay(BAR_REFRESH_MS)
                }
            }
        }
    }

    private suspend fun renderRemoteBar() {
        val bar = binding?.remoteBar ?: return
        val snapshot = RemoteHub.snapshot(requireContext().applicationContext)
        remoteBarSnapshot = snapshot
        if (snapshot == null || !snapshot.hasMedia) {
            bar.root.isVisible = false
            return
        }
        bar.root.isVisible = true
        bar.remoteBarTitle.text = snapshot.title ?: snapshot.subtitle.orEmpty()
        bar.remoteBarDevice.text = listOfNotNull(snapshot.subtitle, snapshot.deviceName)
            .distinct()
            .joinToString(" \u00b7 ")
        bar.remoteBarPlayPause.setImageResource(
            if (snapshot.isPlaying) R.drawable.ic_baseline_pause_24
            else R.drawable.ic_baseline_play_arrow_24
        )
        val total = snapshot.durationMs
        val now = snapshot.positionMs
        bar.remoteBarProgressRow.isVisible = total != null && total > 0
        if (!remoteBarSeeking && total != null && total > 0 && now != null) {
            bar.remoteBarSeek.progress =
                ((now.toDouble() / total) * BAR_SEEK_RESOLUTION).roundToInt()
                    .coerceIn(0, BAR_SEEK_RESOLUTION)
        }
        bar.remoteBarPosition.text = if (now != null) {
            formatRemoteTime(now)
        } else {
            getString(R.string.remote_unknown_time)
        }
        bar.remoteBarDuration.text = if (total != null) {
            formatRemoteTime(total)
        } else {
            getString(R.string.remote_unknown_time)
        }
    }

    override fun onDestroyView() {
        // The tracking sheet and its search belong to this page too: cancelled here, so a lookup
        // still running cannot write into views whose window is gone.
        runCatching {
            com.lagradost.cloudstream3.utils.SeriesStats.removeListener(goldBarCountsListener)
        }
        runCatching { trackingSheet?.cancel() }
        trackingSheet = null
        // The follow picker and its search belong to this page too: the sheet was the only one that
        // was not torn down with the view, so it outlived the activity that opened it.
        runCatching { followPicker?.dismiss() }
        followPicker = null
        // The trailer popup belongs to this page: leaving it closes it, rather than a dialog and
        // a live WebView outliving the view that opened them.
        runCatching { TrailerPopup.dismissCurrent() }
        // A player left running in a dead page would hold its own WebView alive.
        runCatching { closeTrailerInline() }
        // The picker and the toast belong to this page too, and so does the busy flag: a lookup
        // cancelled by this teardown must not disable the next view's taps.
        runCatching { trailerSources?.dismiss() }
        trailerSources = null
        runCatching { trailerToast?.cancel() }
        trailerToast = null
        trailerBusy = false
        PanelsChildGestureRegionObserver.Provider.get().let { obs ->
            resultBinding?.resultCastItems?.let {
                obs.unregister(it)
            }

            obs.removeGestureRegionsUpdateListener(gestureRegionsListener)
        }

        updateUIEvent -= ::updateUI
        castContextRef?.let { castContext ->
            castStateListener?.let(castContext::removeCastStateListener)
            sessionListener?.let {
                castContext.sessionManager.removeSessionManagerListener(it, CastSession::class.java)
            }
        }
        // The countdown ticker belongs to this view: it must not outlive it.
        runCatching {
            resultBinding?.resultGoldBar?.removeCallbacks(goldBarTicker)
        }
        goldBarBoxes = null
        castContextRef = null
        castStateListener = null
        sessionListener = null
        playerHostView?.release()
        playerBinding = null
        resultBinding?.resultScroll?.setOnClickListener(null)
        resultBinding = null
        syncBinding = null
        recommendationBinding = null
        activity?.detachBackPressedCallback(this@ResultFragmentPhone.toString())
        super.onDestroyView()
    }

    var loadingDialog: Dialog? = null
    var popupDialog: Dialog? = null

    /**
     * Sets next focus to allow navigation up and down between 2 views
     * if either of them is null nothing happens.
     **/
    private fun setFocusUpAndDown(upper: View?, down: View?) {
        if (upper == null || down == null) return
        upper.nextFocusDownId = down.id
        down.nextFocusUpId = upper.id
    }

    var selectSeason: String? = null
    var selectEpisodeRange: String? = null

    private fun setUrl(url: String?) {
        if (url == null) {
            binding?.resultOpenInBrowser?.isVisible = false
            return
        }

        val valid = url.startsWith("http")

        binding?.resultOpenInBrowser?.apply {
            isVisible = valid
            setOnClickListener {
                context?.openBrowser(url)
            }
        }

        resultBinding?.resultReloadConnectionOpenInBrowser?.setOnClickListener {
            view?.context?.openBrowser(url)
        }

        resultBinding?.resultMetaSite?.setOnClickListener {
            view?.context?.openBrowser(url)
        }
    }

    private fun reloadViewModel(forceReload: Boolean) {
        if (!viewModel.hasLoaded() || forceReload) {
            val storedData = getStoredData() ?: return
            viewModel.load(
                activity,
                storedData.url,
                storedData.apiName,
                storedData.showFillers,
                storedData.dubStatus,
                storedData.start
            )
        }
    }

    override fun onResume() {
        afterPluginsLoadedEvent += ::reloadViewModel
        activity?.setNavigationBarColorCompat(R.attr.primaryBlackBackground)
        context?.let { ctx ->
            playerHostView?.onResume(ctx)
            playerHostView?.setupKeyEventListener()
        }
        resumeTrailerInline()
        super.onResume()
        PanelsChildGestureRegionObserver.Provider.get()
            .addGestureRegionsUpdateListener(gestureRegionsListener)
    }

    override fun onStop() {
        afterPluginsLoadedEvent -= ::reloadViewModel
        // A trailer left playing here keeps its audio running behind whatever he opened next.
        pauseTrailerInline()
        playerHostView?.onStop()
        super.onStop()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun updateUI(id: Int?) {
        syncModel.updateUserData()
        viewModel.reloadEpisodes()
    }

    override fun onBindingCreated(binding: FragmentResultSwipeBinding, savedInstanceState: Bundle?) {
        // Set up sub-binding references
        viewModel = ViewModelProvider(this)[ResultViewModel2::class.java]
        syncModel = ViewModelProvider(this)[SyncViewModel::class.java]
        updateUIEvent += ::updateUI

        resultBinding = binding.fragmentResult
        recommendationBinding = binding.resultRecommendations
        syncBinding = binding.resultSync

        // Set up trailer player
        val ctx = context ?: return
        playerHostView = PlayerView(ctx)
        playerHostView?.player = player
        playerHostView?.hasPipModeSupport = hasPipModeSupport
        playerHostView?.callbacks = this
        playerHostView?.bindViews(binding.root)
        playerBinding = binding.root.findViewById<View?>(R.id.player_holder)?.let {
            TrailerCustomLayoutBinding.bind(it)
        }
        playerHostView?.initialize()

        // ===== setup =====
        val storedData = getStoredData() ?: return
        activity?.window?.decorView?.clearFocus()
        activity?.loadCache()
        context?.updateHasTrailers()
        hideKeyboard(binding.root)
        if (storedData.restart || !viewModel.hasLoaded())
            viewModel.load(
                activity,
                storedData.url,
                storedData.apiName,
                storedData.showFillers,
                storedData.dubStatus,
                storedData.start
            )

        setUrl(storedData.url)
        syncModel.addFromUrl(storedData.url)
        val api = APIHolder.getApiFromNameNull(storedData.apiName)

        // This may not be 100% reliable, and may delay for small period
        // before resultCastItems will be scrollable again, but this does work
        // most of the time.
        binding.resultOverlappingPanels.registerEndPanelStateListeners(
            object : OverlappingPanelsLayout.PanelStateListener {
                override fun onPanelStateChange(panelState: PanelState) {
                    PanelsChildGestureRegionObserver.Provider.get().apply {
                        resultBinding?.resultCastItems?.let { register(it) }
                    }
                }
            }
        )

        // ===== ===== =====

        binding.resultSearch.isGone = storedData.name.isBlank()
        binding.resultSearch.setOnClickListener {
            QuickSearchFragment.pushSearch(activity, storedData.name)
        }

        resultBinding?.apply {
            resultReloadConnectionerror.setOnClickListener {
                viewModel.load(
                    activity,
                    storedData.url,
                    storedData.apiName,
                    storedData.showFillers,
                    storedData.dubStatus,
                    storedData.start
                )
            }

            resultCastItems.setLinearListLayout(
                isHorizontal = true,
                nextLeft = FOCUS_SELF,
                nextRight = FOCUS_SELF
            )
            /*resultCastItems.layoutManager = object : LinearListLayout(view.context) {
                override fun onRequestChildFocus(
                    parent: RecyclerView,
                    state: RecyclerView.State,
                    child: View,
                    focused: View?
                ): Boolean {
                    // Make the cast always focus the first visible item when focused
                    // from somewhere else. Otherwise, it jumps to the last item.
                    return if (parent.focusedChild == null) {
                        scrollToPosition(this.findFirstCompletelyVisibleItemPosition())
                        true
                    } else {
                        super.onRequestChildFocus(parent, state, child, focused)
                    }
                }
            }.apply {
                this.orientation = RecyclerView.HORIZONTAL
            }*/
            resultCastItems.setRecycledViewPool(ActorAdaptor.sharedPool)
            resultCastItems.adapter = ActorAdaptor()
            resultEpisodes.setRecycledViewPool(EpisodeAdapter.sharedPool)
            resultEpisodes.adapter =
                EpisodeAdapter(
                    api?.hasDownloadSupport == true,
                    { episodeClick ->
                        when (episodeClick.action) {
                            ACTION_DOWNLOAD_EPISODE, ACTION_DOWNLOAD_MIRROR -> {
                                requirePathForActions(listOf(episodeClick.action to episodeClick.data))
                            }

                            else -> viewModel.handleAction(episodeClick)
                        }
                    },
                    { downloadClickEvent ->
                        DownloadButtonSetup.handleDownloadClick(downloadClickEvent)
                    }

                )

            observeNullable(viewModel.selectedSorting) {
                resultSortButton.setText(it)
            }

            // Item 15: what the episode list shows, three switches, remembered.
            EpisodeViewOptions.load()
            resultEpisodeOrderButton.setOnClickListener { showEpisodeOrderDialog() }
            updateEpisodeOrderIcon()

            // Item 16: Settings -> Features can turn this button off again. With the button gone
            // the three filters it sets are cleared as well, or watched episodes would stay
            // hidden for ever with no control left to bring them back.
            val orderOn = FeatureFlags.isOn(FeatureFlags.EPISODE_ORDER)
            resultEpisodeOrderButton.isVisible = orderOn
            if (!orderOn && (EpisodeViewOptions.hideWatched || EpisodeViewOptions.hideImages ||
                    EpisodeViewOptions.hideDescription)
            ) {
                EpisodeViewOptions.save(
                    hideWatched = false,
                    hideImages = false,
                    hideDescription = false
                )
            }

            observe(viewModel.sortSelections) { sort ->
                resultBinding?.resultSortButton?.setOnClickListener { view ->
                    view?.context?.let { ctx ->
                        val names = sort
                            .mapNotNull { (text, r) ->
                                r to (text.asStringNull(ctx) ?: return@mapNotNull null)
                            }

                        activity?.showDialog(
                            names.map { it.second },
                            viewModel.selectedSortingIndex.value ?: -1,
                            ctx.getString(R.string.sort_by),
                            false,
                            {}) { itemId ->
                            viewModel.setSort(names[itemId].first)
                        }
                    }
                }
            }

            resultScroll.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                val dy = scrollY - oldScrollY
                if (dy > 0) { //check for scroll down
                    binding.resultBookmarkFab.shrink()
                } else if (dy < -5) {
                    binding.resultBookmarkFab.extend()
                }
                if (!isFullScreenPlayer && player.getIsPlaying()) {
                    if (scrollY > (resultBinding?.fragmentTrailer?.playerBackground?.height
                            ?: scrollY)
                    ) {
                        player.handleEvent(CSPlayerEvent.Pause)
                    }
                }
            })
        }

        binding.apply {
            resultOverlappingPanels.setStartPanelLockState(OverlappingPanelsLayout.LockState.CLOSE)
            resultOverlappingPanels.setEndPanelLockState(OverlappingPanelsLayout.LockState.CLOSE)
            resultBack.setOnClickListener {
                activity?.popCurrentPage()
            }

            activity?.attachBackPressedCallback(this@ResultFragmentPhone.toString()) {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    runDefault()
                } else resultOverlappingPanels.closePanels()
            }

            resultMiniSync.setOnClickListener {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    resultOverlappingPanels.openStartPanel()
                } else resultOverlappingPanels.closePanels()
            }

            /*
            resultMiniSync.setRecycledViewPool(ImageAdapter.sharedPool)
            resultMiniSync.adapter = ImageAdapter(
                nextFocusDown = R.id.result_sync_set_score,
                clickCallback = { action ->
                    if (action == IMAGE_CLICK || action == IMAGE_LONG_CLICK) {
                        if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                            resultOverlappingPanels.openStartPanel()
                        } else resultOverlappingPanels.closePanels()
                    }
                })
            */
            // The follow button and the details button write the whole state: his list and the
            // notifications together. The bell stays what it says it is, the notification switch:
            // while he follows the series it only turns new-episode notifications on or off.
            resultFollow.setOnClickListener { showFollowPicker() }
            resultBinding?.resultExtensionSearch?.setOnClickListener { showExtensionSearch() }
            // The trailer button: tap opens the trailer popup, which fills most of the screen and
            // closes on a drag down; long-press chooses which site to look the same title up on.
            // The trailer and the site-linking button live in their own row under the poster now,
            // with their names written on them; the old top-bar icon stays hidden.
            resultTrailerButton.isVisible = false
            resultBinding?.resultTrailerAction?.setOnClickListener { showTrailerPopup() }
            resultBinding?.resultTrailerAction?.setOnLongClickListener {
                showTrailerSources()
                true
            }
            // Item 16: Settings -> Features can turn the trailer button off again.
            resultBinding?.resultTrailerAction?.isVisible = FeatureFlags.isOn(FeatureFlags.TRAILER)
            // «التتبع» opens the information sites' sheet, which is a different search from the
            // extension picker above: nothing in it is playable, it is where the numbers come from.
            resultBinding?.resultTrackAction?.isVisible = FeatureFlags.isOn(FeatureFlags.TRACKING)
            resultBinding?.resultTrackAction?.setOnClickListener { showTrackingSheet() }
            resultBinding?.resultAddSync?.setOnClickListener { toggleFollowing() }
            resultSubscribe.setOnClickListener {
                val following = viewModel.followStatus.value ?: return@setOnClickListener
                if (!following) {
                    toggleFollowing()
                    return@setOnClickListener
                }
                viewModel.toggleSubscriptionStatus(context) { newStatus: Boolean? ->
                    if (newStatus == null) return@toggleSubscriptionStatus
                    if (newStatus) SubscriptionWorkManager.enqueuePeriodicWork(context)
                    showFollowToast(
                        if (newStatus) R.string.subscription_new
                        else R.string.subscription_deleted
                    )
                }
            }
            resultFavorite.setOnClickListener {
                viewModel.toggleFavoriteStatus(context) { newStatus: Boolean? ->
                    if (newStatus == null) return@toggleFavoriteStatus

                    val message = if (newStatus) {
                        R.string.favorite_added
                    } else {
                        R.string.favorite_removed
                    }

                    val name = (viewModel.page.value as? Resource.Success)?.value?.title
                        ?: com.lagradost.cloudstream3.utils.txt(R.string.no_data)
                            .asStringNull(context) ?: ""
                    showToast(
                        com.lagradost.cloudstream3.utils.txt(message, name),
                        Toast.LENGTH_SHORT
                    )
                }
            }
            // Item 16: the cast batch has its own switch; off means the entry is not offered.
            resultCastAction.isVisible =
                com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                    com.lagradost.cloudstream3.utils.FeatureFlags.CAST_BATCH
                )
            resultCastAction.setOnClickListener {
                // DLNA needs neither the Cast SDK nor a source that opts into casting, so the
                // flow opens here whatever the source supports.
                viewModel.startCastFlow()
            }
            setupRemoteBar()

            mediaRouteButton.apply {
                // Hidden from the first frame: the cast icon beside it is the entry now, and this
                // button is only kept attached because it owns the route selector and the device
                // list that the flow opens.
                isGone = true
                activity?.let { act ->
                    if (act.isCastApiAvailable()) {
                        try {
                            CastButtonFactory.setUpMediaRouteButton(act, this)
                            // The cast icon above runs the flow now. This button is not shown; it
                            // stays attached only so its device list can be opened from the
                            // flow's last step.
                            dialogFactory = object : MediaRouteDialogFactory() {
                                override fun onCreateChooserDialogFragment() =
                                    CastDeviceChooserDialogFragment()
                            }
                            CastContext.getSharedInstance(act.applicationContext) {
                                it.run()
                            }.addOnCompleteListener { task ->
                                isGone = true
                                // The view can be gone by the time the context resolves, and a
                                // listener added then would never be removed.
                                if (binding == null) return@addOnCompleteListener
                                if (task.isSuccessful) {
                                    val castContext = task.result
                                    castContextRef?.let { previous ->
                                        castStateListener?.let(previous::removeCastStateListener)
                                        sessionListener?.let {
                                            previous.sessionManager.removeSessionManagerListener(
                                                it,
                                                CastSession::class.java
                                            )
                                        }
                                    }
                                    val listener = CastStateListener { state ->
                                        viewModel.onCastStateChanged(state)
                                    }
                                    val sessions = object : SessionManagerListener<CastSession> {
                                        override fun onSessionStarted(
                                            session: CastSession,
                                            sessionId: String
                                        ) = viewModel.onCastStateChanged(CastState.CONNECTED)

                                        override fun onSessionStartFailed(
                                            session: CastSession,
                                            error: Int
                                        ) = viewModel.onCastSessionFailed()

                                        override fun onSessionResumed(
                                            session: CastSession,
                                            wasSuspended: Boolean
                                        ) = Unit

                                        override fun onSessionEnding(session: CastSession) = Unit

                                        override fun onSessionEnded(session: CastSession, error: Int) = Unit

                                        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit

                                        override fun onSessionStarting(session: CastSession) = Unit

                                        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

                                        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
                                    }
                                    castStateListener = listener
                                    sessionListener = sessions
                                    castContextRef = castContext
                                    castContext.addCastStateListener(listener)
                                    castContext.sessionManager.addSessionManagerListener(
                                        sessions,
                                        CastSession::class.java
                                    )
                                }
                            }
                            // this shit leaks for some reason
                            //castContext.addCastStateListener { state ->
                            //    media_route_button?.isGone = state == CastState.NO_DEVICES_AVAILABLE
                            //}
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }
            }
        }

        playerBinding?.apply {
            playerOpenSource.setOnClickListener {
                currentTrailers.getOrNull(currentTrailerIndex)?.let { (_, ogTrailerLink) ->
                    context?.openBrowser(ogTrailerLink)
                }
            }
        }

        recommendationBinding?.apply {
            resultRecommendationsList.apply {
                spanCount = 3
                setRecycledViewPool(SearchAdapter.sharedPool)
                adapter =
                    SearchAdapter(
                        this,
                    ) { callback ->
                        SearchHelper.handleSearchClickCallback(callback)
                    }
            }
        }


        /*
        result_bookmark_button?.setOnClickListener {
            it.popupMenuNoIcons(
                items = WatchType.values()
                    .map { watchType -> Pair(watchType.internalId, watchType.stringRes) },
                //.map { watchType -> Triple(watchType.internalId, watchType.iconRes, watchType.stringRes) },
            ) {
                viewModel.updateWatchStatus(WatchType.fromInternalId(this.itemId))
            }
        }*/

        observeNullable(viewModel.resumeWatching) { resume ->
            resultBinding?.apply {
                if (resume == null) {
                    resultResumeParent.isVisible = false
                    resultPlayParent.isVisible = true
                    resultResumeProgressHolder.isVisible = false
                    return@observeNullable
                }
                resultResumeParent.isVisible = true
                resume.progress?.let { progress ->
                    resultNextSeriesButton.isVisible = false
                    resultResumeSeriesTitle.apply {
                        isVisible = !resume.isMovie
                        text =
                            if (resume.isMovie) null else context?.getNameFull(
                                resume.result.name,
                                resume.result.episode,
                                resume.result.season
                            )
                    }
                    if (resume.isMovie) {
                        resultPlayParent.isGone = true
                        resultResumeSeriesProgressText.isVisible = true
                        resultResumeSeriesProgressText.setText(progress.progressLeft)
                    }
                    resultResumeSeriesProgress.apply {
                        isVisible = true
                        this.max = progress.maxProgress
                        this.progress = progress.progress
                    }
                    resultResumeProgressHolder.isVisible = true
                } ?: run {
                    resultResumeProgressHolder.isVisible = false
                    if (!resume.isMovie) {
                        resultNextSeriesButton.isVisible = true
                        resultNextSeriesButton.text = context?.getNameFull(
                            resume.result.name,
                            resume.result.episode,
                            resume.result.season
                        )
                    }
                    resultResumeSeriesProgress.isVisible = false
                    resultResumeSeriesTitle.isVisible = false
                    resultResumeSeriesProgressText.isVisible = false
                }

                resultResumeSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
                resultNextSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
            }
        }

        observeNullable(viewModel.subscribeStatus) { isSubscribed ->
            binding.resultSubscribe.isVisible = isSubscribed != null
            if (isSubscribed == null) return@observeNullable

            val drawable = if (isSubscribed) {
                R.drawable.ic_baseline_notifications_active_24
            } else {
                R.drawable.baseline_notifications_none_24
            }

            binding.resultSubscribe.setImageResource(drawable)
        }

        observeNullable(viewModel.favoriteStatus) { isFavorite ->
            binding.resultFavorite.isVisible = isFavorite != null
            if (isFavorite == null) return@observeNullable

            val drawable = if (isFavorite) {
                R.drawable.ic_baseline_favorite_24
            } else {
                R.drawable.ic_baseline_favorite_border_24
            }

            binding.resultFavorite.setImageResource(drawable)
        }

        observeNullable(viewModel.followStatus) { following ->
            binding.resultFollow.isVisible = FeatureFlags.isOn(FeatureFlags.FOLLOW) && following != null
            resultBinding?.resultAddSync?.isVisible =
                FeatureFlags.isOn(FeatureFlags.FOLLOW) && following != null
            // The gold bar belongs to a series he follows, and it goes when he stops following.
            // The bar shows for a series he follows, and for one he linked in the tracking sheet
            // whether or not a streaming site is followed at all; loadGoldBar decides which.
            if (FeatureFlags.isOn(FeatureFlags.GOLD_BAR)) {
                viewModel.loadGoldBar(context)
            } else {
                viewModel.clearGoldBar()
            }
            if (following == null) return@observeNullable

            binding.resultFollow.setImageResource(
                if (following) R.drawable.ic_baseline_bookmark_24
                else R.drawable.ic_baseline_bookmark_border_24
            )
            binding.resultFollow.contentDescription = getString(
                if (following) R.string.follow_button_following
                else R.string.follow_button_follow
            )
            resultBinding?.resultAddSync?.apply {
                setText(
                    if (following) R.string.follow_button_following
                    else R.string.follow_button_follow
                )
                setIconResource(
                    if (following) R.drawable.ic_baseline_check_24
                    else R.drawable.ic_baseline_add_24
                )
            }
        }

        observeNullable(viewModel.goldBar) { boxes ->
            renderGoldBar(boxes)
        }
        // The box's number is the files on the phone. A download landing while the bar is on
        // screen used to leave the count where it was until the page was opened again, so the bar
        // re-reads its counts when the download scan reports a change.
        com.lagradost.cloudstream3.utils.SeriesStats.addListener(goldBarCountsListener)

        // The list's switches, changed from its own dialog or from the cast sheet, redraw the
        // list here so the two views of one setting can never disagree.
        observeNullable(viewModel.episodeOptionsChanged) {
            updateEpisodeOrderIcon()
            val current = viewModel.episodes.value
            if (current is Resource.Success) {
                val shown = visibleEpisodes(current.value)
                resultBinding?.resultEpisodes?.let { list ->
                    (list.adapter as? EpisodeAdapter)?.submitList(shown)
                }
            }
        }

        observeNullable(viewModel.episodes) { episodes ->
            resultBinding?.apply {
                // no failure?
                resultEpisodeLoading.isVisible = episodes is Resource.Loading
                resultEpisodes.isVisible = episodes is Resource.Success
                resultBatchDownloadButton.isVisible =
                    episodes is Resource.Success && episodes.value.isNotEmpty()

                if (episodes is Resource.Success) {
                    val shown = visibleEpisodes(episodes.value)
                    (resultEpisodes.adapter as? EpisodeAdapter)?.submitList(shown)

                    // The bar counts the seasons on the page, so it cannot be read before they are
                    // here: the first paint used the tracker's own numbers, and only a side effect of
                    // the poster's stats put the page's seasons in - which an unchanged revisit never
                    // fired and a page served from the saved copy skipped altogether. Read it from
                    // the page itself, cached or not.
                    if (episodes.value.isNotEmpty() &&
                        FeatureFlags.isOn(FeatureFlags.GOLD_BAR)
                    ) {
                        viewModel.loadGoldBar(context)
                    }

                    // Item 17: from now on this series' poster counts what is left. Not from a
                    // saved page: its list can be old, and the count would shrink and look caught up.
                    if (viewModel.servedFromCache.value != true) {
                        val allEpisodes = episodes.value
                        // The show's own pair, both numbers from the same scope: the list on screen
                        // is one season when the picker is on one, and the poster is the series.
                        val counts = viewModel.seriesEpisodeCounts()
                        SeriesStats.recordEpisodes(
                            allEpisodes.firstOrNull()?.parentId,
                            counts.first.takeIf { it > 0 } ?: allEpisodes.size,
                            if (counts.first > 0) counts.second
                            else allEpisodes.count { it.videoWatchState == VideoWatchState.Watched }
                        )
                    }

                    // Show quality dialog with all sources
                    resultBatchDownloadButton.setOnLongClickListener {
                        ioSafe {
                            val defaultSources = QualityProfileDialog.getAllDefaultSources()
                            val activity = activity ?: return@ioSafe
                            activity.runOnUiThread {
                                QualityProfileDialog(
                                    activity,
                                    R.style.DialogFullscreenPlayer,
                                    defaultSources,
                                ).show()
                            }
                        }

                        true
                    }

                    resultBatchDownloadButton.setOnClickListener { view ->
                        val episodeStart =
                            episodes.value.firstOrNull()?.episode ?: return@setOnClickListener
                        val episodeEnd =
                            episodes.value.lastOrNull()?.episode ?: return@setOnClickListener

                        val episodeRange = if (episodeStart == episodeEnd) {
                            episodeStart.toString()
                        } else {
                            txt(
                                R.string.episodes_range,
                                episodeStart,
                                episodeEnd
                            ).asString(view.context)
                        }

                        val rangeMessage = txt(
                            R.string.download_episode_range,
                            episodeRange
                        ).asString(view.context)

                        AlertDialog.Builder(view.context, R.style.AlertDialogCustom)
                            .setTitle(R.string.download_all)
                            .setMessage(rangeMessage)
                            .setPositiveButton(R.string.yes) { _, _ ->
                                requirePathForActions(episodes.value.map { ACTION_DOWNLOAD_EPISODE to it })
                            }
                            .setNegativeButton(R.string.cancel) { _, _ -> }.show()
                    }
                }
            }
        }

        observeNullable(viewModel.movie) { data ->
            resultBinding?.apply {
                resultPlayMovie.isVisible = data is Resource.Success
                downloadButton.isVisible =
                    data is Resource.Success && viewModel.currentRepo?.api?.hasDownloadSupport == true

                (data as? Resource.Success)?.value?.let { (text, ep) ->
                    resultPlayMovie.setText(text)
                    resultPlayMovie.setOnClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_CLICK_DEFAULT, ep)
                        )
                    }
                    resultPlayMovie.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }
                    resultResumeSeriesButton.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }

                    val status = VideoDownloadManager.downloadStatus[ep.id]
                    downloadButton.setStatus(status)
                    downloadButton.setDefaultClickListener(
                        DownloadObjects.DownloadEpisodeCached(
                            name = ep.name,
                            poster = ep.poster,
                            episode = 0,
                            season = null,
                            id = ep.id,
                            parentId = ep.id,
                            score = ep.score,
                            description = ep.description,
                            cacheTime = System.currentTimeMillis(),
                        ),
                        null
                    ) { click ->
                        context?.let { openBatteryOptimizationSettings(it) }

                        when (click.action) {
                            DOWNLOAD_ACTION_DOWNLOAD -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_EPISODE to ep))
                            }

                            DOWNLOAD_ACTION_LONG_CLICK -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_MIRROR to ep))
                            }

                            else -> DownloadButtonSetup.handleDownloadClick(click)
                        }
                    }
                }
            }
        }

        observe(viewModel.page) { data ->
            if (data == null) return@observe
            resultBinding?.apply {
                // The saved-page line belongs to the page, not to the trailer: it is set here, on
                // every page, so a page served from disk always says so and a fresh one never does.
                resultOfflineNotice.isVisible = viewModel.servedFromCache.value == true
                PanelsChildGestureRegionObserver.Provider.get().apply {
                    register(resultCastItems)
                }
                (data as? Resource.Success)?.value?.let { d ->
                    resultVpn.setText(d.vpnText)
                    resultInfo.setText(d.metaText)
                    resultNoEpisodes.setText(d.noEpisodesFoundText)
                    resultTitle.setText(d.titleText)
                    resultMetaSite.setText(d.apiName)
                    resultMetaType.setText(d.typeText)
                    resultMetaYear.setText(d.yearText)
                    resultMetaDuration.setText(d.durationText)
                    resultMetaRating.setText(d.ratingText)
                    resultMetaStatus.setText(d.onGoingText)
                    resultMetaContentRating.setText(d.contentRatingText)
                    resultCastText.setText(d.actorsText)
                    resultNextAiring.setText(d.nextAiringEpisode)
                    resultNextAiringTime.setText(d.nextAiringDate)
                    resultPoster.loadImage(d.posterImage, headers = d.posterHeaders) {
                        error {
                            getImageFromDrawable(
                                context ?: return@error null,
                                R.drawable.default_cover
                            )
                        }
                    }
                    resultPosterBackground.loadImage(
                        d.posterBackgroundImage,
                        headers = d.posterHeaders
                    ) {
                        error {
                            getImageFromDrawable(
                                context ?: return@error null,
                                R.drawable.default_cover
                            )
                        }
                    }

                    bindLogo(
                        url = d.logoUrl,
                        headers = d.posterHeaders,
                        titleView = resultTitle,
                        logoView = backgroundPosterWatermarkBadge
                    )

                    // One small line of plot; a tap opens the rest, a second tap closes it again.
                    var isExpanded = false
                    resultDescription.apply {
                        setTextHtml(d.plotText)
                        maxLines = 1
                        setOnClickListener {
                            isExpanded = !isExpanded
                            maxLines = if (isExpanded) Integer.MAX_VALUE else 1
                        }
                    }

                    // The genre chips are gone: he does not want them on the page at all.
                    resultTagHolder?.isGone = true

                    resultComingSoon.isVisible = d.comingSoon
                    resultDataHolder.isGone = d.comingSoon

                    val prefs =
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(root.context)
                    val showCast = prefs.getBoolean(
                        root.context.getString(R.string.show_cast_in_details_key),
                        true
                    )

                    resultCastItems.isGone = !showCast || d.actors.isNullOrEmpty()
                    (resultCastItems.adapter as? ActorAdaptor)?.submitList(if (showCast) d.actors else emptyList())

                    if (d.contentRatingText == null) {
                        // If there is no rating to display, we don't want an empty gap
                        resultMetaContentRating.width = 0
                    }

                    if (syncModel.addSyncs(d.syncData)) {
                        syncModel.updateMetaAndUser()
                        syncModel.updateSynced()
                    } else {
                        syncModel.addFromUrl(d.url)
                    }

                    binding.apply {
                        resultSearch.isGone = d.title.isBlank()
                        resultSearch.setOnClickListener {
                            QuickSearchFragment.pushSearch(activity, d.title)
                        }

                        resultShare.setOnClickListener {
                            try {
                                val i = Intent(Intent.ACTION_SEND)
                                val nameBase64 =
                                    base64Encode(d.apiName.toString().toByteArray(Charsets.UTF_8))
                                val urlBase64 = base64Encode(d.url.toByteArray(Charsets.UTF_8))
                                val encodedUri = URLEncoder.encode(
                                    "$APP_STRING_SHARE:$nameBase64?$urlBase64",
                                    "UTF-8"
                                )
                                val redirectUrl =
                                    "https://recloudstream.github.io/csredirect?redirectto=$encodedUri"
                                i.type = "text/plain"
                                i.putExtra(Intent.EXTRA_SUBJECT, d.title)
                                i.putExtra(Intent.EXTRA_TEXT, redirectUrl)
                                startActivity(Intent.createChooser(i, d.title))
                            } catch (e: Exception) {
                                logError(e)
                            }
                        }
                        setUrl(d.url)
                        resultBookmarkFab.apply {
                            isVisible = true
                            extend()
                        }
                    }
                }

                (data as? Resource.Failure)?.let { data ->
                    @SuppressLint("SetTextI18n")
                    resultErrorText.text = storedData.url.plus("\n") + data.errorString
                }

                binding.resultBookmarkFab.isVisible = data is Resource.Success
                resultFinishLoading.isVisible = data is Resource.Success

                resultLoading.isVisible = data is Resource.Loading

                resultLoadingError.isVisible = data is Resource.Failure
                resultErrorText.isVisible = data is Resource.Failure
                resultReloadConnectionOpenInBrowser.isVisible = data is Resource.Failure

                resultTitle.setOnLongClickListener {
                    clipboardHelper(
                        com.lagradost.cloudstream3.utils.txt(R.string.title),
                        resultTitle.text
                    )
                    true
                }
            }
        }

        observeNullable(viewModel.episodesCountText) { count ->
            resultBinding?.resultEpisodesText.setText(count)
        }

        observeNullable(viewModel.selectPopup) { popup ->
            if (popup == null) {
                popupDialog?.dismissSafe(activity)
                popupDialog = null
                return@observeNullable
            }
            popupDialog?.dismissSafe(activity)

            popupDialog = activity?.let { act ->
                val options = popup.getOptions(act)
                val title = popup.getTitle(act)

                act.showBottomDialogInstant(
                    options, title, {
                        popupDialog = null
                        popup.callback(null)
                    }, {
                        popupDialog = null
                        popup.callback(it)
                    }
                )
            }
        }

        observeNullable(viewModel.castDevicePickerRequest) { request ->
            if (request == true) {
                viewModel.consumeCastDevicePickerRequest()
                val selector = binding?.mediaRouteButton?.routeSelector
                val alreadyShowing =
                    parentFragmentManager.findFragmentByTag(CAST_CHOOSER_TAG) != null
                if (selector == null || alreadyShowing) {
                    // No selector means cast is not available here at all: say so instead of
                    // dropping him back on the same menu with nothing happening.
                    if (selector == null) {
                        Toast.makeText(
                            requireContext(),
                            R.string.cast_unavailable,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    viewModel.onCastDevicePickerClosed(false)
                } else {
                    // Shown directly rather than through the button: the button opens its
                    // controller dialog when a route is already selected, and then our chooser
                    // never runs and nothing reports back at all.
                    val before = runCatching {
                        MediaRouter.getInstance(requireContext()).selectedRoute?.id
                    }.getOrNull()
                    CastDeviceChooserDialogFragment.create(selector, before)
                        .show(parentFragmentManager, CAST_CHOOSER_TAG)
                }
            }
        }

        // The device list is a sibling in this FragmentManager, not this fragment's child, so its
        // answer cannot come back through parentFragment: it arrives on the manager's own result
        // channel, which a re-created page hears just the same.
        parentFragmentManager.setFragmentResultListener(
            CAST_CHOOSER_RESULT,
            viewLifecycleOwner
        ) { _, result ->
            viewModel.onCastDevicePickerClosed(
                result.getBoolean(CAST_CHOOSER_PICKED, false)
            )
        }

        observe(viewModel.trailers) { trailers ->
            setTrailers(trailers.flatMap { it.mirros }) // I don't care about subtitles yet!
        }

        observe(syncModel.synced) { list ->
            syncBinding?.resultSyncNames?.text =
                list.filter { it.isSynced && it.hasAccount }.joinToString { it.name }

            val newList = list.filter { it.isSynced && it.hasAccount }

            binding.resultMiniSync.isVisible = newList.isNotEmpty()
        }


        var currentSyncProgress = 0
        fun setSyncMaxEpisodes(totalEpisodes: Int?) {
            syncBinding?.resultSyncEpisodes?.max = (totalEpisodes ?: 0) * 1000

            safe {
                val ctx = syncBinding?.resultSyncEpisodes?.context
                syncBinding?.resultSyncMaxEpisodes?.text =
                    totalEpisodes?.let { episodes ->
                        ctx?.getString(R.string.sync_total_episodes_some)?.format(episodes)
                    } ?: run {
                        ctx?.getString(R.string.sync_total_episodes_none)
                    }
            }
        }
        observe(syncModel.metadata) { meta ->
            when (meta) {
                is Resource.Success -> {
                    val d = meta.value
                    syncBinding?.resultSyncEpisodes?.progress = currentSyncProgress * 1000
                    setSyncMaxEpisodes(d.totalEpisodes)

                    viewModel.setMeta(d, syncModel.getSyncs())
                }

                is Resource.Loading -> {
                    syncBinding?.resultSyncMaxEpisodes?.text =
                        syncBinding?.resultSyncMaxEpisodes?.context?.getString(R.string.sync_total_episodes_none)
                }

                else -> {}
            }
        }


        observe(syncModel.userData) { status ->
            var closed = false
            syncBinding?.apply {
                when (status) {
                    is Resource.Failure -> {
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = false
                        closed = true
                    }

                    is Resource.Loading -> {
                        resultSyncLoadingShimmer.startShimmer()
                        resultSyncLoadingShimmer.isVisible = true
                        resultSyncHolder.isVisible = false
                    }

                    is Resource.Success -> {
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = true

                        val d = status.value
                        val desiredScore = d.score?.toFloat(1) ?: 0.0f
                        val totalSteps = (resultSyncRating.valueTo / resultSyncRating.stepSize)
                        val desiredStep = (totalSteps * desiredScore).roundToInt()
                        resultSyncRating.value = desiredStep * resultSyncRating.stepSize

                        resultSyncCheck.setItemChecked(d.status.internalId + 1, true)
                        val watchedEpisodes = d.watchedEpisodes ?: 0
                        currentSyncProgress = watchedEpisodes

                        d.maxEpisodes?.let {
                            // don't directly call it because we don't want to override metadata observe
                            setSyncMaxEpisodes(it)
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            resultSyncEpisodes.setProgress(watchedEpisodes * 1000, true)
                        } else {
                            resultSyncEpisodes.progress = watchedEpisodes * 1000
                        }
                        resultSyncCurrentEpisodes.text =
                            Editable.Factory.getInstance()?.newEditable(watchedEpisodes.toString())
                        safe { // format might fail
                            val text = d.score?.toFloat(10)?.roundToInt()?.let {
                                context?.getString(R.string.sync_score_format)?.format(it)
                            } ?: "?"
                            resultSyncScoreText.text = text
                        }
                    }

                    null -> {
                        closed = false
                    }
                }
            }
            binding.resultOverlappingPanels.setStartPanelLockState(if (closed) OverlappingPanelsLayout.LockState.CLOSE else OverlappingPanelsLayout.LockState.UNLOCKED)
        }
        observe(viewModel.recommendations) { recommendations ->
            setRecommendations(recommendations, null)
        }
        context?.let { ctx ->
            val arrayAdapter = ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)
            /*
            -1 -> None
            0 -> Watching
            1 -> Completed
            2 -> OnHold
            3 -> Dropped
            4 -> PlanToWatch
            5 -> ReWatching
            */
            val items = listOf(
                R.string.none,
                R.string.type_watching,
                R.string.type_completed,
                R.string.type_on_hold,
                R.string.type_dropped,
                R.string.type_plan_to_watch,
                R.string.type_re_watching
            ).map { ctx.getString(it) }
            arrayAdapter.addAll(items)
            syncBinding?.apply {
                resultSyncCheck.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                resultSyncCheck.adapter = arrayAdapter
                setListViewHeightBasedOnItems(resultSyncCheck)

                resultSyncCheck.setOnItemClickListener { _, _, which, _ ->
                    syncModel.setStatus(which - 1)
                }

                resultSyncRating.addOnChangeListener { it, value, fromUser ->
                    if (fromUser) syncModel.setScore(Score.from(value, it.valueTo.roundToInt()))
                }

                resultSyncAddEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(1)
                }

                resultSyncSubEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(-1)
                }

                resultSyncCurrentEpisodes.doOnTextChanged { text, _, before, count ->
                    if (count == before) return@doOnTextChanged
                    text?.toString()?.toIntOrNull()?.let { ep ->
                        syncModel.setEpisodes(ep)
                    }
                }
            }
        }

        syncBinding?.resultSyncSetScore?.setOnClickListener {
            syncModel.publishUserData()
        }

        observe(viewModel.watchStatus) { watchType ->
            binding.resultBookmarkFab.apply {
                setText(watchType.stringRes)
                if (watchType == WatchType.NONE) {
                    context?.colorFromAttribute(R.attr.white)
                } else {
                    context?.colorFromAttribute(R.attr.colorPrimary)
                }?.let {
                    val colorState = ColorStateList.valueOf(it)
                    iconTint = colorState
                    setTextColor(colorState)
                }

                setOnClickListener { fab ->
                    activity?.showBottomDialog(
                        WatchType.entries.map { fab.context.getString(it.stringRes) }.toList(),
                        watchType.ordinal,
                        fab.context.getString(R.string.action_add_to_bookmarks),
                        showApply = false,
                        {}) {
                        val picked = WatchType.entries[it]
                        viewModel.updateWatchStatus(
                            picked,
                            context,
                            statusChangedCallback = {
                                // The bookmark and the subscription are the same followed state,
                                // so a status picked here carries the notification half with it.
                                viewModel.setFollowing(picked != WatchType.NONE, context)
                            }
                        )
                    }
                }
            }
        }


        observeNullable(viewModel.loadedLinks) { load ->
            if (load == null) {
                loadingDialog?.dismissSafe(activity)
                loadingDialog = null
                return@observeNullable
            }
            if (loadingDialog?.isShowing != true) {
                loadingDialog?.dismissSafe(activity)
                loadingDialog = null
            }
            loadingDialog = loadingDialog ?: context?.let { ctx ->
                val builder = BottomSheetDialog(ctx)
                builder.setContentView(R.layout.bottom_loading)
                builder.setOnDismissListener {
                    loadingDialog = null
                    viewModel.cancelLinks()
                }
                builder.setCanceledOnTouchOutside(true)
                builder.show()
                builder
            }
            loadingDialog?.findViewById<MaterialButton>(R.id.overlay_loading_skip_button)?.apply {
                if (load.linksLoaded <= 0) {
                    isInvisible = true
                } else {
                    setOnClickListener {
                        viewModel.skipLoading()
                    }
                    isVisible = true
                    @SuppressLint("SetTextI18n")
                    text = "${context.getString(R.string.skip_loading)} (${load.linksLoaded})"
                }
            }
        }

        observeNullable(viewModel.selectedSeason) { text ->
            resultBinding?.apply {
                resultSeasonButton.setText(text)

                selectSeason =
                    text?.asStringNull(resultSeasonButton.context)
                // If the season button is visible the result season button will be next focus down
                if (resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultSeasonButton)
                }
            }
        }

        observeNullable(viewModel.selectedDubStatus) { status ->
            resultBinding?.apply {
                resultDubSelect.setText(status)

                if (resultDubSelect.isVisible && !resultSeasonButton.isVisible && !resultEpisodeSelect.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultDubSelect)
                }
            }
        }
        observeNullable(viewModel.selectedRange) { range ->
            resultBinding?.apply {
                resultEpisodeSelect.setText(range)

                selectEpisodeRange = range?.asStringNull(resultEpisodeSelect.context)
                // If Season button is invisible then the bookmark button next focus is episode select
                if (resultEpisodeSelect.isVisible && !resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultEpisodeSelect)
                }
            }
        }

//        val preferDub = context?.getApiDubstatusSettings()?.all { it == DubStatus.Dubbed } == true

        observe(viewModel.dubSubSelections) { range ->
            resultBinding?.resultDubSelect?.setOnClickListener { view ->
                view?.context?.let { ctx ->
                    view.popupMenuNoIconsAndNoStringRes(
                        range
                            .mapNotNull { (text, status) ->
                                Pair(
                                    status.ordinal,
                                    text?.asStringNull(ctx) ?: return@mapNotNull null
                                )
                            }) {
                        viewModel.changeDubStatus(DubStatus.entries[itemId])
                    }
                }
            }
        }

        observe(viewModel.rangeSelections) { range ->
            resultBinding?.resultEpisodeSelect?.setOnClickListener { view ->
                view?.context?.let { ctx ->
                    val names = range
                        .mapNotNull { (text, r) ->
                            r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                        }

                    activity?.showDialog(
                        names.map { it.second },
                        names.indexOfFirst { it.second == selectEpisodeRange },
                        ctx.getString(R.string.episodes),
                        false,
                        {}) { itemId ->
                        viewModel.changeRange(names[itemId].first)
                    }
                }
            }
        }

        observe(viewModel.seasonSelections) { seasonList ->
            resultBinding?.resultSeasonButton?.setOnClickListener { view ->

                view?.context?.let { ctx ->
                    val names = seasonList
                        .mapNotNull { (text, r) ->
                            r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                        }

                    activity?.showDialog(
                        names.map { it.second },
                        names.indexOfFirst { it.second == selectSeason },
                        ctx.getString(R.string.season),
                        false,
                        {}) { itemId ->
                        viewModel.changeSeason(names[itemId].first)
                    }


                    //view.popupMenuNoIconsAndNoStringRes(names.mapIndexed { index, (_, name) ->
                    //    index to name
                    //}) {
                    //    viewModel.changeSeason(names[itemId].first)
                    //}
                }
            }
        }
    }

    private fun resumeAction(
        storedData: ResultFragment.StoredData,
        resume: ResumeWatchingStatus
    ) {
        viewModel.handleAction(
            EpisodeClickEvent(
                storedData.playerAction, //?: ACTION_PLAY_EPISODE_IN_PLAYER,
                resume.result
            )
        )
    }

    override fun onPause() {
        playerHostView?.releaseKeyEventListener()
        super.onPause()
        PanelsChildGestureRegionObserver.Provider.get()
            .addGestureRegionsUpdateListener(gestureRegionsListener)
    }

    private fun setRecommendations(rec: List<SearchResponse>?, validApiName: String?) {
        val isInvalid = rec.isNullOrEmpty()
        val matchAgainst = validApiName ?: rec?.firstOrNull()?.apiName

        recommendationBinding?.apply {
            root.isGone = isInvalid
            root.post {
                rec?.let { list ->
                    (resultRecommendationsList.adapter as? SearchAdapter)?.submitList(list.filter { it.apiName == matchAgainst })
                }
            }
        }

        binding?.apply {
            resultRecommendationsBtt.isGone = isInvalid
            resultRecommendationsBtt.setOnClickListener {
                // L1: the panel is asked for by name. This button opens the end panel, so the
                // open branch is the one where it is not already showing.
                val atEnd = resultOverlappingPanels.getSelectedPanel() ==
                        OverlappingPanelsLayout.Panel.END
                val nextFocusDown = if (atEnd) {
                    resultOverlappingPanels.closePanels()
                    R.id.result_description
                } else {
                    resultOverlappingPanels.openEndPanel()
                    R.id.result_recommendations
                }
                resultBinding?.apply {
                    resultRecommendationsBtt.nextFocusDownId = nextFocusDown
                    resultSearch.nextFocusDownId = nextFocusDown
                    resultOpenInBrowser.nextFocusDownId = nextFocusDown
                    resultShare.nextFocusDownId = nextFocusDown
                }
            }
            resultOverlappingPanels.setEndPanelLockState(if (isInvalid) OverlappingPanelsLayout.LockState.CLOSE else OverlappingPanelsLayout.LockState.UNLOCKED)

            rec?.map { it.apiName }?.distinct()?.let { apiNames ->
                // very dirty selection
                recommendationBinding?.resultRecommendationsFilterButton?.apply {
                    isVisible = apiNames.size > 1
                    text = matchAgainst
                    setOnClickListener { _ ->
                        activity?.showBottomDialog(
                            apiNames,
                            apiNames.indexOf(matchAgainst),
                            getString(R.string.home_change_provider_img_des), false, {}
                        ) {
                            setRecommendations(rec, apiNames[it])
                        }
                    }
                }
            } ?: run {
                recommendationBinding?.resultRecommendationsFilterButton?.isVisible = false
            }
        }
    }
}

/**
 * Today's device list, unchanged, with one addition: it reports when it closed and whether a
 * device was picked, so the cast flow can go back to its last question instead of dropping the
 * episode and the source that were already chosen.
 *
 * The answer is decided from what changed: a live session, or a selected route that is not the
 * one that was selected before and not the default. That way a device left over from an earlier
 * session cannot be mistaken for a pick, and a back-out after a rotation still reports.
 */
class CastDeviceChooserDialogFragment : MediaRouteChooserDialogFragment() {
    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        val ctx = context ?: return
        val router = MediaRouter.getInstance(ctx)
        val before = arguments?.getString(ARG_ROUTE_ID)
        val after = router.selectedRoute?.id
        // A live session answers for itself rather than through the page: the page can be gone by
        // the time the list closes, and the answer must not depend on it being there.
        val sessionLive = runCatching {
            CastContext.getSharedInstance(ctx).sessionManager.currentCastSession != null
        }.getOrDefault(false)
        val picked = sessionLive ||
            (after != null && after != before && after != router.defaultRoute?.id)
        // The page that opened this list is a sibling in the same FragmentManager, not this
        // dialog's parent, so parentFragment is null here and the answer would go nowhere. It goes
        // back on that manager's own result channel instead.
        parentFragmentManager.setFragmentResult(
            CAST_CHOOSER_RESULT,
            Bundle().apply { putBoolean(CAST_CHOOSER_PICKED, picked) }
        )
    }

    companion object {
        private const val ARG_ROUTE_ID = "cast_route_id_before"

        fun create(
            selector: MediaRouteSelector,
            routeIdBefore: String?
        ): CastDeviceChooserDialogFragment = CastDeviceChooserDialogFragment().apply {
            arguments = Bundle().apply { putString(ARG_ROUTE_ID, routeIdBefore) }
            setRouteSelector(selector)
        }
    }
}
