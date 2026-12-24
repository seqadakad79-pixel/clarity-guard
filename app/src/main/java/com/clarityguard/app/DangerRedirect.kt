package com.clarityguard.app

import android.app.Activity
import android.content.Intent

/**
 * Danger Lock total lockdown (v1.3.2): while Danger Lock is active,
 * NOTHING else in the app may open - no Home/Block/Security/Settings,
 * no top menu, no picker. Every other activity redirects here first.
 * There is no exit, not even with the PIN; only the timer ending
 * restores the normal app.
 */
object DangerRedirect {
    /** Returns true if the caller must stop (redirect issued). */
    fun redirectIfDanger(activity: Activity): Boolean {
        if (!Prefs.dangerLockActive(activity)) return false
        try {
            val intent = Intent(activity, DangerLockActivity::class.java)
            intent.addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            activity.startActivity(intent)
        } catch (e: Exception) {
            Prefs.recordError(activity, "dangerRedirect", e)
        }
        activity.finish()
        return true
    }
}
