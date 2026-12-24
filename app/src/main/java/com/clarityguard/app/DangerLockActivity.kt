package com.clarityguard.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Danger Lock launcher screen (v1.3).
 *
 * Minimal dark/red screen shown while Danger Lock runs: countdown, the
 * exact slogan, and a grid of ONLY the apps the user selected as allowed
 * (real icons and names). Tapping an app launches it; every other app is
 * blocked by the accessibility service. There is NO exit: Danger Lock
 * runs until the fixed timer ends, then this screen closes by itself.
 * One light pulse animator only, cancelled in onPause, so it stays
 * smooth on low-end phones (Oppo A31).
 */
class DangerLockActivity : AppCompatActivity() {

    private data class AllowedApp(
        val label: String,
        val packageName: String,
        val icon: Drawable?
    )

    private lateinit var tvCountdown: TextView
    private lateinit var tvState: TextView
    private lateinit var tvAllowedLabel: TextView
    private lateinit var gridApps: GridView
    private lateinit var gridApps2: GridView
    private lateinit var page1: View
    private lateinit var page2: View
    private lateinit var dot1: TextView
    private lateinit var dot2: TextView
    private lateinit var swipeHint: TextView
    private lateinit var ring: ProgressBar
    private lateinit var tvBattery: TextView
    private lateinit var tvPage2Meta: TextView
    private var currentPage = 0
    private lateinit var tvEmpty: TextView
    private lateinit var btnClose: Button
    private lateinit var tvMeta: TextView

    private var allowedApps: List<AllowedApp> = emptyList()
    private var appsLoaded = false
    private var wasActive = false
    private var shieldAnimator: ObjectAnimator? = null
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (updateCountdown()) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_danger_lock)
        try {
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
        } catch (e: Exception) {
            // Bar tinting is cosmetic; never crash for it.
        }

        tvCountdown = findViewById(R.id.tvDangerCountdown)
        tvState = findViewById(R.id.tvDangerState)
        tvAllowedLabel = findViewById(R.id.tvDangerAllowedLabel)
        gridApps = findViewById(R.id.gridDangerApps)
        gridApps2 = findViewById(R.id.gridDangerApps2)
        page1 = findViewById(R.id.dangerPage1)
        page2 = findViewById(R.id.dangerPage2)
        dot1 = findViewById(R.id.dangerDot1)
        dot2 = findViewById(R.id.dangerDot2)
        swipeHint = findViewById(R.id.tvDangerSwipeHint)
        ring = findViewById(R.id.dangerRing)
        tvBattery = findViewById(R.id.tvDangerBattery)
        tvPage2Meta = findViewById(R.id.tvDangerPage2Meta)
        tvEmpty = findViewById(R.id.tvDangerEmpty)
        btnClose = findViewById(R.id.btnCloseDanger)
        tvMeta = findViewById(R.id.tvDangerMeta)
        // Quick Toggles: mobile data / Wi-Fi panel, Bluetooth, Torch,
        // brightness — the shade is blocked, so these live here.
        try {
            findViewById<android.widget.LinearLayout>(R.id.dangerToggles)
                .addView(QuickToggles.build(this, flatTiles = true))
            // v1.3.7: Wi-Fi / Light / Data / Bluetooth ALSO on page 1,
            // visible immediately - no swipe hunting (Sakib could not
            // find page 2, so the toggles looked missing).
            findViewById<android.widget.LinearLayout>(R.id.dangerTogglesPage1)
                .addView(
                    QuickToggles.build(this, flatTiles = true, compact = true)
                )
        } catch (e: Exception) {
            Prefs.recordError(this, "dangerToggles", e)
        }

        gridApps.adapter = AllowedAdapter(page = 0)
        gridApps2.adapter = AllowedAdapter(page = 1)
        gridApps.setOnItemClickListener { _, _, position, _ ->
            pageApps(0).getOrNull(position)?.let { launchApp(it) }
        }
        gridApps2.setOnItemClickListener { _, _, position, _ ->
            pageApps(1).getOrNull(position)?.let { launchApp(it) }
        }
        setupPaging()
        showPage(0, animate = false)
        btnClose.setOnClickListener { finish() }

        wasActive = Prefs.dangerLockActive(this)
        updateCountdown()
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.dangerLockActive(this)) {
            wasActive = true
            maybeStartLockTask()
        }
        loadAllowedApps()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        startShieldPulse()
    }

    override fun onPause() {
        shieldAnimator?.cancel()
        shieldAnimator = null
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        shieldAnimator?.cancel()
        shieldAnimator = null
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    /**
     * True navigation disable (v1.3.7): lock task mode removes Back /
     * Recents / Home at system level. Device Owner: silent, whitelist
     * enforced. Normal install: only if Sakib enabled "Pin Danger
     * screen" (Android shows a pin prompt, unpin gesture exists).
     */
    private fun maybeStartLockTask() {
        try {
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            if (am.lockTaskModeState !=
                android.app.ActivityManager.LOCK_TASK_MODE_NONE
            ) return
            if (Prefs.isDeviceOwner(this) || Prefs.dangerPinScreen(this)) {
                startLockTask()
                Prefs.recordNavEvent(this, "lock task started")
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "startLockTask", e)
        }
    }

    private fun stopLockTaskQuietly() {
        try {
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            if (am.lockTaskModeState !=
                android.app.ActivityManager.LOCK_TASK_MODE_NONE
            ) stopLockTask()
        } catch (e: Exception) {
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Prefs.dangerLockActive(this)) {
            // Stay here: Back must not slip past Danger Lock.
            toast("No exit until the timer ends.")
        } else {
            finish()
        }
    }

    // ------------------------------------------------- 2-page Danger Home

    /** Page 1 shows the first 8 allowed apps, page 2 the rest. */
    private fun pageApps(page: Int): List<AllowedApp> =
        if (page == 0) allowedApps.take(8) else allowedApps.drop(8)

    private var pageDetector: GestureDetector? = null

    // v1.3.7 swipe fix: the GridView consumed every touch, so the parent
    // touch listener never saw the fling and page 2 was unreachable.
    // Observe touches at dispatch level (never consume) instead.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        pageDetector?.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun setupPaging() {
        val detector = GestureDetector(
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
        pageDetector = detector
        dot1.setOnClickListener { showPage(0) }
        dot2.setOnClickListener { showPage(1) }
    }

    private fun showPage(page: Int, animate: Boolean = true) {
        currentPage = page
        val show = if (page == 0) page1 else page2
        val hide = if (page == 0) page2 else page1
        hide.visibility = View.GONE
        show.visibility = View.VISIBLE
        if (animate) {
            val w = resources.displayMetrics.widthPixels.toFloat()
            show.translationX = if (page == 1) w * 0.35f else -w * 0.35f
            show.alpha = 0.4f
            show.animate().translationX(0f).alpha(1f).setDuration(260L)
                .start()
        }
        dot1.setTextColor(
            if (page == 0) Color.WHITE else Color.parseColor("#424242")
        )
        dot2.setTextColor(
            if (page == 1) Color.WHITE else Color.parseColor("#424242")
        )
        swipeHint.text = if (page == 0) {
            "Swipe for Control Center"
        } else {
            "Swipe back for countdown"
        }
    }

    // ------------------------------------------------------------- countdown

    /**
     * Refreshes the countdown and active/inactive state.
     * Returns true while the ticker should keep running.
     */
    private fun updateCountdown(): Boolean {
        val remaining = Prefs.dangerLockEnd(this) - System.currentTimeMillis()
        if (remaining > 0) {
            wasActive = true
            tvCountdown.text =
                "Danger Lock ends in " + formatRemaining(remaining)
            tvState.text =
                "Only selected apps are allowed. No exit until the timer ends."
            findViewById<TextView>(R.id.tvDangerClock).text =
                DhakaTime.clock().substringBefore(" ")
            findViewById<TextView>(R.id.tvDangerDate).text =
                DhakaTime.dateLine() + " - Dhaka"
            val battery = DhakaTime.batteryText(this)
            tvMeta.text = DhakaTime.clock() + " Dhaka - " +
                DhakaTime.endsAt(Prefs.dangerLockEnd(this)) +
                if (DangerEnforcer.isDefaultHome(this)) ""
                else "\nTip: set Clarity Guard as Home app for a stronger lock."
            tvBattery.text = if (battery.isEmpty()) "Battery" else battery
            tvPage2Meta.text = DhakaTime.clock() + " Dhaka - " +
                DhakaTime.endsAt(Prefs.dangerLockEnd(this)) +
                (if (battery.isEmpty()) "" else "\n" + battery) +
                "\nPhone, keyboard and other essentials always work."
            val total = Prefs.dangerTotalMs(this)
            ring.progress = if (total > 0) {
                ((remaining * 1000L) / total).toInt().coerceIn(0, 1000)
            } else {
                1000
            }
            tvAllowedLabel.visibility = View.VISIBLE
            btnClose.visibility = View.GONE
            showAppsOrEmpty()
            return true
        }
        if (wasActive) {
            // The timer ended while this screen was open: close by itself.
            wasActive = false
            stopLockTaskQuietly()
            DangerEnforcer.applyOwnerDangerState(this)
            Prefs.applyLauncherVisibility(this)
            toast("Danger Lock has ended.")
            finish()
            return false
        }
        // Opened while Danger Lock is off: inactive state with a Close button.
        tvCountdown.text = "00:00"
        tvState.text = "Danger Lock is not active."
        tvAllowedLabel.visibility = View.GONE
        gridApps.visibility = View.GONE
        gridApps2.visibility = View.GONE
        tvEmpty.text =
            "Danger Lock is off. Start it from the Block tab in Clarity Guard."
        tvEmpty.visibility = View.VISIBLE
        btnClose.visibility = View.VISIBLE
        return false
    }

    private fun showAppsOrEmpty() {
        // Before the background load finishes, trust the whitelist size so
        // the empty message never flashes for users who selected apps.
        val hasApps = if (appsLoaded) allowedApps.isNotEmpty()
        else Prefs.dangerWhitelist(this).any { it != packageName }
        if (!hasApps) {
            gridApps.visibility = View.GONE
            tvEmpty.text =
                "No apps were selected. Only essentials such as Phone and " +
                    "the keyboard will work until the timer ends. " +
                    "There is no exit."
            tvEmpty.visibility = View.VISIBLE
        } else {
            gridApps.visibility = View.VISIBLE
            tvEmpty.visibility = View.GONE
        }
    }

    private fun formatRemaining(ms: Long): String {
        val totalSeconds = (ms + 999L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    // ---------------------------------------------------------- allowed apps

    /** Loads real icons/names for the whitelist off the main thread. */
    private fun loadAllowedApps() {
        val whitelist = Prefs.dangerWhitelist(this)
        Thread {
            val pm = packageManager
            val apps = whitelist
                .filter { it != packageName }
                .map { pkg ->
                    val label = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))
                            .toString()
                    } catch (e: Exception) {
                        pkg
                    }
                    val icon = try {
                        pm.getApplicationIcon(pkg)
                    } catch (e: Exception) {
                        null
                    }
                    AllowedApp(label, pkg, icon)
                }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allowedApps = apps
                appsLoaded = true
                (gridApps.adapter as? BaseAdapter)?.notifyDataSetChanged()
                (gridApps2.adapter as? BaseAdapter)?.notifyDataSetChanged()
                if (Prefs.dangerLockActive(this)) showAppsOrEmpty()
            }
        }.start()
    }

    private fun launchApp(app: AllowedApp) {
        val launch = packageManager.getLaunchIntentForPackage(app.packageName)
        if (launch == null) {
            toast("${app.label} cannot be opened from here.")
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(launch)
        } catch (e: Exception) {
            toast("Could not open ${app.label}.")
        }
    }

    private inner class AllowedAdapter(
        private val page: Int
    ) : BaseAdapter() {
        override fun getCount(): Int = pageApps(page).size
        override fun getItem(position: Int): AllowedApp = pageApps(page)[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val view = convertView ?: LayoutInflater.from(this@DangerLockActivity)
                .inflate(R.layout.item_danger_app, parent, false)
            val app = pageApps(page)[position]
            val icon = view.findViewById<ImageView>(R.id.imgDangerIcon)
            if (app.icon != null) {
                icon.setImageDrawable(app.icon)
            } else {
                icon.setImageResource(R.drawable.ic_shield)
            }
            view.findViewById<TextView>(R.id.tvDangerAppName).text = app.label
            return view
        }
    }

    /** Gentle shield pulse; cancelled in onPause/onDestroy. */
    private fun startShieldPulse() {
        val shield = findViewById<View>(R.id.ivDangerShield) ?: return
        shieldAnimator?.cancel()
        shieldAnimator = ObjectAnimator.ofFloat(shield, View.SCALE_X, 1f, 1.06f)
            .apply {
                duration = 1800L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener { shield.scaleY = it.animatedValue as Float }
                start()
            }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
