package com.lagradost.cloudstream3.ui.player.translation

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Arabic for a plain sentence, on this device.
 *
 * The subtitle overlay has its own class for cue lines, built around a queue, a per-episode cache and
 * a lead over playback. A description is one paragraph asked for once, so it gets its own small entry
 * point instead of a second job inside that one: same engine, same model, same rules.
 *
 * Nothing here can fail the page: no engine, no model, no network or a slow download all answer null,
 * and the caller keeps whatever it was showing.
 */
object PlainTextTranslator {
    @Volatile private var client: Translator? = null

    /**
     * Arabic for [text], or null when this phone cannot translate right now.
     *
     * The model is downloaded on the first use and kept: the download is the only slow part, and it
     * happens once per phone rather than once per page.
     */
    suspend fun toArabic(text: String): String? {
        if (text.isBlank()) return null
        val translator = runCatching { client ?: newClient().also { client = it } }.getOrNull()
            ?: return null
        return runCatching {
            val conditions = DownloadConditions.Builder().build()
            if (!translator.downloadModelIfNeeded(conditions).awaitSuccess()) return null
            val translated = translator.translate(text).awaitResult() ?: return null
            translated.takeIf { it.isNotBlank() }?.let { isolateArabic(it) }
        }.getOrNull()
    }

    private fun newClient(): Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.ARABIC)
            .build()
    )

    private suspend fun Task<*>.awaitSuccess(): Boolean =
        suspendCancellableCoroutine { continuation ->
            addOnSuccessListener { if (continuation.isActive) continuation.resume(true) }
            addOnFailureListener { if (continuation.isActive) continuation.resume(false) }
        }

    private suspend fun Task<String>.awaitResult(): String? =
        suspendCancellableCoroutine { continuation ->
            addOnSuccessListener { result -> if (continuation.isActive) continuation.resume(result) }
            addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
        }
}
