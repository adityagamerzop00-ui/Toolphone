package com.hermesvoice.app

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** What the on-phone Hermes is doing, for the screen. */
object HermesState {
    private val _status = MutableStateFlow("Hermes: not installed")
    val status: StateFlow<String> = _status
    fun set(s: String) { _status.value = s }
}

/**
 * Runs the real Hermes Agent on the phone, with no Termux.
 *
 * The app carries proot (from Termux packages, GPL-2.0, see NOTICE) as native libs, downloads a small
 * Ubuntu arm64 base system into its private storage, installs Hermes there with the official installer,
 * and starts `hermes gateway` (OpenAI-compatible API on 127.0.0.1:8642). The voice side then talks to it
 * through [HermesClient], exactly like a server.
 */
class HermesRuntime(private val context: Context) {

    companion object {
        const val PORT = 18642 // own port, so a Termux Hermes on 8642 never clashes
        private val ROOTFS_URLS = listOf(
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.4-base-arm64.tar.gz",
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-arm64.tar.gz")
        private const val INSTALLER = "https://hermes-agent.nousresearch.com/install.sh"
    }

    private val prefs = Prefs(context)
    val home = File(context.filesDir, "hermes")
    val rootfs = File(home, "rootfs")
    val logFile = File(home, "hermes.log")
    private val nativeDir = context.applicationInfo.nativeLibraryDir
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(2, TimeUnit.MINUTES).build()

    fun supported(): Boolean =
        Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") && File(nativeDir, "libproot.so").exists()

    private fun systemReady() = File(rootfs, "usr/bin/apt-get").exists() && File(rootfs, ".hv-system").exists()
    fun installed() = File(rootfs, "root/.hv-installed").exists() && File(rootfs, "root/.local/bin/hermes").exists()

    /** Full first-time setup. Blocking, takes several minutes. Safe to call again after a failure. */
    fun install() {
        home.mkdirs()
        if (!systemReady()) {
            downloadAndExtractRootfs()
        }
        prepareSystemFiles()
        if (!installed()) {
            HermesState.set("Hermes: installing (5-15 min, keep internet on)…")
            val script = """
                set -e
                export DEBIAN_FRONTEND=noninteractive
                echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/01-hv
                apt-get update
                apt-get install -y --no-install-recommends ca-certificates curl git xz-utils libatomic1 procps less
                curl -fsSL $INSTALLER -o /root/hermes-install.sh
                bash /root/hermes-install.sh --skip-setup --skip-browser --skip-computer-use </dev/null
                test -x /root/.local/bin/hermes
                touch /root/.hv-installed
            """.trimIndent()
            val code = runBlocking(script) { line -> if (line.isNotBlank()) HermesState.set("Hermes setup: ${line.take(80)}") }
            if (code != 0 || !installed()) error("Hermes install failed (code $code). See log.")
        }
        HermesState.set("Hermes: installed")
    }

    private fun downloadAndExtractRootfs() {
        rootfs.deleteRecursively()
        rootfs.mkdirs()
        val tmp = File(home, "rootfs.tar.gz")
        var lastErr: Exception? = null
        for (url in ROOTFS_URLS) {
            try {
                HermesState.set("Hermes: downloading Linux base…")
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    val total = r.body!!.contentLength()
                    var done = 0L
                    r.body!!.byteStream().use { input ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                if (total > 0 && done % (2 shl 20) < buf.size)
                                    HermesState.set("Hermes: downloading Linux base ${done * 100 / total}%")
                            }
                        }
                    }
                }
                lastErr = null
                break
            } catch (e: Exception) { lastErr = e }
        }
        lastErr?.let { throw it }
        HermesState.set("Hermes: unpacking Linux base…")
        extract(tmp, rootfs)
        tmp.delete()
        File(rootfs, ".hv-system").writeText("ok")
    }

    private fun extract(archive: File, dest: File) {
        val destPath = dest.canonicalPath
        val hardLinks = ArrayList<Pair<File, File>>()
        TarArchiveInputStream(GZIPInputStream(BufferedInputStream(archive.inputStream(), 1 shl 16))).use { tar ->
            while (true) {
                val e: TarArchiveEntry = tar.nextEntry ?: break
                val name = e.name.removePrefix("./")
                if (name.isEmpty()) continue
                val out = File(dest, name)
                if (!out.canonicalPath.startsWith(destPath) && !e.isSymbolicLink) continue
                when {
                    e.isDirectory -> out.mkdirs()
                    e.isSymbolicLink -> {
                        out.parentFile?.mkdirs()
                        out.delete()
                        try { Os.symlink(e.linkName, out.path) } catch (_: Exception) {}
                    }
                    e.isLink -> hardLinks += out to File(dest, e.linkName.removePrefix("./"))
                    e.isFile -> {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { tar.copyTo(it) }
                        val mode = e.mode
                        if (mode and 0b001001001 != 0) out.setExecutable(true, false)
                        out.setReadable(true, false)
                    }
                    else -> {} // device nodes etc. are provided by proot binds
                }
            }
        }
        for ((link, target) in hardLinks) {
            try {
                link.parentFile?.mkdirs()
                target.copyTo(link, overwrite = true)
                if (target.canExecute()) link.setExecutable(true, false)
            } catch (_: Exception) {}
        }
    }

    private fun prepareSystemFiles() {
        File(rootfs, "etc").mkdirs()
        val resolv = File(rootfs, "etc/resolv.conf")
        resolv.delete() // may be a dangling symlink in the base image
        resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        File(rootfs, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        File(rootfs, "tmp").apply { mkdirs(); setWritable(true, false) }
        File(rootfs, "root").mkdirs()
    }

    /** Writes keys into ~/.hermes/.env inside the Linux system. */
    fun writeEnv() {
        val env = File(rootfs, "root/.hermes/.env")
        env.parentFile?.mkdirs()
        val wanted = linkedMapOf(
            "API_SERVER_ENABLED" to "true",
            "API_SERVER_HOST" to "127.0.0.1",
            "API_SERVER_PORT" to PORT.toString(),
            "API_SERVER_KEY" to prefs.localKey)
        if (prefs.geminiKey.isNotEmpty()) { wanted["GEMINI_API_KEY"] = prefs.geminiKey; wanted["GOOGLE_API_KEY"] = prefs.geminiKey }
        if (prefs.groqKey.isNotEmpty()) wanted["GROQ_API_KEY"] = prefs.groqKey
        if (prefs.tavilyKey.isNotEmpty()) wanted["TAVILY_API_KEY"] = prefs.tavilyKey
        val kept = if (env.exists()) env.readLines().filter { line ->
            val k = line.substringBefore("=").trim()
            k.isNotEmpty() && k !in wanted.keys
        } else emptyList()
        env.writeText((kept + wanted.map { "${it.key}=${it.value}" }).joinToString("\n") + "\n")
    }

    /** Script that configures the model and runs the gateway in the foreground. */
    fun gatewayScript(model: String): String = """
        cd /root
        hermes config set model.provider gemini >/dev/null 2>&1 || true
        hermes config set model.default "$model" >/dev/null 2>&1 || true
        exec hermes gateway
    """.trimIndent()

    /** Starts a command inside the Linux system. Output goes to [logFile]. */
    fun start(script: String): Process {
        val pb = ProcessBuilder(command(script)).redirectErrorStream(true)
        pb.environment().apply {
            put("PROOT_LOADER", "$nativeDir/libproot-loader.so")
            put("PROOT_TMP_DIR", context.cacheDir.absolutePath)
            put("LD_LIBRARY_PATH", nativeDir)
        }
        return pb.start()
    }

    /** Runs a script to the end, streaming lines to the log and [onLine]. Returns the exit code. */
    fun runBlocking(script: String, onLine: (String) -> Unit = {}): Int {
        val p = start(script)
        appendLog("\n==== ${java.util.Date()} ====\n")
        p.inputStream.bufferedReader().forEachLine { line -> appendLog(line + "\n"); onLine(line) }
        return p.waitFor()
    }

    fun pipeToLog(p: Process) {
        Thread {
            try { p.inputStream.bufferedReader().forEachLine { appendLog(it + "\n") } } catch (_: Exception) {}
        }.start()
    }

    @Synchronized
    fun appendLog(s: String) {
        try {
            if (logFile.length() > 2_000_000) logFile.writeText(logFile.readText().takeLast(500_000))
            logFile.appendText(s)
        } catch (_: Exception) {}
    }

    fun lastLog(lines: Int = 30): String =
        try { logFile.readLines().takeLast(lines).joinToString("\n") } catch (_: Exception) { "" }

    private fun command(script: String): List<String> = listOf(
        "$nativeDir/libproot.so",
        "--kill-on-exit", "--link2symlink", "-0",
        "-r", rootfs.absolutePath,
        "-b", "/dev", "-b", "/proc", "-b", "/sys",
        "-b", "${File(rootfs, "tmp").absolutePath}:/dev/shm",
        "-w", "/root",
        "/usr/bin/env", "-i",
        "HOME=/root", "USER=root", "LANG=C.UTF-8", "TERM=xterm-256color", "TMPDIR=/tmp",
        "PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "/bin/bash", "-c", script)
}
