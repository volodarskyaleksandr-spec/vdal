package com.vdal

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class EyeTileService : TileService() {

    override fun onTileAdded() { super.onTileAdded(); paint() }

    override fun onStartListening() { super.onStartListening(); paint() }

    override fun onClick() {
        super.onClick()
        val i = Intent(this, TimerService::class.java).setAction(TimerService.A_TOGGLE)
        startForegroundService(i)
        Handler(Looper.getMainLooper()).postDelayed({ paint() }, 400)
    }

    private fun paint() {
        val t = qsTile ?: return
        val sp = getSharedPreferences("vdal", MODE_PRIVATE)
        TimerService.heal(sp)
        val on = sp.getBoolean("enabled", false)
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Глаза 20·20·20"
        t.updateTile()
    }
}
