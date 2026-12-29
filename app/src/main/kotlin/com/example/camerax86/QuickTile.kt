package com.example.camerax86

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel

/**
 * Opens the camera from the Quick Settings, also on the lock screen, where many phones only let their
 * own camera have the shortcut.
 */
class QuickTile : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE // nothing to switch on
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // the replacement needs API 34
    @Suppress("DEPRECATION")
    override fun onClick() {
        val activity = if (isLocked) SecureCameraActivity::class.java else MainActivity::class.java
        val intent = Intent(this, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }
}

/** Before Android 13 only the user can add tiles, by editing the Quick Settings. */
val canOfferQuickTile get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/** Android asks the user. */
fun offerQuickTile(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, QuickTile::class.java), context.getString(R.string.app_name),
        Icon.createWithResource(context, R.drawable.ic_tile), context.mainExecutor
    ) { AppLog.write(LogLevel.INFO, "Tile", "Asked to add the Quick Settings tile, result $it") }
}
