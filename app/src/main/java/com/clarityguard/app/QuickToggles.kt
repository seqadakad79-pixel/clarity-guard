package com.clarityguard.app

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * In-app Quick Toggles (v1.3.5): Mobile Data / Wi-Fi, Bluetooth, Torch
 * and brightness, shown on the Danger screen and the launcher home so
 * the blocked notification shade is never needed for these.
 *
 * Honest platform limits: a normal app cannot toggle mobile data or
 * airplane mode directly. The route is the system Internet panel
 * (Settings.Panel.ACTION_INTERNET_CONNECTIVITY, API 29+) — a small
 * system panel, not full Settings. Prefs.grantPanelGrace() is set
 * before opening it so the accessibility shade/settings block never
 * collapses this panel, while full Settings stays blocked in Danger.
 * Brightness adjusts this window only (no WRITE_SETTINGS permission).
 */
object QuickToggles {

    private var torchOn = false
    private var torchCameraId: String? = null

    /** Builds the toggle row + brightness slider as one glass card. */
    fun build(activity: Activity): View {
        val palette = ThemeColors.palette(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.argb(46, 255, 255, 255))
                setStroke(dp(1), Color.argb(70, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(TextView(activity).apply {
            text = "QUICK TOGGLES"
            textSize = 11f
            letterSpacing = 0.12f
            setTextColor(ThemeColors.withAlpha(palette.light, 255))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        row.addView(toggleCell(activity, R.drawable.ic_data, "Mobile Data") {
            openInternetPanel(activity)
        })
        row.addView(toggleCell(activity, R.drawable.ic_wifi, "Wi-Fi") {
            openInternetPanel(activity)
        })
        row.addView(toggleCell(activity, R.drawable.ic_bluetooth, "Bluetooth") {
            toggleBluetooth(activity)
        })
        row.addView(toggleCell(activity, R.drawable.ic_torch, "Torch") {
            toggleTorch(activity)
        })
        card.addView(row)

        // Brightness (this window only; no special permission needed).
        val brightRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), 0)
        }
        brightRow.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_brightness)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        })
        val seek = SeekBar(activity).apply {
            max = 100
            progress = currentWindowBrightness(activity)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar?, value: Int, fromUser: Boolean
                ) {
                    if (!fromUser) return
                    try {
                        val lp = activity.window.attributes
                        lp.screenBrightness =
                            (value.coerceIn(3, 100)) / 100f
                        activity.window.attributes = lp
                    } catch (e: Exception) {
                        Prefs.recordError(activity, "brightness", e)
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        brightRow.addView(seek)
        brightRow.addView(TextView(activity).apply {
            text = "Brightness"
            textSize = 12f
            setTextColor(Color.WHITE)
        })
        card.addView(brightRow)
        return card
    }

    private fun toggleCell(
        activity: Activity,
        iconRes: Int,
        label: String,
        onClick: () -> Unit
    ): View {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val palette = ThemeColors.palette(activity)
        val cell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(dp(4), 0, dp(4), 0) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(38, 255, 255, 255))
                setStroke(dp(1), ThemeColors.withAlpha(palette.light, 90))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        cell.addView(ImageView(activity).apply {
            setImageResource(iconRes)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        })
        cell.addView(TextView(activity).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, dp(5), 0, 0)
        })
        return cell
    }

    private fun currentWindowBrightness(activity: Activity): Int {
        val b = activity.window.attributes.screenBrightness
        return if (b in 0.03f..1f) (b * 100).toInt() else 70
    }

    /**
     * System Internet panel (mobile data + Wi-Fi switches). This is a
     * system panel, not full Settings; panel grace stops our own
     * shade/settings block from collapsing it during Danger.
     */
    fun openInternetPanel(activity: Activity) {
        Prefs.grantPanelGrace(activity)
        val candidates = mutableListOf<Intent>()
        if (Build.VERSION.SDK_INT >= 29) {
            candidates.add(
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            )
            candidates.add(Intent(Settings.Panel.ACTION_WIFI))
        }
        // Older / OEM fallback: Wi-Fi settings page (guarded; during
        // Danger the panel grace lets this page through, nothing else).
        candidates.add(Intent(Settings.ACTION_WIFI_SETTINGS))
        candidates.add(Intent(Settings.ACTION_DATA_ROAMING_SETTINGS))
        for (intent in candidates) {
            try {
                activity.startActivity(intent)
                return
            } catch (e: Exception) {
                // Try the next route.
            }
        }
        Toast.makeText(
            activity,
            "Internet panel is not available on this phone.",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleBluetooth(activity: Activity) {
        try {
            if (Build.VERSION.SDK_INT >= 31 &&
                activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                activity.requestPermissions(
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 4101
                )
                Toast.makeText(
                    activity,
                    "Allow Bluetooth permission, then tap Bluetooth again.",
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            val manager = activity.getSystemService(Context.BLUETOOTH_SERVICE)
                as? BluetoothManager
            val adapter: BluetoothAdapter? = manager?.adapter
            if (adapter == null) {
                Toast.makeText(activity, "Bluetooth is not available.",
                    Toast.LENGTH_SHORT).show()
                return
            }
            @Suppress("DEPRECATION")
            val ok = if (adapter.isEnabled) adapter.disable() else adapter.enable()
            Toast.makeText(
                activity,
                when {
                    !ok -> "Bluetooth could not be changed here."
                    adapter.isEnabled -> "Bluetooth turning off"
                    else -> "Bluetooth turning on"
                },
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: SecurityException) {
            Toast.makeText(
                activity, "Bluetooth permission is needed.",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Prefs.recordError(activity, "bluetoothToggle", e)
        }
    }

    private fun toggleTorch(activity: Activity) {
        try {
            val cm = activity.getSystemService(Context.CAMERA_SERVICE)
                as CameraManager
            val id = torchCameraId ?: cm.cameraIdList.firstOrNull { camId ->
                val chars = cm.getCameraCharacteristics(camId)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }?.also { torchCameraId = it }
            if (id == null) {
                Toast.makeText(activity, "Torch is not available.",
                    Toast.LENGTH_SHORT).show()
                return
            }
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
            Toast.makeText(
                activity,
                if (torchOn) "Torch on" else "Torch off",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            torchOn = false
            Prefs.recordError(activity, "torchToggle", e)
            Toast.makeText(activity, "Torch could not be changed.",
                Toast.LENGTH_SHORT).show()
        }
    }
}
