package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GeoCoordinate

/**
 * Pure Kotlin camera snapshot exposed across `:core:map` without leaking MapLibre SDK types.
 */
@Immutable
data class MapCameraState(
    val center: GeoCoordinate = DEFAULT_CENTER,
    val zoom: Double = DEFAULT_ZOOM,
    val bearing: Double = 0.0,
    val pitch: Double = 0.0
) {
    fun zoomedIn(delta: Double = DEFAULT_ZOOM_STEP): MapCameraState =
        copy(zoom = (zoom + delta).coerceIn(MIN_ZOOM, MAX_ZOOM))

    fun zoomedOut(delta: Double = DEFAULT_ZOOM_STEP): MapCameraState =
        copy(zoom = (zoom - delta).coerceIn(MIN_ZOOM, MAX_ZOOM))

    fun resetNorth(): MapCameraState = copy(bearing = 0.0, pitch = 0.0)

    /**
     * Whether the map is turned away from north or tilted enough for a compass to be worth
     * showing. Bearings are compared the short way around, so `359.6°` counts as north-up.
     */
    val isRotatedOrTilted: Boolean
        get() {
            val wrapped = ((bearing % FULL_TURN_DEGREES) + FULL_TURN_DEGREES) % FULL_TURN_DEGREES
            val offNorth = minOf(wrapped, FULL_TURN_DEGREES - wrapped)
            return offNorth >= NORTH_UP_TOLERANCE_DEGREES || pitch >= NORTH_UP_TOLERANCE_DEGREES
        }

    companion object {
        private const val DEFAULT_LATITUDE = 47.7215
        private const val DEFAULT_LONGITUDE = 12.8250
        const val DEFAULT_ZOOM = 11.0
        const val DEFAULT_ZOOM_STEP = 1.0
        const val MIN_ZOOM = 1.0
        const val MAX_ZOOM = 20.0
        private const val FULL_TURN_DEGREES = 360.0
        private const val NORTH_UP_TOLERANCE_DEGREES = 1.0

        val DEFAULT_CENTER = GeoCoordinate(
            latitude = DEFAULT_LATITUDE,
            longitude = DEFAULT_LONGITUDE
        )
    }
}
