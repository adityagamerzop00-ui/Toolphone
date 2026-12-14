package com.hermesvoice.app

import android.content.Context
import org.json.JSONArray
import java.util.UUID

/** All user settings in one place. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    var wakeWord: String
        get() = str("wake_word", "friday")
        set(v) = put("wake_word", v.trim())

    /** "en-IN" or "hi-IN": the language you speak and hear replies in. */
    var language: String
        get() = str("language", "hi-IN")
        set(v) = put("language", v)

    /** "local" = real Hermes running inside this app. "builtin" = quick AI, no Hermes. "hermes" = a Hermes server. */
    var brain: String
        get() = str("brain", "local")
        set(v) = put("brain", v)

    var geminiKey: String
        get() = str("gemini_key", "")
        set(v) = put("gemini_key", v.trim())

    /** Optional free backup brain (console.groq.com). */
    var groqKey: String
        get() = str("groq_key", "")
        set(v) = put("groq_key", v.trim())

    /** "human" = Gemini natural voice, "phone" = Android voice. */
    var voiceMode: String
        get() = str("voice_mode", "human")
        set(v) = put("voice_mode", v)

    var voiceName: String
        get() = str("voice_name", "Puck")
        set(v) = put("voice_name", v)

    /** Minutes the assistant stays awake after the wake word (no need to repeat it). */
    var activeMinutes: Int
        get() = sp.getInt("active_minutes", 10)
        set(v) = sp.edit().putInt("active_minutes", v.coerceIn(0, 60)).apply()

    /** Hermes API server base, without /v1. */
    var serverUrl: String
        get() = str("server_url", "http://127.0.0.1:8642")
        set(v) = put("server_url", v.trim().trimEnd('/'))

    var apiKey: String
        get() = str("api_key", "")
        set(v) = put("api_key", v.trim())

    /** Free web search for Hermes (tavily.com, 1,000 searches a month). */
    var tavilyKey: String
        get() = str("tavily_key", "")
        set(v) = put("tavily_key", v.trim())

    /** Secret between the app and its own on-phone Hermes. Generated once. */
    val localKey: String
        get() {
            val existing = sp.getString("local_key", null)
            if (existing != null) return existing
            val k = "hv-" + UUID.randomUUID().toString().replace("-", "")
            sp.edit().putString("local_key", k).apply()
            return k
        }

    /** True when replies come from Hermes (on this phone or a server). */
    fun usesHermes() = brain == "local" || brain == "hermes"

    /** Where to reach Hermes for the current brain. */
    fun hermesUrl() = if (brain == "local") "http://127.0.0.1:${HermesRuntime.PORT}" else serverUrl
    fun hermesKey() = if (brain == "local") localKey else apiKey

    /** User switched listening on. Used for boot start and resume. */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Cached model picks, so we don't list models every time. */
    fun cached(key: String): String = str("cache_$key", "")
    fun cache(key: String, v: String) = put("cache_$key", v)

    /** Things the user asked the assistant to remember. */
    fun memories(): List<String> {
        val arr = JSONArray(str("memories", "[]"))
        return (0 until arr.length()).map { arr.getString(it) }
    }
    fun addMemory(fact: String) {
        val list = (memories() + fact.trim()).takeLast(50)
        put("memories", JSONArray(list).toString())
    }
    fun clearMemories() = put("memories", "[]")

    /** Stable session id so Hermes keeps one ongoing voice conversation. */
    val sessionId: String
        get() {
            val existing = sp.getString("session_id", null)
            if (existing != null) return existing
            val id = "voice-" + UUID.randomUUID().toString()
            sp.edit().putString("session_id", id).apply()
            return id
        }

    /** Wake word plus comma separated variants, lowercased (e.g. "jarvis, जार्विस"). */
    fun wakeWords(): List<String> =
        wakeWord.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /** Name the assistant answers to, e.g. "Jarvis". */
    fun assistantName(): String =
        wakeWords().firstOrNull()?.replaceFirstChar { it.uppercase() } ?: "Friday"

    /** Wake words in Devanagari need the Hindi offline model; otherwise the English (India) one. */
    fun wakeModelLanguage(): String =
        if (wakeWord.any { it in '\u0900'..'\u097F' }) "hi-IN" else "en-IN"
}
