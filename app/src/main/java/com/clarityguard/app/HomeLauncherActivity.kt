package com.clarityguard.app

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private lateinit var tvGreeting: TextView
    private lateinit var tvBattery: TextView
    private lateinit var togglesCard: View
    private lateinit var dock: LinearLayout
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
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        // Premium home (v1.3.5): dynamic-color gradient, glass cards,
        // elegant clock, Dhaka time, battery chip, Quick Toggles, dock.
        val frame = android.widget.FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    palette.dark,
                    Color.parseColor("#0B1226"),
                    ThemeColors.withAlpha(palette.primary, 210)
                )
            )
        }
        // Soft floating orbs for depth.
        fun orb(sizeDp: Int, gravity: Int, alpha: Float): View =
            View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ThemeColors.withAlpha(palette.light, 70))
                }
                this.alpha = alpha
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    dp(sizeDp), dp(sizeDp), gravity
                )
            }
        frame.addView(orb(280, Gravity.TOP or Gravity.END, 0.55f))
        frame.addView(orb(320, Gravity.BOTTOM or Gravity.START, 0.4f))

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(40), dp(22), dp(18))
        }
        tvGreeting = TextView(this).apply {
            textSize = 16f
            setTextColor(ThemeColors.withAlpha(palette.light, 255))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }
        tvClock = TextView(this).apply {
            textSize = 68f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }
        tvSub = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.argb(220, 255, 255, 255))
            gravity = Gravity.CENTER
            lineSpacingMultiplier = 1.35f
        }
        tvBattery = TextView(this).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(46, 255, 255, 255))
                setStroke(dp(1), Color.argb(70, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            }
        }
        val slogan = TextView(this).apply {
            text = "Stay Focus Your Goal"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(7), dp(18), dp(7))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(palette.primary, palette.light)
            ).apply { cornerRadius = dp(24).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
                bottomMargin = dp(14)
            }
        }
        grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(14)
            horizontalSpacing = dp(10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setOnItemClickListener { _, _, pos, _ ->
                apps.getOrNull(pos)?.let { launch(it) }
            }
        }
        togglesCard = QuickToggles.build(this)
        (togglesCard.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10)

        // Bottom dock: Phone, Messages, All Apps, Clarity Guard.
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(Color.argb(52, 255, 255, 255))
                setStroke(dp(1), Color.argb(70, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        btnDrawer = dockButton("All Apps", R.drawable.ic_apps) {
            drawerOpen = !drawerOpen
            loadApps()
        }
        btnSettings = dockButton("Clarity", R.drawable.ic_shield) {
            openSettings()
        }
        dock.addView(dockButton("Phone", R.drawable.ic_phone) {
            launchByIntent(Intent(Intent.ACTION_DIAL), "Phone")
        })
        dock.addView(dockButton("Messages", R.drawable.ic_messenger) {
            launchByIntent(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_APP_MESSAGING),
                "Messages"
            )
        })
        dock.addView(btnDrawer)
        dock.addView(btnSettings)

        root.addView(tvGreeting)
        root.addView(tvClock)
        root.addView(tvSub)
        root.addView(tvBattery)
        root.addView(slogan)
        root.addView(grid)
        root.addView(togglesCard)
        root.addView(dock)
        frame.addView(root)
        setContentView(frame)

        // Gentle staggered entrance (light; cancelled with the view).
        listOf(tvGreeting, tvClock, tvSub, slogan, grid, togglesCard, dock)
            .forEachIndexed { i, view ->
                view.alpha = 0f
                view.translationY = dp(18).toFloat()
                view.animate().alpha(1f).translationY(0f)
                    .setStartDelay(60L * i).setDuration(420L).start()
            }
        updateHeader()
    }

    private fun dockButton(
        label: String,
        iconRes: Int,
        onClick: () -> Unit
    ): Button {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        return Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            isAllCaps = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(34, 255, 255, 255))
            }
            setCompoundDrawablesWithIntrinsicBounds(0, iconRes, 0, 0)
            compoundDrawablePadding = dp(3)
            setPadding(dp(4), dp(8), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(dp(4), 0, dp(4), 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun launchByIntent(intent: Intent, label: String) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot open $label", Toast.LENGTH_SHORT)
                .show()
        }
    }

    private fun updateHeader() {
        // Bangladesh time always (Asia/Dhaka), whatever the phone zone is.
        tvClock.text = DhakaTime.clock()
        tvGreeting.text = DhakaTime.greeting() + " - Dhaka, Bangladesh"
        val battery = DhakaTime.batteryText(this)
        tvBattery.text = if (battery.isEmpty()) "Dhaka time" else battery
        tvSub.text = when {
            Prefs.dangerLockActive(this) -> {
                val left = (Prefs.dangerLockEnd(this) -
                    System.currentTimeMillis()) / 1000
                DhakaTime.dateLine() + "\nDanger Lock - " +
                    (left / 3600) + "h " + ((left % 3600) / 60) + "m " +
                    (left % 60) + "s left - " +
                    DhakaTime.endsAt(Prefs.dangerLockEnd(this)) +
                    "\nNo exit until the timer ends"
            }
            Prefs.focusActive(this) -> {
                val leftMin = (Prefs.focusEnd(this) -
                    System.currentTimeMillis()) / 60000
                DhakaTime.dateLine() + "\nFocus Lock - " + leftMin +
                    " minutes left - " +
                    DhakaTime.endsAt(Prefs.focusEnd(this))
            }
            else -> DhakaTime.dateLine()
        }
        val danger = Prefs.dangerLockActive(this)
        // Danger: no drawer/settings/menu. Quick Toggles stay (data/Wi-Fi).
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
                setPadding(8, 18, 8, 14)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 36f
                    setColor(Color.argb(40, 255, 255, 255))
                    setStroke(1, Color.argb(64, 255, 255, 255))
                }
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
