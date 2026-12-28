package com.airswipe.app.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.airswipe.app.TileTrampolineActivity
import com.airswipe.app.data.AppPreferences

class AirSwipeTileService : TileService() {

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(
                    context,
                    ComponentName(context, AirSwipeTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = AppPreferences(this)

        if (GestureBridge.isCameraRunning) {
            // 1-tap turn OFF: stops Camera & (by default) immediately disables Accessibility so Banking apps work!
            if (prefs.disableAccessibilityOnStop && GestureBridge.accessibilityService != null) {
                Toast.makeText(this, "🏦 Đã tắt AirSwipe & Trợ năng (Vào Ngân hàng OK)", Toast.LENGTH_SHORT).show()
                GestureBridge.disableAccessibilityNow(showResumeNotification = true)
            } else {
                AirSwipeCameraService.stop(this)
            }
            refreshTile(forceInactive = true)
        } else {
            // Launch fast trampoline: enables directly if possible, or jumps straight to highlighted AirSwipe toggle
            val intent = Intent(this, TileTrampolineActivity::class.java).apply {
                action = TileTrampolineActivity.ACTION_QUICK_RESUME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    100,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun refreshTile(forceInactive: Boolean = false) {
        val tile = qsTile ?: return
        val cameraOn = !forceInactive && GestureBridge.isCameraRunning && !GestureBridge.isPaused
        val a11yOn = !forceInactive && GestureBridge.accessibilityService != null

        tile.state = if (cameraOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "AirSwipe"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                forceInactive || (!GestureBridge.isCameraRunning && !a11yOn) -> "Đã tắt (Bank OK)"
                !GestureBridge.isCameraRunning && a11yOn -> "Chờ bật"
                GestureBridge.isPaused -> "Tạm dừng"
                else -> "Đang bật"
            }
        }
        tile.updateTile()
    }
}
