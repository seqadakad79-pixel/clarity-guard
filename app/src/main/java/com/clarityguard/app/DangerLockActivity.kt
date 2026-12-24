package com.clarityguard.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Danger Lock launcher screen (v1.3).
 *
 * Minimal dark/red screen shown while Danger Lock runs: countdown, the
 * exact slogan, and a grid of ONLY the apps the user selected as allowed
 * (real icons and names). Tapping an app launches it; every other app is
 * blocked by the accessibility service. Leaving early needs the PIN
 * (when one is set); when the timer ends this screen closes by itself.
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
    private lateinit var tvEmpty: TextView
    private lateinit var btnExit: Button
    private lateinit var btnClose: Button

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
            window.statusBarColor = Color.parseColor("#16060A")
            window.navigationBarColor = Color.parseColor("#16060A")
        } catch (e: Exception) {
            // Bar tinting is cosmetic; never crash for it.
        }

        tvCountdown = findViewById(R.id.tvDangerCountdown)
        tvState = findViewById(R.id.tvDangerState)
        tvAllowedLabel = findViewById(R.id.tvDangerAllowedLabel)
        gridApps = findViewById(R.id.gridDangerApps)
        tvEmpty = findViewById(R.id.tvDangerEmpty)
        btnExit = findViewById(R.id.btnExitDanger)
        btnClose = findViewById(R.id.btnCloseDanger)

        gridApps.adapter = AllowedAdapter()
        gridApps.setOnItemClickListener { _, _, position, _ ->
            allowedApps.getOrNull(position)?.let { launchApp(it) }
        }
        btnExit.setOnClickListener { exitDangerLock() }
        btnClose.setOnClickListener { finish() }

        wasActive = Prefs.dangerLockActive(this)
        updateCountdown()
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.dangerLockActive(this)) wasActive = true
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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Prefs.dangerLockActive(this)) {
            // Stay here: Back must not slip past Danger Lock.
            toast(
                if (Prefs.hasPin(this)) {
                    "Danger Lock is active. Use Exit with PIN to leave."
                } else {
                    "Danger Lock is active. Use the exit button to leave."
                }
            )
        } else {
            finish()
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
            tvCountdown.text = formatRemaining(remaining)
            tvState.text =
                "Danger Lock is active. Only selected apps are allowed."
            tvAllowedLabel.visibility = View.VISIBLE
            btnExit.visibility = View.VISIBLE
            btnExit.text =
                if (Prefs.hasPin(this)) "Exit with PIN" else "Exit Danger Lock"
            btnClose.visibility = View.GONE
            showAppsOrEmpty()
            return true
        }
        if (wasActive) {
            // The timer ended while this screen was open: close by itself.
            wasActive = false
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
        tvEmpty.text =
            "Danger Lock is off. Start it from the Block tab in Clarity Guard."
        tvEmpty.visibility = View.VISIBLE
        btnExit.visibility = View.GONE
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
                    "the keyboard will work until Danger Lock ends or you " +
                    "exit with your PIN."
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

    private inner class AllowedAdapter : BaseAdapter() {
        override fun getCount(): Int = allowedApps.size
        override fun getItem(position: Int): AllowedApp = allowedApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val view = convertView ?: LayoutInflater.from(this@DangerLockActivity)
                .inflate(R.layout.item_danger_app, parent, false)
            val app = allowedApps[position]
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

    // ------------------------------------------------------------------ exit

    private fun exitDangerLock() {
        if (Prefs.hasPin(this)) {
            askPin {
                Prefs.stopDangerLock(this)
                toast("Danger Lock turned off.")
                finish()
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle("Exit Danger Lock?")
                .setMessage(
                    "No PIN is set, so Danger Lock can be turned off now. " +
                        "Set a PIN in Clarity Guard Settings to protect it."
                )
                .setPositiveButton("Exit Danger Lock") { _, _ ->
                    Prefs.stopDangerLock(this)
                    toast("Danger Lock turned off.")
                    finish()
                }
                .setNegativeButton("Stay", null)
                .show()
        }
    }

    private fun askPin(onOk: () -> Unit) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        input.hint = "PIN"
        input.setSingleLine(true)
        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density).toInt()
        container.setPadding(pad, pad / 2, pad, 0)
        container.addView(input)
        AlertDialog.Builder(this)
            .setTitle("Exit Danger Lock?")
            .setMessage("Enter your PIN to turn Danger Lock off early.")
            .setView(container)
            .setPositiveButton("Confirm") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    onOk()
                } else {
                    toast("Incorrect PIN. Danger Lock is still on.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
