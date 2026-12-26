package app.openhikes.core.map

import android.graphics.Bitmap
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkShareMapView

/**
 * What a map picture is drawn of: the ground [view] shows, in [look], [pixelWidth] by
 * [pixelHeight] pixels. [onDeviceOnly] is a live restriction, checked again
 * before each tile request because a background walk can start while a picture waits to draw.
 */
data class TrailMapPictureRequest(
    val view: WalkShareMapView,
    val look: WalkShareMapLook,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val onDeviceOnly: () -> Boolean = { false }
)

/**
 * Seam drawing an OpenHikes map into a picture with no map on screen, for a share card, widget or watch.
 *
 * Returns `null` whenever the whole map cannot be had: with no connection, or Data Saver on a metered
 * network, ground the device does not hold all of (a downloaded map, squares browsed before or kept near
 * a hike), a map square that failed, or a renderer that cannot draw. Never asks for anything a visible
 * map would not: the downloaded maps first, then OpenHikes's own map squares while a connection is
 * allowed. Cancelling the caller cancels the drawing.
 *
 * The picture is opaque and [TrailMapPictureRequest.pixelWidth] by
 * [TrailMapPictureRequest.pixelHeight], with nothing on it but the map: no hiker position, no other
 * hikes, no places or photos.
 */
interface TrailMapPictureRenderer {
    /**
     * The sources of everything [render] draws, which a picture of the map has to credit: taken
     * from the map style it draws, so a source added to that style is credited on the picture too.
     */
    val attribution: MapAttribution

    suspend fun render(request: TrailMapPictureRequest): Bitmap?
}
