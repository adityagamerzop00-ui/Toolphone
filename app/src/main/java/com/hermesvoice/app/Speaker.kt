package com.hermesvoice.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Android text-to-speech in Hindi or English. Calls onDone when it finishes speaking. */
class Speaker(context: Context, private val onReady: () -> Unit = {}) {
    private var ready = false
    private var doneCallback: (() -> Unit)? = null

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) onReady()
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { fire() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { fire() }
        })
    }

    private fun fire() {
        val cb = doneCallback
        doneCallback = null
        cb?.invoke()
    }

    fun speak(text: String, language: String, onDone: () -> Unit = {}) {
        if (!ready) { onDone(); return }
        val locale = if (language.startsWith("hi")) Locale("hi", "IN") else Locale("en", "IN")
        if (tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) tts.language = locale
        doneCallback = onDone
        tts.speak(clean(text), TextToSpeech.QUEUE_FLUSH, null, "reply-" + System.nanoTime())
    }

    /** Strip markdown and URLs so the voice doesn't read symbols. */
    private fun clean(t: String) = t
        .replace(Regex("```[\\s\\S]*?```"), " ")
        .replace(Regex("https?://\\S+"), " link ")
        .replace(Regex("[*_#`>|]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(3500)

    fun shutdown() { tts.stop(); tts.shutdown() }
}
