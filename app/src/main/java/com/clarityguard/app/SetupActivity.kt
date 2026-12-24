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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.view.GestureDetector
import android.view.MotionEvent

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
            setPadding(36, 28, 36, 36)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#070B1E"),
                    Color.parseColor("#101736"),
                    Color.parseColor("#1B0F33"),
                    Color.parseColor("#05070F")
                )
            )
        }
        setContentView(ScrollView(this).apply { addView(root) })
        build()
        // Update check on open (v2.5); banner appears if newer.
        Updater.checkAsync(this) {
            runOnUiThread { if (::root.isInitialized) build() }
        }
        // Registration (v2.6): first open asks name + phone
        // (skip allowed); register/heartbeat to admin panel.
        if (!Prefs.userAsked(this)) userInfoDialog(firstTime = true)
        AdminApi.registerAsync(this)
        AdminApi.heartbeatAsync(this)
    }

    override fun onResume() {
        super.onResume()
        if (redirectIfDanger()) return
        if (Prefs.consumeAdminUnlockedMsg(this)) {
            toast("Unlocked by admin.")
        }
        // Admin may have approved while setup was closed.
        AdminApi.pollUnlockAsync(this) { unlock ->
            if (unlock && Prefs.dangerActive(this)) {
                Prefs.endDanger(this)
                runOnUiThread {
                    toast("Unlocked by admin.")
                    if (::root.isInitialized) build()
                }
            }
        }
        Updater.resumePending(this)
        Updater.checkAsync(this) {
            runOnUiThread { if (::root.isInitialized) build() }
        }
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
        color: Int = Color.parseColor("#F5F7FF")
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
        elevation = 18f
        background = GradientDrawable().apply {
            cornerRadius = 56f
            setColor(Color.argb(38, 255, 255, 255))
            setStroke(2, Color.argb(70, 255, 255, 255))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 14, 0, 14) }
    }

    // Smart pill button (v2.4): no stock Android button anywhere.
    private fun button(s: String, primary: Boolean = false,
                       action: () -> Unit): View =
        TextView(this).apply {
            text = s
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isClickable = true
            setTextColor(if (primary) Color.WHITE
                         else Color.parseColor("#DCE8FF"))
            background = if (primary) GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = 40f }
            else GradientDrawable().apply {
                cornerRadius = 40f
                setColor(Color.argb(42, 255, 255, 255))
                setStroke(2, Color.argb(60, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 132
            ).apply { setMargins(0, 10, 0, 10) }
            setOnTouchListener { v, e ->
                when (e.action) {
                    android.view.MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.97f).scaleY(0.97f)
                            .setDuration(90L).start()
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(140L).start()
                }
                false
            }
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
        if (hint.isNotEmpty()) col.addView(label(hint, 12f, color = Color.parseColor("#A9B4D0")))
        row.addView(col)
        row.addView(label("›", 22f, color = Color.parseColor("#8E8E93")))
        return row
    }

    private fun build() {
        root.removeAllViews()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 8, 0, 4)
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            layoutParams = LinearLayout.LayoutParams(150, 150)
        })
        header.addView(label("Danger Guard", 30f, bold = true).apply {
            setPadding(24, 0, 0, 0)
        })
        root.addView(header)
        root.addView(label(
            "Stay Focus Your Goal", 14f,
            color = Color.parseColor("#A9B4D0")
        ))
        root.addView(label(diagnosticsLine(), 10f,
            color = Color.parseColor("#7E8AA8")))

        // Update banner (v2.5): only when a newer release exists.
        Updater.pendingUpdate(this)?.let { (tag, _) ->
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(36, 28, 36, 28)
                isClickable = true
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        Color.parseColor("#2563EB"),
                        Color.parseColor("#7C3AED")
                    )
                ).apply { cornerRadius = 48f }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 14, 0, 14) }
                setOnClickListener { Updater.startUpdate(this@MainActivity) }
            }
            banner.addView(label(
                "Update available: Danger Guard " +
                    tag.removePrefix("v"),
                17f, bold = true, color = Color.WHITE))
            banner.addView(label(
                "Tap to update",
                14f, color = Color.WHITE))
            root.addView(banner)
        }

        // Permissions
        val perm = card()
        perm.addView(label("Setup", 18f, bold = true))
        perm.addView(checkRow(
            "Accessibility service", Util.accessibilityEnabled(this),
            ""
        ) { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) })
        perm.addView(checkRow(
            "Display over other apps",
            Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this),
            ""
        ) {
            openSettings(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        })
        perm.addView(checkRow(
            "Device Admin (optional)", Util.isDeviceAdmin(this),
            "Optional"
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
                            "Protects Danger Guard during Danger Lock."
                        )
                )
            } catch (e: Exception) {
                toast("Could not open Device Admin settings.")
            }
        })
        perm.addView(checkRow(
            "Home app", Util.isDefaultHome(this),
            "Recommended"
        ) { openHomeSettings() })
        perm.addView(checkRow(
            "Battery / autostart", false,
            "Autostart • Unrestricted"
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
        danger.addView(button("Apps  •  $allowed selected") {
            startActivity(Intent(this, PickerActivity::class.java))
        })
        danger.addView(label("Duration", 16f, bold = true))
        val presets = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for ((text, mins) in listOf(
            "1m" to 1L, "30m" to 30L, "1h" to 60L, "24h" to 1440L
        )) {
            presets.addView(TextView(this).apply {
                this.text = text
                gravity = Gravity.CENTER
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, 118, 1f)
                    .apply { setMargins(6, 6, 6, 6) }
                setOnClickListener {
                    durationMinutes = mins
                    build()
                }
                background = if (durationMinutes == mins)
                    GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(
                            Color.parseColor("#2563EB"),
                            Color.parseColor("#7C3AED")
                        )
                    ).apply { cornerRadius = 36f }
                else GradientDrawable().apply {
                    cornerRadius = 36f
                    setColor(Color.argb(42,255,255,255))
                }
                setTextColor(
                    if (durationMinutes == mins) Color.WHITE
                    else Color.parseColor("#DCE8FF")
                )
            })
        }
        danger.addView(presets)
        val etMinutes = EditText(this).apply {
            hint = "Minutes (max 1440)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(durationMinutes.toString())
            setPadding(40, 34, 40, 34)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#A9B4D0"))
            background = GradientDrawable().apply {
                cornerRadius = 36f
                setColor(Color.argb(42,255,255,255))
                setStroke(2, Color.argb(60,255,255,255))
            }
        }
        danger.addView(etMinutes)
        danger.addView(switchRow(
            "Allow SMS app", Prefs.allowSms(this)
        ) { Prefs.setAllowSms(this, it) })
        // v2.1: Pin toggle REMOVED - screen pinning blocked allowed
        // apps from opening. Enforcement + Home app is the lock.
        danger.addView(button("Widget") {
            Widgets.startPick(this, Widgets.host(this))
        })

        danger.addView(button(
            "Notifications"
        ) {
            try {
                startActivity(Intent(
                    "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                toast("Allow Danger Guard to show notifications " +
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

        // Contact admin (v2.6): unlock request, call, WhatsApp,
        // user info. Number shown exactly as Sakib gave it.
        val contact = card()
        contact.addView(label("Admin", 18f, bold = true))
        val who = Prefs.userName(this)
        contact.addView(label(
            (if (who.isEmpty()) "Info not set" else who) +
                "  •  " + AdminApi.deviceCode(this) +
                "\n" + AdminApi.ADMIN_PHONE_DISPLAY,
            13f, color = Color.parseColor("#A9B4D0")
        ))
        contact.addView(button("My info") {
            userInfoDialog(firstTime = false)
        })
        contact.addView(button("Unlock Request") {
            toast("Sending unlock request...")
            AdminApi.unlockRequestAsync(this) { ok ->
                runOnUiThread {
                    toast(
                        if (ok) "Request sent. Admin will review."
                        else "Request failed. Call or WhatsApp " +
                            AdminApi.ADMIN_PHONE_DISPLAY
                    )
                }
            }
        })
        contact.addView(button(
            "Call " + AdminApi.ADMIN_PHONE_DISPLAY
        ) {
            try {
                startActivity(AdminApi.callIntent())
            } catch (e: Exception) {
                toast("Call " + AdminApi.ADMIN_PHONE_DISPLAY)
            }
        })
        contact.addView(button("WhatsApp") {
            try {
                startActivity(AdminApi.whatsAppIntent(this))
            } catch (e: Exception) {
                toast(
                    "WhatsApp not available. Call " +
                        AdminApi.ADMIN_PHONE_DISPLAY
                )
            }
        })
        root.addView(contact)

        root.addView(label(
            "No exit until timer ends.", 12f,
            color = Color.parseColor("#A9B4D0")
        ).apply { gravity = Gravity.CENTER })
        root.addView(label(
            "Created by Ruhan", 12f,
            color = Color.parseColor("#8E97A5")
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, 36, 0, 12)
        })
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
        return "v2.9  •  Accessibility $acc  •  Blocked " +
            Prefs.escapeCount(this) +
            (if (Prefs.lastError(this).isEmpty()) ""
             else "  •  " + Prefs.lastError(this))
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
            "\n\nSTRONGLY RECOMMENDED: set Danger Guard as Home app. " +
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

    /** Name + phone registration (v2.6). Skip allowed first time. */
    private fun userInfoDialog(firstTime: Boolean) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etName = EditText(this).apply {
            hint = "Your name"
            setText(Prefs.userName(this@MainActivity))
        }
        val etPhone = EditText(this).apply {
            hint = "Your phone number"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(Prefs.userPhone(this@MainActivity))
        }
        box.addView(etName)
        box.addView(etPhone)
        val builder = AlertDialog.Builder(this)
            .setTitle("Your Information")
            .setMessage(
                "Admin uses this to identify your unlock requests. " +
                    "Device code: " + AdminApi.deviceCode(this)
            )
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setUserInfo(
                    this,
                    etName.text.toString(),
                    etPhone.text.toString()
                )
                AdminApi.registerAsync(this)
                toast("Saved.")
                if (::root.isInitialized) build()
            }
        if (firstTime) {
            builder.setNegativeButton("Skip") { _, _ ->
                Prefs.markUserAsked(this)
            }
            builder.setOnCancelListener { Prefs.markUserAsked(this) }
        } else {
            builder.setNegativeButton("Cancel", null)
        }
        builder.show()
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

/** Allowed-apps picker v2.9: tabs (All / Selected / System),
 *  swipe or tap, 4-column glass grid, real icons, minimal text. */
class PickerActivity : Activity() {

    private lateinit var gridBox: LinearLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var countLine: TextView
    private var apps: List<Util.AppInfo> = emptyList()
    private var query = ""
    private var tab = 0 // 0 All, 1 Selected, 2 System

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Prefs.dangerActive(this)) {
            startActivity(Intent(this, DangerHomeActivity::class.java))
            finish()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(34, 30, 34, 28)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#070B1E"),
                    Color.parseColor("#121A3D"),
                    Color.parseColor("#1B0F33"),
                    Color.parseColor("#05070F")
                )
            )
        }
        root.addView(TextView(this).apply {
            text = "Apps"
            textSize = 28f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        countLine = TextView(this).apply {
            text = "…"
            textSize = 12f
            setTextColor(Color.parseColor("#A9B4D0"))
            setPadding(0, 4, 0, 14)
        }
        root.addView(countLine)
        // Minimal search: icon + short hint, glass pill.
        root.addView(EditText(this).apply {
            hint = "⌕  Search"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8E9BB8"))
            textSize = 15f
            setPadding(42, 30, 42, 30)
            background = GradientDrawable().apply {
                cornerRadius = 44f
                setColor(Color.argb(40, 255, 255, 255))
                setStroke(2, Color.argb(65, 255, 255, 255))
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(
                    s: android.text.Editable?
                ) {
                    query = s?.toString()?.lowercase()?.trim() ?: ""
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
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 22, 0, 18)
        }
        root.addView(tabBar)
        gridBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            isFillViewport = true
            addView(gridBox)
        }
        // Swipe left/right changes tab.
        val detector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent,
                    vx: Float, vy: Float
                ): Boolean {
                    val dx = e2.x - (e1?.x ?: e2.x)
                    val dy = e2.y - (e1?.y ?: e2.y)
                    if (kotlin.math.abs(dx) > 140 &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f
                    ) {
                        val next = if (dx < 0) tab + 1 else tab - 1
                        if (next in 0..2) {
                            tab = next
                            render(animateFrom = if (dx < 0) 1 else -1)
                            return true
                        }
                    }
                    return false
                }
            })
        scroll.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            false
        }
        root.addView(scroll)
        root.addView(TextView(this).apply {
            text = "Done"
            gravity = Gravity.CENTER
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            isClickable = true
            elevation = 16f
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED"),
                    Color.parseColor("#DB2777")
                )
            ).apply { cornerRadius = 44f }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 132
            ).apply { setMargins(0, 18, 0, 4) }
            setOnClickListener { finish() }
        })
        setContentView(root)
        load()
    }

    private fun load() {
        // Load everything once; tabs filter locally (fast, no reload).
        Thread {
            val loaded = Util.installedApps(this, true)
            runOnUiThread {
                apps = loaded
                render()
            }
        }.start()
    }

    private fun tabApps(selected: Set<String>): List<Util.AppInfo> {
        val base = when (tab) {
            1 -> apps.filter { selected.contains(it.pkg) }
            2 -> apps.filter { it.system }
            else -> apps.filter { !it.system }
        }
        return base.filter {
            query.isEmpty() || it.label.lowercase().contains(query) ||
                it.pkg.contains(query)
        }
    }

    private fun renderTabs(selected: Set<String>) {
        tabBar.removeAllViews()
        val counts = listOf(
            apps.count { !it.system },
            selected.size,
            apps.count { it.system }
        )
        val names = listOf("All", "Selected", "System")
        for (i in 0..2) {
            val active = tab == i
            tabBar.addView(TextView(this).apply {
                text = names[i] + "  " + counts[i]
                gravity = Gravity.CENTER
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isClickable = true
                setTextColor(
                    if (active) Color.WHITE
                    else Color.parseColor("#A9B4D0")
                )
                elevation = if (active) 14f else 0f
                background = if (active) GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        Color.parseColor("#2563EB"),
                        Color.parseColor("#7C3AED")
                    )
                ).apply { cornerRadius = 42f }
                else GradientDrawable().apply {
                    cornerRadius = 42f
                    setColor(Color.argb(34, 255, 255, 255))
                    setStroke(2, Color.argb(55, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(0, 112, 1f)
                    .apply { setMargins(6, 0, 6, 0) }
                setOnClickListener {
                    if (tab != i) {
                        val dir = if (i > tab) 1 else -1
                        tab = i
                        render(animateFrom = dir)
                    }
                }
            })
        }
    }

    private fun render(animateFrom: Int = 0) {
        if (!::gridBox.isInitialized) return
        val selected = Prefs.whitelist(this).toMutableSet()
        renderTabs(selected)
        val shown = tabApps(selected)
        countLine.text = selected.size.toString() + " selected"
        gridBox.removeAllViews()
        if (shown.isEmpty()) {
            gridBox.addView(TextView(this).apply {
                text = if (tab == 1) "Nothing selected yet"
                       else "No apps"
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.parseColor("#8E9BB8"))
                setPadding(0, 90, 0, 90)
            })
        }
        // 4-column glass grid, real icons, tiny labels, check badge.
        var row: LinearLayout? = null
        shown.forEachIndexed { idx, app ->
            if (idx % 4 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                gridBox.addView(row)
            }
            val isSel = selected.contains(app.pkg)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(8, 22, 8, 16)
                isClickable = true
                elevation = if (isSel) 14f else 4f
                background = GradientDrawable().apply {
                    cornerRadius = 44f
                    if (isSel) {
                        setColor(Color.argb(72, 99, 102, 241))
                        setStroke(3, Color.parseColor("#8B5CF6"))
                    } else {
                        setColor(Color.argb(30, 255, 255, 255))
                        setStroke(2, Color.argb(48, 255, 255, 255))
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(7, 7, 7, 7) }
                setOnClickListener {
                    val set = Prefs.whitelist(this@PickerActivity)
                        .toMutableSet()
                    if (set.contains(app.pkg)) set.remove(app.pkg)
                    else set.add(app.pkg)
                    Prefs.setWhitelist(this@PickerActivity, set)
                    Util.vibrate(this@PickerActivity, 30L)
                    render()
                }
            }
            val iconWrap = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(118, 118)
            }
            iconWrap.addView(ImageView(this).apply {
                if (app.icon != null) setImageDrawable(app.icon)
                else setImageResource(R.drawable.ic_shield)
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    118, 118
                )
            })
            if (isSel) {
                iconWrap.addView(TextView(this).apply {
                    text = "✓"
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setTypeface(
                        typeface, android.graphics.Typeface.BOLD
                    )
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#22C55E"))
                        setStroke(3, Color.WHITE)
                    }
                    layoutParams =
                        android.widget.FrameLayout.LayoutParams(52, 52)
                            .apply {
                                gravity = Gravity.TOP or Gravity.END
                            }
                })
            }
            cell.addView(iconWrap)
            cell.addView(TextView(this).apply {
                text = app.label
                gravity = Gravity.CENTER
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#E7ECFF"))
                setPadding(2, 12, 2, 0)
            })
            row?.addView(cell)
        }
        // Fill last row so cells keep equal width.
        val rem = shown.size % 4
        if (rem != 0 && row != null) {
            repeat(4 - rem) {
                row?.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                        .apply { setMargins(7, 7, 7, 7) }
                })
            }
        }
        if (animateFrom != 0) {
            gridBox.translationX = animateFrom * 90f
            gridBox.alpha = 0.35f
            gridBox.animate().translationX(0f).alpha(1f)
                .setDuration(220L).start()
        }
    }
}

/**
 * Home launcher entry: Danger screen while Danger runs. This is
 * what makes Home safe during Danger.
 *
 * v2.6 ROOT-CAUSE FIX (Sakib: "Danger mode off, still the app
 * repeatedly opens and comes to front"): setup strongly
 * recommends Danger Guard as the default Home app, so EVERY Home
 * press/gesture landed here - and the old route opened the setup
 * screen whenever Danger was off. Danger OFF must be completely
 * passive: forward Home to the other (ColorOS) launcher and
 * finish. The app only appears when Sakib taps its icon.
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
        if (Prefs.dangerActive(this)) {
            startActivity(
                Intent(this, DangerHomeActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            )
            finish()
            return
        }
        Prefs.recordOffLaunchBlocked(this, "home-off")
        if (!forwardToOtherLauncher()) {
            // No other launcher found: never show setup, never loop.
            moveTaskToBack(true)
        }
        finish()
    }

    /** Explicitly open the non-Danger-Guard home activity. */
    private fun forwardToOtherLauncher(): Boolean {
        return try {
            val home = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
            val candidates = packageManager
                .queryIntentActivities(home, 0)
                .filter {
                    it.activityInfo?.packageName != null &&
                        it.activityInfo.packageName != packageName
                }
                .sortedByDescending {
                    // Prefer the ColorOS launcher on Sakib's Oppo.
                    val pkg = it.activityInfo.packageName
                    pkg == "com.coloros.launcher" ||
                        pkg == "com.oppo.launcher"
                }
            val target = candidates.firstOrNull() ?: return false
            val pkg = target.activityInfo.packageName
            val cls = target.activityInfo.name
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setComponent(ComponentName(pkg, cls))
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
            true
        } catch (e: Exception) {
            Prefs.recordError(this, "homeForward", e)
            false
        }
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
            // Gentle scale only; no fade (v2.5: no flicker).
            tvCount.animate().cancel()
            tvCount.scaleX = 1.12f; tvCount.scaleY = 1.12f
            tvCount.alpha = 1f
            tvCount.animate().scaleX(1f).scaleY(1f)
                .setDuration(380L)
                .setInterpolator(
                    android.view.animation.DecelerateInterpolator()
                ).start()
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
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#2A060B"),
                    Color.parseColor("#12040A"),
                    Color.BLACK
                )
            )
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
        tvCount = t("10", 64f, bold = true).apply {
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
        root.addView(TextView(this).apply {
            text = "Cancel"
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isClickable = true
            textSize = 17f
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#FF453A"),
                    Color.parseColor("#FF7A59")
                )
            ).apply { cornerRadius = 44f }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 150
            ).apply { setMargins(0, 36, 0, 0) }
            setOnClickListener { cancel() }
        })
        setContentView(root)
        Util.vibrate(this, 300L)
        handler.post(tick)
    }

    override fun onResume() {
        super.onResume()
        // Cancelled warning must never re-engage or reappear.
        if (cancelled) finish()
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
