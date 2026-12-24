package com.clarityguard.app

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.appwidget.AppWidgetHost
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.app.Activity

/**
 * Danger Home (v2.0): ColorOS Super Power style, 2 swipe pages.
 * Page 1: small digital Dhaka clock/date, battery %, remaining,
 * allowed apps, Stay Focus Your Goal. No toggle tiles (v2.3: the
 * shade's own tiles are used). Page 2: widgets, Lock screen, more
 * allowed apps.
 * No exit: Back is consumed, rapid taps are debounced, empty-area
 * taps do nothing, and the screen closes only when the timer ends.
 */
class DangerHomeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var page1: LinearLayout
    private lateinit var page2: LinearLayout
    private lateinit var dot1: TextView
    private lateinit var dot2: TextView
    private lateinit var tvClock: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvRemaining: TextView
    private lateinit var pulse: PulseRippleView
    private var currentPage = 0
    private var wasActive = false
    private var finishingOff = false
    private var lastLaunchAt = 0L
    private var lastWhitelistShown: Set<String>? = null
    private var detector: GestureDetector? = null
    private var widgetHost: AppWidgetHost? = null
    private var widgetArea: LinearLayout? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (refresh()) handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#050A2E")
        window.navigationBarColor = Color.parseColor("#1B0640")
        widgetHost = Widgets.host(this)
        setContentView(buildUi())
        setupPaging()
        showPage(0)
        wasActive = Prefs.dangerActive(this)
        AdminApi.prewarm(this)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.dangerActive(this)) {
            wasActive = true
            // v2.1: screen pinning BLOCKED allowed apps (MX Player
            // would not open). Normal install: never pin, and unpin
            // any legacy v2.0 pin. Device Owner lock-task only.
            if (Util.isDeviceOwner(this)) maybeStartLockTask()
            else stopLockTaskQuietly()
            // v3.2: rebuild only when something changed -
            // onResume fires on every return from allowed app.
            val wlNow = Prefs.whitelist(this)
            if (wlNow != lastWhitelistShown) {
                lastWhitelistShown = wlNow
                rebuildApps()
            }
            rebuildWidgets()
            rebuildNotifications()
        }
        try { widgetHost?.startListening() } catch (e: Exception) {}
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        try { widgetHost?.stopListening() } catch (e: Exception) {}
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        val host = widgetHost ?: return
        Widgets.onResult(this, requestCode, resultCode, data, host) {
            rebuildWidgets()
        }
    }

    private fun rebuildWidgets() {
        val area = widgetArea ?: return
        val host = widgetHost ?: return
        try {
            area.removeAllViews()
            area.addView(Widgets.buildArea(this, host) { rebuildWidgets() })
        } catch (e: Exception) {
            Prefs.recordError(this, "rebuildWidgets", e)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Prefs.dangerActive(this)) {
            toast("No exit until the timer ends.")
        } else {
            finish()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        detector?.onTouchEvent(ev) // observe flings, never consume
        return super.dispatchTouchEvent(ev)
    }

    // ---- UI (programmatic: no layout bloat) ----
    private fun text(
        s: String, size: Float, color: Int = Color.WHITE,
        bold: Boolean = false, gravity: Int = Gravity.CENTER
    ): TextView = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        this.gravity = gravity
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(36, 24, 36, 24)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        )
    }

    private fun buildUi(): View {
        // v3.3 setup-video design: dark navy-purple Danger
        // screen, big clock, glowing logo ring, full-width
        // dark pill admin rows. Static gradients only; the
        // pulse stays ~20fps (v3.2 hang fix kept).
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation
                    .TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#050A2E"),
                    Color.parseColor("#0A0630"),
                    Color.parseColor("#1B0640")
                )
            )
        }
        // Page 1
        page1 = column()
        tvClock = text("", 52f, bold = true).apply {
            letterSpacing = 0.02f
            includeFontPadding = false
        }
        tvDate = text("", 15f, Color.parseColor("#C7D2FE"))
        tvBattery = text("", 12f, Color.parseColor("#7DD3FC"))
        // Lock + Focus Time Remaining pill (video frame-27).
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(36, 12, 36, 12)
            background = android.graphics.drawable
                .GradientDrawable().apply {
                    cornerRadius = 60f
                    setColor(Color.parseColor("#1E1B4B"))
                    setStroke(2, Color.parseColor("#6366F1"))
                }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = Util.dp(this@DangerHomeActivity, 7)
                setMargins(m, m, m, m)
            }
        }
        pill.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_lock_white)
            layoutParams = LinearLayout.LayoutParams(40, 40)
        })
        tvRemaining = text(
            "Focus Time Remaining  --:--", 13f,
            Color.parseColor("#E0E7FF")
        ).apply { setPadding(14, 0, 0, 0) }
        pill.addView(tvRemaining)
        pulse = PulseRippleView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                Util.dp(this@DangerHomeActivity, 138)
            ).apply { setMargins(12, 2, 12, 0) }
        }
        // v3.5 (Sakib): long animation ON the Focus Time
        // Remaining pill border - two glowing streams start at
        // the bottom centre, travel opposite ways around the
        // border and meet at the top centre, then repeat.
        val pillBox = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or
                    Gravity.CENTER_HORIZONTAL
            }
            addView(pill)
            addView(PillBorderView(this@DangerHomeActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            })
        }
        // Animation with the Focus pill on its lower border.
        val pulseBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Util.dp(this@DangerHomeActivity, 164)
            )
            addView(pulse)
            addView(pillBox)
        }
        page1.addView(tvClock)
        page1.addView(tvDate)
        page1.addView(tvBattery)
        page1.addView(pulseBox)
        // Danger (white) Mode (blue), like the video.
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        titleRow.addView(text("Danger", 30f, bold = true))
        titleRow.addView(text(
            " Mode", 30f, Color.parseColor("#38BDF8"), bold = true
        ))
        page1.addView(titleRow)
        page1.addView(text(
            "Focus is ON - Only allowed apps can be used", 13f,
            Color.parseColor("#C7D2FE")
        ).apply { setPadding(0, 4, 0, 0) })
        page1.addView(text(
            "Stay Focus Your Goal", 12f,
            Color.parseColor("#7DD3FC"), bold = true
        ).apply { setPadding(0, 6, 0, 0) })
        page1.addView(notifBox())
        page1.addView(text(
            "ALLOWED APPS ONLY", 12f,
            Color.parseColor("#A5B4FC"), bold = true
        ).apply {
            letterSpacing = 0.18f
            setPadding(0, 18, 0, 8)
        })
        // Allowed apps in the remaining space (page 1: max 8).
        page1.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(appGrid(page = 0))
        })
        page1.addView(adminRow())

        // Page 2
        page2 = column()
        page2.addView(lockScreenButton())
        widgetArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        page2.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(widgetArea)
        })
        page2.addView(text("+ Add Widget", 15f, bold = true).apply {
            setPadding(0, 14, 0, 14)
            isClickable = true
            setOnClickListener {
                widgetHost?.let { Widgets.startPick(this@DangerHomeActivity, it) }
            }
        })
        page2.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(appGrid(page = 1))
        })

        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(page1)
            addView(page2)
        }
        root.addView(pages)
        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 20)
        }
        dot1 = text("●", 12f).apply {
            setPadding(14, 8, 14, 8)
            setOnClickListener { showPage(0) }
        }
        dot2 = text("●", 12f).apply {
            setPadding(14, 8, 14, 8)
            setOnClickListener { showPage(1) }
        }
        dots.addView(dot1)
        dots.addView(dot2)
        root.addView(dots)
        root.addView(text(
            "Created by Ruhan", 11f, Color.parseColor("#818CF8")
        ).apply { setPadding(0, 0, 0, 14) })
        return root
    }

    /**
     * Contact admin (v2.6, Sakib): small smart buttons on the
     * Danger screen - Unlock Request (to admin panel), Call and
     * WhatsApp to admin number, shown under the buttons.
     */
    private fun adminRow(): View {
        // v3.4 (Sakib): support buttons below in one row,
        // 3 side by side: Unlock / Call / WhatsApp.
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 14, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        fun supportBtn(icon: Int, label: String, action: () -> Unit) =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(8, 20, 8, 20)
                background = android.graphics.drawable
                    .GradientDrawable().apply {
                        cornerRadius = 52f
                        setColor(Color.parseColor("#17173A"))
                        setStroke(2, Color.parseColor("#312E81"))
                    }
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(5, 5, 5, 5) }
                addView(ImageView(this@DangerHomeActivity).apply {
                    setImageResource(icon)
                    layoutParams = LinearLayout.LayoutParams(64, 64)
                })
                addView(text(label, 12f, bold = true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, 8, 0, 0)
                })
                setOnClickListener { action() }
            }
        row.addView(supportBtn(
            R.drawable.ic_dg_key, "Unlock Request"
        ) {
            toast("Sending unlock request...")
            AdminApi.unlockRequestAsync(this) { ok ->
                runOnUiThread {
                    toast(
                        if (ok) "Request sent. Admin will review."
                        else "Request failed: " +
                            AdminApi.errorText() +
                            ". Call/WhatsApp " +
                            AdminApi.ADMIN_PHONE_DISPLAY
                    )
                }
            }
        })
        row.addView(supportBtn(R.drawable.ic_dg_call, "Call") {
            try {
                Prefs.grantLaunchGrace(this, "com.android.dialer")
                startActivity(AdminApi.callIntent())
            } catch (e: Exception) {
                toast("Call " + AdminApi.ADMIN_PHONE_DISPLAY)
            }
        })
        row.addView(supportBtn(
            R.drawable.ic_dg_whatsapp, "WhatsApp"
        ) {
            try {
                Prefs.grantTempAllow(this, AdminApi.WHATSAPP_PKG)
                Prefs.grantLaunchGrace(this, AdminApi.WHATSAPP_PKG)
                startActivity(AdminApi.whatsAppIntent(this))
            } catch (e: Exception) {
                Prefs.clearTempAllow(this)
                toast(
                    "WhatsApp not available. Call " +
                        AdminApi.ADMIN_PHONE_DISPLAY
                )
            }
        })
        col.addView(row)
        col.addView(text(
            "Admin: " + AdminApi.ADMIN_PHONE_DISPLAY +
                "  •  Device code: " + AdminApi.deviceCode(this),
            11f, Color.parseColor("#A5B4FC")
        ).apply { setPadding(0, 8, 0, 0) })
        return col
    }

    private var notifBoxView: LinearLayout? = null
    private fun notifBox(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = ID_NOTIF
        }
        notifBoxView = box
        return box
    }

    private fun rebuildNotifications() {
        val box = notifBoxView ?: return
        box.removeAllViews()
        val notifs = Prefs.notifications(this)
        if (notifs.isEmpty()) return
        box.addView(text("(${notifs.size})", 12f,
            Color.parseColor("#8E8E93")).apply {
            setPadding(0, 20, 0, 4)
        })
        for ((pkg, title) in notifs.take(3)) {
            val label = Util.appLabel(this, pkg)
            box.addView(text(
                if (title.isEmpty()) label else "$label: $title",
                13f).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 8, 0, 8)
                isClickable = true
                setOnClickListener {
                    val wl = Prefs.whitelist(this@DangerHomeActivity)
                    val root = pkg.split(".").take(3).joinToString(".")
                    val allowed = wl.contains(pkg) ||
                        wl.any { it.split(".").take(3)
                            .joinToString(".") == root }
                    if (allowed) launchApp(pkg, label)
                    else toast("$label is blocked in Danger Lock.")
                }
            })
        }
    }

    private fun appGrid(page: Int): GridLayout = GridLayout(this).apply {
        columnCount = 4
        id = if (page == 0) ID_GRID1 else ID_GRID2
        // v3.4: previous small centered app boxes.
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
    }

    private fun rebuildApps() {
        val apps = Prefs.whitelist(this)
            .filter { it != packageName }
            .map { it to Util.appLabel(this, it) }
            .sortedBy { it.second.lowercase() }
        fillGrid(findViewById(ID_GRID1), apps.take(8))
        fillGrid(findViewById(ID_GRID2), apps.drop(8))
    }

    private fun fillGrid(grid: GridLayout, apps: List<Pair<String, String>>) {
        grid.removeAllViews()
        if (apps.isEmpty()) {
            grid.addView(text(
                "No apps selected. Only Phone and keyboard work.",
                13f, Color.parseColor("#8E8E93")
            ))
            return
        }
        for ((pkg, label) in apps) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(6, 12, 6, 12)
                isClickable = true
                background = android.graphics.drawable
                    .GradientDrawable().apply {
                        cornerRadius = 44f
                        setColor(Color.parseColor("#17173A"))
                        setStroke(2, Color.parseColor("#312E81"))
                    }
                setOnTouchListener { v, e ->
                    when (e.action) {
                        MotionEvent.ACTION_DOWN ->
                            v.animate().scaleX(0.94f).scaleY(0.94f)
                                .setDuration(90L).start()
                        MotionEvent.ACTION_UP,
                        MotionEvent.ACTION_CANCEL ->
                            v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(150L).start()
                    }
                    false
                }
                setOnClickListener { launchApp(pkg, label) }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = Util.dp(this@DangerHomeActivity, 76)
                    setMargins(6, 6, 6, 6)
                }
            }
            cell.addView(ImageView(this).apply {
                val icon = Util.appIcon(this@DangerHomeActivity, pkg)
                if (icon != null) setImageDrawable(icon)
                else setImageResource(R.drawable.ic_shield)
                layoutParams = LinearLayout.LayoutParams(96, 96)
            })
            cell.addView(text(label, 11f).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            grid.addView(cell)
        }
    }

    private fun launchApp(pkg: String, label: String) {
        val now = System.currentTimeMillis()
        if (now - lastLaunchAt < 500L) return // rapid taps: nothing
        lastLaunchAt = now
        // Launch grace FIRST: service must not bounce splash/ad or
        // transient windows while this app opens (v2.2).
        Prefs.grantLaunchGrace(this, pkg)
        // Legacy pin (v2.0) blocks other apps: unpin before launch.
        if (!Util.isDeviceOwner(this)) stopLockTaskQuietly()
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            toast("$label cannot be opened from here.")
            return
        }
        try {
            startActivity(launch.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        } catch (e: Exception) {
            toast("Could not open $label.")
        }
    }

    /** Lock the device now; waking returns straight to Danger. */
    private fun lockScreenButton(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 14)
            isClickable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Util.dp(this@DangerHomeActivity, 20).toFloat()
                setColor(Color.parseColor("#17173A"))
                setStroke(2, Color.parseColor("#312E81"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(8, 8, 8, 8) }
            setOnClickListener { lockNow() }
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_lock_white)
            layoutParams = LinearLayout.LayoutParams(
                Util.dp(this@DangerHomeActivity, 24),
                Util.dp(this@DangerHomeActivity, 24)
            )
        })
        row.addView(text("  Lock screen", 15f, bold = true))
        return row
    }

    private fun lockNow() {
        try {
            if (!Util.isDeviceAdmin(this)) {
                toast("Enable Device Admin in setup to use Lock screen.")
                return
            }
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE)
                as DevicePolicyManager
            dpm.lockNow()
        } catch (e: Exception) {
            Prefs.recordError(this, "lockNow", e)
            toast("Could not lock the screen.")
        }
    }

    // ---- paging ----
    private fun setupPaging() {
        detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent,
                    velocityX: Float, velocityY: Float
                ): Boolean {
                    if (e1 == null) return false
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (kotlin.math.abs(dx) > 90 &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.4
                    ) {
                        if (dx < 0 && currentPage == 0) showPage(1)
                        else if (dx > 0 && currentPage == 1) showPage(0)
                        return true
                    }
                    return false
                }
            }
        )
    }

    private fun showPage(page: Int) {
        currentPage = page
        page1.visibility = if (page == 0) View.VISIBLE else View.GONE
        page2.visibility = if (page == 1) View.VISIBLE else View.GONE
        dot1.setTextColor(
            if (page == 0) Color.WHITE else Color.parseColor("#475569")
        )
        dot2.setTextColor(
            if (page == 1) Color.WHITE else Color.parseColor("#475569")
        )
    }

    // ---- countdown / state ----
    private fun refresh(): Boolean {
        val remaining = Prefs.dangerEnd(this) - System.currentTimeMillis()
        if (remaining > 0) {
            wasActive = true
            // Video design: big HH:MM (no seconds), date below.
            tvClock.text = Util.clockDigital().substring(0, 5)
            tvDate.text = Util.dateLine() + " - Dhaka"
            tvBattery.text = Util.batteryText(this)
            val secs = remaining / 1000L
            tvRemaining.text = "Focus Time Remaining  " +
                String.format(
                    java.util.Locale.US, "%02d:%02d:%02d",
                    secs / 3600L, (secs % 3600L) / 60L, secs % 60L
                )
            pulse.setTimes(
                Prefs.dangerEnd(this), Prefs.dangerTotalMs(this)
            )
            return true
        }
        if (wasActive) {
            wasActive = false
            stopLockTaskQuietly()
            toast("Danger Lock has ended.")
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return false
        }
        // Opened while Danger is off (v2.6): stay passive - just
        // close. Never pull the setup screen to the front; Sakib
        // opens the app by tapping its icon.
        if (!finishingOff) {
            finishingOff = true
            Prefs.recordOffLaunchBlocked(this, "dangerhome-off")
        }
        finish()
        return false
    }

    // Screen pinning (lock task): true nav disable. Device Owner =
    // silent; normal install only if Sakib turned Pin on (prompt +
    // unpin gesture are Android's). Never forced.
    private fun maybeStartLockTask() {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE)
                as ActivityManager
            if (am.lockTaskModeState !=
                ActivityManager.LOCK_TASK_MODE_NONE
            ) return
            if (Util.isDeviceOwner(this)) {
                try {
                    val dpm = getSystemService(
                        Context.DEVICE_POLICY_SERVICE
                    ) as DevicePolicyManager
                    dpm.setLockTaskPackages(
                        ComponentName(this, DeviceAdminReceiver::class.java),
                        (Prefs.whitelist(this) + packageName).toTypedArray()
                    )
                } catch (e: Exception) {
                }
                startLockTask()
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "lockTask", e)
        }
    }

    private fun stopLockTaskQuietly() {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE)
                as ActivityManager
            if (am.lockTaskModeState !=
                ActivityManager.LOCK_TASK_MODE_NONE
            ) stopLockTask()
        } catch (e: Exception) {
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val ID_GRID1 = 1001
        private const val ID_GRID2 = 1002
        private const val ID_NOTIF = 1004
    }
}

/**
 * Pulse Ripple animation (v2.7, Sakib chose option 4 from the
 * design images): a glowing gradient shield pulses in the
 * centre, ripple rings expand and fade around it, and a thin
 * long gradient progress bar below shows the remaining-time
 * proportion. No countdown text. Fraction comes from the wall
 * clock every frame (smooth, no per-second jumps); animates
 * only while visible, so battery cost stays low.
 */
class PulseRippleView(ctx: Context) : View(ctx) {
    private var endAt = 0L
    private var totalMs = 0L
    private var running = false
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val shieldFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shieldStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#818CF8")
    }
    private var cachedW = -1
    private var cachedH = -1
    private var shieldShader: LinearGradient? = null
    private var strokeShader: LinearGradient? = null
    private var barShader: LinearGradient? = null
    private val path = Path()
    private val rect = RectF()
    private val ringColors = intArrayOf(
        Color.parseColor("#38BDF8"),
        Color.parseColor("#818CF8"),
        Color.parseColor("#C084FC")
    )

    fun setTimes(end: Long, total: Long) {
        endAt = end
        totalMs = total
        if (!running && isShown) {
            running = true
            postInvalidateDelayed(50L)
        }
    }

    override fun onVisibilityChanged(v: View, visibility: Int) {
        super.onVisibilityChanged(v, visibility)
        running = visibility == VISIBLE && endAt > 0L
        if (running) postInvalidateDelayed(50L)
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = System.currentTimeMillis()
        val remaining = endAt - now
        val fraction = if (totalMs > 0L) {
            (remaining.toFloat() / totalMs.toFloat())
                .coerceIn(0f, 1f)
        } else 1f
        val cx = w / 2f
        val barH = h * 0.034f
        val barY = h - barH - h * 0.04f
        val cy = barY * 0.52f
        val shieldR = minOf(w, barY) * 0.20f
        // Pulse: gentle 1.8s breathing scale for the logo.
        val pulsePhase = (now % 1800L) / 1800f *
            (2f * Math.PI.toFloat())
        val pulse = 1f + 0.04f * kotlin.math.sin(pulsePhase)
        val sr = shieldR * pulse
        // Glowing rings around the logo (video frame-27):
        // one steady bright ring + expanding ripple rings.
        val maxR = minOf(cx, barY * 0.62f)
        for (i in 0..2) {
            val t = ((now % 2700L) / 2700f + i / 3f) % 1f
            val r = sr * 1.45f + (maxR - sr * 1.45f) * t
            ringPaint.color = ringColors[i]
            ringPaint.alpha = ((1f - t) * 150f).toInt()
            ringPaint.strokeWidth = h * 0.007f + (1f - t) * h * 0.005f
            canvas.drawCircle(cx, cy, r, ringPaint)
        }
        // Soft glow behind the logo.
        glowPaint.alpha = 40
        canvas.drawCircle(cx, cy, sr * 1.7f, glowPaint)
        // v3.2: gradients cached by size - allocating gradients
        // per frame on a low-end GPU was a hang/heat source.
        if (cachedW != width || cachedH != height) {
            cachedW = width
            cachedH = height
            val r = minOf(w, barY) * 0.22f
            shieldShader = LinearGradient(
                cx - r, cy - r, cx + r, cy + r,
                intArrayOf(0xFF00C2FF.toInt(), 0xFF2563EB.toInt(),
                    0xFF7C3AED.toInt()),
                null, Shader.TileMode.CLAMP
            )
            strokeShader = LinearGradient(
                cx - r, cy, cx + r, cy,
                intArrayOf(0xFF38BDF8.toInt(), 0xFF818CF8.toInt(),
                    0xFFC084FC.toInt()),
                null, Shader.TileMode.CLAMP
            )
            barShader = LinearGradient(
                w * 0.02f, 0f, w * 0.98f, 0f,
                intArrayOf(0xFF38BDF8.toInt(), 0xFF818CF8.toInt(),
                    0xFFC084FC.toInt()),
                null, Shader.TileMode.CLAMP
            )
        }
        // Steady glowing ring hugging the logo.
        ringPaint.shader = strokeShader
        ringPaint.alpha = 220
        ringPaint.strokeWidth = h * 0.012f
        canvas.drawCircle(cx, cy, sr * 1.38f, ringPaint)
        ringPaint.shader = null
        // Rounded-square gradient logo tile.
        val half = sr * 1.12f
        rect.set(cx - half, cy - half, cx + half, cy + half)
        shieldFill.shader = shieldShader
        shieldFill.alpha = 255
        canvas.drawRoundRect(
            rect, half * 0.34f, half * 0.34f, shieldFill
        )
        // White shield outline inside the tile.
        val sh = sr * 0.78f
        path.reset()
        path.moveTo(cx, cy - sh)
        path.lineTo(cx + sh * 0.82f, cy - sh * 0.68f)
        path.lineTo(cx + sh * 0.82f, cy + sh * 0.05f)
        path.quadTo(
            cx + sh * 0.82f, cy + sh * 0.72f, cx, cy + sh
        )
        path.quadTo(
            cx - sh * 0.82f, cy + sh * 0.72f,
            cx - sh * 0.82f, cy + sh * 0.05f
        )
        path.lineTo(cx - sh * 0.82f, cy - sh * 0.68f)
        path.close()
        shieldFill.shader = null
        shieldFill.color = Color.WHITE
        shieldFill.alpha = 26
        canvas.drawPath(path, shieldFill)
        shieldStroke.shader = null
        shieldStroke.color = Color.WHITE
        shieldStroke.alpha = 255
        shieldStroke.strokeWidth = h * 0.014f
        canvas.drawPath(path, shieldStroke)
        // Padlock: shackle arc + white body + keyhole.
        checkPaint.color = Color.WHITE
        checkPaint.alpha = 255
        checkPaint.strokeWidth = h * 0.016f
        rect.set(
            cx - sh * 0.30f, cy - sh * 0.52f,
            cx + sh * 0.30f, cy + sh * 0.08f
        )
        canvas.drawArc(rect, 180f, 180f, false, checkPaint)
        shieldFill.color = Color.WHITE
        shieldFill.alpha = 255
        rect.set(
            cx - sh * 0.42f, cy - sh * 0.10f,
            cx + sh * 0.42f, cy + sh * 0.52f
        )
        canvas.drawRoundRect(
            rect, sh * 0.10f, sh * 0.10f, shieldFill
        )
        shieldFill.color = 0xFF2563EB.toInt()
        canvas.drawCircle(cx, cy + sh * 0.14f, sh * 0.11f, shieldFill)
        rect.set(
            cx - sh * 0.05f, cy + sh * 0.16f,
            cx + sh * 0.05f, cy + sh * 0.40f
        )
        canvas.drawRect(rect, shieldFill)
        // Swoosh sweeping across the shield.
        path.reset()
        path.moveTo(cx - half * 0.92f, cy + half * 0.30f)
        path.quadTo(
            cx - half * 0.10f, cy + half * 0.86f,
            cx + half * 0.98f, cy - half * 0.34f
        )
        path.quadTo(
            cx + half * 0.30f, cy + half * 0.78f,
            cx - half * 0.92f, cy + half * 0.58f
        )
        path.close()
        shieldFill.color = Color.WHITE
        shieldFill.alpha = 235
        canvas.drawPath(path, shieldFill)
        // Thin long gradient progress bar: remaining proportion.
        // LONG full-width bar (Sakib: Danger screen too must
        // have a long animation) - nearly edge to edge.
        val barL = w * 0.02f
        val barR = w * 0.98f
        barPaint.shader = null
        barPaint.color = 0xFF26262E.toInt()
        barPaint.alpha = 255
        rect.set(barL, barY, barR, barY + barH)
        canvas.drawRoundRect(rect, barH / 2f, barH / 2f, barPaint)
        val fillR = barL + (barR - barL) * fraction
        if (fillR > barL + 2f) {
            barPaint.shader = barShader
            rect.set(barL, barY, fillR, barY + barH)
            canvas.drawRoundRect(
                rect, barH / 2f, barH / 2f, barPaint
            )
            // Flowing shimmer travelling along the long bar.
            val flowX = barL + ((now % 2200L) / 2200f) *
                (fillR - barL)
            glowPaint.alpha = 90
            canvas.drawCircle(
                flowX, barY + barH / 2f, barH * 0.95f, glowPaint
            )
            glowPaint.alpha = 110
            canvas.drawCircle(
                fillR, barY + barH / 2f, barH * 1.15f, glowPaint
            )
            glowPaint.alpha = 255
            canvas.drawCircle(
                fillR, barY + barH / 2f, barH * 0.55f, glowPaint
            )
        }
        // ~20fps is plenty for a breathing pulse; 60fps full
        // redraw saturated the A31 GPU/CPU (v3.2 hang fix).
        if (running && remaining > 0L && isShown) {
            postInvalidateDelayed(50L)
        } else running = false
    }
}

/**
 * v3.5 (Sakib): long border animation for the Focus Time
 * Remaining pill. Two glowing streams leave the bottom centre,
 * travel in opposite directions around the pill border and
 * MEET at the top centre with a flash, then repeat. ~20fps,
 * only while shown (v3.2 hang rules).
 */
class PillBorderView(ctx: Context) : View(ctx) {
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#312E81")
        strokeCap = Paint.Cap.ROUND
    }
    private val flowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val seg = Path()
    private var measure: PathMeasure? = null
    private var pathLen = 0f
    private var builtW = -1
    private var builtH = -1
    private val headPos = FloatArray(2)
    private val headTan = FloatArray(2)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidateDelayed(50L)
    }

    override fun onVisibilityChanged(v: View, visibility: Int) {
        super.onVisibilityChanged(v, visibility)
        if (visibility == VISIBLE) postInvalidateDelayed(50L)
    }

    private fun buildPath(w: Float, h: Float) {
        // Rounded-rect loop starting at bottom centre, running
        // right along the bottom, up the right side, across the
        // top: half the loop ends at the top centre, so equal
        // travel both ways meets exactly there.
        val inset = h * 0.10f
        val l = inset; val t = inset
        val r = w - inset; val b = h - inset
        val rad = (b - t) / 2f
        val cx = w / 2f
        path.reset()
        path.moveTo(cx, b)
        path.lineTo(r - rad, b)
        path.arcTo(RectF(r - 2 * rad, b - 2 * rad, r, b),
            90f, -90f)
        path.lineTo(r, t + rad)
        path.arcTo(RectF(r - 2 * rad, t, r, t + 2 * rad),
            0f, -90f)
        path.lineTo(l + rad, t)
        path.arcTo(RectF(l, t, l + 2 * rad, t + 2 * rad),
            -90f, -90f)
        path.lineTo(l, b - rad)
        path.arcTo(RectF(l, b - 2 * rad, l + 2 * rad, b),
            180f, -90f)
        path.close()
        measure = PathMeasure(path, true)
        pathLen = measure?.length ?: 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (builtW != width || builtH != height) {
            builtW = width; builtH = height
            buildPath(w, h)
        }
        val m = measure ?: return
        if (pathLen <= 0f) return
        val stroke = h * 0.055f
        basePaint.strokeWidth = stroke
        basePaint.alpha = 160
        canvas.drawPath(path, basePaint)
        // Cycle: travel (0-0.85), meet+flash (0.85-1).
        val now = System.currentTimeMillis()
        val cycle = (now % 2800L) / 2800f
        val travel = (cycle / 0.85f).coerceIn(0f, 1f)
        val eased = travel * travel * (3f - 2f * travel)
        val d = eased * pathLen / 2f
        val trail = pathLen * 0.30f
        flowPaint.strokeWidth = stroke * 1.7f
        // Stream A: bottom centre -> right -> top centre.
        seg.reset()
        if (m.getSegment((d - trail).coerceAtLeast(0f), d,
                seg, true)) {
            flowPaint.color = Color.parseColor("#38BDF8")
            flowPaint.alpha = 235
            canvas.drawPath(seg, flowPaint)
        }
        // Stream B: bottom centre -> left -> top centre.
        seg.reset()
        if (m.getSegment(pathLen - d,
                (pathLen - d + trail).coerceAtMost(pathLen),
                seg, true)) {
            flowPaint.color = Color.parseColor("#C084FC")
            flowPaint.alpha = 235
            canvas.drawPath(seg, flowPaint)
        }
        // Glowing heads.
        for (dist in floatArrayOf(d, pathLen - d)) {
            if (m.getPosTan(
                    dist.coerceIn(0f, pathLen), headPos, headTan)) {
                glowPaint.color = Color.parseColor("#818CF8")
                glowPaint.alpha = 90
                canvas.drawCircle(headPos[0], headPos[1],
                    stroke * 2.6f, glowPaint)
                glowPaint.color = Color.WHITE
                glowPaint.alpha = 255
                canvas.drawCircle(headPos[0], headPos[1],
                    stroke * 0.95f, glowPaint)
            }
        }
        // Meeting flash at the top centre.
        if (cycle > 0.85f) {
            val f = 1f - (cycle - 0.85f) / 0.15f
            glowPaint.color = Color.parseColor("#E0E7FF")
            glowPaint.alpha = (f * 200f).toInt()
            canvas.drawCircle(w / 2f, h * 0.10f,
                stroke * (2f + (1f - f) * 4f), glowPaint)
        }
        if (isShown) postInvalidateDelayed(50L)
    }
}
