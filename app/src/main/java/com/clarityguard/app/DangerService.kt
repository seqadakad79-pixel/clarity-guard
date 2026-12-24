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
import android.view.KeyEvent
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

    private fun nowMs(): Long = System.currentTimeMillis()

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
    private var lastPowerBlockAt = 0L
    private var powerKeyCounted = false
    private var lastAdminPollAt = 0L
    private var lastEventKey = ""
    private var lastEventAt = 0L
    private var whitelistCache: Set<String> = emptySet()
    private var whitelistRoots: Set<String> = emptySet()
    private var whitelistCacheAt = 0L
    private val knownUserAppCache = HashMap<String, Boolean>()
    private var lastBlockedRecordAt = 0L
    private var lastBlockedPkg = ""
    private var lastTrailAt = 0L
    private var lastPowerTextAt = 0L
    private var lastPowerTextResult = false
    @Volatile private var adminPollInFlight = false
    // v3.7 Adult Block: browser-only URL poll (1.5s) while a
    // browser is foreground. No content-change flood (v3.2 hang
    // cause), no load at all when no browser is open.
    private var browserPkg = ""
    private var lastAdultBlockAt = 0L
    private var lastAdultHost = ""
    private val browserPoll = object : Runnable {
        override fun run() {
            try {
                if (browserPkg.isEmpty() ||
                    !Prefs.adultBlock(this@DangerService)
                ) return
                checkBrowserUrl()
            } catch (e: Exception) {
                Prefs.recordError(this@DangerService,
                    "adultPoll", e)
            }
            if (browserPkg.isNotEmpty()) {
                handler.postDelayed(this, 900L)
            }
        }
    }

    // v3.2: 600ms watchdog during Danger (backup only,
    // enforcement is event-driven); 30s near-passive tick OFF.
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            var active = false
            try {
                active = Prefs.dangerActive(this@DangerService)
                if (active) {
                    warnBeforeEnd()
                    pollAdminUnlock()
                    // v3.2: killBackgroundSweep REMOVED - killing
                    // every user app every 30s made ColorOS restart
                    // services constantly = phone-wide hang/heat.
                    // Blocking foreground is the enforcement.
                    val root = rootInActiveWindow
                    val pkg = root?.packageName?.toString() ?: ""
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
                    // v2.6: no pending relaunch may fire after end.
                    cancelPendingRelaunch()
                    removeOverlay()
                    Prefs.clearStale(this@DangerService)
                    clearAllowedTasks()
                }
                // Daily-ish update check (throttled inside,
                // deferred while Danger runs, v2.5).
                wasActive = active
                val now = System.currentTimeMillis()
                if (active && now - lastHeartbeatAt > 30_000L) {
                    lastHeartbeatAt = now
                    Prefs.recordHeartbeat(this@DangerService)
                }
            } catch (e: Exception) {
                Prefs.recordError(this@DangerService, "watchdog", e)
            }
            if (active) {
                handler.postDelayed(this, 600L)
            } else {
                // v3.2 (Sakib): Danger OFF = ALL load stopped.
                // Watchdog ends, accessibility events are turned
                // off, no heartbeat/polling/network. Warning
                // screen wakes the service when Danger starts;
                // onServiceConnected wakes it after boot/restart
                // if Danger is still running.
                stopAllLoad()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Prefs.recordHeartbeat(this)
        registerScreenReceiver()
        if (Prefs.dangerActive(this)) {
            // Boot / service restart during Danger.
            startWatchdog()
            launchDanger("service-start", "")
        } else if (Prefs.adultBlock(this)) {
            // Danger OFF + Adult Block ON: window-state events
            // only (lightweight), no watchdog/polling/network.
            setEventTypes(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            AdultBlock.ensureLoaded(this)
        } else {
            // OFF: fully passive, zero background load.
            stopAllLoad()
        }
    }

    private fun startWatchdog() {
        registerScreenReceiver()
        try {
            val info = serviceInfo
            if (info != null) {
                info.eventTypes =
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                serviceInfo = info
            }
        } catch (e: Exception) {
        }
        if (!running) {
            running = true
            handler.removeCallbacks(watchdog)
            handler.post(watchdog)
        }
    }

    private fun stopAllLoad() {
        running = false
        handler.removeCallbacks(watchdog)
        try {
            screenReceiver?.let { unregisterReceiver(it) }
        } catch (e: Exception) {
        }
        screenReceiver = null
        cancelPendingRelaunch()
        removeOverlay()
        // v3.7: Adult Block ON keeps window-state events only
        // (browser detection); everything else stays stopped.
        // Adult OFF + Danger OFF = events 0, zero load (v3.2).
        if (Prefs.adultBlock(this) &&
            !Prefs.dangerActive(this)
        ) {
            setEventTypes(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        } else if (!Prefs.adultBlock(this)) {
            stopBrowserPoll()
            setEventTypes(0)
        }
    }

    private fun setEventTypes(types: Int) {
        try {
            val info = serviceInfo
            if (info != null && info.eventTypes != types) {
                info.eventTypes = types
                serviceInfo = info
            }
        } catch (e: Exception) {
        }
    }

    private fun startBrowserPoll(pkg: String) {
        if (!Prefs.adultBlock(this)) return
        AdultBlock.ensureLoaded(this)
        // v3.8: navigation inside Chrome/ColorOS browser does
        // NOT fire window-state changes, so the old poll often
        // never started / died. While a browser is foreground
        // also take content-changed (browser only, throttled
        // check below - not the v3.2 all-apps flood).
        setEventTypes(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        if (browserPkg == pkg) return
        browserPkg = pkg
        Prefs.recordAdultSeen(this, pkg, "-", "browser-open")
        handler.removeCallbacks(browserPoll)
        handler.postDelayed(browserPoll, 400L)
    }

    private fun stopBrowserPoll() {
        browserPkg = ""
        handler.removeCallbacks(browserPoll)
        if (Prefs.adultBlock(this) || Prefs.dangerActive(this)) {
            setEventTypes(
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        }
    }

    private var lastAdultCheckAt = 0L
    private fun checkBrowserUrl() {
        val now0 = System.currentTimeMillis()
        if (now0 - lastAdultCheckAt < 500L) return
        lastAdultCheckAt = now0
        val root = rootInActiveWindow ?: return
        val rootPkg = root.packageName?.toString() ?: ""
        // v3.8 ROOT CAUSE: keyboard/systemui/our block screen
        // becoming root used to stopBrowserPoll() forever -
        // typing a URL killed the check before the page loaded.
        // Only a real other app stops it (event path), here we
        // simply skip transient roots and keep polling.
        if (rootPkg != browserPkg) return
        val hosts = LinkedHashSet<String>()
        for (id in AdultBlock.URL_IDS) {
            try {
                for (n in root.findAccessibilityNodeInfosByViewId(id)) {
                    n.text?.toString()?.let {
                        hosts.addAll(AdultBlock.extractHosts(it)) }
                    n.contentDescription?.toString()?.let {
                        hosts.addAll(AdultBlock.extractHosts(it)) }
                }
            } catch (e: Exception) {
            }
        }
        // Generic: any node whose view id looks like a URL bar
        // (ColorOS/Chrome variants), then bounded text scan.
        // Check EVERY candidate host, not just the first.
        scanForHosts(root, 0, intArrayOf(0), hosts)
        if (hosts.isEmpty()) {
            Prefs.recordAdultSeen(this, browserPkg, "-",
                "no-url-seen " + AdultBlock.state())
            return
        }
        for (h in hosts) {
            if (!AdultBlock.isBlocked(this, h)) continue
            val now = System.currentTimeMillis()
            if (h == lastAdultHost &&
                now - lastAdultBlockAt < 4000L) return
            lastAdultHost = h
            lastAdultBlockAt = now
            Prefs.recordAdultBlocked(this, h)
            Prefs.recordAdultSeen(this, browserPkg, h, "BLOCKED")
            trail(browserPkg, "adult-blocked:$h")
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({
                try {
                    startActivity(
                        Intent(this, AdultBlockActivity::class.java)
                            .putExtra("host", h)
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                    )
                } catch (e: Exception) {
                    Prefs.recordError(this, "adultBlockUi", e)
                }
            }, 350L)
            return
        }
        Prefs.recordAdultSeen(this, browserPkg,
            hosts.first(), "allowed " + AdultBlock.state())
    }

    private fun scanForHosts(
        node: AccessibilityNodeInfo, depth: Int,
        count: IntArray, out: MutableSet<String>
    ) {
        if (depth > 8 || count[0] > 250 || out.size >= 16) return
        count[0]++
        val vid = (node.viewIdResourceName ?: "").lowercase()
        val urlLike = vid.contains("url") ||
            vid.contains("address") || vid.contains("omnibar") ||
            vid.contains("omnibox") || vid.contains("location_bar")
        val txt = node.text?.toString()
        val desc = node.contentDescription?.toString()
        if (urlLike) {
            txt?.let { out.addAll(AdultBlock.extractHosts(it)) }
            desc?.let { out.addAll(AdultBlock.extractHosts(it)) }
        } else if (depth <= 3) {
            // Top area only for plain text (toolbar/title);
            // page body links would false-positive.
            if (!txt.isNullOrEmpty() && txt.length < 160) {
                out.addAll(AdultBlock.extractHosts(txt))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            scanForHosts(child, depth + 1, count, out)
        }
    }

    companion object {
        @Volatile private var instance: DangerService? = null

        /** Called when Danger starts (Warning screen). */
        fun wake() {
            instance?.startWatchdog()
        }

        /** Adult Block toggle changed in setup. */
        fun wakeAdult() {
            val s = instance ?: return
            if (Prefs.adultBlock(s)) {
                s.setEventTypes(
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                AdultBlock.ensureLoaded(s)
                val rp = s.rootInActiveWindow?.packageName
                    ?.toString() ?: ""
                if (AdultBlock.isBrowser(rp)) s.startBrowserPoll(rp)
            } else {
                s.stopBrowserPoll()
                if (!Prefs.dangerActive(s)) s.stopAllLoad()
            }
        }
    }

    override fun onInterrupt() {}

    /**
     * Power key filtering (v2.4, Sakib: block power off button).
     * Short press passes untouched (screen on/off works normally);
     * only long-press repeats during Danger are consumed. The
     * system may still show the power menu - evaluate() dismisses
     * it. Danger OFF: completely passive, nothing consumed.
     * Honest limit: hardware forced restart (power+volume hold)
     * cannot be blocked by a normal app; Danger resumes on boot.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        try {
            if (!Prefs.dangerActive(this)) return false
            if (event.keyCode != KeyEvent.KEYCODE_POWER) return false
            if (event.action == KeyEvent.ACTION_UP) {
                powerKeyCounted = false
                return false
            }
            val longPress = event.repeatCount > 0 ||
                (event.eventTime - event.downTime > 400L)
            if (event.action == KeyEvent.ACTION_DOWN && longPress) {
                if (!powerKeyCounted) {
                    powerKeyCounted = true
                    Prefs.recordPowerBlocked(this)
                    trail("power-key", "power-blocked")
                }
                return true
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "onKeyEvent", e)
        }
        return false
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        running = false
        try {
            screenReceiver?.let { unregisterReceiver(it) }
        } catch (e: Exception) {
        }
        screenReceiver = null
        handler.removeCallbacks(watchdog)
        stopBrowserPoll()
        removeOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            // v3.2: OFF first - old order ran clearTempAllow()
            // (a prefs disk write) on EVERY event from our own
            // app, including the content-change flood.
            val pkg = event.packageName?.toString() ?: return
            if (!Prefs.dangerActive(this)) {
                if (Prefs.adultBlock(this)) {
                    if (AdultBlock.isBrowser(pkg)) {
                        startBrowserPoll(pkg)
                        if (event.eventType ==
                            AccessibilityEvent
                                .TYPE_WINDOW_CONTENT_CHANGED) {
                            checkBrowserUrl()
                        }
                    } else if (event.eventType ==
                        AccessibilityEvent
                            .TYPE_WINDOW_STATE_CHANGED &&
                        pkg != packageName &&
                        !pkg.contains("inputmethod") &&
                        pkg != "com.android.systemui") {
                        stopBrowserPoll()
                    }
                }
                return
            }
            // Danger ON + browser content change: adult check.
            if (event.eventType ==
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                if (Prefs.adultBlock(this) &&
                    AdultBlock.isBrowser(pkg)) {
                    startBrowserPoll(pkg)
                    checkBrowserUrl()
                }
                return
            }
            // Danger ON: adult check also inside allowed browser.
            if (event.eventType ==
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                Prefs.adultBlock(this) &&
                AdultBlock.isBrowser(pkg)
            ) {
                startBrowserPoll(pkg)
            }
            if (pkg == packageName) {
                // Back on Danger screen: temporary WhatsApp
                // allowance ends (v2.6 contact-admin).
                Prefs.clearTempAllow(this)
                removeOverlay()
                return
            }
            val type = event.eventType
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
            val cls = event.className?.toString() ?: ""
            // Dedupe identical window events (ColorOS repeats).
            val key = pkg + "|" + cls
            val now = System.currentTimeMillis()
            if (key == lastEventKey && now - lastEventAt < 250L) return
            lastEventKey = key
            lastEventAt = now
            evaluate(pkg, cls)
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

    /**
     * Admin unlock poll (v2.6): every 30s during Danger ask the
     * panel whether admin approved an unlock for this device.
     * Approved -> end Danger immediately and show setup with
     * "Unlocked by admin". Offline/error = stay locked.
     */
    private fun pollAdminUnlock() {
        val now = System.currentTimeMillis()
        if (adminPollInFlight || now - lastAdminPollAt < 30_000L) {
            return
        }
        lastAdminPollAt = now
        adminPollInFlight = true
        AdminApi.pollUnlockAsync(this) { unlock ->
            adminPollInFlight = false
            if (!unlock) return@pollUnlockAsync
            handler.post {
                try {
                    if (!Prefs.dangerActive(this)) return@post
                    trail("admin", "admin-unlock")
                    Prefs.setAdminUnlockedMsg(this)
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
        // Class markers OR visible Power off/Restart/Emergency
        // text (ColorOS dialog classes vary by build).
        if (isPowerWindow(pkg, cls) ||
            ((isSystemUi(pkg) || pkg == "android" ||
                pkg.contains("power")) && powerTextVisible())
        ) {
            blockPowerMenu(pkg)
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
        // Temporary contact-admin allowance (v2.6): WhatsApp only,
        // only after tapping its Danger-screen button, max 10 min,
        // cleared on return to Danger. Links/apps WhatsApp tries
        // to open are still evaluated (and blocked) normally.
        if (!hardBlock && pkg == Prefs.tempAllowPkg(this)) {
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "temp-allow")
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
            !isKnownUserApp(pkg)
        ) {
            removeOverlay()
            cancelPendingRelaunch()
            trail(pkg, "launch-grace")
            return
        }

        // Everything else: launcher (Home), recents, settings,
        // systemui windows, any non-allowed app -> Danger screen.
        trail(pkg, "blocked")
        // Throttle prefs writes: watchdog re-evaluates a blocked
        // window repeatedly; each write queued disk IO.
        val nowB = System.currentTimeMillis()
        if (pkg != lastBlockedPkg || nowB - lastBlockedRecordAt > 5_000L) {
            lastBlockedPkg = pkg
            lastBlockedRecordAt = nowB
            Prefs.recordBlocked(this, pkg)
        }
        launchDanger("blocked", pkg)
    }

    private var lastTrailKey = ""
    private fun trail(pkg: String, decision: String) {
        val key = "$pkg|$decision"
        if (key == lastTrailKey) return
        lastTrailKey = key
        val nowT = System.currentTimeMillis()
        if (nowT - lastTrailAt < 2_000L) return
        lastTrailAt = nowT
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

    private fun whitelistCached(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - whitelistCacheAt > 5_000L) {
            whitelistCacheAt = now
            whitelistCache = Prefs.whitelist(this)
            whitelistRoots = whitelistCache.map { root3(it) }.toSet()
        }
        return whitelistCache
    }

    private fun isAllowedFamily(pkg: String): Boolean {
        val wl = whitelistCached()
        if (wl.contains(pkg)) return true
        val r = root3(pkg)
        if (r.count { it == '.' } < 2) return false
        return whitelistRoots.contains(r)
    }

    private fun isKnownUserApp(pkg: String): Boolean {
        knownUserAppCache[pkg]?.let { return it }
        val result = try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            val system = (ai.flags and
                android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
            !system &&
                packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (e: Exception) {
            false
        }
        if (knownUserAppCache.size > 200) knownUserAppCache.clear()
        knownUserAppCache[pkg] = result
        return result
    }

    /**
     * Launch the Danger screen directly. Dedupe 300ms but always keep
     * the final relaunch; then verify foreground and retry if needed.
     */
    private fun launchDanger(kind: String, fromPkg: String) {
        // P0 (Sakib): Danger OFF = service completely passive.
        // No relaunch, no overlay, no BACK from any path.
        if (!Prefs.dangerActive(this)) {
            Prefs.recordOffLaunchBlocked(this, "service-$kind")
            cancelPendingRelaunch()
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
                    isAllowedFamily(fg) ||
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

    // ---- window classification ----
    private fun essentials(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - essentialsCacheAt > 300_000L) {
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
            "shutdown", "restartdialog", "poweroff",
            "emergencydialog", "poweroffdialog", "shutdownactivity"
        ).any { cls.contains(it) }
    }

    /** Dismiss power menu once per 1.5s (watchdog re-checks). */
    private fun blockPowerMenu(pkg: String) {
        val now = System.currentTimeMillis()
        if (now - lastPowerBlockAt < 1_500L) return
        lastPowerBlockAt = now
        Prefs.recordPowerBlocked(this)
        trail(pkg, "power-blocked")
        performGlobalAction(GLOBAL_ACTION_BACK)
        launchDanger("power-menu", pkg)
    }

    /**
     * True when the active window shows at least two of
     * Power off / Restart / Emergency (the ColorOS power menu).
     * Two markers required so a notification mentioning one word
     * in the shade never false-blocks.
     */
    private fun powerTextVisible(): Boolean {
        val nowP = System.currentTimeMillis()
        if (nowP - lastPowerTextAt < 1_000L) return lastPowerTextResult
        lastPowerTextAt = nowP
        lastPowerTextResult = powerTextVisibleNow()
        return lastPowerTextResult
    }

    private fun powerTextVisibleNow(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val texts = StringBuilder()
            var budget = 80
            fun walk(node: AccessibilityNodeInfo?) {
                if (node == null || budget-- <= 0) return
                node.text?.let { texts.append(it).append(' ') }
                node.contentDescription?.let {
                    texts.append(it).append(' ')
                }
                for (i in 0 until node.childCount) {
                    walk(node.getChild(i))
                }
            }
            walk(root)
            val t = texts.toString().lowercase()
            var hits = 0
            if (t.contains("power off") || t.contains("poweroff") ||
                t.contains("switch off") || t.contains("shut down")
            ) hits++
            if (t.contains("restart") || t.contains("reboot")) hits++
            if (t.contains("emergency")) hits++
            hits >= 2
        } catch (e: Exception) {
            false
        }
    }

}
