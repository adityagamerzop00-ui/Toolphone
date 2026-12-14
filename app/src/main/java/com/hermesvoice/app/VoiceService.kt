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
 *   wake word (Vosk, offline) -> command (speech recognizer) -> Hermes API -> TTS -> back to wake word.
 */
class VoiceService : Service() {

    companion object {
        private const val TAG = "VoiceService"
        private const val CHANNEL_LISTEN = "listening"
        private const val CHANNEL_ALERT = "alerts"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "com.hermesvoice.app.STOP"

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
    private lateinit var speaker: Speaker
    private lateinit var command: CommandListener
    private var model: Model? = null
    private var wake: WakeWordEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var busy = false
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        hermes = HermesClient(prefs)
        speaker = Speaker(this)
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
                if (!ModelManager.isReady(this@VoiceService, prefs.language))
                    VoiceState.set("Downloading offline voice model (one time)…")
                val dir = withContext(Dispatchers.IO) {
                    ModelManager.ensure(this@VoiceService, prefs.language) { pct ->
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
        if (inlineCommand != null) {
            sendToHermes(inlineCommand)
            return
        }
        beep()
        VoiceState.set("Bolo… (listening for your command)")
        updateNotification("Listening for your command…")
        if (!command.isAvailable()) {
            speaker.speak("Speech recognition is not available on this phone.", prefs.language) { startWake() }
            return
        }
        // Small delay so the beep is not captured as speech.
        scope.launch {
            kotlinx.coroutines.delay(250)
            command.listen(prefs.language,
                onText = { text -> sendToHermes(text) },
                onFail = { reason ->
                    Log.i(TAG, "command fail $reason")
                    startWake()
                })
        }
    }

    private fun sendToHermes(text: String) {
        VoiceState.set("Hermes is working: \"$text\"")
        updateNotification("Working: $text")
        scope.launch {
            val reply = try {
                withContext(Dispatchers.IO) { hermes.ask(text) }
            } catch (e: Exception) {
                Log.e(TAG, "hermes", e)
                if (prefs.language.startsWith("hi"))
                    "Hermes se connect nahi ho paaya. Check karo ki Termux mein hermes gateway chal raha hai."
                else "I couldn't reach Hermes. Make sure hermes gateway is running."
            }
            VoiceState.exchange(text, reply)
            updateNotification("Speaking…")
            speaker.speak(reply, prefs.language) {
                // TTS callback arrives on a binder thread; hop back to main.
                scope.launch { startWake() }
            }
        }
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
        wake?.stop()
        model?.close()
        speaker.shutdown()
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        VoiceState.set("Stopped")
        super.onDestroy()
    }
}
