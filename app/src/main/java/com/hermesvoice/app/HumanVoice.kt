package com.hermesvoice.app

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * Natural, human-sounding voice from Gemini text-to-speech (free tier, user's own key).
 * Returns a complete WAV file. Falls back across TTS models because names change often.
 */
class HumanVoice(private val prefs: Prefs) {

    companion object { private const val TAG = "HumanVoice"
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta" }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Blocking. Call from Dispatchers.IO. */
    fun synthesize(text: String): ByteArray {
        val key = prefs.geminiKey
        require(key.isNotEmpty()) { "no Gemini key" }
        var last: Exception? = null
        for (model in models(key).take(3)) {
            try { return callModel(key, model, text) }
            catch (e: Exception) { Log.w(TAG, "$model: ${e.message}"); last = e }
        }
        throw last ?: IllegalStateException("no TTS model")
    }

    private fun callModel(key: String, model: String, text: String): ByteArray {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", text)))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", prefs.voiceName)))))
        val req = Request.Builder().url("$BASE/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("HTTP ${r.code} ${s.take(160)}")
            val parts = JSONObject(s).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            for (i in 0 until parts.length()) {
                val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
                val bytes = Base64.decode(inline.getString("data"), Base64.DEFAULT)
                if (bytes.size > 4 && String(bytes, 0, 4) == "RIFF") return bytes
                val rate = Regex("rate=(\\d+)").find(inline.optString("mimeType"))?.groupValues?.get(1)?.toInt() ?: 24000
                return wav(bytes, rate)
            }
            error("no audio in reply")
        }
    }

    private fun models(key: String): List<String> {
        val cached = prefs.cached("tts_models")
        if (cached.isNotEmpty()) return cached.split("|")
        val names = try {
            http.newCall(Request.Builder().url("$BASE/models?pageSize=200").header("x-goog-api-key", key).build())
                .execute().use { r ->
                    val arr = JSONObject(r.body?.string().orEmpty()).optJSONArray("models") ?: JSONArray()
                    (0 until arr.length()).map { arr.getJSONObject(it).optString("name").removePrefix("models/") }
                        .filter { it.contains("tts") }
                }
        } catch (_: Exception) { emptyList() }
        val ranked = names.sortedWith(compareBy<String>(
            { if (it.contains("flash-lite")) 0 else if (it.contains("flash")) 1 else 2 },
            { if (it.contains("preview")) 1 else 0 }))
        val result = (ranked + listOf("gemini-2.5-flash-preview-tts")).distinct()
        if (ranked.isNotEmpty()) prefs.cache("tts_models", result.joinToString("|"))
        return result
    }

    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }
}
