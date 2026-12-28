package com.fetchly.app.standby

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.fetchly.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Settings tile (like Shazam's) that toggles Fetchly's warm standby mode
 * so Share -> Fetchly responds immediately without a cold start.
 */
class FetchlyTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            StandbyService.isActive.collect { render(it) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // A successful request can still be denied during foreground promotion.
        if (StandbyService.isActive.value) {
            StandbyService.stop(this)
        } else if (!StandbyService.start(this)) {
            render(active = false)
        }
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
