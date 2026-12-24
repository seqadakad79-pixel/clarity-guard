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
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
    // v3.2: register/heartbeat throttles (were fired on every
    // MainActivity onCreate, each spawning a thread + network).
    @Volatile private var lastRegisterAt = 0L
    @Volatile private var lastHeartbeatAt = 0L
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

    @Volatile var lastError: String = ""
        private set
    @Volatile private var challengeCookie: String = ""
    // v3.5: ALL requests serialized on one lock. Before, prewarm
    // + 30s admin poll + heartbeat + unlock ran on separate
    // threads sharing challengeCookie/lastError: a poll could
    // overwrite the cookie mid-unlock or set lastError after a
    // successful unlock, and parallel challenge solves raced.
    private val requestLock = Any()
    @Volatile private var unlockInFlight = false

    /** Distinct, user-readable failure (v3.5): the toast must say
     *  WHAT failed, not a bare "failed". */
    fun errorText(): String = when {
        lastError == "no-internet" -> "No internet connection"
        lastError == "timeout" -> "Server timeout, try again"
        lastError == "ssl" -> "Secure connection failed"
        lastError == "challenge" -> "Server check failed, try again"
        lastError.startsWith("http-") ->
            "Server error " + lastError.removePrefix("http-")
        lastError.isEmpty() -> "Network error"
        else -> lastError
    }

    private fun hexBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) {
            hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }

    /** InfinityFree serves an AES JS challenge (aes.js) instead
     *  of JSON to non-browser clients: cookie value is
     *  AES-128-CBC-decrypt(c, key=a, iv=b), then reload ?i=1.
     *  v3.1: solve it natively and retry with the cookie -
     *  this was why Unlock Request always showed "failed". */
    private fun solveChallenge(html: String): String? = try {
        fun grab(name: String): String? =
            Regex(name + "\\s*=\\s*toNumbers\\(\\s*\"([0-9a-fA-F]+)\"")
                .find(html)?.groupValues?.get(1)
        val a = grab("a"); val b = grab("b"); val c = grab("c")
        val cookieName = Regex("document\\.cookie\\s*=\\s*\"([^=;\"]+)=")
            .find(html)?.groupValues?.get(1)
        if (a == null || b == null || c == null ||
            cookieName == null) null else {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(hexBytes(a), "AES"),
                IvParameterSpec(hexBytes(b))
            )
            val value = cipher.doFinal(hexBytes(c))
                .joinToString("") { "%02x".format(it) }
            "$cookieName=$value"
        }
    } catch (e: Exception) {
        null
    }

    // v3.2 timeout fix: InfinityFree challenge + slow mobile
    // network exceeded the old 12s timeout, and unlock did TWO
    // sequential requests (register, then unlock), each solving
    // the challenge because the cookie was memory-only.
    // Now: 30s timeout, cookie persisted in prefs, unlock first.
    private fun loadCookie(ctx: Context) {
        if (challengeCookie.isEmpty()) {
            challengeCookie = Prefs.challengeCookie(ctx)
        }
    }

    fun prewarm(ctx: Context) {
        // User opened the app: solve the InfinityFree challenge
        // in background so Unlock Request is instant later.
        // Never called from background/OFF load paths.
        val app = ctx.applicationContext
        Thread {
            try {
                if (unlockInFlight) return@Thread
                loadCookie(app)
                get(app, "/status.php?device_id=" +
                    URLEncoder.encode(deviceId(app), "UTF-8"),
                    timeoutMs = 8_000)
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun request(
        ctx: Context, method: String, path: String,
        body: JSONObject?, timeoutMs: Int = 30_000
    ): JSONObject? = synchronized(requestLock) {
        loadCookie(ctx)
        // v3.5, verified live against the panel 2026-12-25:
        // cookie-only POST works, cookie+?i=1 POST also works.
        // Order: (1) as-is with saved cookie, (2) fresh solved
        // cookie, still clean URL, (3) solved cookie + ?i=1
        // (the browser reload form), (4) one IO retry.
        var url = ADMIN_API_BASE + path
        var challengeRetries = 0
        var ioRetries = 0
        var attempt = 0
        val isUnlock = path.contains("unlock-request")
        while (attempt < 5) {
            // v3.8 ROOT CAUSE: background prewarm/poll/heartbeat
            // held requestLock for up to 5x30s, so Unlock sat
            // queued for minutes and looked "not going".
            // Background work aborts between attempts when an
            // unlock is waiting, and uses short timeouts.
            if (!isUnlock && unlockInFlight) return@synchronized null
            attempt++
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 11; " + Build.MODEL +
                        ") AppleWebKit/537.36 (KHTML, like Gecko) " +
                        "Chrome/120.0 Mobile Safari/537.36"
                )
                conn.setRequestProperty("Accept", "application/json")
                if (challengeCookie.isNotEmpty()) {
                    conn.setRequestProperty("Cookie", challengeCookie)
                }
                if (body != null) {
                    val bytes = body.toString().toByteArray()
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty(
                        "Content-Type", "application/json")
                    conn.outputStream.use { it.write(bytes) }
                }
                val code = conn.responseCode
                conn.getHeaderField("Set-Cookie")?.let { sc ->
                    val pair = sc.substringBefore(';').trim()
                    if (pair.contains('=') && !pair.endsWith("=")) {
                        challengeCookie = pair
                        Prefs.setChallengeCookie(ctx, pair)
                    }
                }
                val stream = if (code in 200..399) conn.inputStream
                             else conn.errorStream
                val text = stream?.bufferedReader()?.readText() ?: ""
                if (text.contains("slowAES.decrypt") ||
                    text.contains("/aes.js")) {
                    val solved = solveChallenge(text)
                    challengeRetries++
                    if (solved != null && challengeRetries <= 2) {
                        challengeCookie = solved
                        Prefs.setChallengeCookie(ctx, solved)
                        url = if (challengeRetries == 1)
                            ADMIN_API_BASE + path
                        else ADMIN_API_BASE + path +
                            (if (path.contains("?")) "&i=1" else "?i=1")
                        continue
                    }
                    lastError = "challenge"
                    Prefs.recordDiag(ctx, "admin $path challenge x" +
                        challengeRetries)
                    return@synchronized null
                }
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc != null && attempt < 4) {
                        // Keep method+body (InfinityFree reload
                        // redirect must not drop the POST).
                        url = if (loc.startsWith("http")) loc
                              else "https://dangerguard." +
                                  "infinityfreeapp.com" + loc
                        continue
                    }
                    lastError = "http-$code"
                    Prefs.recordDiag(ctx,
                        "admin $path redirect $code")
                    return@synchronized null
                }
                if (code !in 200..299) {
                    lastError = "http-$code"
                    Prefs.recordDiag(ctx, "admin $path HTTP $code")
                    return@synchronized null
                }
                val json = if (text.isBlank()) JSONObject()
                           else JSONObject(text)
                if (!json.optBoolean("ok", true)) {
                    lastError = json.optString("error", "server")
                    Prefs.recordDiag(ctx,
                        "admin $path server: $lastError")
                    return@synchronized null
                }
                lastError = ""
                return@synchronized json
            } catch (e: Exception) {
                lastError = when (e) {
                    is java.net.UnknownHostException -> "no-internet"
                    is java.net.SocketTimeoutException -> "timeout"
                    is javax.net.ssl.SSLException -> "ssl"
                    is java.net.ConnectException -> "no-internet"
                    else -> e.javaClass.simpleName
                }
                Prefs.recordDiag(ctx, "admin $path attempt " +
                    attempt + " " + lastError + ": " +
                    (e.message ?: ""))
                ioRetries++
                if (ioRetries > 1) return@synchronized null
                try {
                    Thread.sleep(1_000L)
                } catch (ignored: Exception) {
                }
            } finally {
                conn.disconnect()
            }
        }
        if (lastError.isEmpty()) lastError = "challenge"
        null
    }

    private fun post(
        ctx: Context, path: String, body: JSONObject,
        timeoutMs: Int = 20_000
    ): JSONObject? = request(ctx, "POST", path, body, timeoutMs)

    private fun get(
        ctx: Context, path: String, timeoutMs: Int = 30_000
    ): JSONObject? = request(ctx, "GET", path, null, timeoutMs)

    /** Register/refresh user info. Callback on background thread. */
    fun registerAsync(ctx: Context, done: ((Boolean) -> Unit)? = null) {
        val nowR = System.currentTimeMillis()
        if (done == null && nowR - lastRegisterAt < 600_000L) return
        lastRegisterAt = nowR
        val app = ctx.applicationContext
        Thread {
            val ok = try {
                post(app, "/register.php", JSONObject().apply {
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
        val nowH = System.currentTimeMillis()
        if (nowH - lastHeartbeatAt < 600_000L) return
        lastHeartbeatAt = nowH
        val app = ctx.applicationContext
        Thread {
            try {
                val remaining = (Prefs.dangerEnd(app) -
                    System.currentTimeMillis()).coerceAtLeast(0L)
                post(app, "/heartbeat.php", JSONObject().apply {
                    put("device_id", deviceId(app))
                    put("app_version", appVersion(app))
                    put("danger_active", Prefs.dangerActive(app))
                    put("remaining_ms", remaining)
                }, timeoutMs = 8_000)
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
        unlockInFlight = true
        Thread {
            val ok = try {
                // v3.2: unlock FIRST (panel auto-creates the
                // user row); register after, only if stale.
                // Old order doubled the wait and timed out.
                val remaining = (Prefs.dangerEnd(app) -
                    System.currentTimeMillis()).coerceAtLeast(0L)
                val sent = post(app, "/unlock-request.php",
                    JSONObject().apply {
                        put("device_id", deviceId(app))
                        put("reason",
                            "Unlock requested from Danger screen")
                        put("remaining_ms", remaining)
                    }) != null
                if (sent && System.currentTimeMillis() -
                    Prefs.registeredAt(app) > 86_400_000L) {
                    post(app, "/register.php", JSONObject().apply {
                        put("device_id", deviceId(app))
                        put("name", Prefs.userName(app))
                        put("phone", Prefs.userPhone(app))
                        put("model",
                            Build.MANUFACTURER + " " + Build.MODEL)
                        put("app_version", appVersion(app))
                    })
                    Prefs.markRegistered(app)
                }
                Prefs.recordUnlockDiag(app,
                    if (sent) "sent OK" else "failed: " + lastError)
                sent
            } catch (e: Exception) {
                Prefs.recordUnlockDiag(app,
                    "failed: " + e.javaClass.simpleName)
                false
            } finally {
                unlockInFlight = false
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
                if (unlockInFlight) false else {
                    val q = URLEncoder.encode(deviceId(app), "UTF-8")
                    get(app, "/status.php?device_id=$q",
                        timeoutMs = 8_000)
                        ?.optBoolean("unlock", false) ?: false
                }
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
