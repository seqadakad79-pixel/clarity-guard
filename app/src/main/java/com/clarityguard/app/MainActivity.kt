package com.clarityguard.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.TimePickerDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Clarity Guard home (v1.3): four tabs — Home, Block, Security, Settings —
 * switched inside this activity. All user-visible text is English.
 *
 * PIN rule: turning Protection or any Security option OFF requires the PIN
 * (when one is set); turning things ON never does.
 */
class MainActivity : AppCompatActivity() {

    private var currentTab = 0
    private var suppressListeners = false
    private var forceShowSetup = false
    private var heroAnimator: ObjectAnimator? = null

    /** Switches whose state refresh() re-syncs from Prefs. */
    private val switchBindings = mutableListOf<Pair<Switch, () -> Boolean>>()

    private val popularApps = listOf(
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.instagram.android" to "Instagram",
        "com.facebook.katana" to "Facebook",
        "com.facebook.lite" to "Facebook Lite",
        "com.snapchat.android" to "Snapchat",
        "com.twitter.android" to "Twitter / X",
        "com.google.android.youtube" to "YouTube"
    )

    private data class WatchApp(
        val pkg: String, val label: String, val icon: Int, val circle: Int
    )

    private val watchApps = listOf(
        WatchApp("com.facebook.orca", "Messenger", R.drawable.ic_messenger, R.drawable.bg_circle_sky),
        WatchApp("com.facebook.katana", "Facebook", R.drawable.ic_facebook, R.drawable.bg_circle_blue),
        WatchApp("org.telegram.messenger", "Telegram", R.drawable.ic_telegram, R.drawable.bg_circle_sky),
        WatchApp("com.whatsapp", "WhatsApp", R.drawable.ic_whatsapp, R.drawable.bg_circle_green),
        WatchApp("com.instagram.android", "Instagram", R.drawable.ic_instagram, R.drawable.bg_circle_pink)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Danger Lock total lockdown: no menu/tabs at all while active.
        if (DangerRedirect.redirectIfDanger(this)) return
        setContentView(R.layout.activity_main)
        currentTab = savedInstanceState?.getInt("tab", 0) ?: 0

        // Each setup step is isolated: one failing section must never
        // crash-loop the whole app (v1.3 kick-out regression).
        for (step in listOf<() -> Unit>(
            { setupTabs() }, { setupHome() }, { setupBlockTab() },
            { setupSecurityTab() }, { setupSettingsTab() },
            { buildWatchApps() }, { buildPopularApps() }
        )) {
            try {
                step()
            } catch (e: Exception) {
                Prefs.recordError(this, "mainSetup", e)
            }
        }

        try {
            ThemeColors.applyAccent(this)
        } catch (e: Exception) {
            Prefs.recordError(this, "themeAccent", e)
        }
        for (step in listOf<() -> Unit>(
            {
                findViewById<ProgressBar>(R.id.progressSetup).progressTintList =
                    ColorStateList.valueOf(ThemeColors.palette(this).primary)
            },
            { applyThemeSwatches() },
            { selectTab(currentTab, animate = false) },
            { Prefs.scheduleWatchdog(this) },
            { Prefs.rearmFocusAlarm(this) },
            { refresh() }
        )) {
            try {
                step()
            } catch (e: Exception) {
                Prefs.recordError(this, "mainCreateTail", e)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
    }

    private var popularBuilt = false

    override fun onResume() {
        super.onResume()
        Prefs.mainForeground = true
        if (DangerRedirect.redirectIfDanger(this)) return
        try {
            // Popular-apps rows are built once; rebuilding (package/icon
            // queries) on every resume hammered low-end phones.
            if (!popularBuilt) {
                popularBuilt = true
                buildPopularApps()
            }
            refresh()
            startHeroPulse()
        } catch (e: Exception) {
            Prefs.recordError(this, "mainResume", e)
        }
    }

    override fun onPause() {
        heroAnimator?.cancel()
        heroAnimator = null
        Prefs.mainForeground = false
        // Deferred launcher-alias change is safe now that we are leaving.
        try {
            Prefs.applyLauncherVisibility(this)
        } catch (e: Exception) {
            Prefs.recordError(this, "mainPauseVisibility", e)
        }
        super.onPause()
    }

    // ---------------------------------------------------------------- tabs

    private fun setupTabs() {
        findViewById<View>(R.id.navHome).setOnClickListener { selectTab(0) }
        findViewById<View>(R.id.navBlock).setOnClickListener { selectTab(1) }
        findViewById<View>(R.id.navSecurity).setOnClickListener { selectTab(2) }
        findViewById<View>(R.id.navSettings).setOnClickListener { selectTab(3) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != 0) {
                    selectTab(0)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun selectTab(tab: Int, animate: Boolean = true) {
        currentTab = tab
        val containers = listOf(R.id.tabHome, R.id.tabBlock, R.id.tabSecurity, R.id.tabSettings)
        val icons = listOf(R.id.ivNavHome, R.id.ivNavBlock, R.id.ivNavSecurity, R.id.ivNavSettings)
        val labels = listOf(R.id.tvNavHome, R.id.tvNavBlock, R.id.tvNavSecurity, R.id.tvNavSettings)
        val palette = ThemeColors.palette(this)
        val muted = getColor(R.color.guard_muted)
        for (i in containers.indices) {
            val container = findViewById<ScrollView>(containers[i])
            val selected = i == tab
            if (selected) {
                container.visibility = View.VISIBLE
                if (animate) {
                    container.alpha = 0f
                    container.translationX = dp(24).toFloat()
                    container.animate().alpha(1f).translationX(0f).setDuration(220L).start()
                } else {
                    container.alpha = 1f
                    container.translationX = 0f
                }
            } else {
                container.animate().cancel()
                container.visibility = View.GONE
            }
            val tint = if (selected) palette.primary else muted
            findViewById<ImageView>(icons[i]).imageTintList = ColorStateList.valueOf(tint)
            findViewById<TextView>(labels[i]).setTextColor(tint)
        }
    }

    /** Gentle hero shield pulse; cancelled in onPause. */
    private fun startHeroPulse() {
        val shield = findViewById<View>(R.id.ivHeroShield) ?: return
        heroAnimator?.cancel()
        heroAnimator = ObjectAnimator.ofFloat(shield, View.SCALE_X, 1f, 1.07f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                val v = it.animatedValue as Float
                shield.scaleY = v
            }
            start()
        }
    }

    // ---------------------------------------------------------------- home

    private fun setupHome() {
        findViewById<View>(R.id.btnSettingsGear).setOnClickListener { selectTab(3) }
        findViewById<Button>(R.id.btnFixAccessibility).setOnClickListener {
            openAccessibilitySettings()
        }
        findViewById<Button>(R.id.btnTestBlock).setOnClickListener { openTestBlock() }
        findViewById<Button>(R.id.btnSetHomeApp).setOnClickListener { openHomeAppSettings() }
        findViewById<Button>(R.id.btnHomeFavorites).setOnClickListener {
            val i = Intent(this, AppPickerActivity::class.java)
            i.putExtra("mode", "launcher")
            startActivity(i)
        }
        findViewById<Button>(R.id.btnTestLock).setOnClickListener {
            if (!accessibilityOn()) {
                toast("Accessibility is OFF. Turn it on first, then Test Lock.")
                openAccessibilitySettings()
            } else {
                Prefs.startTestLock(this)
                toast("Test Lock armed for 60 seconds. Now open any app - it should be blocked.")
                refresh()
            }
        }
        findViewById<Button>(R.id.btnReport).setOnClickListener { refresh() }
        findViewById<Button>(R.id.btnOpenScreenTime).setOnClickListener {
            startActivity(Intent(this, ScreenTimeActivity::class.java))
        }
        findViewById<View>(R.id.cardOneTime).setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
        }
        findViewById<View>(R.id.cardSchedule).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }
        findViewById<View>(R.id.cardDashboard).setOnClickListener {
            startActivity(Intent(this, ScreenTimeActivity::class.java))
        }
        findViewById<View>(R.id.cardFocus).setOnClickListener {
            startActivity(Intent(this, FocusLockActivity::class.java))
        }

        // Master protection switch (PIN-gated when turning off).
        val swProtection = findViewById<Switch>(R.id.switchProtection)
        switchBindings.add(swProtection to { Prefs.isProtectionEnabled(this) })
        swProtection.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            when {
                checked -> {
                    Prefs.setProtectionEnabled(this, true)
                    refresh()
                }
                Prefs.focusActive(this) && Prefs.hasPin(this) -> {
                    setSwitch(swProtection, true)
                    toast("Focus Lock is running. Protection cannot be turned off.")
                }
                Prefs.hasPin(this) -> {
                    setSwitch(swProtection, true)
                    showPinDialog(
                        "Turn off Protection?",
                        "Enter your PIN to turn Protection off. All blocking will stop."
                    ) {
                        Prefs.setProtectionEnabled(this, false)
                        refresh()
                    }
                }
                else -> {
                    Prefs.setProtectionEnabled(this, false)
                    refresh()
                }
            }
        }

        // Setup checklist actions.
        findViewById<Button>(R.id.btnSetupAccessibility).setOnClickListener {
            openAccessibilitySettings()
        }
        findViewById<Button>(R.id.btnSetupOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnSetupDeviceAdmin).setOnClickListener { openDeviceAdmin() }
        findViewById<Button>(R.id.btnSetupBattery).setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.btnSetupPin).setOnClickListener {
            selectTab(3)
            findViewById<EditText>(R.id.etPin).requestFocus()
        }
        findViewById<Button>(R.id.btnDismissSetup).setOnClickListener {
            if (setupCompleteCount() >= 5) {
                Prefs.setSetupChecklistDone(this, true)
                forceShowSetup = false
                toast("Setup complete. You are protected.")
            } else {
                Prefs.setSetupChecklistDone(this, true)
                forceShowSetup = false
                toast("Checklist dismissed. You can reopen it in Settings.")
            }
            refresh()
        }
    }

    private fun isDefaultHomeApp(): Boolean = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(
            intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        )
        resolved?.activityInfo?.packageName == packageName
    } catch (e: Exception) {
        false
    }

    private fun openHomeAppSettings() {
        Prefs.grantSetupGrace(this)
        toast(
            "Choose Clarity Guard Home. ColorOS: Settings, App management, " +
                "Default apps, Home app, Clarity Guard."
        )
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(android.app.role.RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME) &&
                    !rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)
                ) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME), 4711
                    )
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (ignored: Exception) {
                toast("Open Settings, App management, Default apps, Home app.")
            }
        }
    }

    private fun openTestBlock() {
        val intent = Intent(this, BlockActivity::class.java)
        intent.putExtra(
            BlockActivity.EXTRA_REASON,
            "This is a preview of the block screen."
        )
        startActivity(intent)
    }

    // --------------------------------------------------------------- block

    private fun setupBlockTab() {
        findViewById<Button>(R.id.btnAppPicker).setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
        }
        val etPackage = findViewById<EditText>(R.id.etPackage)
        findViewById<Button>(R.id.btnAddPackage).setOnClickListener {
            val pkg = etPackage.text.toString().trim()
            if (pkg.isNotEmpty()) {
                val set = Prefs.blockedPackages(this)
                set.add(pkg)
                Prefs.setBlockedPackages(this, set)
                etPackage.text.clear()
                toast("$pkg added to the blocklist")
                refresh()
            }
        }
        findViewById<Button>(R.id.btnClearPackages).setOnClickListener {
            val clear = {
                Prefs.setBlockedPackages(this, emptySet())
                buildPopularApps()
                toast("Blocklist cleared")
                refresh()
            }
            if (Prefs.hasPin(this)) {
                showPinDialog(
                    "Clear blocklist?",
                    "Enter your PIN to remove every blocked app."
                ) { clear() }
            } else {
                confirmDialog(
                    "Clear blocklist?",
                    "Every blocked app will be removed from the blocklist."
                ) { clear() }
            }
        }
        findViewById<View>(R.id.rowOpenSchedule).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }
        findViewById<View>(R.id.rowOpenScreenTime).setOnClickListener {
            startActivity(Intent(this, ScreenTimeActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenSchedulePower).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }

        // Focus Lock presets + start.
        val etFocus = findViewById<EditText>(R.id.etFocusMinutes)
        findViewById<Button>(R.id.btnFocusPreset25).setOnClickListener {
            etFocus.setText("25")
        }
        findViewById<Button>(R.id.btnFocusPreset60).setOnClickListener {
            etFocus.setText("60")
        }
        findViewById<Button>(R.id.btnFocusPreset120).setOnClickListener {
            etFocus.setText("120")
        }
        findViewById<Button>(R.id.btnFocus).setOnClickListener {
            val minutes = etFocus.text.toString().toLongOrNull() ?: 0L
            if (minutes > 0) {
                Prefs.setFocusEnd(this, System.currentTimeMillis() + minutes * 60_000L)
                Prefs.setProtectionEnabled(this, true)
                Prefs.recordFocusSession(this, minutes)
                toast("Focus Lock started: $minutes minutes")
            }
            startActivity(Intent(this, FocusLockActivity::class.java))
        }
        val swLockMobile = findViewById<Switch>(R.id.switchLockMobile)
        switchBindings.add(swLockMobile to { Prefs.focusActive(this) })
        swLockMobile.setOnCheckedChangeListener { _, _ ->
            if (suppressListeners) return@setOnCheckedChangeListener
            startActivity(Intent(this, FocusLockActivity::class.java))
            setSwitch(swLockMobile, Prefs.focusActive(this))
        }

        // Power Off Block: PIN must exist to turn on; PIN to turn off.
        val swPower = findViewById<Switch>(R.id.switchPowerOff)
        switchBindings.add(swPower to { Prefs.powerOffBlock(this) })
        swPower.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            when {
                checked && !Prefs.hasPin(this) -> {
                    setSwitch(swPower, false)
                    toast("Set a PIN first (Settings tab).")
                    selectTab(3)
                }
                !checked && Prefs.hasPin(this) -> {
                    setSwitch(swPower, true)
                    showPinDialog(
                        "Turn off Power Off Block?",
                        "Enter your PIN to turn Power Off Block off."
                    ) {
                        Prefs.setPowerOffBlock(this, false)
                        refresh()
                    }
                }
                else -> {
                    Prefs.setPowerOffBlock(this, checked)
                    refresh()
                }
            }
        }
        // Power schedule: changing it while Power Off Block is on needs PIN.
        val swPowerSchedule = findViewById<Switch>(R.id.switchPowerSchedule)
        switchBindings.add(swPowerSchedule to { Prefs.powerScheduleEnabled(this) })
        swPowerSchedule.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (Prefs.hasPin(this) && Prefs.powerOffBlock(this)) {
                setSwitch(swPowerSchedule, !checked)
                showPinDialog(
                    "Change power schedule?",
                    "Enter your PIN to change when Power Off Block applies."
                ) {
                    Prefs.setPowerScheduleEnabled(this, checked)
                    refresh()
                }
            } else {
                Prefs.setPowerScheduleEnabled(this, checked)
                refresh()
            }
        }

        setupDangerLock()
    }

    // ---------------------------------------------------------- danger lock

    /**
     * Danger Lock card (Block tab): pick allowed apps, choose a duration
     * (30 min to 24 hours), allow SMS or not, then start. Starting needs
     * the PIN when one is set. There is NO exit and no changes while it
     * runs: it ends only when the fixed timer ends.
     */
    private fun setupDangerLock() {
        findViewById<Button>(R.id.btnDangerSelectApps).setOnClickListener {
            if (Prefs.dangerLockActive(this)) {
                toast("Danger Lock is running. No changes and no exit until the timer ends.")
            } else {
                openDangerPicker()
            }
        }

        val etDanger = findViewById<EditText>(R.id.etDangerMinutes)
        val presets = listOf(
            R.id.btnDangerPreset30 to 30L,
            R.id.btnDangerPreset60 to 60L,
            R.id.btnDangerPreset120 to 120L,
            R.id.btnDangerPreset240 to 240L
        )
        for ((id, minutes) in presets) {
            findViewById<Button>(id).setOnClickListener {
                etDanger.setText(minutes.toString())
            }
        }

        val swSms = findViewById<Switch>(R.id.switchDangerAllowSms)
        switchBindings.add(swSms to { Prefs.dangerAllowSms(this) })
        swSms.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (Prefs.dangerLockActive(this)) {
                setSwitch(swSms, !checked)
                toast("Danger Lock is running. No changes and no exit until the timer ends.")
            } else {
                Prefs.setDangerAllowSms(this, checked)
                refresh()
            }
        }

        val swPin = findViewById<Switch>(R.id.switchDangerPinScreen)
        switchBindings.add(swPin to { Prefs.dangerPinScreen(this) })
        swPin.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (Prefs.dangerLockActive(this)) {
                setSwitch(swPin, !checked)
                toast("Danger Lock is running. No changes and no exit until the timer ends.")
            } else {
                Prefs.setDangerPinScreen(this, checked)
                refresh()
            }
        }
        findViewById<Button>(R.id.btnDangerNotifAccess).setOnClickListener {
            try {
                startActivity(
                    Intent(
                        android.provider.Settings
                            .ACTION_NOTIFICATION_LISTENER_SETTINGS
                    )
                )
                toast("Turn on Clarity Guard to hide blocked apps' notifications during Danger Lock.")
            } catch (e: Exception) {
                toast("Notification access settings are not available on this phone.")
            }
        }
        findViewById<Button>(R.id.btnOpenDangerLock).setOnClickListener {
            startActivity(Intent(this, DangerLockActivity::class.java))
        }
        findViewById<Button>(R.id.btnStartDangerLock).setOnClickListener {
            startDangerLockFlow()
        }
    }

    private fun openDangerPicker() {
        val intent = Intent(this, AppPickerActivity::class.java)
        intent.putExtra("mode", "danger")
        startActivity(intent)
    }

    private fun startDangerLockFlow() {
        if (Prefs.dangerLockActive(this)) {
            toast("Danger Lock is already running. No exit until the timer ends.")
            return
        }
        val entered = findViewById<EditText>(R.id.etDangerMinutes)
            .text.toString().toLongOrNull()
        if (entered == null || entered <= 0L) {
            toast("Choose a duration first (1 minute to 24 hours).")
            return
        }
        val minutes = entered.coerceAtMost(24L * 60L)
        val allowedCount = Prefs.dangerWhitelist(this).size

        val summary = {
            val smsText = if (Prefs.dangerAllowSms(this)) {
                "SMS is allowed."
            } else {
                "SMS is not allowed."
            }
            val pinText = if (Prefs.hasPin(this)) {
                "Your PIN is required to start. There is NO exit: " +
                    "Danger Lock runs until the timer ends."
            } else {
                "There is NO exit: Danger Lock runs until the timer " +
                    "ends. A PIN is not required to start because no " +
                    "PIN is set."
            }
            val cappedText = if (entered > minutes) {
                " (capped at the 24 hour maximum)"
            } else {
                ""
            }
            val batteryPct = DhakaTime.batteryPercent(this)
            val batteryWarning = if (batteryPct in 0..24 &&
                !DhakaTime.isCharging(this)
            ) {
                "\n\nBattery is low (" + batteryPct + "%). Charge " +
                    "your phone first. If it turns off, Danger Lock " +
                    "resumes after restart until the timer ends - " +
                    "off-time does not extend it."
            } else {
                "\n\nIf the phone turns off (flat battery), Danger " +
                    "Lock resumes after restart until the timer ends."
            }
            dangerConfirm(
                "Start Danger Lock?",
                "No exit until the timer ends.\n\n" +
                    "Danger Lock will run for " +
                    formatDangerDuration(minutes) + cappedText + ". " +
                    "Only $allowedCount selected app(s) plus essentials " +
                    "such as Phone and the keyboard will work. " +
                    smsText + "\n\nMaximum duration is 24 hours.\n" +
                    pinText + batteryWarning,
                "Start Danger Lock"
            ) {
                if (Prefs.hasPin(this)) {
                    showPinDialog(
                        "Start Danger Lock?",
                        "Enter your PIN to start Danger Lock for " +
                            formatDangerDuration(minutes) + "."
                    ) { doStartDangerLock(minutes) }
                } else {
                    doStartDangerLock(minutes)
                }
            }
        }

        if (allowedCount == 0) {
            dangerConfirm(
                "No allowed apps selected",
                "You have not selected any allowed apps. Only essentials " +
                    "such as Phone and the keyboard will work; every " +
                    "other app will be blocked.\n\nNo exit until the timer ends. Continue anyway?",
                "Continue"
            ) { summary() }
        } else {
            summary()
        }
    }

    private fun doStartDangerLock(minutes: Long) {
        Prefs.startDangerLock(this, minutes)
        toast("Danger Lock started: " + formatDangerDuration(minutes))
        refresh()
        startActivity(Intent(this, DangerLockActivity::class.java))
    }

    private fun dangerConfirm(
        title: String,
        message: String,
        positiveText: String,
        onOk: () -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ -> onOk() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun formatDangerDuration(minutes: Long): String {
        val hours = minutes / 60L
        val mins = minutes % 60L
        return when {
            hours == 0L -> if (mins == 1L) "1 minute" else "$mins minutes"
            mins == 0L -> if (hours == 1L) "1 hour" else "$hours hours"
            else -> {
                val hourText = if (hours == 1L) "1 hour" else "$hours hours"
                val minText = if (mins == 1L) "1 minute" else "$mins minutes"
                "$hourText $minText"
            }
        }
    }

    private fun formatDangerRemaining(ms: Long): String {
        val totalMinutes = ((ms + 59_999L) / 60_000L).coerceAtLeast(1L)
        return formatDangerDuration(totalMinutes)
    }

    private fun dangerDiagnosticsText(): String {
        val allowedCount = Prefs.dangerWhitelist(this).size
        val smsText = if (Prefs.dangerAllowSms(this)) {
            "SMS allowed"
        } else {
            "SMS not allowed"
        }
        val shade = Prefs.shadeBlockCount(this)
        val attempts = Prefs.blockAttemptsText(this)
        return if (Prefs.dangerLockActive(this)) {
            val left = Prefs.dangerLockEnd(this) - System.currentTimeMillis()
            "Danger Lock: Active, " + formatDangerRemaining(left) +
                " left, $allowedCount allowed apps, $smsText" +
                ", shade collapses: $shade" +
                ", recents blocked: " + Prefs.recentsBlockCount(this) +
                ", home blocked: " + Prefs.homeBlockCount(this) +
                ", " + Prefs.backgroundKillsText(this) +
                if (Prefs.lastNavEvent(this).isEmpty()) ""
                else ", last nav: " + Prefs.lastNavEvent(this) +
                if (attempts.isEmpty()) "" else ", blocked: $attempts"
        } else {
            "Danger Lock: Off, $allowedCount allowed apps, $smsText" +
                ", shade collapses: $shade"
        }
    }

    // ------------------------------------------------------------ security

    /**
     * Binds a Security toggle. Turning it OFF requires the PIN when one is
     * set; turning it ON never does.
     */
    private fun bindSecuritySwitch(
        id: Int,
        label: String,
        getter: () -> Boolean,
        setter: (Boolean) -> Unit
    ) {
        val sw = findViewById<Switch>(id)
        switchBindings.add(sw to getter)
        sw.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (!checked && Prefs.hasPin(this)) {
                setSwitch(sw, true)
                showPinDialog(
                    "Turn off $label?",
                    "Enter your PIN to turn $label off. This weakens your protection."
                ) {
                    setter(false)
                    refresh()
                }
            } else {
                setter(checked)
                refresh()
            }
        }
    }

    private fun setupSecurityTab() {
        bindSecuritySwitch(
            R.id.switchAppProtection, "App Protection",
            { Prefs.appProtectionEnabled(this) }
        ) { Prefs.setAppProtectionEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchGuestMode, "Guest Mode Block",
            { Prefs.guestModeBlockEnabled(this) }
        ) { Prefs.setGuestModeBlockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchKeywordBlock, "Website & Keyword Block",
            { Prefs.keywordBlockEnabled(this) }
        ) { Prefs.setKeywordBlockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchAdultWebsite, "Adult Website Block",
            { Prefs.adultWebsiteBlockEnabled(this) }
        ) { Prefs.setAdultWebsiteBlockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchDns, "DNS Protection",
            { Prefs.dnsProtectionEnabled(this) }
        ) { Prefs.setDnsProtectionEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchAutoLock, "Auto Lock",
            { Prefs.autoLockEnabled(this) }
        ) { Prefs.setAutoLockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchTelegram, "Telegram Search & Group Block",
            { Prefs.telegramEnabled(this) }
        ) { Prefs.setTelegramEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchFbReels, "Facebook Reels Block",
            { Prefs.fbReelsEnabled(this) }
        ) { Prefs.setFbReelsEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchIgReels, "Instagram Reels Block",
            { Prefs.igReelsEnabled(this) }
        ) { Prefs.setIgReelsEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchYtShorts, "YouTube Shorts Block",
            { Prefs.ytShortsEnabled(this) }
        ) { Prefs.setYtShortsEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchTiktok, "TikTok Block",
            { Prefs.tiktokEnabled(this) }
        ) { Prefs.setTiktokEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchImageVideoSearch, "Image & Video Search Block",
            { Prefs.imageVideoSearchBlockEnabled(this) }
        ) { Prefs.setImageVideoSearchBlockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchUnsupportedBrowser, "Unsupported Browser Block",
            { Prefs.unsupportedBrowserBlockEnabled(this) }
        ) { Prefs.setUnsupportedBrowserBlockEnabled(this, it) }
        bindSecuritySwitch(
            R.id.switchInAppBrowser, "In-App Browser Block",
            { Prefs.inAppBrowserBlockEnabled(this) }
        ) { Prefs.setInAppBrowserBlockEnabled(this, it) }
        // v1.3.6: Hide in Focus removed — icon always visible.

        // Device Owner true-hide: extra guards on top of the PIN rule.
        val swDoHide = findViewById<Switch>(R.id.switchDeviceOwnerHide)
        switchBindings.add(swDoHide to { Prefs.deviceOwnerTrueHide(this) })
        swDoHide.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            when {
                checked && !Prefs.isDeviceOwner(this) -> {
                    setSwitch(swDoHide, false)
                    toast("Clarity Guard is not the Device Owner on this phone.")
                }
                checked && !Prefs.hasPin(this) -> {
                    setSwitch(swDoHide, false)
                    toast("Set a PIN first (Settings tab).")
                }
                checked -> {
                    setSwitch(swDoHide, false)
                    showPinDialog(
                        "Enable true-hide?",
                        "Enter your PIN. Warning: while hidden, restore may not run. " +
                            "Only use this on a test phone."
                    ) {
                        Prefs.setDeviceOwnerTrueHide(this, true)
                        refresh()
                    }
                }
                Prefs.hasPin(this) -> {
                    setSwitch(swDoHide, true)
                    showPinDialog(
                        "Turn off true-hide?",
                        "Enter your PIN to turn Device Owner true-hide off."
                    ) {
                        Prefs.setDeviceOwnerTrueHide(this, false)
                        refresh()
                    }
                }
                else -> {
                    Prefs.setDeviceOwnerTrueHide(this, false)
                    refresh()
                }
            }
        }

        findViewById<Button>(R.id.btnDnsSetup).setOnClickListener { openPrivateDnsSettings() }
        findViewById<Button>(R.id.btnAutoLockTime).setOnClickListener { pickAutoLockTime() }

        val tvBrowsers = findViewById<TextView>(R.id.tvAllowedBrowsers)
        val btnBrowsers = findViewById<Button>(R.id.btnToggleBrowsers)
        btnBrowsers.setOnClickListener {
            val show = tvBrowsers.visibility != View.VISIBLE
            tvBrowsers.visibility = if (show) View.VISIBLE else View.GONE
            btnBrowsers.text = if (show) "Hide allowed browsers"
            else "Show the 10 allowed browsers"
            if (show) tvBrowsers.text = allowedBrowsersText()
        }

        // Keyword list management.
        val etKeyword = findViewById<EditText>(R.id.etKeyword)
        findViewById<Button>(R.id.btnAddKeyword).setOnClickListener {
            val kw = etKeyword.text.toString().trim().lowercase()
            if (kw.isNotEmpty()) {
                val set = Prefs.keywords(this)
                set.add(kw)
                Prefs.setKeywords(this, set)
                etKeyword.text.clear()
                toast("Keyword added")
                refresh()
            }
        }
        findViewById<Button>(R.id.btnClearKeywords).setOnClickListener {
            val clear = {
                Prefs.setKeywords(this, emptySet())
                toast("All keywords cleared")
                refresh()
            }
            if (Prefs.hasPin(this)) {
                showPinDialog(
                    "Clear all keywords?",
                    "Enter your PIN to remove every keyword."
                ) { clear() }
            } else {
                confirmDialog(
                    "Clear all keywords?",
                    "Every keyword in your list will be removed."
                ) { clear() }
            }
        }
    }

    private fun allowedBrowsersText(): String {
        val lines = Prefs.ALLOWED_BROWSERS.entries.map { (pkg, name) ->
            val installed = try {
                packageManager.getApplicationInfo(pkg, 0)
                true
            } catch (e: Exception) {
                false
            }
            "- $name" + if (installed) "  (installed)" else ""
        }
        return "Only these browsers may open websites while Unsupported " +
            "Browser Block is on:\n" + lines.joinToString("\n")
    }

    private fun openPrivateDnsSettings() {
        Prefs.grantSetupGrace(this)
        toast("Choose Private DNS, then enter: dns-family.adguard.com")
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                startActivity(Intent("android.settings.PRIVATE_DNS_SETTINGS"))
                return
            } catch (e: Exception) {
                // Fall through to wireless settings.
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        } catch (e: Exception) {
            toast("Could not open network settings on this phone.")
        }
    }

    private fun dnsStatusText(): String {
        if (Build.VERSION.SDK_INT < 28) {
            return "Private DNS status needs Android 9 or newer. " +
                "Check it in Settings, under Private DNS."
        }
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val props = if (network != null) cm.getLinkProperties(network) else null
            val server = props?.privateDnsServerName
            when {
                server == "dns-family.adguard.com" ->
                    "Private DNS: dns-family.adguard.com (active)"
                !server.isNullOrEmpty() ->
                    "Private DNS is set to $server, not AdGuard Family. " +
                        "Change it to dns-family.adguard.com for adult filtering."
                props != null && props.isPrivateDnsActive ->
                    "Private DNS is active, but the provider name is not visible."
                else ->
                    "Private DNS is not set yet. Use the setup button below."
            }
        } catch (e: Exception) {
            "Private DNS status could not be read on this phone."
        }
    }

    private fun pickAutoLockTime() {
        val pick = {
            val current = Prefs.autoLockMinutes(this)
            TimePickerDialog(
                this,
                { _, hour, minute ->
                    Prefs.setAutoLockMinutes(this, hour * 60 + minute)
                    toast("Auto Lock time set to ${formatTime(hour * 60 + minute)}")
                    refresh()
                },
                current / 60, current % 60, false
            ).show()
        }
        if (Prefs.hasPin(this) && Prefs.autoLockEnabled(this)) {
            showPinDialog(
                "Change Auto Lock time?",
                "Enter your PIN to change the daily Auto Lock time."
            ) { pick() }
        } else {
            pick()
        }
    }

    /** Watch-app checklist for In-App Browser Block. */
    private fun buildWatchApps() {
        val container = findViewById<LinearLayout>(R.id.watchAppsContainer) ?: return
        container.removeAllViews()
        val palette = ThemeColors.palette(this)
        for (app in watchApps) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(8), 0, dp(8))

            val icon = ImageView(this)
            icon.layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            icon.setBackgroundResource(app.circle)
            icon.setPadding(dp(10), dp(10), dp(10), dp(10))
            icon.setImageResource(app.icon)
            row.addView(icon)

            val name = TextView(this)
            val nameParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            nameParams.leftMargin = dp(12)
            name.layoutParams = nameParams
            name.text = app.label
            name.textSize = 16f
            name.setTextColor(getColor(R.color.guard_text))
            row.addView(name)

            val sw = Switch(this)
            ThemeColors.applySwitch(sw, palette)
            switchBindings.add(sw to { Prefs.inAppWatchPackages(this).contains(app.pkg) })
            sw.setOnCheckedChangeListener { _, checked ->
                if (suppressListeners) return@setOnCheckedChangeListener
                val apply = { value: Boolean ->
                    val set = Prefs.inAppWatchPackages(this)
                    if (value) set.add(app.pkg) else set.remove(app.pkg)
                    Prefs.setInAppWatchPackages(this, set)
                    refresh()
                }
                if (!checked && Prefs.hasPin(this)) {
                    setSwitch(sw, true)
                    showPinDialog(
                        "Stop watching ${app.label}?",
                        "Enter your PIN to stop watching ${app.label} for in-app links."
                    ) { apply(false) }
                } else {
                    apply(checked)
                }
            }
            row.addView(sw)
            container.addView(row)
        }
    }

    // ------------------------------------------------------------ settings

    private fun setupSettingsTab() {
        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            openAccessibilitySettings()
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.btnDeviceAdmin).setOnClickListener { openDeviceAdmin() }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.btnUsageAccess).setOnClickListener {
            try {
                Prefs.grantSetupGrace(this)
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (e: Exception) {
                toast("Could not open Usage Access settings.")
            }
        }
        findViewById<Button>(R.id.btnAutostart).setOnClickListener { openAutostartSettings() }
        findViewById<Button>(R.id.btnOpenSetupChecklist).setOnClickListener {
            forceShowSetup = true
            selectTab(0)
            val scroll = findViewById<ScrollView>(R.id.tabHome)
            scroll.post { scroll.smoothScrollTo(0, 0) }
            refresh()
        }
        findViewById<Button>(R.id.btnTestBlockSettings).setOnClickListener { openTestBlock() }
        findViewById<Button>(R.id.btnResetProtection).setOnClickListener {
            val reset = {
                Prefs.resetProtectionState(this)
                toast(
                    if (Prefs.dangerLockActive(this)) {
                        "Protection state reset. Danger Lock keeps running: no exit until the timer ends."
                    } else {
                        "Protection state reset. Focus and Schedule are off."
                    }
                )
                refresh()
            }
            if (Prefs.hasPin(this)) {
                showPinDialog(
                    "Reset protection state?",
                    "Enter your PIN. Focus Lock, Block Now and Schedule " +
                        "will turn off. Danger Lock is NOT reset: it has " +
                        "no exit and runs until its timer ends. Your app " +
                        "lists stay saved."
                ) { reset() }
            } else {
                confirmDialog(
                    "Reset protection state?",
                    "Focus Lock, Block Now and Schedule will turn off. " +
                        "Danger Lock is NOT reset: it has no exit and runs " +
                        "until its timer ends. Your app lists stay saved."
                ) { reset() }
            }
        }

        val etPin = findViewById<EditText>(R.id.etPin)
        findViewById<Button>(R.id.btnSetPin).setOnClickListener {
            val newPin = etPin.text.toString()
            if (newPin.length < 4) {
                toast("PIN must be at least 4 digits.")
                return@setOnClickListener
            }
            if (Prefs.hasPin(this)) {
                showPinDialog(
                    "Change PIN?",
                    "Enter your current PIN to set a new one."
                ) {
                    Prefs.setPin(this, newPin)
                    etPin.text.clear()
                    toast("PIN changed")
                    refresh()
                }
            } else {
                Prefs.setPin(this, newPin)
                etPin.text.clear()
                toast("PIN set. Keep it somewhere safe.")
                refresh()
            }
        }

        for (i in ThemeColors.palettes.indices) {
            val id = resources.getIdentifier("themeSwatch$i", "id", packageName)
            if (id == 0) continue
            findViewById<View>(id).setOnClickListener {
                if (Prefs.accentTheme(this) != i) {
                    Prefs.setAccentTheme(this, i)
                    toast("Theme color: ${ThemeColors.palettes[i].name}")
                    recreate()
                }
            }
        }
    }

    private fun applyThemeSwatches() {
        val selected = Prefs.accentTheme(this).coerceIn(0, ThemeColors.palettes.lastIndex)
        for (i in ThemeColors.palettes.indices) {
            val id = resources.getIdentifier("swatchCircle$i", "id", packageName)
            if (id == 0) continue
            findViewById<View>(id).background =
                ThemeColors.swatchDrawable(ThemeColors.palettes[i], i == selected)
        }
        findViewById<TextView>(R.id.tvThemeName).text =
            ThemeColors.palettes[selected].name
    }

    // ------------------------------------------------------- settings intents

    private fun openAccessibilitySettings() {
        Prefs.grantSetupGrace(this)
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            toast("Could not open Accessibility settings.")
        }
    }

    private fun openOverlaySettings() {
        Prefs.grantSetupGrace(this)
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            toast("Could not open overlay settings.")
        }
    }

    private fun openDeviceAdmin() {
        Prefs.grantSetupGrace(this)
        try {
            val admin = ComponentName(this, DeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
            intent.putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Clarity Guard uninstall protection"
            )
            startActivity(intent)
        } catch (e: Exception) {
            toast("Could not open Device Admin settings.")
        }
    }

    private fun openBatterySettings() {
        Prefs.grantSetupGrace(this)
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        } catch (e: Exception) {
            toast("Could not open battery settings.")
        }
    }

    /** OEM autostart settings, with app-settings fallback. */
    private fun openAutostartSettings() {
        Prefs.grantSetupGrace(this)
        val candidates = listOf(
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            ),
            ComponentName(
                "com.oppo.safe",
                "com.oppo.safe.permission.startup.StartupAppListActivity"
            ),
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            ),
            ComponentName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            ),
            ComponentName(
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
            )
        )
        for (component in candidates) {
            try {
                val intent = Intent()
                intent.component = component
                startActivity(intent)
                return
            } catch (e: Exception) {
                // Try the next OEM screen.
            }
        }
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
            toast("Here, set Autostart on and Battery to Unrestricted.")
        } catch (e: Exception) {
            toast("Could not open Settings.")
        }
    }

    // ------------------------------------------------------------- dialogs

    private fun showPinDialog(title: String, message: String, onOk: () -> Unit) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        input.hint = "PIN"
        input.setSingleLine(true)
        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        container.setPadding(dp(20), dp(8), dp(20), 0)
        container.addView(input)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(container)
            .setPositiveButton("Confirm") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    onOk()
                } else {
                    toast("Incorrect PIN. Nothing was changed.")
                    refresh()
                }
            }
            .setNegativeButton("Cancel") { _, _ -> refresh() }
            .setOnCancelListener { refresh() }
            .show()
    }

    private fun confirmDialog(title: String, message: String, onOk: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Confirm") { _, _ -> onOk() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // -------------------------------------------------------------- helpers

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun setSwitch(sw: Switch, value: Boolean) {
        suppressListeners = true
        sw.isChecked = value
        suppressListeners = false
    }

    /** Popular apps quick toggles — only the ones actually installed. */
    private fun buildPopularApps() {
        val container = findViewById<LinearLayout>(R.id.popularAppsContainer) ?: return
        container.removeAllViews()
        val blocked = Prefs.blockedPackages(this)
        val palette = ThemeColors.palette(this)
        var shown = 0
        val seenLabels = HashSet<String>()
        for ((pkg, label) in popularApps) {
            val installed = try {
                packageManager.getApplicationInfo(pkg, 0)
                true
            } catch (e: Exception) {
                false
            }
            if (!installed || seenLabels.contains(label)) continue
            seenLabels.add(label)
            shown++

            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(8), 0, dp(8))

            val icon = ImageView(this)
            icon.layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            try {
                icon.setImageDrawable(packageManager.getApplicationIcon(pkg))
            } catch (e: Exception) {
                icon.setImageResource(R.drawable.ic_shield)
            }
            row.addView(icon)

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            val textsParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            textsParams.leftMargin = dp(12)
            texts.layoutParams = textsParams
            val name = TextView(this)
            name.text = label
            name.textSize = 16f
            name.setTextColor(getColor(R.color.guard_text))
            val pkgText = TextView(this)
            pkgText.text = pkg
            pkgText.textSize = 12f
            pkgText.setTextColor(getColor(R.color.guard_muted))
            texts.addView(name)
            texts.addView(pkgText)
            row.addView(texts)

            val sw = Switch(this)
            ThemeColors.applySwitch(sw, palette)
            suppressListeners = true
            sw.isChecked = blocked.contains(pkg)
            suppressListeners = false
            sw.setOnCheckedChangeListener { _, checked ->
                if (suppressListeners) return@setOnCheckedChangeListener
                val set = Prefs.blockedPackages(this)
                if (checked) set.add(pkg) else set.remove(pkg)
                Prefs.setBlockedPackages(this, set)
                toast(if (checked) "$label blocked" else "$label unblocked")
                refresh()
            }
            row.addView(sw)
            container.addView(row)
        }
        if (shown == 0) {
            val empty = TextView(this)
            empty.text = "None of the popular apps are installed on this phone."
            empty.textSize = 13f
            empty.setTextColor(getColor(R.color.guard_muted))
            container.addView(empty)
        }
    }

    private fun accessibilityOn(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val services = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return services.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun deviceAdminOn(): Boolean {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, DeviceAdminReceiver::class.java))
    }

    private fun batteryExempt(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(
            packageManager.getApplicationInfo(pkg, 0)
        ).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun formatTime(minutes: Int): String {
        val hour24 = (minutes / 60) % 24
        val minute = minutes % 60
        val amPm = if (hour24 < 12) "AM" else "PM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.US, "%02d:%02d %s", hour12, minute, amPm)
    }

    private fun ageText(timestamp: Long): String {
        if (timestamp == 0L) return "never"
        val ageSec = ((System.currentTimeMillis() - timestamp) / 1000L).coerceAtLeast(0)
        return when {
            ageSec < 5 -> "just now"
            ageSec < 120 -> "$ageSec seconds ago"
            ageSec < 7200 -> "${ageSec / 60} minutes ago"
            else -> "${ageSec / 3600} hours ago"
        }
    }

    private fun setupCompleteCount(): Int {
        var count = 0
        if (accessibilityOn()) count++
        if (Settings.canDrawOverlays(this)) count++
        if (deviceAdminOn()) count++
        if (batteryExempt()) count++
        if (Prefs.hasPin(this)) count++
        return count
    }

    private fun setChip(id: Int, on: Boolean, onText: String = "On", offText: String = "Off") {
        val chip = findViewById<TextView>(id) ?: return
        chip.text = if (on) onText else offText
        chip.setBackgroundResource(if (on) R.drawable.bg_status_on else R.drawable.bg_status_off)
        chip.setTextColor(
            if (on) Color.parseColor("#0E7A4F") else getColor(R.color.guard_red)
        )
    }

    private fun powerStatusText(): String {
        if (!Prefs.powerOffBlock(this)) return "Power Off Block is off."
        val nowText = if (Prefs.powerOffBlockActive(this)) {
            "Blocking is active right now."
        } else {
            "Blocking is not active right now."
        }
        return if (Prefs.powerScheduleEnabled(this)) {
            "Power Off Block follows the schedule " +
                "${formatTime(Prefs.scheduleStartMinutes(this))} to " +
                "${formatTime(Prefs.scheduleEndMinutes(this))}.\n$nowText" +
                if (Prefs.focusActive(this)) " (Focus Lock is running.)" else ""
        } else {
            "Power Off Block is always on.\n$nowText"
        }
    }

    // -------------------------------------------------------------- refresh

    private fun refresh() {
        try {
            refreshInternal()
        } catch (e: Exception) {
            Prefs.recordError(this, "mainRefresh", e)
        }
    }

    private fun refreshInternal() {
        val blocked = Prefs.blockedPackages(this)
        val protection = Prefs.isProtectionEnabled(this)
        val accOn = accessibilityOn()
        val focusLeft = ((Prefs.focusEnd(this) - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0)

        // Sync every bound switch from Prefs without firing listeners.
        suppressListeners = true
        for ((sw, getter) in switchBindings) {
            try {
                sw.isChecked = getter()
            } catch (e: Exception) {
                // A stale binding must never crash refresh.
            }
        }
        suppressListeners = false

        // Hero live pill.
        findViewById<TextView>(R.id.tvLiveStatus).text = when {
            protection && accOn ->
                "LIVE - Protection on - ${blocked.size} apps blocked"
            protection ->
                "Protection on, Accessibility off - ${blocked.size} apps blocked"
            else -> "Protection off - ${blocked.size} apps blocked"
        }
        findViewById<View>(R.id.liveDot).backgroundTintList = ColorStateList.valueOf(
            when {
                protection && accOn -> Color.parseColor("#1DB954")
                protection -> Color.parseColor("#FFB300")
                else -> Color.parseColor("#E53935")
            }
        )

        // Setup checklist.
        val setupCount = setupCompleteCount()
        val showSetup = forceShowSetup || !Prefs.setupChecklistDone(this)
        findViewById<View>(R.id.cardSetupChecklist).visibility =
            if (showSetup) View.VISIBLE else View.GONE
        if (showSetup) {
            findViewById<ProgressBar>(R.id.progressSetup).progress = setupCount
            findViewById<TextView>(R.id.tvSetupProgress).text =
                "$setupCount of 5 complete"
            setChip(R.id.chipSetupAccessibility, accOn, "Done", "To do")
            setChip(R.id.chipSetupOverlay, Settings.canDrawOverlays(this), "Done", "To do")
            setChip(R.id.chipSetupDeviceAdmin, deviceAdminOn(), "Done", "To do")
            setChip(R.id.chipSetupBattery, batteryExempt(), "Done", "To do")
            setChip(R.id.chipSetupPin, Prefs.hasPin(this), "Done", "To do")
            findViewById<Button>(R.id.btnDismissSetup).text =
                if (setupCount >= 5) "Finish setup" else "Dismiss for now"
        }

        // Accessibility banner.
        findViewById<View>(R.id.bannerAccessibility).visibility =
            if (accOn) View.GONE else View.VISIBLE

        // Status card.
        fun mark(on: Boolean) = if (on) "On" else "Off"
        findViewById<TextView>(R.id.tvStatus).text = buildString {
            appendLine("Your browsing is safer now")
            appendLine("Accessibility: " + mark(accOn))
            appendLine("Display over apps: " + mark(Settings.canDrawOverlays(this@MainActivity)))
            appendLine("Device Admin: " + mark(deviceAdminOn()))
            appendLine("Battery exemption: " + mark(batteryExempt()))
            appendLine("Usage Access: " + mark(UsageStatsHelper.hasUsageAccess(this@MainActivity)))
            appendLine("Protection: " + mark(protection))
            appendLine(
                "Device Owner: " +
                    if (Prefs.isDeviceOwner(this@MainActivity)) "On" else "Off (optional)"
            )
            if (Prefs.focusActive(this@MainActivity)) {
                appendLine("Focus Lock: $focusLeft minutes left")
            }
        }.trimEnd()

        // Dashboard stats (exactly what they measure, nothing invented).
        findViewById<TextView>(R.id.tvStatBlocksToday).text =
            Prefs.blocksToday(this).toString()
        findViewById<TextView>(R.id.tvStatBlocksWeek).text =
            Prefs.blocksThisWeek(this).toString()
        findViewById<TextView>(R.id.tvStatFocusSessions).text =
            Prefs.focusSessions(this).toString()
        findViewById<TextView>(R.id.tvStatFocusMinutes).text =
            Prefs.focusTotalMinutes(this).toString()

        // Feature card subtitles.
        findViewById<TextView>(R.id.tvOneTimeSub).text =
            "${blocked.size} apps blocked now"
        findViewById<TextView>(R.id.tvScheduleSub).text =
            if (Prefs.scheduleEnabled(this)) {
                "${formatTime(Prefs.scheduleStartMinutes(this))} to " +
                    formatTime(Prefs.scheduleEndMinutes(this))
            } else {
                "Block by time of day"
            }
        findViewById<TextView>(R.id.tvScreenTimeSub).text =
            "${Prefs.screenLimits(this).size} daily limits set"
        findViewById<TextView>(R.id.tvFocusSub).text =
            if (Prefs.focusActive(this)) "$focusLeft minutes left"
            else "Deep focus session"

        // Diagnostics summary (Home).
        val lastBlock = Prefs.lastBlockText(this)
        findViewById<TextView>(R.id.tvDiagnosticsSummary).text = buildString {
            val hbAgeSec = (System.currentTimeMillis() - Prefs.heartbeatAt(this@MainActivity)) / 1000
            val evAgeSec = (System.currentTimeMillis() - Prefs.lastEventAt(this@MainActivity)) / 1000
            val serviceAlive = Prefs.heartbeatAt(this@MainActivity) > 0 && hbAgeSec < 120
            appendLine(
                when {
                    !accOn -> "Protection is NOT ACTIVE: Accessibility is OFF. Tap the red banner to fix."
                    !protection -> "Protection is NOT ACTIVE: Protection switch is OFF."
                    !serviceAlive -> "Protection is NOT ACTIVE: Accessibility is on but the service is not responding (ColorOS may have killed it). Turn Accessibility off and on again, allow background running + Autostart."
                    blocked.isEmpty() && !Prefs.dangerLockActive(this@MainActivity) ->
                        "Protection service is ACTIVE, but no apps are in App Block. Add apps or use Test Lock."
                    else -> "Protection is ACTIVE on this device."
                }
            )
            appendLine("Accessibility: " + if (accOn) "ON" else "OFF")
            appendLine("Service heartbeat: " + ageText(Prefs.heartbeatAt(this@MainActivity)))
            appendLine(
                "Last app seen by service: " +
                    (Prefs.lastEventPkg(this@MainActivity).ifEmpty { "none yet" }) +
                    if (Prefs.lastEventAt(this@MainActivity) > 0) " (" + evAgeSec + "s ago)" else ""
            )
            appendLine("Home app: " + if (isDefaultHomeApp()) "Clarity Guard Home is default" else "ColorOS/other launcher is default")
            appendLine("Blocked apps: " + blocked.size + " | Schedule apps: " + Prefs.schedulePackages(this@MainActivity).size)
            val testResult = Prefs.testLockResult(this@MainActivity)
            if (testResult.isNotEmpty()) appendLine("Test Lock: " + testResult)
            val attempt = Prefs.lastBlockAttempt(this@MainActivity)
            if (attempt.isNotEmpty()) appendLine("Last block attempt: " + attempt)
            val attempts = Prefs.blockAttemptsText(this@MainActivity)
            if (attempts.isNotEmpty()) appendLine("Block attempts by app: " + attempts)
            appendLine("Protection service last active: " + ageText(Prefs.heartbeatAt(this@MainActivity)))
            appendLine("Blocking now: " + Prefs.blockingReason(this@MainActivity))
            appendLine(dangerDiagnosticsText())
            val crashHome = Prefs.lastCrashText(this@MainActivity)
            if (crashHome.isNotEmpty()) {
                appendLine("Last crash: $crashHome")
            }
            append("Last block: " + if (lastBlock.isEmpty()) "none yet" else lastBlock)
        }
        findViewById<TextView>(R.id.tvReport).text = Prefs.weeklyReport(this)

        // Block tab.
        findViewById<TextView>(R.id.tvBlocklist).text = if (blocked.isEmpty()) {
            "No apps are blocked yet. Choose apps with the button above."
        } else {
            val names = blocked.map { pkg -> appLabel(pkg) to pkg }
                .sortedBy { it.first.lowercase() }
            buildString {
                appendLine("Blocked apps: ${blocked.size}")
                names.forEach { (label, pkg) -> appendLine("- $label  ($pkg)") }
            }.trimEnd()
        }
        findViewById<TextView>(R.id.tvScheduleInfo).text = buildString {
            append(
                "${formatTime(Prefs.scheduleStartMinutes(this@MainActivity))} to " +
                    formatTime(Prefs.scheduleEndMinutes(this@MainActivity))
            )
            append(
                when {
                    !Prefs.scheduleEnabled(this@MainActivity) -> " - schedule is off"
                    Prefs.inScheduleWindow(this@MainActivity) -> " - blocking now"
                    else -> " - not blocking now"
                }
            )
        }
        findViewById<TextView>(R.id.tvFocusStatus).text =
            if (Prefs.focusActive(this)) {
                "Focus Lock is running: $focusLeft minutes left."
            } else {
                "Focus Lock is off. Choose a duration and start."
            }
        findViewById<TextView>(R.id.tvPowerStatus).text = powerStatusText()

        // Danger Lock card.
        val dangerActive = Prefs.dangerLockActive(this)
        val dangerAllowed = Prefs.dangerWhitelist(this).size
        findViewById<TextView>(R.id.tvDangerStatus).text = if (dangerActive) {
            val left = Prefs.dangerLockEnd(this) - System.currentTimeMillis()
            "Danger Lock is active: " + formatDangerRemaining(left) +
                " left. Only selected apps are allowed. " +
                "No exit until the timer ends."
        } else {
            "Danger Lock is off. Choose allowed apps and a duration, then start."
        }
        findViewById<TextView>(R.id.tvDangerAllowedCount).text =
            "Allowed apps: $dangerAllowed selected" +
                if (Prefs.dangerAllowSms(this)) " - SMS allowed"
                else " - SMS not allowed"
        val dangerBadge = findViewById<TextView>(R.id.tvDangerBadge)
        dangerBadge.text = if (dangerActive) "ACTIVE" else "OFF"
        dangerBadge.setBackgroundResource(
            if (dangerActive) R.drawable.bg_status_off else R.drawable.bg_chip
        )
        dangerBadge.setTextColor(
            if (dangerActive) getColor(R.color.guard_red)
            else getColor(R.color.guard_muted)
        )
        findViewById<Button>(R.id.btnOpenDangerLock).visibility =
            if (dangerActive) View.VISIBLE else View.GONE
        val btnStartDanger = findViewById<Button>(R.id.btnStartDangerLock)
        btnStartDanger.text =
            if (dangerActive) "Danger Lock Running - No Exit" else "Start Danger Lock"
        btnStartDanger.isEnabled = !dangerActive
        findViewById<Button>(R.id.btnDangerSelectApps).isEnabled = !dangerActive
        findViewById<EditText>(R.id.etDangerMinutes).isEnabled = !dangerActive
        findViewById<Switch>(R.id.switchDangerAllowSms).isEnabled = !dangerActive
        for (presetId in listOf(
            R.id.btnDangerPreset30, R.id.btnDangerPreset60,
            R.id.btnDangerPreset120, R.id.btnDangerPreset240
        )) {
            findViewById<Button>(presetId).isEnabled = !dangerActive
        }

        // Security tab.
        val domainCount = NumberFormat.getNumberInstance(Locale.US)
            .format(DomainBlocklist.DOMAIN_COUNT)
        findViewById<TextView>(R.id.tvKeywordBlockSub).text =
            "$domainCount adult websites + keyword block" +
                if (DomainBlocklist.isLoaded()) "" else " (list loading)"
        findViewById<TextView>(R.id.tvDnsStatus).text = dnsStatusText()
        findViewById<Button>(R.id.btnAutoLockTime).text =
            "Lock time: ${formatTime(Prefs.autoLockMinutes(this))}"
        val kws = Prefs.keywords(this)
        findViewById<TextView>(R.id.tvKeywords).text =
            if (kws.isEmpty()) "No keywords yet. Add your first keyword above."
            else kws.sorted().joinToString("\n") { "- $it" }

        // Settings tab.
        setChip(R.id.chipPermAccessibility, accOn)
        setChip(R.id.chipPermOverlay, Settings.canDrawOverlays(this))
        setChip(R.id.chipPermDeviceAdmin, deviceAdminOn())
        setChip(R.id.chipPermBattery, batteryExempt())
        setChip(R.id.chipPermUsage, UsageStatsHelper.hasUsageAccess(this))
        findViewById<TextView>(R.id.tvPinStatus).text =
            if (Prefs.hasPin(this)) {
                "A PIN is set. It is required to turn protection or any " +
                    "Security option off, and to change the PIN."
            } else {
                "No PIN is set yet. Without a PIN, protection can be " +
                    "turned off freely. Set one to lock your settings."
            }
        findViewById<Button>(R.id.btnSetPin).text =
            if (Prefs.hasPin(this)) "Change PIN" else "Set PIN"

        // Diagnostics detail (Settings).
        val lastEvent = Prefs.lastEventPkg(this)
        val lastEventAt = Prefs.lastEventAt(this)
        val lastError = Prefs.lastError(this)
        // Diagnostics times in Bangladesh time (Asia/Dhaka).
        findViewById<TextView>(R.id.tvDiagnostics).text = buildString {
            appendLine(
                "Accessibility service last active: " +
                    ageText(Prefs.heartbeatAt(this@MainActivity))
            )
            appendLine("Blocking now: " + Prefs.blockingReason(this@MainActivity))
            appendLine(
                "App Block: ${blocked.size} apps - Schedule: " +
                    "${Prefs.schedulePackages(this@MainActivity).size} apps"
            )
            appendLine(dangerDiagnosticsText())
            appendLine(
                "Last app seen by service: " +
                    if (lastEvent.isEmpty()) "none yet"
                    else "$lastEvent (${ageText(lastEventAt)})"
            )
            if (lastEventAt > 0L) {
                appendLine(
                    "Last event time: " + DhakaTime.clock(lastEventAt) +
                        " (Dhaka)"
                )
            }
            appendLine("Last block: " + if (lastBlock.isEmpty()) "none yet" else lastBlock)
            if (lastError.isNotEmpty()) appendLine("Last error: $lastError")
            val lastCrash = Prefs.lastCrashText(this@MainActivity)
            if (lastCrash.isNotEmpty()) {
                appendLine(
                    "Last crash: $lastCrash (" +
                        ageText(Prefs.lastCrashAt(this@MainActivity)) + ")"
                )
            }
            val settingsDecision = Prefs.lastSettingsDecision(this@MainActivity)
            if (settingsDecision.isNotEmpty()) {
                appendLine(
                    "Last Settings-page decision: $settingsDecision (" +
                        ageText(Prefs.lastSettingsDecisionAt(this@MainActivity)) + ")"
                )
            }
            val shade = Prefs.lastShadeBlock(this@MainActivity)
            if (shade.isNotEmpty()) {
                appendLine(
                    "Shade blocks: " + Prefs.shadeBlockCount(this@MainActivity) +
                        " - last: $shade (" +
                        ageText(Prefs.lastShadeBlockAt(this@MainActivity)) + ")"
                )
            }
            appendLine("Apps found on this phone: " + Prefs.lastAppCount(this@MainActivity))
            appendLine(
                "Adult domain list: $domainCount domains, " +
                    if (DomainBlocklist.isLoaded()) "loaded" else "still loading"
            )
            appendLine(
                "ColorOS setup: Settings, App management, Clarity Guard, " +
                    "Battery usage, Allow background running on; Autostart " +
                    "on; padlock Clarity Guard in Recent apps."
            )
            append(
                "Accessibility: Settings, Additional settings, " +
                    "Accessibility, Installed services, Clarity Guard " +
                    "Protection on."
            )
            if (!accOn) {
                append(
                    "\nIf Accessibility will not turn on: Settings, App " +
                        "management, Clarity Guard, top-right menu, Allow " +
                        "restricted settings, then turn Accessibility on."
                )
            }
        }

        // About.
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
        findViewById<TextView>(R.id.tvAbout).text = buildString {
            appendLine("Clarity Guard" + if (version.isNotEmpty()) " $version" else "")
            appendLine("Stay Focus Your Goal")
            append("Blocks distracting apps, reels, shorts and adult websites you choose.")
        }
    }
}
