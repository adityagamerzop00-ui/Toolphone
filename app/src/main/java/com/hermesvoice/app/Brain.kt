package com.hermesvoice.app

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The app's own AI brain: no Termux, no server. Calls a free OpenAI-compatible model
 * (Gemini first, Groq as backup) with phone tools, and keeps the conversation going.
 */
class Brain(private val prefs: Prefs, private val tools: Tools) {

    companion object { private const val TAG = "Brain" }

    private data class Provider(val name: String, val base: String, val key: String)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    /** Finished turns only (user text + final reply), so it always replays cleanly. */
    private val history = ArrayList<JSONObject>()

    fun resetConversation() = history.clear()

    private fun providers(): List<Provider> = buildList {
        if (prefs.geminiKey.isNotEmpty())
            add(Provider("gemini", "https://generativelanguage.googleapis.com/v1beta/openai", prefs.geminiKey))
        if (prefs.groqKey.isNotEmpty())
            add(Provider("groq", "https://api.groq.com/openai/v1", prefs.groqKey))
    }

    /** Best Gemini model for agent work (Hermes on the phone): flash, not lite, stable first. */
    fun agentModel(): String {
        val p = providers().firstOrNull { it.name == "gemini" } ?: return "gemini-flash-latest"
        val all = modelsFor(p)
        return all.firstOrNull { it.contains("flash") && !it.contains("lite") && !it.contains("preview") && !it.contains("exp") }
            ?: all.firstOrNull { it.contains("flash") && !it.contains("lite") }
            ?: "gemini-flash-latest"
    }

    private fun systemPrompt(): String {
        val hindi = prefs.language.startsWith("hi")
        val lang = if (hindi)
            "natural Hinglish (Hindi with everyday English words), written in Devanagari script"
        else "natural Indian English"
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val mem = prefs.memories()
        val memText = if (mem.isEmpty()) "" else
            "\nThings the user asked you to remember:\n- " + mem.joinToString("\n- ")
        return """
            You are ${prefs.assistantName()}, a warm, smart personal voice assistant living on the user's Android phone.
            Everything you write is spoken aloud, so talk like a real person on a call: short, friendly, natural.
            Reply in $lang. Usually 1-3 short sentences. No markdown, no lists, no emojis, no links.
            Use your tools for real actions (reminders, opening apps or YouTube, torch, remembering things) instead of only talking about them.
            If the user says bye, stop, bas, or thank you to end, call end_conversation and say a short goodbye.
            Current time: $now.$memText
        """.trimIndent()
    }

    /** Blocking. Call from Dispatchers.IO. Returns the text to speak. */
    fun ask(userText: String): String {
        val list = providers()
        if (list.isEmpty()) return if (prefs.language.startsWith("hi"))
            "पहले ऐप में अपनी फ्री Gemini key डालो, फिर मैं बात कर पाऊँगा।"
        else "Please add your free Gemini key in the app first."

        var lastError: Exception? = null
        for (p in list) {
            for (model in modelsFor(p).take(3)) {
                try {
                    val reply = runTurn(p, model, userText)
                    history.add(JSONObject().put("role", "user").put("content", userText))
                    history.add(JSONObject().put("role", "assistant").put("content", reply))
                    while (history.size > 20) history.removeAt(0)
                    return reply
                } catch (e: Exception) {
                    Log.w(TAG, "${p.name}/$model failed: ${e.message}")
                    lastError = e
                }
            }
        }
        throw lastError ?: IllegalStateException("No AI model answered")
    }

    private fun runTurn(p: Provider, model: String, userText: String): String {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt()))
        history.forEach { messages.put(it) }
        messages.put(JSONObject().put("role", "user").put("content", userText))

        var useTools = true
        repeat(5) { // at most 5 tool rounds per question
            val body = JSONObject().put("model", model).put("messages", messages)
            if (useTools) body.put("tools", tools.schema()).put("tool_choice", "auto")
            val (code, text) = post(p, "/chat/completions", body)
            if (code == 400 && useTools) { useTools = false; return@repeat } // model can't do tools
            if (code !in 200..299) error("HTTP $code ${text.take(200)}")

            val msg = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val out = msg.optString("content").trim()
                if (out.isEmpty()) error("empty reply")
                return out
            }
            messages.put(msg) // keep as returned (Gemini needs its thought signature back)
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val args = try { JSONObject(fn.optString("arguments", "{}").ifBlank { "{}" }) }
                           catch (_: Exception) { JSONObject() }
                val result = try { tools.run(fn.getString("name"), args) }
                             catch (e: Exception) { "error: ${e.message}" }
                messages.put(JSONObject()
                    .put("role", "tool")
                    .put("tool_call_id", call.optString("id"))
                    .put("name", fn.getString("name"))
                    .put("content", result))
            }
        }
        error("too many tool rounds")
    }

    private fun post(p: Provider, path: String, body: JSONObject): Pair<Int, String> {
        val req = Request.Builder().url(p.base + path)
            .header("Authorization", "Bearer ${p.key}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { return it.code to (it.body?.string().orEmpty()) }
    }

    /** Picks fast chat models from the provider's own list (names change often), cached for a day. */
    private fun modelsFor(p: Provider): List<String> {
        val cacheKey = "models_${p.name}"
        val cached = prefs.cached(cacheKey).split("|")
        val ts = cached.firstOrNull()?.toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - ts < 24 * 3600_000L && cached.size > 1) return cached.drop(1)

        val ids = try {
            val req = Request.Builder().url(p.base + "/models").header("Authorization", "Bearer ${p.key}").build()
            http.newCall(req).execute().use { r ->
                val arr = JSONObject(r.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
                (0 until arr.length()).map { arr.getJSONObject(it).optString("id").removePrefix("models/") }
            }
        } catch (e: Exception) { emptyList() }

        val bad = listOf("tts", "image", "embed", "live", "audio", "vision", "omni", "veo", "imagen",
            "lyria", "genie", "robot", "aqa", "guard", "whisper", "transcribe", "computer", "native", "deep-research")
        val chat = ids.filter { id -> bad.none { id.lowercase().contains(it) } }
        val ranked = when (p.name) {
            "gemini" -> chat.filter { it.startsWith("gemini") }.sortedWith(compareBy<String>(
                { if (it.contains("flash-lite")) 0 else if (it.contains("flash")) 1 else 2 },
                { if (it.contains("preview") || it.contains("exp")) 1 else 0 },
                { -(Regex("\\d+(\\.\\d+)?").find(it)?.value?.toDoubleOrNull() ?: 0.0) }))
            else -> chat.sortedWith(compareBy<String>(
                { if (it.contains("versatile") || it.contains("gpt-oss-120b")) 0
                  else if (it.contains("instant") || it.contains("llama")) 1 else 2 }))
        }
        val fallback = if (p.name == "gemini") listOf("gemini-flash-lite-latest", "gemini-flash-latest")
                       else listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
        val result = (ranked.take(8) + fallback).distinct()
        if (ranked.isNotEmpty()) prefs.cache(cacheKey, (listOf(System.currentTimeMillis().toString()) + result).joinToString("|"))
        return result
    }
}
