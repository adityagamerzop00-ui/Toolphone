package com.hermesvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the on-phone Hermes running: installs it the first time, then runs `hermes gateway`
 * and restarts it if it stops.
 */
class HermesService : Service() {

    companion object {
        private const val TAG = "HermesService"
        private const val CHANNEL = "hermes_runtime"
        private const val NOTIF_ID = 42
        const val ACTION_STOP = "stop"
        const val ACTION_RESTART = "restart"

        fun start(context: Context) {
            val i = Intent(context, HermesService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            } catch (e: Exception) { Log.w(TAG, "start blocked", e) }
        }
        fun restart(context: Context) {
            try { context.startService(Intent(context, HermesService::class.java).setAction(ACTION_RESTART)) }
            catch (_: Exception) { start(context) }
        }
        fun stop(context: Context) {
            try { context.startService(Intent(context, HermesService::class.java).setAction(ACTION_STOP)) }
            catch (_: Exception) {}
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var runtime: HermesRuntime
    private lateinit var prefs: Prefs
    private var job: Job? = null
    private var process: Process? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runtime = HermesRuntime(this)
        prefs = Prefs(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Hermes engine", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification("Hermes is starting…"),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground blocked", e)
            stopSelf(); return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> { killGateway(); job?.cancel(); HermesState.set("Hermes: stopped"); stopSelf(); return START_NOT_STICKY }
            ACTION_RESTART -> { killGateway(); job?.cancel(); job = null }
        }
        if (job?.isActive != true) job = scope.launch { runLoop() }
        return START_STICKY
    }

    private suspend fun runLoop() {
        if (!runtime.supported()) {
            HermesState.set("Hermes: this phone is not 64-bit ARM, use Built-in AI instead")
            return
        }
        if (prefs.geminiKey.isEmpty()) {
            HermesState.set("Hermes: add your free Gemini key first")
            update("Add your Gemini key in the app")
            return
        }
        acquireWakeLock()
        var backoff = 5_000L
        while (scope.isActive) {
            try {
                if (!runtime.installed()) {
                    update("Installing Hermes (first time only)…")
                    runtime.install()
                }
                runtime.writeEnv()
                val model = try { Brain(prefs, Tools(this, prefs)).agentModel() } catch (_: Exception) { "gemini-flash-latest" }
                HermesState.set("Hermes: starting ($model)…")
                update("Hermes starting…")
                val p = runtime.start(runtime.gatewayScript(model))
                process = p
                runtime.pipeToLog(p)
                val started = System.currentTimeMillis()
                // Watch health until the process ends.
                val client = HermesClient(prefs)
                var announced = false
                while (p.isAlive && scope.isActive) {
                    delay(3_000)
                    if (!announced && client.health()) {
                        announced = true
                        backoff = 5_000L
                        HermesState.set("Hermes: running on this phone ✓")
                        update("Hermes is running")
                    }
                }
                val code = try { p.exitValue() } catch (_: Exception) { -1 }
                if (!scope.isActive) break
                HermesState.set("Hermes stopped (code $code), restarting… ${runtime.lastLog(2).takeLast(80)}")
                if (System.currentTimeMillis() - started > 120_000) backoff = 5_000L
            } catch (e: Exception) {
                Log.e(TAG, "hermes", e)
                HermesState.set("Hermes error: ${e.message?.take(120)}. Retrying…")
                update("Hermes problem, retrying")
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(5 * 60_000L)
        }
    }

    private fun killGateway() {
        process?.let { p -> try { p.destroy(); Thread.sleep(500); if (p.isAlive) p.destroyForcibly() } catch (_: Exception) {} }
        process = null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hermesvoice:engine").apply {
            setReferenceCounted(false); acquire()
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Hermes engine")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun update(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    override fun onDestroy() {
        killGateway()
        scope.coroutineContext[Job]?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
