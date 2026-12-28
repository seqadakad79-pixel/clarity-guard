package com.clarityguard.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Daily App Time block screen (v2.3.1, optional feature). Shown when
 * an app reaches its daily use limit while Danger Lock is OFF.
 * Only that app is blocked until midnight; Home and every other
 * app stay usable. During Danger Lock the Danger screen is used
 * instead (DangerService), never this screen.
 */
class DailyLimitActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: ""
        val label = if (pkg.isEmpty()) "This app"
            else Util.appLabel(this, pkg)
        val limit = if (pkg.isEmpty()) 0
            else Prefs.dailyLimitMinutes(this, pkg)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(64, 64, 64, 64)
        }
        fun t(s: String, size: Float, bold: Boolean = false,
              color: Int = Color.WHITE) = TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 12, 0, 12)
        }
        root.addView(t("Daily limit reached", 26f, bold = true))
        root.addView(t(
            "$label has used its daily limit" +
                (if (limit > 0) " of $limit minute(s)" else "") +
                ".\nIt will be available again after midnight.",
            16f, color = Color.parseColor("#E8E8EA")
        ))
        root.addView(Button(this).apply {
            text = "Go to Home"
            isAllCaps = false
            textSize = 17f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 44f
                setColor(Color.parseColor("#0B5ED7"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 150
            ).apply { setMargins(0, 40, 0, 0) }
            setOnClickListener { goHome() }
        })
        root.addView(t("Stay Focus Your Goal", 14f, bold = true)
            .apply { setPadding(0, 36, 0, 0) })
        root.addView(t("Created by Ruhan", 11f, color =
            Color.parseColor("#8E8E93")))
        setContentView(root)
    }

    private fun goHome() {
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
        }
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goHome()
}
