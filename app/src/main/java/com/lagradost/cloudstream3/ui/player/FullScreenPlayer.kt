package com.lagradost.cloudstream3.ui.player

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import android.content.Context
import android.content.DialogInterface
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AlphaAnimation
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.CommonActivity.keyEventListener
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentPlayerBinding
import com.lagradost.cloudstream3.databinding.PlayerCustomLayoutBinding
import com.lagradost.cloudstream3.databinding.SpeedDialogBinding
import com.lagradost.cloudstream3.databinding.SubtitleOffsetBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer.Companion.subsProvidersIsActive
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.isUsingMobileData
import com.lagradost.cloudstream3.utils.AppContextUtils.shouldShowPlayerMetadata
import com.lagradost.cloudstream3.utils.AppContextUtils.setSeriesWatchedPercentage
import com.lagradost.cloudstream3.utils.AppContextUtils.watchedPercentage
import com.lagradost.cloudstream3.utils.AppContextUtils.watchedPercentageFor
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideSystemUI
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import java.util.Locale
import kotlin.math.roundToInt

private const val SUBTITLE_DELAY_BUNDLE_KEY = "subtitle_delay"

/** Bounds for the length the skip-intro button can be set to, in seconds. */
private const val MIN_SKIP_INTRO_SECONDS = 5
private const val MAX_SKIP_INTRO_SECONDS = 600

/** Smallest the blackout rectangle can be made, in dp, so it cannot be shrunk away. */
private const val MIN_BLACKOUT_SIZE_DP = 40

/** The cover a first run starts with: a bar across the upper middle of the picture. */
private const val DEFAULT_BLACKOUT_CENTER_X = 0.5f
// Above the bottom bar, which owns roughly the lowest eighth of the picture. A cover placed there
// could not be seen or grabbed the first time it was turned on.
private const val DEFAULT_BLACKOUT_CENTER_Y = 0.72f
private const val DEFAULT_BLACKOUT_WIDTH = 0.6f
private const val DEFAULT_BLACKOUT_HEIGHT = 0.12f

/** How close to the physical bottom-right corner a press must start to resize instead of move. */
private const val BLACKOUT_CORNER_GRAB_DP = 36

// All the UI Logic for the player
@OptIn(UnstableApi::class)
open class FullScreenPlayer : AbstractPlayerFragment<FragmentPlayerBinding>(
    BindingCreator.Bind(FragmentPlayerBinding::bind)
) {
    override fun pickLayout(): Int = R.layout.fragment_player
    protected open var lockRotation = true
    protected var playerBinding: PlayerCustomLayoutBinding? = null

    // state of player UI
    protected var isShowing = false
    protected var isLocked = false
    protected var timestampShowState = false
    private var metadataVisibilityToken = 0
    protected var hasEpisodes = false
        private set

    /**
     * Default profile 1
     * Decides how links should be sorted based on a priority system.
     * This will be set in runtime based on settings.
     **/
    protected var currentQualityProfile = 1

    protected var androidTVInterfaceOffSeekTime = 10000L
    protected var androidTVInterfaceOnSeekTime = 30000L
    protected var playBackSpeedEnabled = false
    protected var playerResizeEnabled = false
    protected var playerRotateEnabled = false
    protected var rotatedManually = false

    /** The long-press length editor while it is up, so a torn-down player can close it. */
    private var skipIntroEditor: AlertDialog? = null

    /** The sensor orientation a rotate press asked for, until the configuration change confirms it. */
    private var pendingRotateOrientation: Int? = null

    /**
     * Keys used by the rotate button long-press pin.
     * First is the series, second is the episode. Null disables pinning.
     */
    protected open fun orientationPinKeys(): Pair<String, String>? = null



    /** Orientation pinned for this episode, else for this series, else null to follow the normal rules. */
    private fun pinnedOrientation(): Int? {
        val keys = orientationPinKeys() ?: return null
        return DataStoreHelper.getEpisodeOrientationPin(keys.second)
            ?: DataStoreHelper.getSeriesOrientationPin(keys.first)
    }
    protected var subtitleDelay
        set(value) = try {
            player.setSubtitleOffset(value)
        } catch (e: Exception) {
            logError(e)
        }
        get() = try {
            player.getSubtitleOffset()
        } catch (e: Exception) {
            logError(e)
            0L
        }

    private var isShowingEpisodeOverlay: Boolean = false
    private var previousPlayStatus: Boolean = false

    // Blackout rectangle state: whether a move is in progress, and where it started.
    private var blackoutDragging = false
    private var blackoutResizing = false
    private var blackoutEditing = false
    private var blackoutDownRawX = 0f
    private var blackoutDownRawY = 0f
    private var blackoutStartX = 0f
    private var blackoutStartY = 0f
    private var blackoutStartW = 0
    // The size the rectangle was last placed against, so a size we have not seen yet is used at
    // once and the same size again waits for the next layout that carries the new one.
    private var blackoutPlacedWidth = 0
    private var blackoutPlacedHeight = 0
    private var blackoutStartH = 0
    private val blackoutGestureDetector by lazy {
        GestureDetector(requireContext(), object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                val rect = playerBinding?.blackoutRect ?: return
                blackoutDragging = true
                // Show its edges only while it is being moved.
                rect.setBackgroundResource(R.drawable.bg_blackout_dragging)
            }
        })
    }

    override fun fixLayout(view: View) = Unit

    /**
     * Wet code but this can not be made into a function as it is a setter.
     *
     * The reason for this setter is to fix a bug with the titlecard popup, as we want it to autohide
     * when pressing back.
     *
     * Note that we move the call to autoHide after field assignment with prevField to avoid inf recursion. */
    protected var selectSourceDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectTrackDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectSpeedDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectSubtitlesDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var selectCompressorDialog: Dialog? = null
        set(value) {
            val prevField = field
            field = value
            if (value == null && prevField != null) {
                autoHide()
            }
        }
    protected var playBackCompressorEnabled = false

    /** Checks if any top level dialog is open and showing */
    fun isDialogOpen() =
        selectSourceDialog?.isShowing == true
                || selectTrackDialog?.isShowing == true
                || selectSpeedDialog?.isShowing == true
                || selectSubtitlesDialog?.isShowing == true
                || selectCompressorDialog?.isShowing == true
                || isShowingEpisodeOverlay

    private fun scheduleMetadataVisibility() {
        val metadataScrim = playerBinding?.playerMetadataScrim ?: return
        val ctx = metadataScrim.context ?: return

        if (!ctx.shouldShowPlayerMetadata()) {
            metadataScrim.isVisible = false
            metadataVisibilityToken++
            return
        }

        if (isLayout(PHONE)) {
            metadataScrim.isVisible = false
            metadataVisibilityToken++
            return
        }

        val isPaused = currentPlayerStatus == CSPlayerLoading.IsPaused
        val token = ++metadataVisibilityToken

        if (isPaused) {
            metadataScrim.postDelayed({
                /** Make sure the user has not interacted with anything */
                if (token != metadataVisibilityToken) return@postDelayed
                /** If already visible, then do not rerun the animation */
                if (metadataScrim.isVisible) return@postDelayed
                /** Failsafe, as this should only be shown when paused */
                if (currentPlayerStatus != CSPlayerLoading.IsPaused) return@postDelayed
                /** We do not want to show the logo in the background when the user is within another screen */
                if (isDialogOpen()) return@postDelayed

                metadataScrim.alpha = 0f
                metadataScrim.isVisible = true
                metadataScrim.animate()
                    .alpha(1f)
                    .setDuration(500L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                hidePlayerUI()
            }, 8000L)
        } else {
            if (metadataScrim.isVisible) {
                metadataScrim.animate()
                    .alpha(0f)
                    .setDuration(300L)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .withEndAction {
                        metadataScrim.alpha = 0f      // force final state
                        metadataScrim.isVisible = false
                    }
                    .start()
            }
        }
    }

    override fun onDestroyView() {
        // An editor left up over a player that is gone would sit there for the rest of the process,
        // writing a length into a screen that no longer exists.
        skipIntroEditor?.let { runCatching { it.dismiss() } }
        skipIntroEditor = null
        // The cover is a per-playback tool: a player torn down with it up must not bring it back
        // on the next video. onDestroy does not run on a swipe-away, this does.
        DataStoreHelper.blackoutEnabled = false
        playerHostView?.releaseOverlayLayoutListener()
        playerBinding = null
        // The strip holds the row's views and its «⋮»: a destroyed player lets go of them here, or
        // the next one finds the last one's button and adds to a row that no longer exists.
        stripLayout = null
        stripButtons = emptyMap()
        stripMoreButton = null
        // The label maps hold the row's buttons, so a destroyed player lets go of them here.
        controlLabels.clear()
        controlIconPadding.clear()
        super.onDestroyView()
    }

    /** Machine subtitle translation; the player screen that owns subtitles handles it. */
    open fun onMachineTranslatePressed() {}

    open fun showMirrorsDialogue() {
        throw NotImplementedError()
    }

    open fun showTracksDialogue() {
        throw NotImplementedError()
    }

    open fun openOnlineSubPicker(
        context: Context,
        loadResponse: LoadResponse?,
        dismissCallback: (() -> Unit)
    ) {
        throw NotImplementedError()
    }

    open fun showEpisodesOverlay() {
        throw NotImplementedError()
    }

    open fun isThereEpisodes(): Boolean {
        return false
    }

    override fun exitedPipMode() {
        animateLayoutChanges()
        // Nothing was re-placed while the mini window was up, so the cover is put back for the
        // real size now. The activity is resized at this instant but the layout pass may not have
        // run yet, so the parent can still report the mini-window size while blackoutPlacedWidth
        // and Height hold the full-screen ones. The difference then looked like a real change,
        // placeBlackout recorded the mini size and put the cover in the corner, and nothing called
        // it again until a rotation or a new binding. Forgetting the recorded size leaves the
        // layout wait below as the only path, and that wait reads the size the pass has set.
        blackoutPlacedWidth = 0
        blackoutPlacedHeight = 0
        val parent = playerBinding?.blackoutRect?.parent as? View
        if (parent != null) parent.doOnNextLayout { applyBlackoutGeometry() }
        else applyBlackoutGeometry()
    }

    private fun animateLayoutChangesForSubtitles() =
        // Post here as bottomPlayerBar is gone the first frame => bottomPlayerBar.height = 0
        playerBinding?.bottomPlayerBar?.post {
            val sView = subView ?: return@post
            val sStyle = CustomDecoder.style
            val binding = playerBinding ?: return@post

            val move = if (isShowing) minOf(
                // We do not want to drag down subtitles if the subtitle elevation is large
                -sStyle.elevation.toPx,
                // The lib uses Invisible instead of Gone for no reason
                binding.previewFrameLayout.height - binding.bottomPlayerBar.height
            ) else -sStyle.elevation.toPx

            sView.animateY(move.toFloat())
        }

    /** The gradient behind the control row, kept once so it can be put back when the row returns. */
    private var controlsScrimDrawable: android.graphics.drawable.Drawable? = null

    /**
     * The scrim behind the control row: on exactly while the row is on, and off with no drawable
     * at all when it is not.
     *
     * It used to be the bar's background in the layout, so it existed whenever the bar did - and
     * the bar is never removed, it is faded and moved. That left a dark strip on the frame with no
     * buttons on it, which is what he saw and what he asked to have gone rather than dimmed. With
     * no drawable behind a hidden row there is nothing for any path to leave behind: the auto-hide
     * timer, a tap, PiP, a seek, a rotation, the blackout bar, a sheet over the player.
     */
    private fun applyControlsScrim(visible: Boolean) {
        val bar = playerBinding?.bottomPlayerBar ?: return
        if (!visible) {
            if (bar.background != null) bar.background = null
            return
        }
        val drawable = controlsScrimDrawable ?: context?.let {
            androidx.core.content.ContextCompat.getDrawable(it, R.drawable.bg_player_controls_scrim)
        }?.also { controlsScrimDrawable = it }
        if (bar.background !== drawable) bar.background = drawable
    }

    private fun View.animateY(value: Float) {
        ObjectAnimator.ofFloat(this, "translationY", value).apply {
            duration = 200
            start()
        }
    }

    private fun View.animateX(value: Float) {
        ObjectAnimator.ofFloat(this, "translationX", value).apply {
            duration = 200
            start()
        }
    }

    protected fun animateLayoutChanges() {

        playerBinding?.apply {

            if (isLayout(PHONE)) { // isEnabled also disables the onKeyDown
                exoProgress.isEnabled = isShowing // Prevent accidental clicks/drags
            }

            if (isShowing) {
                // Re-applied whenever the controls come up, so turning the labels switch off
                // mid-video shows the words on the next touch instead of on the next video. It was
                // only ever applied when a player view was created.
                applyButtonLabels()
                updateUIVisibility()
            } else {
                toggleEpisodesOverlay(false)
                playerHolder.postDelayed({ updateUIVisibility() }, 200)
            }

            val titleMove = if (isShowing) 0f else -50.toPx.toFloat()

            listOfNotNull(
                playerVideoTitleHolder,
                playerVideoTitleRez,
                playerVideoInfo,
                playerGoBackHolder,
                playerVideoClock,
            ).forEach {
                it.animateY(titleMove)
            }

            playerMetadataScrim.animateY(1f)

            val playerBarMove = if (isShowing) 0f else 50.toPx.toFloat()
            // The chip lives inside the bar now, so the bar's own move carries it. Animating it
            // here as well moved it twice as far.
            bottomPlayerBar.animateY(playerBarMove)

            if (isLayout(PHONE)) {
                playerEpisodesButton.animateX(if (isShowing) 0f else 50.toPx.toFloat())
            }

            val fadeTo = if (isShowing) 1f else 0f
            val fadeAnimation = AlphaAnimation(1f - fadeTo, fadeTo)

            fadeAnimation.duration = 100
            fadeAnimation.fillAfter = true

            animateLayoutChangesForSubtitles()

            val playerSourceMove = if (isShowing) 0f else -50.toPx.toFloat()

            playerOpenSource.animateY(playerSourceMove)

            if (!isLocked) {
                playerHostView?.gestureHelper?.animateCenterControls(fadeTo)
                shadowOverlay.isVisible = true
                shadowOverlay.startAnimation(fadeAnimation)
                downloadBothHeader.startAnimation(fadeAnimation)
            }

            // Same reason as the move above: the bar fades, and the chip fades with it. The scrim
            // is not faded with it: it is put on and taken off with the row's own state, so a
            // half-finished animation cannot leave a dark strip behind.
            bottomPlayerBar.startAnimation(fadeAnimation)
            applyControlsScrim(isShowing)
            playerOpenSource.startAnimation(fadeAnimation)
            playerTopHolder.startAnimation(fadeAnimation)
        }
    }

    override fun subtitlesChanged() {
        val tracks = player.getVideoTracks()
        // An empty selection is not "built-in": with no subtitle on, the button must still show.
        val isBuiltinSubtitles = tracks.currentTextTracks.isNotEmpty() &&
                tracks.currentTextTracks.all { track ->
                    track.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES
                }
        // Shown whenever the video carries subtitle tracks, not only once one is selected: the
        // button is how subtitles get turned on in the first place. Through the strip, so a button
        // he took out does not come back on the next track change.
        PlayerButtonStrip.apply(
            playerBinding?.playerSubtitleOffsetBtt,
            tracks.allTextTracks.isNotEmpty() && !isBuiltinSubtitles
        )
    }

    private fun restoreOrientationWithSensor(activity: Activity) {
        val currentOrientation = activity.resources.configuration.orientation
        val orientation = when (currentOrientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            Configuration.ORIENTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

            else -> playerHostView?.dynamicOrientation() ?: return
        }
        activity.requestedOrientation = orientation
    }

    private fun toggleOrientationWithSensor(activity: Activity) {
        val currentOrientation = activity.resources.configuration.orientation
        val orientation: Int = when (currentOrientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT

            Configuration.ORIENTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            else -> playerHostView?.dynamicOrientation() ?: return
        }
        activity.requestedOrientation = orientation
    }

    /**
     * Fixed orientation matching what is on screen, or null when the screen orientation is undefined.
     * [fallbackToDynamic] keeps the fallback lockOrientation has always had.
     */
    private fun fixedOrientationOf(activity: Activity, fallbackToDynamic: Boolean): Int? {
        val display = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
            @Suppress("DEPRECATION")
            (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        else activity.display ?: return null
        val rotation = display.rotation
        return when (activity.resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE ->
                if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_90)
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else
                    ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE

            Configuration.ORIENTATION_PORTRAIT ->
                if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_270)
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else
                    ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT

            else -> if (fallbackToDynamic) playerHostView?.dynamicOrientation() else null
        }
    }

    private fun lockOrientation(activity: Activity) {
        activity.requestedOrientation = fixedOrientationOf(activity, true) ?: return
    }

    /** The fixed orientation matching what is on screen right now, or null when it cannot be resolved. */
    private fun currentFixedOrientation(): Int? {
        val act = activity ?: return null
        return fixedOrientationOf(act, false)
    }

    private fun applyOrientationPin() {
        val pinned = pinnedOrientation() ?: return
        activity?.requestedOrientation = pinned
    }

    /** Long-press on the rotate button: pin the current orientation for this episode or the whole series. */
    private var stripLayout: android.view.ViewGroup? = null
    private var stripButtons: Map<PlayerButtonStrip.Button, View> = emptyMap()
    private var stripMoreButton: android.widget.Button? = null

    /**
     * Turns the player's bottom row into the strip he arranges.
     *
     * The buttons stay the same views with the same listeners: they are moved out of the single row
     * and into a layout that wraps, so a strip longer than the screen grows downwards instead of
     * scrolling sideways. Nothing about a button's own long press is replaced - the four that have
     * one keep it, and the nine that never had one gain the only option they can have.
     */
    private fun buildButtonStrip() {
        val binding = playerBinding ?: return
        // His row: one line that scrolls sideways, as it was before the strip could be arranged.
        val wrap = binding.playerControlsScroll.getChildAt(0) as? android.view.ViewGroup ?: return
        val buttons = PlayerButtonStrip.Button.entries.mapNotNull { button ->
            wrap.findViewById<View>(button.viewId)?.let { button to it }
        }.toMap()
        // A player without the row simply keeps what it has.
        if (buttons.isEmpty()) return
        stripLayout = wrap
        stripButtons = buttons

        // A button whose long press already does something keeps it; «إخفاء» joins that something.
        val ownsLongPress = setOf(
            PlayerButtonStrip.Button.ROTATE,
            PlayerButtonStrip.Button.RESIZE,
            PlayerButtonStrip.Button.TRANSLATE,
            PlayerButtonStrip.Button.BLACKOUT,
        )
        PlayerButtonStrip.Button.entries.forEach { button ->
            val view = buttons[button] ?: return@forEach
            if (button in ownsLongPress) return@forEach
            view.setOnLongClickListener {
                autoHide()
                showButtonHideMenu(button)
                true
            }
        }
        rebuildButtonStrip()
    }

    /** The small menu a button with no options of its own can have: hiding it. */
    private fun showButtonHideMenu(button: PlayerButtonStrip.Button) {
        val act = activity ?: return
        AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setItems(arrayOf(getString(R.string.player_button_hide))) { _, _ ->
                PlayerButtonStrip.hide(button)
                rebuildButtonStrip()
            }
            .show()
    }

    /**
     * Applies his choice: a button he took out is gone, one he put back returns, and the «⋮» stays
     * at the end of the row as the way to everything that is not there.
     *
     * The views are never moved: the lock button hides and shows its own holder, so a button that
     * was pulled out of its parent would break a feature he already has.
     */
    private fun rebuildButtonStrip() {
        val wrap = stripLayout ?: return
        val visible = PlayerButtonStrip.visible().toSet()
        PlayerButtonStrip.Button.entries.forEach { button ->
            val view = stripButtons[button] ?: return@forEach
            if (button in visible) {
                // Only a button this strip hid is brought back: one the player hides on its own
                // (a skip button with nothing to skip) must stay hidden.
                if (view.getTag(R.id.player_button_strip_tag) == true) {
                    view.setTag(R.id.player_button_strip_tag, null)
                    view.visibility = View.VISIBLE
                }
            } else {
                view.setTag(R.id.player_button_strip_tag, true)
                view.visibility = View.GONE
            }
        }
        if (stripMoreButton == null) {
            stripMoreButton = com.google.android.material.button.MaterialButton(wrap.context).apply {
                text = "⋮"
                textSize = 20f
                setTextColor(android.graphics.Color.WHITE)
                backgroundTintList = android.content.res.ColorStateList.valueOf(
                    android.graphics.Color.TRANSPARENT
                )
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                setPadding(24, 0, 24, 0)
                contentDescription = getString(R.string.player_buttons_title)
                setOnClickListener {
                    autoHide()
                    showButtonList()
                }
            }
            wrap.addView(stripMoreButton)
        }
    }

    /**
     * Every button the player has, with a mark on the ones already in the strip.
     *
     * A long press puts a button into the strip; a long press on one that is already there takes it
     * out, which is the way back for the two buttons whose own long press is an action of their own
     * and cannot carry an extra line.
     */
    private fun showButtonList() {
        val act = activity ?: return
        val buttons = PlayerButtonStrip.Button.entries
        val visible = PlayerButtonStrip.visible().toSet()
        val labels = buttons.map { button ->
            val name = stripButtons[button]?.let { PlayerButtonStrip.label(it) }.orEmpty()
                .ifBlank { button.key }
            if (button in visible) "✓ $name" else name
        }.toTypedArray()
        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.player_buttons_title)
            .setItems(labels) { _, which ->
                val button = buttons.getOrNull(which) ?: return@setItems
                if (button in PlayerButtonStrip.visible()) {
                    PlayerButtonStrip.hide(button)
                } else {
                    PlayerButtonStrip.show(button)
                }
                rebuildButtonStrip()
            }
            .create()
        dialog.setOnShowListener {
            dialog.listView?.setOnItemLongClickListener { _, _, position, _ ->
                val button = buttons.getOrNull(position) ?: return@setOnItemLongClickListener true
                if (button in PlayerButtonStrip.visible()) {
                    PlayerButtonStrip.hide(button)
                } else {
                    PlayerButtonStrip.show(button)
                }
                rebuildButtonStrip()
                dialog.dismiss()
                true
            }
        }
        dialog.show()
    }

    private fun showOrientationPinDialog() {
        val act = activity ?: return
        val keys = orientationPinKeys()
        val orientation = currentFixedOrientation()
        if (keys == null || orientation == null) {
            showToast(R.string.player_orientation_pin_unavailable)
            return
        }
        val episodePinned = DataStoreHelper.getEpisodeOrientationPin(keys.second) != null
        val seriesPinned = DataStoreHelper.getSeriesOrientationPin(keys.first) != null

        val options = mutableListOf(getString(R.string.player_orientation_pin_episode))
        options.add(getString(R.string.player_orientation_pin_series))
        if (episodePinned || seriesPinned) {
            options.add(getString(R.string.player_orientation_pin_clear))
        }
        // The way out of the strip for a button whose long press is already this dialog: one more
        // line at the end of the options it already has.
        options.add(getString(R.string.player_button_hide))
        val hideIndex = options.size - 1

        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.player_orientation_pin_title)
            .setItems(options.toTypedArray()) { _, which ->
                when {
                    which == hideIndex -> {
                        PlayerButtonStrip.hide(PlayerButtonStrip.Button.ROTATE)
                        rebuildButtonStrip()
                    }

                    which == 0 -> {
                        DataStoreHelper.setEpisodeOrientationPin(keys.second, orientation)
                        applyOrientationPin()
                    }

                    which == 1 -> {
                        DataStoreHelper.setSeriesOrientationPin(keys.first, orientation)
                        applyOrientationPin()
                    }

                    else -> {
                        // One row, and it clears both: leaving either in force would look broken.
                        DataStoreHelper.setEpisodeOrientationPin(keys.second, null)
                        DataStoreHelper.setSeriesOrientationPin(keys.first, null)
                        rotatedManually = false
                        updateOrientation()
                    }
                }
            }
            .create()
        dialog.setOnDismissListener {
            activity?.hideSystemUI()
        }
        dialog.show()
    }

    /** Display mode pinned for this episode, else for this series, else the stored global setting. */
    private fun pinnedResize(): Int? {
        val keys = orientationPinKeys() ?: return null
        return DataStoreHelper.getEpisodeResizePin(keys.second)
            ?: DataStoreHelper.getSeriesResizePin(keys.first)
    }

    private fun applyResizePin() {
        playerHostView?.applyResizeMode(pinnedResize() ?: DataStoreHelper.resizeMode)
    }

    /** A press while a display mode is pinned re-pins it for this episode only. */
    private fun cycleResize() {
        nextResize()
        val keys = orientationPinKeys() ?: return
        val hasPin = DataStoreHelper.getEpisodeResizePin(keys.second) != null ||
                DataStoreHelper.getSeriesResizePin(keys.first) != null
        if (!hasPin) return
        // Read the mode that was actually applied, not the one we meant to apply.
        val applied = playerHostView?.resizeMode ?: return
        DataStoreHelper.setEpisodeResizePin(keys.second, applied)
    }

    /** Long-press on the resize button: pin the current display mode for this episode or the whole series. */
    private fun showResizePinDialog() {
        val act = activity ?: return
        val keys = orientationPinKeys()
        val mode = playerHostView?.resizeMode
        if (keys == null || mode == null) {
            showToast(R.string.player_resize_pin_unavailable)
            return
        }
        val episodePinned = DataStoreHelper.getEpisodeResizePin(keys.second) != null
        val seriesPinned = DataStoreHelper.getSeriesResizePin(keys.first) != null

        val options = mutableListOf(getString(R.string.player_orientation_pin_episode))
        options.add(getString(R.string.player_orientation_pin_series))
        if (episodePinned || seriesPinned) {
            options.add(getString(R.string.player_orientation_pin_clear))
        }
        // The way out of the strip for a button whose long press is already this dialog: one more
        // line at the end of the options it already has.
        options.add(getString(R.string.player_button_hide))
        val hideIndex = options.size - 1

        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.player_resize_pin_title)
            .setItems(options.toTypedArray()) { _, which ->
                when {
                    which == hideIndex -> {
                        PlayerButtonStrip.hide(PlayerButtonStrip.Button.RESIZE)
                        rebuildButtonStrip()
                    }

                    which == 0 -> {
                        DataStoreHelper.setEpisodeResizePin(keys.second, mode)
                        applyResizePin()
                    }

                    which == 1 -> {
                        DataStoreHelper.setSeriesResizePin(keys.first, mode)
                        applyResizePin()
                    }

                    else -> {
                        // One row, and it clears both, then the global setting takes over again.
                        DataStoreHelper.setEpisodeResizePin(keys.second, null)
                        DataStoreHelper.setSeriesResizePin(keys.first, null)
                        applyResizePin()
                    }
                }
            }
            .create()
        dialog.setOnDismissListener {
            activity?.hideSystemUI()
        }
        dialog.show()
    }

    private fun updateOrientation(ignoreDynamicOrientation: Boolean = false) {
        activity?.apply {
            if (lockRotation) {
                // While a rotate press is in flight, leave the screen alone until it lands.
                if (pendingRotateOrientation != null) {
                    settlePendingRotatePin()
                    if (pendingRotateOrientation != null) {
                        // Superseded by another orientation change: stop waiting, carry on normally.
                        if (requestedOrientation != pendingRotateOrientation) {
                            pendingRotateOrientation = null
                        } else {
                            return@apply
                        }
                    }
                }
                // A pin from the rotate button long-press wins over the automatic rules.
                val pinned = pinnedOrientation()
                if (pinned != null) {
                    if (requestedOrientation != pinned) requestedOrientation = pinned
                    return@apply
                }
                if (isLocked) {
                    lockOrientation(this)
                } else {
                    if (ignoreDynamicOrientation || rotatedManually) {
                        // Restore when lock is disabled.
                        restoreOrientationWithSensor(this)
                    } else {
                        this.requestedOrientation =
                            playerHostView?.dynamicOrientation() ?: return@apply
                    }
                }
            }
        }
    }

    private fun setupKeyEventListener() {
        keyEventListener = { (event, hasNavigated) ->
            when {
                event == null -> false
                event.action == KeyEvent.ACTION_DOWN &&
                        (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) ->
                    playerHostView?.handleVolumeKey(event.keyCode) ?: false

                player.isActive() -> handleKeyEvent(event, hasNavigated)
                else -> false
            }
        }
    }

    override fun onResume() {
        // A rotate press that never settled must not leave the pin branch switched off.
        pendingRotateOrientation = null
        playerHostView?.enterFullscreen { updateOrientation() }
        setupKeyEventListener()
        playerHostView?.verifyVolume()
        activity?.attachBackPressedCallback("FullScreenPlayer") {
            if (isShowingEpisodeOverlay) {
                // isShowingEpisodeOverlay pauses, so this makes it easier to unpause
                if (isLayout(TV or EMULATOR)) {
                    playerPausePlay?.requestFocus()
                }
                toggleEpisodesOverlay(show = false)
                return@attachBackPressedCallback
            } else if (isShowing && isLayout(TV or EMULATOR)) {
                // netflix capture back and hide ~monke
                onClickChange()
            } else {
                activity?.popCurrentPage("FullScreenPlayer")
            }
        }
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
        // Back from the background: the mode he chose is put on the picture again, so what he sees
        // on return is the shape he left it in rather than whatever the last gesture left behind.
        applyResizePin()
        // The watched point can have been changed in the settings while this was in the background.
        updateWatchPointMarker()
        super.onResume()
    }

    override fun onStop() {
        activity?.detachBackPressedCallback("FullScreenPlayer")
        super.onStop()
    }

    override fun onDestroy() {
        // The rectangle is a per-playback tool; its geometry stays, being switched on does not.
        DataStoreHelper.blackoutEnabled = false
        playerHostView?.exitFullscreen()
        super.onDestroy()
    }

    private fun setPlayBackSpeed(speed: Float) {
        try {
            DataStoreHelper.playBackSpeed = speed
            val speedLabel = getString(R.string.player_speed_text_format).format(speed)
                .replace(".0x", "x")
            playerBinding?.playerSpeedBtt?.text = speedLabel
            // The cache is the label the show branch writes back, and it is filled once: the speed
            // button has no android:text in XML, so the first call cached "" and the show branch then
            // wrote that empty string over the fresh speed. The cache is refreshed with every write.
            playerBinding?.playerSpeedBtt?.let { controlLabels[it] = speedLabel }
            applyButtonLabels()
        } catch (e: Exception) {
            // the format string was wrong
            logError(e)
        }

        player.setPlaybackSpeed(speed)
    }

    private fun skipOp() {
        player.seekTime(85000) // skip 85s
    }

    /**
     * Jumps to the stored intro length. Pressing it again advances by the same length from where
     * he is now, instead of refusing with a message; it never runs past the end of the episode.
     */
    private fun skipIntro() {
        val length = DataStoreHelper.skipIntroSeconds * 1000L
        val duration = player.getDuration() ?: 0L
        val position = player.getPosition() ?: 0L
        val target = if (position < length) {
            length
        } else {
            position + length
        }
        if (duration > 0L && target >= duration) {
            if (position >= length) {
                // Nothing left to skip into: go to the end instead of saying no.
                player.seekTo(duration)
            } else {
                showToast(R.string.player_skip_intro_unavailable)
            }
            return
        }
        player.seekTo(target)
    }

    private fun formatSkipIntroTime(seconds: Int): String {
        val total = seconds.coerceAtLeast(0)
        return if (total >= 3600) {
            String.format(
                Locale.getDefault(),
                "%d:%02d:%02d",
                total / 3600,
                total % 3600 / 60,
                total % 60
            )
        } else {
            String.format(Locale.getDefault(), "%d:%02d", total / 60, total % 60)
        }
    }

    private fun updateSkipIntroButton() {
        val label = getString(
            R.string.player_skip_intro_button,
            formatSkipIntroTime(DataStoreHelper.skipIntroSeconds)
        )
        playerBinding?.playerSkipIntroButton?.text = label
        // Written after the labels were applied, so with the switch on the chip went back to
        // "Skip intro 1:25" among icons - and because the chip has no android:text either, the
        // cache held "" and the show branch wrote that over the fresh line. Both are fixed here.
        playerBinding?.playerSkipIntroButton?.let { controlLabels[it] = label }
        applyButtonLabels()
    }

    /** Long-press editor: a gradient box shows the length, the bar under it sets it. */
    private fun showSkipIntroEditor() {
        val act = activity ?: return
        val start = DataStoreHelper.skipIntroSeconds
            .coerceIn(MIN_SKIP_INTRO_SECONDS, MAX_SKIP_INTRO_SECONDS)
        val primary = act.colorFromAttribute(R.attr.colorPrimary)

        val valueText = TextView(act).apply {
            text = formatSkipIntroTime(start)
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 2f, Color.argb(160, 0, 0, 0))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(primary, blendTowardsWhite(primary, 0.5f))
            ).apply { cornerRadius = 16.toPx.toFloat() }
        }

        val seekBar = SeekBar(act).apply {
            max = MAX_SKIP_INTRO_SECONDS - MIN_SKIP_INTRO_SECONDS
            progress = start - MIN_SKIP_INTRO_SECONDS
            progressTintList = ColorStateList.valueOf(primary)
            thumbTintList = ColorStateList.valueOf(primary)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(60, 255, 255, 255))
        }

        val container = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.toPx, 16.toPx, 20.toPx, 8.toPx)
            addView(
                valueText,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    76.toPx
                )
            )
            addView(
                seekBar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 12.toPx }
            )
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                valueText.text = formatSkipIntroTime(MIN_SKIP_INTRO_SECONDS + progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) = Unit

            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })

        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.player_skip_intro_edit_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                DataStoreHelper.skipIntroSeconds = MIN_SKIP_INTRO_SECONDS + seekBar.progress
                updateSkipIntroButton()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            activity?.hideSystemUI()
            if (skipIntroEditor === dialog) skipIntroEditor = null
        }
        skipIntroEditor = dialog
        dialog.show()
    }

    /** Lightens a colour towards white so a one-colour theme still gives a visible gradient. */
    private fun blendTowardsWhite(color: Int, amount: Float): Int = Color.rgb(
        (color.red + (255 - color.red) * amount).toInt(),
        (color.green + (255 - color.green) * amount).toInt(),
        (color.blue + (255 - color.blue) * amount).toInt()
    )

    /** How much video is preloaded ahead, in seconds; 0 means automatic. Same key as settings. */
    private fun preloadSeconds(): Int = PreferenceManager
        .getDefaultSharedPreferences(requireContext())
        .getInt(getString(R.string.video_buffer_length_key), 0)

    /** "4:00", or "Automatic" when the length is left at 0. */
    private fun preloadLabel(seconds: Int): String =
        if (seconds <= 0) getString(R.string.automatic) else formatSkipIntroTime(seconds)

    private fun updatePreloadButton() {
        val label = getString(R.string.player_preload_button, preloadLabel(preloadSeconds()))
        playerBinding?.playerPreloadBtt?.text = label
        // Written into the label cache before the labels are applied, the same way the skip chip
        // is, or an icon-only bar would keep the empty text it had at inflate time.
        playerBinding?.playerPreloadBtt?.let { controlLabels[it] = label }
        applyButtonLabels()
    }

    /**
     * Picks the preload length from the player.
     *
     * The value goes into the preference the settings page already keeps, and the player reads it
     * when it is set up - so the length he picks is the length the next episode opens with. It is
     * written rather than applied under a running episode, and the button says that on screen
     * instead of pretending it changed underneath the picture.
     */
    private fun showPreloadEditor() {
        val act = activity ?: return
        val names = resources.getStringArray(R.array.video_buffer_length_names)
        val values = resources.getIntArray(R.array.video_buffer_length_values)
        val current = values.indexOf(preloadSeconds()).coerceAtLeast(0)

        AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setTitle(R.string.player_preload_edit_title)
            .setSingleChoiceItems(names, current) { dialog, which ->
                val seconds = if (which in values.indices) values[which] else 0
                PreferenceManager.getDefaultSharedPreferences(act).edit()
                    .putInt(getString(R.string.video_buffer_length_key), seconds)
                    .apply()
                updatePreloadButton()
                showToast(R.string.player_preload_applies_next)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** The words on the control buttons, kept so the switch can put them back. */
    private val controlLabels = mutableMapOf<android.widget.TextView, CharSequence>()
    private val controlIconPadding = mutableMapOf<android.widget.TextView, Int>()

    /**
     * Hides the words on the control buttons so more of them fit on one screen, and puts them
     * back when the switch is off. The icons stay, and the row is the same row either way.
     */
    private fun applyButtonLabels() {
        val hide = com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
            com.lagradost.cloudstream3.utils.FeatureFlags.PLAYER_NO_LABELS
        )
        val root = playerBinding?.playerControlsScroll ?: return
        val buttons = mutableListOf<android.widget.TextView>()
        fun collect(view: View) {
            if (view is com.google.android.material.button.MaterialButton) buttons += view
            if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        collect(root)
        // The skip-intro chip is deliberately NOT collected into this list. It does not live in
        // the row - it sits in the chip block above the seek bar, beside the chapter chip - and its
        // words are the only thing that shows the length he set by long-press. Blanking them left a
        // bare icon, the same icon the skip-opening button below uses, so the two chips read as one
        // feature and his length was invisible. It keeps its label whatever this switch says, the
        // way the chapter chip does.
        // The speed button's words are its value ("1.5x"), so the switch hides that value too:
        // icon-only is what he asked for, and the speed dialog shows the number the moment he
        // opens it. Left so on purpose rather than kept as the one label in an icon-only row.
        // Deliberately left out: skip_chapter_button and player_episode_filler sit outside the row
        // too and keep their words with the switch on. Neither has an icon in either layout, so
        // blanking their text would leave two empty boxes, which is the one thing this must not do.
        // Bringing them in needs an icon first.
        val pad = if (hide) 0 else (4 * resources.displayMetrics.density).toInt()
        for (button in buttons) {
            val label = controlLabels.getOrPut(button) { button.text }
            if (hide) {
                controlIconPadding.getOrPut(button) { (button as com.google.android.material.button.MaterialButton).iconPadding }
                button.text = ""
                (button as com.google.android.material.button.MaterialButton).iconPadding = 0
            } else {
                button.text = label
                (button as com.google.android.material.button.MaterialButton).iconPadding =
                    controlIconPadding[button] ?: pad
            }
        }
    }

    /** The button says whether the cover is on, wherever the state was changed from. */
    private fun updateBlackoutButton() {
        playerBinding?.playerBlackoutBtt?.alpha =
            if (DataStoreHelper.blackoutEnabled) 1f else 0.6f
    }

    /**
     * Shows or hides the blackout rectangle. Its size and place are remembered either way.
     *
     * The switch, not the view, is the state: a rectangle left visible by the restore in
     * onBindingCreated is not a cover he asked for, and reading the view made the first press
     * take it down again instead of putting it up.
     */
    private fun toggleBlackout() {
        playerBinding?.blackoutRect ?: return
        if (DataStoreHelper.blackoutEnabled) hideBlackout() else showBlackout()
    }

    /**
     * Puts the cover on the picture.
     *
     * The rectangle is a child of the player root, outside every container that hides with the
     * controls, so no control tap takes it down with them and nothing has to be made visible
     * first. Its geometry is applied now for a parent that is already laid out, and otherwise on
     * the parent's next layout pass - which is also what happens when the parent is already laid out
     * at the size we last placed against, so the fractions are re-read instead of assumed. Nothing
     * hides the controls on the press, because the cover is the answer to the press.
     */
    protected fun showBlackout() {
        val rect = playerBinding?.blackoutRect ?: return
        // The cover is a child of the player root, outside every container that hides with the
        // controls, so no control tap can take it down with them.
        DataStoreHelper.blackoutEnabled = true
        rect.alpha = 1f
        rect.translationX = 0f
        rect.translationY = 0f
        rect.setBackgroundResource(R.drawable.bg_blackout)
        rect.isVisible = true
        updateBlackoutButton()
        applyBlackoutGeometry()
    }

    /** Hides the rectangle without forgetting where it was or how big it was. */
    protected fun hideBlackout() {
        val rect = playerBinding?.blackoutRect ?: return
        // The state goes first: a gone view with the flag still on makes every later press a
        // no-op, because the toggle reads the flag and the view can no longer come back.
        DataStoreHelper.blackoutEnabled = false
        exitBlackoutEdit()
        rect.isGone = true
        updateBlackoutButton()
    }

    /**
     * Edit mode: the rectangle shows its two handles, one to move it and one on its bottom-right
     * corner to set its length and width, and a tap outside it leaves the mode again.
     */
    private fun enterBlackoutEdit() {
        val rect = playerBinding?.blackoutRect ?: return
        if (!rect.isVisible) {
            rect.isVisible = true
            applyBlackoutGeometry()
            DataStoreHelper.blackoutEnabled = true
        }
        blackoutEditing = true
        updateBlackoutButton()
        updateBlackoutEditDecor()
        // The handles only exist while the controls are up, so keep them up while editing.
        playerHostView?.cancelAutoHide()
    }

    private fun exitBlackoutEdit() {
        if (!blackoutEditing) return
        blackoutEditing = false
        updateBlackoutEditDecor()
        saveBlackoutGeometry()
    }

    /**
     * Edit mode's decoration - the catcher, the dashed edge and the two handles - is drawn only
     * while the controls are up and the screen is not locked, so it never floats alone over a
     * bare video. The mode itself is separate from it and survives the controls hiding.
     */
    private fun updateBlackoutEditDecor() {
        val decorating = blackoutEditing && isShowing && !isLocked
        playerBinding?.apply {
            blackoutEditCatcher.isVisible = decorating
            blackoutMoveHandle.isVisible = decorating
            blackoutResizeHandle.isVisible = decorating
            blackoutRect?.setBackgroundResource(
                if (decorating) R.drawable.bg_blackout_dragging else R.drawable.bg_blackout
            )
        }
    }

    /** A handle owns its whole gesture, so the other handle and the rectangle stay out of it. */
    private fun handleBlackoutHandleTouch(event: MotionEvent, resize: Boolean): Boolean {
        val rect = playerBinding?.blackoutRect ?: return false
        if (!blackoutEditing || isLocked) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                playerHostView?.cancelAutoHide()
                blackoutDownRawX = event.rawX
                blackoutDownRawY = event.rawY
                blackoutStartX = rect.translationX
                blackoutStartY = rect.translationY
                blackoutStartW = rect.width
                blackoutStartH = rect.height
                blackoutDragging = true
                blackoutResizing = resize
            }

            MotionEvent.ACTION_MOVE -> {
                if (blackoutResizing) resizeBlackout(event) else moveBlackout(event)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                endBlackoutDrag()
                // Edit mode lasts until he closes it, so a drag inside it does not start the
                // auto-hide clock that would otherwise take the handles away seconds later.
                if (blackoutEditing) playerHostView?.cancelAutoHide() else autoHide()
            }
        }
        return true
    }

    /** A tap anywhere outside the rectangle leaves edit mode and does nothing else. */
    private fun handleBlackoutCatcherTouch(event: MotionEvent): Boolean {
        if (!blackoutEditing || isLocked) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            exitBlackoutEdit()
            // Back to normal: the controls are allowed to hide again.
            autoHide()
        }
        return true
    }

    /**
     * Puts the rectangle back from the stored fractions, for the current size of the player.
     *
     * The fractions are of the parent's size, and after a rotation the parent still reports the old
     * size until the next layout pass has run: a zero-delay post is only a main-looper message and
     * lands before that pass, and doOnLayout runs at once when nothing is pending, which is exactly
     * the case after onConfigurationChanged. So the placement waits for the next layout of the
     * parent, the same way the brightness overlay does, and reads the size that pass has set. A
     * size we have not placed against yet is used at once, which is the player re-created during
     * playback: its parent is already laid out and no further pass is coming.
     */
    private fun applyBlackoutGeometry() {
        val rect = playerBinding?.blackoutRect ?: return
        val parent = rect.parent as? View ?: return
        // In the mini window the fractions would be recorded against its size, and the cover
        // would come back at mini-window size in the corner. It is re-placed on the way out.
        if (com.lagradost.cloudstream3.CommonActivity.isInPIPMode) return
        if (parent.width > 0 && parent.height > 0 &&
            (parent.width != blackoutPlacedWidth || parent.height != blackoutPlacedHeight)
        ) {
            placeBlackout(rect, parent)
            return
        }
        parent.doOnNextLayout { placeBlackout(rect, parent) }
    }

    private fun placeBlackout(rect: View, parent: View) {
        val parentWidth = parent.width
        val parentHeight = parent.height
        if (parentWidth <= 0 || parentHeight <= 0) return
        blackoutPlacedWidth = parentWidth
        blackoutPlacedHeight = parentHeight
        // A stored value that is missing or not a number would leave a cover with no size or
        // an impossible position, which looks exactly like a button that does nothing. Zero is
        // a real coordinate, at the left and top edges, so only an out-of-range one falls back.
        fun coordinate(value: Float, fallback: Float): Float =
            if (value.isFinite() && value in 0f..1f) value else fallback
        fun sizeFraction(value: Float, fallback: Float): Float =
            if (value.isFinite() && value > 0f && value <= 1f) value else fallback
        val minSize = MIN_BLACKOUT_SIZE_DP.toPx
        val maxWidth = parentWidth.coerceAtLeast(minSize)
        val maxHeight = parentHeight.coerceAtLeast(minSize)
        val newWidth =
            (sizeFraction(DataStoreHelper.blackoutWidth, DEFAULT_BLACKOUT_WIDTH) * parentWidth)
                .toInt().coerceIn(minSize, maxWidth)
        val newHeight =
            (sizeFraction(DataStoreHelper.blackoutHeight, DEFAULT_BLACKOUT_HEIGHT) * parentHeight)
                .toInt().coerceIn(minSize, maxHeight)
        rect.layoutParams = rect.layoutParams.apply {
            width = newWidth
            height = newHeight
        }
        // The stored point is the centre. The corner follows from it, kept inside the player.
        val centerX = coordinate(DataStoreHelper.blackoutCenterX, DEFAULT_BLACKOUT_CENTER_X) * parentWidth
        val centerY = coordinate(DataStoreHelper.blackoutCenterY, DEFAULT_BLACKOUT_CENTER_Y) * parentHeight
        rect.translationX = (centerX - newWidth / 2f)
            .coerceIn(0f, (parentWidth - newWidth).coerceAtLeast(0).toFloat())
        rect.translationY = (centerY - newHeight / 2f)
            .coerceIn(0f, (parentHeight - newHeight).coerceAtLeast(0).toFloat())
    }

    private fun saveBlackoutGeometry() {
        val rect = playerBinding?.blackoutRect ?: return
        val parent = rect.parent as? View ?: return
        val parentWidth = parent.width
        val parentHeight = parent.height
        if (parentWidth <= 0 || parentHeight <= 0) return
        DataStoreHelper.blackoutCenterX = (rect.translationX + rect.width / 2f) / parentWidth
        DataStoreHelper.blackoutCenterY = (rect.translationY + rect.height / 2f) / parentHeight
        DataStoreHelper.blackoutWidth = rect.width.toFloat() / parentWidth
        DataStoreHelper.blackoutHeight = rect.height.toFloat() / parentHeight
    }

    /**
     * Touch for the blackout rectangle. It is inert unless the controls are up and unlocked, so
     * while watching every gesture belongs to the player. A long press starts a move, or a resize
     * when it starts in the physical bottom-right corner (a rectangle over a video has no reading
     * direction); lifting the finger ends it.
     */
    private fun handleBlackoutTouch(event: MotionEvent): Boolean {
        val rect = playerBinding?.blackoutRect ?: return false
        // The cover is a tool of its own: it answers whether or not the controls are up, because
        // with them down it was untouchable and with them up the bar sat on top of it.
        if (!rect.isVisible || isLocked) return false

        blackoutGestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A drag must not be cut short by the controls hiding themselves.
                playerHostView?.cancelAutoHide()
                blackoutDownRawX = event.rawX
                blackoutDownRawY = event.rawY
                blackoutStartX = rect.translationX
                blackoutStartY = rect.translationY
                blackoutStartW = rect.width
                blackoutStartH = rect.height
                // Never let the grab zone take more than half the rectangle, or a small one
                // could only ever be grown, never moved.
                val grab = minOf(
                    BLACKOUT_CORNER_GRAB_DP.toPx,
                    rect.width / 2,
                    rect.height / 2
                )
                blackoutResizing =
                    event.x >= rect.width - grab && event.y >= rect.height - grab
                // P1: the press itself starts the move. Waiting for the long press meant a drag
                // on the cover did nothing, and moving before it fired cancelled the gesture.
                blackoutDragging = true
            }

            MotionEvent.ACTION_MOVE -> if (blackoutDragging) {
                if (blackoutResizing) resizeBlackout(event) else moveBlackout(event)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (blackoutDragging) endBlackoutDrag()
                // Re-armed even for a plain tap, so a stray tap cannot leave the controls up -
                // except in edit mode, which lasts until he closes it.
                if (blackoutEditing) playerHostView?.cancelAutoHide() else autoHide()
            }
        }
        return true
    }

    private fun moveBlackout(event: MotionEvent) {
        val rect = playerBinding?.blackoutRect ?: return
        val parent = rect.parent as? View ?: return
        val maxX = (parent.width - rect.width).coerceAtLeast(0).toFloat()
        val maxY = (parent.height - rect.height).coerceAtLeast(0).toFloat()
        rect.translationX = (blackoutStartX + (event.rawX - blackoutDownRawX)).coerceIn(0f, maxX)
        rect.translationY = (blackoutStartY + (event.rawY - blackoutDownRawY)).coerceIn(0f, maxY)
    }

    private fun resizeBlackout(event: MotionEvent) {
        val rect = playerBinding?.blackoutRect ?: return
        val parent = rect.parent as? View ?: return
        val minSize = MIN_BLACKOUT_SIZE_DP.toPx
        val maxWidth = (parent.width - rect.translationX).toInt().coerceAtLeast(minSize)
        val maxHeight = (parent.height - rect.translationY).toInt().coerceAtLeast(minSize)
        val newWidth = (blackoutStartW + (event.rawX - blackoutDownRawX)).toInt()
            .coerceIn(minSize, maxWidth)
        val newHeight = (blackoutStartH + (event.rawY - blackoutDownRawY)).toInt()
            .coerceIn(minSize, maxHeight)
        rect.layoutParams = rect.layoutParams.apply {
            width = newWidth
            height = newHeight
        }
    }

    private fun endBlackoutDrag() {
        blackoutDragging = false
        blackoutResizing = false
        // The dashed edge belongs to edit mode; outside it the rectangle is plain black again.
        updateBlackoutEditDecor()
        saveBlackoutGeometry()
    }

    /**
     * The subtitle button. Turning subtitles on when they are off is the player screen's job, so
     * the base class only opens the sync dialog and the generator player overrides this.
     */
    /** Long-press on the translate button: the pair of subtitle entries. */
    open fun onMachineTranslateLongPressed() {}

    open fun onSubtitleButtonPressed() {
        showSubtitleOffsetDialog()
    }

    private fun showSubtitleOffsetDialog() {
        val ctx = context ?: return
        // Pause player because the subtitles cannot be continuously updated to follow playback.
        // P6: it starts again when the sheet closes, the way the source and track sheets do.
        val wasPlaying = player.getIsPlaying()
        player.handleEvent(
            CSPlayerEvent.Pause,
            PlayerEventSource.UI
        )

        val binding = SubtitleOffsetBinding.inflate(LayoutInflater.from(ctx), null, false)

        // Use dialog as opposed to alertdialog to get fullscreen
        val dialog = Dialog(ctx, R.style.DialogFullscreenPlayer).apply {
            setContentView(binding.root)
        }
        this.selectSubtitlesDialog = dialog
        dialog.show()

        val isPortrait =
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        fixSystemBarsPadding(binding.root, fixIme = isPortrait)

        var currentOffset = subtitleDelay
        binding.apply {
            var subtitleAdapter: SubtitleOffsetItemAdapter? = null

            subtitleOffsetInput.doOnTextChanged { text, _, _, _ ->
                text?.toString()?.toLongOrNull()?.let { time ->
                    currentOffset = time

                    // Scroll to the first active subtitle
                    val playerPosition = player.getPosition() ?: 0
                    val totalPosition = playerPosition + currentOffset
                    subtitleAdapter?.updateTime(totalPosition)

                    subtitleAdapter?.getLatestActiveItem(totalPosition)
                        ?.let { subtitlePos ->
                            subtitleOffsetRecyclerview.scrollToPosition(subtitlePos)
                        }

                    val str = when {
                        time > 0L -> {
                            txt(R.string.subtitle_offset_extra_hint_before_format, time)
                        }

                        time < 0L -> {
                            txt(R.string.subtitle_offset_extra_hint_later_format, -time)
                        }

                        else -> {
                            txt(R.string.subtitle_offset_extra_hint_none_format)
                        }
                    }
                    subtitleOffsetSubTitle.setText(str)
                }
            }
            subtitleOffsetInput.text =
                Editable.Factory.getInstance()?.newEditable(currentOffset.toString())

            val subtitles = player.getSubtitleCues().toMutableList()

            subtitleOffsetRecyclerview.isVisible = subtitles.isNotEmpty()
            noSubtitlesLoadedNotice.isVisible = subtitles.isEmpty()

            val initialSubtitlePosition = (player.getPosition() ?: 0) + currentOffset
            subtitleAdapter =
                SubtitleOffsetItemAdapter(initialSubtitlePosition) { subtitleCue ->
                    val playerPosition = player.getPosition() ?: 0
                    subtitleOffsetInput.text = Editable.Factory.getInstance()
                        ?.newEditable((subtitleCue.startTimeMs - playerPosition).toString())
                }.apply {
                    submitList(subtitles)
                }

            subtitleOffsetRecyclerview.adapter = subtitleAdapter
            // Prevent flashing changes when changing items
            (subtitleOffsetRecyclerview.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations =
                false

            val firstSubtitle = subtitleAdapter.getLatestActiveItem(initialSubtitlePosition)
            subtitleOffsetRecyclerview.scrollToPosition(firstSubtitle)

            val buttonChange = 100L
            val buttonChangeMore = 1000L

            fun changeBy(by: Long) {
                val current = (subtitleOffsetInput.text?.toString()?.toLongOrNull() ?: 0) + by
                subtitleOffsetInput.text =
                    Editable.Factory.getInstance()?.newEditable(current.toString())
            }

            subtitleOffsetAdd.setOnClickListener {
                changeBy(buttonChange)
            }
            subtitleOffsetAddMore.setOnClickListener {
                changeBy(buttonChangeMore)
            }
            subtitleOffsetSubtract.setOnClickListener {
                changeBy(-buttonChange)
            }
            subtitleOffsetSubtractMore.setOnClickListener {
                changeBy(-buttonChangeMore)
            }

            dialog.setOnDismissListener {
                selectSubtitlesDialog = null
                activity?.hideSystemUI()
                if (wasPlaying) {
                    player.handleEvent(CSPlayerEvent.Play, PlayerEventSource.UI)
                }
            }
            applyBtt.setOnClickListener {
                selectSubtitlesDialog = null
                subtitleDelay = currentOffset
                dialog.dismissSafe(activity)
                player.seekTime(1L)
            }
            resetBtt.setOnClickListener {
                selectSubtitlesDialog = null
                subtitleDelay = 0
                dialog.dismissSafe(activity)
                player.seekTime(1L)
            }
            cancelBtt.setOnClickListener {
                selectSubtitlesDialog = null
                dialog.dismissSafe(activity)
            }
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSpeedDialogBinding(binding: SpeedDialogBinding) {
        val speed = player.getPlaybackSpeed()
        binding.speedText.text = "%.2fx".format(speed).replace(".0x", "x")
        // Android crashes if you don't round to an exact step size
        binding.speedBar.value =
            (speed.coerceIn(0.1f, 2.0f) / binding.speedBar.stepSize).roundToInt()
                .toFloat() * binding.speedBar.stepSize
    }

    private fun showSpeedDialog() {
        val act = activity ?: return
        val isPlaying = player.getIsPlaying()
        player.handleEvent(CSPlayerEvent.Pause, PlayerEventSource.UI)

        val binding: SpeedDialogBinding = SpeedDialogBinding.inflate(
            LayoutInflater.from(act)
        )

        updateSpeedDialogBinding(binding)
        for ((view, speed) in arrayOf(
            binding.speed25 to 0.25f,
            binding.speed100 to 1.0f,
            binding.speed125 to 1.25f,
            binding.speed150 to 1.5f,
            binding.speed200 to 2.0f,
        )) {
            view.setOnClickListener {
                setPlayBackSpeed(speed)
                updateSpeedDialogBinding(binding)
            }
        }

        binding.speedMinus.setOnClickListener {
            setPlayBackSpeed(maxOf((player.getPlaybackSpeed() - 0.1f), 0.1f))
            updateSpeedDialogBinding(binding)
        }

        binding.speedPlus.setOnClickListener {
            setPlayBackSpeed(minOf((player.getPlaybackSpeed() + 0.1f), 2.0f))
            updateSpeedDialogBinding(binding)
        }

        binding.speedBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                setPlayBackSpeed(value)
                updateSpeedDialogBinding(binding)
            }
        }

        val dismiss = DialogInterface.OnDismissListener {
            activity?.hideSystemUI()
            if (isPlaying) {
                player.handleEvent(CSPlayerEvent.Play, PlayerEventSource.UI)
            }
            selectSpeedDialog = null
        }

        // if (isLayout(PHONE)) {
        //    val builder =
        //        BottomSheetDialog(act, R.style.AlertDialogCustom)
        //    builder.setContentView(binding.root)
        //    builder.setOnDismissListener(dismiss)
        //    builder.show()
        //} else {
        val builder =
            AlertDialog.Builder(act, R.style.AlertDialogCustom)
                .setView(binding.root)
        builder.setOnDismissListener(dismiss)
        val dialog = builder.create()
        this.selectSpeedDialog = dialog
        dialog.show()
        //}
    }

    // getColorStateList(index) on a TypedArray built from a raw intArrayOf(...) can't be
    // statically verified by lint as a styleable resource index (it isn't tied to an
    // <declare-styleable>), so it always flags a false-positive ResourceType error here —
    // this is the standard, expected suppression for this obtainStyledAttributes pattern.
    @SuppressLint("ResourceType")
    private fun showCompressorDialog() {
        val act = activity ?: return
        val compressor = (player as? CS3IPlayer)?.compressor ?: return

        // Always restore — CS3IPlayer is recreated between videos
        restoreCompressorSettings()

        // Snapshot for Cancel revert
        data class Snap(val enabled: Boolean, val threshold: Float, val makeupGain: Float)
        val snap = Snap(compressor.enabled, compressor.threshold, compressor.makeupGain)

        val binding = com.lagradost.cloudstream3.databinding.CompressorDialogBinding
            .inflate(android.view.LayoutInflater.from(act))

        // ── Visual update helpers ──────────────────────────────────────────
        fun updateCurrentLabel() {
            binding.compressorCurrentLabel.text = if (compressor.enabled) {
                act.getString(
                    R.string.compressor_on_format,
                    compressor.threshold.toInt(),
                    compressor.makeupGain.toInt()
                )
            } else {
                act.getString(R.string.compressor_off)
            }
        }

        fun updateThresholdLabel() {
            binding.compressorThresholdLabel.text =
                act.getString(R.string.compressor_threshold_label, compressor.threshold.toInt())
        }

        fun updateMakeupLabel() {
            binding.compressorMakeupLabel.text =
                act.getString(R.string.compressor_makeup_label, compressor.makeupGain.toInt())
        }

        // Short, plain-language explanation of what each slider does, updated live —
        // same idea as the "Use this if the subtitles are shown X ms too late" hint.
        fun updateThresholdHint() {
            binding.compressorThresholdHint.text =
                act.getString(R.string.compressor_threshold_hint, compressor.threshold.toInt())
        }

        fun updateMakeupHint() {
            binding.compressorMakeupHint.text =
                act.getString(R.string.compressor_makeup_hint, compressor.makeupGain.toInt())
        }

        // WhiteButton = selected/active, BlackButton = unselected — same as speed presets
        fun syncEnableButtons() {
            val ctx = context ?: return
            listOf(
                binding.compressorEnableBtt to compressor.enabled,
                binding.compressorDisableBtt to !compressor.enabled,
            ).forEach { (btn, active) ->
                // Apply the full WhiteButton or BlackButton style — backgroundTint only.
                // Also update setTextColor so we don't get white text on white background.
                val styleAttr = if (active) R.style.WhiteButton else R.style.BlackButton
                val ta = ctx.obtainStyledAttributes(
                    styleAttr,
                    intArrayOf(
                        com.google.android.material.R.attr.backgroundTint,
                        android.R.attr.textColor,
                    )
                )
                btn.backgroundTintList = ta.getColorStateList(0)
                ta.getColorStateList(1)?.let { btn.setTextColor(it) }
                ta.recycle()
            }
            updateCurrentLabel()
        }

        // ── Presets — declared before the sliders so their listeners can call
        //    syncPresetButtons(matchingPresetButton()) to keep the highlight accurate ──
        val allPresets = listOf(
            binding.compressorPresetLight,
            binding.compressorPresetDialog,
            binding.compressorPresetHeavy,
        )

        fun syncPresetButtons(active: com.google.android.material.button.MaterialButton?) {
            val ctx = context ?: return
            allPresets.forEach { btn ->
                val isActive = btn == active
                val ta = ctx.obtainStyledAttributes(
                    if (isActive) R.style.WhiteButton else R.style.BlackButton,
                    intArrayOf(
                        com.google.android.material.R.attr.backgroundTint,
                        android.R.attr.textColor,
                    )
                )
                btn.backgroundTintList = ta.getColorStateList(0)
                ta.getColorStateList(1)?.let { btn.setTextColor(it) }
                ta.recycle()
            }
        }

        // Figures out which preset (if any) matches the current values, so the
        // correct button stays highlighted when the dialog is reopened, instead
        // of always resetting to "none selected".
        fun matchingPresetButton(): com.google.android.material.button.MaterialButton? = when {
            compressor.threshold == -18f && compressor.makeupGain == 4f -> binding.compressorPresetLight
            compressor.threshold == -24f && compressor.makeupGain == 12f -> binding.compressorPresetDialog
            compressor.threshold == -30f && compressor.makeupGain == 16f -> binding.compressorPresetHeavy
            else -> null
        }

        fun applyPreset(
            threshold: Float,
            makeup: Float,
            activeBtn: com.google.android.material.button.MaterialButton
        ) {
            compressor.threshold = threshold
            compressor.makeupGain = makeup
            binding.compressorThresholdBar.value = threshold.coerceIn(-30f, 0f)
            binding.compressorRatioBar.value = makeup.coerceIn(0f, 24f)
            updateThresholdLabel()
            updateMakeupLabel()
            updateThresholdHint()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(activeBtn)
        }

        // ── Restore UI to current compressor state ─────────────────────────
        binding.compressorThresholdBar.value = compressor.threshold.coerceIn(-30f, 0f)
        binding.compressorRatioBar.value = compressor.makeupGain.coerceIn(0f, 24f)
        updateThresholdLabel()
        updateMakeupLabel()
        updateThresholdHint()
        updateMakeupHint()
        syncEnableButtons()
        syncPresetButtons(matchingPresetButton())

        // ── On / Off ───────────────────────────────────────────────────────
        binding.compressorEnableBtt.setOnClickListener {
            compressor.enabled = true
            syncEnableButtons()
        }
        binding.compressorDisableBtt.setOnClickListener {
            compressor.enabled = false
            syncEnableButtons()
        }

        // ── Threshold slider + FABs ────────────────────────────────────────
        binding.compressorThresholdBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                compressor.threshold = value
                updateThresholdLabel()
                updateThresholdHint()
                updateCurrentLabel()
                syncPresetButtons(matchingPresetButton())
            }
        }
        binding.thresholdMinus.setOnClickListener {
            val v = (compressor.threshold - 1f).coerceIn(-30f, 0f)
            compressor.threshold = v
            binding.compressorThresholdBar.value = v
            updateThresholdLabel()
            updateThresholdHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }
        binding.thresholdPlus.setOnClickListener {
            val v = (compressor.threshold + 1f).coerceIn(-30f, 0f)
            compressor.threshold = v
            binding.compressorThresholdBar.value = v
            updateThresholdLabel()
            updateThresholdHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }

        // ── Makeup gain slider + FABs (reusing ratio_minus/plus ids) ──────
        binding.compressorRatioBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                compressor.makeupGain = value
                updateMakeupLabel()
                updateMakeupHint()
                updateCurrentLabel()
                syncPresetButtons(matchingPresetButton())
            }
        }
        binding.ratioMinus.setOnClickListener {
            val v = (compressor.makeupGain - 1f).coerceIn(0f, 24f)
            compressor.makeupGain = v
            binding.compressorRatioBar.value = v
            updateMakeupLabel()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }
        binding.ratioPlus.setOnClickListener {
            val v = (compressor.makeupGain + 1f).coerceIn(0f, 24f)
            compressor.makeupGain = v
            binding.compressorRatioBar.value = v
            updateMakeupLabel()
            updateMakeupHint()
            updateCurrentLabel()
            syncPresetButtons(matchingPresetButton())
        }

        // ── Preset buttons ─────────────────────────────────────────────────
        binding.compressorPresetLight.setOnClickListener {
            applyPreset(-18f, 4f, binding.compressorPresetLight)
        }
        binding.compressorPresetDialog.setOnClickListener {
            applyPreset(-24f, 12f, binding.compressorPresetDialog)
        }
        binding.compressorPresetHeavy.setOnClickListener {
            applyPreset(-30f, 16f, binding.compressorPresetHeavy)
        }

        // ── Dialog lifecycle ───────────────────────────────────────────────
        val dialog = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setView(binding.root)
            .setOnDismissListener {
                activity?.hideSystemUI()
                selectCompressorDialog = null
            }
            .create()
        selectCompressorDialog = dialog

        binding.applyBtt.setOnClickListener {
            saveCompressorSettings(compressor)
            dialog.dismiss()
        }
        binding.resetBtt.setOnClickListener {
            applyPreset(-24f, 12f, binding.compressorPresetDialog)
            compressor.enabled = true
            syncEnableButtons()
        }
        binding.cancelBtt.setOnClickListener {
            compressor.enabled = snap.enabled
            compressor.threshold = snap.threshold
            compressor.makeupGain = snap.makeupGain
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun saveCompressorSettings(c: DynamicRangeCompressor) {
        setKey(COMPRESSOR_ENABLED_KEY,   c.enabled)
        setKey(COMPRESSOR_THRESHOLD_KEY, c.threshold)
        setKey(COMPRESSOR_RATIO_KEY,     c.ratio)
        setKey(COMPRESSOR_ATTACK_KEY,    c.attackMs)
        setKey(COMPRESSOR_RELEASE_KEY,   c.releaseMs)
        setKey(COMPRESSOR_MAKEUP_KEY,    c.makeupGain)
    }

    protected fun restoreCompressorSettings() {
        val c = (player as? CS3IPlayer)?.compressor ?: return
        c.restoreSavedSettings()
    }

    private fun onClickChange() {
        isShowing = !isShowing
        if (isShowing) autoHide()
        activity?.hideSystemUI()
        animateLayoutChanges()
        if (playerBinding?.playerEpisodeOverlay?.isGone == true) playerBinding?.playerPausePlay?.requestFocus()
    }

    private fun toggleLock() {
        if (!isShowing) {
            onClickChange()
        }

        isLocked = !isLocked
        playerHostView?.isLocked = isLocked
        updateOrientation(true) // set true to ignore auto rotate to stay in current orientation

        if (isLocked && isShowing) {
            playerBinding?.playerHolder?.postDelayed({
                if (isLocked && isShowing) {
                    onClickChange()
                }
            }, 200)
        }

        val fadeTo = if (isLocked) 0f else 1f
        playerHostView?.gestureHelper?.animateCenterControls(fadeTo)
        playerBinding?.apply {
            val fadeAnimation = AlphaAnimation(playerVideoTitleHolder.alpha, fadeTo).apply {
                duration = 100
                fillAfter = true
            }

            updateUIVisibility()
            downloadBothHeader.startAnimation(fadeAnimation)

            if (hasEpisodes)
                playerEpisodesButton.startAnimation(fadeAnimation)
            // player_media_route_button?.startAnimation(fadeAnimation)
            // video_bar.startAnimation(fadeAnimation)

            // TITLE
            playerVideoTitleRez.startAnimation(fadeAnimation)
            playerVideoInfo.startAnimation(fadeAnimation)
            playerEpisodeFiller.startAnimation(fadeAnimation)
            playerVideoTitleHolder.startAnimation(fadeAnimation)
            playerTopHolder.startAnimation(fadeAnimation)
            // BOTTOM
            playerLockHolder.startAnimation(fadeAnimation)
            // player_go_back_holder?.startAnimation(fadeAnimation)
            shadowOverlay.isVisible = true
            shadowOverlay.startAnimation(fadeAnimation)
        }
        updateLockUI()
    }

    /**
     * Places the watched-point marker on the bar where the setting says. It is a percentage of
     * the bar, so a short video cannot push it past the end, and the bias is clamped anyway.
     * Showing it is the player's call, once it knows the video has a duration.
     */
    private fun updateWatchPointMarker() {
        val binding = playerBinding ?: return
        // The same key the orientation pin uses, so one cast and one pin agree on what "this
        // series" is, and the player knows it before it samples a single position.
        val seriesKey = orientationPinKeys()?.first
        (player as? CS3IPlayer)?.watchedSeriesKey = seriesKey
        val watched = context?.watchedPercentageFor(seriesKey)
            ?: NEXT_WATCH_EPISODE_PERCENTAGE
        val bias = watched.coerceIn(0, 100) / 100f
        listOf(binding.watchPointMarker, binding.watchPointHandle).forEach { view ->
            (view.layoutParams as? ConstraintLayout.LayoutParams)?.horizontalBias = bias
            // The bias is only read during a layout pass.
            view.requestLayout()
        }
        installWatchPointDrag(binding.watchPointHandle)
    }

    /** True once the mark's finger has the long press and the drag wired to it. */
    private var watchPointDragReady = false

    /**
     * Long press on the mark, then drag it: the point he stops at is the point this series counts
     * as watched at, and every episode of it uses that from then on. A film, or a video that is
     * not part of a series, has no series to keep it against and gets the plain setting.
     */
    private fun installWatchPointDrag(handle: View) {
        if (watchPointDragReady) return
        watchPointDragReady = true
        val bar = playerBinding?.exoProgress ?: return
        var armed = false
        var dragging = false
        var downX = 0f
        var startBias = 0f
        val arm = Runnable {
            armed = true
            handle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    startBias = (view.layoutParams as? ConstraintLayout.LayoutParams)
                        ?.horizontalBias ?: 0f
                    dragging = false
                    view.postDelayed(arm, 400L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!armed) {
                        // A finger that moved before the press completed is a scrub, not a drag.
                        if (kotlin.math.abs(event.rawX - downX) > view.width) {
                            view.removeCallbacks(arm)
                            return@setOnTouchListener false
                        }
                        return@setOnTouchListener true
                    }
                    dragging = true
                    val width = bar.width.coerceAtLeast(1)
                    val bias = (startBias + (event.rawX - downX) / width).coerceIn(0.01f, 1f)
                    listOfNotNull(playerBinding?.watchPointMarker, view).forEach { moved ->
                        (moved.layoutParams as? ConstraintLayout.LayoutParams)?.horizontalBias = bias
                        moved.requestLayout()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(arm)
                    if (dragging) {
                        val bias = (view.layoutParams as? ConstraintLayout.LayoutParams)
                            ?.horizontalBias ?: startBias
                        val percent = (bias * 100f).roundToInt().coerceIn(1, 100)
                        // The end of the bar is not a point, it is the way back to the setting, and
                        // the toast says so rather than naming a hundred per cent.
                        val cleared = percent !in 1..99
                        context?.setSeriesWatchedPercentage(
                            (player as? CS3IPlayer)?.watchedSeriesKey,
                            percent
                        )
                        updateWatchPointMarker()
                        showToast(
                            if (cleared) getString(R.string.watch_point_cleared)
                            else getString(R.string.watch_point_saved, percent)
                        )
                    }
                    armed = false
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun updateUIVisibility() {
        val isGone = isLocked || !isShowing
        var togglePlayerTitleGone = isGone
        context?.let {
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(it)
            val limitTitle = settingsManager.getInt(getString(R.string.prefer_title_limit_key), 0)
            if (limitTitle < 0) {
                togglePlayerTitleGone = true
            }
        }
        playerBinding?.apply {
            playerLockHolder.isGone = isGone
            playerVideoBar.isGone = isGone

            playerPausePlayHolderHolder.isGone =
                isGone || currentPlayerStatus == CSPlayerLoading.IsBuffering
            playerTopHolder.isGone = isGone
            val showPlayerEpisodes = !isGone && isThereEpisodes()
            playerEpisodesButtonRoot.isVisible = showPlayerEpisodes
            playerEpisodesButton.isVisible = showPlayerEpisodes
            playerVideoTitleHolder.isGone = togglePlayerTitleGone || playerVideoTitle.text.isBlank()
            playerVideoTitleRez.isGone = isGone || playerVideoTitleRez.text.isBlank()
            playerEpisodeFiller.isGone = isGone
            playerCenterMenu.isGone = isGone
            // Through the strip: a lock button he hid must not come back with the controls.
            PlayerButtonStrip.apply(playerLock, isShowing)
            playerGoBackHolder.isGone = isGone
            PlayerButtonStrip.apply(playerSourcesBtt, !isGone)
            // The skip-intro button is his on TV too. It used to be forced gone there, which is
            // why the remote could never reach it: the layout had the control, the row's own links
            // pointed at buttons that are hidden in the ordinary TV state, and nothing showed the
            // chip at all.
            // Off in the switches means the chip is not offered at all, not only hidden while the
            // controls fade: the flag is read here because this is the one place that decides
            // whether the chip is on screen.
            playerSkipIntroButton.isGone = isGone ||
                !com.lagradost.cloudstream3.utils.FeatureFlags.isOn(com.lagradost.cloudstream3.utils.FeatureFlags.SKIP_INTRO_CHIP)
            shadowOverlay.isGone = isGone
            playerSkipEpisode.isClickable = !isGone
            // The row's gradient goes with the row, on every path that hides the controls.
            applyControlsScrim(isShowing)
        }
        updateBlackoutEditDecor()
    }

    private fun updateLockUI() {
        playerBinding?.apply {
            playerLock.setIconResource(if (isLocked) R.drawable.video_locked else R.drawable.video_unlocked)
            val color = if (isLocked) context?.colorFromAttribute(R.attr.colorPrimary)
            else Color.WHITE
            if (color != null) {
                playerLock.setTextColor(color)
                playerLock.iconTint = ColorStateList.valueOf(color)
                playerLock.rippleColor =
                    ColorStateList.valueOf(Color.argb(50, color.red, color.green, color.blue))
            }
        }
    }

    protected fun autoHide() {
        metadataVisibilityToken++
        playerHostView?.scheduleAutoHide()
        scheduleMetadataVisibility()
    }

    override fun onAutoHideUI() {
        if (player.getIsPlaying()) onClickChange()
    }

    protected fun hidePlayerUI() {
        if (isShowing) {
            isShowing = false
            animateLayoutChanges()
        }
    }

    /** PlayerView.Callbacks touch overrides */

    override fun isUIShowing(): Boolean = isShowing

    override fun onSingleTap() {
        onClickChange()
    }

    override fun onTouchDown() {
        if (isShowingEpisodeOverlay) toggleEpisodesOverlay(show = false)
    }

    @SuppressLint("SetTextI18n")
    override fun onSeekPreviewText(text: String?) {
        playerBinding?.playerTimeText?.apply {
            isVisible = text != null
            if (text != null) this.text = text
        }
    }

    override fun onHidePlayerUI() {
        hidePlayerUI()
    }

    override fun onGestureEnd(hadSwipe: Boolean, wasUiShowing: Boolean) {
        if (!player.getIsPlaying() && hadSwipe && wasUiShowing && !isShowing) {
            isShowing = true
            animateLayoutChanges()
        }
        autoHide()
    }

    override fun playerStatusChanged() {
        super.playerStatusChanged()
        scheduleMetadataVisibility()
    }

    // When the hold-speedup gesture fires, hide controls so the video is unobstructed.
    // The speedup button show/hide and speed change are handled by PlayerView.
    override fun onHoldSpeedUp(show: Boolean) {
        if (show && isShowing) onClickChange()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // A rotate press that has landed is written here, from the configuration itself.
        settlePendingRotatePin()

        // The blackout rectangle is stored as fractions, so it is re-placed for the new size.
        applyBlackoutGeometry()

        // If we rotate the device we need to recalculate the zoom
        val gh = playerHostView?.gestureHelper ?: return
        val matrix = gh.zoomMatrix
        val animation = gh.matrixAnimation
        if ((animation == null || !animation.isRunning) && matrix != null) {
            // Ignore if we have no zoom or mid-animation
            playerView?.post {
                gh.applyZoomMatrix(matrix, true)
                playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
            }
        }
    }

    override fun resize(resize: PlayerResize, showToast: Boolean) {
        super.resize(resize, showToast)
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()
    }

    private fun handleKeyDownEvent(keyCode: Int): Boolean? {
        // adb shell input keyevent [INT]
        when (keyCode) {
            KeyEvent.KEYCODE_FORWARD, KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                player.handleEvent(CSPlayerEvent.SeekForward)
            }

            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                player.handleEvent(CSPlayerEvent.SeekBack)
            }

            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_N, KeyEvent.KEYCODE_NUMPAD_2, KeyEvent.KEYCODE_CHANNEL_UP -> {
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                player.handleEvent(CSPlayerEvent.PrevEpisode)
            }

            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player.handleEvent(CSPlayerEvent.Pause)
            }

            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_BUTTON_START -> {
                player.handleEvent(CSPlayerEvent.Play)
            }

            KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_7 -> {
                // P5: the television layout has no lock button, so the key must not lock a
                // screen that has no way back.
                if (!isLayout(TV or EMULATOR)) toggleLock()
            }

            KeyEvent.KEYCODE_H -> {
                onClickChange()
            }

            KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_VOLUME_MUTE -> {
                player.handleEvent(CSPlayerEvent.ToggleMute)
            }

            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_9 -> {
                showMirrorsDialogue()
            }
            // OpenSubtitles shortcut
            KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_8 -> {
                val context = context
                if (subsProvidersIsActive && context != null) {
                    openOnlineSubPicker(context, null) {}
                }
            }

            KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_3 -> {
                showSpeedDialog()
            }

            KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_0 -> {
                cycleResize()
            }

            KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_4 -> {
                skipOp()
            }

            KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_5 -> {
                player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_NUMPAD_ENTER -> { // space is not captured due to navigation
                player.handleEvent(CSPlayerEvent.PlayPauseToggle)
            }

            // KEYCODE_DPAD_CENTER and KEYCODE_ENTER both act as a "select/confirm" button.
            // Some remotes (e.g. LG Magic Remote) send KEYCODE_ENTER instead of KEYCODE_DPAD_CENTER.
            // When the player UI or a dialog is visible, we let the event pass through (return null)
            // so the focused button/item can handle the click normally, rather than always toggling
            // play/pause. Only when the UI is hidden do we treat it as a play/pause toggle.
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (isShowing || isDialogOpen()) {
                    return null
                }
                // If UI is not shown make click instantly skip to next chapter even if locked
                if (timestampShowState) {
                    player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
                } else if (!isLocked) {
                    player.handleEvent(CSPlayerEvent.PlayPauseToggle)
                }
                onClickChange()
            }

            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (isShowing || isShowingEpisodeOverlay) {
                    return null
                }
                onClickChange()
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!isShowing && !isLocked && !isShowingEpisodeOverlay) {
                    player.seekTime(-androidTVInterfaceOffSeekTime)
                    return true
                } else if (playerBinding?.playerPausePlay?.isFocused == true) {
                    player.seekTime(-androidTVInterfaceOnSeekTime)
                    return true
                } else {
                    return null
                }
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!isShowing && !isLocked && !isShowingEpisodeOverlay) {
                    player.seekTime(androidTVInterfaceOffSeekTime)
                } else if (playerBinding?.playerPausePlay?.isFocused == true) {
                    player.seekTime(androidTVInterfaceOnSeekTime)
                } else {
                    return null
                }
            }

            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP -> {
                // Handled entirely by PlayerView.handleVolumeKey (checks PHONE/EMULATOR).
                if (playerHostView?.handleVolumeKey(keyCode) != true) {
                    return null
                }
            }

            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS -> {
                if (isLocked || !isThereEpisodes()) {
                    return null
                }
                toggleEpisodesOverlay(true)
            }

            else -> return null // Avoid capturing all input
        }
        return true
    }

    private fun handleKeyEvent(event: KeyEvent, hasNavigated: Boolean): Boolean {
        if (hasNavigated) {
            autoHide()
            return false
        }
        val keyCode = event.keyCode

        if (event.action == KeyEvent.ACTION_DOWN) {
            val value = handleKeyDownEvent(keyCode)
            if (value != null) {
                return value
            }
        }

        when (keyCode) {
            // don't allow dpad move when hidden

            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN_LEFT,
            KeyEvent.KEYCODE_DPAD_DOWN_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP_LEFT,
            KeyEvent.KEYCODE_DPAD_UP_RIGHT -> {
                if (!isShowing) {
                    return true
                } else {
                    autoHide()
                }
            }

            // netflix capture back and hide ~monke
            // This is removed due to inconsistent behavior on A36 vs A22, see https://github.com/recloudstream/cloudstream/issues/1804
            /*KeyEvent.KEYCODE_BACK -> {
                if (isShowing && isLayout(TV or EMULATOR)) {
                    onClickChange()
                    return true
                }
            }*/
        }

        return false
    }

    protected fun uiReset() {
        metadataVisibilityToken++
        playerBinding?.playerMetadataScrim?.let {
            it.animate().cancel()
            it.alpha = 0f
            it.isVisible = false
        }
        isShowing = false
        toggleEpisodesOverlay(false)
        // if nothing has loaded these buttons should not be visible
        playerBinding?.apply {
            playerSkipEpisode.isVisible = false
            playerGoForwardRoot.isVisible = false
            playerTracksBtt.isVisible = false
            playerSkipOp.isVisible = false
            shadowOverlay.isVisible = false
        }
        updateLockUI()
        updateUIVisibility()
        animateLayoutChanges()
        playerHostView?.gestureHelper?.resetFastForwardText()
        playerHostView?.gestureHelper?.resetRewindText()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // As this is video specific it is better to not do any setKey/getKey
        outState.putLong(SUBTITLE_DELAY_BUNDLE_KEY, subtitleDelay)
        super.onSaveInstanceState(outState)
    }

    override fun onBindingCreated(binding: FragmentPlayerBinding, savedInstanceState: Bundle?) {
        // Set up playerBinding before super initializes the player
        // (brightness overlay is now injected by PlayerView.initialize())
        playerBinding =
            PlayerCustomLayoutBinding.bind(binding.root.findViewById(R.id.player_holder))

        updateWatchPointMarker()

        // A closed player must not keep its buttons alive through these maps.
        controlLabels.clear()
        controlIconPadding.clear()

        // A fresh binding starts outside edit mode: its handles come back from the XML as gone,
        // so the flag has to agree with them or the button would appear to do nothing.
        blackoutEditing = false

        // The rectangle is only ever on for the playback it was switched on in, and only while
        // the feature's own switch is on: a kill with the cover up used to restore a black
        // rectangle with no button to take it down.
        playerBinding?.blackoutRect?.isVisible =
            com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                com.lagradost.cloudstream3.utils.FeatureFlags.BLACKOUT
            ) && DataStoreHelper.blackoutEnabled
        updateBlackoutButton()
        applyBlackoutGeometry()
        applyButtonLabels()

        super.onBindingCreated(binding, savedInstanceState)

        // This player is always full-screen; tell PlayerView so volume-key handling is active.
        playerHostView?.isFullScreen = true

        // Wire up the snap-hint outline view and schedule brightness overlay bounds update
        playerHostView?.videoOutline = playerBinding?.videoOutline
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()

        val view = binding.root
        // init variables
        setPlayBackSpeed(DataStoreHelper.playBackSpeed)
        savedInstanceState?.getLong(SUBTITLE_DELAY_BUNDLE_KEY)?.let {
            subtitleDelay = it
        }

        // handle tv controls directly based on player state
        setupKeyEventListener()

        try {
            context?.let { ctx ->
                val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                androidTVInterfaceOffSeekTime =
                    settingsManager.getInt(
                        ctx.getString(R.string.android_tv_interface_off_seek_key),
                        10
                    )
                        .toLong() * 1000L
                androidTVInterfaceOnSeekTime =
                    settingsManager.getInt(
                        ctx.getString(R.string.android_tv_interface_on_seek_key),
                        10
                    )
                        .toLong() * 1000L

                playBackSpeedEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.playback_speed_enabled_key),
                    false
                )
                playBackCompressorEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.compressor_enabled_key),
                    false
                )
                playerRotateEnabled = settingsManager.getBoolean(
                    ctx.getString(R.string.rotate_video_key),
                    false
                )
                playerResizeEnabled =
                    settingsManager.getBoolean(
                        ctx.getString(R.string.player_resize_enabled_key),
                        true
                    )
                val profiles = QualityDataHelper.getProfiles()
                val type = if (ctx.isUsingMobileData())
                    QualityDataHelper.QualityProfileType.Data
                else QualityDataHelper.QualityProfileType.WiFi

                currentQualityProfile =
                    profiles.firstOrNull { it.types.contains(type) }?.id
                        ?: profiles.firstOrNull()?.id
                                ?: currentQualityProfile
            }
            playerBinding?.apply {
                // Through the strip, so a button he took out of the row does not come back the next
                // time this runs. Setting the view's visibility here is what undid his hide.
                PlayerButtonStrip.apply(playerSpeedBtt, playBackSpeedEnabled)
                PlayerButtonStrip.apply(playerCompressorBtt, playBackCompressorEnabled)
                if (playBackCompressorEnabled) {
                    restoreCompressorSettings()
                }
                playerResizeBtt.isVisible = playerResizeEnabled
                playerRotateBtt.isVisible =
                    if (isLayout(TV or EMULATOR)) false else playerRotateEnabled
            }
        } catch (e: Exception) {
            logError(e)
        }

        playerBinding?.apply {
            if (isLayout(TV or EMULATOR)) {
                mapOf(
                    playerGoBack to playerGoBackText,
                    playerRestart to playerRestartText,
                    playerGoForward to playerGoForwardText,
                    downloadHeaderToggle to downloadHeaderToggleText,
                    playerEpisodesButton to playerEpisodesButtonText
                ).forEach { (button, text) ->
                    button.setOnFocusChangeListener { _, hasFocus ->
                        if (!hasFocus) {
                            text.isSelected = false
                            text.isVisible = false
                            return@setOnFocusChangeListener
                        }
                        if (button.id == R.id.player_episodes_button) {
                            toggleEpisodesOverlay(show = true)
                        } else {
                            toggleEpisodesOverlay(show = false)
                        }
                        text.isSelected = true
                        text.isVisible = true
                    }
                }
            }

            skipChapterButton.setOnClickListener {
                // Switch focus for a better UX, as otherwise it is reset to a random button like "back button"
                if(skipChapterButton.hasFocus()) {
                    playerPausePlay.requestFocus()
                }
                player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
            }

            playerRotateBtt.setOnClickListener {
                autoHide()
                toggleRotate()
            }

            playerRotateBtt.setOnLongClickListener {
                autoHide()
                showOrientationPinDialog()
                true
            }

            // init clicks
            playerResizeBtt.setOnClickListener {
                autoHide()
                cycleResize()
            }

            playerResizeBtt.setOnLongClickListener {
                autoHide()
                showResizePinDialog()
                true
            }

            playerSpeedBtt.setOnClickListener {
                autoHide()
                showSpeedDialog()
            }

            playerCompressorBtt.setOnClickListener {
                autoHide()
                showCompressorDialog()
            }

            playerSkipOp.setOnClickListener {
                autoHide()
                skipOp()
            }

            playerSkipIntroButton.setOnClickListener {
                autoHide()
                skipIntro()
            }

            playerSkipIntroButton.setOnLongClickListener {
                autoHide()
                showSkipIntroEditor()
                true
            }

            updateSkipIntroButton()

            playerPreloadBtt.setOnClickListener {
                autoHide()
                showPreloadEditor()
            }

            updatePreloadButton()

            // The switch on the features page owns this button's existence, and the strip owns
            // whether he keeps it: both must hold, or his hide is undone here.
            PlayerButtonStrip.apply(
                playerBlackoutBtt,
                com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                    com.lagradost.cloudstream3.utils.FeatureFlags.BLACKOUT
                )
            )

            // The button says what the cover is doing, so a press that did nothing is visible.
            updateBlackoutButton()
            playerBlackoutBtt.setOnClickListener {
                // No auto-hide here: hiding the controls on the same press is what made the
                // cover look like it never appeared.
                if (blackoutEditing) exitBlackoutEdit() else toggleBlackout()
            }

            playerBlackoutBtt.setOnLongClickListener {
                enterBlackoutEdit()
                true
            }

            blackoutRect.setOnTouchListener { _, event -> handleBlackoutTouch(event) }
            blackoutMoveHandle.setOnTouchListener { _, event ->
                handleBlackoutHandleTouch(event, resize = false)
            }
            blackoutResizeHandle.setOnTouchListener { _, event ->
                handleBlackoutHandleTouch(event, resize = true)
            }
            blackoutEditCatcher.setOnTouchListener { _, event ->
                handleBlackoutCatcherTouch(event)
            }

            playerSkipEpisode.setOnClickListener {
                autoHide()
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            playerGoForward.setOnClickListener {
                autoHide()
                player.handleEvent(CSPlayerEvent.NextEpisode)
            }

            playerRestart.setOnClickListener {
                autoHide()
                player.handleEvent(CSPlayerEvent.Restart)
            }

            playerLock.setOnClickListener {
                autoHide()
                toggleLock()
            }

            playerSubtitleOffsetBtt.setOnClickListener {
                autoHide()
                onSubtitleButtonPressed()
            }

            playerTranslateBtt.setOnClickListener {
                onMachineTranslatePressed()
            }

            // Long-press: the two subtitle entries, in his order, so he picks which one is on.
            playerTranslateBtt.setOnLongClickListener {
                onMachineTranslateLongPressed()
                true
            }

            // The bottom row is his to arrange: one list of every button, a «⋮» that holds the ones
            // that are not in the strip, and «إخفاء» inside each button's own long press.
            buildButtonStrip()

            playerGoBack.setOnClickListener {
                activity?.popCurrentPage("FullScreenPlayer")
            }

            playerSourcesBtt.setOnClickListener {
                showMirrorsDialogue()
            }

            playerTracksBtt.setOnClickListener {
                showTracksDialogue()
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                playerControlsScroll.setOnScrollChangeListener { _, _, _, _, _ ->
                    autoHide()
                }
            }

            exoProgress.registerPlayerView(playerView)

            @SuppressLint("ClickableViewAccessibility")
            exoProgress.setOnTouchListener { _, event ->
                // this makes the bar not disappear when sliding
                when (event.action) {
                    MotionEvent.ACTION_DOWN,
                    MotionEvent.ACTION_MOVE -> {
                        playerHostView?.cancelAutoHide()
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_BUTTON_RELEASE -> {
                        autoHide()
                    }
                }
                return@setOnTouchListener false
            }
            playerEpisodesButton.setOnClickListener {
                toggleEpisodesOverlay(show = true)
            }
        }
        // init UI
        try {
            uiReset()
        } catch (e: Exception) {
            logError(e)
        }
    }

    private fun toggleRotate() {
        activity?.let {
            toggleOrientationWithSensor(it)
            rotatedManually = true
            rePinAfterRotate()
        }
    }

    /**
     * While a pin is active, a rotate press re-pins what is actually on screen.
     * It always lands as an episode pin, so one tap cannot rewrite every episode of a series pin.
     */
    private fun rePinAfterRotate() {
        val keys = orientationPinKeys() ?: return
        val hasPin = DataStoreHelper.getEpisodeOrientationPin(keys.second) != null ||
                DataStoreHelper.getSeriesOrientationPin(keys.first) != null
        if (!hasPin) return
        val act = activity ?: return
        val root = playerBinding?.root ?: return
        val requested = act.requestedOrientation
        if (requested != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE &&
            requested != ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ) return
        pendingRotateOrientation = requested
        // Bounded wait: if the change never arrives, try once more and then stop waiting,
        // so a refused rotation cannot leave the orientation logic switched off.
        root.postDelayed({
            if (pendingRotateOrientation == requested) {
                settlePendingRotatePin()
                if (pendingRotateOrientation == requested) pendingRotateOrientation = null
            }
        }, 300)
    }

    /**
     * Writes the settled orientation once the rotate press has actually landed. The value always
     * comes from the configuration, never from a timer, and the keys are read at that moment so an
     * episode that advanced in between cannot get the pin.
     */
    private fun settlePendingRotatePin() {
        val pending = pendingRotateOrientation ?: return
        val act = activity ?: return
        val landed = when (pending) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ->
                act.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ->
                act.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

            else -> true
        }
        if (!landed) return
        // Read what is needed first: clearing the pending state before this would drop the press.
        val keys = orientationPinKeys()
        val settled = fixedOrientationOf(act, false)
        if (keys == null || settled == null) return
        pendingRotateOrientation = null
        DataStoreHelper.setEpisodeOrientationPin(keys.second, settled)
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        // A pinned display mode is applied per video, on every form factor.
        applyResizePin()
        // PlayerView already set isVerticalOrientation; skip rotation on TV (pillarbox instead).
        if (isLayout(TV or EMULATOR)) return
        // Skip zero-size events emitted when the player transitions to STATE_IDLE,
        // acting on them would reset auto-detected orientation to landscape.
        if (width <= 0 || height <= 0) return
        updateOrientation()
    }

    private fun toggleEpisodesOverlay(show: Boolean) {
        if (show && !isShowingEpisodeOverlay) {
            previousPlayStatus = player.getIsPlaying()
            player.handleEvent(CSPlayerEvent.Pause)
            showEpisodesOverlay()
            isShowingEpisodeOverlay = true
            animateEpisodesOverlay(true)
        } else if (isShowingEpisodeOverlay) {
            if (previousPlayStatus) player.handleEvent(CSPlayerEvent.Play)
            isShowingEpisodeOverlay = false
            animateEpisodesOverlay(false)
        }
    }

    private fun animateEpisodesOverlay(show: Boolean) {
        playerBinding?.playerEpisodeOverlay?.let { overlay ->
            overlay.animate().cancel()
            (overlay.parent as? ViewGroup)?.layoutTransition = null // Disable layout transitions

            val offset = 50 * overlay.resources.displayMetrics.density

            overlay.translationX = if (show) offset else 0f
            playerBinding?.playerEpisodeOverlay?.isVisible = true

            overlay.animate()
                .translationX(if (show) 0f else offset)
                .alpha(if (show) 1f else 0f)
                .setDuration(300)
                .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction {
                    if (!show) {
                        playerBinding?.playerEpisodeOverlay?.isGone = true
                    }
                }
                .start()
        }
    }
}
