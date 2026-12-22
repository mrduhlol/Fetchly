package com.fetchly.app.standby

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fetchly.app.R

/**
 * Quick Settings tile (like Shazam's) that toggles Fetchly's warm standby mode
 * so Share -> Fetchly responds immediately without a cold start.
 */
class FetchlyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render(active = StandbyService.isActive.value)
    }

    override fun onClick() {
        super.onClick()
        val nextActive = !StandbyService.isActive.value
        val ok = if (nextActive) {
            StandbyService.start(this)
        } else {
            StandbyService.stop(this)
        }
        render(active = if (ok) nextActive else StandbyService.isActive.value)
    }

    private fun render(active: Boolean) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_standby_label)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (active) R.string.tile_standby_subtitle_on else R.string.tile_standby_subtitle_off,
            )
        }
        tile.updateTile()
    }
}
