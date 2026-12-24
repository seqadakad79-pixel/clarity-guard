package com.clarityguard.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Admin panel link (v2.6, Sakib): unlock requests, user
 * registration, admin-approved unlock, contact admin.
 *
 * API contract (JSON, no libraries):
 *   POST /register.php       {device_id,name,phone,model,app_version}
 *   POST /unlock-request.php {device_id,reason,remaining_ms}
 *   GET  /status.php?device_id=...   -> {unlock:true/false}
 *   POST /heartbeat.php      {device_id,app_version,danger_active,
 *                         remaining_ms}
 *
 * Panel hosted on InfinityFree (v2.7):
 * dangerguard.infinityfreeapp.com. Every call fails
 * gracefully offline - the user is told to call/WhatsApp.
 */
object AdminApi {
    const val ADMIN_API_BASE = "https://dangerguard.infinityfreeapp.com/api"
    const val ADMIN_PHONE_DISPLAY = "01773827246"
    const val ADMIN_PHONE_INTL = "+8801773827246"
    const val WHATSAPP_PKG = "com.whatsapp"

    /** Stable per-device id: SHA-256 of ANDROID_ID (never raw). */
    fun deviceId(ctx: Context): String {
        val raw = try {
            Settings.Secure.getString(
                ctx.contentResolver, Settings.Secure.ANDROID_ID
            ) ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(("dangerguard:$raw").toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    /** Short code the user can read out / send on WhatsApp. */
    fun deviceCode(ctx: Context): String =
        deviceId(ctx).take(8).uppercase()

    private fun appVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            .versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun post(path: String, body: JSONObject): JSONObject? {
        val conn = URL(ADMIN_API_BASE + path).openConnection()
            as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "DangerGuard")
            conn.outputStream.use {
                it.write(body.toString().toByteArray())
            }
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader().readText()
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun get(path: String): JSONObject? {
        val conn = URL(ADMIN_API_BASE + path).openConnection()
            as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("User-Agent", "DangerGuard")
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader().readText()
            return if (text.isBlank()) null else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Register/refresh user info. Callback on background thread. */
    fun registerAsync(ctx: Context, done: ((Boolean) -> Unit)? = null) {
        val app = ctx.applicationContext
        Thread {
            val ok = try {
                post("/register.php", JSONObject().apply {
                    put("device_id", deviceId(app))
                    put("name", Prefs.userName(app))
                    put("phone", Prefs.userPhone(app))
                    put("model", Build.MANUFACTURER + " " + Build.MODEL)
                    put("app_version", appVersion(app))
                }) != null
            } catch (e: Exception) {
                false
            }
            if (ok) Prefs.markRegistered(app)
            done?.invoke(ok)
        }.start()
    }

    fun heartbeatAsync(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            try {
                val remaining = (Prefs.dangerEnd(app) -
                    System.currentTimeMillis()).coerceAtLeast(0L)
                post("/heartbeat.php", JSONObject().apply {
                    put("device_id", deviceId(app))
                    put("app_version", appVersion(app))
                    put("danger_active", Prefs.dangerActive(app))
                    put("remaining_ms", remaining)
                })
            } catch (e: Exception) {
                // Offline is normal; never disturb the user.
            }
        }.start()
    }

    /**
     * Send an unlock request to admin. Callback (background
     * thread) true = server accepted, false = offline/failed -
     * caller tells the user to call or WhatsApp instead.
     */
    fun unlockRequestAsync(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val ok = try {
                val remaining = (Prefs.dangerEnd(app) -
                    System.currentTimeMillis()).coerceAtLeast(0L)
                post("/unlock-request.php", JSONObject().apply {
                    put("device_id", deviceId(app))
                    put("reason", "Unlock requested from Danger screen")
                    put("remaining_ms", remaining)
                }) != null
            } catch (e: Exception) {
                false
            }
            done(ok)
        }.start()
    }

    /**
     * Poll admin decision. Callback (background thread) true only
     * when the server says unlock. Any failure = false (stay
     * locked; a network error must never unlock by itself).
     */
    fun pollUnlockAsync(ctx: Context, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val unlock = try {
                val q = URLEncoder.encode(deviceId(app), "UTF-8")
                get("/status.php?device_id=$q")?.optBoolean("unlock", false)
                    ?: false
            } catch (e: Exception) {
                false
            }
            done(unlock)
        }.start()
    }

    // ---- Contact admin (works with no server at all) ----
    fun callIntent(): Intent =
        Intent(Intent.ACTION_DIAL, Uri.parse("tel:$ADMIN_PHONE_INTL"))

    fun whatsAppIntent(ctx: Context): Intent {
        val remainingMin = ((Prefs.dangerEnd(ctx) -
            System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L)
        val text = "Assalamu alaikum, I need Danger Guard unlock. " +
            "Name: " + Prefs.userName(ctx).ifEmpty { "-" } +
            ", Device code: " + deviceCode(ctx) +
            ", Time remaining: " + remainingMin + " minute(s)."
        return Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "https://wa.me/8801773827246?text=" +
                    URLEncoder.encode(text, "UTF-8")
            )
        ).setPackage(WHATSAPP_PKG)
    }
}
