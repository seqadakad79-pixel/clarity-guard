package com.clarityguard.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class GuardAccessibilityService : AccessibilityService() {

    private var lastBlockAt = 0L
    private var lastBlockedKey = ""
    private var lastVisibilityCheckAt = 0L
    private var lastSettingsCheckAt = 0L

    private val facebookApps = setOf("com.facebook.katana", "com.facebook.lite")
    private val instagramApps = setOf("com.instagram.android")
    private val youtubeApps = setOf("com.google.android.youtube")
    private val tiktokApps = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")

    // Screen-time usage cache: package -> (checkedAtMillis, limitExceeded).
    // Usage stats are queried at most once per 30s per package.
    private val usageCache = HashMap<String, Pair<Long, Boolean>>()
    private val browserApps = setOf(
        "com.android.chrome",
        "org.mozilla.firefox",
        "com.opera.browser",
        "com.brave.browser",
        "com.microsoft.emmx",
        "com.sec.android.app.sbrowser"
    )
    private val telegramApps = setOf(
        "org.telegram.messenger",
        "org.thunderdog.challegram"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Enforce current state immediately instead of waiting for the
        // first event (important right after a restart).
        Prefs.applyLauncherVisibility(this)
        Prefs.rearmFocusAlarm(this)
        Prefs.scheduleWatchdog(this)
    }

    override fun onInterrupt() {
        // Required override; nothing to clean up.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // Restore the launcher icon as soon as Focus Lock ends, even if the
        // alarm was delayed (throttled to once per 5 seconds).
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastVisibilityCheckAt > 5_000L) {
            lastVisibilityCheckAt = nowMs
            Prefs.applyLauncherVisibility(this)
        }
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        // Effective state: with schedule mode on, the power-off block only
        // applies inside its hours (or during Focus Lock).
        val powerBlockActive = Prefs.powerOffBlockActive(this)
        if (!Prefs.blockingActive(this) && !powerBlockActive &&
            !Prefs.focusActive(this)
        ) return

        val className = event.className?.toString() ?: ""

        // Power-off block: intercept the system power menu while active.
        // Note: a hardware forced restart (holding the power button) cannot
        // be blocked by any app.
        if (powerBlockActive && isPowerMenu(event, pkg, className)) {
            block("poweroff", "Power Off ব্লক করা আছে। PIN ছাড়া বন্ধ করা যাবে না।")
            return
        }

        // During Focus Lock, block Settings pages that manage Clarity Guard
        // itself (app info / uninstall / force stop / device admin /
        // accessibility), so the guard cannot be switched off mid-focus.
        if (Prefs.focusActive(this) && isOurSettingsPage(event, pkg, className)) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            block("settings", "Focus মোড চলছে। এখন Clarity Guard বন্ধ বা uninstall করা যাবে না।")
            return
        }

        if (!Prefs.blockingActive(this)) return

        // App blocker
        if (Prefs.blockedPackages(this).contains(pkg)) {
            block("app", "এই app ব্লক করা আছে: $pkg")
            return
        }

        // Daily screen-time limit
        val limit = Prefs.screenLimits(this)[pkg]
        if (limit != null && screenLimitExceeded(pkg, limit)) {
            block("screentime", "আজকের সময় শেষ। এই app দিনে $limit মিনিটের বেশি চলবে না।")
            return
        }

        val reelsForPkg = reelsEnabledFor(pkg)
        val needsText = reelsForPkg ||
            (Prefs.keywordBlockEnabled(this) && Prefs.keywords(this).isNotEmpty() &&
                browserApps.contains(pkg)) ||
            (Prefs.telegramEnabled(this) && telegramApps.contains(pkg))
        if (!needsText) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        val root = rootInActiveWindow ?: return
        val text = collectText(root, 0).lowercase()

        if (reelsForPkg) {
            val markers = listOf("reels", "shorts", "for you")
            if (markers.any { text.contains(it) } &&
                (className.contains("reel", ignoreCase = true) ||
                    className.contains("short", ignoreCase = true) ||
                    text.contains("reels") || text.contains("shorts"))
            ) {
                block("reels", "Reels/Shorts ব্লক করা আছে।")
                return
            }
        }

        if (Prefs.keywordBlockEnabled(this) && browserApps.contains(pkg)) {
            for (kw in Prefs.keywords(this)) {
                if (kw.isNotEmpty() && text.contains(kw.lowercase())) {
                    block("keyword", "Blocked keyword/domain: $kw")
                    return
                }
            }
        }

        if (Prefs.telegramEnabled(this) && telegramApps.contains(pkg)) {
            for (kw in Prefs.keywords(this)) {
                if (kw.isNotEmpty() && text.contains(kw.lowercase())) {
                    block("telegram", "Telegram content filter: $kw")
                    return
                }
            }
        }
    }

    /**
     * True when a Settings-like app is showing a page about Clarity Guard
     * itself. Requires our app name/package on screen plus a management
     * keyword, so the general Settings app list is not blocked. Note: a
     * normal app cannot remove itself from Settings > Apps; this blocks
     * opening its management page during Focus instead.
     */
    private fun isOurSettingsPage(
        event: AccessibilityEvent, pkg: String, className: String
    ): Boolean {
        val settingsApps = setOf(
            "com.android.settings",
            "com.miui.securitycenter",
            "com.samsung.android.settings",
            "com.coloros.settings",
            "com.oppo.settings"
        )
        if (!settingsApps.contains(pkg) && !pkg.contains("settings")) return false
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return false
        val now = System.currentTimeMillis()
        if (now - lastSettingsCheckAt < 800L) return false
        lastSettingsCheckAt = now

        val root = rootInActiveWindow ?: return false
        val text = collectText(root, 0).lowercase()
        val aboutUs = text.contains("clarity guard") || text.contains(packageName)
        if (!aboutUs) return false
        val cls = className.lowercase()
        val classMarkers = listOf(
            "installedappdetails", "appinfo", "uninstall", "deviceadmin",
            "accessibilitysettings", "appops"
        )
        if (classMarkers.any { cls.contains(it) }) return true
        val keywords = listOf(
            "uninstall", "force stop", "app info", "device admin",
            "deactivate", "আনইনস্টল", "বন্ধ করুন"
        )
        return keywords.any { text.contains(it) }
    }

    private fun reelsEnabledFor(pkg: String): Boolean = when {
        facebookApps.contains(pkg) -> Prefs.fbReelsEnabled(this)
        instagramApps.contains(pkg) -> Prefs.igReelsEnabled(this)
        youtubeApps.contains(pkg) -> Prefs.ytShortsEnabled(this)
        tiktokApps.contains(pkg) -> Prefs.tiktokEnabled(this)
        else -> false
    }

    private fun screenLimitExceeded(pkg: String, limitMinutes: Int): Boolean {
        val now = System.currentTimeMillis()
        val cached = usageCache[pkg]
        if (cached != null && now - cached.first < 30_000L) return cached.second
        val used = UsageStatsHelper.usageTodayMinutesFor(this, pkg)
        val exceeded = used >= limitMinutes
        usageCache[pkg] = now to exceeded
        return exceeded
    }

    /**
     * Detects the system power menu. Class-name match on SystemUI's power
     * dialog classes, plus a text check that only runs on window-state
     * changes (never on content changes, so notifications mentioning
     * "restart" etc. cannot false-trigger) and needs two power-menu markers.
     */
    private fun isPowerMenu(event: AccessibilityEvent, pkg: String, className: String): Boolean {
        val systemUi = pkg == "com.android.systemui" || pkg == "android" ||
            pkg.endsWith(".systemui")
        if (!systemUi) return false

        val cls = className.lowercase()
        val classMarkers = listOf(
            "globalactions", "powermenu", "powerdialog", "poweroff",
            "shutdowndialog", "restartdialog", "globalactionsdialog"
        )
        if (classMarkers.any { cls.contains(it) }) return true

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return false
        val root = rootInActiveWindow ?: return false
        val text = collectText(root, 0).lowercase()
        val textMarkers = listOf(
            "power off", "restart", "emergency mode", "emergency call",
            "বন্ধ করুন", "রিস্টার্ট", "জরুরি"
        )
        return textMarkers.count { text.contains(it) } >= 2
    }

    private fun collectText(node: AccessibilityNodeInfo?, depth: Int): String {
        if (node == null || depth > 6) return ""
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        node.viewIdResourceName?.let { sb.append(it).append(' ') }
        val count = minOf(node.childCount, 40)
        for (i in 0 until count) {
            sb.append(collectText(node.getChild(i), depth + 1))
            if (sb.length > 4000) break
        }
        return sb.toString()
    }

    private fun block(reason: String, message: String) {
        val now = System.currentTimeMillis()
        val key = reason + message
        if (key == lastBlockedKey && now - lastBlockAt < 3000) return
        lastBlockedKey = key
        lastBlockAt = now
        Prefs.recordBlock(this, reason)
        val intent = Intent(this, BlockActivity::class.java)
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
        intent.putExtra(BlockActivity.EXTRA_REASON, message)
        startActivity(intent)
    }
}
