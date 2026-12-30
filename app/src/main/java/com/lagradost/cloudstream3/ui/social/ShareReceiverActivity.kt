package com.lagradost.cloudstream3.ui.social

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.utils.FeatureFlags
import com.lagradost.cloudstream3.utils.social.SocialDownloader

/**
 * The share sheet's entry point.
 *
 * MainActivity is singleTask, so the intent a share arrives on stays the task's base intent for the
 * life of the task and is re-delivered whenever the activity is recreated. That made a share he
 * sent now look exactly like an intent the system was handing back: same action, same link, same
 * saved state. Every guard built on that content swallowed real shares - a re-share of a link he
 * had already sent, which on his phone is how he grabs a second quality, did nothing at all.
 *
 * This activity is the separator. It is created for every delivery the share sheet makes, stamps
 * the link with a nonce that has never been used before, and forwards it to MainActivity. A nonce
 * that was already consumed is a re-delivery and is ignored; a new one is a share he just sent.
 *
 * It also owns the popup. Forwarding to MainActivity brought the whole app to the front over the
 * app he was sharing from, which is the one thing a share must not do: he lost his place, and the
 * popup he asked for came up on top of the app instead of on top of what he was watching. This
 * window is transparent and draws nothing, so the popup sits over the app he shared from and that
 * app is still there behind it when the popup goes. Android has no way for a share target to show
 * anything without a window of its own - a share can only be delivered to an activity, and an
 * activity's window is what it is drawn in - so a transparent window over his app is the closest
 * thing to "the app he was in stays in front" that the platform allows. The download itself is on
 * a foreground service with its progress in the notification shade, so it keeps running after the
 * popup closes and he never has to stay in any app for it.
 */
class ShareReceiverActivity : AppCompatActivity() {
    /**
     * The display-size slider is applied here too, for the same reason it is in the browser: this
     * window is the app's own screen, and it used to open at the device's density while the app
     * behind it was scaled.
     */
    override fun attachBaseContext(newBase: android.content.Context) {
        com.lagradost.cloudstream3.utils.DensityScale.applyOverride(this, newBase)
        super.attachBaseContext(newBase)
    }

    companion object {
        /** The delivery marker: fresh for every share, remembered once it has been handled. */
        const val EXTRA_SHARE_NONCE = "social_share_nonce"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent ?: run {
            finish()
            return
        }
        // The clip first, then the extra, read the same way MainActivity reads it: a share can
        // carry its text in either, and reading only one called a clip-only share linkless.
        val clip = shared.clipData
        val clipText = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.text?.toString()
        } else {
            null
        }
        val extraText = shared.getStringExtra(Intent.EXTRA_TEXT)
        val url = SocialDownloader.firstUrl(clipText) ?: SocialDownloader.firstUrl(extraText)

        // Handled here, over the app he shared from, whenever this is a link the popup can take.
        // Everything else - the switch off, a site the downloader does not handle, a share with no
        // link in it - is forwarded to the app exactly as before, so no share is lost and each of
        // those keeps the message it already had.
        if (
            url != null &&
            FeatureFlags.isOn(FeatureFlags.SOCIAL_DOWNLOAD) &&
            SocialDownloader.isSupported(url)
        ) {
            val shown = ShareDownloadPopup.show(
                activity = this,
                url = url,
                closeWhenStarted = true,
                onClosed = { finish() }
            )
            // A popup that could not open has not dealt with the link, and the popup has already
            // said why; the window goes with it rather than sitting there empty.
            if (shown) return
            finish()
            return
        }

        forward(shared, clipText, extraText)
        finish()
    }

    /** The old way in: the app itself, for anything the popup does not handle. */
    private fun forward(shared: Intent, clipText: String?, extraText: String?) {
        val forwarded = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            // Passed on as the same extras MainActivity already understands, so the link, the
            // "no link in this share" message and the feature switch all behave as before.
            if (clipText != null) {
                clipData = android.content.ClipData.newPlainText("share", clipText)
            }
            putExtra(Intent.EXTRA_TEXT, extraText ?: clipText)
            putExtra(EXTRA_SHARE_NONCE, java.util.UUID.randomUUID().toString())
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { startActivity(forwarded) }
    }
}
