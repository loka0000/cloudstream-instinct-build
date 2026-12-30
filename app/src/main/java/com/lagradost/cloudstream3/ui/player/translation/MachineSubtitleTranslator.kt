package com.lagradost.cloudstream3.ui.player.translation

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** The only language this feature produces. */
private val TARGET_LANGUAGE = TranslateLanguage.ARABIC

/**
 * Wraps a translated line in a right-to-left isolate, so a latin name or a number inside it keeps
 * its own direction instead of pulling the rest of the line with it.
 */
fun isolateArabic(text: String): String = "\u2067" + text + "\u2069"

/** A cue block with the lines that were translated marked, so only those can be styled. */
data class MachineBlock(val text: String, val translatedRanges: List<IntRange>)

/**
 * Machine translation of the selected subtitle track, on this device only.
 *
 * Nothing here ever holds up a cue: [translatedBlock] only reads a map, and a line with no answer
 * yet is drawn exactly as it would be without this class. The work happens on [scope] ahead of
 * playback, from the cue texts the subtitle decoder hands over in [noteCues].
 */
class MachineSubtitleTranslator {
    @Volatile private var enabled = false
    @Volatile private var sourceLanguage: String? = null
    @Volatile private var episode = Int.MIN_VALUE
    @Volatile private var modelReady = false
    @Volatile private var modelFailed = false

    /**
     * Called once per episode when the language model is not on the device and could not be
     * downloaded, so the player can say why nothing was translated.
     */
    @Volatile var onModelUnavailable: (() -> Unit)? = null

    /**
     * Called when there is no translation engine at all on this device, which is not a network
     * problem and must not be reported as one.
     */
    @Volatile var onEngineUnavailable: (() -> Unit)? = null

    /** The episode the one message has already been spent on, so a source change cannot repeat it. */
    @Volatile private var toldEpisode = Int.MIN_VALUE

    private val cache = ConcurrentHashMap<String, String>()
    private val requested = ConcurrentHashMap.newKeySet<String>()
    private var queue = Channel<String>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var client: Translator? = null
    private var clientLanguage: String? = null

    /** True while a translated line should be drawn instead of the original. */
    val isOn: Boolean get() = enabled && sourceLanguage != null

    /**
     * The cue text to draw, with every line that has a translation replaced by it, or null when
     * nothing in this block has one and the original must be drawn untouched.
     */
    fun translatedBlock(text: String): MachineBlock? {
        if (!isOn || text.isEmpty()) return null
        val lines = text.split('\n')
        var any = false
        val out = StringBuilder(text.length * 2)
        val ranges = ArrayList<IntRange>(lines.size)
        for ((index, line) in lines.withIndex()) {
            if (index > 0) out.append('\n')
            val key = line.trim()
            val translated = if (key.isEmpty()) null else cache[key]
            if (translated == null) {
                out.append(line)
            } else {
                any = true
                val start = out.length
                out.append(isolateArabic(translated))
                ranges.add(start until out.length)
            }
        }
        return if (any) MachineBlock(out.toString(), ranges) else null
    }

    /**
     * Called from the subtitle decoder for every cue it parses, which is where the lead over
     * playback comes from. Cheap enough for the decoding thread: a few string splits and a set.
     */
    fun noteCues(texts: List<String>) {
        if (!enabled) return
        for (text in texts) {
            for (line in text.split('\n')) {
                val key = line.trim()
                if (key.isEmpty() || cache.containsKey(key)) continue
                if (requested.add(key)) queue.trySend(key)
            }
        }
    }

    /**
     * Turns translation on for one track. [episodeKey] is the player's own load counter, so a new
     * episode starts with an empty cache and nothing of the old one is drawn into it.
     */
    fun start(episodeKey: Int, languageTag: String?): Boolean {
        val language = languageTag?.substringBefore('-')?.lowercase()?.takeIf { it.isNotBlank() }
        // Arabic needs no translation. A track with no language tag is translated as English
        // rather than refused: his sources hand over plain subtitle files with no language on
        // them, and refusing those meant the button did nothing and the English stayed English.
        if (language == TARGET_LANGUAGE) {
            stop()
            return false
        }
        val source = language ?: TranslateLanguage.ENGLISH
        if (episodeKey != episode) {
            episode = episodeKey
            job?.cancel()
            job = null
            // The decoder hands the whole file over at once, so a new episode would otherwise
            // wait behind the previous one's backlog, for work that is then thrown away.
            queue = Channel(Channel.UNLIMITED)
            cache.clear()
            requested.clear()
            modelFailed = false
        }
        if (enabled && sourceLanguage == source && job?.isActive == true) return false
        enabled = true
        sourceLanguage = source
        startJob(source)
        return true
    }

    /**
     * A deliberate press after a failed attempt tries again, and may say so again.
     *
     * The one-attempt rule exists so a failed model download is not retried on every cue; it must
     * not make the button dead for the rest of the episode, which is what happened: the press
     * flipped the preference, the job returned at once, and the message had already been spent.
     */
    fun retryAfterFailure() {
        if (!modelFailed) return
        modelFailed = false
        toldEpisode = Int.MIN_VALUE
    }

    /** Turns the overlay off. The cache is kept for this episode, so turning it back on is free. */
    fun stop() {
        enabled = false
        sourceLanguage = null
        job?.cancel()
        job = null
    }

    /** Releases the engine and the scope. Only for the end of the player. */
    fun shutdown() {
        stop()
        scope.cancel()
        client?.close()
        client = null
        clientLanguage = null
        cache.clear()
        requested.clear()
    }

    private fun startJob(language: String) {
        job?.cancel()
        val work = queue
        job = scope.launch {
            // One attempt per episode: a failed download must not be retried on every cue.
            if (modelFailed) return@launch
            val translator = ensureClient(language)
            if (translator == null) {
                // No engine on this device at all: its own line, not the network's.
                modelFailed = true
                tellOnce(onEngineUnavailable)
                return@launch
            }
            if (!modelReady) {
                val conditions = DownloadConditions.Builder().build()
                if (!translator.downloadModelIfNeeded(conditions).awaitSuccess()) {
                    // The one attempt for this episode. Staying silent here left him with an
                    // episode that simply never translated, with nothing saying why.
                    modelFailed = true
                    tellOnce(onModelUnavailable)
                    return@launch
                }
                modelReady = true
            }
            while (isActive) {
                val line = work.receive()
                if (cache.containsKey(line)) continue
                val translated = translateLine(translator, line) ?: continue
                cache[line] = translated
            }
        }
    }

    /**
     * One line per episode. A source change or a switch to another language track resets the
     * attempt flags, and that must not turn into a second message for the same episode.
     */
    private fun tellOnce(message: (() -> Unit)?) {
        val current = episode
        synchronized(this) {
            if (toldEpisode == current) return
            toldEpisode = current
        }
        message?.invoke()
    }

    private fun ensureClient(language: String): Translator? {
        val existing = client
        if (existing != null && clientLanguage == language) return existing
        existing?.close()
        modelReady = false
        modelFailed = false
        val created = runCatching {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(language)
                    .setTargetLanguage(TARGET_LANGUAGE)
                    .build()
            )
        }.getOrNull() ?: return null
        client = created
        clientLanguage = language
        return created
    }

    private suspend fun translateLine(translator: Translator, line: String): String? =
        suspendCancellableCoroutine<String?> { continuation ->
            translator.translate(line)
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
                .addOnFailureListener {
                    // No answer for this line: it keeps drawing as it does today, and it is not
                    // asked for again in this episode, so a broken engine cannot spin on it.
                    if (continuation.isActive) continuation.resume(null)
                }
        }

    private suspend fun Task<*>.awaitSuccess(): Boolean =
        suspendCancellableCoroutine { continuation ->
            addOnSuccessListener { if (continuation.isActive) continuation.resume(true) }
            addOnFailureListener { if (continuation.isActive) continuation.resume(false) }
        }
}
