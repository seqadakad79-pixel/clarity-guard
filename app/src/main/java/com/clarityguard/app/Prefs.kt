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
    fun dangerStartedAt(ctx: Context): Long =
        prefs(ctx).getLong("danger_started_at", 0L)

    /**
     * v2.2: Unlimited REMOVED (Sakib), max 24h, no PIN exit. A legacy
     * unlimited lock from v2.1 converts once to end at start+24h
     * (already past = ended), so nobody stays trapped forever.
     */
    fun dangerUnlimited(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_unlimited", false)
    fun dangerActive(ctx: Context): Boolean =
        dangerUnlimited(ctx) ||
            System.currentTimeMillis() < dangerEnd(ctx)
    fun dangerTotalMs(ctx: Context): Long =
        prefs(ctx).getLong("danger_total_ms", 0L)

    fun startDanger(ctx: Context, minutes: Long) {
        // minutes <= 0 = Unlimited (v4.0, Sakib). Exit only via
        // website Unlock Request approved by admin. No PIN.
        val unlimited = minutes <= 0L
        val total = if (unlimited) 0L
            else minutes.coerceIn(1L, 1440L) * 60_000L
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", unlimited)
            .remove("unlock_requested_at")
            .putLong("danger_started_at", System.currentTimeMillis())
            .putLong("danger_end", if (unlimited) Long.MAX_VALUE / 4 else System.currentTimeMillis() + total)
            .putLong("danger_total_ms", total)
            .putLong("warned_end_for", 0L)
            .commit() // commit: service must see it immediately
    }

    fun endDanger(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", false)
            .putLong("danger_end", 0L)
            .remove("launch_pkg").remove("launch_until")
            .remove("panel_grace_until").remove("data_toggle_until")
            .commit()
    }

    /** Timer expired: clear every stale Danger flag (v2.2 P0). */
    fun clearStale(ctx: Context) = endDanger(ctx)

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

    // ---- Launch grace: user tapped an allowed app ----
    // For 10s the service must not bounce the launch (splash/ad
    // activities, transient system windows). Only a launcher,
    // Settings, Recents or a known non-allowed user app blocks.
    fun grantLaunchGrace(ctx: Context, pkg: String) {
        prefs(ctx).edit().putString("launch_pkg", pkg)
            .putLong("launch_until",
                System.currentTimeMillis() + 10_000L).commit()
    }
    fun launchGracePkg(ctx: Context): String =
        if (System.currentTimeMillis() <
            prefs(ctx).getLong("launch_until", 0L))
            prefs(ctx).getString("launch_pkg", "") ?: "" else ""

    // ---- Foreground trail (last 10 decisions, for diagnostics) ----
    fun recordTrail(ctx: Context, pkg: String, decision: String) {
        val p = prefs(ctx)
        val line = "$pkg -> $decision"
        val old = (p.getString("diag_trail", "") ?: "")
            .split("\n").filter { it.isNotEmpty() }
        if (old.lastOrNull() == line) return
        p.edit().putString("diag_trail",
            (old + line).takeLast(10).joinToString("\n")).apply()
    }
    fun trail(ctx: Context): String =
        prefs(ctx).getString("diag_trail", "") ?: ""

    // ---- Notifications (optional listener, never dismissed) ----
    fun setNotifications(ctx: Context, lines: List<String>) {
        prefs(ctx).edit()
            .putString("diag_notifications", lines.joinToString("\n"))
            .apply()
    }
    fun notifications(ctx: Context): List<Pair<String, String>> =
        (prefs(ctx).getString("diag_notifications", "") ?: "")
            .split("\n").filter { it.contains("|") }
            .map { it.substringBefore("|") to it.substringAfter("|") }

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



    // ---- Admin unlock (website panel) ----
    fun markUnlockRequested(ctx: Context) {
        prefs(ctx).edit().putLong("unlock_requested_at",
            System.currentTimeMillis()).commit()
    }
    fun unlockRequestedThisSession(ctx: Context): Boolean {
        val req = prefs(ctx).getLong("unlock_requested_at", 0L)
        return req > 0L && req >= dangerStartedAt(ctx)
    }
    fun userName(ctx: Context): String =
        prefs(ctx).getString("user_name", "") ?: ""
    fun userPhone(ctx: Context): String =
        prefs(ctx).getString("user_phone", "") ?: ""
    fun registeredAt(ctx: Context): Long =
        prefs(ctx).getLong("admin_registered_at", 0L)
    fun markRegistered(ctx: Context) {
        prefs(ctx).edit().putLong("admin_registered_at",
            System.currentTimeMillis()).apply()
    }
    fun challengeCookie(ctx: Context): String =
        prefs(ctx).getString("challenge_cookie", "") ?: ""
    fun setChallengeCookie(ctx: Context, cookie: String) {
        prefs(ctx).edit().putString("challenge_cookie", cookie).apply()
    }
    fun recordDiag(ctx: Context, line: String) =
        recordTrail(ctx, "admin", line.take(120))
    fun recordUnlockDiag(ctx: Context, line: String) =
        recordTrail(ctx, "unlock", line.take(120))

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
