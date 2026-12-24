package com.clarityguard.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Focus Lock timer screen: dark navy, big countdown in a ring, motivational
 * quote, red Cancel (PIN required when a PIN is set).
 */
class FocusLockActivity : AppCompatActivity() {

    private lateinit var tvCountdown: TextView
    private lateinit var tvDuration: TextView
    private lateinit var setupContainer: LinearLayout
    private lateinit var btnCancel: Button
    private val handler = Handler(Looper.getMainLooper())
    private var selectedMinutes: Long = 25L
    private var ringAnimator: ObjectAnimator? = null

    private val ticker = object : Runnable {
        override fun run() {
            updateCountdown()
            if (Prefs.focusActive(this@FocusLockActivity)) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DangerRedirect.redirectIfDanger(this)) return
        setContentView(R.layout.activity_focus_lock)
        ThemeColors.applyAccent(this)

        tvCountdown = findViewById(R.id.tvCountdown)
        tvDuration = findViewById(R.id.tvDurationLabel)
        setupContainer = findViewById(R.id.setupContainer)
        btnCancel = findViewById(R.id.btnCancelFocus)

        findViewById<Button>(R.id.btnPreset10).setOnClickListener { selectPreset(10L) }
        findViewById<Button>(R.id.btnPreset25).setOnClickListener { selectPreset(25L) }
        findViewById<Button>(R.id.btnPreset60).setOnClickListener { selectPreset(60L) }

        val etCustom = findViewById<EditText>(R.id.etCustomMinutes)
        findViewById<Button>(R.id.btnStartFocus).setOnClickListener {
            val custom = etCustom.text.toString().toLongOrNull()
            val minutes = if (custom != null && custom > 0) custom else selectedMinutes
            startFocus(minutes)
        }

        btnCancel.setOnClickListener {
            if (Prefs.hasPin(this)) {
                askPin { cancelFocus() }
            } else {
                cancelFocus()
            }
        }

        updateCountdown()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        startRingPulse()
    }

    /** Gentle breathing pulse on the timer ring; cancelled in onPause. */
    private fun startRingPulse() {
        val ring = findViewById<android.view.View>(R.id.focusRingContainer) ?: return
        ringAnimator?.cancel()
        ringAnimator = ObjectAnimator.ofFloat(ring, android.view.View.SCALE_X, 1f, 1.03f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { ring.scaleY = it.animatedValue as Float }
            start()
        }
    }

    override fun onPause() {
        ringAnimator?.cancel()
        ringAnimator = null
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun selectPreset(minutes: Long) {
        selectedMinutes = minutes
        tvCountdown.text = formatRemaining(minutes * 60_000L)
        tvDuration.text = "$minutes Minutes"
        Toast.makeText(this, "$minutes minutes selected", Toast.LENGTH_SHORT).show()
    }

    private fun startFocus(minutes: Long) {
        Prefs.setFocusEnd(this, System.currentTimeMillis() + minutes * 60_000L)
        Prefs.setProtectionEnabled(this, true)
        Prefs.recordFocusSession(this, minutes)
        Toast.makeText(this, "Focus Lock started: $minutes minutes", Toast.LENGTH_SHORT).show()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun cancelFocus() {
        Prefs.setFocusEnd(this, 0L)
        Toast.makeText(this, "Focus Lock cancelled", Toast.LENGTH_SHORT).show()
        updateCountdown()
    }

    private fun askPin(onOk: () -> Unit) {
        val input = EditText(this)
        input.inputType = android.text.InputType.TYPE_CLASS_NUMBER or
            android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        input.hint = "PIN"
        AlertDialog.Builder(this)
            .setTitle("Enter PIN")
            .setMessage("Your PIN is required to cancel Focus Lock.")
            .setView(input)
            .setPositiveButton("Confirm") { _, _ ->
                if (Prefs.verifyPin(this, input.text.toString())) {
                    onOk()
                } else {
                    Toast.makeText(this, "Incorrect PIN", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateCountdown() {
        val remaining = Prefs.focusEnd(this) - System.currentTimeMillis()
        if (remaining > 0) {
            tvCountdown.text = formatRemaining(remaining)
            val totalMinutes = (remaining + 59_999L) / 60_000L
            tvDuration.text = "$totalMinutes minutes left - " +
                DhakaTime.endsAt(Prefs.focusEnd(this))
            setupContainer.visibility = View.GONE
            btnCancel.visibility = View.VISIBLE
        } else {
            Prefs.applyLauncherVisibility(this)
            tvCountdown.text = formatRemaining(selectedMinutes * 60_000L)
            tvDuration.text = "$selectedMinutes Minutes"
            setupContainer.visibility = View.VISIBLE
            btnCancel.visibility = View.GONE
        }
    }

    private fun formatRemaining(ms: Long): String {
        val totalSeconds = (ms + 999L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
