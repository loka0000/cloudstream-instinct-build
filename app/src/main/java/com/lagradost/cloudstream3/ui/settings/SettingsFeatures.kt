package com.lagradost.cloudstream3.ui.settings

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentFeaturesBinding
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setToolBarScrollFlags
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setUpToolbar
import com.lagradost.cloudstream3.utils.DensityScale
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.FeatureFlags
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/**
 * Settings -> Features. One switch per change we made; a switch that is off turns its feature off
 * and the choice is remembered. Nothing here needs a restart: the screens read the switches when
 * they draw, so the next time he opens a page the change is there.
 */
private data class FeatureSwitch(
    val key: String,
    val title: Int,
    val summary: Int,
)

private val FEATURE_SWITCHES = listOf(
        FeatureSwitch(
            FeatureFlags.FOLLOW,
            R.string.feature_follow,
            R.string.feature_follow_summary
        ),
        FeatureSwitch(
            FeatureFlags.GOLD_BAR,
            R.string.feature_gold_bar,
            R.string.feature_gold_bar_summary
        ),
        FeatureSwitch(
            FeatureFlags.TRACKING,
            R.string.feature_tracking,
            R.string.feature_tracking_summary
        ),
        FeatureSwitch(
            FeatureFlags.TRAILER,
            R.string.feature_trailer,
            R.string.feature_trailer_summary
        ),
        FeatureSwitch(
            FeatureFlags.EPISODE_ORDER,
            R.string.feature_episode_order,
            R.string.feature_episode_order_summary
        ),
        FeatureSwitch(
            FeatureFlags.PLAYER_BUFFER,
            R.string.feature_player_buffer,
            R.string.feature_player_buffer_summary
        ),
        FeatureSwitch(
            FeatureFlags.CLOUDFLARE_CHECK,
            R.string.feature_cloudflare_check,
            R.string.feature_cloudflare_check_summary
        ),
        FeatureSwitch(
            FeatureFlags.CLOUDFLARE_ON_OPEN,
            R.string.feature_cloudflare_on_open,
            R.string.feature_cloudflare_on_open_summary
        ),
        FeatureSwitch(
            FeatureFlags.CLOUDFLARE_AUTO_ADD,
            R.string.feature_cloudflare_auto_add,
            R.string.feature_cloudflare_auto_add_summary
        ),
        FeatureSwitch(
            FeatureFlags.POSTER_UNWATCHED,
            R.string.feature_poster_unwatched,
            R.string.feature_poster_unwatched_summary
        ),
        FeatureSwitch(
            FeatureFlags.POSTER_DOWNLOADED,
            R.string.feature_poster_downloaded,
            R.string.feature_poster_downloaded_summary
        ),
        FeatureSwitch(
            FeatureFlags.POSTER_QUALITY,
            R.string.feature_poster_quality,
            R.string.feature_poster_quality_summary
        ),
        FeatureSwitch(
            FeatureFlags.BLACKOUT,
            R.string.feature_blackout,
            R.string.feature_blackout_summary
        ),
        FeatureSwitch(
            FeatureFlags.SUBTITLE_PAIR,
            R.string.feature_subtitle_pair,
            R.string.feature_subtitle_pair_summary
        ),
        FeatureSwitch(
            FeatureFlags.NEW_EPISODES,
            R.string.feature_new_episodes,
            R.string.feature_new_episodes_summary
        ),
        FeatureSwitch(
            FeatureFlags.SERVER_FILTER,
            R.string.feature_server_filter,
            R.string.feature_server_filter_summary
        ),
        FeatureSwitch(
            FeatureFlags.CAST_BATCH,
            R.string.feature_cast_batch,
            R.string.feature_cast_batch_summary
        ),
        FeatureSwitch(
            FeatureFlags.PLAYER_NO_LABELS,
            R.string.feature_player_no_labels,
            R.string.feature_player_no_labels_summary
        ),
        FeatureSwitch(
            FeatureFlags.SOCIAL_DOWNLOAD,
            R.string.feature_social_download,
            R.string.feature_social_download_summary
        ),
        FeatureSwitch(
            FeatureFlags.DENSITY_SCALE,
            R.string.feature_density_scale,
            R.string.feature_density_scale_summary
        ),
        FeatureSwitch(
            FeatureFlags.SKIP_INTRO_CHIP,
            R.string.feature_skip_intro,
            R.string.feature_skip_intro_summary
        ),
        FeatureSwitch(
            FeatureFlags.WATCH_POINT,
            R.string.feature_watch_point,
            R.string.feature_watch_point_summary
        ),
        FeatureSwitch(
            FeatureFlags.EPISODE_SIZES,
            R.string.feature_episode_sizes,
            R.string.feature_episode_sizes_summary
        ),
        FeatureSwitch(
            FeatureFlags.DOWNLOADED_PLAYBACK,
            R.string.feature_downloaded_playback,
            R.string.feature_downloaded_playback_summary
        ),
        FeatureSwitch(
            FeatureFlags.DLNA_REMOTE,
            R.string.feature_dlna_remote,
            R.string.feature_dlna_remote_summary
        ),
        FeatureSwitch(
            FeatureFlags.UPDATES_SCREEN,
            R.string.feature_updates_screen,
            R.string.feature_updates_screen_summary
        ),
        FeatureSwitch(
            FeatureFlags.LIBRARY_DISPLAY_SHEET,
            R.string.feature_library_display_sheet,
            R.string.feature_library_display_sheet_summary
        ),
        FeatureSwitch(
            FeatureFlags.IN_APP_BROWSER,
            R.string.feature_in_app_browser,
            R.string.feature_in_app_browser_summary
        ),
    )

class SettingsFeatures : BaseFragment<FragmentFeaturesBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentFeaturesBinding::inflate)
) {
    private val switches = FEATURE_SWITCHES

    private var densityApply: Runnable? = null
    private var listView: android.widget.LinearLayout? = null
    private var densitySlider: android.widget.SeekBar? = null
    private var densityValue: TextView? = null
    private var densityReset: TextView? = null
    /** The percent waiting for the debounce to settle, so a drag writes once instead of per step. */
    private var pendingPercent: Int? = null
    /** True while the slider is being set from the stored value, so that is not read as his input. */
    private var settingSlider = false
    /** True while a finger is on the slider: a rebuild now would cancel the touch it came from. */
    private var sliderTracking = false
    /** The Cloudflare result line, kept so a solved host can be redrawn on the page it is on. */
    private var cloudflareSummary: TextView? = null
    /** The listener registered with the pass, so it can be taken off with the view. */
    private var cloudflareRowsWatcher: (() -> Unit)? = null

    /**
     * Why the pass left sites unchecked, one entry per reason with its own count.
     *
     * The reason was chosen from the first unchecked row and then printed over every unchecked
     * site, so a pass that stopped on a video and also left one site slot-held printed one row's
     * reason for all of them. Each reason now carries its own line and its own number, which is
     * also what a mixed pass needs to say plainly.
     */
    private fun reasonCounts(
        rows: List<com.lagradost.cloudstream3.network.CloudflarePass.SiteResult>
    ): List<Pair<Int, Int>> {
        val counts = LinkedHashMap<Int, Int>()
        rows.filter { !it.checked }.forEach { row ->
            val reason = when {
                row.stoppedBySwitch -> R.string.cloudflare_check_stopped
                row.stoppedByUser -> R.string.cloudflare_check_closed
                row.stoppedByPlayer -> R.string.cloudflare_check_player
                // A window that could not be built is not the slot, and a pass that spent its
                // budget is not the app going to the background.
                row.windowFailed -> R.string.cloudflare_check_window_failed
                row.ranOutOfTime -> R.string.cloudflare_check_incomplete
                row.slotHeld -> R.string.cloudflare_check_slot_held
                row.interrupted -> R.string.cloudflare_check_interrupted
                else -> R.string.cloudflare_check_incomplete
            }
            counts[reason] = (counts[reason] ?: 0) + 1
        }
        return counts.map { it.key to it.value }
    }

    /** The line above the site list, redrawn whenever a row changes. */
    private fun refreshCloudflareRows() {
        val view = cloudflareSummary ?: return
        val rows = com.lagradost.cloudstream3.network.CloudflarePass.lastResults
        if (rows.isEmpty()) return
        val notChecked = rows.count { !it.checked }
        view.text = if (notChecked == 0) {
            view.context.getString(
                R.string.cloudflare_check_done,
                rows.count { it.ok },
                rows.size
            )
        } else {
            // A pass that ran out of time is not a complete check, and the page says so instead of
            // counting the sites it never reached as if it had.
            // One line per reason, each with its own count: a mixed pass used to print a single
            // row's reason over every unchecked site.
            val reasons = reasonCounts(rows).joinToString("\n") { (reason, count) ->
                view.context.getString(reason, count)
            }
            view.context.getString(
                R.string.cloudflare_check_done,
                rows.count { it.ok },
                rows.count { it.checked }
            ) + "\n" + reasons
        }
    }

    private fun effectivePercent(): Int = DensityScale.effectivePercent(
        FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE),
        DensityScale.percent()
    )

    /**
     * The percent the app is actually drawn at.
     *
     * With the switch off that is the device's own size; with it on it is the percent the last
     * activity was really created at, which is not the stored one when an apply failed. The line
     * beside the slider is drawn from this, so the page cannot claim a scale the app is not using -
     * the stored value is what he asked for, and the two only differ when something went wrong.
     */
    private fun drawnPercent(): Int = DensityScale.effectivePercent(
        FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE),
        DensityScale.appliedPercent
    )

    /**
     * The slider and its value line, drawn from the percent the app is really at.
     *
     * With the switch off the app draws at the device's own size, so the control says 100% and
     * cannot be moved. It used to keep writing the raw percent while the app ignored it: the page
     * said 70% over an app drawn at 100, and turning the switch on later jumped to that hidden 70.
     */
    private fun refreshDensitySlider() {
        val slider = densitySlider ?: return
        val value = densityValue ?: return
        val percent = drawnPercent()
        settingSlider = true
        slider.isEnabled = FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE)
        // The way back to normal is only a control while there is a scale to come back from, and a
        // disabled control that keeps its accent colour and full alpha still reads as tappable.
        val enabled = FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE)
        densityReset?.isEnabled = enabled
        densityReset?.alpha = if (enabled) 1f else 0.4f
        slider.progress = percent - DensityScale.MIN_PERCENT
        settingSlider = false
        val line = getString(R.string.feature_density_scale_value, percent)
        value.text = line
        slider.contentDescription = line
    }

    /**
     * Applies a new display size once the change has settled.
     *
     * The density is read when an activity is created, so the screen is rebuilt. Every change
     * schedules it, including a D-pad or keyboard step: AOSP's AbsSeekBar delivers those through
     * setProgressInternal with fromUser true and never follows with a stop-tracking callback, so
     * applying only on let-go left the number moved and the screen unchanged on a remote. What
     * keeps a drag from rebuilding mid-gesture is the debounce, not a fromUser test: the timer is
     * restarted by every step, and 400ms of quiet is what rebuilds.
     */
    private fun scheduleDensityApply(percent: Int? = null) {
        if (percent != null) pendingPercent = percent
        val view = view ?: return
        densityApply?.let { view.removeCallbacks(it) }
        densityApply = densityApplyTask
        view.postDelayed(densityApplyTask, 400)
    }

    /**
     * Applies the settled scale, once nothing is still moving.
     *
     * A finger held still on the slider is not a settled change: the timer used to fire 400ms into
     * a pause and rebuild the screen under it, which cancelled the touch. While tracking it waits
     * instead, and the lift applies it. A D-pad or keyboard step has no tracking at all, so the
     * debounce is all that paces those.
     */
    private val densityApplyTask: Runnable = object : Runnable {
        override fun run() {
            if (sliderTracking) {
                val waiting = view
                if (waiting != null) {
                    densityApply = this
                    waiting.postDelayed(this, 400)
                }
                return
            }
            densityApply = null
            // Written once the change has settled, not once per step of a drag.
            pendingPercent?.let { DensityScale.setPercent(it) }
            pendingPercent = null
            val wanted = effectivePercent()
            // Compared against the density the app was really created at, not against the
            // preference: an apply that failed leaves this where it was, so the next visit tries
            // again.
            if (wanted == DensityScale.appliedPercent) return
            val activity = context as? android.app.Activity
            if (activity == null) {
                // Nothing to rebuild: a saved offset with no rebuild behind it would move the next
                // visit to a row he was never on.
                restoreScrollDp = -1f
                return
            }
            // The offset is kept in dp, not in pixels: at the old density a pixel offset points at
            // a different row after the rebuild, and going up it clamps past the end of the list.
            val density = resources.displayMetrics.density
            // The list lives in a NestedScrollView, which is a FrameLayout and not a ScrollView:
            // asking for android.widget.ScrollView here always answered 0, so the offset that was
            // meant to be remembered was always the top of the page.
            val scroll = (listView?.parent
                as? androidx.core.widget.NestedScrollView)?.scrollY ?: 0
            restoreScrollDp = if (density > 0f) scroll / density else 0f
            rememberFocusedControl()
            runCatching { activity.recreate() }.onFailure {
                // A recreate that did not happen leaves the app at the old scale, and the offset
                // with it. The value line is put back too: it was written from the gesture, so a
                // failed rebuild left it saying the new percent over the old scale.
                restoreScrollDp = -1f
                pendingFocusId = 0
                refreshDensitySlider()
            }
        }
    }

    /** Which of the two built-in controls had focus, so a rebuilt screen can give it back. */
    private fun rememberFocusedControl() {
        val slider = densitySlider
        val reset = densityReset
        pendingFocusId = when {
            slider != null && slider.isFocused -> R.id.feature_density_slider
            reset != null && reset.isFocused -> R.id.feature_density_reset
            else -> 0
        }
    }

    override fun onDestroyView() {
        // The pass outlives this screen: a listener left on it would redraw a view that is gone.
        cloudflareRowsWatcher?.let {
            com.lagradost.cloudstream3.network.CloudflarePass.unwatchRows(it)
        }
        cloudflareRowsWatcher = null
        cloudflareSummary = null
        // A timer left behind would recreate an activity that is already gone and keep the saved
        // offset for a screen he has left.
        densityApply?.let { view?.removeCallbacks(it) }
        densityApply = null
        densitySlider = null
        densityValue = null
        densityReset = null
        super.onDestroyView()
    }

    companion object {
        /** Where the features list was when the screen was rebuilt, in dp. */
        private var restoreScrollDp = -1f
        /** The built-in control that had focus when the screen was rebuilt, or 0. */
        private var pendingFocusId = 0
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR)
        )
    }

    override fun onBindingCreated(binding: FragmentFeaturesBinding) {
        setUpToolbar(R.string.settings_features_title)
        setToolBarScrollFlags()

        val ctx = context ?: return
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        listView = binding.featuresList
        // A rebuild for a new display size comes back here: put him back where he was, because
        // the slider sits under every switch on the page.
        if (restoreScrollDp >= 0f) {
            val dp = restoreScrollDp
            restoreScrollDp = -1f
            val scrollView = binding.featuresList.parent
                as? androidx.core.widget.NestedScrollView
            if (scrollView != null) {
                // After layout, not before it: a post from onViewCreated runs before the first
                // traversal, when the child still has height 0, and scrollTo clamps to zero.
                scrollView.addOnLayoutChangeListener(
                    object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View,
                            left: Int,
                            top: Int,
                            right: Int,
                            bottom: Int,
                            oldLeft: Int,
                            oldTop: Int,
                            oldRight: Int,
                            oldBottom: Int,
                        ) {
                            v.removeOnLayoutChangeListener(this)
                            val y = (dp * resources.displayMetrics.density).toInt()
                            // The toolbar follows the list, and a bare scrollTo does not move it:
                            // the offset is sent through the nested scrolling the app bar's
                            // behavior listens to, so it ends where that offset puts it. Expanding
                            // or collapsing it by a boolean was all or nothing, and any offset at
                            // all collapsed it fully.
                            val appBar = view?.findViewById<com.google.android.material.appbar.MaterialToolbar>(
                                R.id.settings_toolbar
                            )?.parent as? com.google.android.material.appbar.AppBarLayout
                            val behavior = (appBar?.layoutParams
                                as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams)
                                ?.behavior as? com.google.android.material.appbar.AppBarLayout.Behavior
                            if (appBar != null && behavior != null && y > 0) {
                                // The offset the list is being put at, applied through the behavior
                                // that owns the app bar: setExpanded was all or nothing, so any
                                // offset at all collapsed the toolbar fully and the list landed a
                                // toolbar height away from the row he was on.
                                behavior.setTopAndBottomOffset(-minOf(y, appBar.totalScrollRange))
                            }
                            scrollView.scrollTo(0, y)
                        }
                    }
                )
            }
        }

        switches.forEach { entry ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, pad, 0, pad)
            }

            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            texts.addView(TextView(ctx).apply {
                setText(entry.title)
                textSize = 16f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
            })

            texts.addView(TextView(ctx).apply {
                setText(entry.summary)
                textSize = 12f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                alpha = 0.7f
            })

            row.addView(texts)

            val toggle = SwitchCompat(ctx).apply {
                isChecked = FeatureFlags.isOn(entry.key)
                setOnCheckedChangeListener { _, checked ->
                    FeatureFlags.set(entry.key, checked)
                    // The display size is the one switch whose effect is on the screen he is
                    // looking at, so it is applied here instead of waiting for a restart.
                    if (entry.key == FeatureFlags.DENSITY_SCALE) {
                        // A drag that has not settled must not write its value back over the
                        // switch, and the switch itself writes nothing: it only applies the percent
                        // that is already stored, or the device's own size when it is turned off -
                        // his scale is kept, so turning it back on returns to it.
                        pendingPercent = null
                        refreshDensitySlider()
                        scheduleDensityApply()
                    }
                }
            }
            row.addView(toggle)
            // The whole row is the switch: a tap on the name used to do nothing at all.
            row.setOnClickListener { toggle.isChecked = !toggle.isChecked }

            binding.featuresList.addView(row)
        }

        // The display-size slider. The switch row above already names it, so this is the value,
        // the slider and the way back - not a second heading.
        binding.featuresList.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, pad)
            val value = TextView(ctx).apply {
                textSize = 12f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                alpha = 0.7f
                text = getString(R.string.feature_density_scale_value, effectivePercent())
            }
            addView(value)
            densityValue = value
            val slider = android.widget.SeekBar(ctx).apply {
                // An id, so a screen rebuilt for a new scale can put focus back on the control he
                // was stepping: without one, every settled step on a remote dropped him off it.
                id = R.id.feature_density_slider
                max = DensityScale.MAX_PERCENT - DensityScale.MIN_PERCENT
                progress = effectivePercent() - DensityScale.MIN_PERCENT
                // TalkBack reads the slider and its value together instead of an unnamed control.
                contentDescription = getString(
                    R.string.feature_density_scale_value,
                    effectivePercent()
                )
                setOnSeekBarChangeListener(object :
                    android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        bar: android.widget.SeekBar?,
                        progress: Int,
                        fromUser: Boolean
                    ) {
                        // Setting the slider from the stored value must not read as his input.
                        if (settingSlider) return
                        val percent = DensityScale.MIN_PERCENT + progress
                        val line = getString(R.string.feature_density_scale_value, percent)
                        value.text = line
                        bar?.contentDescription = line
                        // The number follows the finger, and the change is remembered on every
                        // step. A remote or keyboard step never gets a stop-tracking callback, so
                        // those schedule the apply themselves and the debounce paces them; a
                        // finger's steps wait for the lift.
                        if (sliderTracking) pendingPercent = percent
                        else scheduleDensityApply(percent)
                    }

                    override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {
                        sliderTracking = true
                    }

                    override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {
                        sliderTracking = false
                        scheduleDensityApply()
                    }
                })
            }
            addView(slider)
            densitySlider = slider
            addView(TextView(ctx).apply {
                setText(R.string.feature_density_scale_hint)
                textSize = 12f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                alpha = 0.7f
            })
            // A real control, not a caption: a full-height row with a ripple, because the way back
            // to normal has to be easy to hit even while the app is drawn small.
            val resetRow = TextView(ctx).apply {
                id = R.id.feature_density_reset
                setText(R.string.feature_density_scale_reset)
                textSize = 14f
                // The theme's accent, which lives in the appcompat library rather than in this
                // module's R (non-transitive R classes), with the brand blue if a theme has none.
                setTextColor(
                    ctx.colorFromAttribute(androidx.appcompat.R.attr.colorAccent)
                        .takeIf { it != 0 }
                        ?: androidx.core.content.ContextCompat.getColor(ctx, R.color.colorAccent)
                )
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
                minHeight = (48 * density).toInt()
                isClickable = true
                isFocusable = true
                // A real ripple, not the platform list selector: on the dark theme that was a flat
                // grey highlight on a row that is the way back to normal.
                val ripple = android.util.TypedValue()
                ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                if (ripple.resourceId != 0) setBackgroundResource(ripple.resourceId)
                setOnClickListener {
                    // With the switch off there is nothing to reset and nothing to write: a tap
                    // here used to store 100 over the percent he had kept, so turning the display
                    // size back on landed at 100 instead of the scale he chose.
                    if (!FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE)) return@setOnClickListener
                    // The percent is passed with the schedule, so a drag that has not settled yet
                    // cannot write its own value back over the reset.
                    scheduleDensityApply(DensityScale.DEFAULT_PERCENT)
                    refreshDensitySlider()
                }
            }
            addView(resetRow)
            densityReset = resetRow
        })

        // After both controls exist: called from inside the slider's block it ran while densityReset
        // was still null, so the row it had just built kept the enabled look and swallowed the tap
        // until something else toggled the switch.
        refreshDensitySlider()

        // A rebuilt screen gives focus back to the control it was on.
        if (pendingFocusId != 0) {
            val id = pendingFocusId
            pendingFocusId = 0
            view?.findViewById<View>(id)?.requestFocus()
        }

        // What the last check found, so the switch is not the only thing he can see.
        if (com.lagradost.cloudstream3.network.CloudflarePass.lastResults.isNotEmpty()) {
            binding.featuresList.addView(TextView(ctx).apply {
                cloudflareSummary = this
                textSize = 12f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                alpha = 0.7f
                setPadding(0, pad, 0, pad)
            })
            // A host he solves by hand after the pass gave up on it is redrawn here, so the line
            // stops counting it as failed while he is still on the screen.
            cloudflareRowsWatcher = { view?.post { refreshCloudflareRows() } }
            cloudflareRowsWatcher?.let {
                com.lagradost.cloudstream3.network.CloudflarePass.watchRows(it)
            }
            refreshCloudflareRows()
        }

        // The per-site list: the hosts the Cloudflare work is managing, and a way to forget one.
        binding.featuresList.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, pad, 0, pad)
            addView(TextView(ctx).apply {
                setText(R.string.feature_cloudflare_sites)
                textSize = 16f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
            })
            addView(TextView(ctx).apply {
                val hosts = com.lagradost.cloudstream3.network.CloudflareHosts.managed()
                setText(
                    if (hosts.isEmpty()) getString(R.string.feature_cloudflare_sites_none)
                    else hosts.sorted().joinToString("\n")
                )
                textSize = 12f
                setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                alpha = 0.7f
            })
            // Adding a site by hand and asking for a check now: the list above could only forget.
            addView(TextView(ctx).apply {
                setText(R.string.feature_cloudflare_add_site)
                textSize = 14f
                setTextColor(ctx.colorFromAttribute(R.attr.colorPrimary))
                setPadding(0, pad, 0, pad)
                setOnClickListener {
                    val input = android.widget.EditText(ctx).apply {
                        hint = getString(R.string.feature_cloudflare_add_hint)
                        setSingleLine()
                    }
                    androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle(R.string.feature_cloudflare_add_site)
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val typed = input.text?.toString()?.trim().orEmpty()
                            val host = typed.substringAfter("://").substringBefore("/")
                                .trim().lowercase()
                            if (host.contains(".") && !host.startsWith(".")) {
                                com.lagradost.cloudstream3.network.CloudflareHosts.addManual(host)
                                (context as? android.app.Activity)?.recreate()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            })
            addView(TextView(ctx).apply {
                setText(R.string.feature_cloudflare_refresh)
                textSize = 14f
                setTextColor(ctx.colorFromAttribute(R.attr.colorPrimary))
                setPadding(0, pad, 0, pad)
                setOnClickListener {
                    setText(R.string.feature_cloudflare_refresh_running)
                    this@SettingsFeatures.ioSafe {
                        // force: the automatic pass already ran this launch, and he is asking for
                        // another one now.
                        val ran = try {
                            com.lagradost.cloudstream3.network.CloudflarePass.runPass({ }, force = true)
                        } catch (t: Throwable) {
                            // ioSafe swallows it, and the row would then say it is running for the
                            // life of the page with nothing to say it failed. The row answers here
                            // instead, and stays tappable for another try.
                            false
                        }
                        view?.post {
                            refreshCloudflareRows()
                            if (!ran) {
                                setText(R.string.feature_cloudflare_refresh_failed)
                                return@post
                            }
                            // The host list under the summary is built once when the page is
                            // created, so a pass that added or dropped hosts would leave the old
                            // text on screen. Rebuilding the page is what redraws it.
                            (context as? android.app.Activity)?.recreate()
                        }
                    }
                }
            })
            setOnClickListener {
                val hosts = com.lagradost.cloudstream3.network.CloudflareHosts.managed().sorted()
                if (hosts.isEmpty()) return@setOnClickListener
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(R.string.feature_cloudflare_sites)
                    .setItems(hosts.toTypedArray()) { _, which ->
                        // Forgetting a host drops its clearance and stops managing it, so the
                        // next request to it is an ordinary one again.
                        com.lagradost.cloudstream3.network.CloudflareHosts.remove(hosts[which])
                        FeatureFlags.reload()
                        (context as? android.app.Activity)?.recreate()
                    }
                    .show()
            }
        })
    }
}

/**
 * The features page is a fragment of its own, so the settings search had nothing to index for it
 * and typing "features" found nothing. These are the same entries, searchable; a result opens the
 * page, where each one is switched.
 */
object SettingsFeaturesScreen : SearchableSettings {
    @Composable
    override fun getTitleRes(): String = stringResource(R.string.settings_features_title)

    @Composable
    override fun getPreferences(): List<Preference> = persistentListOf(
        Preference.PreferenceGroup(
            title = stringResource(R.string.settings_features_title),
            preferenceItems = FEATURE_SWITCHES.map { entry ->
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(entry.title),
                    subtitle = stringResource(entry.summary),
                )
            }.toPersistentList()
        )
    )
}
