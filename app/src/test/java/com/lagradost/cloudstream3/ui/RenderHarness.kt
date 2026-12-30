package com.lagradost.cloudstream3.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File

/**
 * How every screenshot in this app is taken: the real layout, measured and drawn at phone width,
 * on the dark background the app uses. The PNGs land in app/build/reports/renders and the workflow
 * publishes them.
 */
object RenderHarness {
    private const val WIDTH = 1080
    private const val MAX_HEIGHT = 2400
    private const val BACKGROUND = 0xFF121212.toInt()

    private val outDir = File("build/reports/renders").apply { mkdirs() }

    fun render(
        root: View,
        name: String,
        full: Boolean,
        beforeDraw: (() -> Unit)? = null,
        width: Int = WIDTH,
        height: Int = MAX_HEIGHT
    ) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(
                height,
                if (full) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
            )
        )
        val laidOutHeight = if (full) height else maxOf(root.measuredHeight, 600)
        root.layout(0, 0, width, laidOutHeight)
        // Anything a picture needs after the layout has run and before it is drawn - a card whose
        // image the harness has no loader for, for instance.
        beforeDraw?.invoke()
        val bitmap = Bitmap.createBitmap(width, laidOutHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        root.draw(canvas)
        File(outDir, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        // Four of these run in one JVM and each one is a full-width bitmap; letting them pile up
        // is what a bad day for the renderer looks like.
        bitmap.recycle()
    }

    /**
     * Renders a picture, and does not fail the run when the renderer does.
     *
     * These screenshots are for looking at, not for gating a build: on byte-identical trees they
     * have failed one run and passed the next, and every such round costs a rebuild for nothing.
     * A render that does throw leaves its reason in the log and beside the missing picture, and
     * the tests that assert behaviour are the ones that decide whether the code is right.
     */
    fun attempt(name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            // The word FAILED is load-bearing: the workflow greps the build log for it, so a
            // render that throws now shows its trace in the step summary instead of only on the
            // runner. Without it a missing picture had no stated reason anywhere.
            println("FAILED render $name: ${t.stackTraceToString()}")
            runCatching { File(outDir, "$name.error.txt").writeText(t.stackTraceToString()) }
        }
    }
}
