package com.clarityguard.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot / time-change / watchdog receiver. On every trigger it immediately
 * restores the correct state: launcher icon hidden only while Focus Lock
 * runs, focus-end alarm and watchdog re-armed. Enforcement itself is done
 * by the accessibility service (system-bound, auto-restarts), so no
 * foreground service is needed.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        Prefs.applyLauncherVisibility(context)
        Prefs.rearmFocusAlarm(context)
        Prefs.scheduleWatchdog(context)
    }
}
