package com.clarityguard.app

import android.content.Context

/**
 * Bundled adult-domain blocklist.
 *
 * Source: StevenBlack/hosts "porn-only" extension (MIT), downloaded
 * 2026-12-24, domains extracted and de-duplicated into
 * assets/adult_domains.txt (sorted, one domain per line).
 *
 * Loaded lazily on a background thread into a sorted array; lookups use
 * binary search with progressive subdomain stripping, so memory stays
 * modest (~77k short strings) and no HashSet overhead is needed.
 */
object DomainBlocklist {

    /** Exact number of domains in the bundled asset. */
    const val DOMAIN_COUNT = 76837

    @Volatile
    private var domains: Array<String>? = null

    @Volatile
    private var loading = false

    fun isLoaded(): Boolean = domains != null

    /** Starts loading on a background thread if not already loaded. */
    fun preload(ctx: Context) {
        if (domains != null || loading) return
        loading = true
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val list = ArrayList<String>(DOMAIN_COUNT)
                appCtx.assets.open("adult_domains.txt").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val d = line.trim()
                        if (d.isNotEmpty()) list.add(d)
                    }
                }
                list.sort()
                domains = list.toTypedArray()
            } catch (e: Exception) {
                Prefs.recordError(appCtx, "DomainBlocklist", e)
            } finally {
                loading = false
            }
        }.start()
    }

    /**
     * True if [host] or any parent domain of it is on the blocklist.
     * Returns false while the list is still loading (keyword rules still
     * apply in that window).
     */
    fun isBlocked(hostRaw: String): Boolean {
        val arr = domains ?: return false
        var host = hostRaw.lowercase().trim()
            .removePrefix("www.")
            .substringBefore(":")
            .trimEnd('.')
        if (host.isEmpty() || !host.contains('.')) return false
        while (true) {
            if (arr.binarySearch(host) >= 0) return true
            val dot = host.indexOf('.')
            if (dot < 0) return false
            host = host.substring(dot + 1)
            if (!host.contains('.')) return false
        }
    }

    private val hostRegex = Regex(
        """(?i)\b((?:[a-z0-9-]+\.)+(?:com|net|org|xxx|porn|sex|adult|tube|video|site|online|xyz|top|club|live|stream|cam|io|me|co|info|biz|tv|cc|mobi|asia|in|bd))\b"""
    )

    /**
     * Scans visible window text (address bar, page title, links) for a
     * blocked domain. Returns the matched host or null.
     */
    fun findBlockedInText(text: String): String? {
        if (domains == null) return null
        val sample = if (text.length > 6000) text.substring(0, 6000) else text
        for (m in hostRegex.findAll(sample)) {
            val host = m.groupValues[1]
            if (isBlocked(host)) return host.lowercase()
        }
        return null
    }
}
