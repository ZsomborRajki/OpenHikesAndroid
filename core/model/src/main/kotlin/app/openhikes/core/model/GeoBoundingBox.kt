package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Axis-aligned geographic bounding box in WGS-84 coordinates. [from] keeps a crossing of
 * the date line together by letting [eastLon] run past 180°. [center] is always on the globe.
 */
@Serializable
data class GeoBoundingBox(val southLat: Double, val westLon: Double, val northLat: Double, val eastLon: Double) {
    init {
        require(southLat <= northLat) {
            "southLat ($southLat) must be <= northLat ($northLat)"
        }
    }

    val center: GeoCoordinate
        get() = GeoCoordinate(
            latitude = (southLat + northLat) / MIDPOINT_DIVISOR,
            longitude = RouteGeometry.normalizedLongitude((westLon + eastLon) / MIDPOINT_DIVISOR)
        )

    val isSinglePoint: Boolean
        get() = southLat == northLat && westLon == eastLon

    companion object {
        private const val HALF_TURN = 180.0
        private const val FULL_TURN = 360.0
        private const val MIDPOINT_DIVISOR = 2.0

        fun from(coordinates: List<GeoCoordinate>): GeoBoundingBox? {
            if (coordinates.isEmpty()) return null
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (coord in coordinates) {
                if (coord.latitude < minLat) minLat = coord.latitude
                if (coord.latitude > maxLat) maxLat = coord.latitude
                if (coord.longitude < minLon) minLon = coord.longitude
                if (coord.longitude > maxLon) maxLon = coord.longitude
            }
            val box = GeoBoundingBox(minLat, minLon, maxLat, maxLon)
            return if (maxLon - minLon <= HALF_TURN) box else box.acrossDateLine(coordinates)
        }

        private fun GeoBoundingBox.acrossDateLine(coordinates: List<GeoCoordinate>): GeoBoundingBox {
            // Cut the globe in the largest empty gap. Separate islands need not come in
            // geographic order, and a country may span more than half the globe.
            val longitudes = DoubleArray(coordinates.size)
            coordinates.forEachIndexed { index, point -> longitudes[index] = point.longitude }
            longitudes.sort()
            var widestGap = westLon + FULL_TURN - eastLon
            var cut = 0
            for (index in 1 until longitudes.size) {
                val gap = longitudes[index] - longitudes[index - 1]
                if (gap > widestGap) {
                    widestGap = gap
                    cut = index
                }
            }
            if (cut == 0) return this
            return copy(westLon = longitudes[cut], eastLon = longitudes[cut - 1] + FULL_TURN)
        }
    }
}
