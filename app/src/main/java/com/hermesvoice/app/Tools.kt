package com.hermesvoice.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Real actions the built-in brain can take on the phone. */
class Tools(
    private val context: Context,
    private val prefs: Prefs,
    private val onEndConversation: () -> Unit = {},
) {

    fun schema(): JSONArray = JSONArray()
        .put(fn("set_reminder", "Set a reminder that will be spoken aloud and shown as a notification.",
            props("text" to str("What to remind about"),
                  "minutes_from_now" to num("Minutes from now. Use this OR at_time."),
                  "at_time" to str("Clock time today/tomorrow in 24h HH:mm, e.g. 18:30")),
            listOf("text")))
        .put(fn("open_app", "Open an installed app by its name, e.g. WhatsApp, Instagram, Camera.",
            props("name" to str("App name")), listOf("name")))
        .put(fn("youtube", "Open YouTube and search or play something.",
            props("query" to str("What to search on YouTube")), listOf("query")))
        .put(fn("google_search", "Open a Google search in the browser for the user to see.",
            props("query" to str("Search text")), listOf("query")))
        .put(fn("flashlight", "Turn the phone torch on or off.",
            props("on" to JSONObject().put("type", "boolean")), listOf("on")))
        .put(fn("remember", "Save a fact about the user to remember in future conversations.",
            props("fact" to str("The fact, short")), listOf("fact")))
        .put(fn("end_conversation", "End the current conversation; go back to waiting for the wake word.",
            JSONObject(), emptyList()))

    fun run(name: String, a: JSONObject): String = when (name) {
        "set_reminder" -> setReminder(a)
        "open_app" -> openApp(a.optString("name"))
        "youtube" -> view("https://www.youtube.com/results?search_query=" + Uri.encode(a.optString("query")))
        "google_search" -> view("https://www.google.com/search?q=" + Uri.encode(a.optString("query")))
        "flashlight" -> torch(a.optBoolean("on", true))
        "remember" -> { prefs.addMemory(a.optString("fact")); "saved" }
        "end_conversation" -> { onEndConversation(); "ok, conversation will end after your goodbye" }
        else -> "unknown tool"
    }

    private fun setReminder(a: JSONObject): String {
        val text = a.optString("text").ifBlank { "Reminder" }
        val cal = Calendar.getInstance()
        val at = a.optString("at_time")
        if (a.has("minutes_from_now") && !a.isNull("minutes_from_now")) {
            cal.add(Calendar.SECOND, (a.optDouble("minutes_from_now", 1.0) * 60).toInt().coerceAtLeast(5))
        } else if (Regex("\\d{1,2}:\\d{2}").matches(at)) {
            val (h, m) = at.split(":").map { it.toInt() }
            cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, m); cal.set(Calendar.SECOND, 0)
            if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        } else return "error: give minutes_from_now or at_time"

        val pi = PendingIntent.getBroadcast(context, (System.currentTimeMillis() % 100000).toInt(),
            Intent(context, ReminderReceiver::class.java).putExtra("text", text),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val am = context.getSystemService(AlarmManager::class.java)
        val exactOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exactOk) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
        val whenText = SimpleDateFormat("h:mm a, EEE", Locale.ENGLISH).format(Date(cal.timeInMillis))
        return "reminder set for $whenText"
    }

    private fun openApp(name: String): String {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        val q = name.lowercase().trim()
        val hit = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
            ?: apps.firstOrNull { q.contains(it.loadLabel(pm).toString().lowercase()) }
            ?: return "app '$name' not found on this phone"
        val launch = pm.getLaunchIntentForPackage(hit.activityInfo.packageName) ?: return "can't open it"
        return start(launch, "opened ${hit.loadLabel(pm)}")
    }

    private fun view(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "opened")

    private fun start(i: Intent, ok: String): String = try {
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ok
    } catch (e: Exception) {
        "could not open (allow 'Display over other apps' for this app): ${e.message}"
    }

    private fun torch(on: Boolean): String = try {
        val cm = context.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.first {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        cm.setTorchMode(id, on)
        if (on) "torch on" else "torch off"
    } catch (e: Exception) { "torch error: ${e.message}" }

    // --- tiny JSON-schema helpers ---
    private fun fn(name: String, desc: String, params: JSONObject, required: List<String>) =
        JSONObject().put("type", "function").put("function", JSONObject()
            .put("name", name).put("description", desc)
            .put("parameters", JSONObject().put("type", "object")
                .put("properties", params).put("required", JSONArray(required))))
    private fun props(vararg p: Pair<String, JSONObject>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun num(d: String) = JSONObject().put("type", "number").put("description", d)

    @Suppress("unused")
    private fun hasPkg(pkg: String) = try { context.packageManager.getPackageInfo(pkg, 0); true }
        catch (_: PackageManager.NameNotFoundException) { false }
}
