package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The display-size arithmetic, tested without an activity.
 *
 * Round three found the two baselines: the rebuild compared the wanted dpi, computed from the
 * device's stable density, against the density the app was created at, so anyone whose phone
 * display size was not the factory one got a rebuild on every configuration change. The rule is
 * now one function over a base density, and the percent in force is its own function, so both can
 * be pinned here.
 */
class DensityScaleTest {
    @Test
    fun `a percent outside the slider range is clamped to it`() {
        assertEquals(DensityScale.MIN_PERCENT, DensityScale.clampPercent(1))
        assertEquals(DensityScale.MIN_PERCENT, DensityScale.clampPercent(69))
        assertEquals(100, DensityScale.clampPercent(100))
        assertEquals(DensityScale.MAX_PERCENT, DensityScale.clampPercent(121))
        assertEquals(DensityScale.MAX_PERCENT, DensityScale.clampPercent(400))
    }

    @Test
    fun `the drawn percent is the device size when the switch is off`() {
        // The page and the app mean the same thing: off is the device's own size, not the stored
        // percent waiting to jump back.
        assertEquals(100, DensityScale.effectivePercent(enabled = false, stored = 70))
        assertEquals(100, DensityScale.effectivePercent(enabled = false, stored = 120))
        assertEquals(70, DensityScale.effectivePercent(enabled = true, stored = 70))
        assertEquals(120, DensityScale.effectivePercent(enabled = true, stored = 500))
    }

    @Test
    fun `the drawn density scales the base density it is given`() {
        assertEquals(294, DensityScale.scaledDpi(420, 70))
        assertEquals(420, DensityScale.scaledDpi(420, 100))
        assertEquals(504, DensityScale.scaledDpi(420, 120))
        // A phone that is not at the factory density: the base is what the app was created at, so
        // the two sides of the comparison can never disagree.
        assertEquals(360, DensityScale.scaledDpi(300, 120))
    }

    @Test
    fun `a density with no base has nothing to scale`() {
        assertEquals(0, DensityScale.scaledDpi(0, 100))
        assertEquals(0, DensityScale.scaledDpi(-1, 70))
    }

    @Test
    fun `a very small base never goes below the floor`() {
        // 100 dpi at 70% is 70, under the floor the app can draw at.
        assertEquals(72, DensityScale.scaledDpi(100, 70))
    }
}
