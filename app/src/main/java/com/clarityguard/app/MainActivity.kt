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
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvBlocklist: TextView
    private lateinit var tvKeywords: TextView
    private lateinit var tvReport: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvBlocklist = findViewById(R.id.tvBlocklist)
        tvKeywords = findViewById(R.id.tvKeywords)
        tvReport = findViewById(R.id.tvReport)

        val switchProtection = findViewById<Switch>(R.id.switchProtection)
        switchProtection.isChecked = Prefs.isProtectionEnabled(this)
        switchProtection.setOnCheckedChangeListener { _, checked ->
            if (!checked && Prefs.hasPin(this) && Prefs.focusActive(this)) {
                switchProtection.isChecked = true
                toast("Focus Lock চলছে, protection বন্ধ করা যাবে না")
            } else {
                Prefs.setProtectionEnabled(this, checked)
                refresh()
            }
        }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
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

        val etPackage = findViewById<EditText>(R.id.etPackage)
        findViewById<Button>(R.id.btnAddPackage).setOnClickListener {
            val pkg = etPackage.text.toString().trim()
            if (pkg.isNotEmpty()) {
                val set = Prefs.blockedPackages(this)
                set.add(pkg)
                Prefs.setBlockedPackages(this, set)
                etPackage.text.clear()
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

        val switchReels = findViewById<Switch>(R.id.switchReels)
        switchReels.isChecked = Prefs.reelsEnabled(this)
        switchReels.setOnCheckedChangeListener { _, c -> Prefs.setReelsEnabled(this, c) }

        val switchTelegram = findViewById<Switch>(R.id.switchTelegram)
        switchTelegram.isChecked = Prefs.telegramEnabled(this)
        switchTelegram.setOnCheckedChangeListener { _, c -> Prefs.setTelegramEnabled(this, c) }

        val switchSchedule = findViewById<Switch>(R.id.switchSchedule)
        switchSchedule.isChecked = Prefs.scheduleEnabled(this)
        switchSchedule.setOnCheckedChangeListener { _, c -> Prefs.setScheduleEnabled(this, c) }

        val etStart = findViewById<EditText>(R.id.etStartHour)
        val etEnd = findViewById<EditText>(R.id.etEndHour)
        etStart.setText(Prefs.scheduleStart(this).toString())
        etEnd.setText(Prefs.scheduleEnd(this).toString())
        findViewById<Button>(R.id.btnSaveSchedule).setOnClickListener {
            val start = etStart.text.toString().toIntOrNull()?.coerceIn(0, 23) ?: 9
            val end = etEnd.text.toString().toIntOrNull()?.coerceIn(0, 23) ?: 17
            Prefs.setSchedule(this, start, end)
            toast("Schedule সেভ হয়েছে: $start:00 - $end:00")
        }

        val etFocus = findViewById<EditText>(R.id.etFocusMinutes)
        findViewById<Button>(R.id.btnFocus).setOnClickListener {
            val minutes = etFocus.text.toString().toLongOrNull() ?: 0L
            if (minutes > 0) {
                Prefs.setFocusEnd(this, System.currentTimeMillis() + minutes * 60_000L)
                Prefs.setProtectionEnabled(this, true)
                toast("Focus Lock শুরু: $minutes মিনিট")
                refresh()
            }
        }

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
            if (checked && !Prefs.hasPin(this)) {
                switchPowerOff.isChecked = false
                toast("আগে PIN সেট করো")
            } else if (!checked && Prefs.hasPin(this) &&
                !Prefs.verifyPin(this, etPin.text.toString())
            ) {
                switchPowerOff.isChecked = true
                toast("বন্ধ করতে সঠিক PIN দাও")
            } else {
                Prefs.setPowerOffBlock(this, checked)
            }
        }

        findViewById<Button>(R.id.btnReport).setOnClickListener { refresh() }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun accessibilityOn(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val services = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return services.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun refresh() {
        if (!::tvStatus.isInitialized) return
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, DeviceAdminReceiver::class.java)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val focusLeft = ((Prefs.focusEnd(this) - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0)
        tvStatus.text = buildString {
            appendLine("Accessibility: " + if (accessibilityOn()) "ON" else "OFF")
            appendLine("Overlay: " + if (Settings.canDrawOverlays(this@MainActivity)) "ON" else "OFF")
            appendLine("Device Admin: " + if (dpm.isAdminActive(admin)) "ON" else "OFF")
            appendLine(
                "Battery exemption: " +
                    if (pm.isIgnoringBatteryOptimizations(packageName)) "ON" else "OFF"
            )
            appendLine("Protection: " + if (Prefs.isProtectionEnabled(this@MainActivity)) "ON" else "OFF")
            if (Prefs.focusActive(this@MainActivity)) appendLine("Focus Lock: $focusLeft মিনিট বাকি")
        }
        val blocked = Prefs.blockedPackages(this)
        tvBlocklist.text = if (blocked.isEmpty()) "Blocklist খালি"
        else blocked.sorted().joinToString("\n") { "- $it" }
        val kws = Prefs.keywords(this)
        tvKeywords.text = if (kws.isEmpty()) "কোনো keyword নেই"
        else kws.sorted().joinToString("\n") { "- $it" }
        tvReport.text = Prefs.weeklyReport(this)
    }
}
