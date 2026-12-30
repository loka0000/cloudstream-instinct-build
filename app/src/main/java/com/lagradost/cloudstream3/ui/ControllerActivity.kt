package com.lagradost.cloudstream3.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Menu
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.annotation.JsonProperty
import com.google.android.gms.cast.MediaLoadOptions
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus.REPEAT_MODE_REPEAT_OFF
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.cast.framework.media.uicontroller.UIController
import com.google.android.gms.cast.framework.media.widget.ExpandedControllerActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.subtitles.ChromecastSubtitlesFragment
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.CastHelper.awaitLinks
import com.lagradost.cloudstream3.utils.CastHelper.getMediaInfo
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt
import org.json.JSONObject

private fun RemoteMediaClient.getItemIndex(): Int? {
    return try {
        val index = this.mediaQueue.itemIds.indexOf(this.currentItem?.itemId ?: 0)
        if (index < 0) null else index
    } catch (_: Exception) {
        null
    }
}

class SkipNextEpisodeController(val view: ImageView) : UIController() {
    init {
        view.setImageResource(R.drawable.ic_baseline_skip_next_24)
        view.setOnClickListener {
            remoteMediaClient?.let {
                it.queueNext(JSONObject())
                view.visibility = GONE // TO PREVENT MULTI CLICK
            }
        }
    }

    override fun onMediaStatusUpdated() {
        super.onMediaStatusUpdated()
        view.visibility = GONE
        val currentIdIndex = remoteMediaClient?.getItemIndex() ?: return
        val itemCount = remoteMediaClient?.mediaQueue?.itemCount ?: return
        if (itemCount - currentIdIndex > 1 && remoteMediaClient?.isLoadingNextItem == false) {
            view.visibility = VISIBLE
        }
    }
}

class SkipPreviousEpisodeController(val view: ImageView) : UIController() {
    init {
        view.setImageResource(R.drawable.baseline_skip_previous_24)
        view.setOnClickListener {
            remoteMediaClient?.let {
                it.queuePrev(JSONObject())
                view.visibility = GONE // TO PREVENT MULTI CLICK
            }
        }
    }

    override fun onMediaStatusUpdated() {
        super.onMediaStatusUpdated()
        view.visibility = GONE
        val currentIdIndex = remoteMediaClient?.getItemIndex() ?: return
        if (currentIdIndex > 0 && remoteMediaClient?.isLoadingNextItem == false) {
            view.visibility = VISIBLE
        }
    }
}

@Serializable
data class MetadataHolder(
    @JsonProperty("apiName") @SerialName("apiName") val apiName: String,
    @JsonProperty("isMovie") @SerialName("isMovie") val isMovie: Boolean,
    @JsonProperty("title") @SerialName("title") val title: String?,
    @JsonProperty("poster") @SerialName("poster") val poster: String?,
    @JsonProperty("currentEpisodeIndex") @SerialName("currentEpisodeIndex") val currentEpisodeIndex: Int,
    @JsonProperty("episodes") @SerialName("episodes") val episodes: List<ResultEpisode>,
    @JsonProperty("currentLinks") @SerialName("currentLinks") val currentLinks: List<ExtractorLink>,
    @JsonProperty("currentSubtitles") @SerialName("currentSubtitles") val currentSubtitles: List<SubtitleData>,
)

class SelectSourceController(val view: ImageView, val activity: ControllerActivity) : UIController() {
    init {
        view.setImageResource(R.drawable.ic_baseline_playlist_play_24)
        view.setOnClickListener {
            val holder = getCurrentMetaData()
            if (holder != null) {
                val items = holder.currentLinks
                if (items.isNotEmpty() && remoteMediaClient?.currentItem != null) {
                    val subTracks = remoteMediaClient?.mediaInfo?.mediaTracks?.filter { it.type == MediaTrack.TYPE_TEXT }
                        ?: ArrayList()

                    val bottomSheetDialogBuilder = AlertDialog.Builder(view.context, R.style.AlertDialogCustomBlack)
                    bottomSheetDialogBuilder.setView(R.layout.sort_bottom_sheet)

                    val bottomSheetDialog = bottomSheetDialogBuilder.create()
                    bottomSheetDialog.show()

                    val providerList = bottomSheetDialog.findViewById<ListView>(R.id.sort_providers)!!
                    val subtitleList = bottomSheetDialog.findViewById<ListView>(R.id.sort_subtitles)!!
                    if (subTracks.isEmpty()) {
                        bottomSheetDialog.findViewById<LinearLayout>(R.id.sort_subtitles_holder)?.visibility = GONE
                    } else {
                        val arrayAdapter = ArrayAdapter<String>(view.context, R.layout.sort_bottom_single_choice)
                        arrayAdapter.add(view.context.getString(R.string.no_subtitles))
                        arrayAdapter.addAll(subTracks.mapNotNull { it.name })

                        subtitleList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                        subtitleList.adapter = arrayAdapter

                        val currentTracks = remoteMediaClient?.mediaStatus?.activeTrackIds
                        val subtitleIndex = if (currentTracks == null) 0 else subTracks.map { it.id }
                            .indexOfFirst { currentTracks.contains(it) } + 1

                        subtitleList.setSelection(subtitleIndex)
                        subtitleList.setItemChecked(subtitleIndex, true)

                        subtitleList.setOnItemClickListener { _, _, which, _ ->
                            if (which == 0) {
                                remoteMediaClient?.setActiveMediaTracks(longArrayOf()) // NO SUBS
                            } else {
                                ChromecastSubtitlesFragment.getCurrentSavedStyle().apply {
                                    val font = TextTrackStyle()
                                    font.setFontFamily(fontFamily ?: "Google Sans")
                                    fontGenericFamily?.let { font.fontGenericFamily = it }
                                    font.windowColor = windowColor
                                    font.backgroundColor = backgroundColor

                                    font.edgeColor = edgeColor
                                    font.edgeType = edgeType
                                    font.foregroundColor = foregroundColor
                                    font.fontScale = fontScale

                                    remoteMediaClient?.setTextTrackStyle(font)
                                }

                                remoteMediaClient?.setActiveMediaTracks(longArrayOf(subTracks[which - 1].id))
                                    ?.setResultCallback {
                                        if (!it.status.isSuccess) {
                                            Log.e(
                                                "CHROMECAST", "Failed with status code:" +
                                                    it.status.statusCode + " > " + it.status.statusMessage
                                            )
                                        }
                                    }
                            }
                            bottomSheetDialog.dismissSafe(activity)
                        }
                    }

                    // https://developers.google.com/cast/docs/reference/web_receiver/cast.framework.messages.MediaInformation
                    val contentUrl = (remoteMediaClient?.currentItem?.media?.contentUrl
                        ?: remoteMediaClient?.currentItem?.media?.contentId)

                    val sortingMethods = items.map { "${it.name} ${Qualities.getStringByInt(it.quality)}" }
                        .toTypedArray()
                    val sotringIndex = items.indexOfFirst { it.url == contentUrl }

                    val arrayAdapter = ArrayAdapter<String>(view.context, R.layout.sort_bottom_single_choice)
                    arrayAdapter.addAll(sortingMethods.toMutableList())

                    providerList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                    providerList.adapter = arrayAdapter
                    providerList.setSelection(sotringIndex)
                    providerList.setItemChecked(sotringIndex, true)

                    providerList.setOnItemClickListener { _, _, which, _ ->
                        val epData = holder.episodes[holder.currentEpisodeIndex]
                        fun loadMirror(index: Int) {
                            if (holder.currentLinks.size <= index) return
                            val mediaItem = getMediaInfo(
                                epData,
                                holder,
                                index,
                                remoteMediaClient?.mediaInfo?.customData,
                                holder.currentSubtitles,
                            )

                            val startAt = remoteMediaClient?.approximateStreamPosition ?: 0
                            try { // THIS IS VERY IMPORTANT BECAUSE WE NEVER WANT TO AUTOLOAD THE NEXT EPISODE
                                val currentIdIndex = remoteMediaClient?.getItemIndex()
                                val nextId = remoteMediaClient?.mediaQueue?.itemIds?.get(
                                    currentIdIndex?.plus(1) ?: 0
                                )

                                if (currentIdIndex == null && nextId != null) {
                                    awaitLinks(
                                        remoteMediaClient?.queueInsertAndPlayItem(
                                            MediaQueueItem.Builder(mediaItem).build(),
                                            nextId,
                                            startAt,
                                            JSONObject(),
                                        )
                                    ) { loadMirror(index + 1) }
                                } else {
                                    val mediaLoadOptions =
                                        MediaLoadOptions.Builder()
                                            .setPlayPosition(startAt)
                                            .setAutoplay(true)
                                            .build()
                                    awaitLinks(
                                        remoteMediaClient?.load(
                                            mediaItem,
                                            mediaLoadOptions
                                        )
                                    ) { loadMirror(index + 1) }
                                }
                            } catch (_: Exception) {
                                val mediaLoadOptions =
                                    MediaLoadOptions.Builder()
                                        .setPlayPosition(startAt)
                                        .setAutoplay(true)
                                        .build()
                                awaitLinks(remoteMediaClient?.load(mediaItem, mediaLoadOptions)) {
                                    loadMirror(index + 1)
                                }
                            }
                        }

                        loadMirror(which)
                        bottomSheetDialog.dismissSafe(activity)
                    }
                }
            }
        }
    }

    private fun getCurrentMetaData(): MetadataHolder? {
        return try {
            val data = remoteMediaClient?.mediaInfo?.customData?.toString() ?: return null
            parseJson<MetadataHolder>(data)
        } catch (_: Exception) {
            null
        }
    }

    var isLoadingMore = false
    override fun onMediaStatusUpdated() {
        super.onMediaStatusUpdated()
        val meta = getCurrentMetaData()
        view.visibility = if ((meta?.currentLinks?.size ?: 0) > 1) VISIBLE else INVISIBLE

        try {
            if (meta != null && meta.episodes.size > meta.currentEpisodeIndex + 1) {
                val currentIdIndex = remoteMediaClient?.getItemIndex() ?: return
                val itemCount = remoteMediaClient?.mediaQueue?.itemCount
                val index = meta.currentEpisodeIndex + 1
                val epData = meta.episodes[index]

                try {
                    val currentDuration = remoteMediaClient?.streamDuration
                    val currentPosition = remoteMediaClient?.approximateStreamPosition
                    if (currentDuration != null && currentPosition != null)
                        DataStoreHelper.setViewPosAndResume(
                            epData.id,
                            currentPosition,
                            currentDuration,
                            epData,
                            meta.episodes.getOrNull(index + 1),
                        )
                } catch (t: Throwable) {
                    logError(t)
                }

                if (itemCount != null && itemCount - currentIdIndex == 1 && !isLoadingMore) {
                    isLoadingMore = true
                    ioSafe {
                        val currentLinks = mutableSetOf<ExtractorLink>()
                        val currentSubs = mutableSetOf<SubtitleData>()
                        val generator = RepoLinkGenerator(listOf(epData))
                        val isSuccessful = safeApiCall {
                            generator.generateLinks(
                                clearCache = false,
                                sourceTypes = LOADTYPE_CHROMECAST,
                                callback = {
                                    it.first?.let { link ->
                                        currentLinks.add(link)
                                    }
                                }, subtitleCallback = {
                                    currentSubs.add(it)
                                },
                                offset = 0,
                                isCasting = true,
                            )
                        }

                        val sortedLinks = sortUrls(currentLinks)
                        val sortedSubs = sortSubs(currentSubs)
                        if (isSuccessful == Resource.Success(true)) {
                            if (currentLinks.isNotEmpty()) {
                                val jsonCopy = meta.copy(
                                    currentLinks = sortedLinks,
                                    currentSubtitles = sortedSubs,
                                    currentEpisodeIndex = index,
                                )

                                val done = JSONObject(jsonCopy.toJson())
                                val mediaInfo = getMediaInfo(
                                    epData,
                                    jsonCopy,
                                    0,
                                    done,
                                    sortedSubs,
                                )

                                activity.runOnUiThread {
                                    awaitLinks(
                                        remoteMediaClient?.queueAppendItem(
                                            MediaQueueItem.Builder(mediaInfo).build(),
                                            JSONObject()
                                        )
                                    ) {
                                        println("FAILED TO LOAD NEXT ITEM")
                                    }
                                    isLoadingMore = false
                                }
                            }

                        }
                    }
                }
            }
        } catch (e: Exception) {
            println(e)
        }
    }

    override fun onSessionConnected(castSession: CastSession) {
        super.onSessionConnected(castSession)
        remoteMediaClient?.queueSetRepeatMode(REPEAT_MODE_REPEAT_OFF, JSONObject())
    }
}

class SkipTimeController(val view: ImageView, forwards: Boolean) : UIController() {
    init {
        val time = 30
        view.setImageResource(if (forwards) R.drawable.go_forward_30 else R.drawable.go_back_30)
        view.setOnClickListener {
            remoteMediaClient?.let {
                val wanted = it.approximateStreamPosition + time * 1000 * if (forwards) 1 else -1
                // The ends are the ends: a negative position is a request the receiver cannot
                // honour, and so is one past the duration it reported.
                val duration = it.streamDuration
                val position = when {
                    wanted < 0L -> 0L
                    duration > 0L && wanted > duration -> duration
                    else -> wanted
                }
                val options = MediaSeekOptions.Builder().setPosition(position)
                it.seek(options.build())
            }
        }
    }
}

/**
 * Attenuation is remembered between sessions. It starts off, and at half when it is switched on:
 * a real drop, because the television being at its lowest and still too loud is the whole reason
 * the control exists.
 */
private const val CAST_ATTENUATION_ENABLED_KEY = "cast_attenuation_enabled"
private const val CAST_ATTENUATION_LEVEL_KEY = "cast_attenuation_level"

/** The volume he actually set, kept apart from the attenuated one so it survives a reopen. */
private const val CAST_NORMAL_VOLUME_KEY = "cast_normal_volume"
private const val CAST_VOLUME_STEP = 0.05
private const val CAST_ATTENUATION_STEP = 5
private const val CAST_DEFAULT_ATTENUATION = 50

/** With attenuation on the target never reaches silence: mute stays its own thing. */
private const val CAST_MIN_ATTENUATED_VOLUME = 0.01

/** How often the label re-reads the receiver while this screen is up. */
private const val CAST_VOLUME_REFRESH_MS = 2000L

class ControllerActivity : ExpandedControllerActivity() {

    /**
     * The display-size slider is applied here, in the configuration the activity is created with,
     * so the whole app - this screen, its dialogs and the player's controls - is built at the
     * density he picked rather than at the device's.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        // Before super and before anything reads the activity's resources:
        // applyOverrideConfiguration is only accepted until then. The framework re-applies it on
        // every configuration change, so a rotation keeps the scale without a rebuild.
        com.lagradost.cloudstream3.utils.DensityScale.applyOverride(this, newBase)
        super.attachBaseContext(newBase)
    }

    /** The volume he wants, before any attenuation. Never the attenuated value. */
    private var normalVolume: Double? = null
    private var volumeLabel: TextView? = null
    private var attenuationLabel: TextView? = null
    private var volumeDown: ImageView? = null
    private var volumeUp: ImageView? = null

    /** Said once per run, so a receiver at its own minimum is not repeated on every press. */
    private var floorWarned = false
    private var refusalWarned = false

    private val labelHandler = Handler(Looper.getMainLooper())
    private val labelTicker = object : Runnable {
        override fun run() {
            updateVolumeLabelFromSession()
            labelHandler.postDelayed(this, CAST_VOLUME_REFRESH_MS)
        }
    }

    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(this)

    private fun attenuationEnabled(): Boolean =
        prefs().getBoolean(CAST_ATTENUATION_ENABLED_KEY, false)

    private fun attenuationLevel(): Int =
        prefs().getInt(CAST_ATTENUATION_LEVEL_KEY, CAST_DEFAULT_ATTENUATION)

    /**
     * The last volume the session reported that could actually be heard.
     *
     * At 0% attenuation the reported volume is zero whatever he had set, so it says nothing about
     * the volume to go back to. This is what "go back to" means when nothing was stored: without it
     * a fresh controller with attenuation at 0% had nothing to raise, and moving the slider raised
     * silence.
     */
    private var lastAudibleVolume: Double? = null

    private fun savedNormalVolume(): Double? =
        prefs().getInt(CAST_NORMAL_VOLUME_KEY, -1).let {
            if (it in 0..100) it / 100.0 else null
        }

    private fun saveNormalVolume(volume: Double) {
        prefs().edit()
            .putInt(CAST_NORMAL_VOLUME_KEY, (volume * 100).roundToInt().coerceIn(0, 100))
            .apply()
    }

    /**
     * The share of the volume attenuation keeps, straight from the control: 0% is silence, which is
     * what the slider says. It used to be floored at one step, so a control reading 0% still played
     * 5% of the volume - the number on screen was not the number in use.
     */
    private fun attenuationFactor(): Double =
        attenuationLevel().coerceIn(0, 100) / 100.0

    @Volatile
    private var heldCastContext: CastContext? = null

    /** The shared context, held once it exists; null until cast is ready rather than blocking. */
    private fun castContext(): CastContext? {
        heldCastContext?.let { return it }
        val found = runCatching { CastContext.getSharedInstance(this) }.getOrNull() ?: return null
        heldCastContext = found
        return found
    }

    private fun currentCastSession(): CastSession? =
        castContext()?.sessionManager?.currentCastSession

    private fun CastSession.safeVolume(): Double? = runCatching { volume }.getOrNull()

    /**
     * What to ask the receiver for, given the volume he actually wants. The floor that keeps
     * attenuation off silence never lifts the volume above what he set, so switching it on can
     * only ever lower it.
     */
    private fun targetFor(normal: Double): Double {
        if (!attenuationEnabled()) return normal.coerceIn(0.0, 1.0)
        val ceiling = normal.coerceIn(0.0, 1.0)
        // At 0% the target is silence, so the floor that keeps attenuation off zero does not apply.
        val floor = if (attenuationFactor() <= 0.0) 0.0 else minOf(CAST_MIN_ATTENUATED_VOLUME, ceiling)
        return (normal * attenuationFactor()).coerceIn(floor, ceiling)
    }

    /**
     * The volume he wants, worked back out of what the receiver reports. With attenuation on the
     * live volume is already attenuated, so it is divided back rather than multiplied again.
     */
    private fun seedNormalVolume(live: Double?): Double? {
        if (live == null) return savedNormalVolume()
        if (!attenuationEnabled()) return live
        // At 0% the live volume carries no trace of the volume he set: fall back to the stored
        // one, then to the last volume that was audible, and only then to full. Anything less and
        // raising the slider would raise silence.
        val factor = attenuationFactor()
        if (factor <= 0.0) return savedNormalVolume() ?: lastAudibleVolume ?: 1.0
        return savedNormalVolume() ?: (live / factor).coerceIn(0.0, 1.0)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        menuInflater.inflate(R.menu.cast_expanded_controller_menu, menu)
        CastButtonFactory.setUpMediaRouteButton(this, menu, R.id.media_route_menu_item)
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sourcesButton: ImageView = getButtonImageViewAt(0)
        val skipBackButton: ImageView = getButtonImageViewAt(1)
        val skipForwardButton: ImageView = getButtonImageViewAt(2)
        val skipPrevButton: ImageView = getButtonImageViewAt(3)
        // The SDK knows four slots; the fifth button is one of ours.
        val skipOpButton: ImageView = findViewById(R.id.button_4)
        uiMediaController.bindViewToUIController(
            sourcesButton,
            SelectSourceController(sourcesButton, this)
        )
        uiMediaController.bindViewToUIController(
            skipBackButton,
            SkipTimeController(skipBackButton, false)
        )
        uiMediaController.bindViewToUIController(
            skipForwardButton,
            SkipTimeController(skipForwardButton, true)
        )
        uiMediaController.bindViewToUIController(
            skipPrevButton,
            SkipPreviousEpisodeController(skipPrevButton)
        )
        uiMediaController.bindViewToUIController(
            skipOpButton,
            SkipNextEpisodeController(skipOpButton)
        )

        setupExtraCastControls()
    }

    override fun onResume() {
        super.onResume()
        normalVolume = seedNormalVolume(currentCastSession()?.safeVolume())?.also { saveNormalVolume(it) }
        updateVolumeLabelFromSession()
        labelHandler.removeCallbacks(labelTicker)
        labelHandler.postDelayed(labelTicker, CAST_VOLUME_REFRESH_MS)
    }

    override fun onPause() {
        labelHandler.removeCallbacks(labelTicker)
        super.onPause()
    }

    /**
     * Ten second and one minute steps, the receiver's own volume, and the attenuation that takes
     * the sound below the television's own volume without muting it.
     */
    private fun setupExtraCastControls() {
        // Every lookup is nullable on purpose: if this layout is ever not the one inflated, the
        // remote still opens and works, it simply has no extra controls.
        findViewById<TextView>(R.id.cast_step_back_10)?.setOnClickListener { seekBy(-10) }
        findViewById<TextView>(R.id.cast_step_forward_10)?.setOnClickListener { seekBy(10) }
        findViewById<TextView>(R.id.cast_step_back_60)?.setOnClickListener { seekBy(-60) }
        findViewById<TextView>(R.id.cast_step_forward_60)?.setOnClickListener { seekBy(60) }

        volumeDown = findViewById<ImageView>(R.id.cast_volume_down)
        volumeUp = findViewById<ImageView>(R.id.cast_volume_up)
        volumeDown?.setOnClickListener { stepVolume(-CAST_VOLUME_STEP) }
        volumeUp?.setOnClickListener { stepVolume(CAST_VOLUME_STEP) }

        volumeLabel = findViewById(R.id.cast_volume_level)
        attenuationLabel = findViewById(R.id.cast_attenuation_level)
        val toggle = findViewById<CheckBox>(R.id.cast_attenuation_toggle) ?: return
        val seek = findViewById<SeekBar>(R.id.cast_attenuation_seek) ?: return

        toggle.isChecked = attenuationEnabled()
        seek.progress = attenuationLevel()
        seek.isEnabled = toggle.isChecked
        // The number is on the control, the same as the DLNA remote shows.
        attenuationLabel?.text = getString(R.string.remote_level_percent, attenuationLevel())

        toggle.setOnCheckedChangeListener { _, checked ->
            prefs().edit().putBoolean(CAST_ATTENUATION_ENABLED_KEY, checked).apply()
            seek.isEnabled = checked
            // Switching it off hands back the volume he actually set.
            applyVolume()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val snapped = (progress / CAST_ATTENUATION_STEP) * CAST_ATTENUATION_STEP
                if (snapped != progress) bar?.progress = snapped
                attenuationLabel?.text = getString(R.string.remote_level_percent, snapped)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}

            override fun onStopTrackingTouch(bar: SeekBar?) {
                prefs().edit()
                    .putInt(CAST_ATTENUATION_LEVEL_KEY, bar?.progress ?: attenuationLevel())
                    .apply()
                if (attenuationEnabled()) applyVolume()
            }
        })

        normalVolume = seedNormalVolume(currentCastSession()?.safeVolume())?.also { saveNormalVolume(it) }
        updateVolumeLabelFromSession()
    }

    private fun seekBy(seconds: Int) {
        val client = currentCastSession()?.remoteMediaClient ?: return
        val target = client.approximateStreamPosition + seconds * 1000L
        val duration = client.streamDuration
        val position =
            if (duration > 0) target.coerceIn(0L, duration) else target.coerceAtLeast(0L)
        runCatching { client.seek(MediaSeekOptions.Builder().setPosition(position).build()) }
    }

    private fun stepVolume(delta: Double) {
        val session = currentCastSession() ?: return
        // The step is kept in the volume he set, not in the last reported one: two presses inside
        // one round trip must give two different targets, and with attenuation on a press moves
        // the television by one step while the volume he set moves by one step of the share.
        val base = normalVolume ?: seedNormalVolume(session.safeVolume()) ?: return
        val factor = attenuationFactor()
        // A share of nothing cannot be divided into: a press then moves by a whole step.
        val step = if (attenuationEnabled() && factor > 0.0) delta / factor else delta
        val next = (base + step).coerceIn(0.0, 1.0)
        normalVolume = next
        saveNormalVolume(next)
        applyVolume()
    }

    /** Sends the volume he set, through the attenuation, and shows what comes back. */
    private fun applyVolume() {
        val session = currentCastSession() ?: return
        // The same fallback the seeding uses: a zero reading with the share at zero is the
        // attenuation itself, never the volume he set.
        val normal = normalVolume ?: seedNormalVolume(session.safeVolume()) ?: return
        applyVolumeTarget(targetFor(normal))
    }

    /**
     * One volume command, and the answer decides what the screen says: a receiver with a fixed or
     * master volume can refuse, and then the row is marked unavailable instead of showing a
     * number that was never applied.
     */
    private fun applyVolumeTarget(target: Double) {
        val session = currentCastSession() ?: return
        val before = session.safeVolume()
        // setStreamVolume is the one that reports back; setVolume on the session returns nothing.
        val pending = session.remoteMediaClient?.let { client ->
            runCatching { client.setStreamVolume(target.coerceIn(0.0, 1.0)) }.getOrNull()
        }
        if (pending == null) {
            markVolumeUnavailable()
            return
        }
        pending.setResultCallback { result ->
            // MediaChannelResult carries no media status, so the applied value is read back from
            // the session, which is the receiver's own report.
            val live = session.safeVolume()
            if (result.status.isSuccess && live != null) {
                refusalWarned = false
                // Only the label follows the receiver; the volume he set is driven by his own
                // presses, so a late answer cannot pull a press backwards.
                updateVolumeLabel(live)
                // A receiver at its own minimum takes the command and stays where it is. Say so
                // rather than let the control claim a drop it did not make.
                if (before != null && target < before && live >= before) {
                    if (!floorWarned) {
                        floorWarned = true
                        Toast.makeText(this, R.string.remote_volume_floor, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    floorWarned = false
                }
            } else {
                markVolumeUnavailable()
            }
        }
    }

    /** The label is the receiver's own reading, re-read on a timer as well as after a command. */
    private fun updateVolumeLabelFromSession() {
        val live = currentCastSession()?.safeVolume() ?: return
        // Remembered while it is still a real level: once the share is zero every reading is zero.
        if (live > 0.0) lastAudibleVolume = live
        updateVolumeLabel(live)
    }

    private fun updateVolumeLabel(volume: Double) {
        volumeLabel?.text = getString(R.string.cast_volume_level, (volume * 100).roundToInt())
        volumeDown?.isEnabled = true
        volumeUp?.isEnabled = true
        volumeDown?.alpha = 1f
        volumeUp?.alpha = 1f
    }

    /** The receiver would not take or report a volume: say so rather than show a guess. */
    private fun markVolumeUnavailable() {
        volumeLabel?.text = getString(R.string.remote_volume_unknown)
        volumeDown?.isEnabled = false
        volumeUp?.isEnabled = false
        volumeDown?.alpha = 0.4f
        volumeUp?.alpha = 0.4f
        if (!refusalWarned) {
            refusalWarned = true
            Toast.makeText(this, R.string.remote_volume_refused, Toast.LENGTH_SHORT).show()
        }
    }
}
