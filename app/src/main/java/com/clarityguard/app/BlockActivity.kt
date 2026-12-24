package com.clarityguard.app

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Animated 3D-look block screen (v1.3).
 *
 * Layered shield emblem (bevelled vector layers + gloss highlight + soft
 * shadow), staggered entrance, gentle floating and 3D tilt loop, pulsing
 * rings, orbiting dots, drifting translucent orbs and a slowly shifting
 * accent gradient background. A handful of animators only, all cancelled
 * in onPause, so it stays smooth on low-end phones (Oppo A31).
 */
class BlockActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REASON = "extra_reason"
    }

    private val loopAnimators = mutableListOf<Animator>()
    private var entranceAnimator: AnimatorSet? = null
    private var gradientAnimator: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_block)
        applyReason(intent)
        findViewById<Button>(R.id.btnGoHome).setOnClickListener { goHome() }
        findViewById<Button>(R.id.btnOpenAllowedApps).setOnClickListener {
            startActivity(Intent(this, DangerLockActivity::class.java))
            finish()
        }
        updateDangerButton()
        ThemeColors.applyAccent(this)
        playEntrance()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyReason(intent)
        updateDangerButton()
    }

    override fun onResume() {
        super.onResume()
        updateDangerButton()
        startLoops()
    }

    /** "Open Allowed Apps" is only offered while Danger Lock is running. */
    private fun updateDangerButton() {
        findViewById<View>(R.id.btnOpenAllowedApps).visibility =
            if (Prefs.dangerLockActive(this)) View.VISIBLE else View.GONE
    }

    override fun onPause() {
        stopLoops()
        super.onPause()
    }

    override fun onDestroy() {
        entranceAnimator?.cancel()
        entranceAnimator = null
        stopLoops()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goHome()
    }

    private fun applyReason(intent: Intent?) {
        val reason = intent?.getStringExtra(EXTRA_REASON)
        if (!reason.isNullOrBlank()) {
            findViewById<TextView>(R.id.tvBlockReason).text = reason
        }
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN)
        home.addCategory(Intent.CATEGORY_HOME)
        home.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        startActivity(home)
        finish()
    }

    // ------------------------------------------------------------- entrance

    private fun playEntrance() {
        val emblem = findViewById<View>(R.id.emblemContainer)
        val title = findViewById<View>(R.id.tvBlockedTitle)
        val slogan = findViewById<View>(R.id.tvSlogan)
        val reason = findViewById<View>(R.id.tvBlockReason)
        val button = findViewById<View>(R.id.btnGoHome)
        val allowedButton = findViewById<View>(R.id.btnOpenAllowedApps)
        val density = resources.displayMetrics.density
        emblem.cameraDistance = 9000f * density

        emblem.alpha = 0f
        emblem.scaleX = 0.55f
        emblem.scaleY = 0.55f
        emblem.translationY = 36f * density
        val emblemIn = AnimatorSet()
        emblemIn.playTogether(
            ObjectAnimator.ofFloat(emblem, View.ALPHA, 0f, 1f),
            ObjectAnimator.ofFloat(emblem, View.SCALE_X, 0.55f, 1f),
            ObjectAnimator.ofFloat(emblem, View.SCALE_Y, 0.55f, 1f),
            ObjectAnimator.ofFloat(emblem, View.TRANSLATION_Y, 36f * density, 0f)
        )
        emblemIn.duration = 650L
        emblemIn.interpolator = OvershootInterpolator(1.4f)

        fun riseIn(view: View, delay: Long): AnimatorSet {
            view.alpha = 0f
            view.translationY = 30f * density
            val set = AnimatorSet()
            set.playTogether(
                ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 30f * density, 0f)
            )
            set.duration = 450L
            set.startDelay = delay
            set.interpolator = DecelerateInterpolator()
            return set
        }

        entranceAnimator = AnimatorSet().apply {
            playTogether(
                emblemIn,
                riseIn(title, 180L),
                riseIn(slogan, 300L),
                riseIn(reason, 420L),
                riseIn(button, 540L),
                riseIn(allowedButton, 640L)
            )
            start()
        }
    }

    // ---------------------------------------------------------------- loops

    private fun startLoops() {
        if (loopAnimators.isNotEmpty()) return
        val density = resources.displayMetrics.density
        val emblem = findViewById<View>(R.id.emblemContainer)
        val shield = findViewById<View>(R.id.ivShield)
        val shadow = findViewById<View>(R.id.emblemShadow)
        shield.cameraDistance = 9000f * density

        // Gentle float + shadow breathing.
        loopAnimators.add(
            ObjectAnimator.ofFloat(
                emblem, View.TRANSLATION_Y, -7f * density, 7f * density
            ).apply {
                duration = 2400L
                startDelay = 700L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = DecelerateInterpolator()
            }
        )
        loopAnimators.add(
            ObjectAnimator.ofFloat(shadow, View.SCALE_X, 0.88f, 1.05f).apply {
                duration = 2400L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = DecelerateInterpolator()
            }
        )
        // Subtle 3D tilt (not sensor based).
        loopAnimators.add(
            ObjectAnimator.ofFloat(shield, View.ROTATION_Y, -9f, 9f).apply {
                duration = 3200L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = DecelerateInterpolator()
            }
        )
        loopAnimators.add(
            ObjectAnimator.ofFloat(shield, View.ROTATION_X, 5f, -5f).apply {
                duration = 2700L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = DecelerateInterpolator()
            }
        )
        // Pulsing rings.
        loopAnimators.add(pulseRing(findViewById(R.id.ringOuter), 0L))
        loopAnimators.add(pulseRing(findViewById(R.id.ringInner), 900L))
        // Orbiting dots.
        loopAnimators.add(
            ObjectAnimator.ofFloat(
                findViewById<View>(R.id.orbitContainer), View.ROTATION, 0f, 360f
            ).apply {
                duration = 16000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
            }
        )
        // Drifting orbs.
        loopAnimators.add(drift(findViewById(R.id.orbTop), 26f * density, 5200L))
        loopAnimators.add(drift(findViewById(R.id.orbBottom), -20f * density, 6400L))
        loopAnimators.add(drift(findViewById(R.id.orbMid), 16f * density, 4600L))

        for (animator in loopAnimators) animator.start()
        startGradientShift()
    }

    private fun pulseRing(ring: View, delay: Long): AnimatorSet {
        val set = AnimatorSet()
        set.playTogether(
            ObjectAnimator.ofFloat(ring, View.SCALE_X, 0.92f, 1.1f),
            ObjectAnimator.ofFloat(ring, View.SCALE_Y, 0.92f, 1.1f),
            ObjectAnimator.ofFloat(ring, View.ALPHA, 0.75f, 0.08f)
        )
        set.duration = 2600L
        set.startDelay = delay
        set.interpolator = DecelerateInterpolator()
        set.addListener(object : Animator.AnimatorListener {
            override fun onAnimationStart(animation: Animator) {}
            override fun onAnimationCancel(animation: Animator) {}
            override fun onAnimationRepeat(animation: Animator) {}
            override fun onAnimationEnd(animation: Animator) {
                // Restart for a continuous pulse unless we are leaving.
                if (!isFinishing && loopAnimators.contains(set)) {
                    set.startDelay = 0L
                    set.start()
                }
            }
        })
        return set
    }

    private fun drift(view: View, distance: Float, durationMs: Long): ObjectAnimator =
        ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, 0f, distance).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator()
        }

    /** Slow accent gradient shift behind everything. */
    private fun startGradientShift() {
        val root = findViewById<View>(R.id.blockRoot)
        val palette = ThemeColors.palette(this)
        val gradient = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.dark, palette.primary)
        )
        root.background = gradient
        val evaluator = ArgbEvaluator()
        gradientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 7000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val start = evaluator.evaluate(f, palette.dark, palette.primary) as Int
                val end = evaluator.evaluate(f, palette.primary, palette.light) as Int
                gradient.colors = intArrayOf(start, end)
            }
            start()
        }
    }

    private fun stopLoops() {
        // Clear first so pulse-ring end listeners do not restart anything.
        val animators = loopAnimators.toList()
        loopAnimators.clear()
        for (animator in animators) animator.cancel()
        gradientAnimator?.cancel()
        gradientAnimator = null
    }
}
