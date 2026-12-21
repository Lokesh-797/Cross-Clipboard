// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import helium314.keyboard.latin.utils.prefs

/** Quick Settings tile to toggle Cross Clipboard Sync ON/OFF directly from the notification shade. */
@RequiresApi(Build.VERSION_CODES.N)
class CrossSyncTileService : TileService() {

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = prefs().getBoolean(CrossSync.PREF_ENABLED, false)
        val peers = CrossSync.peers()
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Cross Sync"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !enabled -> "Off"
                peers.isNotEmpty() -> "Connected (${peers.size})"
                else -> "Searching…"
            }
        }
        tile.updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val p = prefs()
        val next = !p.getBoolean(CrossSync.PREF_ENABLED, false)
        p.edit().putBoolean(CrossSync.PREF_ENABLED, next).apply()
        CrossSync.restart(applicationContext)
        refreshTile()
    }
}
