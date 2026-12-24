package com.clarityguard.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

class GuardAccessibilityService : AccessibilityService() {

    private var lastBlockAt = 0L
    private var lastBlockedKey = ""
    private var lastVisibilityCheckAt = 0L
    private var lastSettingsCheckAt = 0L
    private var lastHeartbeatAt = 0L
    private var lastEventRecordAt = 0L
    private var overlayView: View? = null
    private val handler = Handler(Looper.getMainLooper())

    private val facebookApps = setOf("com.facebook.katana", "com.facebook.lite")
    private val instagramApps = setOf("com.instagram.android")
    private val youtubeApps = setOf("com.google.android.youtube")
    private val tiktokApps = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val browserApps = setOf(
        "com.android.chrome", "org.mozilla.firefox", "com.opera.browser",
        "com.brave.browser", "com.microsoft.emmx", "com.sec.android.app.sbrowser"
    )
    private val telegramApps = setOf(
        "org.telegram.messenger", "org.thunderdog.challegram"
    )
    private val usageCache = HashMap<String, Pair<Long, Boolean>>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            Prefs.recordHeartbeat(this)
            Prefs.applyLauncherVisibility(this)
            Prefs.rearmFocusAlarm(this)
            Prefs.scheduleWatchdog(this)
        } catch (e: Exception) {
            Prefs.recordError(this, "onServiceConnected", e)
        }
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            handleEvent(event)
        } catch (e: Exception) {
            Prefs.recordError(this, "onAccessibilityEvent", e)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHeartbeatAt > 5_000L) {
            lastHeartbeatAt = nowMs
            Prefs.recordHeartbeat(this)
        }
        if (nowMs - lastVisibilityCheckAt > 5_000L) {
            lastVisibilityCheckAt = nowMs
            Prefs.applyLauncherVisibility(this)
        }
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            nowMs - lastEventRecordAt > 2_000L
        ) {
            lastEventRecordAt = nowMs
            Prefs.recordLastEvent(this, pkg)
        }
        val className = event.className?.toString() ?: ""
        val protection = Prefs.isProtectionEnabled(this)
        val focus = Prefs.focusActive(this)

        if (Prefs.powerOffBlockActive(this) && isPowerMenu(event, pkg, className)) {
            block("poweroff", pkg, "Power Off ব্লক করা আছে। PIN ছাড়া বন্ধ করা যাবে না।")
            return
        }
        if (focus && isOurSettingsPage(event, pkg, className)) {
            block("settings", pkg, "Focus মোড চলছে। এখন Clarity Guard বন্ধ বা uninstall করা যাবে না।")
            return
        }
        if (!protection && !focus) return

        // App Block list: blocked ALL the time (schedule does not gate it).
        if (Prefs.blockedPackages(this).contains(pkg)) {
            block("app", pkg, "এই app ব্লক করা আছে।")
            return
        }
        // Schedule Block list: only inside window / Block Now / Focus.
        if (Prefs.scheduleAppsActive(this) && Prefs.schedulePackages(this).contains(pkg)) {
            block("schedule", pkg, "Schedule Block চলছে। নির্ধারিত সময় শেষ হলে খুলবে।")
            return
        }
        if (Prefs.blockingActive(this) && tiktokApps.contains(pkg) && Prefs.tiktokEnabled(this)) {
            block("tiktok", pkg, "TikTok ব্লক করা আছে।")
            return
        }
        val limit = Prefs.screenLimits(this)[pkg]
        if (limit != null && screenLimitExceeded(pkg, limit)) {
            block("screentime", pkg, "আজকের সময় শেষ। এই app দিনে $limit মিনিটের বেশি চলবে না।")
            return
        }
        if (!Prefs.blockingActive(this)) return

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
        val cls = className.lowercase()

        if (reelsForPkg && isReelsSection(pkg, cls, text)) {
            block("reels", pkg, "Reels/Shorts ব্লক করা আছে।")
            return
        }
        if (Prefs.keywordBlockEnabled(this) && browserApps.contains(pkg)) {
            for (kw in Prefs.keywords(this)) {
                if (kw.isNotEmpty() && text.contains(kw.lowercase())) {
                    block("keyword", pkg, "Blocked keyword/domain: $kw")
                    return
                }
            }
        }
        if (Prefs.telegramEnabled(this) && telegramApps.contains(pkg)) {
            for (kw in Prefs.keywords(this)) {
                if (kw.isNotEmpty() && text.contains(kw.lowercase())) {
                    block("telegram", pkg, "Telegram content filter: $kw")
                    return
                }
            }
        }
    }

    private fun isReelsSection(pkg: String, cls: String, text: String): Boolean {
        val idMarkers = listOf("reel", "clips", "shorts", "short_video", "immersive")
        if (idMarkers.any { cls.contains(it) || text.contains(it) } &&
            (text.contains("reels") || text.contains("shorts") ||
                cls.contains("reel") || cls.contains("clips") || cls.contains("short"))
        ) return true
        if (youtubeApps.contains(pkg) && text.contains("shorts") &&
            (text.contains("subscribe") || text.contains("remix") ||
                cls.contains("reel") || cls.contains("short"))
        ) return true
        if ((facebookApps.contains(pkg) || instagramApps.contains(pkg)) &&
            text.contains("reels") &&
            (text.contains("create reel") || cls.contains("video") ||
                cls.contains("reel") || cls.contains("clips"))
        ) return true
        return false
    }

    private fun isOurSettingsPage(event: AccessibilityEvent, pkg: String, className: String): Boolean {
        val settingsLike = pkg.contains("settings") || pkg.contains("coloros") ||
            pkg.contains("oplus") || pkg == "com.miui.securitycenter" ||
            pkg.contains("securitycenter") || pkg.contains("safecenter")
        if (!settingsLike) return false
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return false
        val now = System.currentTimeMillis()
        if (now - lastSettingsCheckAt < 800L) return false
        lastSettingsCheckAt = now
        val root = rootInActiveWindow ?: return false
        val text = collectText(root, 0).lowercase()
        if (!text.contains("clarity guard") && !text.contains(packageName)) return false
        val cls = className.lowercase()
        val classMarkers = listOf(
            "installedappdetails", "appinfo", "uninstall", "deviceadmin",
            "accessibility", "appops"
        )
        if (classMarkers.any { cls.contains(it) }) return true
        val keywords = listOf(
            "uninstall", "force stop", "app info", "device admin",
            "deactivate", "use clarity guard", "আনইনস্টল", "বন্ধ করুন"
        )
        return keywords.any { text.contains(it) }
    }

    private fun reelsEnabledFor(pkg: String): Boolean = when {
        facebookApps.contains(pkg) -> Prefs.fbReelsEnabled(this)
        instagramApps.contains(pkg) -> Prefs.igReelsEnabled(this)
        youtubeApps.contains(pkg) -> Prefs.ytShortsEnabled(this)
        else -> false
    }

    private fun screenLimitExceeded(pkg: String, limitMinutes: Int): Boolean {
        val now = System.currentTimeMillis()
        val cached = usageCache[pkg]
        if (cached != null && now - cached.first < 30_000L) return cached.second
        val used = try {
            UsageStatsHelper.usageTodayMinutesFor(this, pkg)
        } catch (e: Exception) {
            Prefs.recordError(this, "usageStats", e)
            0
        }
        val exceeded = used >= limitMinutes
        usageCache[pkg] = now to exceeded
        return exceeded
    }

    private fun isPowerMenu(event: AccessibilityEvent, pkg: String, className: String): Boolean {
        val systemUi = pkg == "com.android.systemui" || pkg == "android" ||
            pkg.endsWith(".systemui") || pkg.contains("globalactions") ||
            pkg.contains("coloros") || pkg.contains("oplus")
        if (!systemUi) return false
        val cls = className.lowercase()
        val classMarkers = listOf(
            "globalactions", "powermenu", "powerdialog", "poweroff",
            "shutdowndialog", "restartdialog", "poweroptions", "shutdown",
            "colorospower", "opluspower", "powermenuactivity"
        )
        if (classMarkers.any { cls.contains(it) }) return true
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return false
        val root = rootInActiveWindow ?: return false
        val text = collectText(root, 0).lowercase()
        if (text.contains("power off") || text.contains("পাওয়ার অফ")) return true
        val textMarkers = listOf("restart", "emergency", "বন্ধ করুন", "রিস্টার্ট", "জরুরি", "power", "shutdown")
        return textMarkers.count { text.contains(it) } >= 2
    }

    private fun collectText(node: AccessibilityNodeInfo?, depth: Int): String {
        if (node == null || depth > 10) return ""
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(' ') }
        node.contentDescription?.let { sb.append(it).append(' ') }
        node.viewIdResourceName?.let { sb.append(it).append(' ') }
        val count = minOf(node.childCount, 60)
        for (i in 0 until count) {
            sb.append(collectText(node.getChild(i), depth + 1))
            if (sb.length > 8000) break
        }
        return sb.toString()
    }

    /**
     * Blocking that cannot silently fail: HOME first (exits the blocked app
     * even if UI routes are refused), then overlay if permitted, else the
     * block activity. Previously only startActivity was used, which Android
     * background-launch restrictions can drop without any error.
     */
    private fun block(reason: String, pkg: String, message: String) {
        val now = System.currentTimeMillis()
        val key = reason + pkg
        if (key == lastBlockedKey && now - lastBlockAt < 1_500L) return
        lastBlockedKey = key
        lastBlockAt = now
        Prefs.recordBlock(this, reason, pkg)
        performGlobalAction(GLOBAL_ACTION_HOME)
        if (!showOverlay(message)) {
            try {
                val intent = Intent(this, BlockActivity::class.java)
                intent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                intent.putExtra(BlockActivity.EXTRA_REASON, message)
                startActivity(intent)
            } catch (e: Exception) {
                Prefs.recordError(this, "blockActivity", e)
            }
        }
    }

    private fun showOverlay(message: String): Boolean {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return false
        return try {
            removeOverlay()
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val view = TextView(this)
            view.text = "Clarity Guard\n\n$message\n\n(বন্ধ করতে tap করো)"
            view.setTextColor(Color.WHITE)
            view.textSize = 20f
            view.gravity = Gravity.CENTER
            view.setBackgroundColor(Color.parseColor("#0B1226"))
            view.setPadding(64, 64, 64, 64)
            view.setOnClickListener { removeOverlay() }
            val type = if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(view, params)
            overlayView = view
            handler.postDelayed({ removeOverlay() }, 3_500L)
            true
        } catch (e: Exception) {
            Prefs.recordError(this, "overlay", e)
            false
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (e: Exception) {
        }
    }
}
