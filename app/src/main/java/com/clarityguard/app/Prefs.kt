package com.clarityguard.app

import android.app.AlarmManager
import android.app.admin.DevicePolicyManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import java.security.MessageDigest
import java.util.Calendar

object Prefs {
    private const val NAME = "clarity_guard"

    /**
     * Device-protected storage so focus/protection state is readable before
     * the first unlock after a restart (Direct Boot). Falls back safely and
     * migrates existing settings from normal storage once.
     */
    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    fun prefs(ctx: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        synchronized(this) {
            cachedPrefs?.let { return it }
            val created = try {
                val dpCtx = ctx.createDeviceProtectedStorageContext()
                val dp = dpCtx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
                // One-time migration only. NOTE: dp.all copies the whole map;
                // doing it on every prefs() call (v1.3) hammered the main
                // thread on low-end phones and could get the app killed.
                if (!dp.contains("protection") && dp.all.isEmpty()) {
                    try {
                        val normal = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
                        if (normal.all.isNotEmpty()) {
                            val editor = dp.edit()
                            for ((key, value) in normal.all) {
                                when (value) {
                                    is Boolean -> editor.putBoolean(key, value)
                                    is Int -> editor.putInt(key, value)
                                    is Long -> editor.putLong(key, value)
                                    is Float -> editor.putFloat(key, value)
                                    is String -> editor.putString(key, value)
                                    is Set<*> -> editor.putStringSet(
                                        key, value.filterIsInstance<String>().toSet()
                                    )
                                }
                            }
                            editor.apply()
                        }
                    } catch (e: Exception) {
                        // Credential storage locked (before first unlock).
                    }
                }
                dp
            } catch (e: Exception) {
                // Do NOT cache a credential-protected fallback: if the
                // service starts before first unlock (Direct Boot) and we
                // cached the fallback, UI and service could read different
                // stores for the whole process life (empty blocklist =
                // "lock shows in app, no effect on device").
                return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            }
            cachedPrefs = created
            return created
        }
    }

    fun isProtectionEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("protection", true)

    fun setProtectionEnabled(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("protection", v).commit()
        applyDeviceOwnerState(ctx)
    }

    fun blockedPackages(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("blocked_packages", emptySet()) ?: emptySet())

    fun setBlockedPackages(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("blocked_packages", HashSet(set)).commit()

    // Schedule Block has its OWN app list: App Block apps are blocked all
    // the time, schedule apps only inside the window (or Block Now / Focus).
    // Sharing one list meant turning Schedule on silently disabled every
    // block outside the window -- a likely "nothing works" cause.
    fun schedulePackages(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("schedule_packages", emptySet()) ?: emptySet())

    fun setSchedulePackages(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("schedule_packages", HashSet(set)).commit()

    fun manualBlockUntil(ctx: Context): Long =
        prefs(ctx).getLong("manual_block_until", 0L)

    fun setManualBlockUntil(ctx: Context, t: Long) =
        prefs(ctx).edit().putLong("manual_block_until", t).apply()

    fun scheduleAppsActive(ctx: Context): Boolean =
        isProtectionEnabled(ctx) && (focusActive(ctx) || inSchedule(ctx) ||
            System.currentTimeMillis() < manualBlockUntil(ctx))

    /** Human-readable effective state for the diagnostics card. */
    fun blockingReason(ctx: Context): String = when {
        !isProtectionEnabled(ctx) -> "No - Protection is off"
        focusActive(ctx) -> "Yes - Focus Lock is running"
        System.currentTimeMillis() < manualBlockUntil(ctx) ->
            "Yes - Block Now is running"
        scheduleEnabled(ctx) && inScheduleWindow(ctx) ->
            "Yes - inside the schedule window"
        scheduleEnabled(ctx) ->
            "Partial - outside schedule: App Block works, Schedule/Reels do not"
        else -> "Yes - Protection on, Schedule off"
    }

    // ---- Diagnostics (written by the accessibility service) ----
    fun recordHeartbeat(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - heartbeatAt(ctx) < 5_000L) return
        prefs(ctx).edit().putLong("diag_heartbeat", now).apply()
    }

    fun recordCrash(ctx: Context, threadName: String, e: Throwable) {
        try {
            val trace = e.stackTrace.take(6)
                .joinToString(" | ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
            prefs(ctx).edit().putString(
                "diag_last_crash",
                threadName + ": " + e.javaClass.simpleName + " " +
                    (e.message ?: "").take(140) + " @ " + trace
            ).putLong("diag_last_crash_at", System.currentTimeMillis()).apply()
        } catch (ignored: Exception) {
        }
    }

    fun lastCrashText(ctx: Context): String =
        prefs(ctx).getString("diag_last_crash", "") ?: ""

    fun lastCrashAt(ctx: Context): Long =
        prefs(ctx).getLong("diag_last_crash_at", 0L)

    fun recordAppCount(ctx: Context, count: Int) =
        prefs(ctx).edit().putInt("diag_app_count", count).apply()

    fun lastAppCount(ctx: Context): Int = prefs(ctx).getInt("diag_app_count", 0)

    // ---- Setup grace (v1.3.2) ----
    // Tapping any setup/permission button grants 3 minutes during which
    // Settings pages for our app are NEVER blocked, so the user can always
    // grant Accessibility / overlay / Device Admin / usage / battery.
    fun grantSetupGrace(ctx: Context) =
        prefs(ctx).edit().putLong(
            "setup_grace_until", System.currentTimeMillis() + 3 * 60_000L
        ).apply()

    fun setupGraceActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("setup_grace_until", 0L)

    fun recordSettingsDecision(ctx: Context, decision: String) {
        try {
            prefs(ctx).edit()
                .putString("diag_settings_decision", decision.take(180))
                .putLong("diag_settings_decision_at", System.currentTimeMillis())
                .apply()
        } catch (ignored: Exception) {
        }
    }

    fun lastSettingsDecision(ctx: Context): String =
        prefs(ctx).getString("diag_settings_decision", "") ?: ""

    fun lastSettingsDecisionAt(ctx: Context): Long =
        prefs(ctx).getLong("diag_settings_decision_at", 0L)

    // True while MainActivity is in the foreground (same process).
    // Launcher-alias toggling is deferred until it pauses: toggling the
    // component under a foreground MainActivity made ColorOS kill and
    // restart the app ("kicked out again and again").
    @Volatile
    var mainForeground: Boolean = false

    /**
     * Recovery: clears active Focus / Danger Lock / Block Now / schedule
     * states (lists and toggles are kept) and restores the launcher icon.
     */
    fun resetProtectionState(ctx: Context) {
        prefs(ctx).edit()
            .putLong("focus_end", 0L)
            // Danger Lock has no exit: reset must never clear an active
            // Danger Lock before its fixed timer ends.
            .putLong("manual_block_until", 0L)
            .putBoolean("schedule", false)
            .apply()
        applyLauncherVisibility(ctx)
    }

    fun heartbeatAt(ctx: Context): Long = prefs(ctx).getLong("diag_heartbeat", 0L)

    fun recordLastEvent(ctx: Context, pkg: String) {
        prefs(ctx).edit()
            .putString("diag_last_event_pkg", pkg)
            .putLong("diag_last_event_at", System.currentTimeMillis())
            .apply()
    }

    fun lastEventPkg(ctx: Context): String =
        prefs(ctx).getString("diag_last_event_pkg", "") ?: ""

    fun lastEventAt(ctx: Context): Long = prefs(ctx).getLong("diag_last_event_at", 0L)

    fun lastBlockText(ctx: Context): String =
        prefs(ctx).getString("diag_last_block", "") ?: ""

    fun recordError(ctx: Context, where: String, e: Throwable) {
        try {
            prefs(ctx).edit().putString(
                "diag_last_error",
                where + ": " + e.javaClass.simpleName + " " +
                    (e.message ?: "").take(120)
            ).apply()
        } catch (ignored: Exception) {
        }
    }

    fun lastError(ctx: Context): String =
        prefs(ctx).getString("diag_last_error", "") ?: ""

    fun keywords(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("keywords", emptySet()) ?: emptySet())

    fun setKeywords(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("keywords", HashSet(set)).apply()

    fun reelsEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("reels", false)
    fun setReelsEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("reels", v).apply()

    fun telegramEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("telegram", false)
    fun setTelegramEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("telegram", v).apply()

    // Per-platform reels/shorts toggles. Default follows the old single
    // "reels" switch so existing users keep their setting.
    fun fbReelsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("fb_reels", reelsEnabled(ctx))
    fun setFbReelsEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("fb_reels", v).apply()

    fun igReelsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("ig_reels", reelsEnabled(ctx))
    fun setIgReelsEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("ig_reels", v).apply()

    fun ytShortsEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("yt_shorts", reelsEnabled(ctx))
    fun setYtShortsEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("yt_shorts", v).apply()

    fun tiktokEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("tiktok_block", reelsEnabled(ctx))
    fun setTiktokEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("tiktok_block", v).apply()

    fun keywordBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("keyword_block", true)
    fun setKeywordBlockEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("keyword_block", v).apply()

    fun scheduleEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("schedule", false)
    fun setScheduleEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("schedule", v).apply()

    fun scheduleStart(ctx: Context): Int = scheduleStartMinutes(ctx) / 60
    fun scheduleEnd(ctx: Context): Int = scheduleEndMinutes(ctx) / 60
    fun setSchedule(ctx: Context, start: Int, end: Int) =
        setScheduleMinutes(ctx, start * 60, end * 60)

    /** Schedule window stored as minutes from midnight (time-picker friendly). */
    fun scheduleStartMinutes(ctx: Context): Int =
        prefs(ctx).getInt("sched_start_min", prefs(ctx).getInt("sched_start", 9) * 60)
    fun scheduleEndMinutes(ctx: Context): Int =
        prefs(ctx).getInt("sched_end_min", prefs(ctx).getInt("sched_end", 17) * 60)
    fun setScheduleMinutes(ctx: Context, startMin: Int, endMin: Int) =
        prefs(ctx).edit().putInt("sched_start_min", startMin)
            .putInt("sched_end_min", endMin).apply()

    private fun minuteInRange(minute: Int, start: Int, end: Int): Boolean = when {
        start == end -> true
        start < end -> minute in start until end
        else -> minute >= start || minute < end
    }

    private fun nowMinute(): Int {
        val c = Calendar.getInstance()
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    /** True when the clock is inside the schedule window (ignores the on/off switch). */
    fun inScheduleWindow(ctx: Context): Boolean =
        minuteInRange(nowMinute(), scheduleStartMinutes(ctx), scheduleEndMinutes(ctx))

    fun inSchedule(ctx: Context): Boolean =
        scheduleEnabled(ctx) && inScheduleWindow(ctx)

    fun focusEnd(ctx: Context): Long = prefs(ctx).getLong("focus_end", 0L)

    fun setFocusEnd(ctx: Context, t: Long) {
        prefs(ctx).edit().putLong("focus_end", t).commit()
        applyLauncherVisibility(ctx)
        applyDeviceOwnerState(ctx)
        rearmFocusAlarm(ctx)
        scheduleWatchdog(ctx)
    }

    // v1.3.6: app icon hiding REMOVED at Sakib's order ("no need to
    // hide the app — if Danger mode runs well, hiding is unnecessary").
    // The icon always stays visible; component toggling also caused
    // ColorOS kill/restart loops, so it is gone entirely.
    fun hideInFocus(ctx: Context): Boolean = false
    fun setHideInFocus(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("hide_in_focus", false).apply()
        applyLauncherVisibility(ctx)
    }

    /**
     * Hides/shows only the launcher alias. MainActivity itself stays
     * launchable by explicit intent, so the user can never be locked out:
     * the icon also restores at focus end via alarm, boot, any accessibility
     * event, and opening the app by any route.
     */
    fun applyLauncherVisibility(ctx: Context) {
        // v1.3.6: NEVER hide the icon. The only action left is a one-way
        // restore: if an older version left the launcher alias disabled,
        // re-enable it once so the icon is always visible. No disabling,
        // no toggling, no package-change broadcast loops on ColorOS.
        try {
            val alias = ComponentName(ctx.packageName, ctx.packageName + ".LauncherAlias")
            val current = ctx.packageManager.getComponentEnabledSetting(alias)
            if (current == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                current == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
            ) {
                ctx.packageManager.setComponentEnabledSetting(
                    alias,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        } catch (e: Exception) {
            // Never let icon handling crash the guard.
        }
    }

    // ---- Device Owner (optional, official path; no root/custom ROM) ----
    // Everything below is a no-op unless this app is the device owner, so
    // normal installs are completely unaffected.
    fun isDeviceOwner(ctx: Context): Boolean = try {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as DevicePolicyManager
        dpm.isDeviceOwnerApp(ctx.packageName)
    } catch (e: Exception) {
        false
    }

    // True-hide via setApplicationHidden is risky: while hidden, our own
    // alarm/boot receivers may not run, so restore is not guaranteed.
    // It is therefore behind an extra explicit toggle, default OFF.
    fun deviceOwnerTrueHide(ctx: Context): Boolean =
        prefs(ctx).getBoolean("do_true_hide", false)
    fun setDeviceOwnerTrueHide(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("do_true_hide", v).apply()
        applyDeviceOwnerState(ctx)
    }

    fun applyDeviceOwnerState(ctx: Context) {
        try {
            if (!isDeviceOwner(ctx)) return
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE)
                as DevicePolicyManager
            val admin = ComponentName(ctx, DeviceAdminReceiver::class.java)
            // Uninstall blocked while protection is on.
            dpm.setUninstallBlocked(admin, ctx.packageName, isProtectionEnabled(ctx))
            // True hide (including Settings list) only with the extra toggle.
            val hide = deviceOwnerTrueHide(ctx) && focusActive(ctx)
            dpm.setApplicationHidden(admin, ctx.packageName, hide)
            // Guest / multiple-user block (device owner only).
            try {
                if (guestModeBlockEnabled(ctx)) {
                    dpm.addUserRestriction(admin, android.os.UserManager.DISALLOW_ADD_USER)
                } else {
                    dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_ADD_USER)
                }
            } catch (ignored: Exception) {
            }
            // Status bar / notification shade fully disabled while Danger
            // or Focus runs (device owner only; normal installs use the
            // accessibility collapse-on-open in the service).
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    dpm.setStatusBarDisabled(
                        admin, dangerLockActive(ctx) || focusActive(ctx)
                    )
                }
            } catch (ignored: Exception) {
            }
            // DISALLOW_SAFE_BOOT / DISALLOW_FACTORY_RESET intentionally not
            // used: if the app died with them set, the user could be trapped.
        } catch (e: Exception) {
            // Never let device-owner calls crash the guard.
        }
    }

    /** Re-arms the focus-end alarm (exact only if the user granted it). */
    fun rearmFocusAlarm(ctx: Context) {
        try {
            val end = focusEnd(ctx)
            if (end <= System.currentTimeMillis()) return
            val intent = Intent(ctx, BootReceiver::class.java)
            intent.action = "com.clarityguard.app.RESTORE_ICON"
            val pending = PendingIntent.getBroadcast(
                ctx, 77, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end + 1000L, pending)
            } else {
                // Inexact fallback: may fire a little late; the watchdog,
                // boot receiver and accessibility events cover the gap.
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, end + 1000L, pending)
            }
        } catch (e: Exception) {
            // Best effort only (e.g. exact-alarm permission revoked).
            try {
                val intent = Intent(ctx, BootReceiver::class.java)
                intent.action = "com.clarityguard.app.RESTORE_ICON"
                val pending = PendingIntent.getBroadcast(
                    ctx, 77, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, focusEnd(ctx) + 1000L, pending
                )
            } catch (ignored: Exception) {
            }
        }
    }

    /** 15-minute inexact watchdog: icon restore + schedule transitions. */
    fun scheduleWatchdog(ctx: Context) {
        try {
            val intent = Intent(ctx, BootReceiver::class.java)
            intent.action = "com.clarityguard.app.WATCHDOG"
            val pending = PendingIntent.getBroadcast(
                ctx, 78, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarm.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 15 * 60_000L,
                15 * 60_000L,
                pending
            )
        } catch (e: Exception) {
            // Best effort only.
        }
    }

    fun focusActive(ctx: Context): Boolean = System.currentTimeMillis() < focusEnd(ctx)

    /** Blocking applies when protection is on and (no schedule, or in schedule, or focus lock). */
    fun blockingActive(ctx: Context): Boolean {
        if (!isProtectionEnabled(ctx)) return false
        if (focusActive(ctx)) return true
        if (scheduleEnabled(ctx)) return inSchedule(ctx)
        return true
    }

    fun powerOffBlock(ctx: Context): Boolean = prefs(ctx).getBoolean("power_off", false)
    fun setPowerOffBlock(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("power_off", v).apply()

    // Power-off block schedule: when enabled, the power-off block only applies
    // inside its own hours (overnight ranges like 22-6 supported), or during
    // Focus Lock. When disabled, the power-off block applies all the time.
    fun powerScheduleEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("power_schedule", false)
    fun setPowerScheduleEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("power_schedule", v).apply()

    // The power-off schedule uses the same window as Schedule Block.
    fun powerScheduleStart(ctx: Context): Int = scheduleStartMinutes(ctx) / 60
    fun powerScheduleEnd(ctx: Context): Int = scheduleEndMinutes(ctx) / 60

    fun inPowerSchedule(ctx: Context): Boolean =
        powerScheduleEnabled(ctx) && inScheduleWindow(ctx)

    /** Effective power-off block state right now. */
    fun powerOffBlockActive(ctx: Context): Boolean {
        if (!powerOffBlock(ctx)) return false
        if (focusActive(ctx)) return true
        if (powerScheduleEnabled(ctx)) return inPowerSchedule(ctx)
        return true
    }

    private fun hash(pin: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun hasPin(ctx: Context): Boolean = prefs(ctx).getString("pin_hash", null) != null
    fun setPin(ctx: Context, pin: String) =
        prefs(ctx).edit().putString("pin_hash", hash(pin)).apply()

    fun verifyPin(ctx: Context, pin: String): Boolean {
        val stored = prefs(ctx).getString("pin_hash", null) ?: return true
        return stored == hash(pin)
    }

    // Per-app daily screen-time limits, stored as "pkg=minutes;pkg=minutes".
    fun screenLimits(ctx: Context): MutableMap<String, Int> {
        val raw = prefs(ctx).getString("screen_limits", "") ?: ""
        val map = HashMap<String, Int>()
        for (part in raw.split(";")) {
            if (part.isBlank()) continue
            val pkg = part.substringBefore("=")
            val min = part.substringAfter("=", "").toIntOrNull()
            if (pkg.isNotBlank() && min != null && min > 0) map[pkg] = min
        }
        return map
    }

    fun setScreenLimit(ctx: Context, pkg: String, minutes: Int?) {
        val map = screenLimits(ctx)
        if (minutes == null || minutes <= 0) map.remove(pkg) else map[pkg] = minutes
        val raw = map.entries.joinToString(";") { "${it.key}=${it.value}" }
        prefs(ctx).edit().putString("screen_limits", raw).apply()
    }

    fun recordBlock(ctx: Context, reason: String, pkg: String = "") {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        p.edit().putString(
            "diag_last_block",
            reason + if (pkg.isNotEmpty()) " ($pkg)" else ""
        ).putLong("diag_last_block_at", now).apply()
        val raw = p.getString("block_events", "") ?: ""
        val kept = raw.split(",").filter { it.isNotBlank() }
            .filter { (it.substringBefore(":").toLongOrNull() ?: 0L) > now - 7L * 24 * 3600 * 1000 }
        val updated = (kept + "$now:$reason").joinToString(",")
        p.edit().putString("block_events", updated).apply()
    }

    fun weeklyReport(ctx: Context): String {
        val raw = prefs(ctx).getString("block_events", "") ?: ""
        val now = System.currentTimeMillis()
        val events = raw.split(",").filter { it.isNotBlank() }
            .filter { (it.substringBefore(":").toLongOrNull() ?: 0L) > now - 7L * 24 * 3600 * 1000 }
        if (events.isEmpty()) return "Last 7 days: 0 blocks. Great focus!"
        val byReason = events.groupingBy { it.substringAfter(":", "app") }.eachCount()
        val lines = byReason.entries.sortedByDescending { it.value }
            .joinToString("\n") { "- ${it.key}: ${it.value}" }
        return "Last 7 days: ${events.size} blocks\n$lines"
    }

    // ---- v1.3 security features ----
    fun appProtectionEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("app_protection", true)
    fun setAppProtectionEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("app_protection", v).apply()

    fun guestModeBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("guest_block", false)
    fun setGuestModeBlockEnabled(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("guest_block", v).apply()
        applyDeviceOwnerState(ctx)
    }

    fun adultWebsiteBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("adult_web_block", true)
    fun setAdultWebsiteBlockEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("adult_web_block", v).apply()

    fun imageVideoSearchBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("img_vid_search_block", false)
    fun setImageVideoSearchBlockEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("img_vid_search_block", v).apply()

    fun unsupportedBrowserBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("unsupported_browser_block", false)
    fun setUnsupportedBrowserBlockEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("unsupported_browser_block", v).apply()

    fun inAppBrowserBlockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("inapp_browser_block", false)
    fun setInAppBrowserBlockEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("inapp_browser_block", v).apply()

    /** Apps whose in-app link opening is watched (Messenger etc.). */
    fun inAppWatchPackages(ctx: Context): MutableSet<String> =
        HashSet(
            prefs(ctx).getStringSet("inapp_watch_packages", null)
                ?: setOf(
                    "com.facebook.orca", "com.facebook.katana",
                    "org.telegram.messenger", "com.whatsapp",
                    "com.instagram.android"
                )
        )
    fun setInAppWatchPackages(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("inapp_watch_packages", HashSet(set)).apply()

    fun dnsProtectionEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("dns_protection", false)
    fun setDnsProtectionEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("dns_protection", v).apply()

    // ---- Auto Lock (daily scheduled device lock) ----
    fun autoLockEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("auto_lock", false)
    fun setAutoLockEnabled(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("auto_lock", v).apply()
        rearmAutoLock(ctx)
    }
    fun autoLockMinutes(ctx: Context): Int =
        prefs(ctx).getInt("auto_lock_min", 23 * 60)
    fun setAutoLockMinutes(ctx: Context, min: Int) {
        prefs(ctx).edit().putInt("auto_lock_min", min).apply()
        rearmAutoLock(ctx)
    }

    /** Arms the next daily Auto Lock alarm (exact only if permitted). */
    fun rearmAutoLock(ctx: Context) {
        try {
            val intent = Intent(ctx, BootReceiver::class.java)
            intent.action = "com.clarityguard.app.AUTO_LOCK"
            val pending = PendingIntent.getBroadcast(
                ctx, 79, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarm = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (!autoLockEnabled(ctx)) {
                alarm.cancel(pending)
                return
            }
            val cal = Calendar.getInstance()
            val targetMin = autoLockMinutes(ctx)
            cal.set(Calendar.HOUR_OF_DAY, targetMin / 60)
            cal.set(Calendar.MINUTE, targetMin % 60)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (cal.timeInMillis <= System.currentTimeMillis()) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            val canExact = Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()
            if (canExact) {
                alarm.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending
                )
            } else {
                alarm.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending
                )
            }
        } catch (e: Exception) {
            // Best effort only.
        }
    }

    // ---- Dynamic color: user accent theme (0=blue default) ----
    fun accentTheme(ctx: Context): Int = prefs(ctx).getInt("accent_theme", 0)
    fun setAccentTheme(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt("accent_theme", v).apply()

    /** The 10 allowed browsers for Unsupported Browser Block. */
    val ALLOWED_BROWSERS: Map<String, String> = linkedMapOf(
        "com.android.chrome" to "Chrome",
        "org.mozilla.firefox" to "Firefox",
        "com.brave.browser" to "Brave",
        "com.opera.browser" to "Opera",
        "com.microsoft.emmx" to "Edge",
        "com.sec.android.app.sbrowser" to "Samsung Internet",
        "com.duckduckgo.mobile.android" to "DuckDuckGo",
        "com.kiwibrowser.browser" to "Kiwi",
        "mark.via.gp" to "Via",
        "com.yandex.browser" to "Yandex"
    )


    // ---- Stats for dashboard (from block events + focus sessions) ----
    fun blocksSince(ctx: Context, sinceMs: Long): Int {
        val raw = prefs(ctx).getString("block_events", "") ?: ""
        return raw.split(",").filter { it.isNotBlank() }
            .count { (it.substringBefore(":").toLongOrNull() ?: 0L) >= sinceMs }
    }
    fun blocksToday(ctx: Context): Int {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        return blocksSince(ctx, cal.timeInMillis)
    }
    fun blocksThisWeek(ctx: Context): Int =
        blocksSince(ctx, System.currentTimeMillis() - 7L * 24 * 3600 * 1000)
    fun recordFocusSession(ctx: Context, minutes: Long) {
        val p = prefs(ctx)
        p.edit()
            .putInt("focus_sessions", p.getInt("focus_sessions", 0) + 1)
            .putLong("focus_total_min", p.getLong("focus_total_min", 0L) + minutes)
            .putLong("focus_last_day", System.currentTimeMillis())
            .apply()
    }
    fun focusSessions(ctx: Context): Int = prefs(ctx).getInt("focus_sessions", 0)
    fun focusTotalMinutes(ctx: Context): Long = prefs(ctx).getLong("focus_total_min", 0L)
    fun setupChecklistDone(ctx: Context): Boolean =
        prefs(ctx).getBoolean("setup_done", false)
    fun setSetupChecklistDone(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("setup_done", v).apply()


    // ---- Danger Lock: only selected apps may run (super power mode style) ----
    fun dangerLockEnd(ctx: Context): Long = prefs(ctx).getLong("danger_end", 0L)
    fun dangerLockActive(ctx: Context): Boolean =
        System.currentTimeMillis() < dangerLockEnd(ctx)
    fun startDangerLock(ctx: Context, minutes: Long) {
        val capped = minutes.coerceIn(1L, 24L * 60L)
        // commit(): the end timestamp must survive an immediate shutdown
        // (flat battery). Real time keeps counting while the phone is
        // off, so off-time never extends the lock; boot re-enforces it.
        prefs(ctx).edit()
            .putLong("danger_end", System.currentTimeMillis() + capped * 60_000L)
            .putLong("danger_total_ms", capped * 60_000L)
            .commit()
        applyLauncherVisibility(ctx)
        applyDeviceOwnerState(ctx)
        scheduleWatchdog(ctx)
        // v1.3.7: Danger ON disables everything else - kill background
        // processes of non-allowed apps now (service repeats every 30s)
        // and, for Device Owner installs, truly suspend them.
        DangerEnforcer.killBackgroundApps(ctx, minGapMs = 0L)
        DangerEnforcer.applyOwnerDangerState(ctx)
    }
    fun dangerTotalMs(ctx: Context): Long =
        prefs(ctx).getLong("danger_total_ms", 0L)
    fun dangerWhitelist(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("danger_whitelist", emptySet()) ?: emptySet())
    fun setDangerWhitelist(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("danger_whitelist", HashSet(set)).commit()
    // ---- Test Lock self-test (v1.3.3): blocks the NEXT app opened ----
    fun startTestLock(ctx: Context) {
        prefs(ctx).edit()
            .putLong("test_lock_until", System.currentTimeMillis() + 60_000L)
            .putString("diag_test_lock_result", "Waiting: open any app now")
            .commit()
    }
    fun testLockActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("test_lock_until", 0L)
    fun finishTestLock(ctx: Context, result: String) {
        prefs(ctx).edit().putLong("test_lock_until", 0L)
            .putString("diag_test_lock_result", result).commit()
    }
    fun testLockResult(ctx: Context): String =
        prefs(ctx).getString("diag_test_lock_result", "") ?: ""
    fun recordBlockAttempt(ctx: Context, text: String) {
        try {
            prefs(ctx).edit().putString("diag_block_attempt", text.take(200))
                .putLong("diag_block_attempt_at", System.currentTimeMillis()).apply()
        } catch (ignored: Exception) {}
    }
    fun lastBlockAttempt(ctx: Context): String =
        prefs(ctx).getString("diag_block_attempt", "") ?: ""

    // ---- Shade block diagnostics (v1.3.5) ----
    fun recordShadeBlock(ctx: Context, detail: String) {
        try {
            prefs(ctx).edit()
                .putString("diag_shade_block", detail.take(200))
                .putLong("diag_shade_block_at", System.currentTimeMillis())
                .putInt("diag_shade_block_count",
                    prefs(ctx).getInt("diag_shade_block_count", 0) + 1)
                .apply()
        } catch (ignored: Exception) {}
    }
    fun lastShadeBlock(ctx: Context): String =
        prefs(ctx).getString("diag_shade_block", "") ?: ""
    fun lastShadeBlockAt(ctx: Context): Long =
        prefs(ctx).getLong("diag_shade_block_at", 0L)
    fun shadeBlockCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_shade_block_count", 0)

    // ---- System panel grace (v1.3.5 Quick Toggles) ----
    // Opening the system Internet panel (mobile data / Wi-Fi) from the
    // Danger screen or launcher must never be collapsed by our own
    // shade/settings block. Grace is short and only exempts panel
    // classes; full Settings stays blocked during Danger Lock.
    fun grantPanelGrace(ctx: Context) {
        try {
            prefs(ctx).edit()
                .putLong("panel_grace_until", System.currentTimeMillis() + 45_000L)
                .commit()
        } catch (ignored: Exception) {}
    }
    // One-tap Mobile Data intent (v1.3.6): set only by tapping our
    // Mobile Data button; the service auto-clicks the panel's data
    // switch only inside this short window.
    fun grantDataToggleIntent(ctx: Context) {
        try {
            prefs(ctx).edit()
                .putLong("data_toggle_until", System.currentTimeMillis() + 8_000L)
                .commit()
        } catch (ignored: Exception) {}
    }
    fun dataToggleIntentActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("data_toggle_until", 0L)
    fun clearDataToggleIntent(ctx: Context) {
        try {
            prefs(ctx).edit().putLong("data_toggle_until", 0L).commit()
        } catch (ignored: Exception) {}
    }
    // Block attempts per package (v1.3.6 diagnostics).
    fun recordBlockAttemptFor(ctx: Context, pkg: String) {
        try {
            val p = prefs(ctx)
            val map = HashMap<String, Int>()
            (p.getString("diag_block_attempts", "") ?: "")
                .split(",").filter { it.contains("=") }.forEach {
                    map[it.substringBefore("=")] =
                        it.substringAfter("=").toIntOrNull() ?: 0
                }
            map[pkg] = (map[pkg] ?: 0) + 1
            val raw = map.entries.sortedByDescending { it.value }
                .take(8).joinToString(",") { it.key + "=" + it.value }
            p.edit().putString("diag_block_attempts", raw).apply()
        } catch (ignored: Exception) {}
    }
    fun blockAttemptsText(ctx: Context): String =
        prefs(ctx).getString("diag_block_attempts", "") ?: ""
    fun panelGraceActive(ctx: Context): Boolean =
        System.currentTimeMillis() < prefs(ctx).getLong("panel_grace_until", 0L)

    fun launcherFavorites(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("launcher_favorites", emptySet()) ?: emptySet())
    fun setLauncherFavorites(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("launcher_favorites", HashSet(set)).commit()

    // ---- Launcher widgets + wallpaper (v1.3.5) ----
    fun widgetIds(ctx: Context): List<Int> =
        (prefs(ctx).getString("launcher_widget_ids", "") ?: "")
            .split(",").mapNotNull { it.trim().toIntOrNull() }
    fun setWidgetIds(ctx: Context, ids: List<Int>) {
        prefs(ctx).edit()
            .putString("launcher_widget_ids", ids.joinToString(","))
            .commit()
    }
    fun wallpaperStyle(ctx: Context): Int =
        prefs(ctx).getInt("launcher_wallpaper", 0)
    fun setWallpaperStyle(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt("launcher_wallpaper", v).apply()

    fun dangerAllowSms(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_allow_sms", true)
    fun setDangerAllowSms(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("danger_allow_sms", v).apply()

    // ---- Danger nav / background diagnostics + options (v1.3.7) ----
    // Optional screen pinning (lock task) during Danger. Default OFF:
    // pinning shows a system prompt and has an unpin gesture, so it is
    // Sakib's choice, never forced. Device Owner lock task needs no
    // prompt and is applied automatically when owner.
    fun dangerPinScreen(ctx: Context): Boolean =
        prefs(ctx).getBoolean("danger_pin_screen", false)
    fun setDangerPinScreen(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("danger_pin_screen", v).apply()
    fun recordNavEvent(ctx: Context, detail: String) {
        try {
            val p = prefs(ctx)
            val key = when {
                detail.startsWith("recents") -> "diag_recents_blocks"
                detail.startsWith("home") -> "diag_home_blocks"
                else -> "diag_nav_events"
            }
            p.edit().putString("diag_last_nav", detail.take(160))
                .putInt(key, p.getInt(key, 0) + 1).apply()
        } catch (ignored: Exception) {}
    }
    fun recentsBlockCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_recents_blocks", 0)
    fun homeBlockCount(ctx: Context): Int =
        prefs(ctx).getInt("diag_home_blocks", 0)
    fun lastNavEvent(ctx: Context): String =
        prefs(ctx).getString("diag_last_nav", "") ?: ""
    fun recordBackgroundKills(ctx: Context, count: Int) {
        try {
            val p = prefs(ctx)
            p.edit().putInt("diag_bg_kills_last", count)
                .putInt("diag_bg_kills_total",
                    p.getInt("diag_bg_kills_total", 0) + count)
                .putLong("diag_bg_kills_at", System.currentTimeMillis())
                .apply()
        } catch (ignored: Exception) {}
    }
    fun backgroundKillsText(ctx: Context): String {
        val last = prefs(ctx).getInt("diag_bg_kills_last", 0)
        val total = prefs(ctx).getInt("diag_bg_kills_total", 0)
        return "background apps killed: $last last sweep, $total total"
    }
    fun suspendedPackages(ctx: Context): Set<String> =
        HashSet(prefs(ctx).getStringSet("danger_suspended", emptySet())
            ?: emptySet())
    fun setSuspendedPackages(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("danger_suspended", HashSet(set))
            .commit()

}
