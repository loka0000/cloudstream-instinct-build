package com.lagradost.cloudstream3.ui.alerts

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.services.SubscriptionWorkManager
import com.lagradost.cloudstream3.ui.library.updatesDayLabel
import com.lagradost.cloudstream3.utils.NewEpisodeAlerts
import coil3.load

/**
 * Item 35's page: what came out, one day at a time, each day collapsed to its date.
 *
 * A row can be deleted on its own, kept by leaving it alone, or several can be selected and deleted
 * together. The refresh button runs the app's own new-episode check, so there is only ever one
 * answer to "has anything come out".
 */
class NewEpisodesActivity : AppCompatActivity() {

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
        fun intent(context: Context) = Intent(context, NewEpisodesActivity::class.java)

        /** What a rotation carries: his ticks, his folded days, and whether he was selecting. */
        private const val KEY_SELECTED = "new_episodes_selected"
        private const val KEY_COLLAPSED = "new_episodes_collapsed"
        private const val KEY_SELECTING = "new_episodes_selecting"
    }

    private lateinit var list: LinearLayout
    private lateinit var empty: TextView
    private lateinit var selectButton: Button
    private lateinit var deleteSelected: Button
    private lateinit var refresh: Button

    /** One manual refresh at a time, so repeated taps cannot stack full checks. */
    private val refreshWorkName = "new_episodes_manual_refresh"

    private var refreshing = false

    private val selected = linkedSetOf<String>()
    private var selecting = false
    private val collapsed = mutableSetOf<String>()

    /**
     * A rotation rebuilds this activity - it declares no configChanges - so the ticks he put on
     * rows and the days he folded away have to travel with it. Without this, turning the phone
     * cleared a selection he was in the middle of and reopened every day he had closed.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_SELECTED, ArrayList(selected))
        outState.putStringArrayList(KEY_COLLAPSED, ArrayList(collapsed))
        outState.putBoolean(KEY_SELECTING, selecting)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Restored before the list is built, so the first draw already carries his ticks and his
        // folded days rather than clearing them a frame later.
        savedInstanceState?.let { state ->
            state.getStringArrayList(KEY_SELECTED)?.let { selected.addAll(it) }
            state.getStringArrayList(KEY_COLLAPSED)?.let { collapsed.addAll(it) }
            selecting = state.getBoolean(KEY_SELECTING, false)
        }
        setContentView(R.layout.activity_new_episodes)
        // The theme draws under the status bar, so the header row carries its own inset.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
            findViewById(R.id.alerts_root)
        ) { view, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
            )
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        // K6: the theme has no action bar, so the way back is this button.
        findViewById<android.widget.ImageButton>(R.id.alerts_back).setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        list = findViewById(R.id.alerts_list)
        empty = findViewById(R.id.alerts_empty)
        selectButton = findViewById(R.id.alerts_select)
        deleteSelected = findViewById(R.id.alerts_delete_selected)
        refresh = findViewById(R.id.alerts_refresh)

        selectButton.setOnClickListener {
            selecting = !selecting
            if (!selecting) selected.clear()
            render()
        }
        deleteSelected.setOnClickListener {
            if (selected.isEmpty()) return@setOnClickListener
            NewEpisodeAlerts.removeMany(selected.toList())
            selected.clear()
            selecting = false
            render()
        }
        // Item 43: the app's own small browser, for passing a challenge by hand whenever he wants,
        // not only when the check happens to find one.
        findViewById<Button>(R.id.alerts_browser).setOnClickListener {
            val host = com.lagradost.cloudstream3.network.CloudflareHosts.managed().firstOrNull()
            val url = if (host != null) "https://$host" else "https://www.google.com"
            com.lagradost.cloudstream3.network.ChallengeWindow.show(this, url)
        }

        // Item 38: the three numbers, each one changed where it is read.
        bindNumber(
            findViewById(R.id.alerts_hours),
            R.plurals.alerts_hours,
            SubscriptionWorkManager.KEY_EPISODE_HOURS,
            SubscriptionWorkManager.DEFAULT_EPISODE_HOURS,
            1, 168
        )
        // The second interval he asked for: how often the skip runs. The skip runs first and the
        // episode update an hour after it, which is the order the worker enforces.
        bindNumber(
            findViewById(R.id.alerts_skip_hours),
            R.plurals.alerts_skip_hours,
            com.lagradost.cloudstream3.services.CloudflareSkipWorker.KEY_SKIP_HOURS,
            com.lagradost.cloudstream3.services.CloudflareSkipWorker.DEFAULT_SKIP_HOURS,
            1, 168
        )

        refresh.setOnClickListener {
            // The refresh is the app's own check, run once now: the same worker the background
            // schedule uses, so there is one answer to "has anything come out". It has a name, so
            // a second tap while it runs does not start a second full check.
            runCatching {
                androidx.work.WorkManager.getInstance(this).enqueueUniqueWork(
                    refreshWorkName,
                    androidx.work.ExistingWorkPolicy.KEEP,
                    androidx.work.OneTimeWorkRequestBuilder<
                        com.lagradost.cloudstream3.services.SubscriptionWorkManager>().build()
                )
            }
            render()
        }
        // The page re-renders when the check it started finishes, instead of showing the old list.
        runCatching {
            androidx.work.WorkManager.getInstance(this)
                .getWorkInfosForUniqueWorkLiveData(refreshWorkName)
                .observe(this) { infos ->
                    val busy = infos?.any { !it.state.isFinished } == true
                    if (busy != refreshing) {
                        refreshing = busy
                        refresh.isEnabled = !busy
                        refresh.text = getString(
                            if (busy) R.string.alerts_refreshing else R.string.alerts_refresh
                        )
                    }
                    if (!busy) render()
                }
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from an episode he watched: the page must not show what is already gone.
        if (::list.isInitialized) render()
    }

    private fun render() {
        list.removeAllViews()
        val alerts = NewEpisodeAlerts.all()
        empty.isVisible = alerts.isEmpty()
        selectButton.isVisible = alerts.isNotEmpty()
        deleteSelected.isVisible = selecting
        selectButton.text = getString(
            if (selecting) R.string.alerts_select_done else R.string.alerts_select
        )

        // The days are named the way the library names them, so both lists read alike.
        alerts.groupBy { updatesDayLabel(this, it.at) }.forEach { (day, items) ->
            // The header is the updates page's own header, so both screens read the same way: the
            // day in bold above its rows. The count stays his, because it is this page's own news.
            // Arabic says one episode, two episodes, three to ten and eleven and up with different
            // words, so the count is a quantity, not a fixed word after a number.
            val label = resources.getQuantityString(
                if (collapsed.contains(day)) R.plurals.alerts_day_collapsed else R.plurals.alerts_day,
                items.size,
                day,
                items.size
            )
            list.addView(alertsDayHeader(this, list, label) {
                if (!collapsed.add(day)) collapsed.remove(day)
                render()
            })
            if (collapsed.contains(day)) return@forEach
            items.forEach { alert ->
                list.addView(alertRow(alert))
            }
        }
    }

    /** One number, shown with its name and changed in place; the worker reads the same key. */
    private fun bindNumber(
        view: TextView,
        label: Int,
        key: String,
        def: Int,
        min: Int,
        max: Int
    ) {
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        fun show() {
            // A plural, so Arabic gets its own agreement: «كل ساعة», «كل ساعتين», «كل 5 ساعات»,
            // «كل 11 ساعة» - one form for every number was «كل 11 ساعة» only by luck.
            val value = prefs.getInt(key, def)
            view.text = resources.getQuantityString(label, value, value)
        }
        show()
        view.setOnClickListener {
            val input = android.widget.EditText(this).apply {
                setText(prefs.getInt(key, def).toString())
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
            androidx.appcompat.app.AlertDialog.Builder(this)
                // K7: the title is the number itself, not the raw format string.
                .setTitle(
                    resources.getQuantityString(
                        label,
                        prefs.getInt(key, def),
                        prefs.getInt(key, def)
                    )
                )
                .setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val value = input.text.toString().toIntOrNull()
                    if (value == null) {
                        // Text that is not a number is said out loud instead of being dropped.
                        android.widget.Toast.makeText(
                            this,
                            R.string.new_episodes_number_invalid,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        return@setPositiveButton
                    }
                    prefs.edit().putInt(key, value.coerceIn(min, max)).apply()
                    // The hours are the schedule's own interval, so the work is re-enqueued with
                    // the new number instead of waiting for the next subscribe.
                    if (key == SubscriptionWorkManager.KEY_EPISODE_HOURS) {
                        SubscriptionWorkManager.enqueuePeriodicWork(this)
                    }
                    // The skip's own number re-enqueues the skip's own schedule.
                    if (key == com.lagradost.cloudstream3.services.CloudflareSkipWorker
                            .KEY_SKIP_HOURS
                    ) {
                        com.lagradost.cloudstream3.services.CloudflareSkipWorker
                            .enqueuePeriodicWork(this)
                    }
                    show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * One entry on the bell page, drawn as the updates page draws one: the poster, the series, the
     * line under it with the episode that came out and when, and one control at the end of the row.
     *
     * The name and the line are two views, not one string with a separator in it. That was the bidi
     * bug he saw: "Kyoufu Collector · 12 حلقة" is one string whose direction is decided by its
     * first strong character, so the Arabic half was reordered around the Latin name and read as if
     * the two were glued together. Separate views each keep their own direction, and the name is
     * set to follow its own first strong character so a Latin title stays readable inside an
     * Arabic screen.
     */
    private fun alertRow(alert: NewEpisodeAlerts.Alert): View = alertRowView(
        context = this,
        parent = list,
        alert = alert,
        selecting = selecting,
        selected = selected,
        onSelected = { id, checked ->
            if (checked) selected.add(id) else selected.remove(id)
        },
        onDelete = {
            NewEpisodeAlerts.remove(alert.id)
            render()
        },
        timeAgo = { at -> alertTimeAgo(this, at) },
    )
}

/**
 * One day of the bell page, drawn with the updates page's own header: the day in bold above its
 * rows, so a folded list here looks like the list in the library.
 */
internal fun alertsDayHeader(
    context: Context,
    parent: ViewGroup,
    label: String,
    onToggle: () -> Unit,
): TextView {
    val header = android.view.LayoutInflater.from(context)
        .inflate(R.layout.item_updates_day, parent, false) as TextView
    header.text = label
    header.setOnClickListener { onToggle() }
    return header
}

/**
 * One episode on the bell page, drawn with the updates page's own row: the poster, the name, and
 * the line under it. Its one control is the delete it has always been, in the updates page's own
 * slot at the end of the row.
 */
internal fun alertRowView(
    context: Context,
    parent: ViewGroup,
    alert: NewEpisodeAlerts.Alert,
    selecting: Boolean,
    selected: Set<String>,
    onSelected: (String, Boolean) -> Unit,
    onDelete: () -> Unit,
    timeAgo: (Long) -> String,
): View {
    val row = android.view.LayoutInflater.from(context)
        .inflate(R.layout.item_library_update, parent, false)
    row.findViewById<TextView>(R.id.update_name).apply {
        text = alert.title
        // A Latin title inside an Arabic row keeps its own direction, or the two halves are
        // reordered around each other and read as one word.
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }
    val episode = alert.episode
    row.findViewById<TextView>(R.id.update_episode).text = buildString {
        if (episode != null) {
            append(
                if ((alert.season ?: 0) > 0) {
                    context.getString(R.string.alerts_episode_season, alert.season, episode)
                } else {
                    context.getString(R.string.alerts_episode_released, episode)
                }
            )
            append(" · ")
        }
        append(timeAgo(alert.at))
    }
    val poster = alert.poster
    row.findViewById<ImageView>(R.id.update_poster).apply {
        if (poster.isNullOrBlank()) {
            isVisible = false
        } else {
            load(poster)
        }
    }
    row.findViewById<ImageView>(R.id.update_download).apply {
        setImageResource(R.drawable.delete_24px)
        contentDescription = context.getString(R.string.alerts_delete)
        setOnClickListener { onDelete() }
    }
    if (!selecting) return row
    // Selecting several keeps its tick, in front of the row rather than inside it.
    val wrapped = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
    }
    wrapped.addView(CheckBox(context).apply {
        isChecked = alert.id in selected
        setOnCheckedChangeListener { _, checked -> onSelected(alert.id, checked) }
    })
    row.layoutParams = LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
    )
    wrapped.addView(row)
    return wrapped
}

/** How long ago it came out, in the words a notification uses. */
internal fun alertTimeAgo(context: Context, at: Long): String {
    val minutes = ((System.currentTimeMillis() - at) / 60_000L).coerceAtLeast(0)
    return when {
        minutes < 1 -> context.getString(R.string.alerts_time_now)
        minutes < 60 -> context.resources.getQuantityString(
            R.plurals.alerts_time_minutes, minutes.toInt(), minutes.toInt()
        )
        minutes < 24 * 60 -> {
            val hours = (minutes / 60).toInt()
            context.resources.getQuantityString(R.plurals.alerts_time_hours, hours, hours)
        }
        else -> {
            val days = (minutes / (24 * 60)).toInt()
            context.resources.getQuantityString(R.plurals.alerts_time_days, days, days)
        }
    }
}
