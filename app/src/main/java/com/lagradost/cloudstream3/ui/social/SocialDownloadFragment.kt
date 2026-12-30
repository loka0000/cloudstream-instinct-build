package com.lagradost.cloudstream3.ui.social

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentSocialDownloadBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.social.SocialThumbnails
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setToolBarScrollFlags
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setUpToolbar
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.social.SocialDownloadTask
import com.lagradost.cloudstream3.utils.social.SocialDownloader
import coil3.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Item 19: paste a link from YouTube, TikTok or Instagram (or share one to the app) and pick the
 * quality with its size next to it. The video lands in its own folder with its real name, and the
 * folder is listed below so he can play what he already downloaded.
 */
class SocialDownloadFragment : BaseFragment<FragmentSocialDownloadBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentSocialDownloadBinding::inflate)
) {
    companion object {
        const val ARG_URL = "social_url"

        /** The url prefix that ties a card back to its file: a card carries no file handle. */
        const val FILE_URL_PREFIX = "social://file/"

        /** The extensions a downloaded video can carry, stripped before the name is shown. */
        private val MEDIA_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "m4a", "mp3", "aac", "flac", "wav", "ogg", "opus",
            "mov", "avi", "flv", "ts", "m3u8", "3gp", "wmv", "mpg", "mpeg",
        )

        /**
         * The name to show for a file: its own name without the extension.
         *
         * A file name is not a title - «محاضرة.mp4» on a card reads as a file, not as a video - so the
         * extension goes, and with it the separator a name sometimes ends on. The raw name is still
         * what the card's url carries, so nothing about finding the file changes.
         */
        internal fun displayName(fileName: String): String {
            // A separator first: «video.mp4 -» has to lose its tail before the extension is the
            // last thing on the name, or the extension is not recognised at all.
            val trimmed = fileName.trim().trimEnd(' ', '-', '_', '·', '–', '—', '،')
            val dot = trimmed.lastIndexOf('.')
            val extension = if (dot > 0) trimmed.substring(dot + 1).lowercase() else ""
            val without = if (extension in MEDIA_EXTENSIONS) trimmed.substring(0, dot) else trimmed
            val cleaned = without.trimEnd(' ', '-', '_', '.', '·', '–', '—', '،')
            return cleaned.ifBlank { trimmed }
        }
    }

    private var video: SocialDownloader.Video? = null

    /** The list's adapter: the folder is drawn as rows, the way a series page draws its episodes. */
    private var folderAdapter: SocialFolderAdapter? = null

    /** What the grid is showing, in the order it shows it, so a tap can open the right file. */
    private var shownFiles: List<File> = emptyList()



    /**
     * Coming back from the player, the folder is redrawn: the bar on the video he just watched and
     * the name beside the count are both one playback out of date otherwise.
     */
    override fun onResume() {
        super.onResume()
        binding?.let { showFolder(it) }
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR)
        )
    }

    override fun onBindingCreated(binding: FragmentSocialDownloadBinding) {
        setUpToolbar(R.string.social_download_title)
        setToolBarScrollFlags()

        // The folder is a list, one video under another, the way a series page lists its episodes:
        // the picture on the side, the name and the size and date beside it, the bar on the one he
        // started. The tap opens a video, and long-press keeps the delete it has always had.
        binding.socialPoster.setImageResource(R.drawable.social_folder_poster)
        binding.socialGrid.layoutManager =
            androidx.recyclerview.widget.LinearLayoutManager(binding.root.context)
        folderAdapter = SocialFolderAdapter(
            onClick = { index -> playFrom(binding, index) },
            onLongClick = { index ->
                shownFiles.getOrNull(index)?.let { confirmDelete(binding, it) }
            },
        ).also { binding.socialGrid.adapter = it }

        binding.socialFetch.setOnClickListener {
            fetch(binding.socialLink.text?.toString()?.trim())
        }
        // His ruling: the transfer keeps going when he leaves this screen, so Cancel here is the
        // only thing that stops it - the same cancel the share popup uses.
        binding.socialCancel.setOnClickListener {
            // The transfer this screen is showing - which is not necessarily one this screen
            // started: a download begun from the share popup is adopted here too, exactly as the
            // popup adopts one that is already running. Cancel is about the transfer he can see.
            val shown = SocialDownloadTask.state.value
            if (shown.running) {
                SocialDownloadTask.cancel(shown.id)
                binding.socialCancel.isVisible = false
                status(binding, text(binding, R.string.social_cancelled))
            }
        }
        // A transfer that was started before he left and is still running belongs on this screen
        // when he comes back: the task outlives it, so the button has to be here for it to be the
        // only way to stop it.
        viewLifecycleOwner.lifecycleScope.launch {
            // Only a transfer this screen has seen running is drawn to its end here: the state
            // still holds the last finished one, and a fresh screen must not open on a stale
            // "downloaded" line.
            var adopted = false
            SocialDownloadTask.state.collect { st ->
                if (!alive(binding)) return@collect
                binding.socialCancel.isVisible = st.running
                when {
                    st.running -> {
                        adopted = true
                        status(
                            binding,
                            text(binding, R.string.social_downloading_percent, st.percent)
                        )
                    }
                    // An adopted transfer that finished or failed used to leave the line on the
                    // last percentage and never re-read the folder, so the file it just wrote was
                    // missing under it until he left the screen and came back.
                    adopted && st.fileName != null -> {
                        status(
                            binding,
                            text(
                                binding,
                                R.string.social_done,
                                st.fileName,
                                SocialDownloader.sizeText(st.sizeBytes)
                            )
                        )
                        showFolder(binding)
                    }
                    adopted && st.error != null -> {
                        status(binding, st.error ?: text(binding, R.string.social_failed))
                        showFolder(binding)
                    }
                    // Stopped with no file and no error is a cancel, including one he pressed on
                    // the notification while this screen was open. Without this the line stayed on
                    // the last percentage for ever, with the Cancel button already hidden.
                    adopted -> {
                        status(binding, text(binding, R.string.social_cancelled))
                        showFolder(binding)
                    }
                }
            }
        }

        showFolder(binding)

        arguments?.getString(ARG_URL)?.let { shared ->
            binding.socialLink.setText(shared)
            fetch(shared)
        }
    }

    private fun status(binding: FragmentSocialDownloadBinding, text: String) {
        binding.socialStatus.isVisible = text.isNotBlank()
        binding.socialStatus.text = text
    }

    /**
     * D1: a download outlives this screen. Its progress callback fires on the blocking thread and
     * its coroutine keeps going after he presses back, so every write from one of those has to ask
     * first whether the view is still here. Posting to a detached view is not enough: the runnable
     * still runs, and a string looked up through the Fragment's own context throws once detached,
     * which the app's uncaught handler turns into a restart.
     */
    private fun alive(binding: FragmentSocialDownloadBinding): Boolean = view === binding.root

    /** Text from the view's context, which stays valid after the Fragment lets go of it. */
    private fun text(binding: FragmentSocialDownloadBinding, id: Int, vararg args: Any): String =
        binding.root.context.getString(id, *args)

    private fun fetch(raw: String?) {
        val binding = binding ?: return
        val ctx = context ?: return
        val url = raw?.takeIf { it.isNotBlank() } ?: run {
            // An empty field said nothing at all, so the button looked dead.
            status(binding, getString(R.string.social_empty_link))
            return
        }
        if (!SocialDownloader.isSupported(url)) {
            status(binding, getString(R.string.social_unsupported))
            return
        }
        binding.socialQualities.removeAllViews()
        status(binding, getString(R.string.social_fetching))
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val video = SocialDownloader.info(ctx, url)
                this@SocialDownloadFragment.video = video
                video.thumbnail?.let { poster ->
                    binding.socialThumb.isVisible = true
                    binding.socialThumb.load(poster)
                }
                if (!alive(binding)) return@launch
                status(binding, video.title)
                if (video.qualities.isEmpty()) {
                    status(binding, text(binding, R.string.social_no_qualities))
                    return@launch
                }
                val density = resources.displayMetrics.density
                video.qualities.forEach { quality ->
                    val size = SocialDownloader.sizeText(quality.bytes)
                    // The same wording the popup uses: a size that had to have audio added is an
                    // estimate, and the same link must not read differently on the two screens.
                    val shown = when {
                        size.isBlank() -> getString(R.string.social_size_unknown)
                        quality.approximate -> "~$size"
                        else -> size
                    }
                    // The popup says "size unknown" rather than dropping the size, so this screen
                    // says the same thing instead of a shorter label.
                    val label = "${quality.label}  ·  $shown"
                    binding.socialQualities.addView(TextView(ctx).apply {
                        text = label
                        textSize = 15f
                        setTextColor(ctx.colorFromAttribute(R.attr.textColor))
                        setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
                        setOnClickListener {
                            startDownload(binding, quality)
                        }
                    })
                }
            } catch (t: Throwable) {
                logError(t)
                if (t is kotlinx.coroutines.CancellationException) return@launch
                if (!alive(binding)) return@launch
                // The extractor names the site it could not handle; show that, not a blank failure.
                val reason = t.message?.trim()?.takeIf { it.isNotEmpty() }
                status(binding, reason ?: text(binding, R.string.social_failed))
            }
        }
    }

    private fun startDownload(
        binding: FragmentSocialDownloadBinding,
        quality: SocialDownloader.Quality,
    ) {
        val ctx = context ?: return
        val video = this.video ?: return
        // His ruling: nothing is cancelled except Cancel. The transfer therefore runs in the same
        // app-owned task the share popup uses, so leaving this screen no longer ends it.
        if (SocialDownloadTask.running) {
            status(binding, text(binding, R.string.social_other_download_running))
            return
        }
        binding.socialQualities.removeAllViews()
        binding.socialCancel.isVisible = true
        status(binding, getString(R.string.social_downloading))
        val id = SocialDownloadTask.start(ctx, video, quality) ?: run {
            // Not always "another download is running": a start the system refused comes back the
            // same way, and the task has already said why in its state.
            val failed = SocialDownloadTask.state.value.error
            binding.socialCancel.isVisible = false
            status(binding, failed ?: text(binding, R.string.social_other_download_running))
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            SocialDownloadTask.state.collect { st ->
                if (st.id != id) return@collect
                if (!alive(binding)) return@collect
                binding.socialCancel.isVisible = st.running
                when {
                    st.running -> status(
                        binding,
                        text(binding, R.string.social_downloading_percent, st.percent)
                    )
                    st.fileName != null -> {
                        status(
                            binding,
                            text(
                                binding,
                                R.string.social_done,
                                st.fileName,
                                SocialDownloader.sizeText(st.sizeBytes)
                            )
                        )
                        showFolder(binding)
                    }
                    st.error != null -> {
                        status(binding, st.error)
                        showFolder(binding)
                    }
                }
            }
        }
    }

    /**
     * The folder he asked for: what is already downloaded, newest first, drawn as posters with the
     * video's own picture on each. It used to be a column of file names, which said nothing about
     * what a row was until he read it, and the pictures are what he asked for.
     */
    private fun showFolder(binding: FragmentSocialDownloadBinding) {
        val ctx = context ?: return
        val files = SocialDownloader.downloaded(ctx)
        shownFiles = files
        val countText = resources.getQuantityString(
            R.plurals.social_folder_count,
            files.size,
            files.size
        )
        binding.socialCount.text = countText
        binding.socialEmpty.isVisible = files.isEmpty()
        binding.socialGrid.isVisible = files.isNotEmpty()
        if (files.isEmpty()) {
            folderAdapter?.submitList(emptyList())
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            // A frame is read out of each file, which is disk work, so it is not done on the thread
            // that draws. The second time a row is drawn the picture is already cached.
            val rows = withContext(Dispatchers.IO) {
                // The records are pointed at the same picture the row shows, so the watch list and
                // this page never disagree about what a video looks like.
                SocialDownloader.refreshPosters(ctx, files)
                files.map { file ->
                    val record = SocialDownloader.recordOf(ctx, file)
                    SocialFolderRow(
                        file = file,
                        name = displayName(file.name),
                        poster = SocialThumbnails.posterUri(ctx, file)?.toString(),
                        // Only a file the app has a record of can have a watch position: asking with
                        // an id made up from the file name drew another episode's bar on the folder.
                        watchPos = record?.childId?.let { DataStoreHelper.getViewPos(it) },
                        sizeBytes = file.length(),
                        modifiedAt = file.lastModified(),
                    )
                }
            }
            if (!alive(binding)) return@launch
            // The count stays on its own: which video he was on is the row's business now - the bar
            // sits on the one he started - and a file name in the header wrapped to three lines.
            binding.socialCount.text = countText
            folderAdapter?.submitList(rows)
        }
    }

    /**
     * Plays the file he tapped, and only that file.
     *
     * The whole folder used to be handed to the player as one list so that "play next" had a next,
     * and it cost him two things: walking away played through the folder and every file it passed
     * was marked watched, and the last of them was then deleted under the delete-after-watched
     * setting without his ever choosing it. A folder is not an episode list - he picks one video -
     * so the player gets one entry and cannot autoplay into a file he did not open.
     */
    private fun playFrom(binding: FragmentSocialDownloadBinding, index: Int) {
        val ctx = context ?: return
        val files = shownFiles
        if (index !in files.indices) return
        runCatching {
            val file = files[index]
            val record = SocialDownloader.recordOf(ctx, file)
            val entries = arrayOf(
                listOf(
                    file.absolutePath,
                    (record?.childId ?: -1).toString(),
                    (record?.headerId ?: -1).toString()
                ).joinToString("|")
            )
            val play = android.content.Intent(
                ctx,
                com.lagradost.cloudstream3.ui.player.DownloadedPlayerActivity::class.java
            )
            play.data = android.net.Uri.fromFile(file)
            play.putExtra(
                com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.FILES_EXTRA,
                entries
            )
            play.putExtra(
                com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.FILES_INDEX_EXTRA,
                0
            )
            play.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(play)
        }.onFailure { logError(it) }
    }

    /** Deleting a file from the folder, with its records, as the list did on a long press. */
    private fun confirmDelete(binding: FragmentSocialDownloadBinding, file: File) {
        val ctx = context ?: return
        androidx.appcompat.app.AlertDialog.Builder(ctx)
            .setTitle(R.string.delete_file)
            .setMessage(text(binding, R.string.delete_message, file.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                SocialDownloader.delete(ctx, file)
                if (alive(binding)) showFolder(binding)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
