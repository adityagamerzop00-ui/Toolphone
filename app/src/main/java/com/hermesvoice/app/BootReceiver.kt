package com.hermesvoice.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts listening after reboot or app update, if the user had it on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Prefs(context).enabled) return
        try {
            VoiceService.start(context)
        } catch (_: Exception) {
            // Some Android versions block mic services at boot; the service posts "Tap to resume".
        }
    }
}
