package com.lagradost.cloudstream3.utils

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

/**
 * The whole app, smaller or bigger, the way Android's own Display size does it.
 *
 * This is a density override, not a zoom of one view: text, buttons, spacing and the player's
 * controls all scale together, because every dimension in the app is computed from the density.
 * It is applied to each activity's own configuration, so dialogs - which are created from the
 * activity's context - inherit it too.
 *
 * The range stays close to the device's own size on purpose: he asked for a smaller app, not for a
 * different one, and 100% is one press away in Settings -> Features.
 */
object DensityScale {
    private const val FOLDER = "density_scale"
    private const val KEY = "percent"

    /** The smallest and largest scale offered, in percent of the device's own density. */
    const val MIN_PERCENT = 70
    const val MAX_PERCENT = 120
    const val DEFAULT_PERCENT = 100

    /** Pure: a percent clamped to the range the slider offers. */
    fun clampPercent(percent: Int): Int = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    /** The scale he picked, clamped to the range the slider offers. */
    fun percent(): Int = clampPercent(getKey<Int>(FOLDER, KEY) ?: DEFAULT_PERCENT)

    /**
     * Pure: the percent the app actually draws at. With the switch off nothing is scaled, so the
     * page and the app both mean the device's own size.
     */
    fun effectivePercent(enabled: Boolean, stored: Int): Int =
        if (enabled) clampPercent(stored) else DEFAULT_PERCENT

    fun setPercent(percent: Int) {
        setKey(FOLDER, KEY, clampPercent(percent))
    }

    /** Pure: the density to draw at, from a base density and a percent. 0 when there is no base. */
    fun scaledDpi(baseDpi: Int, percent: Int): Int {
        if (baseDpi <= 0) return 0
        return (baseDpi.toLong() * clampPercent(percent) / 100L).toInt().coerceAtLeast(72)
    }

    /**
     * Applies the scale to an activity, in the configuration it is created with.
     *
     * Called from attachBaseContext before super and before anything reads the activity's
     * resources, because applyOverrideConfiguration is only accepted until then. The framework
     * keeps the override and applies it again on every configuration change, which is what makes a
     * rotation, a dark-mode switch or the picture-in-picture window keep the scale without the
     * activity being rebuilt at all.
     *
     * It used to be a wrapped context from createConfigurationContext, which the framework does not
     * re-apply: that is why there was a reapplyIfNeeded that compared the drawn density against
     * the device's stable density and called recreate. Two different baselines meant it fired on
     * every configuration change for anyone whose phone display size was not the factory one, and
     * at 70% it tore the player down on a rotation.
     */
    fun applyOverride(activity: Activity, base: Context) {
        if (!FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE)) {
            appliedPercent = DEFAULT_PERCENT
            return
        }
        val percent = percent()
        if (percent == DEFAULT_PERCENT) {
            appliedPercent = DEFAULT_PERCENT
            return
        }
        val dpi = scaledDpi(base.resources.configuration.densityDpi, percent)
        if (dpi <= 0) return
        // A delta, not a snapshot of the whole configuration. The framework merges the override
        // over the live configuration on every change and copies every field the override defines,
        // so an override that carried orientation, uiMode or the width froze those fields for the
        // life of the activity: in MainActivity and DownloadedPlayerActivity, which handle those
        // changes themselves and are never recreated, the rotate button only ever worked one way
        // and the app stopped following the phone's light and dark switch.
        val config = Configuration()
        config.densityDpi = dpi
        runCatching { activity.applyOverrideConfiguration(config) }
            .onSuccess { appliedPercent = percent }
            .onFailure {
                // Left at the old value on purpose: the page reads this, so a failed apply shows
                // as the scale the app is really drawn at rather than as the one it asked for.
                logError(it)
            }
    }

    /**
     * The percent the last activity was actually created at.
     *
     * Read by the settings page instead of the stored preference, so a page can never claim a
     * scale the app is not drawn at: an apply that failed leaves this where it was and the next
     * visit tries again.
     */
    @Volatile
    var appliedPercent: Int = DEFAULT_PERCENT
        private set

    /**
     * The density the app draws at, for the dp conversions that have no context of their own.
     *
     * With the switch off or at 100% this is the device's own density, untouched.
     */
    fun scaledDensity(): Float {
        val device = android.content.res.Resources.getSystem().displayMetrics.density
        if (device <= 0f) return 1f
        val percent = runCatching {
            effectivePercent(FeatureFlags.isOn(FeatureFlags.DENSITY_SCALE), percent())
        }.getOrDefault(DEFAULT_PERCENT)
        if (percent == DEFAULT_PERCENT) return device
        return device * percent / 100f
    }
}
