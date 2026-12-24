package com.clarityguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // On boot and on the focus-end alarm: re-apply launcher icon
        // visibility (hidden only while Focus Lock is still running,
        // restored as soon as it has ended).
        Prefs.applyLauncherVisibility(context)
    }
}
