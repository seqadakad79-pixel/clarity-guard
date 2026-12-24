package com.clarityguard.app

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.appwidget.AppWidgetHost
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Danger Home (v2.0): ColorOS Super Power style, 2 swipe pages.
 * Page 1: Dhaka clock/date, battery %, remaining time, allowed apps,
 * toggle row (Data/Wi-Fi/Bluetooth/Light) visible without swiping.
 * Page 2: full toggle tiles + brightness + remaining allowed apps.
 * No exit: Back is consumed, rapid taps are debounced, empty-area
 * taps do nothing, and the screen closes only when the timer ends.
 */
class DangerHomeActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var page1: LinearLayout
    private lateinit var page2: LinearLayout
    private lateinit var dot1: TextView
    private lateinit var dot2: TextView
    private lateinit var tvClock: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvRemaining: TextView
    private lateinit var tvMeta: TextView
    private lateinit var ring: ProgressBar
    private var currentPage = 0
    private var wasActive = false
    private var lastLaunchAt = 0L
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
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        widgetHost = Widgets.host(this)
        setContentView(buildUi())
        setupPaging()
        showPage(0)
        wasActive = Prefs.dangerActive(this)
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
            rebuildApps()
            rebuildWidgets()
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
            toast(
                if (Prefs.dangerUnlimited(this))
                    "Unlimited: PIN is the only exit (page 2)."
                else "No exit until the timer ends."
            )
        } else {
            finish()
        }
    }

    /** Unlimited exit: PIN only, wrong attempts rate-limited. */
    private fun pinExitDialog() {
        if (!Prefs.dangerUnlimited(this)) {
            toast("Timed Danger: no exit until the timer ends.")
            return
        }
        val waitMs = Prefs.pinLockoutUntil(this) -
            System.currentTimeMillis()
        if (waitMs > 0) {
            toast("Too many wrong PINs. Wait ${waitMs / 1000}s.")
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = "Enter PIN to exit"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Exit Unlimited Danger?")
            .setMessage("Enter your PIN. Wrong PINs add a growing delay.")
            .setView(input)
            .setPositiveButton("Exit") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    Prefs.endDanger(this)
                    stopLockTaskQuietly()
                    toast("Danger Lock ended.")
                    startActivity(Intent(this, MainActivity::class.java))
                    finish()
                } else {
                    val delay = Prefs.recordPinFail(this)
                    Util.vibrate(this, 400L)
                    toast("Wrong PIN. Wait ${delay}s before retrying.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        // Page 1
        page1 = column()
        // Digital design: monospace segment-style clock with seconds.
        tvClock = text("", 56f, bold = true).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.04f
            includeFontPadding = false
        }
        tvDate = text("", 15f, Color.parseColor("#AEAEB2"))
        tvBattery = text("", 17f, Color.parseColor("#30D158"), bold = true)
        ring = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 10
            ).apply { setMargins(60, 28, 60, 12) }
        }
        tvRemaining = text("", 19f, bold = true).apply {
            typeface = android.graphics.Typeface.MONOSPACE
        }
        tvMeta = text("", 13f, Color.parseColor("#8E8E93"))
        tvClock.isLongClickable = true
        tvClock.setOnLongClickListener { pinExitDialog(); true }
        page1.addView(tvClock)
        page1.addView(tvDate)
        page1.addView(tvBattery)
        page1.addView(ring)
        page1.addView(tvRemaining)
        page1.addView(tvMeta)
        page1.addView(text("Allowed apps", 13f,
            Color.parseColor("#8E8E93")).apply {
            setPadding(0, 28, 0, 8)
        })
        page1.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(appGrid(page = 0))
        })
        // Toggle row visible on page 1 (no swipe hunting).
        page1.addView(Toggles.build(this, compact = true))
        page1.addView(text("Stay Focus Your Goal", 15f, bold = true)
            .apply { setPadding(0, 16, 0, 0) })
        page1.addView(text(
            "No exit until the timer ends.", 12f,
            Color.parseColor("#636366")
        ))

        // Page 2
        page2 = column()
        page2.addView(text("Control Center", 22f, bold = true))
        page2.addView(text("", 13f, Color.parseColor("#8E8E93"))
            .apply { id = ID_PAGE2_META })
        page2.addView(Toggles.build(this))
        page2.addView(Toggles.brightness(this))
        page2.addView(lockScreenButton())
        page2.addView(text("Exit with PIN (Unlimited only)", 15f,
            bold = true).apply {
            setPadding(0, 16, 0, 16)
            isClickable = true
            setOnClickListener { pinExitDialog() }
        })
        page2.addView(text("Widgets", 13f,
            Color.parseColor("#8E8E93")).apply {
            setPadding(0, 20, 0, 4)
        })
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
        page2.addView(text("More allowed apps", 13f,
            Color.parseColor("#8E8E93")).apply {
            setPadding(0, 24, 0, 8)
        })
        page2.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(appGrid(page = 1))
        })
        page2.addView(text("Stay Focus Your Goal", 15f, bold = true))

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
        return root
    }

    private fun appGrid(page: Int): GridLayout = GridLayout(this).apply {
        columnCount = 4
        id = if (page == 0) ID_GRID1 else ID_GRID2
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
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
                setPadding(10, 16, 10, 16)
                isClickable = true
                setOnClickListener { launchApp(pkg, label) }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
            }
            cell.addView(ImageView(this).apply {
                val icon = Util.appIcon(this@DangerHomeActivity, pkg)
                if (icon != null) setImageDrawable(icon)
                else setImageResource(R.drawable.ic_shield)
                layoutParams = LinearLayout.LayoutParams(120, 120)
            })
            cell.addView(text(label, 12f).apply {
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
        // Legacy pin (v2.0) blocks other apps: unpin before launch.
        if (!Util.isDeviceOwner(this)) stopLockTaskQuietly()
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch == null) {
            toast("$label cannot be opened from here.")
            return
        }
        try {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
                setColor(Color.parseColor("#1C1C1E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(8, 8, 8, 8) }
            setOnClickListener { lockNow() }
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_lock)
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
            if (page == 0) Color.WHITE else Color.parseColor("#424242")
        )
        dot2.setTextColor(
            if (page == 1) Color.WHITE else Color.parseColor("#424242")
        )
    }

    // ---- countdown / state ----
    private fun refresh(): Boolean {
        if (Prefs.dangerUnlimited(this)) {
            wasActive = true
            tvClock.text = Util.clockDigital() + " " + Util.amPm()
            tvDate.text = Util.dateLine() + " - Dhaka"
            tvBattery.text = Util.batteryText(this)
            val elapsed = System.currentTimeMillis() -
                Prefs.dangerStartedAt(this)
            tvRemaining.text = "Unlimited - elapsed " +
                formatRemaining(elapsed.coerceAtLeast(0L))
            tvMeta.text = Util.clock() +
                " Dhaka - PIN is the only exit (page 2 / long-press clock)"
            findViewById<TextView>(ID_PAGE2_META)?.text =
                Util.clock() + " Dhaka - " + Util.batteryText(this) +
                    " - Unlimited"
            ring.progress = 1000
            return true
        }
        val remaining = Prefs.dangerEnd(this) - System.currentTimeMillis()
        if (remaining > 0) {
            wasActive = true
            tvClock.text = Util.clockDigital() + " " + Util.amPm()
            tvDate.text = Util.dateLine() + " - Dhaka"
            tvBattery.text = Util.batteryText(this)
            tvRemaining.text = "Danger Lock ends in " +
                formatRemaining(remaining)
            tvMeta.text = Util.clock() + " Dhaka - Ends " +
                Util.endsAtFull(Prefs.dangerEnd(this)) +
                if (Util.isDefaultHome(this)) ""
                else "\nTip: set Clarity Guard as Home app for a stronger lock."
            findViewById<TextView>(ID_PAGE2_META)?.text =
                Util.clock() + " Dhaka - " + Util.batteryText(this)
            val total = Prefs.dangerTotalMs(this)
            ring.progress = if (total > 0) {
                ((remaining * 1000L) / total).toInt().coerceIn(0, 1000)
            } else 1000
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
        // Opened while Danger is off: go to setup.
        startActivity(Intent(this, MainActivity::class.java))
        finish()
        return false
    }

    private fun formatRemaining(ms: Long): String {
        val s = (ms + 999L) / 1000L
        return if (s >= 3600) {
            String.format(Locale.US, "%d:%02d:%02d",
                s / 3600, (s % 3600) / 60, s % 60)
        } else {
            String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
        }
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
        private const val ID_PAGE2_META = 1003
    }
}
