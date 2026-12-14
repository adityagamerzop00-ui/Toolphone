package com.hermesvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model

/**
 * The 24x7 loop, as a microphone foreground service (keeps the mic while the phone is locked):
 *   wake word (Vosk, offline) -> conversation mode (speech recognizer, no wake word needed for
 *   [Prefs.activeMinutes]) -> brain (built-in AI or Hermes) -> spoken reply -> back to wake word.
 */
class VoiceService : Service() {

    companion object {
        private const val TAG = "VoiceService"
        private const val CHANNEL_LISTEN = "listening"
        private const val CHANNEL_ALERT = "alerts"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "com.hermesvoice.app.STOP"
        const val ACTION_SPEAK = "com.hermesvoice.app.SPEAK"
        private val END_WORDS = listOf("bye", "goodbye", "stop", "bas", "bas karo", "chup", "so jao",
            "thank you", "thanks", "बस", "बस करो", "चुप", "सो जाओ", "रुक जाओ", "धन्यवाद", "बाय", "थैंक यू")

        fun start(context: Context) {
            context.startForegroundService(Intent(context, VoiceService::class.java))
        }
        fun stop(context: Context) {
            context.startService(Intent(context, VoiceService::class.java).setAction(ACTION_STOP))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: Prefs
    private lateinit var hermes: HermesClient
    private lateinit var brain: Brain
    private lateinit var speaker: Speaker
    private lateinit var command: CommandListener
    private var model: Model? = null
    private var wake: WakeWordEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var busy = false
    private var started = false
    /** Conversation mode: until this time, the user can talk without the wake word. */
    private var activeUntil = 0L
    private var endRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        hermes = HermesClient(prefs)
        brain = Brain(prefs, Tools(this, prefs) { endRequested = true })
        speaker = Speaker(this, prefs, scope)
        command = CommandListener(this)
        createChannels()
        LibVosk.setLogLevel(LogLevel.WARNINGS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SPEAK && started) {
            val text = intent.getStringExtra("text").orEmpty()
            if (!busy) {
                busy = true
                wake?.stop()
                speaker.speak(text, prefs.language) { startWake() }
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_SPEAK && !prefs.enabled) { stopSelf(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification("Listening for \"${prefs.wakeWords().firstOrNull()}\""),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
        } catch (e: Exception) {
            // Android blocks starting a mic service from the background (e.g. some boot cases).
            Log.w(TAG, "startForeground blocked", e)
            notifyTapToResume()
            stopSelf()
            return START_NOT_STICKY
        }
        if (prefs.brain == "local") HermesService.start(this)
        if (!started) {
            started = true
            acquireWakeLock()
            loadModelAndListen()
        }
        return START_STICKY
    }

    private fun loadModelAndListen() {
        scope.launch {
            try {
                if (!ModelManager.isReady(this@VoiceService, prefs.wakeModelLanguage()))
                    VoiceState.set("Downloading offline voice model (one time)…")
                val dir = withContext(Dispatchers.IO) {
                    ModelManager.ensure(this@VoiceService, prefs.wakeModelLanguage()) { pct ->
                        VoiceState.set("Downloading voice model… $pct%")
                    }
                }
                model = withContext(Dispatchers.IO) { Model(dir.absolutePath) }
                startWake()
            } catch (e: Exception) {
                Log.e(TAG, "model", e)
                VoiceState.set("Model error: ${e.message}. Check internet and restart.")
            }
        }
    }

    private fun startWake() {
        val m = model ?: return
        busy = false
        try {
            if (wake == null) {
                wake = WakeWordEngine(m, prefs.wakeWords(),
                    onWake = { inline -> onWakeHeard(inline) },
                    onFailure = { e ->
                        Log.e(TAG, "wake", e)
                        VoiceState.set("Mic error, retrying…")
                        scope.launch { kotlinx.coroutines.delay(2000); startWake() }
                    })
            }
            wake?.start()
            val name = prefs.wakeWords().firstOrNull().orEmpty()
            VoiceState.set("Listening for \"$name\"")
            updateNotification("Listening for \"$name\"")
        } catch (e: Exception) {
            Log.e(TAG, "startWake", e)
            VoiceState.set("Could not open mic: ${e.message}")
        }
    }

    private fun onWakeHeard(inlineCommand: String?) {
        if (busy) return
        busy = true
        wake?.stop() // free the mic
        endRequested = false
        activeUntil = System.currentTimeMillis() + prefs.activeMinutes * 60_000L
        if (inlineCommand != null) { handle(inlineCommand); return }
        beep()
        if (!command.isAvailable()) {
            speaker.speak("Speech recognition is not available on this phone.", prefs.language) { startWake() }
            return
        }
        scope.launch { kotlinx.coroutines.delay(250); listenForCommand(quiet = false) }
    }

    private fun conversationActive() = System.currentTimeMillis() < activeUntil

    /** Listens for the next thing the user says. Loops quietly while conversation mode is on. */
    private fun listenForCommand(quiet: Boolean) {
        val left = ((activeUntil - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
        VoiceState.set(if (quiet) "Active — bas bolo (${left + 1} min)" else "Bolo… (listening)")
        updateNotification(if (quiet) "Active — just talk, no wake word needed" else "Listening for your command…")
        command.listen(prefs.language, quiet,
            onText = { text -> handle(text) },
            onFail = { reason ->
                Log.i(TAG, "command: $reason")
                if (conversationActive()) {
                    val wait = if (reason == "nomatch") 150L else 1000L
                    scope.launch { kotlinx.coroutines.delay(wait); if (busy) listenForCommand(quiet = true) }
                } else endConversation()
            })
    }

    private fun handle(text: String) {
        val t = text.trim().lowercase().trimEnd('.', '!', '?', '।')
        if (END_WORDS.any { t == it || t == "ok $it" || t == "okay $it" }) {
            val bye = if (prefs.language.startsWith("hi")) "ठीक है, जब ज़रूरत हो बुला लेना।" else "Okay, call me when you need me."
            speaker.speak(bye, prefs.language) { endConversation() }
            return
        }
        VoiceState.set("Soch raha hoon: \"$text\"")
        updateNotification("Thinking: $text")
        scope.launch {
            val reply = try {
                withContext(Dispatchers.IO) {
                    if (prefs.usesHermes()) hermes.ask(text) else brain.ask(text)
                }
            } catch (e: Exception) {
                Log.e(TAG, "brain", e)
                errorLine(e)
            }
            VoiceState.exchange(text, reply)
            updateNotification(reply.take(120))
            speaker.speak(reply, prefs.language) {
                if (endRequested) { endConversation(); return@speak }
                activeUntil = maxOf(activeUntil, System.currentTimeMillis() + prefs.activeMinutes * 60_000L)
                if (conversationActive()) listenForCommand(quiet = true) else endConversation()
            }
        }
    }

    private fun errorLine(e: Exception): String {
        val hi = prefs.language.startsWith("hi")
        val m = e.message.orEmpty()
        return when {
            prefs.brain == "local" ->
                if (hi) "Hermes abhi start ho raha hai ya band hai, app khol ke dekho." else "Hermes on the phone isn't ready yet, please check the app."
            prefs.brain == "hermes" ->
                if (hi) "Hermes server se connect nahi ho paaya." else "I couldn't reach the Hermes server."
            m.contains("429") ->
                if (hi) "Free limit abhi khatam ho gayi hai, thodi der baad try karo." else "The free limit is used up for now, try again in a bit."
            m.contains("401") || m.contains("403") ->
                if (hi) "API key galat lag rahi hai, ek baar app mein check karo." else "The API key looks wrong, please check it in the app."
            else -> if (hi) "Internet ya AI se connect nahi ho paaya, phir se bolo." else "I couldn't reach the AI, please try again."
        }
    }

    private fun endConversation() {
        activeUntil = 0L
        endRequested = false
        command.cancel()
        brain.resetConversation()
        startWake()
    }

    private fun beep() {
        try {
            ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (_: Exception) {}
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HermesVoice::listen").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LISTEN, "Listening", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while the assistant listens for your wake word" })
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Alerts", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun buildNotification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_LISTEN)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun notifyTapToResume() {
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Tap to resume listening")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }

    override fun onDestroy() {
        command.cancel()
        command.unmute()
        wake?.stop()
        model?.close()
        speaker.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        VoiceState.set("Stopped")
        super.onDestroy()
    }
}
