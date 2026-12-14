package com.hermesvoice.app

import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * Always-on offline listener. Vosk transcribes locally; nothing leaves the phone
 * until the wake word is heard.
 *
 * Free-form recognition (no grammar) so ANY word the user types works as a wake word.
 * - "Friday" alone             -> onWake(null): app beeps and listens for the command.
 * - "Friday check my YouTube"  -> onWake("check my youtube"): command sent directly.
 */
class WakeWordEngine(
    private val model: Model,
    private val wakeWords: List<String>,
    private val onWake: (inlineCommand: String?) -> Unit,
    private val onFailure: (Exception) -> Unit,
) : RecognitionListener {

    private var service: SpeechService? = null
    private var recognizer: Recognizer? = null
    private var heardInPartial = false

    fun start() {
        stop()
        val rec = Recognizer(model, 16000f)
        recognizer = rec
        service = SpeechService(rec, 16000f).also { it.startListening(this) }
        heardInPartial = false
    }

    /** Releases the microphone so the command recognizer can use it. */
    fun stop() {
        service?.stop()
        service?.shutdown()
        service = null
        recognizer?.close()
        recognizer = null
    }

    private fun findWake(text: String): Int {
        val t = " " + text.lowercase() + " "
        for (w in wakeWords) {
            val idx = t.indexOf(" $w ")
            if (idx >= 0) return idx + w.length // end of the wake word in the original text
        }
        return -1
    }

    override fun onPartialResult(hypothesis: String?) {
        val text = hypothesis?.let { JSONObject(it).optString("partial") } ?: return
        if (!heardInPartial && findWake(text) >= 0) heardInPartial = true
    }

    override fun onResult(hypothesis: String?) {
        val text = hypothesis?.let { JSONObject(it).optString("text") }.orEmpty()
        val end = findWake(text)
        if (end >= 0 || heardInPartial) {
            heardInPartial = false
            val rest = if (end >= 0) text.lowercase().substring(minOf(end, text.length)).trim() else ""
            onWake(rest.takeIf { it.split(" ").size >= 2 })
        }
    }

    override fun onFinalResult(hypothesis: String?) = onResult(hypothesis)
    override fun onError(exception: Exception?) { onFailure(exception ?: Exception("Vosk error")) }
    override fun onTimeout() { start() }
}
