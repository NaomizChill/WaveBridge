package com.ilya.tvstream.sender.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.StartCaptureTrampolineActivity

class WaveBridgeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            val active = SenderForegroundService.isStreamingGlobal
            label = getString(if (active) R.string.phone_action_return_phone else R.string.phone_tile_label)
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val isActive = SenderForegroundService.isStreamingGlobal
        val launchIntent = Intent(this, StartCaptureTrampolineActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(StartCaptureTrampolineActivity.EXTRA_STOP_IF_ACTIVE, isActive)
        }
        val pi = PendingIntent.getActivity(
            this,
            100,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        unlockAndRun {
            val launched = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(launchIntent)
                }
            }.isSuccess
            if (!launched) {
                runCatching { startActivity(launchIntent) }
            }
        }
    }
}
