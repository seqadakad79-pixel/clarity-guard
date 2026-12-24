package com.clarityguard.app

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Lists the launchable apps installed on the device (real icon + name) and
 * lets the user toggle each one with a switch. Selected apps are shown
 * first, then the rest alphabetically.
 *
 * Modes (intent extra "mode"): absent = App Block list, "schedule" =
 * Schedule Block list, "danger" = Danger Lock allowed-apps whitelist
 * (toggles bind to [Prefs.dangerWhitelist] instead of the blocklist).
 */
class AppPickerActivity : AppCompatActivity() {

    private data class AppItem(
        val label: String,
        val packageName: String,
        val isSystem: Boolean,
        val hasLauncher: Boolean,
        var blocked: Boolean
    )

    private lateinit var tvCount: TextView
    private lateinit var progress: ProgressBar
    private lateinit var listView: ListView
    private lateinit var adapter: AppAdapter

    private var allApps: List<AppItem> = emptyList()
    private var shownApps: List<AppItem> = emptyList()
    private var query: String = ""
    private var scheduleMode: Boolean = false
    private var dangerMode: Boolean = false
    private var launcherMode: Boolean = false
    private var showSystem: Boolean = false
    private val iconCache = HashMap<String, Drawable?>()

    private fun currentSet(): MutableSet<String> = when {
        launcherMode -> Prefs.launcherFavorites(this)
        dangerMode -> Prefs.dangerWhitelist(this)
        scheduleMode -> Prefs.schedulePackages(this)
        else -> Prefs.blockedPackages(this)
    }

    private fun saveSet(set: Set<String>) {
        when {
            launcherMode -> Prefs.setLauncherFavorites(this, set)
            dangerMode -> Prefs.setDangerWhitelist(this, set)
            scheduleMode -> Prefs.setSchedulePackages(this, set)
            else -> Prefs.setBlockedPackages(this, set)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DangerRedirect.redirectIfDanger(this)) return
        setContentView(R.layout.activity_app_picker)
        ThemeColors.applyAccent(this)

        scheduleMode = intent.getStringExtra("mode") == "schedule"
        dangerMode = intent.getStringExtra("mode") == "danger"
        launcherMode = intent.getStringExtra("mode") == "launcher"
        val headerTitle = when {
            launcherMode -> "Select Home Favorites"
            dangerMode -> "Select Allowed Apps"
            scheduleMode -> "Choose schedule apps"
            else -> "Choose apps to block"
        }
        title = headerTitle
        findViewById<TextView>(R.id.tvPickerTitle).text = headerTitle
        tvCount = findViewById(R.id.tvPickerCount)
        progress = findViewById(R.id.progressLoading)
        listView = findViewById(R.id.listApps)
        adapter = AppAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = shownApps.getOrNull(position) ?: return@setOnItemClickListener
            setBlocked(item, !item.blocked)
            adapter.notifyDataSetChanged()
        }

        findViewById<EditText>(R.id.etSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val swSystem = findViewById<Switch>(R.id.switchSystemApps)
        ThemeColors.applySwitch(swSystem, ThemeColors.palette(this))
        swSystem.setOnCheckedChangeListener { _, checked ->
            showSystem = checked
            loadApps()
        }

        loadApps()
    }

    private fun loadApps() {
        progress.visibility = View.VISIBLE
        tvCount.text = "Loading apps on this phone..."
        val includeSystem = showSystem
        Thread {
            val items = try {
                val selected = currentSet()
                AppListLoader.load(this, includeSystem, selected)
                    .map { e ->
                        AppItem(
                            e.label, e.packageName, e.isSystem, e.hasLauncher,
                            selected.contains(e.packageName)
                        )
                    }
                    .sortedWith(
                        compareByDescending<AppItem> { it.blocked }
                            .thenBy { it.isSystem }
                            .thenBy { it.label.lowercase() }
                    )
            } catch (e: Exception) {
                Prefs.recordError(this, "appPickerLoad", e)
                emptyList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allApps = items
                progress.visibility = View.GONE
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        shownApps = if (query.isEmpty()) allApps
        else allApps.filter {
            it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        adapter.notifyDataSetChanged()
        updateCount()
    }

    private fun updateCount() {
        val selectedCount = allApps.count { it.blocked }
        tvCount.text = when {
            launcherMode -> "${allApps.size} apps - $selectedCount favorites"
            dangerMode -> "${allApps.size} apps - $selectedCount allowed"
            scheduleMode -> "${allApps.size} apps - $selectedCount selected"
            else -> "${allApps.size} apps - $selectedCount blocked"
        }
    }

    private fun setBlocked(item: AppItem, blocked: Boolean) {
        if (dangerMode && Prefs.dangerLockActive(this)) {
            Toast.makeText(
                this,
                "Danger Lock is running. No changes and no exit until the timer ends.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        item.blocked = blocked
        val set = currentSet()
        if (blocked) set.add(item.packageName) else set.remove(item.packageName)
        saveSet(set)
        updateCount()
        val message = when {
            dangerMode && blocked -> "${item.label} allowed in Danger Lock"
            dangerMode -> "${item.label} removed from allowed apps"
            scheduleMode && blocked -> "${item.label} selected"
            scheduleMode -> "${item.label} removed"
            blocked -> "${item.label} blocked"
            else -> "${item.label} unblocked"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun rowBackground(selected: Boolean): Int = when {
        !selected -> R.drawable.bg_row_normal
        dangerMode -> R.drawable.bg_row_allowed
        else -> R.drawable.bg_row_blocked
    }

    private class Holder(
        val root: View,
        val icon: ImageView,
        val name: TextView,
        val pkg: TextView,
        val switch: Switch
    )

    private inner class AppAdapter : BaseAdapter() {

        override fun getCount(): Int = shownApps.size
        override fun getItem(position: Int): AppItem = shownApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder: Holder
            val view: View
            if (convertView == null) {
                view = LayoutInflater.from(this@AppPickerActivity)
                    .inflate(R.layout.item_app, parent, false)
                holder = Holder(
                    view,
                    view.findViewById(R.id.imgIcon),
                    view.findViewById(R.id.tvAppName),
                    view.findViewById(R.id.tvPackage),
                    view.findViewById(R.id.switchBlock)
                )
                view.tag = holder
            } else {
                view = convertView
                holder = view.tag as Holder
            }

            val item = shownApps[position]
            holder.name.text = item.label
            holder.pkg.text = item.packageName + when {
                item.isSystem -> "  -  system app"
                !item.hasLauncher -> "  -  no launcher icon"
                else -> ""
            }
            val icon = if (iconCache.containsKey(item.packageName)) {
                iconCache[item.packageName]
            } else {
                val loaded = AppListLoader.icon(this@AppPickerActivity, item.packageName)
                iconCache[item.packageName] = loaded
                loaded
            }
            if (icon != null) {
                holder.icon.setImageDrawable(icon)
            } else {
                holder.icon.setImageResource(R.drawable.ic_shield)
            }
            holder.root.setBackgroundResource(rowBackground(item.blocked))
            // Detach the listener before setting state so recycled rows do not
            // fire a change for the wrong app.
            ThemeColors.applySwitch(holder.switch, ThemeColors.palette(this@AppPickerActivity))
            holder.switch.setOnCheckedChangeListener(null)
            holder.switch.isChecked = item.blocked
            holder.switch.setOnCheckedChangeListener { _, checked ->
                if (checked != item.blocked) {
                    setBlocked(item, checked)
                    holder.root.setBackgroundResource(rowBackground(item.blocked))
                }
            }
            return view
        }
    }
}
