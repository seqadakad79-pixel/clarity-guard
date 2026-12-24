package com.clarityguard.app

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings

/**
 * Danger Lock total enforcement (v1.3.7): "Danger ON means every app and
 * background app is disabled, only allowed apps run."
 *
 * Honest platform limits for a normal app:
 *  - It cannot truly disable other packages (setApplicationEnabledSetting
 *    needs system signature) and cannot remove Back/Recents/Home from the
 *    system navigation bar.
 *  - What it CAN do, and does here: killBackgroundProcesses() for every
 *    non-allowed user app on start and every 30s, foreground blocking via
 *    the accessibility watchdog (1s), Recents/Home interception back to
 *    the Danger screen, and optional screen pinning (lock task).
 *  - Device Owner (official provisioning) unlocks the real thing:
 *    setPackagesSuspended() for non-allowed apps + lock-task whitelist.
 *    All owner calls are guarded and no-op on normal installs.
 */
object DangerEnforcer {

    @Volatile private var lastKillAt = 0L
    @Volatile private var killing = false

    /** Packages Danger must never block/kill/suspend. */
    fun essentials(ctx: Context): Set<String> {
        val out = HashSet<String>()
        out.add(ctx.packageName)
        out.addAll(
            listOf(
                "com.android.systemui", "android",
                "com.android.dialer", "com.google.android.dialer",
                "com.android.phone", "com.android.server.telecom",
                "com.android.emergency", "com.coloros.dialer",
                "com.oplus.dialer", "com.android.contacts",
                "com.android.inputmethod.latin",
                "com.google.android.inputmethod.latin",
                "com.touchtype.swiftkey", "com.samsung.android.honeyboard"
            )
        )
        try {
            val pm = ctx.packageManager
            pm.resolveActivity(Intent(Intent.ACTION_DIAL), 0)
                ?.activityInfo?.packageName?.let { out.add(it) }
            if (Prefs.dangerAllowSms(ctx)) {
                pm.resolveActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_APP_MESSAGING), 0
                )?.activityInfo?.packageName?.let { out.add(it) }
                out.addAll(
                    listOf(
                        "com.android.mms", "com.google.android.apps.messaging",
                        "com.coloros.mms", "com.oplus.mms"
                    )
                )
            }
            Settings.Secure.getString(
                ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD
            )?.substringBefore("/")?.let { out.add(it) }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "dangerEssentials", e)
        }
        return out
    }

    /** Installed user apps (never system apps). */
    fun userApps(ctx: Context): List<String> = try {
        ctx.packageManager.getInstalledApplications(0)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it.packageName }
    } catch (e: Exception) {
        Prefs.recordError(ctx, "userApps", e)
        emptyList()
    }

    fun nonAllowedUserApps(ctx: Context): List<String> {
        val keep = essentials(ctx) + Prefs.dangerWhitelist(ctx)
        return userApps(ctx).filter { it !in keep }
    }

    fun isDefaultHome(ctx: Context): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(home, 0)
            ?.activityInfo?.packageName == ctx.packageName
    } catch (e: Exception) {
        false
    }

    /**
     * Kill background processes of every non-allowed user app. Runs on a
     * background thread, at most once per [minGapMs]. Android may restart
     * some apps' services later; the 30s repeat + foreground watchdog
     * cover that. Count is recorded for Diagnostics.
     */
    fun killBackgroundApps(ctx: Context, minGapMs: Long = 25_000L) {
        val now = System.currentTimeMillis()
        if (killing || now - lastKillAt < minGapMs) return
        lastKillAt = now
        killing = true
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE)
                    as ActivityManager
                var count = 0
                for (pkg in nonAllowedUserApps(appCtx)) {
                    try {
                        am.killBackgroundProcesses(pkg)
                        count++
                    } catch (e: Exception) {
                        // One stubborn package must not stop the sweep.
                    }
                }
                Prefs.recordBackgroundKills(appCtx, count)
            } catch (e: Exception) {
                Prefs.recordError(appCtx, "killBackground", e)
            } finally {
                killing = false
            }
        }.start()
    }

    /**
     * Device Owner only: suspend every non-allowed user package during
     * Danger (true disable: icon greyed, cannot launch, notifications
     * held) and whitelist lock-task packages. Unsuspends everything we
     * suspended when Danger ends. No-op on normal installs.
     */
    fun applyOwnerDangerState(ctx: Context) {
        if (!Prefs.isDeviceOwner(ctx)) return
        try {
            val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE)
                as DevicePolicyManager
            val admin = ComponentName(ctx, DeviceAdminReceiver::class.java)
            if (Prefs.dangerLockActive(ctx)) {
                val targets = nonAllowedUserApps(ctx)
                if (Build.VERSION.SDK_INT >= 24 && targets.isNotEmpty()) {
                    dpm.setPackagesSuspended(
                        admin, targets.toTypedArray(), true
                    )
                    Prefs.setSuspendedPackages(ctx, targets.toSet())
                }
                if (Build.VERSION.SDK_INT >= 21) {
                    val lockPkgs = (Prefs.dangerWhitelist(ctx) +
                        essentials(ctx)).toTypedArray()
                    dpm.setLockTaskPackages(admin, lockPkgs)
                }
            } else {
                val suspended = Prefs.suspendedPackages(ctx)
                if (Build.VERSION.SDK_INT >= 24 && suspended.isNotEmpty()) {
                    dpm.setPackagesSuspended(
                        admin, suspended.toTypedArray(), false
                    )
                    Prefs.setSuspendedPackages(ctx, emptySet())
                }
            }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "ownerDanger", e)
        }
    }
}
