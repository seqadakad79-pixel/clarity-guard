package com.clarityguard.app

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * Clarity Guard Home launcher (v1.3.5) — familiar ColorOS-style home,
 * own design, no copied assets: wallpaper gradient, clock/date widget
 * area, search pill, 4-column icon grid, page dots, bottom dock,
 * swipe-up app drawer with search, long-press home/app menus, and real
 * Android widgets (AppWidgetHost). Dhaka time, "Stay Focus Your Goal",
 * Quick Toggles. During Danger Lock: Danger screen only (allowed apps
 * + countdown + toggles; no widgets/drawer/search/dock/settings).
 * Everything crash-guarded: a bad widget must never crash the launcher.
 */
class HomeLauncherActivity : AppCompatActivity() {

    private data class HomeApp(val label: String, val pkg: String, val icon: Drawable?)

    private lateinit var frame: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var tvClock: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvGreeting: TextView
    private lateinit var tvBattery: TextView
    private lateinit var searchPill: TextView
    private lateinit var widgetsScroll: ScrollView
    private lateinit var widgetsBox: LinearLayout
    private lateinit var grid: GridView
    private lateinit var pageDots: TextView
    private lateinit var togglesCard: View
    private lateinit var dock: LinearLayout
    private lateinit var drawer: LinearLayout
    private lateinit var drawerGrid: GridView
    private lateinit var drawerSearch: EditText

    private var apps: List<HomeApp> = emptyList()
    private var allApps: List<HomeApp> = emptyList()
    private var drawerApps: List<HomeApp> = emptyList()
    private var drawerOpen = false

    private lateinit var widgetHost: AppWidgetHost
    private lateinit var widgetManager: AppWidgetManager
    private var pendingWidgetId = -1
    private var pendingWidgetInfo: AppWidgetProviderInfo? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            try { updateHeader() } catch (e: Exception) {
                Prefs.recordError(this@HomeLauncherActivity, "homeTicker", e)
            }
            handler.postDelayed(this, 1000L)
        }
    }
    private var touchDownY = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            widgetManager = AppWidgetManager.getInstance(this)
            widgetHost = AppWidgetHost(this, WIDGET_HOST_ID)
            buildUi()
            restoreWidgets()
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
            try { widgetHost.startListening() } catch (e: Exception) {
                Prefs.recordError(this, "widgetListen", e)
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "homeResume", e)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        try { widgetHost.stopListening() } catch (ignored: Exception) {}
        super.onPause()
    }

    @Deprecated("Back on home closes drawer only")
    override fun onBackPressed() {
        if (drawerOpen) closeDrawer()
        // else: home screen, back intentionally does nothing.
    }

    /** Swipe up = app drawer, swipe down in drawer = close. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        try {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> touchDownY = ev.y
                MotionEvent.ACTION_UP -> {
                    val dy = ev.y - touchDownY
                    val danger = Prefs.dangerLockActive(this)
                    if (!danger && !drawerOpen && dy < -160f) openDrawer()
                    else if (drawerOpen && dy > 220f) closeDrawer()
                }
            }
        } catch (ignored: Exception) {}
        return super.dispatchTouchEvent(ev)
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    private fun glass(radiusDp: Int, alpha: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.argb(alpha, 255, 255, 255))
            setStroke(dp(1), Color.argb(70, 255, 255, 255))
        }

    private fun applyWallpaper() {
        val palette = ThemeColors.palette(this)
        val styles = listOf(
            intArrayOf(palette.dark, Color.parseColor("#0B1226"),
                ThemeColors.withAlpha(palette.primary, 210)),
            intArrayOf(Color.parseColor("#062F2A"), Color.parseColor("#0B3D2E"),
                Color.parseColor("#12805C")),
            intArrayOf(Color.parseColor("#2B1055"), Color.parseColor("#4A1D7A"),
                Color.parseColor("#8E44AD")),
            intArrayOf(Color.parseColor("#3A1503"), Color.parseColor("#7A2E0E"),
                Color.parseColor("#D35400")),
            intArrayOf(Color.parseColor("#0A1F44"), Color.parseColor("#123A7A"),
                Color.parseColor("#1E88E5"))
        )
        val colors = styles[Prefs.wallpaperStyle(this).coerceIn(0, styles.lastIndex)]
        frame.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, colors
        )
    }

    private fun buildUi() {
        val palette = ThemeColors.palette(this)
        frame = FrameLayout(this)
        applyWallpaper()
        fun orb(sizeDp: Int, gravity: Int, alpha: Float): View =
            View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ThemeColors.withAlpha(palette.light, 70))
                }
                this.alpha = alpha
                layoutParams = FrameLayout.LayoutParams(
                    dp(sizeDp), dp(sizeDp), gravity
                )
            }
        frame.addView(orb(280, Gravity.TOP or Gravity.END, 0.55f))
        frame.addView(orb(320, Gravity.BOTTOM or Gravity.START, 0.4f))

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(34), dp(20), dp(14))
            isLongClickable = true
            setOnLongClickListener {
                if (!Prefs.dangerLockActive(this@HomeLauncherActivity)) {
                    showHomeMenu()
                }
                true
            }
        }
        tvGreeting = TextView(this).apply {
            textSize = 15f
            setTextColor(ThemeColors.withAlpha(palette.light, 255))
            gravity = Gravity.CENTER
            letterSpacing = 0.04f
        }
        tvClock = TextView(this).apply {
            textSize = 62f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        tvSub = TextView(this).apply {
            textSize = 14.5f
            setTextColor(Color.argb(220, 255, 255, 255))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
        }
        tvBattery = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            background = glass(20, 46)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        }
        val slogan = TextView(this).apply {
            text = "Stay Focus Your Goal"
            textSize = 14.5f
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
                topMargin = dp(10)
            }
        }
        // ColorOS-style search pill: opens the app drawer search.
        searchPill = TextView(this).apply {
            text = "Search apps"
            textSize = 14f
            setTextColor(Color.argb(210, 255, 255, 255))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = glass(26, 52)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            setOnClickListener {
                if (!Prefs.dangerLockActive(this@HomeLauncherActivity)) {
                    openDrawer()
                }
            }
        }
        // Widgets area (hidden in Danger).
        widgetsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        widgetsScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(170)
            ).apply { topMargin = dp(10) }
            visibility = View.GONE
            addView(widgetsBox)
        }
        grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(12)
            horizontalSpacing = dp(10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = dp(12) }
            setOnItemClickListener { _, _, pos, _ ->
                apps.getOrNull(pos)?.let { launch(it) }
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                apps.getOrNull(pos)?.let { showAppMenu(it) }
                true
            }
        }
        pageDots = TextView(this).apply {
            text = "● ○"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(220, 255, 255, 255))
            setPadding(0, dp(2), 0, dp(2))
        }
        togglesCard = QuickToggles.build(this)
        (togglesCard.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(6)

        // ColorOS-style bottom dock.
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = glass(26, 52)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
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
        dock.addView(dockButton("Chrome", R.drawable.ic_browser) {
            launchPackageOrIntent(
                "com.android.chrome",
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")),
                "Chrome"
            )
        })
        dock.addView(dockButton("Camera", R.drawable.ic_video_search) {
            launchByIntent(Intent(MediaStore.ACTION_IMAGE_CAPTURE), "Camera")
        })

        root.addView(tvGreeting)
        root.addView(tvClock)
        root.addView(tvSub)
        root.addView(tvBattery)
        root.addView(slogan)
        root.addView(searchPill)
        root.addView(widgetsScroll)
        root.addView(grid)
        root.addView(pageDots)
        root.addView(togglesCard)
        root.addView(dock)
        frame.addView(root)
        buildDrawer()
        setContentView(frame)

        listOf(tvGreeting, tvClock, tvSub, slogan, searchPill, grid, dock)
            .forEachIndexed { i, view ->
                view.alpha = 0f
                view.translationY = dp(16).toFloat()
                view.animate().alpha(1f).translationY(0f)
                    .setStartDelay(50L * i).setDuration(400L).start()
            }
        updateHeader()
    }

    private fun buildDrawer() {
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(40), dp(20), dp(16))
            setBackgroundColor(Color.argb(242, 8, 14, 32))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        drawer.addView(TextView(this).apply {
            text = "All Apps"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        drawerSearch = EditText(this).apply {
            hint = "Search apps"
            setHintTextColor(Color.argb(170, 255, 255, 255))
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = glass(26, 52)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    filterDrawer(s?.toString() ?: "")
                }
                override fun beforeTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
                override fun onTextChanged(
                    s: CharSequence?, a: Int, b: Int, c: Int
                ) {}
            })
        }
        drawer.addView(drawerSearch)
        drawerGrid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(14)
            horizontalSpacing = dp(10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = dp(14) }
            setOnItemClickListener { _, _, pos, _ ->
                drawerApps.getOrNull(pos)?.let { launch(it) }
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                drawerApps.getOrNull(pos)?.let { showAppMenu(it) }
                true
            }
        }
        drawer.addView(drawerGrid)
        drawer.addView(Button(this).apply {
            text = "Close"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = glass(22, 52)
            setOnClickListener { closeDrawer() }
        })
        frame.addView(drawer)
    }

    private fun openDrawer() {
        if (Prefs.dangerLockActive(this)) return
        drawerOpen = true
        filterDrawer(drawerSearch.text.toString())
        drawer.visibility = View.VISIBLE
        drawer.alpha = 0f
        drawer.animate().alpha(1f).setDuration(220L).start()
    }

    private fun closeDrawer() {
        drawerOpen = false
        drawer.visibility = View.GONE
    }

    private fun filterDrawer(query: String) {
        val q = query.trim().lowercase()
        drawerApps = if (q.isEmpty()) allApps
            else allApps.filter { it.label.lowercase().contains(q) }
        drawerGrid.adapter = HomeAdapter(drawerApps)
    }

    private fun dockButton(
        label: String,
        iconRes: Int,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        text = label
        textSize = 11.5f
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

    private fun launchByIntent(intent: Intent, label: String) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot open $label", Toast.LENGTH_SHORT)
                .show()
        }
    }

    private fun launchPackageOrIntent(
        pkg: String,
        fallback: Intent,
        label: String
    ) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { startActivity(launch); return } catch (ignored: Exception) {}
        }
        launchByIntent(fallback, label)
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
        // Danger: no widgets/drawer/search/dock/menu. Toggles stay.
        searchPill.visibility = if (danger) View.GONE else View.VISIBLE
        dock.visibility = if (danger) View.GONE else View.VISIBLE
        pageDots.visibility = if (danger) View.GONE else View.VISIBLE
        widgetsScroll.visibility =
            if (!danger && widgetsBox.childCount > 0) View.VISIBLE
            else View.GONE
        if (danger && drawerOpen) closeDrawer()
    }

    private fun loadApps() {
        Thread {
            var loadedHome: List<HomeApp> = emptyList()
            var loadedAll: List<HomeApp> = emptyList()
            try {
                val danger = Prefs.dangerLockActive(this)
                val blocked = Prefs.blockedPackages(this)
                val favorites = Prefs.launcherFavorites(this)
                val all = AppListLoader.load(this, false, emptySet())
                    .filter { it.hasLauncher && it.packageName != packageName }
                    .sortedBy { it.label.lowercase() }
                loadedAll = all
                    .filter { !blocked.contains(it.packageName) }
                    .map {
                        HomeApp(it.label, it.packageName,
                            AppListLoader.icon(this, it.packageName))
                    }
                val chosen = when {
                    danger -> all.filter {
                        Prefs.dangerWhitelist(this).contains(it.packageName)
                    }
                    favorites.isNotEmpty() -> all.filter {
                        favorites.contains(it.packageName) &&
                            !blocked.contains(it.packageName)
                    }
                    else -> all.filter {
                        !blocked.contains(it.packageName)
                    }.take(16)
                }
                loadedHome = chosen.map {
                    HomeApp(it.label, it.packageName,
                        AppListLoader.icon(this, it.packageName))
                }
            } catch (e: Exception) {
                Prefs.recordError(this, "homeLoadApps", e)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                apps = loadedHome
                allApps = loadedAll
                grid.adapter = HomeAdapter(apps)
                if (drawerOpen) filterDrawer(drawerSearch.text.toString())
                updateHeader()
            }
        }.start()
    }

    private fun launch(app: HomeApp) {
        try {
            if (Prefs.blockedPackages(this).contains(app.pkg) &&
                Prefs.isProtectionEnabled(this)
            ) {
                Toast.makeText(this, "This app is blocked.",
                    Toast.LENGTH_SHORT).show()
                return
            }
            val intent = packageManager.getLaunchIntentForPackage(app.pkg)
            if (intent == null) {
                Toast.makeText(this, "Cannot open " + app.label,
                    Toast.LENGTH_SHORT).show()
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Prefs.recordError(this, "homeLaunch", e)
        }
    }

    // ------------------------------------------------------ long-press menus

    private fun showHomeMenu() {
        val items = arrayOf(
            "Add Widget", "Wallpaper", "Choose favorite apps",
            "Home settings"
        )
        AlertDialog.Builder(this)
            .setTitle("Home")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showWidgetPicker()
                    1 -> {
                        val next = (Prefs.wallpaperStyle(this) + 1) % 5
                        Prefs.setWallpaperStyle(this, next)
                        applyWallpaper()
                        Toast.makeText(this, "Wallpaper changed",
                            Toast.LENGTH_SHORT).show()
                    }
                    2 -> startActivity(
                        Intent(this, AppPickerActivity::class.java)
                            .putExtra("mode", "launcher")
                    )
                    3 -> openSettings()
                }
            }
            .show()
    }

    private fun showAppMenu(app: HomeApp) {
        if (Prefs.dangerLockActive(this)) return
        val favorites = Prefs.launcherFavorites(this)
        val favLabel = if (favorites.contains(app.pkg))
            "Remove from favorites" else "Add to favorites"
        val items = arrayOf("App info", favLabel, "Block app")
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> try {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(Uri.parse("package:" + app.pkg))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) {
                        Toast.makeText(this, "Cannot open App info",
                            Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        val set = Prefs.launcherFavorites(this)
                        if (set.contains(app.pkg)) set.remove(app.pkg)
                        else set.add(app.pkg)
                        Prefs.setLauncherFavorites(this, set)
                        loadApps()
                    }
                    2 -> {
                        val set = Prefs.blockedPackages(this)
                        set.add(app.pkg)
                        Prefs.setBlockedPackages(this, set)
                        Toast.makeText(this, app.label + " blocked",
                            Toast.LENGTH_SHORT).show()
                        loadApps()
                    }
                }
            }
            .show()
    }

    private fun openSettings() {
        if (!Prefs.hasPin(this)) {
            startActivity(Intent(this, MainActivity::class.java))
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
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
                    Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT)
                        .show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------- widgets

    private fun restoreWidgets() {
        widgetsBox.removeAllViews()
        val validIds = mutableListOf<Int>()
        for (id in Prefs.widgetIds(this)) {
            try {
                val info = widgetManager.getAppWidgetInfo(id)
                if (info == null) {
                    try { widgetHost.deleteAppWidgetId(id) }
                    catch (ignored: Exception) {}
                    continue
                }
                addWidgetView(id, info)
                validIds.add(id)
            } catch (e: Exception) {
                Prefs.recordError(this, "widgetRestore", e)
            }
        }
        if (validIds.size != Prefs.widgetIds(this).size) {
            Prefs.setWidgetIds(this, validIds)
        }
        updateHeader()
    }

    private fun addWidgetView(id: Int, info: AppWidgetProviderInfo) {
        try {
            val hostView: AppWidgetHostView =
                widgetHost.createView(this, id, info)
            hostView.setAppWidget(id, info)
            hostView.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(150)
            ).apply { bottomMargin = dp(10) }
            hostView.background = glass(20, 40)
            hostView.isLongClickable = true
            hostView.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Remove widget?")
                    .setMessage("This widget will be removed from Home.")
                    .setPositiveButton("Remove") { _, _ ->
                        removeWidget(id, hostView)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
            widgetsBox.addView(hostView)
        } catch (e: Exception) {
            // A bad widget must never crash the launcher.
            Prefs.recordError(this, "widgetCreateView", e)
            Toast.makeText(this, "Widget could not be loaded",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun removeWidget(id: Int, view: View) {
        try { widgetHost.deleteAppWidgetId(id) } catch (ignored: Exception) {}
        widgetsBox.removeView(view)
        Prefs.setWidgetIds(this, Prefs.widgetIds(this).filter { it != id })
        updateHeader()
    }

    private fun showWidgetPicker() {
        try {
            val providers = widgetManager.installedProviders
                .sortedBy { it.loadLabel(packageManager).lowercase() }
            if (providers.isEmpty()) {
                Toast.makeText(this, "No widgets available",
                    Toast.LENGTH_SHORT).show()
                return
            }
            val labels = providers.map {
                it.loadLabel(packageManager) + "  (" +
                    it.provider.packageName + ")"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Add Widget")
                .setItems(labels) { _, which ->
                    bindWidget(providers[which])
                }
                .show()
        } catch (e: Exception) {
            Prefs.recordError(this, "widgetPicker", e)
            Toast.makeText(this, "Widgets could not be loaded",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun bindWidget(info: AppWidgetProviderInfo) {
        try {
            val id = widgetHost.allocateAppWidgetId()
            pendingWidgetId = id
            pendingWidgetInfo = info
            val allowed = try {
                widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)
            } catch (e: Exception) {
                false
            }
            if (allowed) {
                configureOrFinishWidget(id, info)
            } else {
                val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER,
                        info.provider)
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_BIND_WIDGET)
            }
        } catch (e: Exception) {
            Prefs.recordError(this, "widgetBind", e)
            Toast.makeText(this, "Widget could not be added",
                Toast.LENGTH_SHORT).show()
        }
    }

    private fun configureOrFinishWidget(
        id: Int,
        info: AppWidgetProviderInfo
    ) {
        val configure: ComponentName? = info.configure
        if (configure != null) {
            try {
                val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                    .setComponent(configure)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_CONFIGURE_WIDGET)
                return
            } catch (e: Exception) {
                Prefs.recordError(this, "widgetConfigure", e)
            }
        }
        finishWidget(id, info)
    }

    private fun finishWidget(id: Int, info: AppWidgetProviderInfo) {
        addWidgetView(id, info)
        val ids = Prefs.widgetIds(this).toMutableList()
        if (!ids.contains(id)) ids.add(id)
        Prefs.setWidgetIds(this, ids)
        pendingWidgetId = -1
        pendingWidgetInfo = null
        updateHeader()
        Toast.makeText(this, "Widget added. Long-press it to remove.",
            Toast.LENGTH_SHORT).show()
    }

    private fun cancelPendingWidget() {
        if (pendingWidgetId > 0) {
            try { widgetHost.deleteAppWidgetId(pendingWidgetId) }
            catch (ignored: Exception) {}
        }
        pendingWidgetId = -1
        pendingWidgetInfo = null
    }

    @Deprecated("Widget bind/configure results")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        val id = pendingWidgetId
        val info = pendingWidgetInfo
        if (id <= 0 || info == null) return
        when (requestCode) {
            REQ_BIND_WIDGET -> {
                if (resultCode == Activity.RESULT_OK) {
                    configureOrFinishWidget(id, info)
                } else {
                    cancelPendingWidget()
                    Toast.makeText(this, "Widget permission not granted",
                        Toast.LENGTH_SHORT).show()
                }
            }
            REQ_CONFIGURE_WIDGET -> {
                if (resultCode == Activity.RESULT_OK) {
                    finishWidget(id, info)
                } else {
                    cancelPendingWidget()
                }
            }
        }
    }

    private inner class HomeAdapter(
        private val items: List<HomeApp>
    ) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): HomeApp = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val cell = (convertView as? LinearLayout) ?: LinearLayout(
                this@HomeLauncherActivity
            ).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(12), dp(6), dp(10))
                background = glass(18, 36)
                addView(ImageView(this@HomeLauncherActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                })
                addView(TextView(this@HomeLauncherActivity).apply {
                    gravity = Gravity.CENTER
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    maxLines = 2
                    setPadding(0, dp(5), 0, 0)
                })
            }
            val app = items[position]
            val icon = cell.getChildAt(0) as ImageView
            val label = cell.getChildAt(1) as TextView
            if (app.icon != null) icon.setImageDrawable(app.icon)
            else icon.setImageResource(R.drawable.ic_shield)
            label.text = app.label
            return cell
        }
    }

    companion object {
        private const val WIDGET_HOST_ID = 1024
        private const val REQ_BIND_WIDGET = 4201
        private const val REQ_CONFIGURE_WIDGET = 4202
    }
}
