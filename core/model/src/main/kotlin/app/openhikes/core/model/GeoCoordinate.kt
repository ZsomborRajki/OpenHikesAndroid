package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * WGS-84 geographic coordinate pair used across OpenHikes routes and places.
 */
@Serializable
data class GeoCoordinate(val latitude: Double, val longitude: Double) {
    init {
        require(isLatitude(latitude)) {
            "Latitude must be finite and within [$MIN_LATITUDE, $MAX_LATITUDE], was $latitude"
        }
        require(isLongitude(longitude)) {
            "Longitude must be finite and within [$MIN_LONGITUDE, $MAX_LONGITUDE], was $longitude"
        }
    }

    companion object {
        const val MIN_LATITUDE = -90.0
        private const val MAX_LATITUDE = 90.0
        const val MIN_LONGITUDE = -180.0
        private const val MAX_LONGITUDE = 180.0

        /**
         * Whether [latitude] and [longitude] name a place on Earth, so a [GeoCoordinate] can hold them.
         * What reads positions from a file, a link, a sensor, or the network asks this first.
         */
        fun isOnGlobe(latitude: Double, longitude: Double): Boolean = isLatitude(latitude) && isLongitude(longitude)

        private fun isLatitude(degrees: Double): Boolean = degrees.isFinite() && degrees in MIN_LATITUDE..MAX_LATITUDE

        private fun isLongitude(degrees: Double): Boolean =
            degrees.isFinite() && degrees in MIN_LONGITUDE..MAX_LONGITUDE
    }
}
