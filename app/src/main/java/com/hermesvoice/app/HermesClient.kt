package com.hermesvoice.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks to the Hermes Agent OpenAI-compatible API server
 * (`hermes gateway` with API_SERVER_ENABLED=true, default http://127.0.0.1:8642).
 * Hermes runs its full toolset (terminal, files, web, memory, skills, MCP) and returns the final reply.
 */
class HermesClient(private val prefs: Prefs) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES) // agent tasks (GitHub, YouTube checks) can take a while
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun systemPrompt(): String {
        val lang = if (prefs.language.startsWith("hi")) "Hindi or Hinglish" else "English"
        return "You are a voice assistant. The user speaks to you through a phone and hears your " +
            "reply read aloud. Do the task with your tools, then answer in short spoken $lang: " +
            "2-3 sentences, no markdown, no lists, no links, no code. Before deleting or " +
            "overwriting any file, ask the user to confirm first."
    }

    /** Blocking. Call from Dispatchers.IO. */
    fun ask(userText: String): String {
        val body = JSONObject()
            .put("model", "hermes-agent")
            .put("stream", false)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt()))
                .put(JSONObject().put("role", "user").put("content", userText)))

        val req = Request.Builder()
            .url(prefs.hermesUrl() + "/v1/chat/completions")
            .header("Content-Type", "application/json")
            .header("X-Hermes-Session-Id", prefs.sessionId) // keeps one ongoing conversation
            .apply { if (prefs.hermesKey().isNotEmpty()) header("Authorization", "Bearer ${prefs.hermesKey()}") }
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 401) error(if (prefs.brain == "local") "Hermes key mismatch. Stop Hermes, then Install / start again" else "Hermes rejected the API key")
            if (!resp.isSuccessful) error("Hermes HTTP ${resp.code}")
            return JSONObject(text)
                .getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content").trim()
        }
    }

    /** Quick check used by the Test button. */
    fun health(): Boolean {
        // /v1/models needs the key, so this also proves we reach OUR Hermes with the right key.
        val req = Request.Builder().url(prefs.hermesUrl() + "/v1/models")
            .apply { if (prefs.hermesKey().isNotEmpty()) header("Authorization", "Bearer ${prefs.hermesKey()}") }
            .build()
        return try { http.newCall(req).execute().use { it.isSuccessful } } catch (e: Exception) { false }
    }
}
