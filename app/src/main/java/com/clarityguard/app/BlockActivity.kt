package com.clarityguard.app

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class BlockActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REASON = "extra_reason"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_block)
        val reason = intent.getStringExtra(EXTRA_REASON)
        if (!reason.isNullOrBlank()) {
            findViewById<TextView>(R.id.tvBlockReason).text = reason
        }
        findViewById<Button>(R.id.btnGoHome).setOnClickListener { goHome() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val reason = intent.getStringExtra(EXTRA_REASON)
        if (!reason.isNullOrBlank()) {
            findViewById<TextView>(R.id.tvBlockReason).text = reason
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goHome()
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN)
        home.addCategory(Intent.CATEGORY_HOME)
        home.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        startActivity(home)
        finish()
    }
}
