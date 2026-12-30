package com.lagradost.cloudstream3.ui.remote

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.remote.CastResume
import com.lagradost.cloudstream3.remote.DlnaQueue
import com.lagradost.cloudstream3.remote.DlnaRemote
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.remote.dlna.DlnaDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The television list for a DLNA cast.
 *
 * The library answers with everything it found only when its search window closes, so this is a
 * real screen: it shows what has already answered, keeps looking, and says plainly when nothing
 * did instead of spinning.
 */
class DlnaDiscoveryActivity : AppCompatActivity() {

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
        private const val EXTRA_URL = "dlna_url"
        private const val EXTRA_LINK_TYPE = "dlna_link_type"
        private const val EXTRA_TITLE = "dlna_title"
        private const val EXTRA_SUBTITLE = "dlna_subtitle"
        private const val EXTRA_SUBTITLE_MIME = "dlna_subtitle_mime"
        private const val EXTRA_HEADERS = "dlna_headers"

        /** A finished download, when the episode being cast has one, so the set plays the file. */
        private const val EXTRA_LOCAL_FILE = "dlna_local_file"
        /**
         * The library's own search packet gives renderers three seconds to answer (`MX: 3`), and
         * they spread their answers across that window on purpose. On top of that the renderer
         * still has to be asked for its description XML and answer it before the library lists it,
         * which costs a second on a slow television. Five seconds covers both; the library's own
         * default is five. A shorter window cut off every television that answered late, which is
         * why discovery found nothing while other apps on the same network found it.
         */
        private const val SEARCH_ROUND_MS = 5000L

        /** A second window, because one M-SEARCH can be missed. Only when no television answered. */
        private const val SEARCH_ROUNDS = 2

        /**
         * The library lists a device only after it has fetched that device's description XML, and
         * it does that fetch on its own scope, with a five second connect and a ten second read:
         * a television that answers at the very end of a window can be added well after that
         * window's list was read. So the list is read again a few times before the search decides
         * nothing answered, rather than once and never.
         */
        private const val SETTLE_MS = 1000L

        /** How long the television gets to open the stream before it is asked to seek into it. */
        private const val RESUME_SETTLE_MS = 1500L


        /**
         * [headers] are the chosen link's own, including its Referer: the phone serves the stream
         * with them, because the television sends neither.
         */
        fun intent(
            context: Context,
            url: String,
            title: String?,
            subtitleUrl: String?,
            subtitleMime: String?,
            headers: Map<String, String>,
            localFile: String? = null,
            /** The kind of stream the source declared, so the name and type are not guessed. */
            linkType: com.lagradost.cloudstream3.utils.ExtractorLinkType? = null
        ): Intent =
            Intent(context, DlnaDiscoveryActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SUBTITLE, subtitleUrl)
                .putExtra(EXTRA_SUBTITLE_MIME, subtitleMime)
                .putExtra(EXTRA_HEADERS, HashMap(headers))
                .putExtra(EXTRA_LOCAL_FILE, localFile)
                .putExtra(EXTRA_LINK_TYPE, linkType?.name)
    }

    private val found = LinkedHashMap<String, DlnaDevice>()
    private var renderedIds: List<String> = emptyList()
    private var searchJob: Job? = null
    private var casting = false

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var list: LinearLayout
    private lateinit var retry: Button
    private lateinit var stopCast: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dlna_discovery)
        status = findViewById(R.id.dlna_discovery_status)
        progress = findViewById(R.id.dlna_discovery_progress)
        list = findViewById(R.id.dlna_discovery_list)
        retry = findViewById(R.id.dlna_discovery_retry)
        retry.setOnClickListener { startSearch() }
        stopCast = findViewById(R.id.dlna_discovery_stop)
        // The way out of a session that will not answer: end it, then search.
        stopCast.setOnClickListener {
            stopCast.isVisible = false
            retry.isVisible = false
            progress.isVisible = true
            status.setText(R.string.dlna_stopping_cast)
            lifecycleScope.launch {
                // Ending the session must not be cut in half by this screen going away.
                withContext(Dispatchers.IO + NonCancellable) { DlnaRemote.stop() }
                if (isActive) startSearch()
            }
        }
        // A line from the first frame: the screen used to be blank until the first round ended.
        status.setText(R.string.dlna_searching)
        // The engine is started inside the search, off this thread: starting it can wait on the
        // old one shutting down, and that wait must not happen while the screen is being built.
        startSearch()
    }

    override fun onDestroy() {
        searchJob?.cancel()
        // Only when this screen is actually done with: a rotation must not take the queue away
        // from a cast that is about to start, which is what next and previous run on.
        // Queued on the same single thread as restart, so the two can never interleave. Note the
        // order Android gives us: a new screen's onCreate runs before this onDestroy, so on a
        // quick reopen the restart is queued first and this release second, and it is the release
        // that lands last. That is why it only ever releases an idle engine, never a live one.
        if (isFinishing) DlnaRemote.releaseIfIdleAsync()
        super.onDestroy()
    }

    private fun startSearch() {
        searchJob?.cancel()
        found.clear()
        renderDevices()
        searchJob = lifecycleScope.launch {
            progress.isVisible = true
            retry.isVisible = false
            stopCast.isVisible = false

            // A session may have died while nothing was polling it, and the flag has no expiry:
            // ask the renderer once before refusing to search on its account.
            if (DlnaRemote.isLive()) {
                DlnaRemote.onPollingEntered()
                status.setText(R.string.dlna_checking_session)
                // The check runs uncancellable with its own deadline, so this screen going away
                // can neither cut it in half nor turn a cancellation into "nothing answered".
                val alive = DlnaRemote.checkAlive(this@DlnaDiscoveryActivity)
                if (alive != DlnaRemote.Liveness.ENDED) {
                    // Either it answered, or it did not answer in time. Both leave the session
                    // alone; the difference is only what the screen says, and the stop is offered
                    // in both cases so a wrong guess costs one tap and never an app kill.
                    status.setText(
                        if (alive == DlnaRemote.Liveness.ANSWERED) {
                            R.string.dlna_cast_running
                        } else {
                            R.string.dlna_not_answering
                        }
                    )
                    progress.isVisible = false
                    retry.isVisible = false
                    stopCast.isVisible = true
                    return@launch
                }
            }

            // A television is only found on the same network, so a search on mobile data would
            // spend twelve seconds proving nothing. Say why instead, and leave it said.
            val onLocalNetwork = withContext(Dispatchers.IO) {
                DlnaRemote.onLocalNetwork(this@DlnaDiscoveryActivity)
            }
            if (!onLocalNetwork) {
                status.setText(R.string.dlna_not_on_wifi)
                progress.isVisible = false
                retry.isVisible = true
                return@launch
            }

            status.setText(R.string.dlna_searching)
            // Starting the engine shuts the old one down with a five second wait; off this thread.
            val ready = withContext(Dispatchers.IO) {
                DlnaRemote.restart(this@DlnaDiscoveryActivity)
            }
            if (!ready) {
                // A live session is the usual reason, and saying "the search could not start"
                // there would blame the search for a cast that is working; an engine that would
                // not start is the other, and that one keeps the retry.
                if (DlnaRemote.isLive()) {
                    status.setText(R.string.dlna_cast_running)
                    progress.isVisible = false
                    retry.isVisible = false
                    // The only place left where the screen could have had no way forward.
                    stopCast.isVisible = true
                } else {
                    status.setText(R.string.dlna_search_failed)
                    progress.isVisible = false
                    retry.isVisible = true
                }
                return@launch
            }

            // One owner for the network, held across the whole sequence rather than per window:
            // the description fetch of a late answer must not fall outside it.
            var bound = false
            var failed = false
            try {
                // Taken with a plain call: there must be no suspension point between the bind and
                // the flag that says it was taken, or a cancellation landing there would leave the
                // hold behind for the life of the process. These are quick binder calls.
                bound = DlnaRemote.bindLocalNetwork()
                var round = 0
                while (isActive && round < SEARCH_ROUNDS) {
                    // The library starts its search, suspends for the window and then lists what
                    // it has; what it does on this thread is open the socket and read the list.
                    val devices = withContext(Dispatchers.IO) {
                        DlnaRemote.search(SEARCH_ROUND_MS)
                    }
                    if (devices == null) {
                        failed = true
                        break
                    }
                    devices.forEach { found[it.id] = it }
                    if (found.isNotEmpty()) status.setText(R.string.dlna_pick_device)
                    renderDevices()
                    // Both windows always run. The library's isTV is a brand check, not "this is
                    // a renderer": any Samsung, LG or Xiaomi device on the network would end the
                    // search while a TCL or Hisense television had not been asked a second time
                    // yet. The rows only appear when a window closes, so with nothing answering
                    // this screen says so after about twelve seconds rather than five.
                    round++
                }
                if (!failed) {
                    // The map is read again after the windows close, because a late answer is
                    // added to it only once its description XML has come back.
                    repeat(2) {
                        delay(SETTLE_MS)
                        val late = withContext(Dispatchers.IO) { DlnaRemote.search(0L) }
                        late?.forEach { found[it.id] = it }
                        renderDevices()
                        if (found.isNotEmpty()) status.setText(R.string.dlna_pick_device)
                    }
                }
            } finally {
                if (bound) DlnaRemote.unbindLocalNetwork()
            }
            progress.isVisible = false
            if (found.isEmpty()) {
                // The library cannot tell a socket that never opened from a network that stayed
                // silent, so this says the search did not land rather than blaming the television.
                status.setText(
                    if (failed) R.string.dlna_search_failed else R.string.dlna_nothing_found
                )
                retry.isVisible = true
            }
        }
    }

    private fun renderDevices() {
        // Rebuilding the rows for the same list flickers and drops the scroll position, and a
        // search renders after every window and every re-read, so only a changed list redraws.
        val ordered = found.values.sortedByDescending { it.isTV }
        val ids = ordered.map { it.id }
        if (ids == renderedIds) return
        renderedIds = ids
        list.removeAllViews()
        // Televisions first. The library already returns them in that order and by name inside
        // each group, and a stable sort keeps that order rather than inventing one.
        ordered.forEach { device ->
            val row = layoutInflater.inflate(R.layout.item_dlna_device, list, false) as TextView
            row.text = if (device.isTV) {
                getString(R.string.dlna_device_tv, device.name)
            } else {
                device.name
            }
            row.setOnClickListener { startCast(device) }
            list.addView(row)
        }
    }

    private fun startCast(device: DlnaDevice) {
        if (casting) return
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        // A downloaded episode is served from the file, so its link is never fetched or proxied.
        val localFile = intent.getStringExtra(EXTRA_LOCAL_FILE)
        val title = intent.getStringExtra(EXTRA_TITLE)
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE)
        val subtitleMime = intent.getStringExtra(EXTRA_SUBTITLE_MIME)
        val linkType = intent.getStringExtra(EXTRA_LINK_TYPE)?.let { name ->
            runCatching { com.lagradost.cloudstream3.utils.ExtractorLinkType.valueOf(name) }
                .getOrNull()
        }
        @Suppress("DEPRECATION")
        val headers = intent.getSerializableExtra(EXTRA_HEADERS) as? HashMap<String, String>
            ?: hashMapOf()
        if (localFile == null && !DlnaRemote.canServe(url)) {
            status.setText(R.string.dlna_link_not_castable)
            retry.isVisible = true
            return
        }
        casting = true
        progress.isVisible = true
        retry.isVisible = false
        status.setText(getString(R.string.dlna_connecting_device, device.name))
        lifecycleScope.launch {
            val ok = DlnaRemote.cast(
                device,
                url,
                title,
                subtitle,
                subtitleMime,
                headers,
                localFile,
                linkType
            )
            // The cast itself is not cancellable, but this screen is: if it went away while the
            // handshake ran, opening the remote over whatever he moved to would be wrong.
            if (!isActive) return@launch
            progress.isVisible = false
            if (ok) {
                // Resume where the television was left, by the same rule the player uses: a
                // position near either end starts over, and one past this stream's length starts
                // over too. Until the television is seen playing at that point, a smaller position
                // is not written over the resume point.
                DlnaQueue.currentEpisode()?.let { episode ->
                    delay(RESUME_SETTLE_MS)
                    val stored = runCatching { DataStoreHelper.getViewPos(episode.id) }.getOrNull()
                    val resume = CastResume.position(stored, DlnaRemote.tvDurationMs())
                    if (resume > 0L) {
                        DlnaRemote.markResumeTarget(resume)
                        val sought = withContext(Dispatchers.IO) { DlnaRemote.seekTo(resume) }
                        if (!sought) {
                            // A refused seek is said out loud, the same as the remote's buttons.
                            DlnaRemote.markResumeTarget(0L)
                            Toast.makeText(
                                this@DlnaDiscoveryActivity,
                                R.string.dlna_seek_refused,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                Toast.makeText(
                    this@DlnaDiscoveryActivity,
                    getString(R.string.dlna_casting_to, device.name),
                    Toast.LENGTH_SHORT
                ).show()
                startActivity(DlnaRemoteActivity.intent(this@DlnaDiscoveryActivity))
                finish()
            } else {
                casting = false
                status.setText(R.string.dlna_cast_failed)
                retry.isVisible = true
            }
        }
    }
}
