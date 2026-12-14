package com.hermesvoice.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** Fires a reminder: high-priority notification, and speaks it if the voice service is running. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: "Reminder"
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify((System.currentTimeMillis() % 100000).toInt(),
            NotificationCompat.Builder(context, "reminders")
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Reminder")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())

        val spoken = if (Prefs(context).language.startsWith("hi")) "याद दिला रहा हूँ: $text" else "Reminder: $text"
        try {
            context.startService(Intent(context, VoiceService::class.java)
                .setAction(VoiceService.ACTION_SPEAK).putExtra("text", spoken))
        } catch (_: Exception) { /* service not allowed now; the notification still shows */ }
    }
}
