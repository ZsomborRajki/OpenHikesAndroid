package app.openhikes.core.map

import android.graphics.Bitmap
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.OpenHikesVectorPaletteId
import app.openhikes.core.model.TileAddress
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
 * Saver on a metered network) every square the picture needs must be on the device before anything
 * starts: in a downloaded map ([trailMapPictureSourceSpec]), or else among those and the squares
 * browsed before or kept near a hike ([heldMapPictureSourceSpec]). While drawing, any map square that
 * cannot be had fails the picture rather than leaving a hole in it, and the trail is shown as its line
 * alone.
 */
@Singleton
internal class MapLibreTrailMapPictureRenderer @Inject constructor(
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val offlineTileArchives: OfflineTileArchiveSource,
    private val vectorTileArchivesManager: VectorTileArchivesManager,
    private val basemapTiles: OpenHikesBasemapTileProvider,
    private val extrasTiles: OpenHikesExtrasTileProvider,
    private val drawer: OffscreenMapDrawer
) : TrailMapPictureRenderer {
    /** The OpenHikes map's credits: [render] draws its base layers, with no relief and no hiking routes. */
    override val attribution: MapAttribution = MapAttribution.forMapPictures

    override suspend fun render(request: TrailMapPictureRequest): Bitmap? {
        if (request.pixelWidth <= 0 || request.pixelHeight <= 0) return null
        return sourceSpec(request.view, request.onDeviceOnly())?.let { drawer.draw(offscreenRequest(request, it)) }
    }

    private suspend fun sourceSpec(view: WalkShareMapView, onDeviceOnly: Boolean): OpenHikesVectorSourceSpec? {
        val active = vectorTileArchivesManager.activeSource.value
        return trailMapPictureSourceSpec(
            view = view,
            allowsNetwork = !onDeviceOnly && tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed,
            active = active,
            offline = offlineTileArchives
        ) ?: heldMapPictureSourceSpec(view, active, offlineTileArchives.archiveRevision.value) { square ->
            basemapTiles.holds(square) && extrasTiles.holds(square)
        }
    }

    private fun offscreenRequest(request: TrailMapPictureRequest, sourceSpec: OpenHikesVectorSourceSpec) =
        OffscreenMapRequest(
            ground = OffscreenMapGround.OpenHikes(
                paletteId = when (request.look) {
                    WalkShareMapLook.LIGHT -> OpenHikesVectorPaletteId.CARTO_LIGHT
                    WalkShareMapLook.DARK -> OpenHikesVectorPaletteId.DARK
                },
                reliefStyle = null,
                sourceSpec = sourceSpec,
                onDeviceOnly = request.onDeviceOnly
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
 * Where a picture's map squares come from while the network or the downloaded maps have them all, or
 * `null` when they do not.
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

/**
 * The live map's sources, for a picture drawn with no connection from what that map left on the
 * device, or `null` when [isHeld] is not so of every square.
 *
 * Asked at the zoom the picture is drawn at: the providers would also cut a square from one held
 * further out, but a picture is kept longer than a look at the map, and by a watch for as long as it has
 * the trail, so one without its paths is worse than none until there is a connection.
 */
internal suspend fun heldMapPictureSourceSpec(
    view: WalkShareMapView,
    active: VectorTileSource?,
    archiveRevision: Long,
    isHeld: suspend (TileAddress) -> Boolean
): OpenHikesVectorSourceSpec? {
    val maxZoom = openHikesVectorMaxZoom(active?.maximumZoom)
    val squares = view.squares(floor(view.zoom).toInt().coerceIn(0, maxZoom))
    return OpenHikesVectorSourceSpec(
        archiveRevision = archiveRevision,
        onlineRecoveryGeneration = 0L,
        activeBasemapArchive = active?.basemapArchiveName,
        activeExtrasArchive = active?.extras?.archiveName,
        basemapMaxZoom = maxZoom,
        extrasMaxZoom = maxZoom
    ).takeIf { squares != null && squares.all { square -> isHeld(square) } }
}
