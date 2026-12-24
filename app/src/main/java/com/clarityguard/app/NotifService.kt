package com.clarityguard.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional notification access: lets Danger page 1 show the
 * notification count/list. NEVER dismisses anything - calls and
 * SMS notifications always come through (Sakib).
 * v3.2: throttled - chat apps post/remove notifications in
 * bursts; refreshing (full activeNotifications scan + prefs
 * write) on every single one added main-thread load.
 */
class NotifService : NotificationListenerService() {

    private var lastRefreshAt = 0L
    private var pending = false
    private val handler = android.os.Handler(
        android.os.Looper.getMainLooper()
    )

    override fun onListenerConnected() {
        instance = this
        if (Prefs.dangerActive(this)) refresh(force = true)
    }
    override fun onNotificationPosted(sbn: StatusBarNotification?) =
        refresh()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) =
        refresh()

    private fun refresh(force: Boolean = false) {
        // v3.2: Danger OFF = no scan, no prefs write, no load.
        if (!Prefs.dangerActive(this)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshAt < 3_000L) {
            if (!pending) {
                pending = true
                handler.postDelayed({
                    pending = false
                    refresh(force = true)
                }, 3_000L)
            }
            return
        }
        lastRefreshAt = now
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

    companion object {
        @Volatile private var instance: NotifService? = null

        fun refreshNow() {
            instance?.refresh(force = true)
        }
    }
}
