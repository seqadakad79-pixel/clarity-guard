package com.clarityguard.app

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.Calendar

object Prefs {
    private const val NAME = "clarity_guard"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun isProtectionEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("protection", true)

    fun setProtectionEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("protection", v).apply()

    fun blockedPackages(ctx: Context): MutableSet<String> =
        HashSet(prefs(ctx).getStringSet("blocked_packages", emptySet()) ?: emptySet())

    fun setBlockedPackages(ctx: Context, set: Set<String>) =
        prefs(ctx).edit().putStringSet("blocked_packages", HashSet(set)).apply()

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

    fun scheduleEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("schedule", false)
    fun setScheduleEnabled(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean("schedule", v).apply()

    fun scheduleStart(ctx: Context): Int = prefs(ctx).getInt("sched_start", 9)
    fun scheduleEnd(ctx: Context): Int = prefs(ctx).getInt("sched_end", 17)
    fun setSchedule(ctx: Context, start: Int, end: Int) =
        prefs(ctx).edit().putInt("sched_start", start).putInt("sched_end", end).apply()

    fun inSchedule(ctx: Context): Boolean {
        if (!scheduleEnabled(ctx)) return false
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val start = scheduleStart(ctx)
        val end = scheduleEnd(ctx)
        return if (start <= end) hour in start until end else hour >= start || hour < end
    }

    fun focusEnd(ctx: Context): Long = prefs(ctx).getLong("focus_end", 0L)
    fun setFocusEnd(ctx: Context, t: Long) =
        prefs(ctx).edit().putLong("focus_end", t).apply()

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

    fun recordBlock(ctx: Context, reason: String) {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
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
}
