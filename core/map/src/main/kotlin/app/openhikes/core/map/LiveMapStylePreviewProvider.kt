package app.openhikes.core.map

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleKind
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.model.TilePreviewSource
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production [MapStylePreviewProvider]: every card of Map Modes drawn from its own map over the same
 * ground. A raster map's card is its tiles ([HttpMapStylePreviewProvider]); a vector map has no
 * picture to fetch, so its card is that map drawn off screen ([OffscreenMapDrawer]).
 *
 * An OpenHikes map is also tried with no connection: its tiles come from a downloaded country or
 * those browsed before, and one that nothing on the device holds fails the card. Another provider's
 * map is drawn only while a connection is allowed.
 *
 * Finished cards are kept in memory by map and ground, so reopening Map Modes draws nothing again. An
 * OpenHikes map counts as another one once a country is downloaded or deleted, or its server's
 * archive changes. A card drawn without a connection may stand on coarser tiles than its map has, so
 * it is kept apart and drawn anew once there is one; one whose connection came or went while it was
 * drawn could be either, and is not kept.
 */
@Singleton
internal class LiveMapStylePreviewProvider @Inject constructor(
    private val rasterPreviews: HttpMapStylePreviewProvider,
    private val drawer: OffscreenMapDrawer,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val vectorTileArchivesManager: VectorTileArchivesManager
) : MapStylePreviewProvider {
    private val finished = object : LinkedHashMap<FinishedCard, ImageBitmap>(FINISHED_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FinishedCard, ImageBitmap>?): Boolean =
            size > FINISHED_CAPACITY
    }

    override suspend fun loadPreview(style: MapStyle, frame: TilePreviewFrame): ImageBitmap? =
        when (TilePreviewSource.from(style)) {
            is TilePreviewSource.RasterTiles -> rasterPreviews.loadPreview(style, frame)
            is TilePreviewSource.VectorMap -> drawVectorPreview(style, frame)
        }

    private suspend fun drawVectorPreview(style: MapStyle, frame: TilePreviewFrame): ImageBitmap? {
        val isOnline = isOnline()
        val ground = groundOf(style, isOnline) ?: return null
        val card = FinishedCard(ground, frame, isOnline)
        return synchronized(finished) { finished[card] } ?: draw(card)
    }

    private suspend fun draw(card: FinishedCard): ImageBitmap? {
        val drawn = drawer.draw(requestFor(card.ground, card.frame))?.asImageBitmap()
        if (drawn != null && isOnline() == card.isOnline) synchronized(finished) { finished[card] = drawn }
        return drawn
    }

    private suspend fun isOnline(): Boolean = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed

    private fun groundOf(style: MapStyle, isOnline: Boolean): OffscreenMapGround? =
        if (style.kind == MapStyleKind.OPENHIKES_VECTOR) {
            OffscreenMapGround.OpenHikes(
                paletteId = style.vectorPalette ?: OpenHikesVectorPaletteId.CARTO_LIGHT,
                reliefStyle = style.reliefStyle,
                sourceSpec = liveMapSourceSpec()
            )
        } else {
            style.urlTemplate?.takeIf { isOnline }?.let(OffscreenMapGround::RemoteStyle)
        }

    /** The live map's sources, so a card asks for the squares that map already drew here. */
    private fun liveMapSourceSpec(): OpenHikesVectorSourceSpec {
        val active = vectorTileArchivesManager.activeSource.value
        val maxZoom = openHikesVectorMaxZoom(active?.maximumZoom)
        return OpenHikesVectorSourceSpec(
            archiveRevision = offlineTileArchives.archiveRevision.value,
            onlineRecoveryGeneration = 0L,
            activeBasemapArchive = active?.basemapArchiveName,
            activeExtrasArchive = active?.extras?.archiveName,
            basemapMaxZoom = maxZoom,
            extrasMaxZoom = maxZoom
        )
    }

    /**
     * [frame] as MapLibre draws it. A raster tile is 256 units wide and MapLibre's own are 512, so
     * the same ground at the same scale is one zoom less.
     */
    private fun requestFor(ground: OffscreenMapGround, frame: TilePreviewFrame): OffscreenMapRequest {
        val side = RASTER_TILE_UNITS * TilePreviewFrame.TILES_PER_SIDE
        return OffscreenMapRequest(
            ground = ground,
            center = frame.center,
            zoom = frame.z - 1.0,
            width = side.toDouble(),
            height = side.toDouble(),
            pixelWidth = side,
            pixelHeight = side
        )
    }

    private data class FinishedCard(val ground: OffscreenMapGround, val frame: TilePreviewFrame, val isOnline: Boolean)

    private companion object {
        const val RASTER_TILE_UNITS = 256

        /** Two grounds of every vector map, at half a megabyte a card. */
        const val FINISHED_CAPACITY = 10
        const val LOAD_FACTOR = 0.75f
    }
}
