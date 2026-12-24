package com.clarityguard.app

import android.accessibilityservice.AccessibilityService
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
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
 * Clarity Guard accessibility engine (v1.3).
 *
 * Gating choices (deliberate, keep in sync with the UI copy):
 *  - Power-off block: its own toggle/schedule (Prefs.powerOffBlockActive).
 *  - Security features (App Protection, Guest Mode Block): active whenever
 *    Protection is on OR Focus Lock is running, even outside the schedule
 *    window. Turning them off with the schedule would let the user simply
 *    wait for / switch to an unprotected hour and uninstall the app or
 *    switch to Guest. Focus Lock always enforces App Protection for our
 *    own settings pages, even if the App Protection toggle is off (v1.2.1
 *    behaviour, preserved).
 *  - Everything else (App Block list, Schedule list, TikTok, screen time,
 *    Reels/Shorts, Telegram filter, Adult Website, Image/Video Search,
 *    Unsupported Browser and In-App Browser blocks): App Block and screen
 *    time run whenever Protection/Focus is on; the website/reels/telegram
 *    features follow Prefs.blockingActive exactly as in v1.2.1, i.e. they
 *    pause outside the schedule window when a schedule is enabled.
 *
 * All user-visible strings in this file are English. Bengali strings appear
 * only inside detection marker lists (Settings on this phone may be in
 * Bengali), never in a message shown to the user.
 */
class GuardAccessibilityService : AccessibilityService() {

    private var lastBlockAt = 0L
    private var lastBlockedKey = ""
    private var lastVisibilityCheckAt = 0L
    private var lastHeartbeatAt = 0L
    private var lastEventRecordAt = 0L
    private var lastPreloadAt = 0L
    private var overlayView: View? = null
    private var overlayRemoveRunnable: Runnable? = null
    private var dangerEssentialCache: Set<String> = emptySet()
    private var dangerEssentialCacheAt = 0L
    private val handler = Handler(Looper.getMainLooper())

    private val facebookApps = setOf("com.facebook.katana", "com.facebook.lite")
    private val instagramApps = setOf("com.instagram.android")
    private val youtubeApps = setOf("com.google.android.youtube")
    private val tiktokApps = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    private val telegramApps = setOf(
        "org.telegram.messenger", "org.thunderdog.challegram"
    )

    // Apps that handle http(s) links for their own domains. They must never
    // be classified as "browsers" (that would make Unsupported Browser
    // Block ban Telegram/Facebook, and would double-handle in-app links).
    private val neverBrowserApps = setOf(
        "com.facebook.katana", "com.facebook.lite", "com.facebook.orca",
        "com.instagram.android", "org.telegram.messenger",
        "org.thunderdog.challegram", "com.whatsapp", "com.whatsapp.w4b",
        "com.google.android.youtube", "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill", "com.twitter.android",
        "com.snapchat.android", "com.android.systemui", "android",
        "com.android.intentresolver", "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        // Search/HTML viewers are not browsers with an address bar; never
        // let Unsupported Browser Block ban them.
        "com.google.android.googlequicksearchbox", "com.google.android.gms",
        "com.android.htmlviewer"
    )

    // Hardcoded known browsers, unioned with the dynamically detected set so
    // detection still works if PackageManager queries return nothing.
    // Includes the 10 allowed browsers plus common unsupported ones (UC,
    // Opera Mini, Dolphin, ...) so Unsupported Browser Block catches them
    // even when dynamic detection misses them.
    private val knownBrowsers = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
        "com.chrome.canary", "org.mozilla.firefox", "org.mozilla.firefox_beta",
        "org.mozilla.fenix", "org.torproject.torbrowser",
        "com.opera.browser", "com.opera.mini.native", "com.opera.touch",
        "com.brave.browser", "com.microsoft.emmx", "com.sec.android.app.sbrowser",
        "com.duckduckgo.mobile.android", "com.kiwibrowser.browser",
        "mark.via.gp", "com.yandex.browser", "com.UCMobile.intl",
        "com.uc.browser.en", "mobi.mgeek.TunnyBrowser", "com.dolphin.browser",
        "com.cloudmosa.puffinFree", "com.alohamobile.browser",
        "com.mycompany.app.soulbrowser", "com.lemurbrowser.exts",
        "org.cromite.cromite", "com.vivaldi.browser", "com.ecosia.android",
        "com.startpage.mobile", "com.qwant.liberty", "com.apusapps.browser",
        "com.mx.browser", "com.huawei.browser", "com.mi.globalbrowser",
        "com.heytap.browser", "com.coloros.browser", "com.oplus.browser",
        "com.vivo.browser", "com.transsion.phoenix", "com.jio.web",
        "org.bromite.bromite", "com.ksmobile.cb", "com.browser.lite"
    )

    // Modest built-in adult keyword list (English). Matched on word
    // boundaries (see adultKeywordRegexes) so e.g. "anal" does not fire on
    // "analysis" and "sex" does not fire on "Middlesex".
    private val adultKeywords = listOf(
        "porn", "porno", "pornography", "porn video", "pornhub", "xvideos",
        "xnxx", "xhamster", "redtube", "youporn", "spankbang", "brazzers",
        "onlyfans", "hentai", "xxx", "milf", "anal", "blowjob", "hardcore",
        "erotic", "erotica", "sex video", "adult video", "desi porn",
        "bangla porn", "blue film", "nude", "naked", "camgirl", "live sex",
        "sex chat", "adult site", "free porn", "watch porn", "sex tube",
        "choti", "shemale", "fetish", "bdsm", "creampie", "gangbang"
    )
    private val adultKeywordRegexes: List<Pair<String, Regex>> = adultKeywords.map { kw ->
        val body = kw.split(" ").joinToString("\\s+") { Regex.escape(it) }
        kw to Regex("\\b$body(?:s|es)?\\b")
    }

    private val usageCache = HashMap<String, Pair<Long, Boolean>>()
    private val lastScanAt = HashMap<String, Long>()
    private val pendingRechecks = HashSet<String>()
    private var lastForegroundPkg = ""
    private var lastForegroundCheckAt = 0L
    private var lastShadeCollapseAt = 0L
    private var lastNavBlockAt = 0L
    private var wasDangerActive = false
    private var watchdogRunning = false

    /**
     * Persistent enforcement (v1.3.6): every second, re-evaluate whatever
     * is actually in the foreground. Previously blocking fired once on
     * window-state change, the overlay auto-removed / tap-closed, and a
     * 1.5s dedupe + 10s foreground gate let the blocked app become usable
     * again ("lock releases"). Now a blocked foreground app is re-blocked
     * every second until the user is on Home / an allowed app.
     */
    private val enforcementWatchdog = object : Runnable {
        override fun run() {
            if (!watchdogRunning) return
            try {
                // v1.3.7 Super Power model: while Danger runs, sweep
                // background apps every 30s; when the timer ends,
                // unsuspend (Device Owner) and release.
                val dangerNow = Prefs.dangerLockActive(this@GuardAccessibilityService)
                if (dangerNow) {
                    DangerEnforcer.killBackgroundApps(this@GuardAccessibilityService)
                } else if (wasDangerActive) {
                    DangerEnforcer.applyOwnerDangerState(this@GuardAccessibilityService)
                    Prefs.recordNavEvent(this@GuardAccessibilityService, "danger ended, released")
                }
                wasDangerActive = dangerNow
                val root = rootInActiveWindow
                val pkg = root?.packageName?.toString()
                if (!pkg.isNullOrEmpty() && pkg != packageName) {
                    evaluate(
                        pkg, root.className?.toString() ?: "",
                        isWindowState = false, isContentChange = true,
                        force = true
                    )
                }
            } catch (e: Exception) {
                Prefs.recordError(this@GuardAccessibilityService, "watchdog", e)
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    private var cachedBrowsers: Set<String>? = null
    private var lastBrowserRefreshAt = 0L

    /** Text collected from the active window, cached for one event. */
    private class WindowText(
        val full: String,       // lowercased: text + descriptions + view ids
        val address: String,    // lowercased: address-bar / focused field text
        val visibleLength: Int  // length of real text+descriptions only
    )

    private var cachedWindowText: WindowText? = null
    private var windowTextTried = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            Prefs.recordHeartbeat(this)
            Prefs.applyLauncherVisibility(this)
            Prefs.rearmFocusAlarm(this)
            Prefs.scheduleWatchdog(this)
            DomainBlocklist.preload(this)
            lastPreloadAt = System.currentTimeMillis()
            browserPackages(allowRefresh = true)
            if (!watchdogRunning) {
                watchdogRunning = true
                handler.postDelayed(enforcementWatchdog, 1_000L)
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "onServiceConnected", e)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        watchdogRunning = false
        handler.removeCallbacks(enforcementWatchdog)
        removeOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            handleEvent(event)
        } catch (e: Exception) {
            Prefs.recordError(this, "onAccessibilityEvent", e)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // HARD RULE: never process our own UI. Our screens contain words
        // like "Adult Website Block" and must never trigger blocking,
        // HOME actions or component toggles (v1.3 kick-out regression).
        if (pkg == packageName) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHeartbeatAt > 5_000L) {
            lastHeartbeatAt = nowMs
            Prefs.recordHeartbeat(this)
        }
        if (nowMs - lastVisibilityCheckAt > 30_000L) {
            lastVisibilityCheckAt = nowMs
            Prefs.applyLauncherVisibility(this)
        }
        val isWindowState =
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isContentChange =
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (isWindowState && nowMs - lastEventRecordAt > 1_000L) {
            lastEventRecordAt = nowMs
            Prefs.recordLastEvent(this, pkg)
        }
        // Other event types (clicks, scrolling, ...) need no work, except
        // that a power-menu class can surface on any event type.
        val className = event.className?.toString() ?: ""
        if (!isWindowState && !isContentChange &&
            !className.lowercase().contains("power")
        ) return
        evaluate(pkg, className, isWindowState, isContentChange, force = false)
    }

    private fun evaluate(
        pkg: String,
        className: String,
        isWindowState: Boolean,
        isContentChange: Boolean,
        force: Boolean
    ) {
        if (pkg == packageName) return
        cachedWindowText = null
        windowTextTried = false
        val nowMs = System.currentTimeMillis()
        val cls = className.lowercase()

        // Read each pref once per event into locals (no repeated reads in
        // the checks below; set-valued prefs are only read when the package
        // category actually needs them).
        val protection = Prefs.isProtectionEnabled(this)
        val focus = Prefs.focusActive(this)
        val blocking = Prefs.blockingActive(this)
        val danger = Prefs.dangerLockActive(this)

        // 0) Notification shade / quick settings (v1.3.5): pulling the
        //    top menu down during Danger/Focus reached Settings via the
        //    gear icon. Collapse the shade the moment it expands.
        //    EXEMPT: the system Internet panel opened from our Quick
        //    Toggles (mobile data / Wi-Fi) — a system panel, not full
        //    Settings — identified by panel class + panel grace.
        if (Prefs.panelGraceActive(this) && isSystemPanelWindow(pkg, cls)) {
            // Quick Toggles system panel (mobile data / Wi-Fi): never
            // collapse or block it. If the user tapped our Mobile Data
            // button, auto-click the data switch so it feels like the
            // Torch toggle, then return to the Danger screen.
            if (Prefs.dataToggleIntentActive(this)) {
                tryAutoClickMobileData()
            }
            return
        }
        if ((danger || focus) && isShadeWindow(pkg, cls) &&
            (isWindowState || isContentChange || force)
        ) {
            collapseShade(pkg, cls, if (danger) "danger" else "focus")
            return
        }

        // 1) Power-off block (own toggle/schedule, unchanged from v1.2.1).
        if (Prefs.powerOffBlockActive(this) &&
            isPowerMenu(pkg, cls, isWindowState)
        ) {
            block(
                "poweroff", pkg,
                "Power Off is blocked. The phone cannot be switched off without the PIN."
            )
            return
        }

        // 2) Security features: run when Protection is on or Focus is
        //    running, regardless of the schedule window (see class doc).
        if ((protection || focus) && (isWindowState || isContentChange || force)) {
            val appProtection = focus || Prefs.appProtectionEnabled(this)
            val guestBlock = Prefs.guestModeBlockEnabled(this)
            if ((appProtection && isSettingsLike(pkg)) ||
                (guestBlock && (isSettingsLike(pkg) || pkg == "com.android.systemui"))
            ) {
                if (securityCheck(pkg, cls, appProtection, guestBlock,
                        isWindowState, force)
                ) return
            }
        }


        // 2b) Danger Lock: ONLY whitelisted apps + safety essentials may
        //     run, like ultra super power saving mode. Active regardless
        //     of Protection/schedule until its timer ends or PIN exit.
        if (danger && (isWindowState || isContentChange || force)) {
            // v1.3.7 navigation disable (Super Power model: navigation
            // never leaves the mode). Recents/overview and any other
            // launcher (Home press) are sent straight back to the
            // Danger home. Previously the default launcher counted as
            // a Danger "essential", so Home opened the full ColorOS
            // home screen - that hole is closed here.
            if (isRecentsWindow(pkg, cls)) {
                blockNavigation("recents", pkg, cls)
                return
            }
            if (isLauncher(pkg)) {
                blockNavigation("home", pkg, cls)
                return
            }
            // Settings is fully blocked during Danger (the shade gear
            // route included). Only the Quick Toggles system panel is
            // exempt, handled at step 0 above; setup cannot happen
            // during Danger, so permission pages are blocked too.
            if (isSettingsLike(pkg)) {
                block(
                    "danger-settings", pkg,
                    "Settings is blocked during Danger Lock. " +
                        "Use Quick Toggles for mobile data and Wi-Fi."
                )
                return
            }
            if (!Prefs.dangerWhitelist(this).contains(pkg) &&
                !isDangerEssential(pkg)
            ) {
                block(
                    "dangerlock", pkg,
                    "Danger Lock is active - only selected apps are allowed."
                )
                return
            }
        }

        // 2c) Test Lock self-test: block the next real app opened so the
        // user can prove enforcement works on the device.
        if (Prefs.testLockActive(this) && (isWindowState || force) &&
            pkg != "com.android.systemui" && !isLauncher(pkg) &&
            !isSettingsLike(pkg)
        ) {
            Prefs.finishTestLock(
                this,
                "PASSED: " + pkg + " was blocked by Test Lock at " +
                    DhakaTime.clockSeconds(System.currentTimeMillis()) +
                        " (Dhaka)"
            )
            block("test-lock", pkg, "Test Lock works. This app was blocked.")
            return
        }

        if (!protection && !focus) return

        // 3) Foreground app checks. On window-state change always; while
        //    the same app stays in front, re-check at most every 10s (so a
        //    schedule starting or a screen-time limit expiring mid-use is
        //    still caught without reading package sets on every event).
        val foregroundCheck = isWindowState || force ||
            pkg != lastForegroundPkg ||
            nowMs - lastForegroundCheckAt > 1_000L
        if (foregroundCheck) {
            lastForegroundPkg = pkg
            lastForegroundCheckAt = nowMs
            // App Block list: blocked ALL the time (schedule does not gate it).
            if (Prefs.blockedPackages(this).contains(pkg)) {
                block("app", pkg, "This app is blocked.")
                return
            }
            // Schedule Block list: only inside window / Block Now / Focus.
            if (Prefs.scheduleAppsActive(this) &&
                Prefs.schedulePackages(this).contains(pkg)
            ) {
                block(
                    "schedule", pkg,
                    "Schedule Block is active. This app will open when the scheduled time ends."
                )
                return
            }
            if (blocking && tiktokApps.contains(pkg) && Prefs.tiktokEnabled(this)) {
                block("tiktok", pkg, "TikTok is blocked.")
                return
            }
            val limit = Prefs.screenLimits(this)[pkg]
            if (limit != null && screenLimitExceeded(pkg, limit)) {
                block(
                    "screentime", pkg,
                    "Today's time is over. This app cannot be used more than $limit minutes per day."
                )
                return
            }
        }

        // Website / reels / telegram features follow blockingActive.
        if (!blocking) return
        if (!isWindowState && !isContentChange && !force) return

        val isBrowser = browserPackages(allowRefresh = isWindowState).contains(pkg)

        // 4) Unsupported Browser Block: a detected browser that is not one
        //    of the 10 allowed browsers. Never fires for allowed browsers,
        //    launchers, SystemUI, Settings or our own app (the detected
        //    set excludes those, and allowed browsers are checked first).
        if ((isWindowState || force) && isBrowser &&
            !Prefs.ALLOWED_BROWSERS.containsKey(pkg) &&
            Prefs.unsupportedBrowserBlockEnabled(this)
        ) {
            block(
                "unsupported-browser", pkg,
                "This browser is not supported by Clarity Guard. " +
                    "Please use an allowed browser such as Chrome or Firefox."
            )
            return
        }

        // 5) Content checks that need window text. Decide relevance from
        //    package/class first so ordinary apps never pay for text
        //    collection.
        val reelsForPkg = reelsEnabledFor(pkg)
        val adultWeb = isBrowser && Prefs.adultWebsiteBlockEnabled(this)
        val keywordWeb = isBrowser && Prefs.keywordBlockEnabled(this)
        val imageVideoSearch = isBrowser && Prefs.imageVideoSearchBlockEnabled(this)
        val telegramFilter = telegramApps.contains(pkg) && Prefs.telegramEnabled(this)
        val inAppClass = isInAppWebClass(cls)
        val inAppWatch = inAppClass && Prefs.inAppBrowserBlockEnabled(this) &&
            Prefs.inAppWatchPackages(this).contains(pkg)

        if (!reelsForPkg && !adultWeb && !keywordWeb && !imageVideoSearch &&
            !telegramFilter && !inAppWatch
        ) return

        // Throttle content-changed text scans per package/category to avoid
        // jank; window-state changes always scan immediately. A throttled
        // scan schedules one delayed re-check so a page that stops emitting
        // events right after loading is still examined.
        val scanKey = when {
            reelsForPkg -> "reels:$pkg"
            inAppWatch -> "inapp:$pkg"
            telegramFilter -> "telegram:$pkg"
            else -> "browser:$pkg"
        }
        val interval = if (reelsForPkg) 350L else 700L
        if (scanThrottled(scanKey, interval, isWindowState, force, pkg)) return

        val wt = windowText()
        val text = wt?.full ?: ""
        val address = wt?.address ?: ""

        if (reelsForPkg && isReelsSection(pkg, cls, text)) {
            block("reels", pkg, "Reels/Shorts are blocked.")
            return
        }

        if (adultWeb || keywordWeb || imageVideoSearch) {
            ensureBlocklistLoading()
            if (imageVideoSearch && isImageVideoSearch(address, text)) {
                block(
                    "image-video-search", pkg,
                    "Image and video search is blocked."
                )
                return
            }
            if (adultWeb || keywordWeb) {
                val hit = adultHit(
                    address, text,
                    userKeywords = if (keywordWeb) Prefs.keywords(this) else emptySet(),
                    builtInKeywords = keywordWeb,
                    domainList = adultWeb
                )
                if (hit != null) {
                    block("adult-website", pkg, "Blocked website or keyword: $hit")
                    return
                }
            }
        }

        if (telegramFilter) {
            val hit = telegramHit(cls, text, Prefs.keywords(this))
            if (hit != null) {
                block("telegram", pkg, "Telegram content filter: $hit")
                return
            }
        }

        if (inAppWatch) {
            ensureBlocklistLoading()
            // A clear Custom Tab / WebView screen inside a watched app.
            // If we can see text, block only on an adult domain/keyword so
            // normal links keep working; if no text is visible at all we
            // cannot verify the link, so block the link opening itself.
            val hit = adultHit(
                address, text,
                userKeywords = Prefs.keywords(this),
                builtInKeywords = true,
                domainList = true
            )
            if (hit != null) {
                block("inapp-browser", pkg, "Blocked website or keyword: $hit")
                return
            }
            if (wt == null || wt.visibleLength < 10) {
                block(
                    "inapp-browser", pkg,
                    "Opening links inside this app is blocked. " +
                        "Please use an allowed browser."
                )
                return
            }
        }
    }

    // ------------------------------------------------------------------
    // Security: App Protection + Guest Mode Block (one shared text scan)
    // ------------------------------------------------------------------

    private var launcherPkgsCache: Set<String>? = null

    private fun launcherPackages(): Set<String> {
        launcherPkgsCache?.let { return it }
        val found = HashSet<String>()
        found.addAll(
            listOf(
                "com.coloros.launcher", "com.oppo.launcher",
                "com.android.launcher", "com.android.launcher3",
                "com.google.android.apps.nexuslauncher",
                "com.miui.home", "com.sec.android.app.launcher"
            )
        )
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            for (ri in packageManager.queryIntentActivities(home, 0)) {
                ri.activityInfo?.packageName?.let { found.add(it) }
            }
        } catch (e: Exception) {
        }
        launcherPkgsCache = found
        return found
    }

    private fun isLauncher(pkg: String): Boolean = launcherPackages().contains(pkg)

    /**
     * System panel windows (Internet connectivity / Wi-Fi / volume /
     * NFC panels opened from Quick Toggles). These must never be
     * collapsed by the shade block. Requires panel grace for settings
     * packages so a panel-looking Settings page cannot slip through
     * without the user tapping our toggle first.
     */
    private fun isSystemPanelWindow(pkg: String, cls: String): Boolean {
        // Settings.Panel activities live in com.android.settings (class
        // like ...panel.InternetConnectivityPanel) or SystemUI on some
        // OEMs; ColorOS class names vary, so accept panel/internet/
        // connectivity/wifi markers from settings/systemui packages.
        // Caller already requires panel grace (user tapped our toggle).
        val panelPkg = pkg == "com.android.settings" ||
            pkg.endsWith(".settings") || pkg == "com.android.systemui" ||
            pkg.endsWith(".systemui")
        if (!panelPkg) return false
        val markers = listOf(
            "panel", "internet", "connectivity", "wifi", "volume",
            "nfc", "output", "network"
        )
        return markers.any { cls.contains(it) }
    }

    /**
     * One-tap Mobile Data (v1.3.6): after the user taps our Mobile Data
     * button, the system Internet panel opens; find its Mobile data
     * switch/tile and click it once, then go Back to the Danger screen.
     * Only runs inside the 8s intent window set by that tap — never
     * auto-clicks anything otherwise. If the switch is not found, the
     * panel simply stays open (exempt from blocking) for a manual tap.
     */
    private fun tryAutoClickMobileData() {
        try {
            val root = rootInActiveWindow ?: return
            val target = findMobileDataNode(root, 0) ?: return
            var node: AccessibilityNodeInfo? = target
            var clicked = false
            var hops = 0
            while (node != null && hops < 6) {
                if (node.isClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    clicked = true
                    break
                }
                node = node.parent
                hops++
            }
            if (clicked) {
                Prefs.clearDataToggleIntent(this)
                Prefs.recordBlockAttempt(
                    this, "mobile-data auto-clicked in internet panel"
                )
                handler.postDelayed({
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }, 700L)
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "dataAutoClick", e)
        }
    }

    private fun findMobileDataNode(
        node: AccessibilityNodeInfo?,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 10) return null
        val label = ((node.text?.toString() ?: "") + " " +
            (node.contentDescription?.toString() ?: "")).lowercase()
        val isDataLabel = label.contains("mobile data") ||
            label.contains("cellular data") ||
            (label.trim() == "data") ||
            label.contains("মোবাইল ডাটা") || label.contains("মোবাইল ডেটা")
        if (isDataLabel && (node.isClickable || node.isCheckable ||
                node.parent?.isClickable == true)
        ) return node
        for (i in 0 until minOf(node.childCount, 60)) {
            val child = node.getChild(i) ?: continue
            val hit = findMobileDataNode(child, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    /** Recents / overview / multitasking windows (ColorOS + AOSP). */
    private fun isRecentsWindow(pkg: String, cls: String): Boolean {
        val navPkg = pkg == "com.android.systemui" ||
            pkg.endsWith(".systemui") || isLauncher(pkg) ||
            pkg.contains("recents") || pkg.contains("overview")
        if (!navPkg) return false
        val markers = listOf(
            "recents", "recentapps", "overview", "taskview", "tasksview",
            "multitasking", "recenttask", "taskstack", "appoverview"
        )
        return markers.any { cls.contains(it) }
    }

    /**
     * Send Recents/Home straight back to the Danger home (v1.3.7).
     * HOME first (lands on Clarity home if set as default), then launch
     * the Danger screen explicitly so it works even when ColorOS is
     * still the default home app. Throttled against event storms.
     */
    private fun blockNavigation(kind: String, pkg: String, cls: String) {
        val now = System.currentTimeMillis()
        if (now - lastNavBlockAt < 900L) return
        lastNavBlockAt = now
        val homeOk = performGlobalAction(GLOBAL_ACTION_HOME)
        var launchOk = false
        try {
            val intent = Intent(this, DangerLockActivity::class.java)
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            startActivity(intent)
            launchOk = true
        } catch (e: Exception) {
            Prefs.recordError(this, "dangerNavLaunch", e)
        }
        Prefs.recordNavEvent(
            this, kind + " blocked pkg=" + pkg + " class=" + cls.take(60) +
                " home=" + homeOk + " launch=" + launchOk
        )
        Prefs.recordBlock(this, "danger-" + kind, pkg)
    }

    /** Notification shade / quick-settings expansion windows. */
    private fun isShadeWindow(pkg: String, cls: String): Boolean {
        val systemUiPkg = pkg == "com.android.systemui" ||
            pkg.endsWith(".systemui") ||
            pkg.contains("controlcenter") ||
            pkg.contains("notification")
        if (!systemUiPkg) return false
        val markers = listOf(
            "notificationshade", "quicksettings", "qspanel", "panelview",
            "notificationpanel", "shade", "controlcenter", "qscontainer",
            "quicksetting", "statusbarwindow", "expandable"
        )
        return markers.any { cls.contains(it) }
    }

    /**
     * Collapse the shade immediately. BACK is the reliable route;
     * ACTION_CLOSE_SYSTEM_DIALOGS is a guarded extra on older APIs.
     * Throttled so event storms cannot loop. Honest limit: a normal
     * app cannot 100% prevent the shade pull on every OEM — this is
     * collapse-on-open, plus Settings itself is blocked in Danger.
     */
    private fun collapseShade(pkg: String, cls: String, mode: String) {
        val now = System.currentTimeMillis()
        if (now - lastShadeCollapseAt < 800L) return
        lastShadeCollapseAt = now
        val backOk = performGlobalAction(GLOBAL_ACTION_BACK)
        var closeOk = false
        try {
            @Suppress("DEPRECATION")
            sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
            closeOk = true
        } catch (e: Exception) {
            // Deprecated/blocked on newer Android; BACK already sent.
        }
        Prefs.recordShadeBlock(
            this,
            mode + " shade collapsed pkg=" + pkg + " class=" +
                cls.take(80) + " back=" + backOk + " close=" + closeOk
        )
        Prefs.recordBlock(this, "shade", pkg)
    }

    private fun isSettingsLike(pkg: String): Boolean {
        if (isLauncher(pkg)) return false
        return pkg == "com.android.settings" ||
            pkg == "com.coloros.settings" ||
            pkg == "com.oplus.settings" ||
            pkg.endsWith(".settings") ||
            pkg.contains("securitycenter") ||
            pkg.contains("safecenter") ||
            pkg.contains("packageinstaller") ||
            pkg.contains("permissioncontroller")
    }

    /**
     * Returns true if a block was issued. Both checks require strong,
     * specific markers so normal Settings use is never blocked:
     *  - App Protection requires our app identity ("clarity guard" or our
     *    package name) AND an action marker (uninstall / clear data /
     *    force stop / device admin / accessibility / ...), or a matching
     *    settings class with our identity on screen.
     *  - Guest Mode requires a users-page class, or guest/add-user markers
     *    together; a lone "Users & accounts" row in the Settings home list
     *    does not block Settings itself.
     */
    private fun securityCheck(
        pkg: String,
        cls: String,
        appProtection: Boolean,
        guestBlock: Boolean,
        isWindowState: Boolean,
        force: Boolean
    ): Boolean {
        if (scanThrottled("security:$pkg", 800L, isWindowState, force, pkg)) {
            return false
        }
        val wt = windowText() ?: return false
        val text = wt.full

        if (appProtection && isSettingsLike(pkg)) {
            val decision = ourSettingsPageDecision(cls, text)
            if (decision != null) {
                Prefs.recordSettingsDecision(this, decision)
                if (decision.startsWith("BLOCK")) {
                    block(
                        "app-protection", pkg,
                        "Clarity Guard is protected. It cannot be uninstalled, " +
                            "stopped or have its data cleared while protection is on."
                    )
                    return true
                }
            }
        }
        if (guestBlock && isGuestModePage(pkg, cls, text)) {
            block(
                "guest-mode", pkg,
                "Guest Mode and user switching are blocked."
            )
            return true
        }
        return false
    }

    /**
     * Decides whether a Settings page about OUR app may be blocked.
     * Returns a diagnostics string, or null when the page is not about us.
     *
     * v1.3.2 rule: permission-GRANT pages must ALWAYS open. Previously the
     * class markers "deviceadmin"/"accessibilitysettings" and the words
     * "device admin"/"use clarity guard" matched the grant screens too, so
     * tapping Display-over-apps or Device Admin in setup kicked the user
     * straight back and the permissions could never be granted.
     * Now a page is blocked only for a genuine revoke/destroy action:
     * uninstall, clear data/storage, force stop, or turning OFF a
     * permission that is currently granted. If the permission is not yet
     * granted, its page is never blocked. Setup grace (3 min after tapping
     * a setup button) blocks nothing at all.
     */
    private fun ourSettingsPageDecision(cls: String, text: String): String? {
        if (!text.contains("clarity guard") && !text.contains(packageName)) {
            return null
        }
        if (Prefs.setupGraceActive(this)) {
            return "ALLOW setup-grace class=$cls"
        }
        // Permission-grant pages: never block.
        val grantClassMarkers = listOf(
            "manageoverlay", "overlaypermission", "drawoversettings",
            "specialappaccess", "appopspermission", "usageaccess",
            "batteryoptimization", "ignorebattery", "requestignorebattery"
        )
        if (grantClassMarkers.any { cls.contains(it) }) {
            return "ALLOW grant-page class=$cls"
        }
        val grantTextMarkers = listOf(
            "display over other apps", "draw over other apps",
            "appear on top", "usage access", "allow background running",
            "autostart", "private dns"
        )
        // Destroy actions are blocked even if grant words also appear
        // (App-info page lists everything); check them first below.
        val destroyMarkers = listOf(
            "uninstall", "clear data", "clear storage", "force stop",
            // Detection-only Bengali equivalents:
            "আনইনস্টল", "ডেটা সাফ", "ডেটা মুছুন", "ফোর্স স্টপ", "জোর করে বন্ধ"
        )
        val destroyClass = cls.contains("uninstall") ||
            cls.contains("installedappdetails") || cls.contains("appinfo") ||
            cls.contains("appstorage") || cls.contains("storageusage")
        if (destroyMarkers.any { text.contains(it) } &&
            (destroyClass || text.contains("app info") ||
                text.contains("storage & cache") ||
                text.contains("storage and cache"))
        ) {
            return "BLOCK destroy-action class=$cls"
        }
        if (grantTextMarkers.any { text.contains(it) }) {
            return "ALLOW grant-text class=$cls"
        }
        // Device Admin: block only deactivation of an ACTIVE admin.
        if (cls.contains("deviceadmin") || text.contains("device admin") ||
            text.contains("ডিভাইস অ্যাডমিন")
        ) {
            val adminActive = try {
                val dpm = getSystemService(DEVICE_POLICY_SERVICE)
                    as DevicePolicyManager
                dpm.isAdminActive(
                    ComponentName(this, DeviceAdminReceiver::class.java)
                )
            } catch (e: Exception) {
                false
            }
            val deactivate = text.contains("deactivate") ||
                text.contains("নিষ্ক্রিয়")
            return if (adminActive && deactivate) {
                "BLOCK device-admin-off class=$cls"
            } else {
                "ALLOW device-admin-grant active=$adminActive class=$cls"
            }
        }
        // Accessibility: block only turning OFF our running service.
        // (This code runs inside the service, so if we see the page the
        // service is on; the grant page reached from setup is covered by
        // setup grace, and a page offering to turn it ON is allowed.)
        if (cls.contains("accessibility") || text.contains("accessibility") ||
            text.contains("অ্যাক্সেসিবিলিটি")
        ) {
            val turnOff = text.contains("turn off") ||
                text.contains("stop clarity guard") ||
                text.contains("বন্ধ করুন")
            val turnOn = text.contains("turn on") ||
                text.contains("use clarity guard")
            return if (turnOff && !turnOn) {
                "BLOCK accessibility-off class=$cls"
            } else {
                "ALLOW accessibility-page class=$cls"
            }
        }
        return "ALLOW our-page-no-revoke-marker class=$cls"
    }

    private fun isGuestModePage(pkg: String, cls: String, text: String): Boolean {
        val classMarkers = listOf(
            "usersettings", "manageusers", "userdetails", "guestmode",
            "switchuser", "userswitcher", "multiuser"
        )
        if (classMarkers.any { cls.contains(it) }) return true

        // Strong text combinations only (see securityCheck doc). Bengali
        // entries are detection markers, not UI text.
        val hasGuest = text.contains("guest") || text.contains("অতিথি") ||
            text.contains("গেস্ট")
        val hasAddUser = text.contains("add user") || text.contains("add guest") ||
            text.contains("ব্যবহারকারী যোগ")
        val hasMultipleUsers = text.contains("multiple users") ||
            text.contains("একাধিক ব্যবহারকারী")
        val hasUsersAccounts = text.contains("users & accounts") ||
            text.contains("users and accounts")
        val hasRemoveUser = text.contains("remove user") ||
            text.contains("delete user") || text.contains("switch user")

        if (pkg == "com.android.systemui") {
            // Quick-settings user switcher: only the clearest markers.
            return text.contains("add guest") || text.contains("guest mode") ||
                (hasGuest && hasAddUser)
        }
        if (hasAddUser && (hasGuest || hasMultipleUsers || hasUsersAccounts)) return true
        if (hasMultipleUsers && (hasGuest || hasRemoveUser)) return true
        if (hasUsersAccounts && (hasGuest || hasRemoveUser)) return true
        if (text.contains("guest mode")) return true
        return false
    }

    // ------------------------------------------------------------------
    // Browsers: dynamic detection + adult / image-video search checks
    // ------------------------------------------------------------------

    /**
     * Detected browsers = apps declaring CATEGORY_APP_BROWSER, plus apps
     * that handle a generic https://example.com/ VIEW intent (a real
     * browser handles any host; Facebook/Telegram/YouTube only handle
     * their own hosts, so they do not match), unioned with the hardcoded
     * known-browser list. Cached; refreshed at most every 5 minutes and
     * only on window-state changes. QUERY_ALL_PACKAGES is in the manifest,
     * so the queries see all installed browsers.
     */
    private fun browserPackages(allowRefresh: Boolean): Set<String> {
        val now = System.currentTimeMillis()
        val cached = cachedBrowsers
        if (cached != null &&
            (!allowRefresh || now - lastBrowserRefreshAt < 5 * 60_000L)
        ) return cached
        if (cached != null && !allowRefresh) return cached

        val found = HashSet<String>(knownBrowsers)
        try {
            val pm = packageManager
            val browserIntent = Intent(Intent.ACTION_MAIN)
                .addCategory("android.intent.category.APP_BROWSER")
            for (ri in pm.queryIntentActivities(browserIntent, 0)) {
                ri.activityInfo?.packageName?.let { found.add(it) }
            }
            for (scheme in listOf("https", "http")) {
                val viewIntent = Intent(
                    Intent.ACTION_VIEW, Uri.parse("$scheme://example.com/")
                ).addCategory(Intent.CATEGORY_BROWSABLE)
                for (ri in pm.queryIntentActivities(viewIntent, 0)) {
                    ri.activityInfo?.packageName?.let { found.add(it) }
                }
            }
            // Launchers are never browsers for our purposes.
            val homeIntent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
            for (ri in pm.queryIntentActivities(homeIntent, 0)) {
                ri.activityInfo?.packageName?.let { found.remove(it) }
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "browserDetect", e)
        }
        found.removeAll(neverBrowserApps)
        found.remove(packageName)
        found.removeIf { it.contains("settings") || it.endsWith(".systemui") }
        // Allowed browsers are always recognised as browsers (for the
        // adult-website scan) even if detection somehow missed them.
        found.addAll(Prefs.ALLOWED_BROWSERS.keys)
        cachedBrowsers = found
        lastBrowserRefreshAt = now
        return found
    }

    private fun ensureBlocklistLoading() {
        if (DomainBlocklist.isLoaded()) return
        val now = System.currentTimeMillis()
        if (now - lastPreloadAt < 60_000L) return
        lastPreloadAt = now
        DomainBlocklist.preload(this)
    }

    /**
     * Returns the matched domain/keyword, or null. Address-bar text is
     * checked first (most reliable), then the full window text. The domain
     * blocklist needs a host-shaped string, so ordinary page words do not
     * match it; built-in keywords match on word boundaries.
     */
    private fun adultHit(
        address: String,
        text: String,
        userKeywords: Set<String>,
        builtInKeywords: Boolean,
        domainList: Boolean
    ): String? {
        if (domainList) {
            DomainBlocklist.findBlockedInText(address)?.let { return it }
            DomainBlocklist.findBlockedInText(text)?.let { return it }
        }
        for (kw in userKeywords) {
            val k = kw.trim().lowercase()
            if (k.length >= 2 && (address.contains(k) || text.contains(k))) {
                return kw.trim()
            }
        }
        if (builtInKeywords) {
            for ((kw, regex) in adultKeywordRegexes) {
                if (regex.containsMatchIn(address) || regex.containsMatchIn(text)) {
                    return kw
                }
            }
        }
        return null
    }

    /**
     * Image/Video search detection. Primary signals are URL parameters and
     * paths in the address bar (tbm=isch, udm=2, /images/search, ...),
     * which only appear on an actual image/video results page. We do NOT
     * block on the mere presence of "Images"/"Videos" tabs, because normal
     * search results pages show those tabs too; text-only phrases must be
     * explicit ("google images", "image search", ...).
     */
    private fun isImageVideoSearch(address: String, text: String): Boolean {
        val urlMarkers = listOf(
            "tbm=isch", "tbm=vid", "tbm=video", "udm=2", "udm=7",
            "ia=images", "iax=images", "ia=videos", "iax=videos",
            "cat=images", "cat=video", "cat=videos",
            "t=images", "t=videos",
            "/images/search", "/videos/search", "/search/images",
            "/search/videos", "images.google.", "bing.com/images",
            "bing.com/videos", "yandex.com/images", "yandex.ru/images",
            "yandex.com/video", "search.brave.com/images",
            "search.brave.com/videos", "ecosia.org/images",
            "ecosia.org/videos", "duckduckgo.com/?q=", // combined below
            "google.com/searchbyimage", "lens.google."
        )
        for (m in urlMarkers) {
            if (m == "duckduckgo.com/?q=") continue // needs ia= marker, above
            if (address.contains(m)) return true
        }
        // Search-engine context in the address bar + explicit phrase in text.
        val engineContext = address.contains("google.") ||
            address.contains("bing.com") || address.contains("duckduckgo") ||
            address.contains("yandex") || address.contains("brave.com") ||
            address.contains("ecosia") || address.contains("startpage") ||
            address.contains("qwant")
        if (engineContext) {
            val phrases = listOf(
                "google images", "bing images", "image search",
                "video search", "search images", "search videos"
            )
            if (phrases.any { text.contains(it) }) return true
        }
        return false
    }

    // ------------------------------------------------------------------
    // In-app browser (Custom Tab / WebView inside watched apps)
    // ------------------------------------------------------------------

    /**
     * True when the window class looks like an in-app web screen. Normal
     * host-app screens (feed, chat list, profile) do not contain these
     * markers; note "fb4a" alone is NOT a marker because almost every
     * Facebook class contains it — it must combine with a web marker.
     */
    private fun isInAppWebClass(cls: String): Boolean {
        if (cls.isEmpty()) return false
        val strong = listOf(
            "customtab", "customtabs", "webview", "litebrowser",
            "inappbrowser", "in_app_browser", "browseractivity",
            "webactivity", "webviewactivity", "instantviewactivity",
            "com.facebook.browser", "orca.browser", "telegram.ui.webview",
            "browserlite", "chromecustomtab", "safebrowsing"
        )
        if (strong.any { cls.contains(it) }) return true
        if (cls.contains("fb4a") &&
            (cls.contains("browser") || cls.contains("webview") ||
                cls.contains("lite"))
        ) return true
        if (cls.contains("inapp") && cls.contains("web")) return true
        return false
    }

    // ------------------------------------------------------------------
    // Telegram + Reels/Shorts
    // ------------------------------------------------------------------

    /**
     * Telegram filter: user keywords + built-in adult keywords anywhere in
     * the visible text (chat, search results, group/channel previews).
     * Search and join screens get no weaker treatment — a keyword in a
     * search field, a "join group/channel" preview, or a chat all block.
     * The class/text context is checked so the reason stays meaningful,
     * but the keyword itself is the trigger, as in v1.2.1.
     */
    private fun telegramHit(cls: String, text: String, userKeywords: Set<String>): String? {
        val inSearchOrJoin = cls.contains("search") || text.contains("search") ||
            text.contains("join group") || text.contains("join channel") ||
            text.contains("join")
        // Keyword scan runs regardless of context; context only documents
        // that search/join screens are covered too.
        val hit = adultHit(
            address = "",
            text = text,
            userKeywords = userKeywords,
            builtInKeywords = true,
            domainList = true
        )
        if (hit != null) return hit
        if (inSearchOrJoin) {
            // Nothing extra: a clean search/join screen stays usable.
            return null
        }
        return null
    }

    private fun reelsEnabledFor(pkg: String): Boolean = when {
        facebookApps.contains(pkg) -> Prefs.fbReelsEnabled(this)
        instagramApps.contains(pkg) -> Prefs.igReelsEnabled(this)
        youtubeApps.contains(pkg) -> Prefs.ytShortsEnabled(this)
        else -> false
    }

    private fun isReelsSection(pkg: String, cls: String, text: String): Boolean {
        // Strong class markers (activity/fragment names). View ids are part
        // of the collected text, so id markers land in `text`.
        if (youtubeApps.contains(pkg) &&
            (cls.contains("reel") || cls.contains("shorts"))
        ) return true
        if (instagramApps.contains(pkg) &&
            (cls.contains("clips") || cls.contains("reel"))
        ) return true
        if (facebookApps.contains(pkg) &&
            (cls.contains("reels") || cls.contains("immersive") ||
                cls.contains("clips"))
        ) return true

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

    // ------------------------------------------------------------------
    // Screen time, power menu
    // ------------------------------------------------------------------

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

    private fun isPowerMenu(pkg: String, cls: String, isWindowState: Boolean): Boolean {
        val systemUi = pkg == "com.android.systemui" || pkg == "android" ||
            pkg.endsWith(".systemui") || pkg.contains("globalactions") ||
            pkg.contains("coloros") || pkg.contains("oplus")
        if (!systemUi) return false
        val classMarkers = listOf(
            "globalactions", "powermenu", "powerdialog", "poweroff",
            "shutdowndialog", "restartdialog", "poweroptions", "shutdown",
            "colorospower", "opluspower", "powermenuactivity"
        )
        if (classMarkers.any { cls.contains(it) }) return true
        if (!isWindowState) return false
        val wt = windowText() ?: return false
        val text = wt.full
        // Bengali entries are detection markers only, not UI text.
        if (text.contains("power off") || text.contains("পাওয়ার অফ")) return true
        val textMarkers = listOf(
            "restart", "emergency", "বন্ধ করুন", "রিস্টার্ট", "জরুরি",
            "power", "shutdown"
        )
        return textMarkers.count { text.contains(it) } >= 2
    }

    // ------------------------------------------------------------------
    // Text collection + scan throttling
    // ------------------------------------------------------------------

    private fun windowText(): WindowText? {
        if (windowTextTried) return cachedWindowText
        windowTextTried = true
        val root = rootInActiveWindow ?: return null
        val full = StringBuilder()
        val address = StringBuilder()
        val visible = intArrayOf(0)
        collectText(root, 0, full, address, visible)
        val wt = WindowText(
            full = full.toString().lowercase(),
            address = address.toString().lowercase(),
            visibleLength = visible[0]
        )
        cachedWindowText = wt
        return wt
    }

    /**
     * Collects window text with caps (depth, children, total length) so a
     * huge hierarchy cannot jank the main thread. Address-bar-like nodes
     * (view id contains url/address/omnibox/location, or a focused editable
     * field) are also copied into the address bucket, which the website
     * checks examine first.
     */
    private fun collectText(
        node: AccessibilityNodeInfo?,
        depth: Int,
        full: StringBuilder,
        address: StringBuilder,
        visible: IntArray
    ) {
        if (node == null || depth > 12 || full.length > 12_000) return
        val nodeText = node.text?.toString()
        val desc = node.contentDescription?.toString()
        val viewId = node.viewIdResourceName?.lowercase() ?: ""
        if (!nodeText.isNullOrEmpty()) {
            full.append(nodeText).append(' ')
            visible[0] += nodeText.length
        }
        if (!desc.isNullOrEmpty()) {
            full.append(desc).append(' ')
            visible[0] += desc.length
        }
        if (viewId.isNotEmpty()) {
            full.append(viewId).append(' ')
        }
        val addressLike = viewId.contains("url") || viewId.contains("address") ||
            viewId.contains("omnibox") || viewId.contains("location_bar") ||
            viewId.contains("search_box") ||
            (node.isFocused && node.isEditable)
        if (addressLike && address.length < 2_000) {
            if (!nodeText.isNullOrEmpty()) address.append(nodeText).append(' ')
            if (!desc.isNullOrEmpty()) address.append(desc).append(' ')
        }
        val count = minOf(node.childCount, 80)
        for (i in 0 until count) {
            val child = node.getChild(i)
            if (child != null) {
                collectText(child, depth + 1, full, address, visible)
                try {
                    @Suppress("DEPRECATION")
                    child.recycle()
                } catch (e: Exception) {
                    // Recycling is best-effort on newer Android versions.
                }
            }
            if (full.length > 12_000) break
        }
    }

    /**
     * True if this scan should be skipped because the same category/package
     * was scanned very recently. Window-state changes and forced re-checks
     * always scan. A skipped scan schedules a single delayed re-check of
     * the foreground window so the final state of a page is not missed.
     */
    private fun scanThrottled(
        key: String,
        intervalMs: Long,
        isWindowState: Boolean,
        force: Boolean,
        pkg: String
    ): Boolean {
        val now = System.currentTimeMillis()
        if (isWindowState || force) {
            lastScanAt[key] = now
            return false
        }
        val last = lastScanAt[key] ?: 0L
        if (now - last < intervalMs) {
            scheduleRecheck(pkg)
            return true
        }
        lastScanAt[key] = now
        return false
    }

    private fun scheduleRecheck(pkg: String) {
        if (!pendingRechecks.add(pkg)) return
        handler.postDelayed({
            pendingRechecks.remove(pkg)
            try {
                // v1.3.7 Super Power model: while Danger runs, sweep
                // background apps every 30s; when the timer ends,
                // unsuspend (Device Owner) and release.
                val dangerNow = Prefs.dangerLockActive(this@GuardAccessibilityService)
                if (dangerNow) {
                    DangerEnforcer.killBackgroundApps(this@GuardAccessibilityService)
                } else if (wasDangerActive) {
                    DangerEnforcer.applyOwnerDangerState(this@GuardAccessibilityService)
                    Prefs.recordNavEvent(this@GuardAccessibilityService, "danger ended, released")
                }
                wasDangerActive = dangerNow
                val root = rootInActiveWindow
                if (root != null && root.packageName?.toString() == pkg) {
                    evaluate(
                        pkg,
                        root.className?.toString() ?: "",
                        isWindowState = false,
                        isContentChange = true,
                        force = true
                    )
                }
            } catch (e: Exception) {
                Prefs.recordError(this, "recheck", e)
            }
        }, 850L)
    }

    // ------------------------------------------------------------------
    // Blocking (HOME first, then overlay, else block activity) — v1.2.1
    // ------------------------------------------------------------------

    /**
     * Blocking that cannot silently fail: HOME first (exits the blocked app
     * even if UI routes are refused), then overlay if permitted, else the
     * block activity. Previously only startActivity was used, which Android
     * background-launch restrictions can drop without any error.
     */

    /** Safety essentials that Danger Lock must never block. */
    private fun isDangerEssential(pkg: String): Boolean {
        if (pkg == packageName) return true
        if (pkg == "com.android.systemui") return true
        // Settings is NOT essential in Danger (v1.3.5): blocked above.
        val essentials = setOf(
            "com.android.dialer", "com.google.android.dialer",
            "com.android.phone", "com.android.server.telecom",
            "com.android.emergency", "com.android.contacts",
            "com.coloros.dialer", "com.oplus.dialer",
            "com.android.inputmethod.latin",
            "com.google.android.inputmethod.latin",
            "com.touchtype.swiftkey", "com.samsung.android.honeyboard"
        )
        if (essentials.contains(pkg)) return true
        if (Prefs.dangerAllowSms(this) && (pkg == "com.android.mms" ||
                pkg == "com.google.android.apps.messaging" ||
                pkg == "com.coloros.mms" || pkg == "com.oplus.mms")
        ) return true
        // Default launcher / dialer / SMS / IME resolved live (cached 60s).
        val now = System.currentTimeMillis()
        if (now - dangerEssentialCacheAt > 60_000L) {
            dangerEssentialCacheAt = now
            val resolved = HashSet<String>()
            try {
                val pm = packageManager
                // NOTE v1.3.7: the default launcher is NOT essential.
                // Home during Danger must land on the Danger home,
                // never on the ColorOS home screen (handled above).
                val dial = Intent(Intent.ACTION_DIAL)
                pm.resolveActivity(dial, 0)?.activityInfo?.packageName
                    ?.let { resolved.add(it) }
                if (Prefs.dangerAllowSms(this)) {
                    val sms = Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_APP_MESSAGING)
                    pm.resolveActivity(sms, 0)?.activityInfo?.packageName
                        ?.let { resolved.add(it) }
                }
                val ime = android.provider.Settings.Secure.getString(
                    contentResolver,
                    android.provider.Settings.Secure.DEFAULT_INPUT_METHOD
                )
                ime?.substringBefore("/")?.let { resolved.add(it) }
            } catch (e: Exception) {
                Prefs.recordError(this, "dangerEssential", e)
            }
            dangerEssentialCache = resolved
        }
        return dangerEssentialCache.contains(pkg)
    }

    private fun block(reason: String, pkg: String, message: String) {
        // Never block ourselves; never HOME-kick the launcher/SystemUI
        // except for the explicit power/guest/app-protection screens.
        if (pkg == packageName) return
        // Never kick while our own main UI is in the foreground, and never
        // HOME-kick Settings/launcher/SystemUI except for the explicit
        // app-protection / guest / power screens (v1.3.2 exit fix).
        // NOTE v1.3.3: no mainForeground guard here. Own package is
        // already excluded above; a stuck foreground flag silently
        // disabled ALL blocking ("lock shows in app, no device effect").
        if (reason != "poweroff" && reason != "guest-mode" &&
            reason != "app-protection" && reason != "danger-settings" &&
            (pkg == "com.android.systemui" || isLauncher(pkg) ||
                isSettingsLike(pkg))
        ) return
        val now = System.currentTimeMillis()
        val key = reason + pkg
        // v1.3.6: only a 350ms anti-storm guard. No cooldown that lets a
        // still-foreground blocked app through; the 1s watchdog re-blocks
        // it for as long as it stays in front (recents return included).
        if (key == lastBlockedKey && now - lastBlockAt < 350L) return
        lastBlockedKey = key
        lastBlockAt = now
        Prefs.recordBlock(this, reason, pkg)
        Prefs.recordBlockAttemptFor(this, pkg)
        val homeOk = performGlobalAction(GLOBAL_ACTION_HOME)
        val overlayOk = showOverlay(message)
        Prefs.recordBlockAttempt(
            this,
            reason + " " + pkg + " home=" + homeOk + " overlay=" + overlayOk
        )
        // Always show the block screen too: HOME alone just sends the
        // user to the launcher where the blocked app can be re-tapped,
        // and the overlay alone could be dismissed (lock released).
        run {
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
            view.text = "Clarity Guard\n\n$message\n\nStay Focus Your Goal"
            view.setTextColor(Color.WHITE)
            view.textSize = 20f
            view.gravity = Gravity.CENTER
            view.setBackgroundColor(Color.parseColor("#0B1226"))
            view.setPadding(64, 64, 64, 64)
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
            overlayRemoveRunnable?.let { handler.removeCallbacks(it) }
            val r = Runnable { removeOverlay() }
            overlayRemoveRunnable = r
            handler.postDelayed(r, 12_000L)
            true
        } catch (e: Exception) {
            Prefs.recordError(this, "overlay", e)
            false
        }
    }

    private fun removeOverlay() {
        overlayRemoveRunnable?.let { handler.removeCallbacks(it) }
        overlayRemoveRunnable = null
        val view = overlayView ?: return
        overlayView = null
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (e: Exception) {
        }
    }
}
