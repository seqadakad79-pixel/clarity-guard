package com.clarityguard.app

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Quick toggles for the Danger screen (the shade is blocked, so Data /
 * Wi-Fi / Bluetooth / Light live here). Mobile data cannot be toggled
 * directly by a normal app: tapping Data opens the system Internet
 * panel (exempt from blocking) and the accessibility service
 * auto-clicks its data switch, so it feels like the Light toggle.
 */
object Toggles {

    private var torchOn = false
    private var lastTapAt = 0L

    private fun debounced(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastTapAt < 600L) return false
        lastTapAt = now
        return true
    }

    /**
     * Row of exactly 4 fixed rounded-square tiles (Data/Wi-Fi/BT/Light).
     * v2.1 fix: the old refresh replaced ONE tile with a whole new ROW,
     * nesting rows inside rows - tiles duplicated and squeezed into
     * ovals with wrapped text ("Bluet ooth"). Now each tile refreshes
     * its own state views in place; nothing is ever re-added.
     * Layout math (720px-wide Oppo A31, density ~2): page padding
     * 36px x2 + tile margins 8px x4 -> tile ~160px = 80dp wide,
     * fixed 92dp tall, 26dp icon, single-line 12sp label. No squeeze.
     */
    fun build(ctx: Context, compact: Boolean = false): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val defs = listOf(
            TileDef(R.drawable.ic_data, "Data", { dataOn(ctx) }) {
                openDataPanel(ctx)
            },
            TileDef(R.drawable.ic_wifi, "Wi-Fi", { wifiOn(ctx) }) {
                toggleWifi(ctx)
            },
            TileDef(R.drawable.ic_bluetooth, "BT", { btOn(ctx) }) {
                toggleBluetooth(ctx)
            },
            TileDef(R.drawable.ic_torch, "Light", { torchOn }) {
                toggleTorch(ctx)
            }
        )
        for (d in defs) {
            row.addView(
                tile(ctx, d),
                LinearLayout.LayoutParams(
                    0, Util.dp(ctx, 92), 1f
                ).apply {
                    val m = Util.dp(ctx, 4)
                    setMargins(m, m, m, m)
                }
            )
        }
        return row
    }

    private class TileDef(
        val iconRes: Int, val label: String,
        val state: () -> Boolean, val action: () -> Unit
    )

    private fun tile(ctx: Context, def: TileDef): View {
        val stateText = TextView(ctx).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(4, Util.dp(ctx, 10), 4, Util.dp(ctx, 8))
            isClickable = true
        }
        fun paint() {
            val on = try { def.state() } catch (e: Exception) { false }
            box.background = GradientDrawable().apply {
                cornerRadius = Util.dp(ctx, 20).toFloat()
                setColor(
                    if (on) Color.parseColor("#123B2A")
                    else Color.parseColor("#1C1C1E")
                )
            }
            stateText.text = if (on) "On" else "Off"
            stateText.setTextColor(
                if (on) Color.parseColor("#30D158")
                else Color.parseColor("#8E8E93")
            )
        }
        box.addView(ImageView(ctx).apply {
            setImageResource(def.iconRes)
            layoutParams = LinearLayout.LayoutParams(
                Util.dp(ctx, 28), Util.dp(ctx, 28)
            )
        })
        box.addView(TextView(ctx).apply {
            text = def.label
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        })
        box.addView(stateText)
        paint()
        box.setOnClickListener {
            if (debounced()) {
                def.action()
                // Refresh THIS tile only, in place (never rebuild rows).
                box.postDelayed({ paint() }, 700L)
                box.postDelayed({ paint() }, 1_800L)
            }
        }
        return box
    }

    /** Brightness slider (page 2). Needs write-settings permission. */
    fun brightness(ctx: Context): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        box.addView(TextView(ctx).apply {
            text = "Brightness"
            setTextColor(Color.WHITE)
            textSize = 13f
        })
        val bar = SeekBar(ctx).apply { max = 255 }
        try {
            bar.progress = Settings.System.getInt(
                ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128
            )
        } catch (e: Exception) {
        }
        bar.setOnSeekBarChangeListener(object :
            SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                s: SeekBar?, progress: Int, fromUser: Boolean
            ) {
                if (!fromUser) return
                try {
                    if (Settings.System.canWrite(ctx)) {
                        Settings.System.putInt(
                            ctx.contentResolver,
                            Settings.System.SCREEN_BRIGHTNESS,
                            progress.coerceIn(10, 255)
                        )
                    }
                } catch (e: Exception) {
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {
                if (!Settings.System.canWrite(ctx)) {
                    toast(ctx, "Allow modify system settings for brightness.")
                    try {
                        Prefs.grantPanelGrace(ctx)
                        ctx.startActivity(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) {
                    }
                }
            }
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(bar)
        return box
    }

    // ---- state ----
    fun dataOn(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
            as ConnectivityManager
        val net = cm.activeNetwork
        val caps = if (net == null) null else cm.getNetworkCapabilities(net)
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    } catch (e: Exception) {
        false
    }

    fun wifiOn(ctx: Context): Boolean = try {
        (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE)
            as WifiManager).isWifiEnabled
    } catch (e: Exception) {
        false
    }

    fun btOn(ctx: Context): Boolean = try {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE)
            as BluetoothManager
        bm.adapter?.isEnabled == true
    } catch (e: Exception) {
        false
    }

    // ---- actions ----
    private fun openDataPanel(ctx: Context) {
        // Exempt this panel from Danger blocking + arm auto-click.
        Prefs.grantPanelGrace(ctx)
        Prefs.grantDataIntent(ctx)
        try {
            val intent = if (Build.VERSION.SDK_INT >= 29) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (e: Exception) {
            toast(ctx, "Could not open the data panel.")
        }
    }

    private fun toggleWifi(ctx: Context) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Prefs.grantPanelGrace(ctx)
                ctx.startActivity(
                    Intent(Settings.Panel.ACTION_WIFI)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else {
                @Suppress("DEPRECATION")
                val wm = ctx.applicationContext
                    .getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wm.isWifiEnabled = !wm.isWifiEnabled
            }
        } catch (e: Exception) {
            toast(ctx, "Could not toggle Wi-Fi.")
        }
    }

    private fun toggleBluetooth(ctx: Context) {
        try {
            val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE)
                as BluetoothManager
            val adapter: BluetoothAdapter? = bm.adapter
            if (adapter == null) {
                toast(ctx, "Bluetooth is not available.")
                return
            }
            @Suppress("MissingPermission", "DEPRECATION")
            if (adapter.isEnabled) adapter.disable() else adapter.enable()
        } catch (e: Exception) {
            // Android 12+ may need BLUETOOTH_CONNECT granted.
            toast(ctx, "Allow Bluetooth permission to toggle Bluetooth.")
        }
    }

    private fun toggleTorch(ctx: Context) {
        try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE)
                as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(
                    android.hardware.camera2.CameraCharacteristics
                        .FLASH_INFO_AVAILABLE
                ) == true
            } ?: cm.cameraIdList.firstOrNull()
            if (id == null) {
                toast(ctx, "No flashlight on this phone.")
                return
            }
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
        } catch (e: Exception) {
            torchOn = false
            toast(ctx, "Could not toggle the light.")
        }
    }

    private fun toast(ctx: Context, msg: String) =
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
}
