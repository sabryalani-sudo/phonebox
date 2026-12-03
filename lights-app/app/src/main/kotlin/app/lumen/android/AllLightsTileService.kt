package app.lumen

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A Quick Settings tile: one tap turns every light off, or on when they're all off. */
class AllLightsTileService : TileService() {
    override fun onStartListening() {
        val app = lumen
        app.scope.launch {
            app.ensureLoaded()
            app.hub.refresh()
            update()
        }
    }

    override fun onClick() {
        val app = lumen
        app.scope.launch {
            app.ensureLoaded()
            val anyOn = app.hub.state.value.onCount > 0
            app.hub.setAll(!anyOn)
            update()
            delay(600)
            update()
        }
    }

    private fun update() {
        val tile = qsTile ?: return
        val on = lumen.hub.state.value.onCount
        tile.state = if (on > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Lights"
        if (android.os.Build.VERSION.SDK_INT >= 29) tile.subtitle = if (on == 0) "All off" else "$on on"
        tile.updateTile()
    }
}
