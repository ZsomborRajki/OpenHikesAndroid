package app.openhikes.core.model

/**
 * Geometric helpers for offline country outlines: distance to nearest polygon border and
 * padded map camera framing bounds.
 */
object OfflineCountryGeometry {
    private const val METERS_PER_KM = 1_000.0
    private const val FRAME_PADDING_FACTOR = 1.2
    private const val HALF_FACTOR = 0.5
    private const val MAX_LATITUDE = 85.05112878
    private const val MAX_LONGITUDE = 180.0

    /**
     * Approximate shortest distance in kilometers from [from] to [country]'s polygon outline
     * (`0.0` when [from] lies inside the outline).
     */
    fun distanceKm(country: OfflineCountry, from: GeoCoordinate): Double {
        if (country.contains(longitude = from.longitude, latitude = from.latitude)) return 0.0
        var bestMeters = Double.POSITIVE_INFINITY
        for (ring in country.outline) {
            var previous = ring.lastOrNull()?.coordinate()
            for (vertex in ring) {
                val end = vertex.coordinate()
                if (previous != null && end != null) {
                    // Project along the short way round, then measure on the sphere. Far away,
                    // either endpoint can be closer than the projection on the flat map.
                    val fraction = RouteGeometry.project(from, previous, end).fraction
                    bestMeters = minOf(bestMeters, RouteGeometry.distanceMeters(from, end))
                    if (fraction > 0.0 && fraction < 1.0) {
                        val nearest = RouteGeometry.interpolate(previous, end, fraction)
                        bestMeters = minOf(bestMeters, RouteGeometry.distanceMeters(from, nearest))
                    }
                }
                previous = end
            }
        }
        if (!bestMeters.isFinite()) {
            val bounds = country.bounds
            val nearest = GeoCoordinate(
                latitude = from.latitude.coerceIn(bounds.south, bounds.north),
                longitude = from.longitude.coerceIn(bounds.west, bounds.east)
            )
            bestMeters = RouteGeometry.distanceMeters(from, nearest)
        }
        return bestMeters / METERS_PER_KM
    }

    private fun List<Double>.coordinate(): GeoCoordinate? =
        if (size >= 2 && GeoCoordinate.isOnGlobe(this[1], this[0])) GeoCoordinate(this[1], this[0]) else null

    /**
     * Padded bounding box suitable for framing [country] on the map camera (`1.2x` span padding).
     */
    fun framingBoundingBox(country: OfflineCountry): GeoBoundingBox {
        val raw = outlineBoundingBox(country) ?: country.bounds.toGeoBoundingBox()
        val latSpan = (raw.northLat - raw.southLat).coerceAtLeast(0.05)
        val lonSpan = (raw.eastLon - raw.westLon).coerceAtLeast(0.05)
        val extraLat = latSpan * (FRAME_PADDING_FACTOR - 1.0) * HALF_FACTOR
        val extraLon = lonSpan * (FRAME_PADDING_FACTOR - 1.0) * HALF_FACTOR
        return GeoBoundingBox(
            southLat = (raw.southLat - extraLat).coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            westLon = (raw.westLon - extraLon).coerceIn(-MAX_LONGITUDE, MAX_LONGITUDE),
            northLat = (raw.northLat + extraLat).coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            eastLon = (raw.eastLon + extraLon).coerceIn(-MAX_LONGITUDE, MAX_LONGITUDE)
        )
    }

    private fun outlineBoundingBox(country: OfflineCountry): GeoBoundingBox? {
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        var found = false
        for (ring in country.outline) {
            for (vertex in ring) {
                if (vertex.size < 2) continue
                val lon = vertex[0]
                val lat = vertex[1]
                if (lat < minLat) minLat = lat
                if (lat > maxLat) maxLat = lat
                if (lon < minLon) minLon = lon
                if (lon > maxLon) maxLon = lon
                found = true
            }
        }
        if (!found) return null
        return GeoBoundingBox(
            southLat = minLat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            westLon = minLon.coerceIn(-MAX_LONGITUDE, MAX_LONGITUDE),
            northLat = maxLat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE),
            eastLon = maxLon.coerceIn(-MAX_LONGITUDE, MAX_LONGITUDE)
        )
    }
}
