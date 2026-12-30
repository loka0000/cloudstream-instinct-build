package com.lagradost.cloudstream3.ui.social

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.lagradost.cloudstream3.databinding.SocialDownloadRowBinding
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.social.SocialDownloader
import java.io.File
import java.text.DateFormat
import java.util.Date

/** One video of the folder, as the list draws it. */
data class SocialFolderRow(
    val file: File,
    /** The file's name without its extension, which is what he reads. */
    val name: String,
    /** A frame out of the video, or null when none could be read. */
    val poster: String?,
    /** Where he stopped watching, when the app has a record of it. */
    val watchPos: DataStoreHelper.PosDur?,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * The folder as a list, one video under another, the way a series page lists its episodes.
 *
 * It was a grid of posters, which put the folder's own picture under a poster frame and hid the two
 * things that tell one download from another: how big it is and when it landed. The rows are the
 * newest first, which is the order the folder itself is read in.
 */
class SocialFolderAdapter(
    private val onClick: (Int) -> Unit,
    private val onLongClick: (Int) -> Unit,
) : ListAdapter<SocialFolderRow, SocialFolderAdapter.Holder>(DIFF) {

    inner class Holder(val binding: SocialDownloadRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        SocialDownloadRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        bind(holder.binding, getItem(position))
        holder.binding.root.setOnClickListener { onClick(holder.bindingAdapterPosition) }
        holder.binding.root.setOnLongClickListener {
            onLongClick(holder.bindingAdapterPosition)
            true
        }
    }

    /**
     * Fills one row. Separate from the holder so a picture of the list can be drawn from the real
     * binding without a diff running behind it.
     */
    internal fun bind(binding: SocialDownloadRowBinding, row: SocialFolderRow) {
        binding.socialRowName.text = row.name
        binding.socialRowThumb.load(row.poster)
        binding.socialRowMeta.text = meta(binding, row)
        val pos = row.watchPos
        if (pos != null && pos.duration > 0) {
            binding.socialRowProgress.max = (pos.duration / 1000).toInt()
            binding.socialRowProgress.progress = (pos.position / 1000).toInt()
            binding.socialRowProgress.isVisible = true
        } else {
            binding.socialRowProgress.isVisible = false
        }
    }

    /** «٤٢٫٦ MB · ٢٩‏/١٢‏/٢٠٢٦»: how big the file is and when it landed. */
    private fun meta(binding: SocialDownloadRowBinding, row: SocialFolderRow): String {
        val context = binding.root.context
        val size = SocialDownloader.sizeText(row.sizeBytes)
        val date = if (row.modifiedAt > 0L) {
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(row.modifiedAt))
        } else {
            ""
        }
        return listOf(size, date).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<SocialFolderRow>() {
            override fun areItemsTheSame(a: SocialFolderRow, b: SocialFolderRow) =
                a.file.absolutePath == b.file.absolutePath

            override fun areContentsTheSame(a: SocialFolderRow, b: SocialFolderRow) = a == b
        }
    }
}
