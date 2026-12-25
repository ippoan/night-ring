package org.ippoan.nightring

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class NightTileService : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        NightController.setManual(this, !NightController.isOn(this))
        render()
    }

    private fun render() {
        val tile = qsTile ?: return
        val on = NightController.isOn(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (on) "ON" else "OFF"
        tile.updateTile()
    }

    companion object {
        fun refresh(ctx: Context) = try {
            requestListeningState(ctx, ComponentName(ctx, NightTileService::class.java))
        } catch (e: RuntimeException) {
            // タイル未追加、またはロック解除前
        }
    }
}
