package app.openhikes.core.map

import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.Position

/**
 * MapLibre camera update for this command.
 *
 * Moves that frame something (a point, a single-point fit) carry [focusPadding] as the camera's
 * padding, so what they frame lands in the part of the map the sheet leaves visible. Zoom and
 * north-up keep the camera's current padding: they change how the map is shown rather than what it
 * frames, and must not slide the map because the sheet has moved since the last framed move.
 */
internal fun MapCameraCommand.toCameraUpdate(current: CameraPosition, focusPadding: DpPadding): CameraUpdate =
    when (this) {
        is MapCameraCommand.MoveTo -> CameraUpdate(
            center = Position(longitude = center.longitude, latitude = center.latitude),
            zoom = (zoom ?: current.zoom).coerceIn(MapCameraState.MIN_ZOOM, MapCameraState.MAX_ZOOM),
            bearing = bearing ?: current.bearing,
            pitch = pitch ?: current.pitch,
            padding = focusPadding
        )

        is MapCameraCommand.FitBounds -> CameraUpdate(
            center = Position(longitude = bounds.center.longitude, latitude = bounds.center.latitude),
            zoom = if (bounds.isSinglePoint) FIT_SINGLE_POINT_ZOOM else null,
            padding = focusPadding
        )

        is MapCameraCommand.ZoomIn -> CameraUpdate(
            zoom = (current.zoom + delta).coerceIn(MapCameraState.MIN_ZOOM, MapCameraState.MAX_ZOOM)
        )

        is MapCameraCommand.ZoomOut -> CameraUpdate(
            zoom = (current.zoom - delta).coerceIn(MapCameraState.MIN_ZOOM, MapCameraState.MAX_ZOOM)
        )

        is MapCameraCommand.ResetNorth -> CameraUpdate(bearing = 0.0, pitch = 0.0)
    }

/**
 * How a bounds fit frames a hike or an area: inside [focusPadding], which becomes the camera's
 * padding, with a margin of breathing room around the bounds on top of it.
 */
internal fun fitInsideFocus(focusPadding: DpPadding): CameraFit = CameraFit(
    cameraPadding = focusPadding,
    fitPadding = DpPadding(
        left = FIT_BOUNDS_PADDING,
        top = FIT_BOUNDS_PADDING,
        right = FIT_BOUNDS_PADDING,
        bottom = FIT_BOUNDS_PADDING
    )
)

internal const val FIT_SINGLE_POINT_ZOOM = 14.0
private val FIT_BOUNDS_PADDING = 32.dp
