package com.clarityguard.app

import android.app.Activity
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.app.AlertDialog
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update (v2.5, Sakib): when a new version is released, the
 * old app shows an update notification and updates from it.
 * Source: GitHub Releases latest of seqadakad79-pixel/clarity-guard
 * (public repo, no token). Release contract: tag vX.Y and an APK
 * asset named danger-guard-vX.Y.apk.
 * v3.6: checks on EVERY app open (foreground only, one request,
 * concurrent calls deduped; manual Update tap forces a fresh
 * check). Never during Danger: check + notification defer until
 * Danger ends. Tap -> DownloadManager download -> install intent.
 * Honest limit: Android always asks the user to confirm install,
 * and "install unknown apps" must be allowed once for this app;
 * silent auto-update is impossible for a normal app.
 */
object Updater {
    private const val LATEST_URL =
        "https://api.github.com/repos/seqadakad79-pixel/" +
            "clarity-guard/releases/latest"
    @Volatile private var checking = false
    @Volatile var downloadPercent = -1 // -1 idle, 0..100 active
    private const val APK_MIME =
        "application/vnd.android.package-archive"

    private fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            .versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }

    /** Numeric compare of "2.10" vs "2.9"; leading v ignored. */
    fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v")
            .split(".").map { it.filter { c -> c.isDigit() }
                .toIntOrNull() ?: 0 }
        val a = parts(latest)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun currentVersionName(ctx: Context): String =
        currentVersion(ctx)

    /** Downloaded APK size in bytes if known, else 0. */
    fun pendingSize(ctx: Context): Long =
        Prefs.prefs(ctx).getLong("upd_size", 0L)

    /** (tag, apkUrl) if a newer release is known, else null. */
    fun pendingUpdate(ctx: Context): Pair<String, String>? {
        val p = Prefs.prefs(ctx)
        val tag = p.getString("upd_tag", "") ?: ""
        val url = p.getString("upd_url", "") ?: ""
        if (tag.isEmpty() || url.isEmpty()) return null
        return if (isNewer(tag, currentVersion(ctx))) tag to url
        else null
    }

    /**
     * v3.6: check on every app open. The old 12h throttle meant
     * a release published after the last check stayed invisible
     * for half a day, and even the manual Update tap was
     * throttled into a no-op. Now: foreground open = one fresh
     * GitHub request (concurrent calls deduped, nothing runs in
     * background while Danger OFF, nothing during Danger).
     * onResult: true = newer found, false = up to date,
     * null = check failed. Runs on a background thread.
     */
    fun checkAsync(
        ctx: Context,
        onResult: ((Boolean?) -> Unit)? = null
    ) {
        try {
            if (Prefs.dangerActive(ctx)) {
                onResult?.invoke(null); return
            }
            val app = ctx.applicationContext
            pendingUpdate(app)?.let { (tag, _) ->
                if (Prefs.prefs(app).getString("upd_notified", "")
                    != tag) notifyUpdate(app, tag)
            }
            synchronized(this) {
                if (checking) { onResult?.invoke(null); return }
                checking = true
            }
            Thread {
                var result: Boolean? = null
                try {
                    val conn = URL(LATEST_URL).openConnection()
                        as HttpURLConnection
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.setRequestProperty(
                        "Accept", "application/vnd.github+json")
                    conn.setRequestProperty(
                        "User-Agent", "DangerGuard-Updater")
                    if (conn.responseCode == 200) {
                        val json = JSONObject(conn.inputStream
                            .bufferedReader().readText())
                        val tag = json.optString("tag_name")
                        // Release contract: asset must be exactly
                        // danger-guard-vX.Y.apk for tag vX.Y.
                        val want = "danger-guard-" +
                            tag.removePrefix("v") + ".apk"
                        var apkUrl = ""; var size = 0L
                        var fallback = ""; var fbSize = 0L
                        val assets = json.optJSONArray("assets")
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.optJSONObject(i)
                                    ?: continue
                                val name = a.optString("name")
                                val url = a.optString(
                                    "browser_download_url")
                                if (url.isEmpty()) continue
                                if (name == want) {
                                    apkUrl = url
                                    size = a.optLong("size")
                                } else if (name.startsWith(
                                        "danger-guard") &&
                                    name.endsWith(".apk")) {
                                    fallback = url
                                    fbSize = a.optLong("size")
                                }
                            }
                        }
                        if (apkUrl.isEmpty()) {
                            apkUrl = fallback; size = fbSize
                        }
                        if (tag.isNotEmpty() &&
                            apkUrl.isNotEmpty()) {
                            Prefs.prefs(app).edit()
                                .putLong("upd_checked",
                                    System.currentTimeMillis())
                                .putString("upd_tag", tag)
                                .putString("upd_url", apkUrl)
                                .putLong("upd_size", size)
                                .apply()
                            result = isNewer(tag,
                                currentVersion(app))
                            if (result == true &&
                                !Prefs.dangerActive(app))
                                notifyUpdate(app, tag)
                        }
                    }
                } catch (e: Exception) {
                    result = null
                } finally {
                    checking = false
                    onResult?.invoke(result)
                }
            }.start()
        } catch (e: Exception) {
            checking = false
            onResult?.invoke(null)
        }
    }

    private fun notifyUpdate(ctx: Context, tag: String) {
        try {
            if (Prefs.dangerActive(ctx)) return
            val nm = ctx.getSystemService(
                Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    "updates", "App updates",
                    NotificationManager.IMPORTANCE_DEFAULT))
            }
            val open = PendingIntent.getActivity(
                ctx, 77,
                Intent(ctx, MainActivity::class.java)
                    .putExtra("show_update", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE)
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                android.app.Notification.Builder(ctx, "updates")
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(ctx)
            }
            val n = builder
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("Danger Guard update available")
                .setContentText(
                    "Version ${tag.removePrefix("v")} is ready. " +
                        "Tap to update.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(7701, n)
            Prefs.prefs(ctx).edit()
                .putString("upd_notified", tag).apply()
        } catch (e: Exception) {
        }
    }

    /**
     * User tapped Update (banner). Handles the one-time
     * "install unknown apps" permission, then downloads the APK;
     * UpdateReceiver opens the installer when it lands.
     */
    fun startUpdate(activity: Activity,
        onProgress: ((Int) -> Unit)? = null) {
        val pending = pendingUpdate(activity) ?: return
        if (Prefs.dangerActive(activity)) return
        val ver = pending.first.removePrefix("v")
        val sizeMb = pendingSize(activity) / 1048576.0
        val sizeText = if (sizeMb > 0)
            " (%.1f MB)".format(sizeMb) else ""
        AlertDialog.Builder(activity)
            .setTitle("Update Danger Guard?")
            .setMessage("Version $ver is ready$sizeText.\n\n" +
                "It downloads inside the app, then Android " +
                "asks you to tap Install. Your settings and " +
                "allowed apps stay.")
            .setPositiveButton("Update now") { _, _ ->
                if (Build.VERSION.SDK_INT >= 26 &&
                    !activity.packageManager
                        .canRequestPackageInstalls()) {
                    Prefs.prefs(activity).edit()
                        .putBoolean("upd_pending_install", true)
                        .apply()
                    AlertDialog.Builder(activity)
                        .setTitle("One-time permission")
                        .setMessage("Android needs your " +
                            "permission for Danger Guard to " +
                            "install its own update. Turn on " +
                            "\"Allow from this source\", then " +
                            "come back - the update continues " +
                            "automatically.")
                        .setPositiveButton("Open settings")
                        { _, _ ->
                            try {
                                activity.startActivity(Intent(
                                    Settings
                                    .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" +
                                        activity.packageName)))
                            } catch (e: Exception) {
                                Toast.makeText(activity,
                                    "Settings > Apps > " +
                                    "Danger Guard > Install " +
                                    "unknown apps > Allow.",
                                    Toast.LENGTH_LONG).show()
                            }
                        }
                        .setNegativeButton("Later", null)
                        .show()
                } else {
                    download(activity, pending.first,
                        pending.second, onProgress)
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    /** After returning from the permission screen, continue. */
    fun resumePending(activity: Activity) {
        try {
            val p = Prefs.prefs(activity)
            if (!p.getBoolean("upd_pending_install", false)) return
            if (Build.VERSION.SDK_INT >= 26 &&
                !activity.packageManager
                    .canRequestPackageInstalls()) return
            p.edit().putBoolean("upd_pending_install", false).apply()
            val path = p.getString("upd_file", "") ?: ""
            val file = File(path)
            if (path.isNotEmpty() && file.exists() &&
                file.length() > 0L) {
                install(activity, file)
            } else {
                pendingUpdate(activity)?.let {
                    download(activity, it.first, it.second)
                }
            }
        } catch (e: Exception) {
        }
    }

    private fun download(ctx: Context, tag: String, url: String,
        onProgress: ((Int) -> Unit)? = null) {
        try {
            val name = "danger-guard-" +
                tag.removePrefix("v") + ".apk"
            val dir = ctx.getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS)
            val file = File(dir, name)
            if (file.exists()) file.delete()
            val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE)
                as DownloadManager
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle("Danger Guard ${tag.removePrefix("v")}")
                .setDescription("Downloading update...")
                .setNotificationVisibility(
                    DownloadManager.Request
                        .VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(file))
                .setMimeType(APK_MIME)
            val id = dm.enqueue(req)
            Prefs.prefs(ctx).edit()
                .putLong("upd_download_id", id)
                .putString("upd_file", file.absolutePath)
                .apply()
            downloadPercent = 0
            onProgress?.invoke(0)
            Toast.makeText(ctx,
                "Downloading update... install will open when done.",
                Toast.LENGTH_LONG).show()
            // In-app progress: poll DownloadManager, report %.
            Thread {
                try {
                    while (true) {
                        Thread.sleep(500)
                        val q = DownloadManager.Query()
                            .setFilterById(id)
                        val c = dm.query(q)
                        var done = false; var pct = -1
                        if (c != null && c.moveToFirst()) {
                            val st = c.getInt(c.getColumnIndex(
                                DownloadManager.COLUMN_STATUS))
                            val soFar = c.getLong(
                                c.getColumnIndex(DownloadManager
                                    .COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            val total = c.getLong(
                                c.getColumnIndex(DownloadManager
                                    .COLUMN_TOTAL_SIZE_BYTES))
                            if (total > 0)
                                pct = (soFar * 100 / total).toInt()
                            done = st == DownloadManager
                                .STATUS_SUCCESSFUL ||
                                st == DownloadManager.STATUS_FAILED
                            if (st == DownloadManager
                                    .STATUS_FAILED) pct = -2
                        }
                        c?.close()
                        if (pct >= 0 && pct != downloadPercent) {
                            // Report in 5% steps: banner rebuild
                            // must stay light on the A31.
                            val report = pct == 100 ||
                                pct / 5 != downloadPercent / 5
                            downloadPercent = pct
                            if (!report) pct = -1
                            if (ctx is Activity)
                                ctx.runOnUiThread {
                                    onProgress?.invoke(pct) }
                        }
                        if (done) {
                            downloadPercent =
                                if (pct == -2) -1 else 100
                            if (ctx is Activity)
                                ctx.runOnUiThread {
                                    onProgress?.invoke(
                                        downloadPercent) }
                            break
                        }
                    }
                } catch (e: Exception) {
                    downloadPercent = -1
                }
            }.start()
        } catch (e: Exception) {
            Toast.makeText(ctx,
                "Could not start the update download.",
                Toast.LENGTH_LONG).show()
        }
    }

    fun onDownloadComplete(ctx: Context, downloadId: Long) {
        try {
            val p = Prefs.prefs(ctx)
            if (downloadId != p.getLong("upd_download_id", -1L))
                return
            downloadPercent = 100
            if (Prefs.dangerActive(ctx)) return // defer to setup
            val file = File(p.getString("upd_file", "") ?: "")
            if (file.exists() && file.length() > 0L) {
                install(ctx, file)
            }
        } catch (e: Exception) {
        }
    }

    private fun install(ctx: Context, file: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 &&
                !ctx.packageManager.canRequestPackageInstalls()) {
                Prefs.prefs(ctx).edit()
                    .putBoolean("upd_pending_install", true).apply()
                notifyUpdate(ctx,
                    Prefs.prefs(ctx).getString("upd_tag", "")
                        ?: "")
                return
            }
            val uri = Uri.parse(
                "content://${ctx.packageName}.fileprovider/" +
                    file.name)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(ctx,
                "Could not open the installer. Open the " +
                    "downloaded APK from notifications.",
                Toast.LENGTH_LONG).show()
        }
    }
}

/** Download finished -> open installer (never during Danger). */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val id = intent?.getLongExtra(
            DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
        if (id >= 0L) Updater.onDownloadComplete(ctx, id)
    }
}

/**
 * Minimal file provider (no AndroidX): serves only the downloaded
 * update APK from the app's external Downloads folder.
 */
class ApkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        if (name.contains("/") || name.contains("..")) return null
        val dir = ctx.getExternalFilesDir(
            Environment.DIRECTORY_DOWNLOADS) ?: return null
        val file = File(dir, name)
        return if (file.exists()) file else null
    }

    override fun openFile(
        uri: Uri, mode: String
    ): ParcelFileDescriptor? {
        val file = fileFor(uri) ?: return null
        return ParcelFileDescriptor.open(
            file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?,
        selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = fileFor(uri) ?: return null
        return MatrixCursor(arrayOf(
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        ).apply { addRow(arrayOf(file.name, file.length())) }
    }

    override fun getType(uri: Uri): String =
        "application/vnd.android.package-archive"

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        null

    override fun delete(
        uri: Uri, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
