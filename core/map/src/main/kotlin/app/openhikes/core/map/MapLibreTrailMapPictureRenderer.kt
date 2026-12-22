package app.openhikes.core.map

import android.graphics.Bitmap
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileSource
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

/**
 * [TrailMapPictureRenderer] drawing the OpenHikes map off screen ([OffscreenMapDrawer]).
 *
 * The map is only drawn when all of it can be had. With no connection allowed (offline, or Data
 * Saver on a metered network) every square the picture needs must be in a downloaded map before
 * anything starts ([trailMapPictureSourceSpec]). While drawing, any map square that cannot be had
 * fails the picture rather than leaving a hole in it, and the card keeps the line alone.
 */
@Singleton
internal class MapLibreTrailMapPictureRenderer @Inject constructor(
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val vectorTileArchivesManager: VectorTileArchivesManager,
    private val drawer: OffscreenMapDrawer
) : TrailMapPictureRenderer {
    /** The OpenHikes map's credits: [render] draws its base layers, with no relief and no hiking routes. */
    override val attribution: MapAttribution = MapAttribution.forStyle(MapStyleId.OPENHIKES, showsHikingRoutes = false)

    override suspend fun render(request: TrailMapPictureRequest): Bitmap? {
        val sourceSpec = if (request.pixelWidth > 0 && request.pixelHeight > 0) {
            trailMapPictureSourceSpec(
                view = request.view,
                allowsNetwork = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed,
                active = vectorTileArchivesManager.activeSource.value,
                offline = offlineTileArchives
            )
        } else {
            null
        }
        return sourceSpec?.let { spec -> drawer.draw(offscreenRequest(request, spec)) }
    }

    private fun offscreenRequest(request: TrailMapPictureRequest, sourceSpec: OpenHikesVectorSourceSpec) =
        OffscreenMapRequest(
            ground = OffscreenMapGround.OpenHikes(
                paletteId = when (request.look) {
                    WalkShareMapLook.LIGHT -> OpenHikesVectorPaletteId.CARTO_LIGHT
                    WalkShareMapLook.DARK -> OpenHikesVectorPaletteId.DARK
                },
                reliefStyle = null,
                sourceSpec = sourceSpec
            ),
            center = request.view.center,
            zoom = request.view.zoom,
            width = request.view.card.width,
            height = request.view.card.height,
            pixelWidth = request.pixelWidth,
            pixelHeight = request.pixelHeight
        )
}

/**
 * Where a share card's map squares come from, or `null` when the map may not be drawn now.
 *
 * With [allowsNetwork] false (no connection, or Data Saver on a metered network) every base map
 * square the picture needs must be in a downloaded map, read at the zoom MapLibre draws it at, so
 * nothing is asked of the network the hiker has not allowed. A trail too long for its squares to be
 * listed ([WalkShareMapView.MAXIMUM_SQUARES]) is then not drawn.
 */
internal fun trailMapPictureSourceSpec(
    view: WalkShareMapView,
    allowsNetwork: Boolean,
    active: VectorTileSource?,
    offline: OfflineTileArchiveSource
): OpenHikesVectorSourceSpec? {
    val (basemapMaxZoom, extrasMaxZoom) = resolveOpenHikesVectorZooms(
        allowRemoteRequests = allowsNetwork,
        onlineMaxZoom = active?.maximumZoom,
        offlineBasemapMaxZoom = offline.maximumBasemapZoom.value,
        offlineExtrasMaxZoom = offline.maximumExtrasZoom.value
    )
    val spec = OpenHikesVectorSourceSpec(
        archiveRevision = offline.archiveRevision.value,
        onlineRecoveryGeneration = 0L,
        activeBasemapArchive = active?.basemapArchiveName,
        activeExtrasArchive = active?.extras?.archiveName,
        basemapMaxZoom = basemapMaxZoom,
        extrasMaxZoom = extrasMaxZoom
    )
    val isDownloaded = !allowsNetwork &&
        offline.maximumBasemapZoom.value > 0 &&
        view.squares(floor(view.zoom).toInt().coerceIn(0, basemapMaxZoom))?.all(offline::containsTile) == true
    return spec.takeIf { allowsNetwork || isDownloaded }
}
