package io.github.andrewhnn.foldsync.assistant

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import io.github.andrewhnn.foldsync.protocol.ScreenProto
import io.github.andrewhnn.foldsync.screen.ScreenSessions

/** "Mac display" tile: asks the Mac to use the Fold as a display, or to stop if a session is running. */
class MacDisplayTileService : TileService() {
    override fun onStartListening() = refresh()

    override fun onClick() {
        val running = ScreenSessions.current != null
        val why = MacActions.askScreen(this, if (running) ScreenProto.ASK_STOP else ScreenProto.MODE_EXTEND)
        if (why != null) Toast.makeText(applicationContext, why, Toast.LENGTH_SHORT).show()
        refresh(asked = why == null && !running)
    }

    private fun refresh(asked: Boolean = false) {
        val tile = qsTile ?: return
        val session = ScreenSessions.current
        tile.state = if (session != null || asked) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                session?.mode == ScreenProto.MODE_EXTEND -> "On"
                session != null -> "Mirroring"
                asked -> "Starting…"
                else -> null
            }
        }
        tile.updateTile()
    }
}
