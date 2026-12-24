package com.clarityguard.app

import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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

/**
 * Danger Lock enforcement core (v2.0 clean rebuild). ONE job:
 * while Danger runs, only whitelisted apps + essentials may be
 * foreground; everything else returns to the Danger screen.
 *
 * Escape paths closed here (Sakib: random clicks escaped to the old
 * ColorOS home in v1.3.7):
 *  1. NEVER GLOBAL_ACTION_HOME unless Clarity is the default home.
 *     With ColorOS default, HOME *is* the escape. We launch the
 *     Danger activity directly instead.
 *  2. Event-driven relaunch on window-state change (launcher,
 *     recents, settings, systemui, any non-allowed app) + a 300ms
 *     watchdog while Danger runs. No throttle drops the final
 *     relaunch: rapid calls dedupe at 300ms and the last one is
 *     always scheduled.
 *  3. Verify loop: 500ms after a relaunch, if a non-allowed window
 *     is still foreground (launch dropped by background limits),
 *     cover it with a touch-consuming overlay and relaunch again,
 *     until our screen / an allowed app is confirmed foreground.
 *  4. Shade collapses on open; Settings is fully blocked; the only
 *     exempt window is the system Internet/Wi-Fi panel opened from
 *     our own toggle (panel grace), where the data switch is
 *     auto-clicked once (data intent) and Back returns to Danger.
 *  5. Background sweep every 30s kills non-allowed user apps.
 * Honest limit: a normal app cannot remove Back/Recents/Home from
 * the nav bar; interception pulls the user back to Danger, so with
 * ColorOS as default home a brief flash is possible. Clarity as
 * Home app or screen pinning removes the flash.
 */
class DangerService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var wasActive = false
    private var lastHeartbeatAt = 0L
    private var lastRelaunchAt = 0L
    private var pendingRelaunch: Runnable? = null
    private var verifyRunnable: Runnable? = null
    private var overlay: View? = null
    private var lastKillAt = 0L
    private var essentialsCache: Set<String> = emptySet()
    private var essentialsCacheAt = 0L
    private var launcherCache: Set<String>? = null
    private var screenReceiver: BroadcastReceiver? = null

    // 300ms watchdog during Danger; idle heartbeat otherwise.
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                val active = Prefs.dangerActive(this@DangerService)
                if (active) {
                    warnBeforeEnd()
                    killBackgroundSweep()
                    val root = rootInActiveWindow
                    val pkg = root?.packageName?.toString() ?: ""
                    if (pkg == packageName) removeOverlay()
                    if (pkg.isNotEmpty() && pkg != packageName) {
                        evaluate(pkg, root?.className?.toString() ?: "")
                    }
                } else if (wasActive) {
                    removeOverlay()
                }
                wasActive = active
                val now = System.currentTimeMillis()
                if (now - lastHeartbeatAt > 5_000L) {
                    lastHeartbeatAt = now
                    Prefs.recordHeartbeat(this@DangerService)
                }
            } catch (e: Exception) {
                Prefs.recordError(this@DangerService, "watchdog", e)
            }
            handler.postDelayed(
                this,
                if (Prefs.dangerActive(this@DangerService)) 300L else 5_000L
            )
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Prefs.recordHeartbeat(this)
        if (!running) {
            running = true
            handler.post(watchdog)
        }
        registerScreenReceiver()
        // Boot / service restart during Danger: go straight to Danger.
        if (Prefs.dangerActive(this)) launchDanger("service-start", "")
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        try {
            screenReceiver?.let { unregisterReceiver(it) }
        } catch (e: Exception) {
        }
        screenReceiver = null
        handler.removeCallbacks(watchdog)
        removeOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == packageName) {
                removeOverlay()
                return
            }
            if (!Prefs.dangerActive(this)) return
            val type = event.eventType
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            ) return
            evaluate(pkg, event.className?.toString() ?: "")
        } catch (e: Exception) {
            Prefs.recordError(this, "event", e)
        }
    }

    /**
     * Lock system: screen off/on or unlock during Danger returns
     * straight to the Danger screen. (Hardware power-off/restart
     * cannot be stopped by any app; after reboot BootReceiver +
     * service-start return to Danger while time remains.)
     */
    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent?) {
                try {
                    if (!Prefs.dangerActive(ctx)) return
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_ON,
                        Intent.ACTION_USER_PRESENT ->
                            launchDanger("wake", "")
                        Intent.ACTION_SCREEN_OFF -> removeOverlay()
                    }
                } catch (e: Exception) {
                    Prefs.recordError(ctx, "screenReceiver", e)
                }
            }
        }
        try {
            registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            })
            screenReceiver = receiver
        } catch (e: Exception) {
            Prefs.recordError(this, "registerScreen", e)
        }
    }

    /** Warning 1 minute before timed Danger ends. */
    private fun warnBeforeEnd() {
        try {
            if (Prefs.dangerUnlimited(this)) return
            val end = Prefs.dangerEnd(this)
            val remaining = end - System.currentTimeMillis()
            if (remaining in 1..65_000L &&
                Prefs.warnedEndFor(this) != end
            ) {
                Prefs.markWarnedEnd(this, end)
                Util.vibrate(this, 600L)
                val nm = getSystemService(
                    android.content.Context.NOTIFICATION_SERVICE
                ) as android.app.NotificationManager
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(
                        android.app.NotificationChannel(
                            "danger", "Danger Lock",
                            android.app.NotificationManager
                                .IMPORTANCE_HIGH
                        )
                    )
                }
                val builder = if (
                    android.os.Build.VERSION.SDK_INT >= 26
                ) {
                    android.app.Notification.Builder(this, "danger")
                } else {
                    @Suppress("DEPRECATION")
                    android.app.Notification.Builder(this)
                }
                nm.notify(
                    7301,
                    builder.setSmallIcon(R.drawable.ic_shield)
                        .setContentTitle("Danger Lock ending soon")
                        .setContentText(
                            "Danger Lock ends in about 1 minute."
                        )
                        .setAutoCancel(true)
                        .build()
                )
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "warnBeforeEnd", e)
        }
    }

    /** The whole state machine. [pkg] is a foreground window. */
    private fun evaluate(pkg: String, className: String) {
        if (!Prefs.dangerActive(this) || pkg == packageName) return
        val cls = className.lowercase()

        // Exempt: system panel opened from our toggle (Data/Wi-Fi).
        if (Prefs.panelGraceActive(this) && isPanelWindow(pkg, cls)) {
            if (Prefs.dataIntentActive(this)) autoClickDataSwitch()
            return
        }
        // Power menu during Danger: dismiss, back to Danger.
        if (isPowerWindow(pkg, cls)) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            launchDanger("power-menu", pkg)
            return
        }
        // Shade / quick settings: collapse immediately.
        if (isShadeWindow(pkg, cls)) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return
        }
        // Status/navigation bars and lock screen are not escapes.
        if (isSystemUi(pkg) && (cls.contains("statusbar") ||
                cls.contains("navigationbar") || cls.contains("keyguard"))
        ) return

        val allowed = Prefs.whitelist(this).contains(pkg) ||
            essentials().contains(pkg)
        if (allowed && !isLauncher(pkg) && !isSettings(pkg) &&
            !isRecents(pkg, cls)
        ) {
            // Allowed app foreground: overlay must NEVER cover it
            // (v2.0 overlay could sit over MX Player eating taps).
            removeOverlay()
            return
        }

        // Everything else: launcher (Home), recents, settings,
        // systemui windows, any non-allowed app -> Danger screen.
        Prefs.recordBlocked(this, pkg)
        launchDanger("blocked", pkg)
    }

    /**
     * Launch the Danger screen directly. Dedupe 300ms but always keep
     * the final relaunch; then verify foreground and retry if needed.
     */
    private fun launchDanger(kind: String, fromPkg: String) {
        val now = System.currentTimeMillis()
        if (now - lastRelaunchAt < 300L) {
            pendingRelaunch?.let { handler.removeCallbacks(it) }
            val r = Runnable { launchDanger(kind, fromPkg) }
            pendingRelaunch = r
            handler.postDelayed(r, 320L)
            return
        }
        lastRelaunchAt = now
        try {
            startActivity(
                Intent(this, DangerHomeActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            )
        } catch (e: Exception) {
            Prefs.recordError(this, "launchDanger", e)
        }
        scheduleVerify(kind, fromPkg)
    }

    private fun scheduleVerify(kind: String, fromPkg: String) {
        verifyRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            try {
                if (!Prefs.dangerActive(this)) {
                    removeOverlay()
                    return@Runnable
                }
                val root = rootInActiveWindow
                val fg = root?.packageName?.toString() ?: ""
                val cls = root?.className?.toString()?.lowercase() ?: ""
                val safe = fg == packageName ||
                    Prefs.whitelist(this).contains(fg) ||
                    (essentials().contains(fg) && !isLauncher(fg) &&
                        !isSettings(fg) && !isRecents(fg, cls) &&
                        !isShadeWindow(fg, cls)) ||
                    (Prefs.panelGraceActive(this) && isPanelWindow(fg, cls)) ||
                    (isSystemUi(fg) && (cls.contains("statusbar") ||
                        cls.contains("navigationbar") ||
                        cls.contains("keyguard")))
                if (safe) {
                    removeOverlay()
                    return@Runnable
                }
                // Still outside: cover + relaunch, repeat via verify.
                showOverlay()
                lastRelaunchAt = 0L
                launchDanger(kind, fromPkg)
            } catch (e: Exception) {
                Prefs.recordError(this, "verify", e)
            }
        }
        verifyRunnable = r
        handler.postDelayed(r, 500L)
    }

    // ---- overlay: full-screen, consumes all touches, no auto-remove
    // during Danger (removed only when our screen is foreground). ----
    private fun showOverlay() {
        if (overlay != null) return
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            return
        }
        try {
            val view = TextView(this).apply {
                text = "Clarity Guard\n\nDanger Lock is active - only " +
                    "selected apps are allowed.\n\nStay Focus Your Goal"
                setTextColor(Color.WHITE)
                textSize = 20f
                gravity = Gravity.CENTER
                setBackgroundColor(Color.BLACK)
                setPadding(64, 64, 64, 64)
                isClickable = true
                setOnTouchListener { _, _ -> true }
            }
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
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .addView(view, params)
            overlay = view
        } catch (e: Exception) {
            Prefs.recordError(this, "overlay", e)
        }
    }

    private fun removeOverlay() {
        val view = overlay ?: return
        overlay = null
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .removeView(view)
        } catch (e: Exception) {
        }
    }

    // ---- background sweep: non-allowed user apps killed every 30s ----
    private fun killBackgroundSweep() {
        val now = System.currentTimeMillis()
        if (now - lastKillAt < 30_000L) return
        lastKillAt = now
        val keep = essentials() + Prefs.whitelist(this)
        Thread {
            try {
                val am = getSystemService(ACTIVITY_SERVICE)
                    as ActivityManager
                for (ai in packageManager.getInstalledApplications(0)) {
                    val system = (ai.flags and
                        android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    if (!system && ai.packageName !in keep) {
                        try {
                            am.killBackgroundProcesses(ai.packageName)
                        } catch (e: Exception) {
                        }
                    }
                }
            } catch (e: Exception) {
                Prefs.recordError(this, "killSweep", e)
            }
        }.start()
    }

    // ---- one-tap mobile data: click the panel switch once ----
    private fun autoClickDataSwitch() {
        try {
            val root = rootInActiveWindow ?: return
            val target = findDataNode(root, 0) ?: return
            var node: AccessibilityNodeInfo? = target
            var hops = 0
            while (node != null && hops < 6) {
                if (node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    Prefs.clearDataIntent(this)
                    handler.postDelayed({
                        // Back returns to the Danger screen (the panel
                        // was opened from there). If anything else is
                        // foreground, the watchdog relaunches Danger.
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }, 700L)
                    return
                }
                node = node.parent
                hops++
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "dataAutoClick", e)
        }
    }

    private fun findDataNode(
        node: AccessibilityNodeInfo?, depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 10) return null
        val label = ((node.text?.toString() ?: "") + " " +
            (node.contentDescription?.toString() ?: "")).lowercase()
        val isData = label.contains("mobile data") ||
            label.contains("cellular data") || label.trim() == "data" ||
            label.contains("মোবাইল ডাটা") || label.contains("মোবাইল ডেটা")
        if (isData && (node.isClickable || node.isCheckable ||
                node.parent?.isClickable == true)
        ) return node
        for (i in 0 until minOf(node.childCount, 60)) {
            val hit = findDataNode(node.getChild(i), depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    // ---- window classification ----
    private fun essentials(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - essentialsCacheAt > 60_000L) {
            essentialsCacheAt = now
            essentialsCache = Util.essentials(this)
        }
        return essentialsCache
    }

    private fun isSystemUi(pkg: String): Boolean =
        pkg == "com.android.systemui" || pkg.endsWith(".systemui")

    private fun isLauncher(pkg: String): Boolean {
        var cache = launcherCache
        if (cache == null) {
            val found = HashSet(
                listOf(
                    "com.coloros.launcher", "com.oppo.launcher",
                    "com.android.launcher", "com.android.launcher3",
                    "com.google.android.apps.nexuslauncher",
                    "com.miui.home", "com.sec.android.app.launcher"
                )
            )
            try {
                val home = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                for (ri in packageManager.queryIntentActivities(home, 0)) {
                    ri.activityInfo?.packageName?.let {
                        if (it != packageName) found.add(it)
                    }
                }
            } catch (e: Exception) {
            }
            cache = found
            launcherCache = found
        }
        return cache.contains(pkg)
    }

    private fun isSettings(pkg: String): Boolean =
        pkg == "com.android.settings" || pkg.endsWith(".settings") ||
            pkg.contains("securitycenter") || pkg.contains("safecenter") ||
            pkg.contains("packageinstaller") ||
            pkg.contains("permissioncontroller")

    private fun isRecents(pkg: String, cls: String): Boolean {
        if (!isSystemUi(pkg) && !isLauncher(pkg) &&
            !pkg.contains("recents") && !pkg.contains("overview")
        ) return false
        return listOf(
            "recents", "recentapps", "overview", "taskview",
            "multitasking", "recenttask", "taskstack", "appoverview"
        ).any { cls.contains(it) }
    }

    private fun isShadeWindow(pkg: String, cls: String): Boolean {
        if (!isSystemUi(pkg) && !pkg.contains("controlcenter") &&
            !pkg.contains("notification")
        ) return false
        return listOf(
            "notificationshade", "quicksettings", "qspanel", "panelview",
            "notificationpanel", "shade", "controlcenter", "qscontainer",
            "quicksetting", "statusbarwindow", "expandable"
        ).any { cls.contains(it) }
    }

    private fun isPowerWindow(pkg: String, cls: String): Boolean {
        if (!isSystemUi(pkg) && !pkg.contains("power") &&
            pkg != "android"
        ) return false
        return listOf(
            "globalactions", "powerdialog", "powermenu",
            "shutdown", "restartdialog", "poweroff"
        ).any { cls.contains(it) }
    }

    private fun isPanelWindow(pkg: String, cls: String): Boolean {
        // Caller requires panel grace (user tapped our toggle), so a
        // panel-looking Settings page cannot slip through on its own.
        if (!isSettings(pkg) && !isSystemUi(pkg)) return false
        return listOf(
            "panel", "internet", "connectivity", "wifi", "volume",
            "nfc", "output", "network"
        ).any { cls.contains(it) }
    }
}
