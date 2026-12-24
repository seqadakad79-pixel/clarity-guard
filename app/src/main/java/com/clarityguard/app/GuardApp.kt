package com.clarityguard.app

import android.app.Application

/**
 * Installs a crash recorder so a crash on the user's phone leaves evidence
 * in Diagnostics (last crash + stack summary) instead of a silent exit.
 * The previous handler still runs, so Android's normal crash behaviour
 * (process restart) is unchanged.
 */
class GuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    Prefs.recordCrash(this, thread.name, error)
                } catch (ignored: Exception) {
                }
                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
        } catch (ignored: Exception) {
        }
    }
}
