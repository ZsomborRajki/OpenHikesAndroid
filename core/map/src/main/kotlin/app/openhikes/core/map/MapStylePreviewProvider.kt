package app.openhikes.core.map

import androidx.compose.ui.graphics.ImageBitmap
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.TilePreviewFrame

/**
 * Seam for asynchronously drawing a Map Modes card from the map it stands for, over the ground of a
 * [TilePreviewFrame].
 *
 * Returns `null` when the whole card cannot be drawn (offline with the ground not on the device,
 * Data Saver, or a tile that failed), allowing UI cards to show their stylized cartographic fallback
 * immediately without blocking or touching the network in tests.
 */
interface MapStylePreviewProvider {
    suspend fun loadPreview(style: MapStyle, frame: TilePreviewFrame): ImageBitmap?
}
