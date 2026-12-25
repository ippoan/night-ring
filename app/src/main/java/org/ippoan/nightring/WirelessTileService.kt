package org.ippoan.nightring

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class WirelessTileService : TileService() {
    private var unobserve: (() -> Unit)? = null

    override fun onStartListening() {
        unobserve?.invoke()
        unobserve = WirelessController.observe(this, ::render)
        render()
    }

    override fun onStopListening() {
        unobserve?.invoke()
        unobserve = null
    }

    override fun onDestroy() {
        onStopListening()
        super.onDestroy()
    }

    override fun onClick() {
        // ロックしたままの他人に、デバッグを入れさせない
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        if (!WirelessController.supported || !WirelessController.granted(this)) return openApp()
        WirelessController.setManual(this, !WirelessController.isOn(this))
        render()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(Notifications.openMain(this))
        else @Suppress("DEPRECATION") startActivityAndCollapse(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun render() {
        val tile = qsTile ?: return
        val on = WirelessController.isOn(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (!WirelessController.granted(this)) "許可が必要" else if (on && WirelessProbe.dead) "止まっています" else if (on) "ON" else "OFF"
        tile.updateTile()
    }

    companion object {
        fun refresh(ctx: Context) = try {
            requestListeningState(ctx, ComponentName(ctx, WirelessTileService::class.java))
        } catch (e: RuntimeException) {
            // タイル未追加、またはロック解除前
        }
    }
}
