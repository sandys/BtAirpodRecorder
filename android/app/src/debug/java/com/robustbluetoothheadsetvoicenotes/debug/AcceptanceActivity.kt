package com.robustbluetoothheadsetvoicenotes.debug

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Debug-only adb trigger (see AndroidManifest.xml in src/debug for the security rationale).
 * Stays alive (foreground) until the command finished so the microphone foreground service is
 * started and the recorder opened while the app is visible, then finishes itself.
 */
class AcceptanceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        dispatch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatch(intent)
    }

    private fun dispatch(intent: Intent?) {
        AcceptanceController.handle(applicationContext, intent?.extras) {
            runOnUiThread { if (!isFinishing && !isDestroyed) finish() }
        }
    }
}
