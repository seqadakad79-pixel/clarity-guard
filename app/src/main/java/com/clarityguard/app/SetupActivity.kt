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
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#EAF1FF"),
                    Color.parseColor("#F4F6FB"),
                    Color.parseColor("#F1EAFE")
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
        elevation = 6f
        background = GradientDrawable().apply {
            cornerRadius = 48f
            setColor(Color.WHITE)
            setStroke(2, Color.parseColor("#E3EAF6"))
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
                         else Color.parseColor("#0B5ED7"))
            background = if (primary) GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = 40f }
            else GradientDrawable().apply {
                cornerRadius = 40f
                setColor(Color.parseColor("#E8F0FE"))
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
        col.addView(label(hint, 13f, color = Color.parseColor("#5F6B7A")))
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
            "Danger Lock - Stay Focus Your Goal", 15f,
            color = Color.parseColor("#5F6B7A")
        ))
        root.addView(label(diagnosticsLine(), 12f,
            color = Color.parseColor("#5F6B7A")))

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
                "Tap to download and install the update.",
                14f, color = Color.WHITE))
            root.addView(banner)
        }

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
                            "Protects Danger Guard during Danger Lock."
                        )
                )
            } catch (e: Exception) {
                toast("Could not open Device Admin settings.")
            }
        })
        perm.addView(checkRow(
            "Home app", Util.isDefaultHome(this),
            "Strongly recommended. During Danger, Home opens the " +
                "Danger screen; while Danger is off, Home goes to " +
                "your normal ColorOS home."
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
                    setColor(Color.parseColor("#E8F0FE"))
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
            setPadding(40, 34, 40, 34)
            background = GradientDrawable().apply {
                cornerRadius = 36f
                setColor(Color.parseColor("#F2F5FC"))
                setStroke(2, Color.parseColor("#D9E4F5"))
            }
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
        contact.addView(label("Contact Admin", 18f, bold = true))
        val who = Prefs.userName(this)
        contact.addView(label(
            (if (who.isEmpty()) "Your info: not set"
             else "Your info: $who" +
                 (if (Prefs.userPhone(this).isEmpty()) ""
                  else " • " + Prefs.userPhone(this))) +
                "\nDevice code: " + AdminApi.deviceCode(this) +
                "\nAdmin: " + AdminApi.ADMIN_PHONE_DISPLAY,
            14f, color = Color.parseColor("#5F6B7A")
        ))
        contact.addView(button("Edit your name & phone") {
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
            "Call Admin " + AdminApi.ADMIN_PHONE_DISPLAY
        ) {
            try {
                startActivity(AdminApi.callIntent())
            } catch (e: Exception) {
                toast("Call " + AdminApi.ADMIN_PHONE_DISPLAY)
            }
        })
        contact.addView(button("WhatsApp Admin") {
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
            "No exit until the timer ends - not even with the PIN. " +
                "If the phone turns off, Danger resumes after restart; " +
                "off-time counts.", 13f,
            color = Color.parseColor("#5F6B7A")
        ))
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
        val last = Prefs.lastBlocked(this)
        val danger = if (Prefs.dangerActive(this)) "Danger ON"
            else "Danger OFF (service passive)"
        return "Diagnostics: $danger, Accessibility $acc" +
            (if (last.isEmpty()) "" else ", last blocked: $last") +
            ", escape attempts blocked: " + Prefs.escapeCount(this) +
            ", power menu blocked: " + Prefs.powerBlockedCount(this) +
            ", off-launch blocked: " +
            Prefs.offLaunchBlockedCount(this) +
            (if (Prefs.lastLaunchReason(this).isEmpty()) ""
             else " (last: " + Prefs.lastLaunchReason(this) + ")") +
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
        root.addView(TextView(this).apply {
            text = "Done"
            gravity = Gravity.CENTER
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            isClickable = true
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = 40f }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 132
            ).apply { setMargins(0, 16, 0, 8) }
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
