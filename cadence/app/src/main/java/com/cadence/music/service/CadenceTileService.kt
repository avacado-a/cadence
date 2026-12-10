package com.cadence.music.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.cadence.music.CadenceApplication

class CadenceTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? CadenceApplication ?: return
        app.container.playbackController.togglePlayPause()
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? CadenceApplication ?: return
        val pc = app.container.playbackController
        val isPlaying = pc.isPlaying.value
        val track = pc.currentTrack.value
        val incognito = app.container.settingsRepository.settings.value.incognitoMode

        tile.state = if (isPlaying) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = track?.title ?: "Cadence"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                incognito -> "Incognito • ${track?.artistDisplay ?: "Paused"}"
                track != null -> track.artistDisplay
                else -> "Tap to play"
            }
        }
        tile.updateTile()
    }
}
