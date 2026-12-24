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
 * Checks on app open and from the service watchdog (throttled to
 * 12h). Never during Danger: check + notification defer until
 * Danger ends. Tap -> DownloadManager download -> install intent.
 * Honest limit: Android always asks the user to confirm install,
 * and "install unknown apps" must be allowed once for this app;
 * silent auto-update is impossible for a normal app.
 */
object Updater {
    private const val LATEST_URL =
        "https://api.github.com/repos/seqadakad79-pixel/" +
            "clarity-guard/releases/latest"
    private const val CHECK_EVERY_MS = 12L * 3600_000L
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
     * Throttled background check. Safe to call often (app open,
     * watchdog). Does nothing during Danger. onFound runs on a
     * background thread; callers hop to UI themselves.
     */
    fun checkAsync(ctx: Context, onFound: (() -> Unit)? = null) {
        try {
            if (Prefs.dangerActive(ctx)) return
            val app = ctx.applicationContext
            // Known update not yet notified (e.g. Danger just
            // ended): notify now without a network round-trip.
            pendingUpdate(app)?.let { (tag, _) ->
                if (Prefs.prefs(app).getString("upd_notified", "")
                    != tag) notifyUpdate(app, tag)
            }
            val last = Prefs.prefs(app).getLong("upd_checked", 0L)
            if (System.currentTimeMillis() - last < CHECK_EVERY_MS)
                return
            Thread {
                try {
                    val conn = URL(LATEST_URL).openConnection()
                        as HttpURLConnection
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.setRequestProperty(
                        "Accept", "application/vnd.github+json")
                    conn.setRequestProperty(
                        "User-Agent", "DangerGuard-Updater")
                    if (conn.responseCode != 200) return@Thread
                    val body = conn.inputStream.bufferedReader()
                        .readText()
                    val json = JSONObject(body)
                    val tag = json.optString("tag_name")
                    val assets = json.optJSONArray("assets")
                    var apkUrl = ""
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.optJSONObject(i)
                                ?: continue
                            val name = a.optString("name")
                            val url = a.optString(
                                "browser_download_url")
                            if (name.endsWith(".apk") &&
                                url.isNotEmpty()) {
                                apkUrl = url
                                if (name.startsWith("danger-guard"))
                                    break
                            }
                        }
                    }
                    Prefs.prefs(app).edit()
                        .putLong("upd_checked",
                            System.currentTimeMillis())
                        .putString("upd_tag", tag)
                        .putString("upd_url", apkUrl)
                        .apply()
                    if (tag.isNotEmpty() && apkUrl.isNotEmpty() &&
                        isNewer(tag, currentVersion(app)) &&
                        !Prefs.dangerActive(app)) {
                        notifyUpdate(app, tag)
                        onFound?.invoke()
                    }
                } catch (e: Exception) {
                    // Offline / rate-limited: try again next window.
                }
            }.start()
        } catch (e: Exception) {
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
    fun startUpdate(activity: Activity) {
        val pending = pendingUpdate(activity) ?: return
        if (Prefs.dangerActive(activity)) return
        if (Build.VERSION.SDK_INT >= 26 &&
            !activity.packageManager.canRequestPackageInstalls()) {
            Prefs.prefs(activity).edit()
                .putBoolean("upd_pending_install", true).apply()
            Toast.makeText(activity,
                "Allow Danger Guard to install apps, then come " +
                    "back - the update will continue.",
                Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")))
            } catch (e: Exception) {
                Toast.makeText(activity,
                    "Open Settings > Apps > Danger Guard > " +
                        "Install unknown apps > Allow.",
                    Toast.LENGTH_LONG).show()
            }
            return
        }
        download(activity, pending.first, pending.second)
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

    private fun download(ctx: Context, tag: String, url: String) {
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
            Toast.makeText(ctx,
                "Downloading update... install will open when done.",
                Toast.LENGTH_LONG).show()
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
