package com.clarityguard.app

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Boot / time-change / watchdog / auto-lock receiver. On every trigger it
 * immediately restores the correct state: launcher icon hidden only while
 * Focus Lock runs, focus-end alarm, watchdog and daily Auto Lock re-armed.
 * Enforcement itself is done by the accessibility service (system-bound,
 * auto-restarts), so no foreground service is needed.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            if (intent?.action == "com.clarityguard.app.AUTO_LOCK") {
                if (Prefs.autoLockEnabled(context)) {
                    try {
                        val dpm = context.getSystemService(
                            Context.DEVICE_POLICY_SERVICE
                        ) as DevicePolicyManager
                        val admin = ComponentName(
                            context, DeviceAdminReceiver::class.java
                        )
                        if (dpm.isAdminActive(admin)) {
                            dpm.lockNow()
                            Prefs.recordBlock(context, "autolock")
                        } else {
                            Prefs.recordError(
                                context, "AutoLock",
                                Exception("Device Admin not active")
                            )
                        }
                    } catch (e: Exception) {
                        Prefs.recordError(context, "AutoLock", e)
                    }
                }
            }
            // After a flat-battery shutdown + charge + boot, Danger/Focus
            // end timestamps are still in prefs: icon, status bar and
            // alarms restore immediately; the accessibility service and
            // home launcher re-enforce until the timer ends. If the
            // timer expired while off, everything restores to normal.
            Prefs.applyLauncherVisibility(context)
            Prefs.applyDeviceOwnerState(context)
            Prefs.rearmFocusAlarm(context)
            Prefs.scheduleWatchdog(context)
            Prefs.rearmAutoLock(context)
        } catch (e: Exception) {
            Prefs.recordError(context, "BootReceiver", e)
        }
    }
}
