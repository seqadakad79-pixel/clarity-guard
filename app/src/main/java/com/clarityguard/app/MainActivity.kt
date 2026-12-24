package com.clarityguard.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLiveStatus: TextView
    private lateinit var tvBlocklist: TextView
    private lateinit var tvKeywords: TextView
    private lateinit var tvReport: TextView
    private lateinit var tvPowerStatus: TextView
    private lateinit var tvScheduleInfo: TextView
    private lateinit var tvDiagnostics: TextView
    private lateinit var tvAccessibilityBanner: TextView
    private lateinit var btnFixAccessibility: Button
    private lateinit var switchProtection: Switch
    private lateinit var switchAppProtection: Switch
    private lateinit var switchLockMobile: Switch
    private var suppressListeners = false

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLiveStatus = findViewById(R.id.tvLiveStatus)
        tvBlocklist = findViewById(R.id.tvBlocklist)
        tvKeywords = findViewById(R.id.tvKeywords)
        tvReport = findViewById(R.id.tvReport)
        tvPowerStatus = findViewById(R.id.tvPowerStatus)
        tvScheduleInfo = findViewById(R.id.tvScheduleInfo)
        tvDiagnostics = findViewById(R.id.tvDiagnostics)
        tvAccessibilityBanner = findViewById(R.id.tvAccessibilityBanner)
        btnFixAccessibility = findViewById(R.id.btnFixAccessibility)
        btnFixAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                toast("Accessibility Settings খোলা গেল না")
            }
        }
        findViewById<Button>(R.id.btnTestBlock).setOnClickListener {
            val intent = Intent(this, BlockActivity::class.java)
            intent.putExtra(BlockActivity.EXTRA_REASON, "এটা Test Block — screen ঠিকমতো আসছে।")
            startActivity(intent)
        }

        val scroll = findViewById<ScrollView>(R.id.scrollMain)
        fun scrollToPermissions() {
            val card = findViewById<View>(R.id.cardPermissions)
            scroll.post { scroll.smoothScrollTo(0, card.top) }
        }
        findViewById<View>(R.id.btnSettingsGear).setOnClickListener { scrollToPermissions() }
        findViewById<View>(R.id.btnNavSettings).setOnClickListener { scrollToPermissions() }
        findViewById<View>(R.id.btnNavHome).setOnClickListener {
            scroll.post { scroll.smoothScrollTo(0, 0) }
        }
        findViewById<View>(R.id.btnNavScreenTime).setOnClickListener {
            startActivity(Intent(this, ScreenTimeActivity::class.java))
        }

        // Feature grid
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

        switchProtection = findViewById(R.id.switchProtection)
        switchAppProtection = findViewById(R.id.switchAppProtection)
        switchLockMobile = findViewById(R.id.switchLockMobile)

        fun protectionChanged(checked: Boolean, source: Switch) {
            if (suppressListeners) return
            if (!checked && Prefs.hasPin(this) && Prefs.focusActive(this)) {
                suppressListeners = true
                source.isChecked = true
                suppressListeners = false
                toast("Focus Lock চলছে, protection বন্ধ করা যাবে না")
            } else {
                Prefs.setProtectionEnabled(this, checked)
                refresh()
            }
        }
        switchProtection.setOnCheckedChangeListener { _, checked ->
            protectionChanged(checked, switchProtection)
        }
        switchAppProtection.setOnCheckedChangeListener { _, checked ->
            protectionChanged(checked, switchAppProtection)
        }

        // Security settings toggles
        bindSwitch(R.id.switchKeywordBlock, Prefs.keywordBlockEnabled(this)) {
            Prefs.setKeywordBlockEnabled(this, it)
        }
        bindSwitch(R.id.switchTelegram, Prefs.telegramEnabled(this)) {
            Prefs.setTelegramEnabled(this, it)
        }
        bindSwitch(R.id.switchFbReels, Prefs.fbReelsEnabled(this)) {
            Prefs.setFbReelsEnabled(this, it)
        }
        bindSwitch(R.id.switchIgReels, Prefs.igReelsEnabled(this)) {
            Prefs.setIgReelsEnabled(this, it)
        }
        bindSwitch(R.id.switchYtShorts, Prefs.ytShortsEnabled(this)) {
            Prefs.setYtShortsEnabled(this, it)
        }
        bindSwitch(R.id.switchTiktok, Prefs.tiktokEnabled(this)) {
            Prefs.setTiktokEnabled(this, it)
        }
        switchLockMobile.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            // Lock Mobile = Focus Lock screen (start or PIN-cancel there).
            startActivity(Intent(this, FocusLockActivity::class.java))
            suppressListeners = true
            switchLockMobile.isChecked = Prefs.focusActive(this)
            suppressListeners = false
        }

        // Permissions
        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
        findViewById<Button>(R.id.btnDeviceAdmin).setOnClickListener {
            val admin = ComponentName(this, DeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
            intent.putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Clarity Guard uninstall protection"
            )
            startActivity(intent)
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        }
        findViewById<Button>(R.id.btnUsageAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.btnAutostart).setOnClickListener { openAutostartSettings() }
        Prefs.scheduleWatchdog(this)
        Prefs.rearmFocusAlarm(this)

        // App blocker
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
                toast("$pkg ব্লকলিস্টে যোগ হলো")
                refresh()
            }
        }
        findViewById<Button>(R.id.btnClearPackages).setOnClickListener {
            val pin = findViewById<EditText>(R.id.etPin).text.toString()
            if (Prefs.verifyPin(this, pin)) {
                Prefs.setBlockedPackages(this, emptySet())
                refresh()
            } else {
                toast("ভুল PIN")
            }
        }
        buildPopularApps()

        // Keywords
        val etKeyword = findViewById<EditText>(R.id.etKeyword)
        findViewById<Button>(R.id.btnAddKeyword).setOnClickListener {
            val kw = etKeyword.text.toString().trim().lowercase()
            if (kw.isNotEmpty()) {
                val set = Prefs.keywords(this)
                set.add(kw)
                Prefs.setKeywords(this, set)
                etKeyword.text.clear()
                refresh()
            }
        }

        // Schedule
        findViewById<Button>(R.id.btnOpenSchedule).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }
        findViewById<Button>(R.id.btnOpenSchedulePower).setOnClickListener {
            startActivity(Intent(this, ScheduleActivity::class.java))
        }

        // Focus lock
        val switchHide = findViewById<Switch>(R.id.switchHideInFocus)
        switchHide.isChecked = Prefs.hideInFocus(this)
        switchHide.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (!checked && Prefs.hasPin(this) &&
                !Prefs.verifyPin(this, findViewById<EditText>(R.id.etPin).text.toString())
            ) {
                suppressListeners = true
                switchHide.isChecked = true
                suppressListeners = false
                toast("Hide বন্ধ করতে সঠিক PIN দাও (নিচে PIN লিখো)")
            } else {
                Prefs.setHideInFocus(this, checked)
            }
        }
        val switchDoHide = findViewById<Switch>(R.id.switchDeviceOwnerHide)
        switchDoHide.isChecked = Prefs.deviceOwnerTrueHide(this)
        switchDoHide.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (checked && !Prefs.isDeviceOwner(this)) {
                suppressListeners = true
                switchDoHide.isChecked = false
                suppressListeners = false
                toast("এই ফোনে Clarity Guard Device Owner নয়")
            } else if (checked && (!Prefs.hasPin(this) ||
                    !Prefs.verifyPin(
                        this, findViewById<EditText>(R.id.etPin).text.toString()
                    ))
            ) {
                suppressListeners = true
                switchDoHide.isChecked = false
                suppressListeners = false
                toast("চালু করতে আগে PIN সেট করে নিচে PIN লিখো")
            } else {
                Prefs.setDeviceOwnerTrueHide(this, checked)
            }
        }
        val etFocus = findViewById<EditText>(R.id.etFocusMinutes)
        findViewById<Button>(R.id.btnFocus).setOnClickListener {
            val minutes = etFocus.text.toString().toLongOrNull() ?: 0L
            if (minutes > 0) {
                Prefs.setFocusEnd(this, System.currentTimeMillis() + minutes * 60_000L)
                Prefs.setProtectionEnabled(this, true)
                toast("Focus Lock শুরু: $minutes মিনিট")
                startActivity(Intent(this, FocusLockActivity::class.java))
            } else {
                startActivity(Intent(this, FocusLockActivity::class.java))
            }
        }

        // PIN + power off
        val etPin = findViewById<EditText>(R.id.etPin)
        findViewById<Button>(R.id.btnSetPin).setOnClickListener {
            val pin = etPin.text.toString()
            if (pin.length >= 4) {
                Prefs.setPin(this, pin)
                etPin.text.clear()
                toast("PIN সেট হয়েছে")
            } else {
                toast("PIN কমপক্ষে 4 digit")
            }
        }

        val switchPowerOff = findViewById<Switch>(R.id.switchPowerOff)
        switchPowerOff.isChecked = Prefs.powerOffBlock(this)
        switchPowerOff.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (checked && !Prefs.hasPin(this)) {
                suppressListeners = true
                switchPowerOff.isChecked = false
                suppressListeners = false
                toast("আগে PIN সেট করো")
            } else if (!checked && Prefs.hasPin(this) &&
                !Prefs.verifyPin(this, etPin.text.toString())
            ) {
                suppressListeners = true
                switchPowerOff.isChecked = true
                suppressListeners = false
                toast("বন্ধ করতে সঠিক PIN দাও")
            } else {
                Prefs.setPowerOffBlock(this, checked)
                refresh()
            }
        }

        val switchPowerSchedule = findViewById<Switch>(R.id.switchPowerSchedule)
        switchPowerSchedule.isChecked = Prefs.powerScheduleEnabled(this)
        switchPowerSchedule.setOnCheckedChangeListener { _, checked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            val pinOk = !Prefs.hasPin(this) || !Prefs.powerOffBlock(this) ||
                Prefs.verifyPin(this, etPin.text.toString())
            if (!pinOk) {
                suppressListeners = true
                switchPowerSchedule.isChecked = !checked
                suppressListeners = false
                toast("Schedule বদলাতে সঠিক PIN দাও")
            } else {
                Prefs.setPowerScheduleEnabled(this, checked)
                refresh()
            }
        }

        findViewById<Button>(R.id.btnReport).setOnClickListener { refresh() }
        findViewById<Button>(R.id.btnOpenScreenTime).setOnClickListener {
            startActivity(Intent(this, ScreenTimeActivity::class.java))
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        Prefs.applyLauncherVisibility(this)
        buildPopularApps()
        refresh()
    }

    /** OEM autostart settings, with app-settings fallback. */
    private fun openAutostartSettings() {
        val candidates = listOf(
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            ),
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            ),
            ComponentName(
                "com.oppo.safe",
                "com.oppo.safe.permission.startup.StartupAppListActivity"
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
            toast("এখানে Autostart / Battery: Unrestricted করে দাও")
        } catch (e: Exception) {
            toast("Settings খোলা গেল না")
        }
    }

    private fun bindSwitch(id: Int, initial: Boolean, onChange: (Boolean) -> Unit) {
        val sw = findViewById<Switch>(id)
        sw.isChecked = initial
        sw.setOnCheckedChangeListener { _, checked -> onChange(checked) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Popular apps quick toggles — only the ones actually installed. */
    private fun buildPopularApps() {
        val container = findViewById<LinearLayout>(R.id.popularAppsContainer) ?: return
        container.removeAllViews()
        val blocked = Prefs.blockedPackages(this)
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
            sw.isChecked = blocked.contains(pkg)
            sw.setOnCheckedChangeListener { _, checked ->
                val set = Prefs.blockedPackages(this)
                if (checked) set.add(pkg) else set.remove(pkg)
                Prefs.setBlockedPackages(this, set)
                toast(if (checked) "$label ব্লক হলো" else "$label ব্লক উঠল")
                refresh()
            }
            row.addView(sw)
            container.addView(row)
        }
        if (shown == 0) {
            val empty = TextView(this)
            empty.text = "জনপ্রিয় app-গুলোর কোনোটাই এই ফোনে নেই।"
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

    private fun powerStatusText(): String {
        if (!Prefs.powerOffBlock(this)) return "Power Off ব্লক: বন্ধ"
        val activeNow = Prefs.powerOffBlockActive(this)
        val nowText = if (activeNow) "এখন ব্লক সক্রিয় " else "এখন ব্লক সক্রিয় নয়"
        return if (Prefs.powerScheduleEnabled(this)) {
            "Power Off ব্লক: schedule ${formatTime(Prefs.scheduleStartMinutes(this))} - " +
                "${formatTime(Prefs.scheduleEndMinutes(this))}\n$nowText" +
                if (Prefs.focusActive(this)) " (Focus Lock চলছে)" else ""
        } else {
            "Power Off ব্লক: সব সময় চালু\n$nowText"
        }
    }

    private fun refresh() {
        if (!::tvStatus.isInitialized) return
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, DeviceAdminReceiver::class.java)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val focusLeft = ((Prefs.focusEnd(this) - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0)
        val blocked = Prefs.blockedPackages(this)
        val protection = Prefs.isProtectionEnabled(this)

        tvLiveStatus.text = if (protection && accessibilityOn()) {
            "সুরক্ষা LIVE • ${blocked.size}টি app ব্লক করা"
        } else if (protection) {
            "সুরক্ষা চালু, Accessibility বন্ধ • ${blocked.size}টি app ব্লক করা"
        } else {
            "সুরক্ষা বন্ধ • ${blocked.size}টি app ব্লক করা"
        }

        fun mark(on: Boolean) = if (on) "চালু" else "বন্ধ"
        tvStatus.text = buildString {
            appendLine("আপনার ব্রাউজিং এখন আরও নিরাপদ")
            appendLine("Accessibility: " + mark(accessibilityOn()))
            appendLine("Overlay: " + mark(Settings.canDrawOverlays(this@MainActivity)))
            appendLine("Device Admin: " + mark(dpm.isAdminActive(admin)))
            appendLine(
                "Battery exemption: " +
                    mark(pm.isIgnoringBatteryOptimizations(packageName))
            )
            appendLine("Usage Access: " + mark(UsageStatsHelper.hasUsageAccess(this@MainActivity)))
            appendLine("Protection: " + mark(protection))
            appendLine(
                "Device Owner: " +
                    if (Prefs.isDeviceOwner(this@MainActivity)) "ON" else "OFF (optional)"
            )
            if (Prefs.focusActive(this@MainActivity)) {
                appendLine("Focus Lock: $focusLeft মিনিট বাকি")
            }
        }.trimEnd()

        suppressListeners = true
        switchProtection.isChecked = protection
        switchAppProtection.isChecked = protection
        switchLockMobile.isChecked = Prefs.focusActive(this)
        suppressListeners = false

        tvBlocklist.text = if (blocked.isEmpty()) {
            "এখনো কোনো app ব্লক করা নেই। উপরের বোতাম থেকে বেছে নাও।"
        } else {
            val names = blocked.map { pkg -> appLabel(pkg) to pkg }
                .sortedBy { it.first.lowercase() }
            buildString {
                appendLine("ব্লক করা app: ${blocked.size}টি")
                names.forEach { (label, pkg) -> appendLine("• $label  ($pkg)") }
            }.trimEnd()
        }
        val kws = Prefs.keywords(this)
        tvKeywords.text = if (kws.isEmpty()) "কোনো keyword নেই"
        else kws.sorted().joinToString("\n") { "- $it" }
        tvScheduleInfo.text = buildString {
            appendLine(
                "Start: ${formatTime(Prefs.scheduleStartMinutes(this@MainActivity))}" +
                    "   End: ${formatTime(Prefs.scheduleEndMinutes(this@MainActivity))}"
            )
            append(
                when {
                    !Prefs.scheduleEnabled(this@MainActivity) -> "Schedule বন্ধ আছে"
                    Prefs.inScheduleWindow(this@MainActivity) -> "এখন ব্লক সক্রিয় "
                    else -> "এখন ব্লক সক্রিয় নয়"
                }
            )
        }
        tvPowerStatus.text = powerStatusText()
        tvReport.text = Prefs.weeklyReport(this)

        val accOn = accessibilityOn()
        tvAccessibilityBanner.visibility = if (accOn) View.GONE else View.VISIBLE
        btnFixAccessibility.visibility = if (accOn) View.GONE else View.VISIBLE
        val heartbeat = Prefs.heartbeatAt(this)
        val heartbeatText = when {
            heartbeat == 0L -> "কখনো চলেনি (Accessibility চালু করো)"
            else -> {
                val ageSec = ((System.currentTimeMillis() - heartbeat) / 1000L)
                    .coerceAtLeast(0)
                if (ageSec < 120) "$ageSec সেকেন্ড আগে" else "${ageSec / 60} মিনিট আগে"
            }
        }
        val lastEvent = Prefs.lastEventPkg(this)
        val lastBlock = Prefs.lastBlockText(this)
        val lastError = Prefs.lastError(this)
        tvDiagnostics.text = buildString {
            appendLine("Accessibility service শেষ সক্রিয়: $heartbeatText")
            appendLine("এখন ব্লক সক্রিয়: " + Prefs.blockingReason(this@MainActivity))
            appendLine(
                "App Block: ${blocked.size}টি • Schedule app: " +
                    "${Prefs.schedulePackages(this@MainActivity).size}টি"
            )
            appendLine("Service শেষ দেখেছে: " + if (lastEvent.isEmpty()) "কিছু না" else lastEvent)
            appendLine("শেষ ব্লক: " + if (lastBlock.isEmpty()) "এখনো হয়নি" else lastBlock)
            if (lastError.isNotEmpty()) appendLine("শেষ error: $lastError")
            appendLine(
                "Oppo/ColorOS সেটআপ: Settings > App management > Clarity Guard > " +
                    "Battery usage > Allow background running চালু করো; " +
                    "Autostart management-এ Clarity Guard ON করো; " +
                    "Recent apps-এ Clarity Guard-এ padlock (lock) দিয়ে রাখো।"
            )
            appendLine(
                "Accessibility: Settings > Additional settings > Accessibility > " +
                    "Installed services > Clarity Guard Protection ON " +
                    "(না পেলে Settings-এ 'Accessibility' search করো)।"
            )
            if (!accOn) {
                appendLine(
                    "Accessibility চালু করতে না পারলে: Settings > App management > " +
                        "Clarity Guard > উপরের ⋮ > Allow restricted settings, " +
                        "তারপর Accessibility থেকে চালু করো।"
                )
            }
        }.trimEnd()
    }
}
