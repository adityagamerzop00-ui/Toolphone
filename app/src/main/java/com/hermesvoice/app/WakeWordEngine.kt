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

    /**
     * Returns the index just after the wake word in [text], or -1.
     * Fuzzy, because the offline model may hear "Jarvis" as "jervis" or "jar vis".
     */
    private fun findWake(text: String): Int {
        val lower = text.lowercase()
        val words = Regex("\\S+").findAll(lower).toList()
        for (w in wakeWords) {
            val wj = w.replace(" ", "")
            for (i in words.indices) {
                // single word, or two adjacent words glued ("jar vis")
                if (close(words[i].value, wj)) return words[i].range.last + 1
                if (i + 1 < words.size && close(words[i].value + words[i + 1].value, wj))
                    return words[i + 1].range.last + 1
            }
        }
        return -1
    }

    private fun close(heard: String, wake: String): Boolean {
        if (heard == wake) return true
        if (wake.length < 4) return false
        val d = lev(heard, wake)
        return d <= 1 || (wake.length >= 6 && d <= 2 && heard.firstOrNull() == wake.firstOrNull())
    }

    private fun lev(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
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
