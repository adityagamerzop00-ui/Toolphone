package com.hermesvoice.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Speaks replies out loud. "human" mode uses Gemini's natural voice; otherwise (or if that fails)
 * the phone's best installed voice. Always on the media stream with audio focus, so it is heard.
 */
class Speaker(context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {

    companion object { private const val TAG = "Speaker" }

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val human = HumanVoice(prefs)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs).build()

    private var ready = false
    private var pending: Triple<String, String, () -> Unit>? = null
    private var doneCallback: (() -> Unit)? = null
    private var player: MediaPlayer? = null

    private val tts: TextToSpeech = TextToSpeech(app) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (!ready) Log.e(TAG, "TTS init failed: $status")
        pending?.let { (t, l, cb) -> pending = null; phoneSpeak(t, l, cb) }
    }

    init {
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finish() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { finish() }
        })
    }

    /** onDone is always called exactly once, on the main thread. */
    fun speak(text: String, language: String, onDone: () -> Unit = {}) {
        val clean = clean(text)
        if (clean.isEmpty()) { onDone(); return }
        stop()
        if (prefs.voiceMode == "human" && prefs.geminiKey.isNotEmpty()) {
            scope.launch {
                val wav = try { withContext(Dispatchers.IO) { human.synthesize(clean) } }
                          catch (e: Exception) { Log.w(TAG, "human voice failed, using phone voice", e); null }
                if (wav != null && playWav(wav, onDone)) return@launch
                phoneSpeak(clean, language, onDone)
            }
        } else phoneSpeak(clean, language, onDone)
    }

    private fun playWav(wav: ByteArray, onDone: () -> Unit): Boolean = try {
        val f = File(app.cacheDir, "reply.wav").apply { writeBytes(wav) }
        audio.requestAudioFocus(focus)
        player = MediaPlayer().apply {
            setAudioAttributes(attrs)
            setDataSource(f.absolutePath)
            setOnCompletionListener { release(); player = null; audio.abandonAudioFocusRequest(focus); onDone() }
            setOnErrorListener { mp, _, _ -> mp.release(); player = null; audio.abandonAudioFocusRequest(focus); onDone(); true }
            prepare()
            start()
        }
        true
    } catch (e: Exception) { Log.e(TAG, "playWav", e); false }

    private fun phoneSpeak(text: String, language: String, onDone: () -> Unit) {
        if (!ready) {
            pending?.third?.invoke()
            pending = Triple(text, language, onDone) // speak as soon as the engine is ready
            return
        }
        val locale = if (language.startsWith("hi")) Locale("hi", "IN") else Locale("en", "IN")
        pickBestVoice(locale)
        audio.requestAudioFocus(focus)
        doneCallback = onDone
        val r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply-" + System.nanoTime())
        if (r != TextToSpeech.SUCCESS) finish()
    }

    /** Prefer the most natural (highest quality, network) voice for the language. */
    private fun pickBestVoice(locale: Locale) {
        try {
            val best = tts.voices
                ?.filter { it.locale.language == locale.language &&
                           !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                ?.sortedWith(compareByDescending<Voice> { it.locale.country == locale.country }
                    .thenByDescending { it.quality }
                    .thenByDescending { it.isNetworkConnectionRequired })
                ?.firstOrNull()
            if (best != null) tts.voice = best else tts.language = locale
        } catch (_: Exception) { tts.language = locale }
    }

    private fun finish() {
        audio.abandonAudioFocusRequest(focus)
        val cb = doneCallback
        doneCallback = null
        if (cb != null) scope.launch { cb() } // hop to main thread
    }

    fun stop() {
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        if (ready) tts.stop()
    }

    /** Strip markdown and URLs so the voice doesn't read symbols. */
    private fun clean(t: String) = t
        .replace(Regex("```[\\s\\S]*?```"), " ")
        .replace(Regex("https?://\\S+"), " ")
        .replace(Regex("[*_#`>|~]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(3000)

    fun shutdown() { stop(); tts.shutdown() }
}
