package app.openhikes.core.map

import android.graphics.Bitmap
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapReliefStyle
import app.openhikes.core.model.OpenHikesVectorPaletteId

/** The map an [OffscreenMapRequest] is drawn of. */
internal sealed interface OffscreenMapGround {
    /** An OpenHikes map in [paletteId], with [reliefStyle]'s shading and contour lines if it has any. */
    data class OpenHikes(
        val paletteId: OpenHikesVectorPaletteId,
        val reliefStyle: MapReliefStyle?,
        val sourceSpec: OpenHikesVectorSourceSpec,
        val onDeviceOnly: () -> Boolean = { false }
    ) : OffscreenMapGround

    /** A map another provider serves as a whole style, at [url]. */
    data class RemoteStyle(val url: String) : OffscreenMapGround
}

/**
 * One picture of a map with no map on screen: [ground] around [center] at MapLibre's [zoom], laid
 * out [width] by [height] in density-independent units and drawn [pixelWidth] by [pixelHeight].
 */
internal data class OffscreenMapRequest(
    val ground: OffscreenMapGround,
    val center: GeoCoordinate,
    val zoom: Double,
    val width: Double,
    val height: Double,
    val pixelWidth: Int,
    val pixelHeight: Int
)

/**
 * Draws a map off screen: the walk's share card ([MapLibreTrailMapPictureRenderer]) and the cards of
 * Map Modes ([LiveMapStylePreviewProvider]).
 *
 * Returns `null` unless all of the map could be drawn. A tile that could not be had fails the
 * picture rather than leaving a hole in it.
 */
internal fun interface OffscreenMapDrawer {
    suspend fun draw(request: OffscreenMapRequest): Bitmap?
}
