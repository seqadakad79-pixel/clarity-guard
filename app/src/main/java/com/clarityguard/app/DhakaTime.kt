package com.clarityguard.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bangladesh time helpers (v1.3.5). Sakib asked that all clocks show
 * Bangladesh time regardless of the phone's timezone setting, so every
 * displayed clock/date/end-time is formatted in Asia/Dhaka explicitly.
 * Timer durations themselves stay elapsed/epoch based (end timestamps),
 * so a phone that is off does not extend a lock.
 */
object DhakaTime {

    val ZONE: TimeZone = TimeZone.getTimeZone("Asia/Dhaka")

    private fun fmt(pattern: String): SimpleDateFormat =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = ZONE }

    /** "9:41 PM" in Dhaka time. */
    fun clock(ms: Long = System.currentTimeMillis()): String =
        fmt("h:mm a").format(Date(ms))

    /** "21:41:05" in Dhaka time (diagnostics). */
    fun clockSeconds(ms: Long): String = fmt("HH:mm:ss").format(Date(ms))

    /** "Thursday, 24 December" in Dhaka time. */
    fun dateLine(ms: Long = System.currentTimeMillis()): String =
        fmt("EEEE, d MMMM").format(Date(ms))

    /** "Ends 11:30 PM (Dhaka)" for a lock end timestamp. */
    fun endsAt(endMs: Long): String =
        "Ends " + fmt("h:mm a").format(Date(endMs)) + " (Dhaka)"

    /** Greeting by Dhaka hour. */
    fun greeting(ms: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance(ZONE)
        cal.timeInMillis = ms
        return when (cal.get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Good night"
        }
    }

    /** Battery percentage 0-100, or -1 if unknown. */
    fun batteryPercent(ctx: Context): Int = try {
        val intent = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) level * 100 / scale else -1
    } catch (e: Exception) {
        -1
    }

    fun isCharging(ctx: Context): Boolean = try {
        val intent = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    } catch (e: Exception) {
        false
    }

    /** "Battery 82%" / "Battery 82% - charging" / "" if unknown. */
    fun batteryText(ctx: Context): String {
        val pct = batteryPercent(ctx)
        if (pct < 0) return ""
        return "Battery " + pct + "%" +
            if (isCharging(ctx)) " - charging" else ""
    }
}
