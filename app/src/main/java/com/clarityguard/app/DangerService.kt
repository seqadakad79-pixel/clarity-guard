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
 *  4. Shade/quick settings may open (v2.3: Sakib uses its own
 *     Wi-Fi/Light/Data tiles; in-app toggles removed), but Settings
 *     opened from the shade is hard-blocked back to Danger, and the
 *     power menu stays blocked. No floating return button (v2.3):
 *     Back out of an allowed app to launcher/previous app returns
 *     to Danger via the hard-block below.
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
                    pollAdminUnlock()
                    // Custom Tab / link escape: the active window
                    // can still report the allowed app while a
                    // browser window sits on top. Scan every
                    // window; any focused non-allowed app blocks.
                    try {
                        for (w in windows ?: emptyList()) {
                            if (!w.isFocused && !w.isActive) continue
                            val wp = w.root?.packageName?.toString()
                                ?: continue
                            if (wp.isNotEmpty() && wp != packageName) {
                                evaluate(wp,
                                    w.root?.className?.toString() ?: "")
                            }
                        }
                    } catch (e: Exception) {
                    }
                    killBackgroundSweep()
                    val root = rootInActiveWindow
                    val pkg = root?.packageName?.toString() ?: ""
                    if (pkg == packageName ||
                        Prefs.launchGracePkg(this@DangerService)
                            .isNotEmpty()) removeOverlay()
                    trackDaily(pkg)
                    if (pkg.isNotEmpty() && pkg != packageName) {
                        evaluate(pkg, root?.className?.toString() ?: "")
                    }
                } else if (Prefs.dailyEnabled(this@DangerService)) {
                    val root = rootInActiveWindow
                    val pkg = root?.packageName?.toString() ?: ""
                    trackDaily(pkg)
                    if (pkg.isNotEmpty() && pkg != packageName) {
                        evaluateDaily(pkg,
                            root?.className?.toString() ?: "")
                    }
                    if (wasActive) {
                        removeOverlay()
                        Prefs.clearStale(this@DangerService)
                        clearAllowedTasks()
                    }
                } else if (wasActive) {
                    // Danger ended: session containment cleanup -
                    // allowed-app tasks cleared, overlays gone, main
                    // system untouched (no settings were changed).
                    removeOverlay()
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
                when {
                    Prefs.dangerActive(this@DangerService) -> 300L
                    Prefs.dailyEnabled(this@DangerService) -> 1_000L
                    else -> 5_000L
                }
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
            val type = event.eventType
            if (!Prefs.dangerActive(this)) {
                if (Prefs.dailyEnabled(this) &&
                    (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                        type == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
                ) {
                    evaluateDaily(pkg, event.className?.toString() ?: "")
                }
                return
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                // Content changes NEVER block (v2.2 bounce root cause).
                return
            }
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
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
        if (Prefs.dangerUnlimited(this)) return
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

    private fun isBrowserOrCustomTab(pkg: String, cls: String): Boolean =
        cls.contains("customtab") || cls.contains("browser") ||
            pkg in setOf(
                "com.android.chrome", "com.chrome.beta",
                "com.google.android.apps.chrome",
                "org.mozilla.firefox", "com.opera.browser",
                "com.opera.mini.native", "com.brave.browser",
                "com.microsoft.emmx", "com.sec.android.app.sbrowser",
                "com.coloros.browser", "com.heytap.browser",
                "com.oppo.browser", "com.mi.globalbrowser",
                "com.android.browser", "org.chromium.chrome"
            )

    private var lastAdminPollAt = 0L
    private var adminPollInFlight = false
    /** Poll panel ONLY after Unlock Request in this session.
     *  Offline/error = stay locked. Approved = end Danger. */
    private fun pollAdminUnlock() {
        val now = System.currentTimeMillis()
        if (!Prefs.unlockRequestedThisSession(this)) return
        if (adminPollInFlight || now - lastAdminPollAt < 20_000L) return
        lastAdminPollAt = now
        adminPollInFlight = true
        AdminApi.pollUnlockAsync(this) { unlock ->
            adminPollInFlight = false
            if (!unlock) return@pollUnlockAsync
            handler.post {
                try {
                    if (!Prefs.dangerActive(this)) return@post
                    trail("admin", "admin-unlock")
                    Prefs.endDanger(this)
                    cancelPendingRelaunch()
                    removeOverlay()
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                    )
                } catch (e: Exception) {
                    Prefs.recordError(this, "adminUnlock", e)
                }
            }
        }
    }

    /** The whole state machine. [pkg] is a foreground window. */
    private fun evaluate(pkg: String, className: String) {
        if (!Prefs.dangerActive(this) || pkg == packageName) return
        val cls = className.lowercase()

        // Calls ALWAYS come through (Sakib): incoming-call UI,
        // telecom, dialer, heads-up notifications are never blocked,
        // never BACKed, never relaunched over. Answer/reject works;
        // when the call ends the watchdog returns to Danger.
        if (isCallWindow(pkg, cls) || cls.contains("headsup") ||
            cls.contains("heads_up")
        ) {
            removeOverlay()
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
        // Shade / quick settings ALLOWED (v2.3, Sakib): he uses the
        // shade's own Wi-Fi/Light/Data tiles, so in-app toggles were
        // removed. Guard: tapping Settings gear / long-press tile /
        // a notification that opens Settings or a non-allowed app
        // hits the hard-block below and returns to Danger. Power
        // menu above stays blocked.
        if (isShadeWindow(pkg, cls)) {
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "shade")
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
        val dailyPkg = resolveDailyPkg(pkg)
        if (!hardBlock && dailyPkg != null &&
            Prefs.dailyLimitReached(this, dailyPkg)
        ) {
            trail(pkg, "daily-limit")
            launchDanger("daily-limit", pkg)
            return
        }
        if (!hardBlock && (isAllowedFamily(pkg) ||
                essentials().contains(pkg))
        ) {
            // Allowed app foreground: overlay must NEVER cover it, and
            // any pending relaunch/verify from an earlier block must
            // be cancelled so it cannot fire over the allowed app
            // (v2.2 bounce root cause).
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "allowed")
            return
        }

        // Launch grace: user just tapped an allowed app. Splash/ad
        // activities and transient windows pass; only launcher /
        // Settings / Recents / a known non-allowed USER app blocks.
        val gracePkg = Prefs.launchGracePkg(this)
        if (gracePkg.isNotEmpty() && !hardBlock &&
            !isBrowserOrCustomTab(pkg, cls) &&
            (root3(pkg) == root3(gracePkg) || !isKnownUserApp(pkg))
        ) {
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "launch-grace")
            return
        }

        // Everything else: launcher (Home), recents, settings,
        // systemui windows, any non-allowed app -> Danger screen.
        trail(pkg, "blocked")
        Prefs.recordBlocked(this, pkg)
        launchDanger("blocked", pkg)
    }


    // ---- Daily App Time (v4.1, optional, off by default) ----
    private var dailyFgPkg = ""
    private var dailyLastAt = 0L
    private var dailyCarryMs = 0L
    private var lastDailyBlockAt = 0L

    private fun resolveDailyPkg(pkg: String): String? {
        if (Prefs.dailyLimitMinutes(this, pkg) > 0) return pkg
        val r = root3(pkg)
        if (r.count { it == '.' } < 2) return null
        return Prefs.whitelist(this).firstOrNull {
            root3(it) == r && Prefs.dailyLimitMinutes(this, it) > 0
        }
    }

    private fun trackDaily(pkg: String) {
        val now = System.currentTimeMillis()
        if (!Prefs.dailyEnabled(this) || pkg.isEmpty() ||
            pkg == packageName
        ) {
            dailyFgPkg = pkg; dailyLastAt = now; dailyCarryMs = 0L
            return
        }
        val pm = getSystemService(Context.POWER_SERVICE)
            as android.os.PowerManager
        if (pkg == dailyFgPkg && dailyLastAt > 0L && pm.isInteractive) {
            dailyCarryMs += (now - dailyLastAt).coerceIn(0L, 5_000L)
            val secs = dailyCarryMs / 1_000L
            if (secs > 0L) {
                dailyCarryMs -= secs * 1_000L
                resolveDailyPkg(pkg)?.let {
                    Prefs.addDailyUsage(this, it, secs)
                }
            }
        } else {
            dailyCarryMs = 0L
        }
        dailyFgPkg = pkg; dailyLastAt = now
    }

    private fun evaluateDaily(pkg: String, className: String) {
        if (!Prefs.dailyEnabled(this) ||
            Prefs.dangerActive(this) || pkg == packageName
        ) return
        val cls = className.lowercase()
        if (isCallWindow(pkg, cls) || isShadeWindow(pkg, cls) ||
            pkg == "android" || pkg.contains("inputmethod") ||
            pkg.contains("keyboard")
        ) return
        val dailyPkg = resolveDailyPkg(pkg) ?: return
        if (!Prefs.dailyLimitReached(this, dailyPkg)) return
        val now = System.currentTimeMillis()
        if (now - lastDailyBlockAt < 800L) return
        lastDailyBlockAt = now
        trail(pkg, "daily-limit")
        try {
            startActivity(
                Intent(this, DailyLimitActivity::class.java)
                    .putExtra("pkg", dailyPkg)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
            )
        } catch (e: Exception) {
            Prefs.recordError(this, "dailyBlock", e)
        }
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
        packageManager.getLaunchIntentForPackage(pkg) != null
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
                    (isAllowedFamily(fg) &&
                        !(resolveDailyPkg(fg)?.let {
                            Prefs.dailyLimitReached(this, it)
                        } ?: false)) ||
                    Prefs.launchGracePkg(this).isNotEmpty() ||
                    (essentials().contains(fg) && !isLauncher(fg) &&
                        !isSettings(fg) && !isRecents(fg, cls) &&
                        !isShadeWindow(fg, cls)) ||
                    isShadeWindow(fg, cls) ||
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
                text = "Danger Guard\n\nDanger Lock is active - only " +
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

}
