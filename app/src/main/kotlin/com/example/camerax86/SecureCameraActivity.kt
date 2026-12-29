package com.example.camerax86

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * The camera on top of the lock screen. Whoever holds the phone can take photos, but only sees those
 * taken since it was opened. The normal activity never shows without unlocking.
 */
class SecureCameraActivity : MainActivity() {
    override val onlyNewPhotos = true

    /** The next one to turn the screen on may be someone else, so they shouldn't find it open. */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // It can arrive late, when a double press of the power button has already opened this.
            if (!getSystemService(PowerManager::class.java).isInteractive) finishAndRemoveTask()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(
            this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        super.onDestroy()
    }
}
