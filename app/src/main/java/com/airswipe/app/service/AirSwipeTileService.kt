package com.airswipe.app.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.airswipe.app.TileTrampolineActivity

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
        if (GestureBridge.isCameraRunning) {
            AirSwipeCameraService.stop(this)
            refreshTile(forceInactive = true)
        } else {
            // Android 14+ requires foreground activity state to launch a camera FGS
            val intent = Intent(this, TileTrampolineActivity::class.java).apply {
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
        val active = !forceInactive && GestureBridge.isCameraRunning && !GestureBridge.isPaused
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "AirSwipe"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                forceInactive || !GestureBridge.isCameraRunning -> "Đang tắt"
                GestureBridge.isPaused -> "Tạm dừng"
                else -> "Đang bật"
            }
        }
        tile.updateTile()
    }
}
