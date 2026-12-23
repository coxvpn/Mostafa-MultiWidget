package app.myipwidget

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick-settings tile: the country/IP at a glance (the live speed while the
 * speed service is running and traffic moves). A tap refreshes the IP and
 * the widgets; the tile then redraws with the fresh values.
 */
class QsTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        // refresh everything (IP, weather, dollar) and redraw the tile after
        IpWidget.refresh(applicationContext, force = true) {
            try { updateTile() } catch (e: Exception) { }
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val app = applicationContext
        val display = IpLookup.cachedDisplay(app)
        val online = NetWatch.isOnline(app) && !IpLookup.isOffline(app)
        val speed = SpeedService.lastSpeed
        tile.label = getString(R.string.qs_tile_label)
        tile.icon = Icon.createWithResource(app, R.drawable.ic_qs_tile)
        tile.state = if (online) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val subtitle = when {
            speed >= 20 * 1024.0 -> speedText(speed) + "  ·  " + display.flag + " " + display.title
            display.ip.isNotEmpty() -> display.flag + " " + display.title + "  ·  " + display.ip
            else -> display.flag + " " + display.title
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = subtitle + if (IpWidget.ipStale(app)) " •" else ""
        }
        tile.contentDescription = tile.label.toString() + ": " + subtitle
        tile.updateTile()
    }

    private fun speedText(bytesPerSecond: Double): String {
        val kb = bytesPerSecond / 1024.0
        return if (kb >= 1000.0) {
            String.format(java.util.Locale.US, "%.1f MB/s", kb / 1024.0)
        } else {
            kb.toInt().toString() + " KB/s"
        }
    }
}
