package com.clarityguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            // Protection state is persisted in SharedPreferences; the
            // Accessibility Service restarts with the system. Nothing else
            // needs to run at boot, but touching prefs keeps state warm.
            Prefs.isProtectionEnabled(context)
        }
    }
}
