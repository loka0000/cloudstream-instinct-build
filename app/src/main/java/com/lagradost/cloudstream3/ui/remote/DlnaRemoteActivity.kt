package com.lagradost.cloudstream3.ui.remote

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.Toast
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.remote.DlnaNotification
import com.lagradost.cloudstream3.remote.DlnaQueue
import com.lagradost.cloudstream3.remote.DlnaRemote
import com.lagradost.cloudstream3.utils.downloader.DownloadedFile
import com.lagradost.cloudstream3.remote.RemoteSnapshot
import com.lagradost.cloudstream3.remote.dlna.dbFor
import com.lagradost.cloudstream3.remote.formatRemoteTime
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * The remote for a DLNA session.
 *
 * Everything shown comes back from the television. Volume in particular: one command at a time,
 * the renderer's answer is what the screen shows, and a burst of presses collapses into the last
 * value he asked for. The attenuation is a real control here, working through the renderer's own
 * volume, so it can take a television a moment to land and the reading follows it.
 */
class DlnaRemoteActivity : AppCompatActivity() {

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
        /** The same keys the Chromecast remote uses, so his choice carries across both. */
        private const val ATTENUATION_ENABLED_KEY = "cast_attenuation_enabled"
        private const val ATTENUATION_LEVEL_KEY = "cast_attenuation_level"

        /** The same key the Chromecast remote writes, so the volume he set carries across both. */
        private const val NORMAL_VOLUME_KEY = "cast_normal_volume"
        private const val VOLUME_STEP = 1
        private const val SEEK_RESOLUTION = 1000
        private const val RESOLVE_TIMEOUT_MS = 30_000L


        fun intent(context: Context): Intent = Intent(context, DlnaRemoteActivity::class.java)
    }

    private lateinit var title: TextView
    private lateinit var device: TextView
    private lateinit var position: TextView
    private lateinit var duration: TextView
    private lateinit var seek: SeekBar
    private lateinit var playPause: ImageButton
    private lateinit var volumeLabel: TextView
    private lateinit var volumeDown: ImageButton
    private lateinit var volumeUp: ImageButton
    private lateinit var mute: ImageButton
    private lateinit var previous: TextView
    private lateinit var next: TextView
    private lateinit var attenuationToggle: CheckBox
    private lateinit var attenuationSeek: SeekBar
    private lateinit var attenuationLevel: TextView

    private val volumeRequests = Channel<Int>(Channel.CONFLATED)

    /** What he set with the buttons, before attenuation. Confirmed by the television. */
    private var normalVolume: Int? = null

    /**
     * The set's own dB volume before the level was applied, so 100% can put it back.
     *
     * The level never writes the set's volume: the set stays exactly where he put it, at 1 if that
     * is where he keeps it, and the dB volume underneath is what moves.
     */
    private var referenceDb: Int? = null

    /** The dB volume the set says it has, or null when it has none under its own steps. */
    private var dbRange: IntRange? = null

    /** Set while the switch is being moved from code, so its listener does not run again. */
    private var applyingLevel = false

    /** The television's own last answer. */
    private var confirmedVolume: Int? = null
    private var attenuationOn = false
    private var level = 50
    private var snapshot: RemoteSnapshot? = null
    private var seeking = false

    /** True while an episode is being resolved and handed to the television. */
    private var switching = false

    /** True once he has pressed stop, so the ending session is not reported as a fault. */
    private var stopping = false

    /** Said once per run of presses, so the television refusing to go quieter is not repeated. */
    private var floorWarned = false
    private var refusalWarned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dlna_remote)
        // The same system-bar padding the rest of the app uses, so the volume and attenuation
        // rows are reachable under the status and navigation bars.
        fixSystemBarsPadding(findViewById(R.id.dlna_remote_root))

        title = findViewById(R.id.dlna_remote_title)
        device = findViewById(R.id.dlna_remote_device)
        position = findViewById(R.id.dlna_remote_position)
        duration = findViewById(R.id.dlna_remote_duration)
        seek = findViewById(R.id.dlna_remote_seek)
        playPause = findViewById(R.id.dlna_remote_play_pause)
        volumeLabel = findViewById(R.id.dlna_remote_volume)
        volumeDown = findViewById(R.id.dlna_remote_volume_down)
        volumeUp = findViewById(R.id.dlna_remote_volume_up)
        mute = findViewById(R.id.dlna_remote_mute)
        previous = findViewById(R.id.dlna_remote_previous)
        next = findViewById(R.id.dlna_remote_next)
        attenuationToggle = findViewById(R.id.dlna_remote_attenuation_toggle)
        attenuationSeek = findViewById(R.id.dlna_remote_attenuation_seek)
        attenuationLevel = findViewById(R.id.dlna_remote_attenuation_level)

        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        attenuationOn = prefs.getBoolean(ATTENUATION_ENABLED_KEY, false)
        level = prefs.getInt(ATTENUATION_LEVEL_KEY, 50)

        // The volume he set last time, so a controller opened with the share at 0% still knows what
        // to raise instead of holding a zero it can never climb out of.
        normalVolume = savedNormalVolume()
        attenuationToggle.isChecked = attenuationOn
        attenuationSeek.progress = level
        // The slider is the control, so it is not disabled until a switch is flipped: it becomes
        // live as soon as the set has said it has a level under its own volume. A slider that
        // cannot be moved at all was exactly this line.
        attenuationSeek.isEnabled = false
        attenuationToggle.isEnabled = false
        attenuationLevel.text = getString(R.string.remote_level_percent, level)
        lifecycleScope.launch {
            val support = com.lagradost.cloudstream3.remote.dlna.DlnaEngine.volumeSupport()
            dbRange = support?.let { it.dbMin..it.dbMax }
            // Two roads to a quieter episode, and the screen offers the level when either one is
            // there: the set's own volume when it has one below its own level, and the sound
            // lowered on its way through the phone when what is playing is a transport stream.
            // The set's volume no longer decides whether he can ask for it.
            val phoneSide = com.lagradost.cloudstream3.remote.DlnaProxy.canLowerSound()
            val hasLevel = dbRange != null || phoneSide
            attenuationSeek.isEnabled = hasLevel
            attenuationToggle.isEnabled = hasLevel
            // The switch is the set's own level: on a set that has none there is nothing for it to
            // turn, and the level is applied to the sound on the phone instead.
            attenuationToggle.isVisible = dbRange != null
            if (!hasLevel) {
                attenuationLevel.text = getString(R.string.remote_level_no_road)
            }
            // One road only, never both: a set that takes a level of its own must not also be
            // handed sound that was lowered here.
            if (dbRange != null) {
                com.lagradost.cloudstream3.remote.DlnaProxy.setStreamLevel(100)
            }
        }

        wireControls()
        startPolling()
        startVolumeWorker()
    }

    override fun onDestroy() {
        // Only when this screen is done with: a rotation must not drop the session's controls.
        if (isFinishing) {
            volumeRequests.close()
            // Giving the engine back waits on the old one shutting down; never on this thread.
            if (!DlnaRemote.isLive()) DlnaRemote.releaseIfIdleAsync()
        }
        super.onDestroy()
    }

    private fun wireControls() {
        playPause.setOnClickListener {
            val current = snapshot ?: return@setOnClickListener
            lifecycleScope.launch {
                if (current.isPlaying) DlnaRemote.pause() else DlnaRemote.play()
            }
        }

        findViewById<TextView>(R.id.dlna_remote_back_60).setOnClickListener { skip(-60_000L) }
        findViewById<TextView>(R.id.dlna_remote_back_10).setOnClickListener { skip(-10_000L) }
        findViewById<TextView>(R.id.dlna_remote_forward_10).setOnClickListener { skip(10_000L) }
        findViewById<TextView>(R.id.dlna_remote_forward_60).setOnClickListener { skip(60_000L) }

        findViewById<TextView>(R.id.dlna_remote_stop).setOnClickListener {
            stopping = true
            lifecycleScope.launch {
                DlnaRemote.stop()
                DlnaNotification.cancel(this@DlnaRemoteActivity)
                finish()
            }
        }

        previous.setOnClickListener { stepEpisode(forward = false) }
        next.setOnClickListener { stepEpisode(forward = true) }

        volumeDown.setOnClickListener { stepVolume(-VOLUME_STEP) }
        volumeUp.setOnClickListener { stepVolume(VOLUME_STEP) }
        // The two dB buttons exist only on a set that has a volume under its own steps: it is
        // asked once, and if it says no they never appear.
        val dbDown = findViewById<ImageButton>(R.id.dlna_remote_db_down)
        val dbUp = findViewById<ImageButton>(R.id.dlna_remote_db_up)
        lifecycleScope.launch {
            val support = com.lagradost.cloudstream3.remote.dlna.DlnaEngine.volumeSupport()
            if (support != null && support.dbMax > support.dbMin) {
                val step = ((support.dbMax - support.dbMin) / DB_STEPS_ACROSS_RANGE).coerceAtLeast(1)
                // Where the set is now, not where its range ends. Stepping down from the maximum
                // made the television louder the first time he pressed it, on any set that was
                // already below full.
                var level = (com.lagradost.cloudstream3.remote.dlna.DlnaEngine.volumeDb()
                    ?: support.dbMax).coerceIn(support.dbMin, support.dbMax)
                dbDown.isVisible = true
                dbUp.isVisible = true
                dbDown.setOnClickListener {
                    level = (level - step).coerceAtLeast(support.dbMin)
                    lifecycleScope.launch {
                        com.lagradost.cloudstream3.remote.dlna.DlnaEngine.setVolumeDb(level)
                    }
                }
                dbUp.setOnClickListener {
                    level = (level + step).coerceAtMost(support.dbMax)
                    lifecycleScope.launch {
                        com.lagradost.cloudstream3.remote.dlna.DlnaEngine.setVolumeDb(level)
                    }
                }
            }
        }

        mute.setOnClickListener {
            val muted = snapshot?.isMuted ?: return@setOnClickListener
            lifecycleScope.launch {
                if (!DlnaRemote.setMuted(!muted)) {
                    Toast.makeText(
                        this@DlnaRemoteActivity,
                        R.string.remote_mute_refused,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // Nothing can be skipped or paused before the set has said where it is, so the buttons
        // say so instead of looking live and doing nothing.
        playPause.isEnabled = false
        playPause.alpha = 0.4f

        attenuationToggle.setOnCheckedChangeListener { _, checked ->
            if (applyingLevel) return@setOnCheckedChangeListener
            attenuationOn = checked
            PreferenceManager.getDefaultSharedPreferences(this)
                .edit().putBoolean(ATTENUATION_ENABLED_KEY, checked).apply()
            if (!checked) {
                // Off puts the set's own level back, and leaves its volume where it is.
                val reference = referenceDb
                referenceDb = null
                if (reference != null) {
                    lifecycleScope.launch {
                        com.lagradost.cloudstream3.remote.dlna.DlnaEngine.setVolumeDb(reference)
                    }
                }
                return@setOnCheckedChangeListener
            }
            // On at 100% would mean nothing; it starts at a level that is heard.
            if (level >= 100) {
                level = 80
                attenuationSeek.progress = level
                attenuationLevel.text = getString(R.string.remote_level_percent, level)
            }
            applyLevel()
        }

        attenuationSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                level = progress.coerceIn(0, 100)
                attenuationLevel.text = getString(R.string.remote_level_percent, level)
                // 100% is off, and anything under it is the level in the sound.
                applyLevel()
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}

            override fun onStopTrackingTouch(bar: SeekBar?) {
                PreferenceManager.getDefaultSharedPreferences(this@DlnaRemoteActivity)
                    .edit().putInt(ATTENUATION_LEVEL_KEY, level).apply()
            }
        })

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val total = snapshot?.durationMs ?: return
                position.text = formatRemoteTime(progress.toLong() * total / SEEK_RESOLUTION)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                seeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                seeking = false
                val total = snapshot?.durationMs ?: return
                val target = (bar?.progress ?: return).toLong() * total / SEEK_RESOLUTION
                lifecycleScope.launch { reportSeek(DlnaRemote.seekTo(target)) }
            }
        })
    }

    /**
     * Next and previous resolve the episode on demand through the same generator the cast flow
     * uses, and only then hand the television the new URL. While that is happening the button says
     * so; a button is never shown unless there is an episode to go to.
     */
    private fun stepEpisode(forward: Boolean) {
        if (switching) return
        val available = if (forward) DlnaQueue.hasNext() else DlnaQueue.hasPrevious()
        if (!available) return
        val button = if (forward) next else previous
        val device = DlnaRemote.currentDevice()
        if (device == null) return
        switching = true
        button.text = getString(R.string.remote_preparing)
        button.isEnabled = false
        lifecycleScope.launch {
            // Resolving an episode talks to providers, so it does not run on the main thread,
            // and it does not run forever.
            // A5: an episode already on the phone is cast from its own file. No provider is
            // asked, so a provider that is down or slow cannot stop him watching a download.
            val target = DlnaQueue.itemAt(if (forward) 1 else -1)
            val targetFile = target?.let {
                DownloadedFile.finishedPath(this@DlnaRemoteActivity, it.episode.id)
            }
            val resolved = if (target != null && targetFile != null) {
                DlnaQueue.resolvedForFile(target, targetFile)
            } else withContext(Dispatchers.IO) {
                withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                    if (forward) DlnaQueue.next() else DlnaQueue.previous()
                }
            }
            val ok = resolved != null &&
                DlnaRemote.cast(
                    device,
                    resolved.url,
                    resolved.item.title,
                    resolved.subtitleUrl,
                    resolved.subtitleMime,
                    resolved.headers,
                    // The next episode may be downloaded too, and then the set plays the file.
                    DownloadedFile.finishedPath(
                        this@DlnaRemoteActivity,
                        resolved.item.episode.id
                    ),
                    // The session binds to this episode, not to the queue index that has not
                    // moved yet.
                    episodeId = resolved.item.episode.id,
                    linkType = resolved.linkType
                )
            // No notification here: cast() raises it, once, on every path that lands a cast.
            if (ok && resolved != null) {
                DlnaQueue.advanceTo(resolved.item, resolved)
            }
            switching = false
            button.text = getString(if (forward) R.string.remote_next else R.string.remote_previous)
            renderQueueButtons()
            if (!ok) {
                Toast.makeText(
                    this@DlnaRemoteActivity,
                    R.string.remote_prepare_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** Only the episodes that exist get a button, and none of them lie while one is preparing. */
    private fun renderQueueButtons() {
        previous.isVisible = DlnaQueue.hasPrevious()
        next.isVisible = DlnaQueue.hasNext()
        previous.isEnabled = !switching
        next.isEnabled = !switching
    }

    private fun startPolling() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // A screen that starts watching again begins with clean counters: what happened
                // while nothing was polling is not evidence about the television.
                DlnaRemote.onPollingEntered()
                while (isActive) {
                    val current = DlnaRemote.snapshot(this@DlnaRemoteActivity)
                    if (current == null) {
                        // Still being handed to the set: say so, and keep waiting. The handshake
                        // gives the television up to ten seconds to load the link before it is
                        // told to play, and closing the screen in that window looked like a
                        // failure to start.
                        val connecting = DlnaRemote.connectingDevice
                        if (connecting != null) {
                            device?.text = getString(R.string.dlna_connecting_device, connecting)
                            delay(500)
                            continue
                        }
                        // A stop he asked for is not a fault; a cast that never started is not
                        // silence either, and it says which it was.
                        if (!stopping && !DlnaRemote.consumeDeliberateStop()) {
                            val failed = DlnaRemote.consumeSwitchFailure()
                            Toast.makeText(
                                this@DlnaRemoteActivity,
                                if (failed) R.string.dlna_switch_failed else R.string.dlna_not_answering,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        finish()
                        break
                    }
                    snapshot = current
                    render(current)
                    // Connected but quiet: the numbers on screen are the last good ones, and the
                    // bar says so instead of passing them off as live.
                    device?.text = if (current.lost) {
                        getString(R.string.dlna_lost)
                    } else {
                        current.deviceName.orEmpty()
                    }
                    delay(1000)
                }
            }
        }
    }

    /**
     * One volume command at a time, and only the last value he asked for survives a burst. The
     * label is set from the television's answer, never from what we sent.
     */
    private fun startVolumeWorker() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                for (target in volumeRequests) {
                    val previous = confirmedVolume
                    val reported = DlnaRemote.setVolume(target)
                    // The label follows the television; the volume his presses act on does not, so a
                    // late answer cannot pull a press backwards or swallow the next one.
                    confirmedVolume = reported
                    renderVolume(reported)
                    when {
                        reported == null -> {
                            // A refused volume is said out loud, the same as a refused seek.
                            if (!refusalWarned) {
                                refusalWarned = true
                                Toast.makeText(
                                    this@DlnaRemoteActivity,
                                    R.string.remote_volume_refused,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        previous != null && target < previous && reported >= previous -> {
                            // The television would not go quieter: it is at its own minimum, and
                            // the screen says so rather than claiming a drop it did not make.
                            if (!floorWarned) {
                                floorWarned = true
                                Toast.makeText(
                                    this@DlnaRemoteActivity,
                                    R.string.remote_volume_floor,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        else -> {
                            floorWarned = false
                            refusalWarned = false
                        }
                    }
                }
            }
        }
    }

    private fun render(current: RemoteSnapshot) {
        title.text = current.title ?: getString(R.string.remote_unknown_media)
        device.text = current.deviceName.orEmpty()
        playPause.setImageResource(
            if (current.isPlaying) R.drawable.ic_baseline_pause_24
            else R.drawable.ic_baseline_play_arrow_24
        )
        playPause.isEnabled = true
        playPause.alpha = 1f

        // The icon is the state: a mute he cannot see is a mute he presses twice.
        current.isMuted?.let { muted ->
            mute.setImageResource(
                if (muted) R.drawable.ic_baseline_volume_mute_24
                else R.drawable.ic_baseline_volume_up_24
            )
        }

        // The seek buttons work from the reported position, so they only look live once there is
        // one to work from.
        val seekable = current.positionMs != null
        listOf(
            R.id.dlna_remote_back_60,
            R.id.dlna_remote_back_10,
            R.id.dlna_remote_forward_10,
            R.id.dlna_remote_forward_60
        ).forEach { id ->
            findViewById<TextView>(id).apply {
                isEnabled = seekable
                alpha = if (seekable) 1f else 0.4f
            }
        }

        val total = current.durationMs
        val now = current.positionMs
        seek.isEnabled = current.canSeek && total != null && total > 0
        if (!seeking && total != null && total > 0 && now != null) {
            seek.progress = ((now.toDouble() / total) * SEEK_RESOLUTION).roundToInt()
                .coerceIn(0, SEEK_RESOLUTION)
        }
        position.text = if (now != null) formatRemoteTime(now) else getString(R.string.remote_unknown_time)
        duration.text = if (total != null) formatRemoteTime(total) else getString(R.string.remote_unknown_time)

        renderQueueButtons()
        if (current.volume != null) {
            confirmedVolume = current.volume
            // The set's volume is its own on every poll: the level is written under it, so a
            // change made with the set's own remote is the number the next press works from.
            normalVolume = current.volume
        }
        renderVolume(current.volume)
    }

    private fun renderVolume(reported: Int?) {
        val known = reported != null
        volumeLabel.text = if (reported != null) {
            getString(R.string.cast_volume_level, reported)
        } else {
            getString(R.string.remote_volume_unknown)
        }
        volumeDown.isEnabled = known
        volumeUp.isEnabled = known
        volumeUp.alpha = if (known) 1f else 0.4f
        volumeDown.alpha = if (known) 1f else 0.4f
        mute.isVisible = known
    }

    private fun stepVolume(delta: Int) {
        // One press, one step. The level no longer rides on this: it is written under the set's
        // volume, so a press here must never be scaled by it.
        val base = confirmedVolume ?: normalVolume ?: return
        val next = (base + delta).coerceIn(0, 100)
        normalVolume = next
        saveNormalVolume(next)
        requestVolume(next)
    }

    /**
     * Puts the level into the sound without moving the set's own volume.
     *
     * Two roads, and the set decides which one: a set with a level under its own volume has it
     * written to the dB volume underneath, which is the one control that goes below the set's own
     * lowest step; a set without one has the sound itself lowered on its way through the phone. The
     * set stays exactly where he put it either way - at 1 if that is where he keeps it. 100% puts
     * back what was there before the first press.
     */
    private fun applyLevel() {
        val range = dbRange
        if (range == null) {
            // The set has no level under its own volume: the sound itself is lowered on its way
            // through the phone, and 100 puts it back exactly as it came.
            com.lagradost.cloudstream3.remote.DlnaProxy.setStreamLevel(level)
            return
        }
        if (level >= 100) {
            val reference = referenceDb
            referenceDb = null
            setAttenuation(false)
            if (reference != null) {
                lifecycleScope.launch {
                    com.lagradost.cloudstream3.remote.dlna.DlnaEngine.setVolumeDb(reference)
                }
            }
            return
        }
        setAttenuation(true)
        lifecycleScope.launch {
            val reference = referenceDb ?: run {
                val now = com.lagradost.cloudstream3.remote.dlna.DlnaEngine.volumeDb() ?: range.last
                referenceDb = now
                now
            }
            // A relative attenuation, clamped to the set's range and never above the level it
            // started from: a set sitting at -30 dB must not be made louder by asking for less.
            val target = (reference + dbFor(level))
                .coerceIn(range.first, range.last)
                .coerceAtMost(reference)
            com.lagradost.cloudstream3.remote.dlna.DlnaEngine.setVolumeDb(target)
        }
    }

    /** The switch follows the level, without its listener running again. */
    private fun setAttenuation(on: Boolean) {
        if (attenuationOn == on) return
        attenuationOn = on
        applyingLevel = true
        attenuationToggle.isChecked = on
        applyingLevel = false
        PreferenceManager.getDefaultSharedPreferences(this)
            .edit().putBoolean(ATTENUATION_ENABLED_KEY, on).apply()
    }

    /** The volume he set, kept the way the Chromecast remote keeps it. */
    private fun savedNormalVolume(): Int? =
        PreferenceManager.getDefaultSharedPreferences(this)
            .getInt(NORMAL_VOLUME_KEY, -1)
            .let { if (it in 0..100) it else null }

    private fun saveNormalVolume(volume: Int) {
        PreferenceManager.getDefaultSharedPreferences(this)
            .edit().putInt(NORMAL_VOLUME_KEY, volume.coerceIn(0, 100)).apply()
    }

    private fun requestVolume(target: Int) {
        volumeRequests.trySend(target.coerceIn(0, 100))
    }

    private fun skip(deltaMs: Long) {
        val current = snapshot ?: return
        val now = current.positionMs ?: return
        val total = current.durationMs
        val target = if (total != null) {
            (now + deltaMs).coerceIn(0L, total)
        } else {
            (now + deltaMs).coerceAtLeast(0L)
        }
        lifecycleScope.launch { reportSeek(DlnaRemote.seekTo(target)) }
    }

    private fun reportSeek(ok: Boolean) {
        if (ok) return
        Toast.makeText(this, R.string.dlna_seek_refused, Toast.LENGTH_SHORT).show()
    }
}

/** How many presses it takes to cross the set's own dB range. */
private const val DB_STEPS_ACROSS_RANGE = 20
