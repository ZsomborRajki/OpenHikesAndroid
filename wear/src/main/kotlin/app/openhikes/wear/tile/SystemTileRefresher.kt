package app.openhikes.wear.tile

import android.content.Context
import androidx.wear.tiles.TileService
import app.openhikes.wear.surfaces.TileRefresher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Asks the system to fetch [PhoneRecordingTileService]'s tile again.
 */
class SystemTileRefresher @Inject constructor(@ApplicationContext private val context: Context) : TileRefresher {
    override fun requestUpdate() {
        TileService.getUpdater(context).requestUpdate(PhoneRecordingTileService::class.java)
    }
}
