package com.clarityguard.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional notification access: lets Danger page 1 show the
 * notification count/list. NEVER dismisses anything - calls and
 * SMS notifications always come through (Sakib).
 */
class NotifService : NotificationListenerService() {

    override fun onListenerConnected() = refresh()
    override fun onNotificationPosted(sbn: StatusBarNotification?) = refresh()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refresh()

    private fun refresh() {
        try {
            val lines = (activeNotifications ?: emptyArray())
                .filter { it.packageName != packageName && !it.isOngoing }
                .sortedByDescending { it.postTime }
                .take(10)
                .map { sbn ->
                    val ex = sbn.notification.extras
                    val title = ex.getCharSequence("android.title")
                        ?.toString()?.replace("|", " ")?.replace("\n", " ")
                        ?: ""
                    "${sbn.packageName}|$title"
                }
            Prefs.setNotifications(this, lines)
        } catch (e: Exception) {
            Prefs.recordError(this, "notifListener", e)
        }
    }
}
