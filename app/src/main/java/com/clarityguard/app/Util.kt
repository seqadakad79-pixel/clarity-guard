package com.clarityguard.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Small shared helpers: Dhaka time, battery, app list, essentials. */
object Util {

    private val dhaka: TimeZone = TimeZone.getTimeZone("Asia/Dhaka")

    fun clock(): String =
        SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = dhaka }
            .format(Date())
    fun clockShort(): String =
        SimpleDateFormat("h:mm", Locale.US).apply { timeZone = dhaka }
            .format(Date())
    /** Digital clock HH:MM:SS (Dhaka) for the Danger screen. */
    fun clockDigital(): String =
        SimpleDateFormat("hh:mm:ss", Locale.US).apply { timeZone = dhaka }
            .format(Date())
    fun amPm(): String =
        SimpleDateFormat("a", Locale.US).apply { timeZone = dhaka }
            .format(Date())
    fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
    fun dateLine(): String =
        SimpleDateFormat("EEE, d MMM", Locale.US).apply { timeZone = dhaka }
            .format(Date())
    fun endsAtFull(endMs: Long): String =
        SimpleDateFormat("EEE, d MMM yyyy, h:mm a", Locale.US)
            .apply { timeZone = dhaka }.format(Date(endMs)) + " Dhaka"
    fun vibrate(ctx: Context, ms: Long = 200L) {
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE)
                as android.os.Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(
                    ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") v.vibrate(ms)
            }
        } catch (e: Exception) {
        }
    }
    fun endsAt(endMs: Long): String =
        "Ends " + SimpleDateFormat("h:mm a", Locale.US)
            .apply { timeZone = dhaka }.format(Date(endMs)) + " Dhaka"

    fun batteryPercent(ctx: Context): Int = try {
        val i = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        if (level < 0 || scale <= 0) -1 else level * 100 / scale
    } catch (e: Exception) {
        -1
    }

    fun isCharging(ctx: Context): Boolean = try {
        val i = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    } catch (e: Exception) {
        false
    }

    fun batteryText(ctx: Context): String {
        val pct = batteryPercent(ctx)
        if (pct < 0) return "Battery"
        return "Battery $pct%" + if (isCharging(ctx)) " (charging)" else ""
    }

    data class AppInfo(
        val label: String,
        val pkg: String,
        val icon: Drawable?,
        val system: Boolean
    )

    /** Launchable apps only (v3.1 fix: loading every package +
     *  icon, incl. hundreds of system apps, made the picker
     *  appear stuck/empty on ColorOS). MAIN/LAUNCHER query is
     *  fast and matches what the user can actually open. */
    @Volatile private var appsCache: List<AppInfo>? = null
    @Volatile private var appsCacheAt = 0L

    fun installedApps(ctx: Context, includeSystem: Boolean): List<AppInfo> {
        // v3.2: cache 5 min - reopening picker / tab switches
        // re-queried PackageManager + reloaded every icon.
        val cachedApps = appsCache
        if (cachedApps != null &&
            System.currentTimeMillis() - appsCacheAt < 300_000L) {
            return if (includeSystem) cachedApps
                   else cachedApps.filter { !it.system }
        }
        val loaded = installedAppsNow(ctx, true)
        appsCache = loaded
        appsCacheAt = System.currentTimeMillis()
        return if (includeSystem) loaded
               else loaded.filter { !it.system }
    }

    private fun installedAppsNow(
        ctx: Context, includeSystem: Boolean
    ): List<AppInfo> {
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, AppInfo>()
        try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            for (ri in pm.queryIntentActivities(intent, 0)) {
                val ai = ri.activityInfo?.applicationInfo ?: continue
                val pkg = ai.packageName
                if (pkg == ctx.packageName || out.containsKey(pkg)) continue
                val system =
                    (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (system && !includeSystem) continue
                out[pkg] = AppInfo(
                    label = try {
                        ri.loadLabel(pm).toString()
                    } catch (e: Exception) { pkg },
                    pkg = pkg,
                    icon = try { ri.loadIcon(pm) }
                           catch (e: Exception) { null },
                    system = system
                )
            }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "installedApps", e)
        }
        if (out.isEmpty()) {
            // Fallback: never show an empty All tab.
            try {
                for (ai in pm.getInstalledApplications(0)) {
                    if (ai.packageName == ctx.packageName) continue
                    if (pm.getLaunchIntentForPackage(ai.packageName)
                        == null) continue
                    val system = (ai.flags and
                        ApplicationInfo.FLAG_SYSTEM) != 0
                    out[ai.packageName] = AppInfo(
                        label = pm.getApplicationLabel(ai).toString(),
                        pkg = ai.packageName,
                        icon = try { pm.getApplicationIcon(ai) }
                               catch (e: Exception) { null },
                        system = system
                    )
                }
            } catch (e: Exception) {
                Prefs.recordError(ctx, "installedAppsFallback", e)
            }
        }
        return out.values.sortedWith(
            compareBy<AppInfo> { it.system }
                .thenBy { it.label.lowercase() }
        )
    }

    private val labelCache = HashMap<String, String>()
    private val iconCache = HashMap<String, Drawable?>()

    fun appLabel(ctx: Context, pkg: String): String {
        synchronized(labelCache) { labelCache[pkg]?.let { return it } }
        val label = appLabelNow(ctx, pkg)
        synchronized(labelCache) {
            if (labelCache.size > 200) labelCache.clear()
            labelCache[pkg] = label
        }
        return label
    }

    private fun appLabelNow(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    fun appIcon(ctx: Context, pkg: String): Drawable? {
        synchronized(iconCache) {
            if (iconCache.containsKey(pkg)) return iconCache[pkg]
        }
        val icon = try {
            ctx.packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
        synchronized(iconCache) {
            if (iconCache.size > 100) iconCache.clear()
            iconCache[pkg] = icon
        }
        return icon
    }

    /**
     * Packages Danger must NEVER block: own app, phone/dialer,
     * emergency, keyboard, (optionally SMS). The default LAUNCHER is
     * deliberately NOT essential: Home during Danger must land on the
     * Danger screen, never on the ColorOS home.
     */
    fun essentials(ctx: Context): Set<String> {
        val out = HashSet<String>()
        out.add(ctx.packageName)
        out.addAll(
            listOf(
                "com.android.dialer", "com.google.android.dialer",
                "com.android.phone", "com.android.server.telecom",
                "com.android.emergency", "com.coloros.dialer",
                "com.oplus.dialer", "com.android.contacts",
                "com.android.incallui", "com.coloros.incallui",
                "com.oplus.incallui", "com.oppo.incallui",
                "com.android.phone", "com.coloros.phone",
                "com.android.inputmethod.latin",
                "com.google.android.inputmethod.latin",
                "com.touchtype.swiftkey", "com.samsung.android.honeyboard"
            )
        )
        try {
            val pm = ctx.packageManager
            pm.resolveActivity(Intent(Intent.ACTION_DIAL), 0)
                ?.activityInfo?.packageName?.let { out.add(it) }
            if (Prefs.allowSms(ctx)) {
                pm.resolveActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_APP_MESSAGING), 0
                )?.activityInfo?.packageName?.let { out.add(it) }
                out.addAll(
                    listOf(
                        "com.android.mms",
                        "com.google.android.apps.messaging",
                        "com.coloros.mms", "com.oplus.mms"
                    )
                )
            }
            Settings.Secure.getString(
                ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD
            )?.substringBefore("/")?.let { out.add(it) }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "essentials", e)
        }
        return out
    }

    /** True only when HOME lands on Clarity Guard's own home activity. */
    fun isDefaultHome(ctx: Context): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(home, 0)
            ?.activityInfo?.packageName == ctx.packageName
    } catch (e: Exception) {
        false
    }

    fun isDeviceOwner(ctx: Context): Boolean = try {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as DevicePolicyManager
        dpm.isDeviceOwnerApp(ctx.packageName)
    } catch (e: Exception) {
        false
    }

    fun isDeviceAdmin(ctx: Context): Boolean = try {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE)
            as DevicePolicyManager
        dpm.isAdminActive(ComponentName(ctx, DeviceAdminReceiver::class.java))
    } catch (e: Exception) {
        false
    }

    fun accessibilityEnabled(ctx: Context): Boolean {
        // Service heartbeat is the ground truth (Settings flags lie on
        // some OEMs); fall back to the secure setting.
        if (Prefs.heartbeatAgeMs(ctx) in 0..90_000L) return true // v3.2: 30s heartbeat
        return try {
            val enabled = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""
            enabled.contains(ctx.packageName)
        } catch (e: Exception) {
            false
        }
    }
}
