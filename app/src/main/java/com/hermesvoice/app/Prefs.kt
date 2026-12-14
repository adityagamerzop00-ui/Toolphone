package com.hermesvoice.app

import android.content.Context
import java.util.UUID

/** All user settings in one place. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var wakeWord: String
        get() = sp.getString("wake_word", "friday") ?: "friday"
        set(v) = sp.edit().putString("wake_word", v.trim()).apply()

    /** "en-IN" or "hi-IN". */
    var language: String
        get() = sp.getString("language", "en-IN") ?: "en-IN"
        set(v) = sp.edit().putString("language", v).apply()

    /** Hermes API server base, without /v1. Default: Hermes running in Termux on this phone. */
    var serverUrl: String
        get() = sp.getString("server_url", "http://127.0.0.1:8642") ?: "http://127.0.0.1:8642"
        set(v) = sp.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) = sp.edit().putString("api_key", v.trim()).apply()

    /** User switched listening on. Used for boot start and resume. */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Stable session id so Hermes keeps one ongoing voice conversation. */
    val sessionId: String
        get() {
            val existing = sp.getString("session_id", null)
            if (existing != null) return existing
            val id = "voice-" + UUID.randomUUID().toString()
            sp.edit().putString("session_id", id).apply()
            return id
        }

    /** Wake word plus comma separated variants, lowercased (e.g. "bhai, भाई"). */
    fun wakeWords(): List<String> =
        wakeWord.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
}
