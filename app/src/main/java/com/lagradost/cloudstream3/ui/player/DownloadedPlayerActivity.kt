package com.lagradost.cloudstream3.ui.player

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playLink
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playUri
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.UIHelper.enableEdgeToEdgeCompat

class DownloadedPlayerActivity : AppCompatActivity() {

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

    companion object {
        const val TAG = "DownloadedPlayerActivity"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        CommonActivity.dispatchKeyEvent(this, event) ?: super.dispatchKeyEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        CommonActivity.onKeyDown(this, keyCode, event) ?: super.onKeyDown(keyCode, event)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        CommonActivity.onUserLeaveHint(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Ignore same intent so the player doesnt totally
        // reload if you are playing the same thing.
        if (isSameIntent(intent)) return
        setIntent(intent)
        Log.i(TAG, "onNewIntent")
        handleIntent(intent)
    }

    private fun isSameIntent(newIntent: Intent): Boolean {
        val old = intent ?: return false
        // Compare URIs first
        val oldUri = old.data ?: old.clipData?.getItemAt(0)?.uri
        val newUri = newIntent.data ?: newIntent.clipData?.getItemAt(0)?.uri
        if (oldUri != null && oldUri == newUri) return true
        // Fall back to comparing EXTRA_TEXT links
        val oldText = safe { old.getStringExtra(Intent.EXTRA_TEXT) }
        val newText = safe { newIntent.getStringExtra(Intent.EXTRA_TEXT) }
        return oldText != null && oldText == newText
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CommonActivity.loadThemes(this)
        CommonActivity.init(this)
        enableEdgeToEdgeCompat()
        setContentView(R.layout.empty_layout)
        Log.i(TAG, "onCreate")
        handleIntent(intent)

        /**
         * Use moveTaskToBack instead of finish() so there is always exactly one task
         * entry in recents, always reflecting the current file.
         *
         * finish() destroys the Activity but may leave the task in recents. Each new file
         * open can create a new task entry, so recents accumulates stale entries for old
         * files. The user then taps a stale entry and gets the wrong file.
         *
         * moveTaskToBack keeps the Activity alive in the background. There is only ever
         * one task entry in recents. New files opened from the file manager arrive via
         * onNewIntent on the live instance, updating the player immediately. The single
         * recents entry always reflects the current state, ensuring we load the
         * correct file.
         */
        attachBackPressedCallback("DownloadedPlayerActivity") { moveTaskToBack(true) }
    }

    private fun handleIntent(intent: Intent) {
        val data = intent.data
        // A caller that knows the id the file's records live under passes it, because the file
        // name cannot tell the player which downloaded item this is.
        val knownId = intent.getIntExtra(OfflinePlaybackHelper.EPISODE_ID_EXTRA, -1)
            .takeIf { it != -1 }
        val knownParentId = intent.getIntExtra(OfflinePlaybackHelper.EPISODE_PARENT_ID_EXTRA, -1)
            .takeIf { it != -1 }
        // A folder opened from its own page arrives as a list, so the player has a next to play
        // when one video ends instead of stopping at the file it was given.
        val folder = intent.getStringArrayExtra(OfflinePlaybackHelper.FILES_EXTRA)
        if (!folder.isNullOrEmpty()) {
            val start = intent.getIntExtra(OfflinePlaybackHelper.FILES_INDEX_EXTRA, 0)
            if (OfflinePlaybackHelper.playFiles(this, folder.toList(), start)) return
        }
        if (OfflinePlaybackHelper.playIntent(activity = this, intent = intent)) {
            return
        }

        if (
            intent.action == Intent.ACTION_SEND ||
            intent.action == Intent.ACTION_OPEN_DOCUMENT ||
            intent.action == Intent.ACTION_VIEW
        ) {
            val extraText = safe { intent.getStringExtra(Intent.EXTRA_TEXT) }
            val cd = intent.clipData
            val item = if (cd != null && cd.itemCount > 0) cd.getItemAt(0) else null
            val url = item?.text?.toString()
            // A share is often a sentence with the link in it, so the link is what is looked for;
            // the raw text is kept for the player path below.
            val shared = com.lagradost.cloudstream3.utils.social.SocialDownloader.firstUrl(url)
                ?: com.lagradost.cloudstream3.utils.social.SocialDownloader.firstUrl(extraText)
            when {
                // V3: a social link shared into the app belongs in the downloader, not the player.
                // This activity is the exported receiver for ACTION_SEND, so the link is handed on
                // to MainActivity explicitly, which is allowed inside the app and keeps
                // MainActivity itself unexported.
                shared != null &&
                        com.lagradost.cloudstream3.utils.FeatureFlags.isOn(
                            com.lagradost.cloudstream3.utils.FeatureFlags.SOCIAL_DOWNLOAD
                        ) &&
                        com.lagradost.cloudstream3.utils.social.SocialDownloader.isSupported(shared) -> {
                    val next = Intent(this, com.lagradost.cloudstream3.MainActivity::class.java).apply {
                        action = Intent.ACTION_SEND
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shared)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { startActivity(next) }
                    finishAndRemoveTask()
                }

                item?.uri != null -> playUri(this, item.uri, knownId, knownParentId)
                url != null -> playLink(this, url)
                data != null -> playUri(this, data, knownId, knownParentId)
                extraText != null -> playLink(this, extraText)
                else -> finishAndRemoveTask()
            }
        } else if (data?.scheme == "content" || data?.scheme == "file") {
            // A file inside the app's own storage opens here too; the social folder plays its
            // rows this way.
            playUri(this, data, knownId, knownParentId)
        } else finishAndRemoveTask()
    }

    override fun onResume() {
        super.onResume()
        CommonActivity.setActivityInstance(this)
    }
}
