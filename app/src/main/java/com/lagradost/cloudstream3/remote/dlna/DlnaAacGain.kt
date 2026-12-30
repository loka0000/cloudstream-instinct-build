package com.lagradost.cloudstream3.remote.dlna

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteBuffer

/**
 * The level on the phone, through the platform's own AAC codec.
 *
 * A frame goes in as the elementary stream has it: AAC inside an ADTS header. The header is read
 * for the sample rate, the channel layout and the profile, the sound is decoded to samples, the
 * level is applied to the samples, and the samples are encoded again. What comes back is the same
 * frame header with the new sound under it, so nothing outside this class has to know a codec was
 * involved.
 *
 * The rate the encoder is asked for is the source's own: one frame is 1024 samples of sound, so its
 * size says what the source is spending. A fixed rate would re-encode a 128 kbps source longer than
 * the frame it replaces, and a rebuilt PES that no longer fits the room it has is a level that
 * silently does nothing. When a frame still comes back too long, the rate drops and the same sound
 * is built again before the frame is kept as it came.
 *
 * Every failure - a codec the device does not have, a frame it refuses, an encoder that falls
 * behind - returns null, and the stream keeps the frame it had. The level is never worth the
 * episode's sound.
 */
class DlnaAacGain(
    @Volatile var level: Float,
) : DlnaAudioGain {

    private var decoder: MediaCodec? = null
    private var encoder: MediaCodec? = null
    private var sampleRate = 0
    private var channels = 0
    private var broken = false
    private var presentationUs = 0L

    /** The rate the encoder is asked for: the source's own, a tenth less. */
    private var targetBitrate = 0

    /** A running estimate of what the source spends, so one odd frame does not set the rate. */
    private var sourceBitrate = 0

    /** True once a frame had to be built smaller: from then on the rate comes back up gradually. */
    private var shrunk = false

    /** Encoded frames the encoder has finished with, waiting for a frame to be handed back in. */
    private val ready = ArrayDeque<ByteArray>()
    private val bufferInfo = MediaCodec.BufferInfo()

    override fun apply(frame: ByteArray): ByteArray? {
        if (broken) return null
        if (DlnaPcm.isUnity(level)) return null
        return try {
            val header = DlnaAdts.headerOf(frame)
            val payload = DlnaAdts.payloadOf(frame) ?: return null
            if (!open(header, payload.size)) return null
            feed(payload)
            val sound = drainDecoder() ?: return null
            var encoded = encodeOnce(sound.first, sound.second) ?: return null
            if (shrunk && encoded.size * 20 <= payload.size * 17) {
                // Comfortably smaller than the frame it replaces: the rate has room to come back up,
                // so a stream whose bitrate drops for a while does not stay thin for the episode.
                targetBitrate = (targetBitrate * 11 / 10).coerceAtMost(MAX_BITRATE)
                releaseEncoder()
            }
            if (encoded.size > payload.size) {
                // Longer than the frame it replaces. Asking for less and building this same sound
                // again is the answer to a frame that will not fit; the source's own frame is what
                // is left when even that will not do.
                if (!shrink()) return null
                val again = encodeOnce(sound.first, sound.second)
                if (again == null || again.size > payload.size) return null
                encoded = again
            }
            DlnaAdts.frameWith(header, encoded)
        } catch (error: Exception) {
            // A codec that failed once cannot be trusted for the rest of the episode.
            broken = true
            null
        }
    }

    /** A smaller frame next time, and true when there was room to give. */
    override fun shrink(): Boolean {
        if (targetBitrate <= MIN_BITRATE) return false
        val lower = (targetBitrate * 8 / 10).coerceAtLeast(MIN_BITRATE)
        if (lower >= targetBitrate) return false
        targetBitrate = lower
        shrunk = true
        // Both codecs are let go. The stream builds the same sound again from the start of the PES,
        // and a decoder that had already seen those frames would hand that sound back twice.
        releaseCodecs()
        return true
    }

    /** Starts the codecs for the stream [header] describes, once, at [frameSize]'s own rate. */
    private fun open(header: ByteArray, frameSize: Int): Boolean {
        if (decoder != null && encoder != null) {
            noteSourceFrame(frameSize)
            return true
        }
        if (header.size < 7) return false
        val profile = (header[2].toInt() shr 6) and 0x03
        val rateIndex = (header[2].toInt() shr 2) and 0x0F
        val layout = ((header[2].toInt() and 0x01) shl 2) or ((header[3].toInt() shr 6) and 0x03)
        val rate = RATES.getOrNull(rateIndex) ?: return false
        val channelCount = when (layout) {
            0 -> 0
            7 -> 8
            else -> layout
        }
        if (rate <= 0 || channelCount <= 0) return false
        sampleRate = rate
        channels = channelCount
        noteSourceFrame(frameSize)

        if (decoder == null) {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, rate, channelCount
            )
            // The two bytes an AAC stream states itself with: object type, sample rate, channels.
            val objectType = profile + 1
            val config = byteArrayOf(
                (((objectType shl 3) or (rateIndex shr 1)) and 0xFF).toByte(),
                (((rateIndex shl 7) or (channelCount shl 3)) and 0xFF).toByte(),
            )
            format.setByteBuffer("csd-0", ByteBuffer.wrap(config))
            val decode = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            decode.configure(format, null, null, 0)
            decode.start()
            decoder = decode
        }
        if (encoder == null && !startEncoder()) return false
        return true
    }

    /** Builds the encoder at the current rate. */
    private fun startEncoder(): Boolean = try {
        val encodeFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels
        )
        encodeFormat.setInteger(
            MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC
        )
        encodeFormat.setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
        encodeFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        val encode = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encode.configure(encodeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encode.start()
        encoder = encode
        // Frames the old encoder had finished with belong to a rate that is gone.
        ready.clear()
        true
    } catch (error: Exception) {
        broken = true
        false
    }

    /**
     * Follows the source's own rate, frame by frame.
     *
     * One frame is 1024 samples, so its size says what the source spends a second; a running
     * estimate keeps one atypical frame from setting the rate for the whole episode. The target is
     * a tenth under it, because the re-encoded frame has to fit in the room the source frame had and
     * equal size is the best case, not the usual one. The encoder is rebuilt only when the rate has
     * really moved - a tenth of the way, not a byte - and not at all after a frame had to shrink,
     * where [apply] brings the rate back up on its own.
     */
    private fun noteSourceFrame(frameSize: Int) {
        if (sampleRate <= 0) return
        val measured = sourceRateFor(sampleRate, frameSize)
        sourceBitrate = if (sourceBitrate == 0) measured else (sourceBitrate * 7 + measured) / 8
        if (shrunk) return
        val wanted = (sourceBitrate * 9 / 10).coerceIn(MIN_BITRATE, MAX_BITRATE)
        if (targetBitrate == 0) {
            targetBitrate = wanted
        } else if (wanted > targetBitrate + targetBitrate / 10 ||
            wanted < targetBitrate - targetBitrate / 10
        ) {
            targetBitrate = wanted
            // A new rate is a new encoder; the decoder keeps its run, so the sound does not change.
            releaseEncoder()
        }
    }

    /** What [frameSize] says the source is spending a second, before the tenth that leaves room. */
    private fun sourceRateFor(rate: Int, frameSize: Int): Int {
        val perSecond = (frameSize.toLong() * 8 * rate / 1024).toInt()
        return perSecond.coerceIn(MIN_BITRATE, MAX_BITRATE)
    }

    /** Puts one AAC frame into the decoder. */
    private fun feed(payload: ByteArray) {
        val decode = decoder ?: return
        val index = decode.dequeueInputBuffer(TIMEOUT_US)
        if (index < 0) return
        val buffer = decode.getInputBuffer(index) ?: return
        buffer.clear()
        buffer.put(payload)
        decode.queueInputBuffer(index, 0, payload.size, presentationUs, 0)
        presentationUs += 1024L * 1_000_000L / sampleRate
    }

    /** The levelled sound of the frame just fed, and the time it belongs at. */
    private fun drainDecoder(): Pair<ByteArray, Long>? {
        val decode = decoder ?: return null
        var sound: Pair<ByteArray, Long>? = null
        while (true) {
            val index = decode.dequeueOutputBuffer(bufferInfo, 0)
            if (index < 0) break
            val pcm = decode.getOutputBuffer(index)
            if (pcm != null && bufferInfo.size > 0) {
                val samples = ByteArray(bufferInfo.size)
                pcm.position(bufferInfo.offset)
                pcm.get(samples, 0, bufferInfo.size)
                if (sound == null) {
                    sound = DlnaPcm.apply(samples, level) to bufferInfo.presentationTimeUs
                }
            }
            decode.releaseOutputBuffer(index, false)
        }
        return sound
    }

    /** Gives the sound to the encoder and takes the frame it makes of it. */
    private fun encodeOnce(samples: ByteArray, timeUs: Long): ByteArray? {
        if (encoder == null && !startEncoder()) return null
        put(samples, timeUs)
        return drainEncoder()
    }

    /** Takes what the encoder has finished with. */
    private fun drainEncoder(): ByteArray? {
        val encode = encoder ?: return null
        while (true) {
            val index = encode.dequeueOutputBuffer(bufferInfo, 0)
            if (index < 0) break
            val buffer = encode.getOutputBuffer(index)
            if (buffer != null && bufferInfo.size > 0 &&
                bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            ) {
                val out = ByteArray(bufferInfo.size)
                buffer.position(bufferInfo.offset)
                buffer.get(out, 0, bufferInfo.size)
                ready.addLast(out)
            }
            encode.releaseOutputBuffer(index, false)
        }
        return ready.removeFirstOrNull()
    }

    /** Gives samples to the encoder, waiting for a free buffer if it is behind. */
    private fun put(samples: ByteArray, timeUs: Long) {
        val encode = encoder ?: return
        var at = 0
        while (at < samples.size) {
            val index = encode.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) return
            val buffer = encode.getInputBuffer(index) ?: return
            buffer.clear()
            val take = minOf(buffer.remaining(), samples.size - at)
            buffer.put(samples, at, take)
            encode.queueInputBuffer(index, 0, take, timeUs, 0)
            at += take
        }
    }

    private fun releaseEncoder() {
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        encoder = null
        ready.clear()
    }

    private fun releaseCodecs() {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
        releaseEncoder()
    }

    override fun close() {
        releaseCodecs()
    }

    private companion object {
        const val TIMEOUT_US = 10_000L

        /** The narrowest and widest rate a re-encoded frame is ever asked for. */
        const val MIN_BITRATE = 32_000
        const val MAX_BITRATE = 192_000

        /** The sample rates an ADTS header names, by index. */
        val RATES = intArrayOf(
            96000, 88200, 64000, 48000, 44100, 32000, 24000,
            22050, 16000, 12000, 11025, 8000, 7350,
        )
    }
}
