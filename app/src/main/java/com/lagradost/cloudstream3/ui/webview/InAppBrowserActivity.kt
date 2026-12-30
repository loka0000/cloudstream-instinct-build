package com.lagradost.cloudstream3.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.R

/**
 * The app's own browser: a page opens here instead of leaving for another app.
 *
 * Ported from the Aniyomi screen he asked for - the page inside the app, its own back, its own
 * share, and leaving for a real browser only when he asks for it from here.
 *
 * The cookies are the app's own store, the same one the Cloudflare window and the download's
 * sign-in use, so a site he signs in to here is signed in for the rest of the app.
 */
class InAppBrowserActivity : AppCompatActivity() {

    private var webView: WebView? = null

    /**
     * The display-size slider is applied here too, before anything reads this activity's
     * resources: at 70% the browser used to draw at the device's own size while the rest of the
     * app was smaller, so the page he opened did not look like the app that opened it.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        com.lagradost.cloudstream3.utils.DensityScale.applyOverride(this, newBase)
        super.attachBaseContext(newBase)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_in_app_browser)

        val url = intent?.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }

        findViewById<TextView>(R.id.browser_title).text = title.ifBlank { url }
        findViewById<ImageButton>(R.id.browser_back).setOnClickListener { goBack() }
        findViewById<ImageButton>(R.id.browser_close).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.browser_share).setOnClickListener {
            val current = webView?.url ?: url
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, current)
            }
            runCatching { startActivity(Intent.createChooser(share, getString(R.string.browser_share))) }
        }
        findViewById<ImageButton>(R.id.browser_external).setOnClickListener {
            val current = webView?.url ?: url
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(current))) }
        }

        val progress = findViewById<ProgressBar>(R.id.browser_progress)
        val view = WebView(this)
        findViewById<android.widget.FrameLayout>(R.id.browser_container).addView(
            view,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        webView = view

        CookieManager.getInstance().setAcceptCookie(true)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.loadWithOverviewMode = true
        view.settings.useWideViewPort = true
        view.webViewClient = WebViewClient()
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(webView: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
        // Back inside the page goes back inside the page; only the first page leaves the screen.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        view.loadUrl(url)
    }

    private fun goBack() {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else finish()
    }

    override fun onDestroy() {
        webView?.let {
            it.stopLoading()
            it.destroy()
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"

        /** Opens [url] in the app's own browser. */
        fun open(context: Context, url: String, title: String? = null) {
            if (url.isBlank()) return
            val intent = Intent(context, InAppBrowserActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title.orEmpty())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}
