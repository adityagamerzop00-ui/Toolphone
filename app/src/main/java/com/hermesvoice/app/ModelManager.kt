package com.hermesvoice.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Downloads the small offline Vosk model on first use (~36-50 MB), so the APK stays small.
 * English (India) and Hindi models from alphacephei.com (Apache-2.0).
 */
object ModelManager {
    private const val BASE = "https://alphacephei.com/vosk/models/"

    fun modelName(language: String) =
        if (language.startsWith("hi")) "vosk-model-small-hi-0.22" else "vosk-model-small-en-in-0.4"

    fun modelDir(context: Context, language: String) =
        File(context.filesDir, "vosk/" + modelName(language))

    fun isReady(context: Context, language: String) =
        File(modelDir(context, language), ".ready").exists()

    /** Blocking. Call from a background thread. Returns the model folder. */
    fun ensure(context: Context, language: String, onProgress: (Int) -> Unit = {}): File {
        val name = modelName(language)
        val target = modelDir(context, language)
        if (File(target, ".ready").exists()) return target

        val root = File(context.filesDir, "vosk").apply { mkdirs() }
        val tmpZip = File(root, "$name.zip")
        val client = OkHttpClient()
        client.newCall(Request.Builder().url("$BASE$name.zip").build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Model download failed: HTTP ${resp.code}")
            val body = resp.body ?: error("Empty model download")
            val total = body.contentLength()
            body.byteStream().use { input ->
                tmpZip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
        }

        // Zip contains a top folder named like the model; unpack into filesDir/vosk/.
        target.deleteRecursively()
        ZipInputStream(tmpZip.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(root, entry.name)
                if (!out.canonicalPath.startsWith(root.canonicalPath)) continue // zip-slip guard
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        tmpZip.delete()
        if (!target.exists()) error("Model folder missing after unzip")
        File(target, ".ready").writeText("ok")
        return target
    }
}
