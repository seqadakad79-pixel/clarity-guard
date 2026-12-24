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
    @Volatile private var legacyChecked = false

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
    fun normalizeLegacy(ctx: Context) {
        // v3.2: dangerActive() is called on every accessibility
        // event/watchdog tick; legacy check only once per process.
        if (legacyChecked) return
        legacyChecked = true
        val p = prefs(ctx)
        if (!p.getBoolean("danger_unlimited", false)) return
        val started = p.getLong("danger_started_at", 0L)
        val end = if (started > 0L) started + 24L * 3600_000L
                  else System.currentTimeMillis()
        p.edit().putBoolean("danger_unlimited", false)
            .putLong("danger_end", end)
            .putLong("danger_total_ms", 24L * 3600_000L)
            .remove("pin_fail_count").remove("pin_lockout_until")
            .commit()
    }
    fun dangerActive(ctx: Context): Boolean {
        normalizeLegacy(ctx)
        val now = System.currentTimeMillis()
        val end = dangerEnd(ctx)
        if (end == 0L) return false
        // v2.6 (Sakib: app kept coming to front with Danger OFF):
        // sanitize stale state here, the one gate every launch
        // path checks. Expired end, an end more than 24h+5m away
        // (max lock is 24h; clock moved / legacy state), or a
        // start time in the future can never be a real lock -
        // clear everything so the app stays completely passive.
        val started = dangerStartedAt(ctx)
        if (end <= now || end > now + 24L * 3600_000L + 300_000L ||
            started > now + 300_000L
        ) {
            clearStale(ctx)
            return false
        }
        return true
    }
    fun dangerTotalMs(ctx: Context): Long =
        prefs(ctx).getLong("danger_total_ms", 0L)

    fun startDanger(ctx: Context, minutes: Long) {
        // Max 24 hours (Sakib v2.2). No Unlimited, no PIN exit.
        val total = minutes.coerceIn(1L, 1440L) * 60_000L
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", false)
            .putLong("danger_started_at", System.currentTimeMillis())
            .putLong("danger_end", System.currentTimeMillis() + total)
            .putLong("danger_total_ms", total)
            .putLong("warned_end_for", 0L)
            .commit() // commit: service must see it immediately
    }

    fun endDanger(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean("danger_unlimited", false)
            .putLong("danger_end", 0L)
            .remove("launch_pkg").remove("launch_until")
            .remove("temp_pkg").remove("temp_until")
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
        // apply(): picker taps called this on the main thread;
        // commit() = synchronous disk write per tap. Same-process
        // readers see apply() immediately.
        prefs(ctx).edit().putStringSet("danger_whitelist", HashSet(set))
            .apply()
    }

    // ---- Adult Site Block (v3.7, default ON) ----
    fun adultBlock(ctx: Context): Boolean =
        prefs(ctx).getBoolean("adult_block", true)
    fun setAdultBlock(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("adult_block", on).commit()
    }
    fun recordAdultBlocked(ctx: Context, host: String) {
        val p = prefs(ctx)
        p.edit()
            .putInt("adult_blocked_count",
                p.getInt("adult_blocked_count", 0) + 1)
            .putString("adult_blocked_last", host).apply()
    }
    fun adultBlockedCount(ctx: Context): Int =
        prefs(ctx).getInt("adult_blocked_count", 0)
    // v3.8 visible diagnostics: last browser/host/check result
    // and last unlock attempt, so one setup screenshot shows
    // exactly where Adult Block / Unlock Request breaks.
    fun recordAdultSeen(ctx: Context, pkg: String, host: String,
                        result: String) {
        prefs(ctx).edit()
            .putString("diag_adult",
                pkg + " " + host + " " + result)
            .putLong("diag_adult_at", System.currentTimeMillis())
            .apply()
    }
    fun adultDiag(ctx: Context): String =
        prefs(ctx).getString("diag_adult", "") ?: ""
    fun recordUnlockDiag(ctx: Context, msg: String) {
        prefs(ctx).edit().putString("diag_unlock", msg)
            .putLong("diag_unlock_at", System.currentTimeMillis())
            .apply()
    }
    fun unlockDiag(ctx: Context): String =
        prefs(ctx).getString("diag_unlock", "") ?: ""

    // ---- Launch grace: user tapped an allowed app ----
    // For 10s the service must not bounce the launch (splash/ad
    // activities, transient system windows). Only a launcher,
    // Settings, Recents or a known non-allowed user app blocks.
    fun grantLaunchGrace(ctx: Context, pkg: String) {
        prefs(ctx).edit().putString("launch_pkg", pkg)
            .putLong("launch_until",
                System.currentTimeMillis() + 10_000L).apply()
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



    // ---- User registration (v2.6 admin panel) ----
    fun userName(ctx: Context): String =
        prefs(ctx).getString("user_name", "") ?: ""
    fun userPhone(ctx: Context): String =
        prefs(ctx).getString("user_phone", "") ?: ""
    fun setUserInfo(ctx: Context, name: String, phone: String) {
        prefs(ctx).edit().putString("user_name", name.trim())
            .putString("user_phone", phone.trim())
            .putBoolean("user_asked", true).commit()
    }
    fun userAsked(ctx: Context): Boolean =
        prefs(ctx).getBoolean("user_asked", false)
    fun markUserAsked(ctx: Context) {
        prefs(ctx).edit().putBoolean("user_asked", true).commit()
    }
    fun registeredAt(ctx: Context): Long =
        prefs(ctx).getLong("registered_at", 0L)
    fun challengeCookie(ctx: Context): String =
        prefs(ctx).getString("challenge_cookie", "") ?: ""
    fun setChallengeCookie(ctx: Context, cookie: String) {
        prefs(ctx).edit().putString("challenge_cookie", cookie)
            .apply()
    }
    fun markRegistered(ctx: Context) {
        prefs(ctx).edit()
            .putLong("registered_at", System.currentTimeMillis())
            .apply()
    }

    // ---- Temporary allowance (v2.6: WhatsApp to contact admin) --
    // Granted only by tapping the WhatsApp button on the Danger
    // screen; cleared when the user returns to Danger, hard cap
    // 10 minutes. Everything WhatsApp tries to open outside
    // itself is still blocked by the service.
    fun grantTempAllow(ctx: Context, pkg: String) {
        prefs(ctx).edit().putString("temp_pkg", pkg)
            .putLong("temp_until",
                System.currentTimeMillis() + 10 * 60_000L).commit()
    }
    fun tempAllowPkg(ctx: Context): String =
        if (System.currentTimeMillis() <
            prefs(ctx).getLong("temp_until", 0L))
            prefs(ctx).getString("temp_pkg", "") ?: "" else ""
    fun clearTempAllow(ctx: Context) {
        // v3.2: no disk write when nothing is set (this ran on
        // every accessibility event from our own app).
        if (prefs(ctx).getString("temp_pkg", null) == null) return
        prefs(ctx).edit().remove("temp_pkg").remove("temp_until")
            .apply()
    }

    // ---- Admin unlock message (shown once on setup) ----
    fun setAdminUnlockedMsg(ctx: Context) {
        prefs(ctx).edit().putBoolean("admin_unlocked_msg", true)
            .commit()
    }
    fun consumeAdminUnlockedMsg(ctx: Context): Boolean {
        val v = prefs(ctx).getBoolean("admin_unlocked_msg", false)
        if (v) prefs(ctx).edit()
            .putBoolean("admin_unlocked_msg", false).apply()
        return v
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
    fun recordPowerBlocked(ctx: Context) {
        val p = prefs(ctx)
        p.edit().putInt(
            "diag_power_blocked",
            p.getInt("diag_power_blocked", 0) + 1
        ).apply()
    }
    fun powerBlockedCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_power_blocked", 0)

    // ---- v2.6: Danger OFF must be completely passive ----
    // Every path that could bring the app to front while Danger
    // is off records here instead of launching, so one setup
    // screenshot proves the guard fired and names the path.
    fun recordOffLaunchBlocked(ctx: Context, reason: String) {
        try {
            val p = prefs(ctx)
            p.edit()
                .putInt(
                    "diag_off_launch_blocked",
                    p.getInt("diag_off_launch_blocked", 0) + 1
                )
                .putString("diag_last_launch_reason", reason)
                .apply()
        } catch (ignored: Exception) {}
    }
    fun offLaunchBlockedCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_off_launch_blocked", 0)
    fun lastLaunchReason(ctx: Context): String =
        prefs(ctx).getString("diag_last_launch_reason", "") ?: ""
    fun recordError(ctx: Context, where: String, e: Exception) {
        try {
            prefs(ctx).edit()
                .putString("diag_error", where + ": " + (e.message ?: e.toString()))
                .apply()
        } catch (ignored: Exception) {}
    }
    fun recordDiag(ctx: Context, msg: String) {
        try {
            prefs(ctx).edit().putString("diag_error", msg).apply()
        } catch (ignored: Exception) {}
    }
    fun lastError(ctx: Context): String =
        prefs(ctx).getString("diag_error", "") ?: ""
}
