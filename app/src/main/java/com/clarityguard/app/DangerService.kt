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
    private var returnBtn: View? = null
    private var returnParams: WindowManager.LayoutParams? = null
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
                    if (pkg == packageName) removeReturnButton()
                    if (pkg == packageName ||
                        Prefs.launchGracePkg(this@DangerService)
                            .isNotEmpty()) removeOverlay()
                    if (pkg.isNotEmpty() && pkg != packageName) {
                        evaluate(pkg, root?.className?.toString() ?: "")
                    }
                } else if (wasActive) {
                    // Danger ended: session containment cleanup -
                    // allowed-app tasks cleared, overlays gone, main
                    // system untouched (no settings were changed).
                    removeOverlay()
                    removeReturnButton()
                    Prefs.clearStale(this@DangerService)
                    clearAllowedTasks()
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
        removeReturnButton()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == packageName) {
                removeOverlay()
                removeReturnButton()
                return
            }
            if (!Prefs.dangerActive(this)) return
            val type = event.eventType
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                // v2.2 root cause: content-change events from SystemUI
                // (status-bar/notification classes like "expandable")
                // were treated as shade-open and fired GLOBAL_ACTION_BACK
                // over the allowed app, bouncing MX Player to Danger.
                // Content changes NEVER block now; only retry the
                // data-panel auto-click.
                if (Prefs.panelGraceActive(this) &&
                    Prefs.dataIntentActive(this) &&
                    isPanelWindow(pkg,
                        (event.className?.toString() ?: "").lowercase())
                ) autoClickDataSwitch()
                return
            }
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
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
                        Intent.ACTION_SCREEN_OFF -> {
                            removeOverlay()
                            removeReturnButton()
                        }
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
        // Calls ALWAYS come through (Sakib): incoming-call UI,
        // telecom, dialer, heads-up notifications are never blocked,
        // never BACKed, never relaunched over. Answer/reject works;
        // when the call ends the watchdog returns to Danger.
        if (isCallWindow(pkg, cls) || cls.contains("headsup") ||
            cls.contains("heads_up")
        ) {
            removeOverlay()
            removeReturnButton()
            cancelPendingRelaunch()
            trail(pkg, "call/notification")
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
        // Transient windows NEVER block and NEVER get BACK: system
        // dialogs/toasts ("android"), status/nav bars, lock screen,
        // keyboards. These appear over allowed apps constantly.
        if (pkg == "android" || pkg.contains("inputmethod") ||
            pkg.contains("keyboard") ||
            (isSystemUi(pkg) && (cls.contains("statusbar") ||
                cls.contains("navigationbar") ||
                cls.contains("keyguard")))
        ) {
            trail(pkg, "transient")
            return
        }

        val hardBlock = isLauncher(pkg) || isSettings(pkg) ||
            isRecents(pkg, cls)
        if (!hardBlock && (isAllowedFamily(pkg) ||
                essentials().contains(pkg))
        ) {
            // Allowed app foreground: overlay must NEVER cover it, and
            // any pending relaunch/verify from an earlier block must
            // be cancelled so it cannot fire over the allowed app
            // (v2.2 bounce root cause).
            removeOverlay()
            cancelPendingRelaunch()
            showReturnButton()
            trail(pkg, "allowed")
            return
        }

        // Launch grace: user just tapped an allowed app. Splash/ad
        // activities and transient windows pass; only launcher /
        // Settings / Recents / a known non-allowed USER app blocks.
        val gracePkg = Prefs.launchGracePkg(this)
        if (gracePkg.isNotEmpty() && !hardBlock &&
            !isKnownUserApp(pkg)
        ) {
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "launch-grace")
            return
        }

        // Everything else: launcher (Home), recents, settings,
        // systemui windows, any non-allowed app -> Danger screen.
        removeReturnButton()
        trail(pkg, "blocked")
        Prefs.recordBlocked(this, pkg)
        launchDanger("blocked", pkg)
    }

    private var lastTrailKey = ""
    private fun trail(pkg: String, decision: String) {
        val key = "$pkg|$decision"
        if (key == lastTrailKey) return
        lastTrailKey = key
        Prefs.recordTrail(this, pkg, decision)
    }

    private fun cancelPendingRelaunch() {
        pendingRelaunch?.let { handler.removeCallbacks(it) }
        pendingRelaunch = null
        verifyRunnable?.let { handler.removeCallbacks(it) }
        verifyRunnable = null
    }

    /**
     * Allowed-family match: exact package, or same first-3-segment
     * root (MX Player com.mxtech.videoplayer.ad / .pro / splash
     * variants share com.mxtech.videoplayer). Exact-match-only was
     * a bounce cause when a sibling activity came foreground.
     */
    private fun root3(pkg: String): String =
        pkg.split(".").take(3).joinToString(".")

    private fun isAllowedFamily(pkg: String): Boolean {
        val wl = Prefs.whitelist(this)
        if (wl.contains(pkg)) return true
        val r = root3(pkg)
        if (r.count { it == '.' } < 2) return false
        return wl.any { root3(it) == r }
    }

    private fun isKnownUserApp(pkg: String): Boolean = try {
        val ai = packageManager.getApplicationInfo(pkg, 0)
        val system = (ai.flags and
            android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        !system && packageManager.getLaunchIntentForPackage(pkg) != null
    } catch (e: Exception) {
        false
    }

    /**
     * Launch the Danger screen directly. Dedupe 300ms but always keep
     * the final relaunch; then verify foreground and retry if needed.
     */
    private fun launchDanger(kind: String, fromPkg: String) {
        // P0 (Sakib): Danger OFF = service completely passive.
        // No relaunch, no overlay, no BACK from any path.
        if (!Prefs.dangerActive(this)) {
            removeOverlay()
            removeReturnButton()
            return
        }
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
                val safe = fg == packageName || fg == "android" ||
                    fg.contains("inputmethod") ||
                    fg.contains("keyboard") ||
                    isAllowedFamily(fg) ||
                    Prefs.launchGracePkg(this).isNotEmpty() ||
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

    // ---- floating Danger return button (session containment) ----
    // While an allowed app runs "inside" Danger, a small draggable
    // edge handle floats over it. Tap = back to DangerHome. It only
    // consumes touches on its own 56dp circle. Honest limit: a
    // normal app cannot virtualize/containerize other apps or make
    // a separate Android user (that needs Device Owner / work
    // profile provisioning); this is session containment - Home,
    // Recents and Back-to-launcher all return to DangerHome, and
    // allowed tasks are cleared when Danger ends. No main-system
    // settings or launcher defaults are changed.
    private fun showReturnButton() {
        if (returnBtn != null) return
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            return
        }
        try {
            val size = Util.dp(this, 56)
            val btn = android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_shield)
                setPadding(Util.dp(this@DangerService, 12),
                    Util.dp(this@DangerService, 12),
                    Util.dp(this@DangerService, 12),
                    Util.dp(this@DangerService, 12))
                alpha = 0.88f
                background = android.graphics.drawable.GradientDrawable()
                    .apply {
                        shape = android.graphics.drawable
                            .GradientDrawable.OVAL
                        setColor(Color.parseColor("#1C1C1E"))
                        setStroke(2, Color.parseColor("#FF453A"))
                    }
                contentDescription = "Back to Danger"
            }
            val type = if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = resources.displayMetrics.widthPixels - size
                y = resources.displayMetrics.heightPixels / 3
            }
            var downX = 0f; var downY = 0f
            var startX = 0; var startY = 0; var moved = false
            btn.setOnTouchListener { v, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY
                        startX = params.x; startY = params.y
                        moved = false; true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (kotlin.math.abs(dx) > 12 ||
                            kotlin.math.abs(dy) > 12) moved = true
                        if (moved) {
                            params.x = (startX + dx).toInt()
                            params.y = (startY + dy).toInt()
                            try {
                                (getSystemService(WINDOW_SERVICE)
                                    as WindowManager)
                                    .updateViewLayout(v, params)
                            } catch (e: Exception) {}
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            removeReturnButton()
                            launchDanger("return-button", "")
                        } else {
                            // Snap to nearest edge.
                            val w = resources.displayMetrics.widthPixels
                            params.x = if (params.x + size / 2 < w / 2)
                                0 else w - size
                            try {
                                (getSystemService(WINDOW_SERVICE)
                                    as WindowManager)
                                    .updateViewLayout(v, params)
                            } catch (e: Exception) {}
                        }
                        true
                    }
                    else -> true
                }
            }
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .addView(btn, params)
            returnBtn = btn
            returnParams = params
        } catch (e: Exception) {
            Prefs.recordError(this, "returnButton", e)
        }
    }

    private fun removeReturnButton() {
        val view = returnBtn ?: return
        returnBtn = null
        returnParams = null
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .removeView(view)
        } catch (e: Exception) {
        }
    }

    private fun clearAllowedTasks() {
        Thread {
            try {
                val am = getSystemService(ACTIVITY_SERVICE)
                    as ActivityManager
                for (pkg in Prefs.whitelist(this)) {
                    try { am.killBackgroundProcesses(pkg) }
                    catch (e: Exception) {}
                }
            } catch (e: Exception) {
            }
        }.start()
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
        val keepRoots = keep.map { root3(it) }.toSet()
        Thread {
            try {
                val am = getSystemService(ACTIVITY_SERVICE)
                    as ActivityManager
                for (ai in packageManager.getInstalledApplications(0)) {
                    val system = (ai.flags and
                        android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    if (!system && ai.packageName !in keep &&
                        root3(ai.packageName) !in keepRoots) {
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
        if (!Prefs.dangerActive(this)) return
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

    private fun isCallWindow(pkg: String, cls: String): Boolean =
        pkg.contains("incall") || pkg.contains("telecom") ||
            pkg.contains("dialer") || cls.contains("incall") ||
            cls.contains("incomingcall")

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
        // Narrow on purpose (v2.2): generic classes like "expandable"
        // or "statusbarwindow" fire for status-bar content over an
        // allowed app and must not trigger BACK.
        return listOf(
            "notificationshade", "quicksettings", "qspanel",
            "notificationpanel", "controlcenter", "qscontainer",
            "quicksettingspanel"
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
