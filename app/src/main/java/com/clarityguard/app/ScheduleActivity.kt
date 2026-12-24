package com.clarityguard.app

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Schedule Block screen: start/end time pickers, app selection, blocked-apps
 * list with icons and remove buttons. The same window can also drive the
 * power-off block.
 */
class ScheduleActivity : AppCompatActivity() {

    private lateinit var tvStart: TextView
    private lateinit var tvEnd: TextView
    private lateinit var tvSummary: TextView
    private lateinit var container: LinearLayout
    private lateinit var tvNoBlocked: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DangerRedirect.redirectIfDanger(this)) return
        setContentView(R.layout.activity_schedule)
        ThemeColors.applyAccent(this)

        tvStart = findViewById(R.id.tvStartTime)
        tvEnd = findViewById(R.id.tvEndTime)
        tvSummary = findViewById(R.id.tvScheduleSummary)
        container = findViewById(R.id.blockedAppsContainer)
        tvNoBlocked = findViewById(R.id.tvNoBlocked)

        val switchMain = findViewById<Switch>(R.id.switchScheduleMain)
        switchMain.isChecked = Prefs.scheduleEnabled(this)
        switchMain.setOnCheckedChangeListener { _, checked ->
            Prefs.setScheduleEnabled(this, checked)
            refresh()
        }

        findViewById<View>(R.id.rowStartTime).setOnClickListener {
            pickTime(Prefs.scheduleStartMinutes(this)) { minutes ->
                Prefs.setScheduleMinutes(this, minutes, Prefs.scheduleEndMinutes(this))
                refresh()
            }
        }
        findViewById<View>(R.id.rowEndTime).setOnClickListener {
            pickTime(Prefs.scheduleEndMinutes(this)) { minutes ->
                Prefs.setScheduleMinutes(this, Prefs.scheduleStartMinutes(this), minutes)
                refresh()
            }
        }

        val switchPower = findViewById<Switch>(R.id.switchPowerFollowsSchedule)
        switchPower.isChecked = Prefs.powerScheduleEnabled(this)
        switchPower.setOnCheckedChangeListener { _, checked ->
            Prefs.setPowerScheduleEnabled(this, checked)
            if (checked && !Prefs.powerOffBlock(this)) {
                Toast.makeText(
                    this,
                    "Turn on Power Off Block first from the Block tab (PIN required)",
                    Toast.LENGTH_LONG
                ).show()
            }
            refresh()
        }

        findViewById<Button>(R.id.btnSelectApps).setOnClickListener {
            val intent = Intent(this, AppPickerActivity::class.java)
            intent.putExtra("mode", "schedule")
            startActivity(intent)
        }
        findViewById<Button>(R.id.btnBlockNow).setOnClickListener {
            Prefs.setScheduleEnabled(this, true)
            Prefs.setProtectionEnabled(this, true)
            // Block Now means NOW: manual block for 60 minutes regardless
            // of the clock window.
            Prefs.setManualBlockUntil(this, System.currentTimeMillis() + 60 * 60_000L)
            switchMain.isChecked = true
            Toast.makeText(
                this,
                "Block Now is active - schedule apps stay blocked for 60 minutes",
                Toast.LENGTH_LONG
            ).show()
            refresh()
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun pickTime(currentMinutes: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(
            this,
            { _, hour, minute -> onPicked(hour * 60 + minute) },
            currentMinutes / 60,
            currentMinutes % 60,
            false
        ).show()
    }

    private fun formatTime(minutes: Int): String {
        val hour24 = (minutes / 60) % 24
        val minute = minutes % 60
        val amPm = if (hour24 < 12) "AM" else "PM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return String.format(Locale.US, "%02d:%02d %s", hour12, minute, amPm)
    }

    private fun refresh() {
        if (!::tvStart.isInitialized) return
        val start = Prefs.scheduleStartMinutes(this)
        val end = Prefs.scheduleEndMinutes(this)
        tvStart.text = formatTime(start)
        tvEnd.text = formatTime(end)
        val state = when {
            !Prefs.scheduleEnabled(this) -> "Schedule is off"
            Prefs.inScheduleWindow(this) -> "Blocking now"
            else -> "Not blocking now"
        }
        tvSummary.text = "Start: ${formatTime(start)}   End: ${formatTime(end)}\n$state"

        container.removeAllViews()
        val blocked = Prefs.schedulePackages(this)
        tvNoBlocked.visibility = if (blocked.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        val sorted = blocked.map { pkg -> appLabel(pkg) to pkg }
            .sortedBy { it.first.lowercase() }
        for ((label, pkg) in sorted) {
            val row = inflater.inflate(R.layout.item_blocked_app, container, false)
            row.findViewById<TextView>(R.id.tvAppName).text = label
            val iconView = row.findViewById<ImageView>(R.id.imgIcon)
            try {
                iconView.setImageDrawable(packageManager.getApplicationIcon(pkg))
            } catch (e: Exception) {
                iconView.setImageResource(R.drawable.ic_shield)
            }
            row.findViewById<Button>(R.id.btnRemove).setOnClickListener {
                val set = Prefs.schedulePackages(this)
                set.remove(pkg)
                Prefs.setSchedulePackages(this, set)
                Toast.makeText(this, "$label removed from schedule", Toast.LENGTH_SHORT).show()
                refresh()
            }
            container.addView(row)
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(
            packageManager.getApplicationInfo(pkg, 0)
        ).toString()
    } catch (e: Exception) {
        pkg
    }
}
