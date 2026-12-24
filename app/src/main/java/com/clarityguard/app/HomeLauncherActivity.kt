package com.clarityguard.app

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Clarity Guard Home launcher (v1.3.4).
 *
 * Optional DEFAULT HOME app: replaces the ColorOS home screen (not the
 * OS itself). Clock/date, slogan, favorite/allowed apps grid, all-apps
 * drawer respecting blocks, PIN-gated Clarity Guard settings entry.
 * During Danger Lock this home shows ONLY the Danger screen content
 * (allowed apps + countdown, no drawer/settings/menu). Back does
 * nothing. Everything is wrapped so the launcher can never crash-loop:
 * on any failure it shows a simple fallback with a settings button.
 */
class HomeLauncherActivity : AppCompatActivity() {

    private data class HomeApp(val label: String, val pkg: String, val icon: Drawable?)

    private lateinit var root: LinearLayout
    private lateinit var tvClock: TextView
    private lateinit var tvSub: TextView
    private lateinit var grid: GridView
    private lateinit var btnDrawer: Button
    private lateinit var btnSettings: Button
    private var apps: List<HomeApp> = emptyList()
    private var drawerOpen = false
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            try { updateHeader() } catch (e: Exception) { Prefs.recordError(this@HomeLauncherActivity, "homeTicker", e) }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            buildUi()
        } catch (e: Exception) {
            Prefs.recordError(this, "homeCreate", e)
            val tv = TextView(this)
            tv.text = "Clarity Guard Home\nStay Focus Your Goal"
            tv.gravity = Gravity.CENTER
            tv.textSize = 22f
            setContentView(tv)
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            loadApps()
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        } catch (e: Exception) {
            Prefs.recordError(this, "homeResume", e)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    @Deprecated("Back on home does nothing")
    override fun onBackPressed() {
        if (drawerOpen) {
            drawerOpen = false
            loadApps()
        }
        // else: home screen, back intentionally does nothing.
    }

    private fun buildUi() {
        val palette = ThemeColors.palette(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 48)
            setBackgroundColor(Color.parseColor("#0B1226"))
        }
        tvClock = TextView(this).apply {
            textSize = 52f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        tvSub = TextView(this).apply {
            textSize = 17f
            setTextColor(palette.primary)
            gravity = Gravity.CENTER
            text = "Stay Focus Your Goal"
        }
        grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = 28
            horizontalSpacing = 16
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setOnItemClickListener { _, _, pos, _ ->
                apps.getOrNull(pos)?.let { launch(it) }
            }
        }
        btnDrawer = Button(this).apply {
            text = "All Apps"
            setOnClickListener {
                drawerOpen = !drawerOpen
                loadApps()
            }
        }
        btnSettings = Button(this).apply {
            text = "Clarity Guard Settings"
            setOnClickListener { openSettings() }
        }
        root.addView(tvClock)
        root.addView(tvSub)
        root.addView(grid)
        root.addView(btnDrawer)
        root.addView(btnSettings)
        setContentView(root)
        updateHeader()
    }

    private fun updateHeader() {
        val now = Date()
        tvClock.text = SimpleDateFormat("HH:mm", Locale.US).format(now)
        tvSub.text = when {
            Prefs.dangerLockActive(this) -> {
                val left = (Prefs.dangerLockEnd(this) - System.currentTimeMillis()) / 1000
                "Danger Lock - " + (left / 3600) + "h " + ((left % 3600) / 60) +
                    "m " + (left % 60) + "s left - No exit until the timer ends"
            }
            Prefs.focusActive(this) -> {
                val leftMin = (Prefs.focusEnd(this) - System.currentTimeMillis()) / 60000
                "Focus Lock - " + leftMin + " minutes left - Stay Focus Your Goal"
            }
            else -> SimpleDateFormat("EEEE, d MMMM", Locale.US).format(now) +
                "\nStay Focus Your Goal"
        }
        val danger = Prefs.dangerLockActive(this)
        btnDrawer.visibility = if (danger) View.GONE else View.VISIBLE
        btnSettings.visibility = if (danger) View.GONE else View.VISIBLE
        btnDrawer.text = if (drawerOpen) "Favorites" else "All Apps"
    }

    private fun loadApps() {
        Thread {
            val loaded = try {
                val danger = Prefs.dangerLockActive(this)
                val blocked = Prefs.blockedPackages(this)
                val favorites = Prefs.launcherFavorites(this)
                val all = AppListLoader.load(this, false, emptySet())
                    .filter { it.hasLauncher && it.packageName != packageName }
                val chosen = when {
                    danger -> all.filter { Prefs.dangerWhitelist(this).contains(it.packageName) }
                    drawerOpen -> all.filter { !blocked.contains(it.packageName) }
                    favorites.isNotEmpty() ->
                        all.filter { favorites.contains(it.packageName) && !blocked.contains(it.packageName) }
                    else -> all.filter { !blocked.contains(it.packageName) }.take(16)
                }
                chosen.sortedBy { it.label.lowercase() }.map {
                    HomeApp(it.label, it.packageName, AppListLoader.icon(this, it.packageName))
                }
            } catch (e: Exception) {
                Prefs.recordError(this, "homeLoadApps", e)
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                apps = loaded
                grid.adapter = HomeAdapter()
                updateHeader()
            }
        }.start()
    }

    private fun launch(app: HomeApp) {
        try {
            if (Prefs.blockedPackages(this).contains(app.pkg) &&
                Prefs.isProtectionEnabled(this)
            ) {
                Toast.makeText(this, "This app is blocked.", Toast.LENGTH_SHORT).show()
                return
            }
            val intent = packageManager.getLaunchIntentForPackage(app.pkg)
            if (intent == null) {
                Toast.makeText(this, "Cannot open " + app.label, Toast.LENGTH_SHORT).show()
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Prefs.recordError(this, "homeLaunch", e)
        }
    }

    private fun openSettings() {
        if (!Prefs.hasPin(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "PIN"
        }
        AlertDialog.Builder(this)
            .setTitle("Clarity Guard Settings")
            .setMessage("Enter your PIN")
            .setView(input)
            .setPositiveButton("Open") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    startActivity(Intent(this, MainActivity::class.java))
                } else {
                    Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class HomeAdapter : BaseAdapter() {
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): HomeApp = apps[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = (convertView as? LinearLayout) ?: LinearLayout(this@HomeLauncherActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(8, 16, 8, 16)
                addView(ImageView(this@HomeLauncherActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(140, 140)
                })
                addView(TextView(this@HomeLauncherActivity).apply {
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    maxLines = 2
                })
            }
            val app = apps[position]
            val icon = cell.getChildAt(0) as ImageView
            val label = cell.getChildAt(1) as TextView
            if (app.icon != null) icon.setImageDrawable(app.icon)
            else icon.setImageResource(R.drawable.ic_shield)
            label.text = app.label
            return cell
        }
    }
}
