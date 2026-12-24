package com.clarityguard.app

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * All Danger Lock state. Device-protected storage so the lock is
 * readable before first unlock after a restart (Direct Boot). The
 * credential-storage fallback is never cached: caching it once made
 * UI and service read different stores (empty whitelist).
 * Keys keep v1 names so an in-place upgrade retains whitelist/PIN.
 */
object Prefs {
    private const val NAME = "clarity_guard"
    @Volatile private var cached: SharedPreferences? = null

    fun prefs(ctx: Context): SharedPreferences {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val created = try {
                ctx.createDeviceProtectedStorageContext()
                    .getSharedPreferences(NAME, Context.MODE_PRIVATE)
            } catch (e: Exception) {
                return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            }
            cached = created
            return created
        }
    }

    // ---- Danger Lock core state ----
    fun dangerEnd(ctx: Context): Long = prefs(ctx).getLong("danger_end", 0L)
    fun dangerUnlimited(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_unlimited", false)
    fun dangerStartedAt(ctx: Context): Long =
        prefs(ctx).getLong("danger_started_at", 0L)
    fun dangerActive(ctx: Context): Boolean =
        dangerUnlimited(ctx) ||
            System.currentTimeMillis() < dangerEnd(ctx)
    fun dangerTotalMs(ctx: Context): Long =
        prefs(ctx).getLong("danger_total_ms", 0L)

    fun startDanger(ctx: Context, minutes: Long) {
        // No time limit (Sakib): any minutes/hours/days. The bound
        // below is only an overflow guard (100 years), not a cap.
        val total = minutes.coerceIn(1L, 52_560_000L) * 60_000L
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", false)
            .putLong("danger_started_at", System.currentTimeMillis())
            .putLong("danger_end", System.currentTimeMillis() + total)
            .putLong("danger_total_ms", total)
            .putLong("warned_end_for", 0L)
            .commit() // commit: service must see it immediately
    }

    /** Unlimited: no end time. PIN entry is the ONLY exit. */
    fun startDangerUnlimited(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", true)
            .putLong("danger_started_at", System.currentTimeMillis())
            .putLong("danger_end", 0L)
            .putLong("danger_total_ms", 0L)
            .putInt("pin_fail_count", 0)
            .putLong("pin_lockout_until", 0L)
            .commit()
    }

    fun endDanger(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", false)
            .putLong("danger_end", 0L)
            .putInt("pin_fail_count", 0)
            .putLong("pin_lockout_until", 0L)
            .commit()
    }

    // PIN exit rate limit: delay grows with each wrong attempt.
    fun pinLockoutUntil(ctx: Context): Long =
        prefs(ctx).getLong("pin_lockout_until", 0L)
    fun recordPinFail(ctx: Context): Long {
        val p = prefs(ctx)
        val fails = p.getInt("pin_fail_count", 0) + 1
        val delaySec = minOf(30L shl minOf(fails - 1, 5), 900L)
        val until = System.currentTimeMillis() + delaySec * 1000L
        p.edit().putInt("pin_fail_count", fails)
            .putLong("pin_lockout_until", until).commit()
        return delaySec
    }
    fun warnedEndFor(ctx: Context): Long =
        prefs(ctx).getLong("warned_end_for", 0L)
    fun markWarnedEnd(ctx: Context, end: Long) {
        prefs(ctx).edit().putLong("warned_end_for", end).commit()
    }

    fun whitelist(ctx: Context): Set<String> =
        HashSet(prefs(ctx).getStringSet("danger_whitelist", emptySet())
            ?: emptySet())
    fun setWhitelist(ctx: Context, set: Set<String>) {
        prefs(ctx).edit().putStringSet("danger_whitelist", HashSet(set))
            .commit()
    }

    // ---- PIN (required to START when set; never an exit) ----
    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
            .joinToString("") { "%02x".format(it) }
    fun hasPin(ctx: Context): Boolean =
        prefs(ctx).getString("pin_hash", null) != null
    fun setPin(ctx: Context, pin: String) {
        prefs(ctx).edit().putString("pin_hash", hash(pin)).commit()
    }
    fun verifyPin(ctx: Context, pin: String): Boolean {
        val stored = prefs(ctx).getString("pin_hash", null) ?: return true
        return stored == hash(pin)
    }

    // ---- Options ----
    fun pinScreen(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_pin_screen", false)
    fun setPinScreen(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("danger_pin_screen", v).commit()
    }
    fun allowSms(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_allow_sms", true)
    fun setAllowSms(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("danger_allow_sms", v).commit()
    }

    // ---- Widgets (Danger page 2) ----
    fun widgetIds(ctx: Context): Set<Int> =
        (prefs(ctx).getString("danger_widget_ids", "") ?: "")
            .split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
    fun setWidgetIds(ctx: Context, ids: Set<Int>) {
        prefs(ctx).edit()
            .putString("danger_widget_ids", ids.joinToString(","))
            .commit()
    }

    // ---- Quick-toggle panel grace / data intent ----
    // Set only by tapping our own Data/Wi-Fi tile. The system panel is
    // exempt from blocking inside this window; nothing else is.
    fun grantPanelGrace(ctx: Context) {
        prefs(ctx).edit()
            .putLong("panel_grace_until", System.currentTimeMillis() + 45_000L)
            .commit()
    }
    fun panelGraceActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("panel_grace_until", 0L)
    fun grantDataIntent(ctx: Context) {
        prefs(ctx).edit()
            .putLong("data_toggle_until", System.currentTimeMillis() + 8_000L)
            .commit()
    }
    fun dataIntentActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("data_toggle_until", 0L)
    fun clearDataIntent(ctx: Context) {
        prefs(ctx).edit().putLong("data_toggle_until", 0L).commit()
    }

    // ---- Diagnostics (minimal) ----
    fun recordHeartbeat(ctx: Context) {
        prefs(ctx).edit()
            .putLong("diag_heartbeat", System.currentTimeMillis()).apply()
    }
    fun heartbeatAgeMs(ctx: Context): Long {
        val at = prefs(ctx).getLong("diag_heartbeat", 0L)
        return if (at == 0L) -1L else System.currentTimeMillis() - at
    }
    fun recordBlocked(ctx: Context, pkg: String) {
        val p = prefs(ctx)
        p.edit().putString("diag_last_blocked", pkg)
            .putLong("diag_last_blocked_at", System.currentTimeMillis())
            .putInt("diag_escape_count", p.getInt("diag_escape_count", 0) + 1)
            .apply()
    }
    fun lastBlocked(ctx: Context): String =
        prefs(ctx).getString("diag_last_blocked", "") ?: ""
    fun escapeCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_escape_count", 0)
    fun recordError(ctx: Context, where: String, e: Exception) {
        try {
            prefs(ctx).edit()
                .putString("diag_error", where + ": " + (e.message ?: e.toString()))
                .apply()
        } catch (ignored: Exception) {}
    }
    fun lastError(ctx: Context): String =
        prefs(ctx).getString("diag_error", "") ?: ""
}
