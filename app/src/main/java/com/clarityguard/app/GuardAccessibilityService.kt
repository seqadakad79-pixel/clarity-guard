package com.clarityguard.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class GuardAccessibilityService : AccessibilityService() {

    private var lastBlockAt = 0L
    private var lastBlockedKey = ""

    private val reelsApps = setOf(
        "com.facebook.katana",
        "com.facebook.lite",
        "com.instagram.android",
        "com.google.android.youtube",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill"
    )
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
    }

    override fun onInterrupt() {
        // Required override; nothing to clean up.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (!Prefs.blockingActive(this) && !Prefs.powerOffBlock(this)) return

        val className = event.className?.toString() ?: ""

        // Power-off block: intercept the system power menu when enabled.
        if (Prefs.powerOffBlock(this) && pkg == "com.android.systemui" &&
            (className.contains("GlobalActions", ignoreCase = true) ||
                className.contains("Power", ignoreCase = true))
        ) {
            block("poweroff", "Power Off ব্লক করা আছে। PIN ছাড়া বন্ধ করা যাবে না।")
            return
        }

        if (!Prefs.blockingActive(this)) return

        // App blocker
        if (Prefs.blockedPackages(this).contains(pkg)) {
            block("app", "এই app ব্লক করা আছে: $pkg")
            return
        }

        val needsText = (Prefs.reelsEnabled(this) && reelsApps.contains(pkg)) ||
            (Prefs.keywords(this).isNotEmpty() && browserApps.contains(pkg)) ||
            (Prefs.telegramEnabled(this) && telegramApps.contains(pkg))
        if (!needsText) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        val root = rootInActiveWindow ?: return
        val text = collectText(root, 0).lowercase()

        if (Prefs.reelsEnabled(this) && reelsApps.contains(pkg)) {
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

        if (browserApps.contains(pkg)) {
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
