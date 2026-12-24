package com.clarityguard.app

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/**
 * Single source for "apps on this phone" used by App Picker (App Block /
 * Schedule / Danger Lock whitelist) and Screen Time.
 *
 * v1.3 only listed MAIN/LAUNCHER apps, so apps without a launcher entry
 * never appeared ("not all apps are shown"). This loader merges:
 *  - getInstalledApplications (every installed package, QUERY_ALL_PACKAGES
 *    is declared), and
 *  - the launcher query (to know which apps have a launcher entry),
 * deduped by package. User apps are always included; system apps are
 * included when [includeSystem] is true or the package is in [alwaysInclude]
 * (already selected/blocked/limited apps must stay visible so they can be
 * un-selected). Icons are NOT loaded here — callers load them lazily per
 * row via [icon] with their own cache, so opening the list cannot OOM a
 * low-end phone by decoding hundreds of icons up front.
 */
object AppListLoader {

    data class Entry(
        val label: String,
        val packageName: String,
        val isSystem: Boolean,
        val hasLauncher: Boolean
    )

    fun load(
        ctx: Context,
        includeSystem: Boolean,
        alwaysInclude: Set<String>
    ): List<Entry> {
        val pm = ctx.packageManager
        val launcherPkgs = HashSet<String>()
        try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            for (ri in pm.queryIntentActivities(intent, 0)) {
                ri.activityInfo?.packageName?.let { launcherPkgs.add(it) }
            }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "appListLauncher", e)
        }

        val byPackage = LinkedHashMap<String, Entry>()
        try {
            for (info in pm.getInstalledApplications(0)) {
                val pkg = info.packageName ?: continue
                if (pkg == ctx.packageName) continue
                val isSystem =
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                if (isSystem && !includeSystem && !alwaysInclude.contains(pkg)) {
                    continue
                }
                val label = try {
                    pm.getApplicationLabel(info).toString()
                } catch (e: Exception) {
                    pkg
                }
                if (label.isBlank()) continue
                byPackage[pkg] = Entry(
                    label = label,
                    packageName = pkg,
                    isSystem = isSystem,
                    hasLauncher = launcherPkgs.contains(pkg)
                )
            }
        } catch (e: Exception) {
            Prefs.recordError(ctx, "appListInstalled", e)
        }

        // Fallback / completeness: launcher apps and selected packages that
        // getInstalledApplications somehow missed still appear.
        for (pkg in launcherPkgs + alwaysInclude) {
            if (pkg == ctx.packageName || byPackage.containsKey(pkg)) continue
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                val isSystem =
                    (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                if (isSystem && !includeSystem && !alwaysInclude.contains(pkg)) {
                    continue
                }
                val label = try {
                    pm.getApplicationLabel(info).toString()
                } catch (e: Exception) {
                    pkg
                }
                byPackage[pkg] = Entry(label, pkg, isSystem, launcherPkgs.contains(pkg))
            } catch (e: Exception) {
                // Package not actually installed (stale selection): skip.
            }
        }

        val result = byPackage.values.toList()
        Prefs.recordAppCount(ctx, result.size)
        return result
    }

    /** Lazy per-row icon; returns null instead of crashing on odd packages. */
    fun icon(ctx: Context, pkg: String): Drawable? = try {
        ctx.packageManager.getApplicationIcon(pkg)
    } catch (e: Exception) {
        null
    }
}
