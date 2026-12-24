package com.clarityguard.app

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Switch
import android.widget.TextView

/**
 * Dynamic accent color system (v1.3).
 *
 * The user picks one of five accent palettes in Settings. The choice is
 * stored in [Prefs.accentTheme] and applied programmatically when a screen
 * is created: hero gradient, primary/soft buttons (tagged "primary" /
 * "soft" in layouts), every Switch, section headers (tagged "section")
 * and the status bar. Changing the accent recreates MainActivity, so the
 * whole UI recolors. Works on Android 10 (Oppo A31) — no Material You
 * dependency; values-v31 only supplies matching system colors on newer
 * devices.
 */
object ThemeColors {

    data class Palette(
        val name: String,
        val primary: Int,
        val dark: Int,
        val light: Int,
        val soft: Int
    )

    val palettes: List<Palette> = listOf(
        Palette("Blue", 0xFF0B5ED7.toInt(), 0xFF062F6E.toInt(), 0xFF35A0F5.toInt(), 0xFFE8F1FD.toInt()),
        Palette("Green", 0xFF0E7A4F.toInt(), 0xFF06402A.toInt(), 0xFF1DB954.toInt(), 0xFFE6F7EE.toInt()),
        Palette("Violet", 0xFF6D28D9.toInt(), 0xFF3B1478.toInt(), 0xFF9D6BFF.toInt(), 0xFFEFE9FF.toInt()),
        Palette("Orange", 0xFFEA6A00.toInt(), 0xFF7A3400.toInt(), 0xFFFF9E3D.toInt(), 0xFFFFF0E0.toInt()),
        Palette("Pink", 0xFFD81B60.toInt(), 0xFF6E0B32.toInt(), 0xFFF06292.toInt(), 0xFFFCE4EC.toInt())
    )

    fun palette(ctx: Context): Palette =
        palettes[Prefs.accentTheme(ctx).coerceIn(0, palettes.lastIndex)]

    /** Color with a replaced alpha channel (0-255). */
    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /** Diagonal hero gradient: dark -> primary -> light. */
    fun heroGradient(p: Palette, cornerRadiusPx: Float): GradientDrawable {
        val d = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.dark, p.primary, p.light)
        )
        d.cornerRadius = cornerRadiusPx
        return d
    }

    /** Full-bleed gradient for headers / block screen. */
    fun screenGradient(p: Palette): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.dark, p.primary)
        )

    private fun pillShape(fill: Int, radiusPx: Float, strokeColor: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.setColor(fill)
        d.cornerRadius = radiusPx
        if (strokeColor != 0) d.setStroke(2, strokeColor)
        return d
    }

    /** Accent gradient pill button with a light ripple. */
    fun primaryButtonDrawable(p: Palette, radiusPx: Float): RippleDrawable {
        val shape = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(p.primary, p.light)
        )
        shape.cornerRadius = radiusPx
        return RippleDrawable(
            ColorStateList.valueOf(0x40FFFFFF), shape, null
        )
    }

    /** Soft tinted pill button with an accent ripple. */
    fun softButtonDrawable(p: Palette, radiusPx: Float): RippleDrawable {
        val shape = pillShape(p.soft, radiusPx, withAlpha(p.primary, 90))
        return RippleDrawable(
            ColorStateList.valueOf(withAlpha(p.primary, 40)), shape, null
        )
    }

    /** Soft circular tint behind a feature icon. */
    fun circleDrawable(p: Palette): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(p.soft)
        return d
    }

    /** Accent swatch circle, with a ring when selected. */
    fun swatchDrawable(p: Palette, selected: Boolean): GradientDrawable {
        val d = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(p.light, p.primary)
        )
        d.shape = GradientDrawable.OVAL
        if (selected) d.setStroke(6, p.dark)
        return d
    }

    /** Tints a Switch thumb/track with the accent. */
    fun applySwitch(sw: Switch, p: Palette) {
        sw.thumbTintList = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(p.primary, Color.WHITE)
        )
        sw.trackTintList = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(withAlpha(p.light, 115), withAlpha(0xFF8A97A5.toInt(), 90))
        )
    }

    /**
     * Applies the accent to a whole screen: status bar, hero/header
     * gradient (views tagged "hero"), primary/soft buttons, section
     * headers and all switches. Safe to call after setContentView.
     */
    fun applyAccent(activity: Activity) {
        val p = palette(activity)
        try {
            activity.window.statusBarColor = p.dark
        } catch (e: Exception) {
            // Status bar tinting is cosmetic; never crash for it.
        }
        val root = activity.window.decorView
        val radius = 28f * activity.resources.displayMetrics.density
        val heroRadius = 24f * activity.resources.displayMetrics.density
        walk(root) { view ->
            when (view.tag) {
                "hero" -> view.background = heroGradient(p, heroRadius)
                "heroFlat" -> view.background = screenGradient(p)
                "primary" -> if (view is Button) {
                    view.background = primaryButtonDrawable(p, radius)
                    view.setTextColor(Color.WHITE)
                }
                "soft" -> if (view is Button) {
                    view.background = softButtonDrawable(p, radius)
                    view.setTextColor(p.primary)
                }
                "section" -> if (view is TextView) view.setTextColor(p.primary)
            }
            if (view is Switch) applySwitch(view, p)
        }
    }

    private fun walk(view: View, action: (View) -> Unit) {
        action(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), action)
            }
        }
    }
}
