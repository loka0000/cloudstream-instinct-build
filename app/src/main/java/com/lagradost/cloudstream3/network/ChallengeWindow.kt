package com.lagradost.cloudstream3.network

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Item 43: the challenge page, in a small window of our own.
 *
 * When a site answers with a Cloudflare challenge, the app shows that site here so he can pass it
 * by hand. It is deliberately small — a third of the screen, draggable up if he wants more — and it
 * is not a browser he has to leave the app for. The cookies it leaves are the app's own, so the
 * site works afterwards without a second visit.
 */
object ChallengeWindow {
    fun show(context: Context, url: String, title: String? = null) {
        // One window at a time, the same slot the challenge panel takes.
        if (!ChallengePanel.takeWindowSlot()) return
        // One ticket for one release: the sheet's dismiss listener and a screen going away must not
        // both give the slot back, which left the semaphore with two permits and let two windows
        // stack.
        val giveBack = ChallengePanel.windowSlotTicket()
        var web: WebView? = null
        var sheetShown = false
        try {
            val created = WebView(context)
            web = created
            created.settings.javaScriptEnabled = true
            created.settings.domStorageEnabled = true
            created.settings.userAgentString =
                WebViewResolver.webViewUserAgent ?: created.settings.userAgentString
            created.webViewClient = WebViewClient()
            created.loadUrl(url)

            val sheet = BottomSheetDialog(context)
            title?.let { sheet.setTitle(it) }
            // K5: a handle he can see and pull, so the window does not look stuck at a third of the
            // screen with the WebView swallowing every drag.
            val density = context.resources.displayMetrics.density
            val handle = android.view.View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 2 * density
                    setColor(0x66888888)
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    (40 * density).toInt(),
                    (4 * density).toInt()
                ).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    topMargin = (8 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                }
                setOnClickListener {
                    sheet.behavior.state =
                        if (sheet.behavior.state == BottomSheetBehavior.STATE_EXPANDED)
                            BottomSheetBehavior.STATE_COLLAPSED
                        else BottomSheetBehavior.STATE_EXPANDED
                }
            }
            val column = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(handle)
                addView(
                    created,
                    android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    )
                )
            }
            sheet.setContentView(column)
            sheet.behavior.peekHeight =
                (context.resources.displayMetrics.heightPixels * 0.35).toInt()
            sheet.behavior.skipCollapsed = false
            sheet.behavior.state = BottomSheetBehavior.STATE_COLLAPSED
            sheet.setOnDismissListener {
                // What the challenge left behind is what makes the site work; it lives in the cookie
                // store the app's requests already read, so nothing else has to be kept.
                runCatching { CookieManager.getInstance().flush() }
                runCatching { created.destroy() }
                giveBack.run()
            }
            sheet.show()
            // If the screen goes away with the sheet still up - he opens the alerts browser from
            // here and then leaves - the dismiss listener never runs, and the slot used to be held
            // for the rest of the process.
            sheet.window?.decorView?.addOnAttachStateChangeListener(
                object : android.view.View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: android.view.View) = Unit
                    override fun onViewDetachedFromWindow(v: android.view.View) {
                        runCatching { sheet.dismiss() }
                        giveBack.run()
                    }
                }
            )
            sheetShown = true
        } catch (t: Throwable) {
            // A sheet that never appeared must give the one-window slot back, and a WebView that
            // could not be built must not crash the app from the button that asked for it: the
            // panel path swallows the same failure.
            web?.let { runCatching { it.destroy() } }
            com.lagradost.cloudstream3.mvvm.logError(t)
        } finally {
            // Anything that threw between taking the slot and the sheet owning it - a WebView
            // that could not be built, a handle, a title - gives the slot back here instead of
            // keeping it for the life of the process.
            if (!sheetShown) giveBack.run()
        }
    }
}
