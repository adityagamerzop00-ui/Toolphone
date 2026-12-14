package com.hermesvoice.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Captures one spoken command using the phone's speech recognizer
 * (Google on most phones; good Hindi + English + Hinglish). Must be used on the main thread.
 */
class CommandListener(private val context: Context) {
    private var recognizer: SpeechRecognizer? = null
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var muted = false
    private val beepStreams = intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM, AudioManager.STREAM_MUSIC)

    fun isAvailable() = SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * @param quiet hide the recognizer's start beep (used for follow-ups in conversation mode).
     * onFail gets "nomatch" when nothing was said, otherwise "error N".
     */
    fun listen(language: String, quiet: Boolean, onText: (String) -> Unit, onFail: (String) -> Unit) {
        cancel()
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                cancel()
                if (text.isBlank()) onFail("nomatch") else onText(text)
            }
            override fun onError(error: Int) {
                cancel()
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                onFail(if (noSpeech) "nomatch" else "error $error")
            }
            override fun onReadyForSpeech(params: Bundle?) { main.postDelayed({ unmute() }, 350) }
            override fun onBeginningOfSpeech() { unmute() }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Allow a natural pause mid-sentence before cutting off.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        if (quiet) mute()
        sr.startListening(intent)
        main.postDelayed({ unmute() }, 1500) // safety net
    }

    private fun mute() {
        if (muted) return
        muted = true
        for (s in beepStreams) try { audio.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0) } catch (_: Exception) {}
    }

    fun unmute() {
        if (!muted) return
        muted = false
        for (s in beepStreams) try { audio.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
    }

    fun cancel() {
        recognizer?.destroy()
        recognizer = null
        unmute()
    }
}
