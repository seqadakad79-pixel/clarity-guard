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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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
    fun build(activity: Activity, flatTiles: Boolean = false, compact: Boolean = false): View {
        val palette = ThemeColors.palette(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            // ColorOS quick-settings style on Danger page 2: flat dark
            // card, no glass/gradient. Launcher keeps the glass card.
            background = if (flatTiles) null else GradientDrawable().apply {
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
        if (!compact) card.addView(TextView(activity).apply {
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
        val dataLabel = arrayOf<TextView?>(null)
        val wifiLabel = arrayOf<TextView?>(null)
        row.addView(toggleCell(activity, R.drawable.ic_data, "Mobile Data", flatTiles) {
            toggleMobileData(activity)
            refreshStates(activity, dataLabel[0], wifiLabel[0])
        }.also { dataLabel[0] = it.findViewWithTag<TextView>("toggleLabel") })
        row.addView(toggleCell(activity, R.drawable.ic_wifi, "Wi-Fi", flatTiles) {
            toggleWifi(activity)
            refreshStates(activity, dataLabel[0], wifiLabel[0])
        }.also { wifiLabel[0] = it.findViewWithTag<TextView>("toggleLabel") })
        refreshStates(activity, dataLabel[0], wifiLabel[0])
        // Keep On/Off state fresh while the screen is open.
        val refresher = object : Runnable {
            override fun run() {
                if (activity.isFinishing || activity.isDestroyed) return
                refreshStates(activity, dataLabel[0], wifiLabel[0])
                Handler(Looper.getMainLooper()).postDelayed(this, 2_000L)
            }
        }
        Handler(Looper.getMainLooper()).postDelayed(refresher, 2_000L)
        val btLabel = arrayOf<TextView?>(null)
        val torchLabel = arrayOf<TextView?>(null)
        row.addView(toggleCell(activity, R.drawable.ic_bluetooth, "Bluetooth", flatTiles) {
            toggleBluetooth(activity)
            btLabel[0]?.text = "Bluetooth\n" +
                if (bluetoothOn(activity)) "Off" else "On"
        }.also { btLabel[0] = it.findViewWithTag<TextView>("toggleLabel") })
        btLabel[0]?.text = "Bluetooth\n" +
            if (bluetoothOn(activity)) "On" else "Off"
        row.addView(toggleCell(activity, R.drawable.ic_torch, "Light", flatTiles) {
            toggleTorch(activity)
            torchLabel[0]?.text = "Light\n" + if (torchOn) "On" else "Off"
        }.also { torchLabel[0] = it.findViewWithTag<TextView>("toggleLabel") })
        torchLabel[0]?.text = "Light\n" + if (torchOn) "On" else "Off"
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
        if (!compact) card.addView(brightRow)
        return card
    }

    private fun toggleCell(
        activity: Activity,
        iconRes: Int,
        label: String,
        flatTiles: Boolean = false,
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
                cornerRadius = dp(18).toFloat()
                if (flatTiles) {
                    // ColorOS tile: flat #1C1C1E rounded square.
                    setColor(Color.parseColor("#1C1C1E"))
                } else {
                    setColor(Color.argb(38, 255, 255, 255))
                    setStroke(dp(1), ThemeColors.withAlpha(palette.light, 90))
                }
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
            tag = "toggleLabel"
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

    /** Live On/Off state under Mobile Data / Wi-Fi, like the Torch. */
    private fun refreshStates(
        activity: Activity, dataLabel: TextView?, wifiLabel: TextView?
    ) {
        try {
            dataLabel?.text =
                "Mobile Data\n" + if (mobileDataOn(activity)) "On" else "Off"
            wifiLabel?.text =
                "Wi-Fi\n" + if (wifiOn(activity)) "On" else "Off"
        } catch (e: Exception) {
            // State text is cosmetic; never crash the Danger screen.
        }
    }

    fun mobileDataOn(activity: Activity): Boolean {
        return try {
            val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } catch (e: Exception) {
            false
        }
    }

    fun wifiOn(activity: Activity): Boolean {
        return try {
            val wm = activity.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as WifiManager
            wm.isWifiEnabled
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Mobile Data like the Torch (v1.3.6): a normal app cannot toggle
     * mobile data directly, so one tap opens the system Internet panel
     * (exempt from Danger blocking) and the accessibility service
     * auto-clicks the Mobile data switch, then returns here. If the
     * auto-click cannot find the switch, the panel stays open for a
     * manual tap — it is never blocked.
     */
    fun toggleMobileData(activity: Activity) {
        Prefs.grantDataToggleIntent(activity)
        openInternetPanel(activity)
        Toast.makeText(
            activity,
            if (mobileDataOn(activity)) "Turning mobile data off"
            else "Turning mobile data on",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** Wi-Fi: direct toggle before Android 10, system panel after. */
    fun toggleWifi(activity: Activity) {
        if (Build.VERSION.SDK_INT < 29) {
            try {
                val wm = activity.applicationContext
                    .getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wm.isWifiEnabled = !wm.isWifiEnabled
                Toast.makeText(
                    activity,
                    if (wm.isWifiEnabled) "Wi-Fi on" else "Wi-Fi off",
                    Toast.LENGTH_SHORT
                ).show()
                return
            } catch (e: Exception) {
                Prefs.recordError(activity, "wifiToggle", e)
            }
        }
        Prefs.grantPanelGrace(activity)
        try {
            activity.startActivity(Intent(Settings.Panel.ACTION_WIFI))
            return
        } catch (e: Exception) {
            // Fall through to the internet panel.
        }
        openInternetPanel(activity)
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

    fun bluetoothOn(activity: Activity): Boolean = try {
        val manager = activity.getSystemService(Context.BLUETOOTH_SERVICE)
            as? BluetoothManager
        manager?.adapter?.isEnabled == true
    } catch (e: Exception) {
        false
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
