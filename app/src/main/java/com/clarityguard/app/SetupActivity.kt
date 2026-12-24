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
import android.widget.ProgressBar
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
    private lateinit var scroll: ScrollView
    private lateinit var bottomNav: LinearLayout
    private var durationMinutes = 60L
    private var tab = "home" // home | support | danger | profile
    private var guideIndex = 0
    private var guideDir = 1
    private var guideBox: LinearLayout? = null
    private var resumedOnce = false
    // v3.2 (Sakib): guide is STATIC - it changes only when the
    // user swipes or taps a dot. No auto-advance timer at all.
    private fun refreshGuide() {
        val box = guideBox ?: return
        if (tab != "home") return
        box.removeAllViews()
        box.addView(guideCarousel())
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (redirectIfDanger()) return
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(18))
        }
        scroll = ScrollView(this).apply {
            // v3.3 setup-video design: light blue-white home.
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#F2F8FF"),
                    Color.parseColor("#EAF2FF"),
                    Color.parseColor("#F3EFFF")
                )
            )
            isFillViewport = true
            addView(root)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
            setBackgroundColor(Color.WHITE)
            elevation = dp(10).toFloat()
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EEF5FF"))
            addView(scroll)
            addView(bottomNav)
        })
        build()
        // v3.6 (Sakib): check for update on EVERY app open so
        // the previous version can update from inside the app.
        // Foreground only, one small request; no background
        // load while Danger OFF, never during Danger.
        Updater.checkAsync(this) { found ->
            if (found == true) runOnUiThread { build() }
        }
        if (!Prefs.userAsked(this)) userInfoDialog(firstTime = true)
        // User opened the app: pre-solve server challenge so
        // Unlock Request does not time out later.
        AdminApi.prewarm(this)
        if (Prefs.adultBlock(this)) AdultBlock.ensureLoaded(this)
    }

    override fun onResume() {
        super.onResume()
        if (redirectIfDanger()) return
        if (Prefs.consumeAdminUnlockedMsg(this)) {
            toast("Unlocked by admin.")
        }
        // v3.2: no polling/network on resume while OFF.
        // resumePending only continues a user-started update.
        Updater.resumePending(this)
        if (::root.isInitialized && resumedOnce) build()
        resumedOnce = true
    }

    override fun onPause() {
        super.onPause()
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
        if (tab != "home") {
            tab = "home"
            build()
            scroll.scrollTo(0, 0)
            return
        }
        // Danger OFF: Back exits the app normally. If Danger Guard
        // is the default Home app, finishing would land back on
        // our own setup (Home route) - go to the other launcher.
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

    private fun goTab(t: String) {
        tab = t
        build()
        scroll.scrollTo(0, 0)
    }

    // ---- light realistic UI helpers (v3.0) ----
    private fun label(
        s: String, size: Float = 15f, bold: Boolean = false,
        color: Int = Color.parseColor("#111827")
    ): TextView = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        elevation = dp(3).toFloat()
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(Color.WHITE)
            setStroke(dp(1), Color.parseColor("#BFDBFE"))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(6), 0, dp(6)) }
    }

    private fun pressFx(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.97f).scaleY(0.97f)
                        .setDuration(90L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f)
                        .setDuration(140L).start()
            }
            false
        }
    }

    private fun button(s: String, primary: Boolean = false,
                       action: () -> Unit): View =
        TextView(this).apply {
            text = s
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isClickable = true
            setTextColor(
                if (primary) Color.WHITE
                else Color.parseColor("#1D4ED8")
            )
            background = if (primary) GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#0EA5E9"),
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = dp(18).toFloat() }
            else GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#60A5FA"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { setMargins(0, dp(5), 0, dp(5)) }
            pressFx(this)
            setOnClickListener { action() }
        }

    private fun checkRow(
        title: String, done: Boolean, hint: String, action: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            isClickable = true
            setOnClickListener { action() }
        }
        row.addView(label(if (done) "✓" else "○", 19f, bold = true,
            color = if (done) Color.parseColor("#059669")
                    else Color.parseColor("#DC2626")))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(label(title, 15f, bold = true))
        if (hint.isNotEmpty()) col.addView(
            label(hint, 12f, color = Color.parseColor("#6B7280"))
        )
        row.addView(col)
        row.addView(label("›", 22f,
            color = Color.parseColor("#9CA3AF")))
        return row
    }

    private fun header(): View {
        // v3.3 setup-video header: gradient shield logo,
        // "Danger" black + "Guard" blue, slogan under it.
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_logo)
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        nameRow.addView(label("Danger", 25f, bold = true,
            color = Color.parseColor("#0B1220")))
        nameRow.addView(label(" Guard", 25f, bold = true,
            color = Color.parseColor("#2563EB")))
        titles.addView(nameRow)
        titles.addView(label("Stay Focus Your Goal", 13f,
            color = Color.parseColor("#475569")))
        row.addView(titles)
        row.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_gear)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#BFDBFE"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            isClickable = true
            pressFx(this)
            setOnClickListener { goTab("profile") }
        })
        return row
    }

    private fun sectionTitle(s: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(8))
        }
        row.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#2563EB"))
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(22))
                .apply { setMargins(0, 0, dp(10), 0) }
        })
        row.addView(label(s, 19f, bold = true))
        row.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#D7DEEA"))
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
                .apply { setMargins(dp(14), 0, 0, 0) }
        })
        return row
    }

    // Swipeable guide carousel (v3.0): 4 guide cards, dots,
    // swipe left/right, gentle auto-advance on Home.
    private fun guideCarousel(): View {
        val allowed = Prefs.whitelist(this).size
        val acc = Util.accessibilityEnabled(this)
        data class Guide(
            val pill: String, val title: String, val sub: String,
            val btn: String, val icon: Int, val action: () -> Unit
        )
        val guides = listOf(
            Guide("SAFE FOCUS", "Stay Focus\nYour Goal",
                "Only your apps.", "Start Danger",
                R.drawable.ic_dg_shield_big) { goTab("danger") },
            Guide("ALLOWED APPS", "Choose Your\nApps",
                "$allowed selected", "Select Apps",
                R.drawable.ic_dg_apps) {
                startActivity(Intent(this, PickerActivity::class.java))
            },
            Guide("ADMIN UNLOCK", "Need Help?\nAsk Admin",
                AdminApi.ADMIN_PHONE_DISPLAY, "Unlock Request",
                R.drawable.ic_dg_unlock) { goTab("support") },
            Guide("PERMISSIONS", "Ready\nCheck",
                if (acc) "Accessibility ON" else "Setup needed",
                "Check Setup", R.drawable.ic_dg_perm) {
                goTab("profile")
            }
        )
        val g = guides[guideIndex % guides.size]
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(10), dp(16))
            elevation = dp(4).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#DBEAFE"),
                    Color.parseColor("#EDE9FE")
                )
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#93C5FD"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pillRow.addView(label(g.pill, 11f, bold = true,
            color = Color.parseColor("#374151")).apply {
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E0E9FF"))
            }
        })
        pillRow.addView(label("  ● LIVE", 11f, bold = true,
            color = Color.parseColor("#16A34A")))
        left.addView(pillRow)
        left.addView(label(g.title, 23f, bold = true).apply {
            setPadding(0, dp(10), 0, 0)
            setLineSpacing(0f, 1.08f)
        })
        left.addView(label(g.sub, 13f,
            color = Color.parseColor("#2563EB")))
        left.addView(TextView(this).apply {
            text = g.btn
            gravity = Gravity.CENTER
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            isClickable = true
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#0EA5E9"),
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = dp(18).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)
            ).apply {
                setMargins(0, dp(12), 0, 0)
                width = dp(158)
            }
            pressFx(this)
            setOnClickListener { g.action() }
        })
        banner.addView(left)
        banner.addView(ImageView(this).apply {
            setImageResource(g.icon)
            layoutParams = LinearLayout.LayoutParams(dp(134), dp(134))
        })
        // Swipe left/right to change guide card.
        val detector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent,
                    vx: Float, vy: Float
                ): Boolean {
                    if (e1 == null) return false
                    val dx = e2.x - e1.x
                    if (kotlin.math.abs(dx) > dp(48) &&
                        kotlin.math.abs(dx) > kotlin.math.abs(e2.y - e1.y)
                    ) {
                        guideDir = if (dx < 0) 1 else -1
                        guideIndex = (guideIndex + guideDir +
                            guides.size) % guides.size
                        refreshGuide()
                        return true
                    }
                    return false
                }
            })
        banner.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
        }
        banner.translationX = (guideDir * dp(36)).toFloat()
        banner.alpha = 0.35f
        banner.animate().translationX(0f).alpha(1f)
            .setDuration(260L).start()
        wrap.addView(banner)
        // Dots
        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, 0)
        }
        for (i in guides.indices) {
            dots.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(
                        if (i == guideIndex)
                            Color.parseColor("#2563EB")
                        else Color.parseColor("#CBD5E1")
                    )
                }
                layoutParams = LinearLayout.LayoutParams(
                    if (i == guideIndex) dp(22) else dp(8), dp(8)
                ).apply { setMargins(dp(3), 0, dp(3), 0) }
                isClickable = true
                setOnClickListener {
                    guideDir = if (i > guideIndex) 1 else -1
                    guideIndex = i
                    refreshGuide()
                }
            })
        }
        wrap.addView(dots)
        return wrap
    }

    private fun featureCard(
        icon: Int, pastel: String, title: String, sub: String,
        subColor: String, action: () -> Unit
    ): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
            elevation = dp(3).toFloat()
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#BFDBFE"))
            }
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
            pressFx(this)
            setOnClickListener { action() }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(ImageView(this).apply {
            setImageResource(icon)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(pastel))
            }
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68))
        })
        top.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        top.addView(label("›", 20f,
            color = Color.parseColor("#B6C0D2")))
        c.addView(top)
        c.addView(label(title, 16f, bold = true).apply {
            setPadding(0, dp(14), 0, 0)
            maxLines = 1
        })
        c.addView(label(sub, 12f,
            color = Color.parseColor(subColor)).apply {
            maxLines = 1
        })
        return c
    }

    private fun featureRow(a: View, b: View): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(a)
            addView(b)
        }

    private fun build() {
        guideBox = null
        root.removeAllViews()
        renderBottomNav()
        root.addView(header())
        // Update banner: only when a newer release exists.
        Updater.pendingUpdate(this)?.let { (tag, _) ->
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(13), dp(16), dp(13))
                isClickable = true
                elevation = dp(4).toFloat()
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        Color.parseColor("#0EA5E9"),
                        Color.parseColor("#2563EB"),
                        Color.parseColor("#7C3AED")
                    )
                ).apply { cornerRadius = dp(20).toFloat() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(10)) }
                pressFx(this)
                setOnClickListener { Updater.startUpdate(this@MainActivity) { build() } }
            }
            banner.addView(label(
                "Update available: v" +
                    Updater.currentVersionName(this) +
                    "  ->  v" + tag.removePrefix("v"),
                16f, bold = true, color = Color.WHITE))
            val pct = Updater.downloadPercent
            val status = label(
                if (pct in 0..99) "Downloading... $pct%"
                else if (pct == 100)
                    "Downloaded - tap Install"
                else "Tap Update - downloads inside the app",
                13f, color = Color.WHITE)
            banner.addView(status)
            if (pct in 0..100) {
                banner.addView(ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal)
                    .apply {
                        max = 100; progress = pct
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(8)).apply {
                            setMargins(0, dp(8), 0, 0) }
                    })
            }
            banner.addView(TextView(this).apply {
                text = if (pct in 0..99) "Downloading $pct%"
                    else "Update now"
                gravity = Gravity.CENTER
                textSize = 15f
                setTextColor(Color.parseColor("#1D4ED8"))
                setPadding(dp(18), dp(9), dp(18), dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setColor(Color.WHITE)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(10), 0, 0) }
            })
            root.addView(banner)
        }
        when (tab) {
            "danger" -> buildDanger()
            "support" -> buildSupport()
            "profile" -> buildProfile()
            else -> buildHome()
        }
        root.addView(label("Created by Ruhan", 12f,
            color = Color.parseColor("#9AA6BA")).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(4))
        })
    }

    private fun buildHome() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        guideBox = box
        box.addView(guideCarousel())
        root.addView(box)
        root.addView(sectionTitle("Features"))
        val allowed = Prefs.whitelist(this).size
        val acc = Util.accessibilityEnabled(this)
        val who = Prefs.userName(this)
        val upd = Updater.pendingUpdate(this)
        root.addView(featureRow(
            featureCard(R.drawable.ic_dg_danger, "#FEE2E2",
                "Danger Mode", "Focus lock", "#DC2626") {
                goTab("danger")
            },
            featureCard(R.drawable.ic_dg_apps, "#DBEAFE",
                "Allowed Apps", "$allowed selected", "#2563EB") {
                startActivity(Intent(this, PickerActivity::class.java))
            }
        ))
        root.addView(featureRow(
            featureCard(R.drawable.ic_dg_perm, "#D1FAE5",
                "Permissions",
                if (acc) "Ready" else "Setup needed",
                if (acc) "#059669" else "#DC2626") {
                goTab("profile")
            },
            featureCard(R.drawable.ic_dg_unlock, "#CCFBF1",
                "Admin Unlock", "Request help", "#0D9488") {
                goTab("support")
            }
        ))
        root.addView(featureRow(
            featureCard(R.drawable.ic_dg_widget, "#EDE9FE",
                "Widgets", "Home screen", "#7C3AED") {
                Widgets.startPick(this, Widgets.host(this))
            },
            featureCard(R.drawable.ic_dg_profile, "#FFE4E6",
                "My Info",
                if (who.isEmpty()) "Set profile" else who,
                "#E11D48") {
                userInfoDialog(firstTime = false)
            }
        ))
        val adultOn = Prefs.adultBlock(this)
        root.addView(featureRow(
            featureCard(R.drawable.ic_dg_danger,
                if (adultOn) "#FEE2E2" else "#E5E7EB",
                "Adult Block",
                if (adultOn) "ON - 5.1M sites" else "OFF",
                if (adultOn) "#DC2626" else "#6B7280") {
                Prefs.setAdultBlock(this, !adultOn)
                DangerService.wakeAdult()
                toast(if (!adultOn)
                    "Adult Block ON" else "Adult Block OFF")
                build()
            },
            featureCard(R.drawable.ic_dg_support, "#E0F2FE",
                "Support", AdminApi.ADMIN_PHONE_DISPLAY,
                "#0284C7") {
                goTab("support")
            }
        ))
        root.addView(featureRow(
            featureCard(R.drawable.ic_dg_update, "#DBEAFE",
                "Update",
                if (upd != null) upd.first + " available" else "v3.8",
                "#2563EB") {
                if (upd != null)
                    Updater.startUpdate(this) { build() }
                else {
                    toast("Checking for update...")
                    Updater.checkAsync(this) { found ->
                        runOnUiThread {
                            when (found) {
                                true -> build()
                                false -> toast(
                                    "Danger Guard is up to date.")
                                null -> toast(
                                    "Could not check. " +
                                    "Check internet, try again.")
                            }
                        }
                    }
                }
            },
            featureCard(R.drawable.ic_dg_profile, "#FFE4E6",
                "Created by", "Ruhan", "#E11D48") {
                goTab("support")
            }
        ))
    }

    private fun buildDanger() {
        root.addView(sectionTitle("Danger Mode"))
        val danger = card()
        if (!Util.accessibilityEnabled(this)) {
            danger.addView(label(
                "Accessibility OFF - turn it on first.", 13f,
                bold = true, color = Color.parseColor("#DC2626")))
            danger.addView(button("Open Accessibility") {
                openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            })
        }
        val allowed = Prefs.whitelist(this).size
        danger.addView(button("Allowed Apps  •  $allowed selected") {
            startActivity(Intent(this, PickerActivity::class.java))
        })
        danger.addView(label("Duration", 15f, bold = true))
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
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                    .apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
                pressFx(this)
                setOnClickListener {
                    durationMinutes = mins
                    build()
                }
                background = if (durationMinutes == mins)
                    GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(
                            Color.parseColor("#0EA5E9"),
                            Color.parseColor("#2563EB"),
                            Color.parseColor("#7C3AED")
                        )
                    ).apply { cornerRadius = dp(16).toFloat() }
                else GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#60A5FA"))
                }
                setTextColor(
                    if (durationMinutes == mins) Color.WHITE
                    else Color.parseColor("#1D4ED8")
                )
            })
        }
        danger.addView(presets)
        val etMinutes = EditText(this).apply {
            hint = "Minutes (max 1440)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(durationMinutes.toString())
            setPadding(dp(16), dp(13), dp(16), dp(13))
            textSize = 15f
            setTextColor(Color.parseColor("#111827"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#2F80ED"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(6), 0, dp(6)) }
        }
        danger.addView(etMinutes)
        danger.addView(switchRow(
            "Allow SMS app", Prefs.allowSms(this)
        ) { Prefs.setAllowSms(this, it) })
        danger.addView(button(
            if (Prefs.hasPin(this)) "Change PIN" else "Set PIN"
        ) { pinDialog(setNew = true) })
        danger.addView(button("Start Danger", primary = true) {
            val mins = etMinutes.text.toString().toLongOrNull()
                ?: durationMinutes
            if (mins > 1440L) {
                toast("Maximum is 1440 minutes (24 hours).")
                etMinutes.setText("1440")
            }
            startFlow(mins.coerceIn(1L, 1440L))
        })
        danger.addView(label("No exit until timer ends.", 12f,
            color = Color.parseColor("#6B7280")).apply {
            gravity = Gravity.CENTER
        })
        root.addView(danger)
    }

    private fun buildSupport() {
        root.addView(sectionTitle("Support"))
        val contact = card()
        val who = Prefs.userName(this)
        contact.addView(label("Admin", 17f, bold = true))
        contact.addView(label(
            (if (who.isEmpty()) "Info not set" else who) +
                "  •  " + AdminApi.deviceCode(this) +
                "\n" + AdminApi.ADMIN_PHONE_DISPLAY,
            13f, color = Color.parseColor("#6B7280")
        ))
        contact.addView(button("Unlock Request", primary = true) {
            toast("Sending unlock request... please wait")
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
        contact.addView(button("My info") {
            userInfoDialog(firstTime = false)
        })
        root.addView(contact)
    }

    private fun buildProfile() {
        root.addView(sectionTitle("Profile"))
        val info = card()
        val who = Prefs.userName(this)
        val phone = Prefs.userPhone(this)
        info.addView(label(
            if (who.isEmpty()) "Info not set" else who,
            17f, bold = true))
        info.addView(label(
            (if (phone.isEmpty()) AdminApi.ADMIN_PHONE_DISPLAY
             else phone) + "  •  " + AdminApi.deviceCode(this),
            13f, color = Color.parseColor("#6B7280")))
        info.addView(label(diagnosticsLine(), 11f,
            color = Color.parseColor("#9AA6BA")))
        info.addView(button("My info") {
            userInfoDialog(firstTime = false)
        })
        root.addView(info)

        root.addView(sectionTitle("Permissions"))
        val perm = card()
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
            "Device Admin", Util.isDeviceAdmin(this),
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
        perm.addView(button("Widget") {
            Widgets.startPick(this, Widgets.host(this))
        })
        perm.addView(button("Notifications") {
            try {
                startActivity(Intent(
                    "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                toast("Allow Danger Guard to show notifications " +
                    "on the Danger screen. Calls/SMS always come through.")
            } catch (e: Exception) {
                toast("Settings > Notifications > Notification access")
            }
        })
        perm.addView(button(
            if (Prefs.hasPin(this)) "Change PIN" else "Set PIN"
        ) { pinDialog(setNew = true) })
        root.addView(perm)
    }

    private fun renderBottomNav() {
        if (!::bottomNav.isInitialized) return
        bottomNav.removeAllViews()
        val items = listOf(
            Triple("home", "HOME", R.drawable.ic_dg_home),
            Triple("support", "Support", R.drawable.ic_dg_support),
            Triple("danger", "Danger", R.drawable.ic_dg_danger),
            Triple("profile", "Profile", R.drawable.ic_dg_profile)
        )
        for ((key, text, icon) in items) {
            val selected = tab == key
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(dp(4), dp(5), dp(4), dp(4))
                background = if (selected) GradientDrawable().apply {
                    cornerRadius = dp(22).toFloat()
                    setColor(Color.parseColor("#E0EAFF"))
                } else null
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(3), 0, dp(3), 0) }
                pressFx(this)
                setOnClickListener { goTab(key) }
            }
            item.addView(ImageView(this).apply {
                setImageResource(icon)
                alpha = if (selected) 1f else 0.72f
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            })
            item.addView(label(text, 11f, bold = selected,
                color = if (selected)
                    Color.parseColor("#2563EB")
                else Color.parseColor("#64748B")).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(1), 0, 0)
            })
            bottomNav.addView(item)
        }
    }

    private fun switchRow(
        title: String, checked: Boolean, onChange: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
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
        return "v3.8  •  Accessibility $acc  •  Adult " +
            (if (Prefs.adultBlock(this)) "ON" else "OFF") +
            " blocked " + Prefs.adultBlockedCount(this) +
            "  •  " + AdultBlock.state() +
            (if (Prefs.adultDiag(this).isEmpty()) ""
             else "\nAdult last: " + Prefs.adultDiag(this)) +
            (if (Prefs.unlockDiag(this).isEmpty()) ""
             else "\nUnlock last: " + Prefs.unlockDiag(this)) +
            (if (Prefs.lastError(this).isEmpty()) ""
             else "\n" + Prefs.lastError(this))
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
        // v3.3: setup-video frame design - logo, Danger(black)
        // Guard(blue), slogan, white card inputs with blue
        // outline. English UI (Bangla was video captions only).
        fun input(hintText: String, value: String, phone: Boolean) =
            EditText(this).apply {
                hint = hintText
                setText(value)
                if (phone) inputType = InputType.TYPE_CLASS_PHONE
                textSize = 16f
                setTextColor(Color.parseColor("#0B1220"))
                setHintTextColor(Color.parseColor("#94A3B8"))
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#2F80ED"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(4), 0, dp(10)) }
            }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(18), dp(24), dp(6))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#F2F8FF"),
                    Color.parseColor("#EEF4FF")
                )
            )
        }
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_logo)
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76))
        })
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        nameRow.addView(label("Danger", 24f, bold = true,
            color = Color.parseColor("#0B1220")))
        nameRow.addView(label(" Guard", 24f, bold = true,
            color = Color.parseColor("#2563EB")))
        box.addView(nameRow)
        box.addView(label("Stay Focus Your Goal", 13f,
            color = Color.parseColor("#475569")).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
        })
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#BFDBFE"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        form.addView(label("Your name", 13f,
            color = Color.parseColor("#475569")))
        val etName = input("Your name", Prefs.userName(this), false)
        form.addView(etName)
        form.addView(label("Mobile number", 13f,
            color = Color.parseColor("#475569")))
        val etPhone = input(
            "Mobile number", Prefs.userPhone(this), true
        )
        form.addView(etPhone)
        box.addView(form)
        box.addView(label(
            "Device code: " + AdminApi.deviceCode(this), 11f,
            color = Color.parseColor("#94A3B8")
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        val builder = AlertDialog.Builder(this)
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
            textSize = 16f
            setTextColor(Color.parseColor("#0B1220"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#2F80ED"))
            }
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

/** Allowed-apps picker: tabs (All / Selected / System),
 *  swipe or tap, 4-column light grid, real icons, minimal text. */
class PickerActivity : Activity() {

    private lateinit var gridBox: LinearLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var countLine: TextView
    private var apps: List<Util.AppInfo> = emptyList()
    private var query = ""
    private val searchHandler =
        android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRender = Runnable { render() }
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
                    Color.parseColor("#F2F8FF"),
                    Color.parseColor("#EAF2FF"),
                    Color.parseColor("#F5F3FF"),
                    Color.parseColor("#FFFFFF")
                )
            )
        }
        root.addView(TextView(this).apply {
            text = "Allowed Apps"
            textSize = 28f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#111827"))
        })
        countLine = TextView(this).apply {
            text = "Loading apps…"
            textSize = 12f
            setTextColor(Color.parseColor("#6B7280"))
            setPadding(0, 4, 0, 14)
        }
        root.addView(countLine)
        // Minimal search: icon + short hint, glass pill.
        root.addView(EditText(this).apply {
            hint = "⌕  Search apps..."
            setTextColor(Color.parseColor("#111827"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            textSize = 15f
            setPadding(42, 30, 42, 30)
            background = GradientDrawable().apply {
                cornerRadius = 44f
                setColor(Color.WHITE)
                setStroke(2, Color.parseColor("#BFDBFE"))
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(
                    s: android.text.Editable?
                ) {
                    query = s?.toString()?.lowercase()?.trim() ?: ""
                    // v3.2 debounce: render() rebuilds every cell;
                    // per-keystroke renders froze low-end phones.
                    searchHandler.removeCallbacks(searchRender)
                    searchHandler.postDelayed(searchRender, 250L)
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
                    Color.parseColor("#0EA5E9"),
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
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
            val loaded = try {
                Util.installedApps(this, true)
            } catch (e: Exception) {
                Prefs.recordError(this, "pickerLoad", e)
                emptyList()
            }
            runOnUiThread {
                if (!isFinishing) {
                    apps = loaded
                    render()
                }
            }
        }.start()
    }

    private fun tabApps(selected: Set<String>): List<Util.AppInfo> {
        val base = when (tab) {
            1 -> apps.filter { selected.contains(it.pkg) }
            2 -> apps.filter { it.system }
            else -> apps.filter { !it.system }.ifEmpty { apps }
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
                    else Color.parseColor("#334155")
                )
                elevation = if (active) 14f else 0f
                background = if (active) GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        Color.parseColor("#0EA5E9"),
                        Color.parseColor("#2563EB"),
                        Color.parseColor("#7C3AED")
                    )
                ).apply { cornerRadius = 42f }
                else GradientDrawable().apply {
                    cornerRadius = 42f
                    setColor(Color.parseColor("#E8EEF7"))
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
        countLine.text = apps.size.toString() + " apps  •  " +
            selected.size.toString() + " selected"
        gridBox.removeAllViews()
        if (shown.isEmpty()) {
            gridBox.addView(TextView(this).apply {
                text = if (tab == 1) "Nothing selected yet"
                       else "No apps"
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.parseColor("#9CA3AF"))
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
                // v3.2: no per-cell elevation - hundreds of
                // shadow layers in a ScrollView = scroll hang.
                background = GradientDrawable().apply {
                    cornerRadius = 44f
                    if (isSel) {
                        setColor(Color.parseColor("#E7FBEF"))
                        setStroke(3, Color.parseColor("#22C55E"))
                    } else {
                        setColor(Color.WHITE)
                        setStroke(2, Color.parseColor("#E2E8F0"))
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
            run {
                iconWrap.addView(TextView(this).apply {
                    text = if (isSel) "✓" else "○"
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setTypeface(
                        typeface, android.graphics.Typeface.BOLD
                    )
                    setTextColor(
                        if (isSel) Color.WHITE
                        else Color.parseColor("#94A3B8")
                    )
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(
                            if (isSel) Color.parseColor("#22C55E")
                            else Color.WHITE
                        )
                        setStroke(
                            3,
                            if (isSel) Color.WHITE
                            else Color.parseColor("#CBD5E1")
                        )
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
                setTextColor(Color.parseColor("#111827"))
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
                    Color.parseColor("#070B2E"),
                    Color.parseColor("#160B3A"),
                    Color.parseColor("#2A0A4A")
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
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_logo)
            layoutParams = LinearLayout.LayoutParams(220, 220)
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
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
                    Color.parseColor("#0EA5E9"),
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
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
        // v3.2: service is fully stopped while OFF; wake it now.
        DangerService.wake()
        NotifService.refreshNow()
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
