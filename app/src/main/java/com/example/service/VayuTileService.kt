package com.example.service

import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.VayuApplication
import com.example.core.AgentStatus
import com.example.overlay.OverlayService

class VayuTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? VayuApplication ?: return
        val active = app.stateHolder.state.value.status != AgentStatus.IDLE ||
            app.stateHolder.state.value.overlayRunning
        if (active) {
            AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_STOP)
            OverlayService.stop(this)
        } else {
            AgentForegroundService.sendAction(this, AgentForegroundService.ACTION_START_MIC)
            if (Settings.canDrawOverlays(this)) {
                OverlayService.start(this)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? VayuApplication ?: return
        val st = app.stateHolder.state.value
        tile.state = if (st.status != AgentStatus.IDLE || st.overlayRunning) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        tile.label = "Vayu"
        tile.updateTile()
    }
}
