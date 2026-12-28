package com.clarityguard.app

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Setup screen (v2.0, Danger-only): permission checklist, allowed
 * apps, duration, PIN, Start Danger. English, professional,
 * ColorOS-like cards. While Danger runs this screen never opens -
 * it redirects to the Danger home (total lockdown).
 */
class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private var durationMinutes = 60L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (redirectIfDanger()) return
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 36, 44, 44)
        }
        setContentView(ScrollView(this).apply { addView(root) })
        build()
    }

    override fun onResume() {
        super.onResume()
        if (redirectIfDanger()) return
        if (::root.isInitialized) build()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        Widgets.onResult(this, requestCode, resultCode, data,
            Widgets.host(this)) { if (::root.isInitialized) build() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Prefs.dangerActive(this)) {
            redirectIfDanger()
            return
        }
        // Danger OFF: Back exits the app normally. If Clarity is the
        // default Home app, finishing would land back on our own
        // setup (Home route) - the "cannot exit, keeps returning"
        // loop Sakib reported. Go to the other (ColorOS) launcher.
        if (Util.isDefaultHome(this)) {
            try {
                val home = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                for (ri in packageManager.queryIntentActivities(home, 0)) {
                    val pkg = ri.activityInfo?.packageName ?: continue
                    if (pkg != packageName) {
                        startActivity(
                            Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_HOME)
                                .setPackage(pkg)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                        finish()
                        return
                    }
                }
            } catch (e: Exception) {
            }
            moveTaskToBack(true)
            return
        }
        finish()
    }

    private fun redirectIfDanger(): Boolean {
        if (!Prefs.dangerActive(this)) return false
        startActivity(
            Intent(this, DangerHomeActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
        finish()
        return true
    }

    // ---- small UI helpers ----
    private fun label(
        s: String, size: Float = 15f, bold: Boolean = false,
        color: Int = Color.parseColor("#17202B")
    ): TextView = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, 6, 0, 6)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(36, 28, 36, 28)
        background = GradientDrawable().apply {
            cornerRadius = 44f
            setColor(Color.WHITE)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 14, 0, 14) }
    }

    private fun button(s: String, primary: Boolean = false,
                       action: () -> Unit): Button =
        Button(this).apply {
            text = s
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) Color.WHITE
                         else Color.parseColor("#0B5ED7"))
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(if (primary) Color.parseColor("#0B5ED7")
                         else Color.parseColor("#E8F0FE"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 130
            ).apply { setMargins(0, 10, 0, 10) }
            setOnClickListener { action() }
        }

    private fun checkRow(
        title: String, done: Boolean, hint: String, action: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 14, 0, 14)
            isClickable = true
            setOnClickListener { action() }
        }
        row.addView(label(if (done) "✓" else "○", 20f, bold = true,
            color = if (done) Color.parseColor("#0E7A4F")
                    else Color.parseColor("#B3261E")))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(label(title, 16f, bold = true))
        col.addView(label(hint, 13f, color = Color.parseColor("#5F6B7A")))
        row.addView(col)
        row.addView(label("›", 22f, color = Color.parseColor("#8E8E93")))
        return row
    }

    private fun build() {
        root.removeAllViews()
        root.addView(label("Clarity Guard", 30f, bold = true))
        root.addView(label("Created by Ruhan  •  Version 2.3.1", 12f, color = Color.parseColor("#5F6B7A")))
        root.addView(label(
            "Danger Lock - Stay Focus Your Goal", 15f,
            color = Color.parseColor("#5F6B7A")
        ))
        root.addView(label(diagnosticsLine(), 12f,
            color = Color.parseColor("#5F6B7A")))

        // Permissions
        val perm = card()
        perm.addView(label("Setup", 18f, bold = true))
        perm.addView(checkRow(
            "Accessibility service", Util.accessibilityEnabled(this),
            "Required. Enforces Danger Lock."
        ) { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) })
        perm.addView(checkRow(
            "Display over other apps",
            Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this),
            "Required. Covers the screen if a launch is delayed."
        ) {
            openSettings(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        })
        perm.addView(checkRow(
            "Device Admin (optional)", Util.isDeviceAdmin(this),
            "Stops uninstall during Danger Lock."
        ) {
            try {
                startActivity(
                    Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(
                            DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                            ComponentName(this, DeviceAdminReceiver::class.java)
                        )
                        .putExtra(
                            DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                            "Protects Clarity Guard during Danger Lock."
                        )
                )
            } catch (e: Exception) {
                toast("Could not open Device Admin settings.")
            }
        })
        perm.addView(checkRow(
            "Home app", Util.isDefaultHome(this),
            "Strongly recommended. Home then opens Danger, not ColorOS."
        ) { openHomeSettings() })
        perm.addView(checkRow(
            "Battery / autostart", false,
            "ColorOS: allow autostart + no battery restriction, so " +
                "Danger resumes fast after restart."
        ) {
            openSettings(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            toast("Battery: Unrestricted. Autostart: Allow.")
        })
        root.addView(perm)

        // Allowed apps + duration + options
        val danger = card()
        danger.addView(label("Danger Lock", 18f, bold = true))
        val allowed = Prefs.whitelist(this).size
        danger.addView(label(
            "$allowed allowed app(s) selected. Only these plus Phone, " +
                "emergency and keyboard will work.", 14f,
            color = Color.parseColor("#5F6B7A")
        ))
        danger.addView(button("Select allowed apps") {
            startActivity(Intent(this, PickerActivity::class.java))
        })
        danger.addView(label("Duration", 16f, bold = true))
        val presets = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for ((text, mins) in listOf(
            "1m" to 1L, "30m" to 30L, "1h" to 60L, "24h" to 1440L
        )) {
            presets.addView(Button(this).apply {
                this.text = text
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(0, 120, 1f)
                    .apply { setMargins(6, 6, 6, 6) }
                setOnClickListener {
                    durationMinutes = mins
                    build()
                }
                background = GradientDrawable().apply {
                    cornerRadius = 36f
                    setColor(
                        if (durationMinutes == mins)
                            Color.parseColor("#0B5ED7")
                        else Color.parseColor("#E8F0FE")
                    )
                }
                setTextColor(
                    if (durationMinutes == mins) Color.WHITE
                    else Color.parseColor("#0B5ED7")
                )
            })
        }
        danger.addView(presets)
        val etMinutes = EditText(this).apply {
            hint = "Or type minutes - max 1440 (24 hours)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(durationMinutes.toString())
        }
        danger.addView(etMinutes)
        danger.addView(switchRow(
            "Allow SMS app", Prefs.allowSms(this)
        ) { Prefs.setAllowSms(this, it) })
        // v2.1: Pin toggle REMOVED - screen pinning blocked allowed
        // apps from opening. Enforcement + Home app is the lock.
        danger.addView(button("Add widget to Danger screen") {
            Widgets.startPick(this, Widgets.host(this))
        })
        danger.addView(label(
            Prefs.widgetIds(this).size.toString() +
                " widget(s) on Danger page 2. Long-press a widget " +
                "there to remove it.", 13f,
            color = Color.parseColor("#5F6B7A")
        ))
        danger.addView(button(
            "Notification access (optional)"
        ) {
            try {
                startActivity(Intent(
                    "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                toast("Allow Clarity Guard to show notifications " +
                    "on the Danger screen. Calls/SMS always come through.")
            } catch (e: Exception) {
                toast("Settings > Notifications > Notification access")
            }
        })
        danger.addView(button(
            if (Prefs.hasPin(this)) "Change PIN" else "Set PIN"
        ) { pinDialog(setNew = true) })
        danger.addView(button("Start Danger Lock", primary = true) {
            val mins = etMinutes.text.toString().toLongOrNull()
                ?: durationMinutes
            if (mins > 1440L) {
                toast("Maximum is 1440 minutes (24 hours).")
                etMinutes.setText("1440")
            }
            startFlow(mins.coerceIn(1L, 1440L))
        })
        root.addView(danger)

        // Daily App Time (v2.3.1, OPTIONAL, off by default)
        val daily = card()
        daily.addView(label("Daily App Time (optional)", 18f, bold = true))
        daily.addView(switchRow(
            "Daily app time limit", Prefs.dailyEnabled(this)
        ) {
            Prefs.setDailyEnabled(this, it)
            build()
        })
        if (Prefs.dailyEnabled(this)) {
            daily.addView(label(
                "Set a daily use limit per app. Counting starts " +
                    "when this is ON. At the limit the app is " +
                    "blocked until midnight. Other apps stay open.",
                13f, color = Color.parseColor("#5F6B7A")
            ))
            val dailyApps = Prefs.whitelist(this)
                .filter { it != packageName }
                .map { it to Util.appLabel(this, it) }
                .sortedBy { it.second.lowercase() }
            if (dailyApps.isEmpty()) {
                daily.addView(label(
                    "Select allowed apps first, then set a limit " +
                        "for each app here.", 14f,
                    color = Color.parseColor("#5F6B7A")
                ))
                daily.addView(button("Select allowed apps") {
                    startActivity(Intent(this, PickerActivity::class.java))
                })
            }
            for ((pkg, appLabel) in dailyApps) {
                val limit = Prefs.dailyLimitMinutes(this, pkg)
                val usedMin = Prefs.dailyUsedSeconds(this, pkg) / 60L
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 10, 0, 10)
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(label(appLabel, 15f, bold = true))
                col.addView(label(
                    if (limit > 0)
                        "Used today: ${usedMin}m / ${limit}m"
                    else "No daily limit",
                    13f, color = Color.parseColor("#5F6B7A")
                ))
                row.addView(col)
                row.addView(Button(this).apply {
                    text = if (limit > 0) "Change" else "Set limit"
                    isAllCaps = false
                    setOnClickListener {
                        dailyLimitDialog(pkg, appLabel)
                    }
                })
                daily.addView(row)
            }
        }
        root.addView(daily)
        root.addView(label(
            "No exit until the timer ends - not even with the PIN. " +
                "If the phone turns off, Danger resumes after restart; " +
                "off-time counts.", 13f,
            color = Color.parseColor("#5F6B7A")
        ))
    }

    private fun dailyLimitDialog(pkg: String, appLabel: String) {
        val current = Prefs.dailyLimitMinutes(this, pkg)
        val input = EditText(this).apply {
            hint = "Minutes per day (1-1440)"
            inputType = InputType.TYPE_CLASS_NUMBER
            if (current > 0) setText(current.toString())
            setSelection(text.length)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Daily limit: $appLabel")
            .setMessage(
                "How many minutes per day can $appLabel be used? " +
                    "At the limit it is blocked until midnight."
            )
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val mins = input.text.toString().toIntOrNull()
                if (mins == null || mins !in 1..1440) {
                    toast("Enter minutes between 1 and 1440.")
                } else {
                    Prefs.setDailyLimit(this, pkg, mins)
                    toast("$appLabel: ${mins}m per day.")
                    build()
                }
            }
            .setNegativeButton("Cancel", null)
        if (current > 0) {
            builder.setNeutralButton("Remove limit") { _, _ ->
                Prefs.setDailyLimit(this, pkg, 0)
                toast("$appLabel: daily limit removed.")
                build()
            }
        }
        builder.show()
    }

    private fun switchRow(
        title: String, checked: Boolean, onChange: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 10, 0, 10)
        }
        row.addView(label(title, 15f).apply {
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        return row
    }

    private fun diagnosticsLine(): String {
        val acc = if (Util.accessibilityEnabled(this)) "ON" else "OFF"
        val last = Prefs.lastBlocked(this)
        val danger = if (Prefs.dangerActive(this)) "Danger ON"
            else "Danger OFF (service passive)"
        return "Diagnostics: $danger, Accessibility $acc" +
            (if (last.isEmpty()) "" else ", last blocked: $last") +
            ", escape attempts blocked: " + Prefs.escapeCount(this) +
            (if (Prefs.lastError(this).isEmpty()) ""
             else "\nLast error: " + Prefs.lastError(this)) +
            (if (Prefs.trail(this).isEmpty()) ""
             else "\nForeground trail:\n" + Prefs.trail(this))
    }

    private fun startFlow(minutes: Long) {
        if (!Util.accessibilityEnabled(this)) {
            toast("Turn on the Accessibility service first.")
            openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            return
        }
        val battery = Util.batteryPercent(this)
        val batteryWarn = if (battery in 0..24 && !Util.isCharging(this)) {
            "\n\nBattery is low ($battery%). Charge first. If the " +
                "phone turns off, Danger resumes after restart until " +
                "the timer ends."
        } else ""
        val strongWarn = if (!Util.isDefaultHome(this)) {
            "\n\nSTRONGLY RECOMMENDED: set Clarity Guard as Home app. " +
                "Without it Android can briefly flash the old home " +
                "screen (Danger pulls you back, but the flash remains)."
        } else ""
        val builder = AlertDialog.Builder(this)
            .setTitle("Start Danger Lock?")
            .setMessage(
                ("Danger Lock will run for $minutes minute(s), " +
                        "ending " + Util.endsAtFull(
                            System.currentTimeMillis() + minutes * 60_000L
                        ) + ". Only " + Prefs.whitelist(this).size +
                        " selected app(s) plus Phone, emergency and " +
                        "keyboard will work.\n\n" +
                        "There is NO exit until the timer ends."
                ) + batteryWarn + strongWarn
            )
            .setPositiveButton("Start Danger Lock") { _, _ ->
                if (Prefs.hasPin(this)) {
                    pinDialog(setNew = false) { doStart(minutes) }
                } else doStart(minutes)
            }
            .setNegativeButton("Cancel", null)
        if (!Util.isDefaultHome(this)) {
            builder.setNeutralButton("Set Home first") { _, _ ->
                openHomeSettings()
                build()
            }
        }
        builder.show()
    }

    private fun doStart(minutes: Long) {
        // Warning countdown first; lock engages only after 10s.
        startActivity(
            Intent(this, WarningActivity::class.java)
                .putExtra("minutes", minutes)
        )
        finish()
    }

    private fun pinDialog(setNew: Boolean, onOk: () -> Unit = {}) {
        val input = EditText(this).apply {
            hint = if (setNew) "New PIN (4+ digits)" else "Enter PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle(if (setNew) "Set PIN" else "PIN required")
            .setMessage(
                if (setNew) "PIN is required to start Danger Lock. " +
                    "It is never an exit."
                else "Enter your PIN to start Danger Lock."
            )
            .setView(input)
            .setPositiveButton(if (setNew) "Save" else "Start") { _, _ ->
                val pin = input.text.toString()
                if (setNew) {
                    if (pin.length >= 4) {
                        Prefs.setPin(this, pin)
                        toast("PIN saved.")
                        build()
                    } else toast("PIN must be at least 4 digits.")
                } else if (Prefs.verifyPin(this, pin)) {
                    onOk()
                } else toast("Wrong PIN.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSettings(action: String, data: Uri? = null) {
        try {
            val intent = Intent(action)
            if (data != null) intent.data = data
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (ignored: Exception) {
                toast("Open Settings manually.")
            }
        }
    }

    private fun openHomeSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(
                    android.app.role.RoleManager::class.java
                )
                if (rm != null && rm.isRoleAvailable(
                        android.app.role.RoleManager.ROLE_HOME
                    ) && !rm.isRoleHeld(
                        android.app.role.RoleManager.ROLE_HOME
                    )
                ) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        rm.createRequestRoleIntent(
                            android.app.role.RoleManager.ROLE_HOME
                        ), 4711
                    )
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (e: Exception) {
            toast("Settings > App management > Default apps > Home app")
            openSettings(Settings.ACTION_SETTINGS)
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** Allowed-apps picker: device apps, real icons, search, checkboxes. */
class PickerActivity : Activity() {

    private lateinit var listBox: LinearLayout
    private var apps: List<Util.AppInfo> = emptyList()
    private var query = ""
    private var showSystem = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Prefs.dangerActive(this)) {
            startActivity(Intent(this, DangerHomeActivity::class.java))
            finish()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 32, 40, 32)
        }
        root.addView(TextView(this).apply {
            text = "Select allowed apps"
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#17202B"))
        })
        root.addView(TextView(this).apply {
            text = "Only these apps will work during Danger Lock."
            textSize = 13f
            setTextColor(Color.parseColor("#5F6B7A"))
        })
        root.addView(EditText(this).apply {
            hint = "Search apps"
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(
                    s: android.text.Editable?
                ) {
                    query = s?.toString()?.lowercase() ?: ""
                    render()
                }
                override fun beforeTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
                override fun onTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
            })
        })
        val sysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sysRow.addView(TextView(this).apply {
            text = "Show system apps"
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        sysRow.addView(Switch(this).apply {
            setOnCheckedChangeListener { _, v ->
                showSystem = v
                load()
            }
        })
        root.addView(sysRow)
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(listBox)
        })
        root.addView(Button(this).apply {
            text = "Done"
            isAllCaps = false
            setOnClickListener { finish() }
        })
        setContentView(root)
        load()
    }

    private fun load() {
        Thread {
            val loaded = Util.installedApps(this, showSystem)
            runOnUiThread {
                apps = loaded
                render()
            }
        }.start()
    }

    private fun render() {
        if (!::listBox.isInitialized) return
        listBox.removeAllViews()
        val selected = Prefs.whitelist(this).toMutableSet()
        val shown = apps.filter {
            query.isEmpty() || it.label.lowercase().contains(query) ||
                it.pkg.contains(query)
        }
        listBox.addView(TextView(this).apply {
            text = "${shown.size} apps, ${selected.size} selected"
            textSize = 12f
            setTextColor(Color.parseColor("#5F6B7A"))
            setPadding(0, 10, 0, 10)
        })
        for (app in shown) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 12, 0, 12)
            }
            row.addView(ImageView(this).apply {
                if (app.icon != null) setImageDrawable(app.icon)
                else setImageResource(R.drawable.ic_shield)
                layoutParams = LinearLayout.LayoutParams(96, 96)
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = app.label
                textSize = 15f
                setTextColor(Color.parseColor("#17202B"))
            })
            col.addView(TextView(this).apply {
                text = app.pkg
                textSize = 11f
                setTextColor(Color.parseColor("#8E8E93"))
            })
            row.addView(col)
            row.addView(CheckBox(this).apply {
                isChecked = selected.contains(app.pkg)
                setOnCheckedChangeListener { _, checked ->
                    val set = Prefs.whitelist(this@PickerActivity)
                        .toMutableSet()
                    if (checked) set.add(app.pkg) else set.remove(app.pkg)
                    Prefs.setWhitelist(this@PickerActivity, set)
                }
            })
            listBox.addView(row)
        }
    }
}

/**
 * Home launcher entry: Danger screen while Danger runs, setup
 * otherwise. This is what makes Home safe during Danger.
 */
class HomeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        route()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route()
    }

    private fun route() {
        val target = if (Prefs.dangerActive(this)) {
            DangerHomeActivity::class.java
        } else {
            MainActivity::class.java
        }
        startActivity(
            Intent(this, target).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
        finish()
    }
}

/**
 * Pre-lock warning (Sakib: "warning before locking"): full-screen
 * 10-second countdown after Start is confirmed. Cancel stops it;
 * vibration at 3-2-1; Danger engages only when countdown ends.
 */
class WarningActivity : Activity() {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var secondsLeft = 10
    private var minutes = 60L
    private lateinit var tvCount: TextView
    private var cancelled = false

    private val tick = object : Runnable {
        override fun run() {
            if (cancelled) return
            if (secondsLeft <= 3 && secondsLeft >= 1) {
                Util.vibrate(this@WarningActivity, 250L)
            }
            if (secondsLeft <= 0) {
                engage()
                return
            }
            tvCount.text = secondsLeft.toString()
            secondsLeft--
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        minutes = intent.getLongExtra("minutes", 60L)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1A0505"))
            setPadding(56, 56, 56, 56)
        }
        fun t(s: String, size: Float, bold: Boolean = false,
              color: Int = Color.WHITE) = TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 10, 0, 10)
        }
        root.addView(t("WARNING", 20f, bold = true,
            color = Color.parseColor("#FF453A")))
        root.addView(t("Danger Lock starts in", 22f, bold = true))
        tvCount = t("10", 96f, bold = true).apply {
            typeface = android.graphics.Typeface.MONOSPACE
        }
        root.addView(tvCount)
        val allowed = Prefs.whitelist(this).size
        val durationLine =
            "Duration: $minutes minute(s)\nEnds: " +
                Util.endsAtFull(
                    System.currentTimeMillis() + 10_000L +
                        minutes * 60_000L
                ) + "\nNo exit until the timer ends."
        root.addView(t(
            "Allowed: $allowed app(s) + Phone, emergency, keyboard\n" +
                durationLine, 16f,
            color = Color.parseColor("#E8E8EA")
        ))
        root.addView(Button(this).apply {
            text = "Cancel"
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 44f
                setColor(Color.parseColor("#FF453A"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 150
            ).apply { setMargins(0, 36, 0, 0) }
            setOnClickListener { cancel() }
        })
        setContentView(root)
        Util.vibrate(this, 300L)
        handler.post(tick)
    }

    private fun engage() {
        if (cancelled) return
        Prefs.startDanger(this, minutes.coerceIn(1L, 1440L))
        startActivity(Intent(this, DangerHomeActivity::class.java))
        finish()
    }

    private fun cancel() {
        cancelled = true
        handler.removeCallbacks(tick)
        toast("Danger Lock cancelled.")
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = cancel()

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
