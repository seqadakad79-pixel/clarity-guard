package com.clarityguard.app

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Device Admin: uninstall protection during Danger (optional). */
class DeviceAdminReceiver : DeviceAdminReceiver()

/**
 * Boot resume: Danger end time is persisted, off-time counts. If the
 * timer is still running after restart, go straight to the Danger
 * screen; if it expired while off, nothing happens (lock is over).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        try {
            if (Prefs.dangerActive(ctx)) {
                ctx.startActivity(
                    Intent(ctx, DangerHomeActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                )
            } else {
                // Danger OFF (incl. expired while off, cleared by
                // dangerActive): boot stays passive (v2.6).
                Prefs.recordOffLaunchBlocked(ctx, "boot-off")
            }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "boot", e)
        }
    }
}
