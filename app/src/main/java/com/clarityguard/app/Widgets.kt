package com.clarityguard.app

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Real Android widgets on Danger page 2 via AppWidgetHost.
 * Add: system picker -> bind -> configure (if the widget has one).
 * IDs persist in Prefs. Long-press a widget to remove it.
 * Every step is crash-guarded: a broken widget never breaks Danger.
 */
object Widgets {
    const val REQ_PICK = 7301
    const val REQ_BIND = 7302
    const val REQ_CONFIGURE = 7303
    private const val HOST_ID = 1024

    fun host(ctx: Context): AppWidgetHost =
        AppWidgetHost(ctx.applicationContext, HOST_ID)

    fun manager(ctx: Context): AppWidgetManager =
        AppWidgetManager.getInstance(ctx)

    /** Start the system widget picker. Result comes to the activity. */
    fun startPick(activity: Activity, host: AppWidgetHost) {
        try {
            val id = host.allocateAppWidgetId()
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_PICK)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQ_PICK)
        } catch (e: Exception) {
            Prefs.recordError(activity, "widgetPick", e)
            toast(activity, "Could not open the widget picker.")
        }
    }

    /**
     * Handle picker/bind/configure results. Returns true if consumed.
     * [onChanged] rebuilds the widget area.
     */
    fun onResult(
        activity: Activity, requestCode: Int, resultCode: Int,
        data: Intent?, host: AppWidgetHost, onChanged: () -> Unit
    ): Boolean {
        if (requestCode !in listOf(REQ_PICK, REQ_BIND, REQ_CONFIGURE)) {
            return false
        }
        val id = data?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (resultCode != Activity.RESULT_OK ||
            id == AppWidgetManager.INVALID_APPWIDGET_ID
        ) {
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                try { host.deleteAppWidgetId(id) } catch (e: Exception) {}
            }
            return true
        }
        try {
            val mgr = manager(activity)
            val info = mgr.getAppWidgetInfo(id)
            if (requestCode == REQ_PICK && info == null) {
                // Not bound yet: try silent bind, else ask system.
                val provider = data?.getParcelableExtra<android.content.ComponentName>(
                    AppWidgetManager.EXTRA_APPWIDGET_PROVIDER
                )
                if (provider != null &&
                    mgr.bindAppWidgetIdIfAllowed(id, provider)
                ) {
                    finishBind(activity, id, onChanged)
                } else if (provider != null) {
                    val bind = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .putExtra(
                            AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider
                        )
                    @Suppress("DEPRECATION")
                    activity.startActivityForResult(bind, REQ_BIND)
                } else {
                    host.deleteAppWidgetId(id)
                    toast(activity, "Widget could not be added.")
                }
                return true
            }
            finishBind(activity, id, onChanged)
        } catch (e: Exception) {
            Prefs.recordError(activity, "widgetResult", e)
            toast(activity, "Widget could not be added.")
        }
        return true
    }

    private fun finishBind(
        activity: Activity, id: Int, onChanged: () -> Unit
    ) {
        val info = manager(activity).getAppWidgetInfo(id)
        if (info?.configure != null) {
            // Configure once, then persist (result REQ_CONFIGURE).
            val ids = Prefs.widgetIds(activity).toMutableSet()
            ids.add(id)
            Prefs.setWidgetIds(activity, ids)
            try {
                val intent = Intent(
                    AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
                ).setComponent(info.configure)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, REQ_CONFIGURE)
            } catch (e: Exception) {
                onChanged()
            }
            onChanged()
            return
        }
        val ids = Prefs.widgetIds(activity).toMutableSet()
        ids.add(id)
        Prefs.setWidgetIds(activity, ids)
        toast(activity, "Widget added to Danger page 2.")
        onChanged()
    }

    /** Build the widget column for Danger page 2. */
    fun buildArea(
        activity: Activity, host: AppWidgetHost, onChanged: () -> Unit
    ): View {
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val ids = Prefs.widgetIds(activity)
        if (ids.isEmpty()) {
            col.addView(TextView(activity).apply {
                text = "No widgets yet. Tap Add Widget."
                setTextColor(Color.parseColor("#8E8E93"))
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(0, 16, 0, 16)
            })
            return col
        }
        val mgr = manager(activity)
        for (id in ids) {
            try {
                val info = mgr.getAppWidgetInfo(id) ?: continue
                val hostView: AppWidgetHostView =
                    host.createView(activity, id, info)
                hostView.setAppWidget(id, info)
                try {
                    val opts = Bundle().apply {
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 720)
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 320)
                    }
                    hostView.updateAppWidgetSize(opts, 320, 120, 720, 320)
                } catch (e: Exception) {
                }
                val frame = FrameLayout(activity).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = 36f
                        setColor(Color.parseColor("#141416"))
                    }
                    setPadding(12, 12, 12, 12)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        Util.dp(activity, 150)
                    ).apply { setMargins(0, 8, 0, 8) }
                    isLongClickable = true
                    setOnLongClickListener {
                        AlertDialog.Builder(activity)
                            .setTitle("Remove widget?")
                            .setMessage(
                                "This widget will be removed from " +
                                    "the Danger screen."
                            )
                            .setPositiveButton("Remove") { _, _ ->
                                remove(activity, host, id)
                                onChanged()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                        true
                    }
                }
                frame.addView(
                    hostView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                col.addView(frame)
            } catch (e: Exception) {
                Prefs.recordError(activity, "widgetView", e)
            }
        }
        return col
    }

    fun remove(ctx: Context, host: AppWidgetHost, id: Int) {
        try { host.deleteAppWidgetId(id) } catch (e: Exception) {}
        val ids = Prefs.widgetIds(ctx).toMutableSet()
        ids.remove(id)
        Prefs.setWidgetIds(ctx, ids)
    }

    private fun toast(ctx: Context, msg: String) =
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
}
