package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate

/**
 * One-shot camera instruction consumed by [TrailMapRenderer] and acknowledged by [id].
 */
@Immutable
sealed interface MapCameraCommand {
    val id: Long

    /**
     * Centers the camera on [center]. [followsHiker] marks a move that keeps the camera on the
     * hiker's own latest position (the recording screen following each new point) rather than
     * framing something else, so it must not release My Location tracking.
     */
    data class MoveTo(
        override val id: Long,
        val center: GeoCoordinate,
        val zoom: Double? = null,
        val bearing: Double? = null,
        val pitch: Double? = null,
        val followsHiker: Boolean = false
    ) : MapCameraCommand

    data class FitBounds(override val id: Long, val bounds: GeoBoundingBox) : MapCameraCommand

    data class ZoomIn(override val id: Long, val delta: Double = MapCameraState.DEFAULT_ZOOM_STEP) : MapCameraCommand

    data class ZoomOut(override val id: Long, val delta: Double = MapCameraState.DEFAULT_ZOOM_STEP) : MapCameraCommand

    data class ResetNorth(override val id: Long) : MapCameraCommand
}
