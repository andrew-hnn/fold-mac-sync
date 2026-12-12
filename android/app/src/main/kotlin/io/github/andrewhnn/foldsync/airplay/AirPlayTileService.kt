package io.github.andrewhnn.foldsync.airplay

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings entry for the FoldSync AirPlay picker and active cast. */
class AirPlayTileService : TileService() {
    override fun onStartListening() = update()

    override fun onClick() {
        if (CastStatus.receiver.value != null || CastStatus.connecting.value != null) {
            AudioCastService.stop(this)
            update()
        } else if (isLocked) {
            unlockAndRun { openPicker() }
        } else {
            openPicker()
        }
    }

    private fun update() {
        val receiver = CastStatus.receiver.value
        val connecting = CastStatus.connecting.value
        qsTile?.apply {
            state = if (receiver == null && connecting == null) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) {
                subtitle = receiver ?: connecting?.let { "Connecting…" } ?: "Choose a device"
            }
            updateTile()
        }
    }

    private fun openPicker() {
        val intent = Intent(this, AirPlayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        fun refresh(context: Context) {
            requestListeningState(context, ComponentName(context, AirPlayTileService::class.java))
        }
    }
}
