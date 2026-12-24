package com.clarityguard.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.security.MessageDigest
import java.util.Arrays

/**
 * v3.7 Adult Site Block (Sakib: all adult sites blocked).
 *
 * Source list: 5,164,573 domains merged from public lists
 * (StevenBlack, OISD NSFW, UT1, HaGeZi, Block List Project),
 * reduced to 1,173,915 registrable domains - suffix matching
 * covers every subdomain, so all 5.16M are covered. Stored as
 * sorted SHA-256/32 hashes, delta+varint, base64 asset
 * (~2.3 MB decoded) instead of 127 MB of text. Loaded lazily
 * on first browser check, binary searched after that.
 * Keyword fallback catches new adult domains not in the list.
 */
object AdultBlock {
    @Volatile private var hashes: IntArray? = null
    @Volatile private var loading = false

    private val BROWSERS = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
        "org.mozilla.firefox", "org.mozilla.firefox_beta",
        "org.mozilla.focus", "com.opera.browser",
        "com.opera.mini.native", "com.opera.touch",
        "com.brave.browser", "com.microsoft.emmx",
        "com.sec.android.app.sbrowser", "com.duckduckgo.mobile.android",
        "com.vivaldi.browser", "org.torproject.torbrowser",
        "com.kiwibrowser.browser", "com.UCMobile.intl",
        "com.mi.globalbrowser", "com.huawei.browser",
        "com.coloros.browser", "com.heytap.browser",
        "com.oppo.browser", "com.vivo.browser",
        "com.samsung.android.app.sbrowser",
        "com.google.android.apps.chrome",
        "com.android.browser", "org.chromium.chrome",
        "com.heytap.browser", "com.coloros.browser",
        "com.oppo.browser", "com.realme.browser",
        "com.transsion.phoenix", "com.cloudmosa.puffinFree",
        "com.yandex.browser", "com.ecosia.android",
        "com.startpage.app", "org.mozilla.fenix"
    )

    fun isBrowser(pkg: String): Boolean {
        if (pkg in BROWSERS) return true
        val p = pkg.lowercase()
        return p.contains("browser") || p.contains("chrome") ||
            p.contains("firefox") || p.contains("opera") ||
            p.contains("brave")
    }

    /** Address-bar view ids across browsers. */
    val URL_IDS = listOf(
        "com.android.chrome:id/url_bar",
        "com.chrome.beta:id/url_bar",
        "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
        "org.mozilla.firefox:id/url_bar_title",
        "com.opera.browser:id/url_field",
        "com.brave.browser:id/url_bar",
        "com.microsoft.emmx:id/url_bar",
        "com.sec.android.app.sbrowser:id/location_bar_edit_text",
        "com.duckduckgo.mobile.android:id/omnibarTextInput",
        "com.vivaldi.browser:id/url_bar",
        "com.kiwibrowser.browser:id/url_bar",
        "com.mi.globalbrowser:id/url_bar",
        "com.coloros.browser:id/url_bar",
        "com.heytap.browser:id/url_bar",
        "com.coloros.browser:id/address_bar",
        "com.heytap.browser:id/address_bar",
        "com.oppo.browser:id/url_bar",
        "com.android.chrome:id/omnibox_text",
        "com.brave.browser:id/omnibox_text"
    )

    private val DOMAIN_RE = Regex(
        """(?i)\b(?:https?://)?(?:www\.)?([a-z0-9][a-z0-9-]*\.)+[a-z]{2,24}\b"""
    )

    fun extractHost(text: String): String? =
        extractHosts(text).firstOrNull()

    /** ALL hosts in a text (v3.8: checking only the first
     *  domain missed the adult one behind ad/link domains). */
    fun extractHosts(text: String): List<String> {
        val out = ArrayList<String>()
        for (m in DOMAIN_RE.findAll(text.trim())) {
            var h = m.value.lowercase()
            h = h.removePrefix("https://")
                .removePrefix("http://")
            h = h.substringBefore('/').substringBefore('?')
                .substringBefore(':').trimEnd('.')
            if (h.contains('.') && h !in out) out.add(h)
            if (out.size >= 12) break
        }
        return out
    }

    /** Diagnostics state for setup screen. */
    fun state(): String = when {
        hashes != null -> "list ready " + (hashes?.size ?: 0)
        loading -> "list loading"
        else -> "list not loaded"
    }

    private val KEYWORDS = setOf(
        "porn", "porno", "xxx", "hentai", "xvideos", "xnxx",
        "pornhub", "redtube", "youporn", "xhamster", "brazzers",
        "onlyfans", "chaturbate", "stripchat", "camgirl",
        "sexvideo", "sexvideos", "adultvideo", "nsfw"
    )

    private fun keywordHit(host: String): Boolean {
        for (label in host.split('.')) {
            if (label in KEYWORDS) return true
            for (tok in label.split('-')) if (tok in KEYWORDS) return true
            if (label.contains("porn") || label.contains("hentai") ||
                label.contains("xvideos") || label.contains("xnxx")
            ) return true
        }
        return false
    }

    private val TWO_LEVEL = setOf(
        "co.uk", "org.uk", "com.bd", "com.br", "co.in", "com.au",
        "net.au", "co.jp", "com.mx", "com.tr", "co.za", "com.pk",
        "com.np", "com.lk", "com.ar", "com.co", "com.eg", "com.ng",
        "com.ph", "com.vn", "com.my", "com.sg", "com.hk", "com.tw",
        "co.kr", "co.id", "com.ua", "com.pl"
    )

    /** Suffix candidates: full host down to registrable domain. */
    private fun suffixes(host: String): List<String> {
        val p = host.split('.')
        val min = if (p.size >= 3 &&
            (p[p.size - 2] + "." + p[p.size - 1]) in TWO_LEVEL
        ) 3 else 2
        val out = ArrayList<String>()
        for (i in 0..(p.size - min)) out.add(p.drop(i).joinToString("."))
        return out
    }

    private fun hash32(s: String): Int {
        val d = MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(Charsets.UTF_8))
        return ((d[0].toInt() and 0xff) shl 24) or
            ((d[1].toInt() and 0xff) shl 16) or
            ((d[2].toInt() and 0xff) shl 8) or
            (d[3].toInt() and 0xff)
    }

    fun ensureLoaded(ctx: Context) {
        if (hashes != null || loading) return
        loading = true
        Thread {
            try {
                val b64 = ctx.assets.open("adult_hashes.b64")
                    .readBytes()
                val raw = Base64.decode(b64, Base64.DEFAULT)
                val list = ArrayList<Int>(1_200_000)
                var prev = 0
                var i = 0
                while (i < raw.size) {
                    var shift = 0
                    var delta = 0
                    while (true) {
                        val b = raw[i++].toInt() and 0xff
                        delta = delta or ((b and 0x7f) shl shift)
                        if (b and 0x80 == 0) break
                        shift += 7
                    }
                    prev += delta
                    list.add(prev)
                }
                val arr = IntArray(list.size)
                // Stored sign-bit-flipped so decoded array is
                // signed-sorted for binarySearch.
                for (j in list.indices) {
                    arr[j] = list[j] xor Int.MIN_VALUE
                }
                hashes = arr
            } catch (e: Exception) {
                Prefs.recordError(ctx, "adultLoad", e)
            } finally {
                loading = false
            }
        }.start()
    }

    fun isBlocked(ctx: Context, host: String): Boolean {
        val h = host.lowercase().removePrefix("www.")
        if (keywordHit(h)) return true
        val arr = hashes
        if (arr == null) {
            ensureLoaded(ctx)
            return false
        }
        for (s in suffixes(h)) {
            if (Arrays.binarySearch(arr, hash32(s)) >= 0) return true
        }
        return false
    }
}

/** Full-screen block page shown over the browser. */
class AdultBlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = intent?.getStringExtra("host") ?: ""
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#0B1026"),
                    Color.parseColor("#1E1B4B")
                )
            )
        }
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_dg_logo)
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96))
        })
        root.addView(TextView(this).apply {
            text = "Adult Site Blocked"
            textSize = 28f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = host
            textSize = 15f
            setTextColor(Color.parseColor("#93C5FD"))
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Stay Focus Your Goal"
            textSize = 17f
            setTextColor(Color.parseColor("#C4B5FD"))
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(28))
        })
        root.addView(Button(this).apply {
            text = "Go Back"
            textSize = 16f
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#2563EB"),
                    Color.parseColor("#7C3AED")
                )
            ).apply { cornerRadius = dp(28).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            )
            setOnClickListener { finish() }
        })
        root.addView(TextView(this).apply {
            text = "Created by Ruhan"
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        })
        setContentView(root)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finish()
    }
}
