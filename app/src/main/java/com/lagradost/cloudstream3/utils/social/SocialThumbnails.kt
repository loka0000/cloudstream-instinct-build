package com.lagradost.cloudstream3.utils.social

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.lagradost.cloudstream3.mvvm.logError
import java.io.File
import java.io.FileOutputStream

/**
 * The picture a downloaded social video shows as its poster.
 *
 * The link's own thumbnail is not enough: a video downloaded from a share often has none, and the
 * app then drew its placeholder over the card. The first frame of the file is not the answer either
 * - it is a fade-in or a title card, which is exactly the black picture he asked not to see. So a
 * frame is taken from further into the video, a frame that is too dark to be a picture is skipped,
 * and the result is cached beside the app's other cache files under a key that changes when the
 * file does.
 */
object SocialThumbnails {
    private const val CACHE_DIR = "social_posters"

    /** Where in the video a frame is taken from, best first. The first frame is never used. */
    private val POSITIONS = floatArrayOf(0.2f, 0.35f, 0.5f, 0.12f, 0.65f)

    /** Mean brightness below which a frame is not a picture of anything. */
    private const val MIN_LUMA = 26.0

    /**
     * Where a frame comes from, for the render tests. The app leaves this null and reads the file;
     * a JVM render cannot decode a video, so the test supplies frames at the positions the code
     * asks for and the choice among them - which is the part worth a picture - stays the real one.
     */
    internal var frameSource: ((File, Long) -> Bitmap?)? = null

    /** The cached poster for a file, when one has already been made. */
    fun cached(context: Context, file: File): File? {
        val out = cacheFile(context, file)
        return if (out.isFile && out.length() > 0) out else null
    }

    /** The poster's uri, making it first when it does not exist yet. */
    fun posterUri(context: Context, file: File): Uri? {
        cached(context, file)?.let { return Uri.fromFile(it) }
        val made = make(context, file) ?: return null
        return Uri.fromFile(made)
    }

    /** Where the poster for this file is kept: keyed on the file, not on its name alone. */
    private fun cacheFile(context: Context, file: File): File {
        // In the app's own files, not the cache: a record's poster points at this path, and the
        // system is free to empty the cache whenever it wants the room.
        val dir = File(context.filesDir, CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        val key = (file.name + "_" + file.length() + "_" + file.lastModified())
            .hashCode().toUInt().toString(16)
        return File(dir, "$key.jpg")
    }

    /**
     * Makes the poster, or null when the file holds no frame bright enough to be one. Null is a
     * real answer: the caller then keeps whatever image it had rather than showing a black card.
     */
    fun make(context: Context, file: File): File? {
        val retriever = MediaMetadataRetriever()
        try {
            val supplied = frameSource != null
            if (!supplied) retriever.setDataSource(file.absolutePath)
            val duration = if (supplied) 0L else retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val positions = if (duration > 0) {
                POSITIONS.map { (duration * it).toLong() * 1000 }
            } else {
                // A file that does not report a duration still has frames; ask for the first
                // non-black one rather than giving up on it.
                listOf(1_000_000L, 3_000_000L, 500_000L)
            }
            var chosen: Bitmap? = null
            for (position in positions) {
                val frame = frameSource?.invoke(file, position) ?: runCatching {
                    retriever.getFrameAtTime(position, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: continue
                // A frame too dark to be a picture is not kept even as a last resort: a nearly
                // black card is the thing he asked not to see, so a file with no usable frame gets
                // no poster and the caller keeps the image it already had.
                if (luma(frame) < MIN_LUMA) continue
                chosen = frame
                break
            }
            val bitmap = chosen ?: return null
            val out = cacheFile(context, file)
            FileOutputStream(out).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, stream)
            }
            return out
        } catch (t: Throwable) {
            logError(t)
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Mean brightness of a frame, measured on a small copy so it costs nothing. */
    private fun luma(bitmap: Bitmap): Double {
        val width = 16
        val height = 16
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        var sum = 0.0
        for (x in 0 until width) {
            for (y in 0 until height) {
                val color = small.getPixel(x, y)
                sum += 0.2126 * ((color shr 16) and 0xFF) +
                    0.7152 * ((color shr 8) and 0xFF) +
                    0.0722 * (color and 0xFF)
            }
        }
        if (small !== bitmap) small.recycle()
        return sum / (width * height)
    }
}
