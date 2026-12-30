package com.lagradost.cloudstream3.ui.social

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.social.SocialDownloader
import com.lagradost.cloudstream3.utils.social.SocialDownloadTask
import coil3.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * The popup he asked for when a link is shared into the app from another app.
 *
 * Sharing used to land on the social download screen, a whole page for one link. He wanted a popup:
 * the video, and the qualities with their sizes beside each, picked from the same place he shared
 * the link from. Nothing here duplicates the downloader - it is the same [SocialDownloader.info]
 * and [SocialDownloader.download] the screen uses, so a link that works there works here.
 */
internal object ShareDownloadPopup {
    /** The popup that is up right now, so a second share cannot stack another one on it. */
    private var current: java.lang.ref.WeakReference<AlertDialog>? = null

    /**
     * Shows the popup for [url]. Does nothing when the activity is already gone.
     *
     * Returns whether the popup was really opened: a share refused because a download is running
     * in the popup that is up has not been dealt with, and the caller must not record it as if it
     * had been.
     */
    fun show(
        activity: Activity,
        url: String,
        closeWhenStarted: Boolean = false,
        onClosed: (() -> Unit)? = null,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val open = current?.get()
        if (open != null && open.isShowing) {
            if (SocialDownloadTask.running) {
                // Replacing the popup would cancel the download running in it without a word, so
                // this says why the new link was not opened instead of dropping it silently.
                android.widget.Toast.makeText(
                    activity,
                    R.string.social_share_after_download,
                    android.widget.Toast.LENGTH_LONG
                ).show()
                return false
            }
            // Nothing running: the new share replaces the old popup rather than being swallowed
            // behind a stale one that belongs to a link he has already moved on from.
            runCatching { open.dismiss() }
        }
        val ctx: Context = activity
        val density = ctx.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val gap = (12 * density).toInt()

        val poster = ImageView(ctx).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (150 * density).toInt()
            )
        }
        val title = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, gap, 0, 0)
        }
        val notice = TextView(ctx).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            visibility = View.GONE
            setPadding(0, gap, 0, 0)
        }
        val status = TextView(ctx).apply {
            textSize = 14f
            alpha = 0.8f
            setPadding(0, gap / 2, 0, 0)
        }
        val rows = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, gap / 2, 0, 0)
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(poster)
            addView(title)
            // Its own line, above the status one: the status line belongs to whatever transfer is
            // running and is repainted on every progress tick, so a sentence written there lived a
            // fraction of a second - and the sheet then read as if it were about the link he had
            // just shared, while its Cancel killed the other download.
            addView(notice)
            addView(status)
            addView(rows)
        }
        // Many formats on a landscape phone used to put the lower rows outside the dialog, where
        // they could not be tapped at all.
        val scroller = ScrollView(ctx).apply { addView(root) }

        // Declared before the dialog: Cancel reads it, and a local declared after the builder is
        // not in scope inside its lambda.
        // The transfer this sheet started, so it draws that one and not a later or earlier one.
        var taskId: Long? = null

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.social_download_title)
            .setView(scroller)
            // The one thing that stops a transfer. Dismissing the sheet any other way does not,
            // and neither does a Cancel pressed on a sheet that started nothing: the id is this
            // sheet's own, so a second sheet cannot kill the transfer the first one began.
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                taskId?.let { SocialDownloadTask.cancel(it) }
            }
            .create()

        // Only the link lookup belongs to this sheet. The download itself lives in
        // SocialDownloadTask, so closing the popup no longer stops it.
        var job: Job? = null
        var stateWatch: Job? = null
        // The popup belongs to this screen: swiped away with the task, it used to stay showing and
        // wedge every later share in the process, because the guard saw a dialog that was still
        // "showing" and returned for ever.
        val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                runCatching { dialog.dismiss() }
            }
        }
        lifecycle?.addObserver(observer)
        // A popup that is gone must not keep resolving into a dead view, so the lookup goes. The
        // download does not: his ruling is that back, a tap outside, or leaving the app lets it run
        // to the end, and only Cancel stops it.
        dialog.setOnDismissListener {
            job?.cancel()
            stateWatch?.cancel()
            lifecycle?.removeObserver(observer)
            if (current?.get() === dialog) current = null
            // The window that hosted this sheet closes with it, which is what puts him back in the
            // app he shared from.
            runCatching { onClosed?.invoke() }
        }
        current = java.lang.ref.WeakReference(dialog)
        dialog.show()

        // What the download is doing, drawn from the app-owned task rather than from a job this
        // sheet holds. Cancelled with the activity: the download is not.
        stateWatch = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope?.launch {
            SocialDownloadTask.state.collect { st ->
                // A sheet that opens while a transfer is already running attaches to it: before
                // this it showed the quality list and nothing else, so a transfer he could not see
                // had no progress anywhere and no way back to it.
                if (taskId == null && st.running) {
                    taskId = st.id
                    dialog.setCanceledOnTouchOutside(false)
                }
                val mine = taskId ?: return@collect
                if (st.id != mine) return@collect
                if (activity.isFinishing || activity.isDestroyed) return@collect
                // The transfer this sheet attached to is over: the notice that said one was
                // running, and the button that said it would stop it, are no longer true. The
                // sheet is about that transfer, so both go with it.
                if (!st.running && notice.isVisible) {
                    notice.isVisible = false
                    runCatching {
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text =
                            ctx.getString(android.R.string.cancel)
                    }
                }
                when {
                    st.running -> status.text = ctx.getString(
                        R.string.social_downloading_percent,
                        st.percent
                    )
                    st.fileName != null -> {
                        status.text = ctx.getString(
                            R.string.social_done,
                            st.fileName,
                            SocialDownloader.sizeText(st.sizeBytes)
                        ) + if (st.notified) "" else "\n" + ctx.getString(
                            R.string.social_notify_off
                        )
                        dialog.setCanceledOnTouchOutside(true)
                        // Give the line a frame before the popup goes, and longer when nothing could
                        // be posted: that second line is a full sentence.
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            if (!SocialDownloadTask.running) runCatching { dialog.dismiss() }
                        }, if (st.notified) 1200L else 5000L)
                    }
                    st.error != null -> {
                        status.text = st.error
                        dialog.setCanceledOnTouchOutside(true)
                    }
                    // Cancelled: running false with no file and no error. No branch matched, so the
                    // sheet kept showing the last percentage and could not even be dismissed by
                    // tapping outside, because that had been switched off for the transfer.
                    else -> {
                        status.text = ctx.getString(R.string.social_cancelled)
                        dialog.setCanceledOnTouchOutside(true)
                    }
                }
            }
        }

        // A sheet that opens while a transfer is running is about that transfer, and only that:
        // the new link is not loaded at all. Before this it adopted the running download and also
        // looked the new link up, so one sheet showed another video's title and qualities over a
        // progress line, and its Cancel killed a download it had not started. The link he just
        // shared is not started, and the sheet says so.
        if (SocialDownloadTask.running) {
            val running = SocialDownloadTask.state.value
            title.text = running.title
            notice.text = ctx.getString(R.string.social_share_after_download)
            // Until the first progress tick this sheet had no line of its own, so it opened as a
            // title over an empty window: the busy line says which transfer he is looking at.
            status.text = ctx.getString(R.string.social_popup_busy)
            notice.isVisible = true
            // Cancel here stops the transfer that is already running, not the link he just shared,
            // so the button says what it does while this sheet is showing someone else's transfer.
            runCatching {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text =
                    ctx.getString(R.string.social_stop_download)
            }
            return true
        }
        status.text = ctx.getString(R.string.social_fetching)
        job = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope?.launch fetch@{
            try {
                val video = SocialDownloader.info(ctx, url)
                if (activity.isFinishing || activity.isDestroyed) return@fetch
                // A transfer is already running and this sheet adopted it: loading the new link's
                // name and qualities above it made one sheet describe two downloads, and a tap on
                // one of those qualities could only answer that another download was running. The
                // link is kept instead and loaded when that transfer ends, with the sheet saying so
                // rather than opening on a progress line for a download he cannot identify.
                title.text = video.title
                video.thumbnail?.let { link ->
                    poster.isVisible = true
                    poster.load(link)
                }
                if (video.qualities.isEmpty()) {
                    status.text = ctx.getString(R.string.social_no_qualities)
                    return@fetch
                }
                status.text = ""
                val rowPad = (12 * density).toInt()
                video.qualities.forEach { quality ->
                    val size = SocialDownloader.sizeText(quality.bytes)
                    // The tilde belongs to an estimate, never to "size unknown": a Facebook HLS
                    // format carries no size, and "~size unknown" is not a number.
                    val shown = when {
                        size.isBlank() -> ctx.getString(R.string.social_size_unknown)
                        quality.approximate -> "~$size"
                        else -> size
                    }
                    val label = "${quality.label}  ·  $shown"
                    rows.addView(TextView(ctx).apply {
                        text = label
                        textSize = 15f
                        setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                        setPadding(0, rowPad, 0, rowPad)
                        isClickable = true
                        setOnClickListener {
                            // The rows stay: clearing them meant one failed download left a popup
                            // with no quality to retry and nothing but Cancel.
                            if (SocialDownloadTask.running) {
                                status.text = ctx.getString(R.string.social_other_download_running)
                                return@setOnClickListener
                            }
                            status.text = ctx.getString(R.string.social_downloading)
                            // A tap outside a popup with a download running used to cancel it. The
                            // download no longer belongs to the sheet, so this is only about not
                            // closing the window he is watching.
                            dialog.setCanceledOnTouchOutside(false)
                            val started = SocialDownloadTask.start(ctx, video, quality)
                            taskId = started
                            if (started == null) {
                                // A refused start is not "another download is running": the task
                                // has said what happened, and the sheet says it too.
                                val failed = SocialDownloadTask.state.value.error
                                status.text = failed ?: ctx.getString(
                                    R.string.social_other_download_running
                                )
                                dialog.setCanceledOnTouchOutside(true)
                            } else if (closeWhenStarted) {
                                // Shared from another app: once the transfer is running the sheet
                                // has nothing left to do here. It goes, and with it the window it
                                // sits in, so he is back in that app with the progress in the
                                // notification shade. The transfer is on a foreground service and
                                // does not depend on either of them.
                                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                    runCatching { dialog.dismiss() }
                                }, 700L)
                            }
                        }
                    })
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) return@fetch
                logError(t)
                if (activity.isFinishing || activity.isDestroyed) return@fetch
                // The extractor names the site it could not handle; show that, not a blank failure.
                val reason = t.message?.trim()?.takeIf { it.isNotEmpty() }
                status.text = reason ?: ctx.getString(R.string.social_failed)
            }
        }
        return true
    }
}
