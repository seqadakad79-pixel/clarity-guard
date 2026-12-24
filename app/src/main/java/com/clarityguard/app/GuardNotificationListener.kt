package com.clarityguard.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional (v1.3.7): if the user grants Notification access, dismiss
 * notifications from non-allowed apps while Danger Lock runs, so a
 * blocked app cannot pull the user out through a notification tap.
 * Without the grant this service never runs and nothing changes.
 */
class GuardNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            val pkg = sbn?.packageName ?: return
            if (!Prefs.dangerLockActive(this)) return
            if (pkg == packageName) return
            if (Prefs.dangerWhitelist(this).contains(pkg)) return
            if (DangerEnforcer.essentials(this).contains(pkg)) return
            cancelNotification(sbn.key)
            Prefs.recordNavEvent(this, "notification dismissed: $pkg")
        } catch (e: Exception) {
            // Never crash SystemUI's notification pipeline for this.
        }
    }
}
