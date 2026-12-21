package dev.decibelle.app.tile

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.decibelle.app.DecibelleApp
import dev.decibelle.app.R
import dev.decibelle.app.audio.DecibelleAudioService

class DecibelleTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? DecibelleApp ?: return
        val enabled = app.stateHolder.toggleMasterEnabled()
        DecibelleAudioService.setMaster(this, enabled)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? DecibelleApp ?: return
        val state = app.stateHolder.uiState.value
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_decibelle)
        tile.label = getString(R.string.tile_label)
        tile.state = if (state.isMasterEnabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (state.isMasterEnabled) {
                state.activeDevice.displayName
            } else {
                "Bypassed"
            }
        }
        tile.updateTile()
    }
}
