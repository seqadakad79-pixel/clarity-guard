package com.clarityguard.app

import android.content.Intent
import android.content.pm.PackageManager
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
 * lets the user block/unblock each one with a switch. Blocked apps are shown
 * first, then the rest alphabetically.
 */
class AppPickerActivity : AppCompatActivity() {

    private data class AppItem(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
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

    private fun currentSet(): MutableSet<String> =
        if (scheduleMode) Prefs.schedulePackages(this) else Prefs.blockedPackages(this)

    private fun saveSet(set: Set<String>) {
        if (scheduleMode) Prefs.setSchedulePackages(this, set)
        else Prefs.setBlockedPackages(this, set)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_picker)

        scheduleMode = intent.getStringExtra("mode") == "schedule"
        if (scheduleMode) title = "Schedule-এর app বেছে নাও"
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

        loadApps()
    }

    private fun loadApps() {
        progress.visibility = View.VISIBLE
        Thread {
            val pm = packageManager
            val blocked = currentSet()
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = try {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (e: Exception) {
                emptyList()
            }
            val byPackage = LinkedHashMap<String, AppItem>()
            for (info in resolved) {
                val pkg = info.activityInfo.packageName ?: continue
                if (pkg == packageName) continue
                if (byPackage.containsKey(pkg)) continue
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
                byPackage[pkg] = AppItem(label, pkg, icon, blocked.contains(pkg))
            }
            // Any blocked package with no launcher entry still shows, so it can
            // be unblocked from here.
            for (pkg in blocked) {
                if (pkg == packageName || byPackage.containsKey(pkg)) continue
                val label = try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (e: Exception) {
                    pkg
                }
                val icon = try {
                    pm.getApplicationIcon(pkg)
                } catch (e: Exception) {
                    null
                }
                byPackage[pkg] = AppItem(label, pkg, icon, true)
            }
            val sorted = byPackage.values.sortedWith(
                compareByDescending<AppItem> { it.blocked }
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
        updateCount()
    }

    private fun updateCount() {
        val blockedCount = allApps.count { it.blocked }
        tvCount.text = "মোট ${allApps.size}টি app • ব্লক করা: ${blockedCount}টি"
    }

    private fun setBlocked(item: AppItem, blocked: Boolean) {
        item.blocked = blocked
        val set = currentSet()
        if (blocked) set.add(item.packageName) else set.remove(item.packageName)
        saveSet(set)
        updateCount()
        Toast.makeText(
            this,
            if (blocked) "${item.label} ব্লক হলো" else "${item.label} ব্লক উঠল",
            Toast.LENGTH_SHORT
        ).show()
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
            holder.pkg.text = item.packageName
            if (item.icon != null) {
                holder.icon.setImageDrawable(item.icon)
            } else {
                holder.icon.setImageResource(R.drawable.ic_shield)
            }
            holder.root.setBackgroundResource(
                if (item.blocked) R.drawable.bg_row_blocked else R.drawable.bg_row_normal
            )
            // Detach the listener before setting state so recycled rows do not
            // fire a change for the wrong app.
            holder.switch.setOnCheckedChangeListener(null)
            holder.switch.isChecked = item.blocked
            holder.switch.setOnCheckedChangeListener { _, checked ->
                if (checked != item.blocked) {
                    setBlocked(item, checked)
                    holder.root.setBackgroundResource(
                        if (item.blocked) R.drawable.bg_row_blocked
                        else R.drawable.bg_row_normal
                    )
                }
            }
            return view
        }
    }
}
