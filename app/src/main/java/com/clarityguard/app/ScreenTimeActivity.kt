package com.clarityguard.app

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * App Screen Time: per-app daily limit with today's usage, progress bar and
 * a limit chip. Changing or removing a limit needs the PIN when one is set.
 */
class ScreenTimeActivity : AppCompatActivity() {

    private data class AppItem(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
        var usedMinutes: Int,
        var limitMinutes: Int?
    )

    private lateinit var progress: ProgressBar
    private lateinit var usageCard: LinearLayout
    private lateinit var adapter: AppAdapter
    private var allApps: List<AppItem> = emptyList()
    private var shownApps: List<AppItem> = emptyList()
    private var query: String = ""

    private val presets = listOf(15, 30, 45, 60, 120, 180, 240)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_screen_time)
        ThemeColors.applyAccent(this)

        progress = findViewById(R.id.progressLoading)
        usageCard = findViewById(R.id.usageAccessCard)
        adapter = AppAdapter()
        findViewById<ListView>(R.id.listApps).adapter = adapter

        findViewById<Button>(R.id.btnGrantUsage).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        findViewById<EditText>(R.id.etSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        loadApps()
    }

    private fun loadApps() {
        usageCard.visibility =
            if (UsageStatsHelper.hasUsageAccess(this)) View.GONE else View.VISIBLE
        progress.visibility = View.VISIBLE
        Thread {
            val pm = packageManager
            val limits = Prefs.screenLimits(this)
            val usage = UsageStatsHelper.usageTodayMinutes(this)
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = try {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (e: Exception) {
                emptyList()
            }
            val byPackage = LinkedHashMap<String, AppItem>()
            for (info in resolved) {
                val pkg = info.activityInfo.packageName ?: continue
                if (pkg == packageName || byPackage.containsKey(pkg)) continue
                val label = try {
                    info.loadLabel(pm).toString()
                } catch (e: Exception) {
                    pkg
                }
                val icon = try {
                    info.loadIcon(pm)
                } catch (e: Exception) {
                    null
                }
                byPackage[pkg] = AppItem(
                    label, pkg, icon, usage[pkg] ?: 0, limits[pkg]
                )
            }
            val sorted = byPackage.values.sortedWith(
                compareByDescending<AppItem> { it.limitMinutes != null }
                    .thenByDescending { it.usedMinutes }
                    .thenBy { it.label.lowercase() }
            )
            runOnUiThread {
                allApps = sorted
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
    }

    private fun formatMinutes(min: Int): String = when {
        min < 60 -> "$min min"
        min % 60 == 0 -> "${min / 60} h"
        else -> "${min / 60} h ${min % 60} min"
    }

    /** PIN gate for changing/removing an existing limit. */
    private fun withPinIfNeeded(changingExisting: Boolean, action: () -> Unit) {
        if (!changingExisting || !Prefs.hasPin(this)) {
            action()
            return
        }
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        input.hint = "PIN"
        AlertDialog.Builder(this)
            .setTitle("Enter PIN")
            .setMessage("Your PIN is required to change or remove a limit.")
            .setView(input)
            .setPositiveButton("Confirm") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    action()
                } else {
                    Toast.makeText(this, "Incorrect PIN", Toast.LENGTH_SHORT).show()
                    adapter.notifyDataSetChanged()
                }
            }
            .setNegativeButton("Cancel") { _, _ -> adapter.notifyDataSetChanged() }
            .setOnCancelListener { adapter.notifyDataSetChanged() }
            .show()
    }

    private fun applyLimit(item: AppItem, minutes: Int?) {
        item.limitMinutes = minutes
        Prefs.setScreenLimit(this, item.packageName, minutes)
        adapter.notifyDataSetChanged()
        Toast.makeText(
            this,
            if (minutes == null) "Limit removed for ${item.label}"
            else "${item.label}: ${formatMinutes(minutes)} per day",
            Toast.LENGTH_SHORT
        ).show()
    }

    private class Holder(
        val icon: ImageView,
        val name: TextView,
        val usage: TextView,
        val switch: Switch,
        val progress: ProgressBar,
        val chip: TextView
    )

    private inner class AppAdapter : BaseAdapter() {

        override fun getCount(): Int = shownApps.size
        override fun getItem(position: Int): AppItem = shownApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder: Holder
            val view: View
            if (convertView == null) {
                view = LayoutInflater.from(this@ScreenTimeActivity)
                    .inflate(R.layout.item_screen_time, parent, false)
                holder = Holder(
                    view.findViewById(R.id.imgIcon),
                    view.findViewById(R.id.tvAppName),
                    view.findViewById(R.id.tvUsage),
                    view.findViewById(R.id.switchLimit),
                    view.findViewById(R.id.progressUsage),
                    view.findViewById(R.id.tvLimitChip)
                )
                view.tag = holder
            } else {
                view = convertView
                holder = view.tag as Holder
            }

            val item = shownApps[position]
            holder.name.text = item.label
            if (item.icon != null) {
                holder.icon.setImageDrawable(item.icon)
            } else {
                holder.icon.setImageResource(R.drawable.ic_shield)
            }
            val limit = item.limitMinutes
            holder.usage.text = if (limit != null) {
                "${formatMinutes(item.usedMinutes)} / ${formatMinutes(limit)}" +
                    if (item.usedMinutes >= limit) "  -  limit reached" else ""
            } else {
                "Used today: ${formatMinutes(item.usedMinutes)}"
            }
            holder.progress.progress = if (limit != null && limit > 0) {
                (item.usedMinutes * 100 / limit).coerceIn(0, 100)
            } else {
                0
            }
            holder.chip.text = if (limit != null) "${formatMinutes(limit)}"
            else "No limit - tap to set"

            ThemeColors.applySwitch(holder.switch, ThemeColors.palette(this@ScreenTimeActivity))
            holder.switch.setOnCheckedChangeListener(null)
            holder.switch.isChecked = limit != null
            holder.switch.setOnCheckedChangeListener { _, checked ->
                if (checked && item.limitMinutes == null) {
                    applyLimit(item, 60)
                } else if (!checked && item.limitMinutes != null) {
                    withPinIfNeeded(changingExisting = true) { applyLimit(item, null) }
                    adapter.notifyDataSetChanged()
                }
            }
            holder.chip.setOnClickListener {
                val current = item.limitMinutes
                val next = if (current == null) {
                    60
                } else {
                    val idx = presets.indexOf(current)
                    if (idx < 0 || idx == presets.lastIndex) presets.first()
                    else presets[idx + 1]
                }
                withPinIfNeeded(changingExisting = current != null) {
                    applyLimit(item, next)
                }
            }
            return view
        }
    }
}
