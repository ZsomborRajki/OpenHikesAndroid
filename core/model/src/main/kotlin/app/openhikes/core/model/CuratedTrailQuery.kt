package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

/**
 * Search-area validation, antimeridian box splitting, and Overpass QL query builders for curated
 * OpenStreetMap `route=hiking` relations.
 */
object CuratedTrailQuery {
    const val MAXIMUM_RADIUS_METERS = 100_000.0
    const val MAXIMUM_OVERPASS_RADIUS_METERS = 40_000.0
    const val MAXIMUM_SPAN_METERS = 20_000.0
    const val MAXIMUM_MEMBER_COUNT = 500
    const val MAXIMUM_ONE_REQUEST_AREA_SQ_METERS = 300_000_000.0
    const val GEOMETRY_BATCH_LIMIT = 25
    const val LISTING_TIMEOUT_SECONDS = 25
    const val GEOMETRY_TIMEOUT_SECONDS = 30

    private const val METERS_PER_DEGREE_LAT = 111_320.0
    private const val MIN_COS_LAT = 0.01
    private const val HALF_FACTOR = 2.0
    private const val HALF_TURN = 180.0
    private const val FULL_TURN = 360.0
    private const val MAX_LAT = 85.0
    private const val OVERPASS_RELATION_FILTER = "rel[\"type\"=\"route\"][\"route\"=\"hiking\"][\"name\"]"

    sealed interface AreaRequest {
        data class Boxes(
            val boxes: List<CuratedTrailBoundingBox>,
            val singleRequest: Boolean,
            val allowsOverpass: Boolean
        ) : AreaRequest

        data class Refused(val refusal: CuratedTrailSearchRefusal) : AreaRequest
    }

    /**
     * Half the longer visible edge in meters when [area] carries [CommunitySearchArea.visibleSpan],
     * or [CommunitySearchArea.radiusMeters] for radius-only callers.
     */
    fun reachMeters(area: CommunitySearchArea): Double {
        val span = area.visibleSpan ?: return area.radiusMeters
        val valid = span.latitudeDelta.isFinite() &&
            span.longitudeDelta.isFinite() &&
            span.latitudeDelta > 0.0 &&
            span.longitudeDelta > 0.0 &&
            area.center.latitude.isFinite() &&
            area.center.longitude.isFinite()
        return if (!valid) {
            Double.NaN
        } else {
            val halfLatMeters = (span.latitudeDelta / HALF_FACTOR) * METERS_PER_DEGREE_LAT
            val cosLat = cos(area.center.latitude * PI / HALF_TURN).coerceAtLeast(MIN_COS_LAT)
            val halfLonMeters = (span.longitudeDelta / HALF_FACTOR) * METERS_PER_DEGREE_LAT * cosLat
            max(halfLatMeters, halfLonMeters)
        }
    }

    fun areaRequest(area: CommunitySearchArea): AreaRequest {
        val reach = reachMeters(area)
        val hasValidCenter = area.center.latitude.isFinite() &&
            area.center.longitude.isFinite() &&
            abs(area.center.latitude) <= MAX_LAT
        return when {
            !hasValidCenter || !reach.isFinite() || reach <= 0.0 ->
                AreaRequest.Refused(CuratedTrailSearchRefusal.NON_FINITE_AREA)
            reach > MAXIMUM_RADIUS_METERS ->
                AreaRequest.Refused(CuratedTrailSearchRefusal.TOO_WIDE)
            else -> {
                val boxes = searchBoxes(area)
                val totalArea = boxes.sumOf { it.areaSquareMeters }
                val allowsOverpass = reach <= MAXIMUM_OVERPASS_RADIUS_METERS
                AreaRequest.Boxes(
                    boxes = boxes,
                    singleRequest = allowsOverpass && totalArea <= MAXIMUM_ONE_REQUEST_AREA_SQ_METERS,
                    allowsOverpass = allowsOverpass
                )
            }
        }
    }

    fun overpassAreaRequest(area: CommunitySearchArea): AreaRequest = when (val request = areaRequest(area)) {
        is AreaRequest.Refused -> request
        is AreaRequest.Boxes -> if (request.allowsOverpass) {
            request
        } else {
            AreaRequest.Refused(CuratedTrailSearchRefusal.WIDER_THAN_OVERPASS)
        }
    }

    fun searchBoxes(area: CommunitySearchArea): List<CuratedTrailBoundingBox> {
        val bounds = area.bounds ?: return centeredSearchBoxes(area)
        val valid = bounds.southLat.isFinite() &&
            bounds.northLat.isFinite() &&
            bounds.westLon.isFinite() &&
            bounds.eastLon.isFinite() &&
            bounds.northLat > bounds.southLat
        return if (valid) {
            splitAntimeridian(
                south = bounds.southLat.coerceIn(-MAX_LAT, MAX_LAT),
                west = bounds.westLon,
                north = bounds.northLat.coerceIn(-MAX_LAT, MAX_LAT),
                east = if (bounds.eastLon < bounds.westLon) bounds.eastLon + FULL_TURN else bounds.eastLon
            )
        } else {
            emptyList()
        }
    }

    private fun centeredSearchBoxes(area: CommunitySearchArea): List<CuratedTrailBoundingBox> {
        val centerLat = area.center.latitude
        val centerLon = RouteGeometry.normalizedLongitude(area.center.longitude)
        val span = area.visibleSpan
        val deltas = if (span != null) {
            val validSpan = span.latitudeDelta.isFinite() &&
                span.longitudeDelta.isFinite() &&
                span.latitudeDelta > 0.0 &&
                span.longitudeDelta > 0.0
            if (validSpan) (span.latitudeDelta / HALF_FACTOR) to (span.longitudeDelta / HALF_FACTOR) else null
        } else if (area.radiusMeters.isFinite() && area.radiusMeters > 0.0) {
            val latDelta = area.radiusMeters / METERS_PER_DEGREE_LAT
            val cosLat = cos(centerLat * PI / HALF_TURN).coerceAtLeast(MIN_COS_LAT)
            val lonDelta = (area.radiusMeters / (METERS_PER_DEGREE_LAT * cosLat)).coerceAtMost(HALF_TURN)
            latDelta to lonDelta
        } else {
            null
        }
        if (deltas == null || !centerLat.isFinite() || !centerLon.isFinite()) return emptyList()
        val (latDelta, lonDelta) = deltas
        val south = (centerLat - latDelta).coerceIn(-MAX_LAT, MAX_LAT)
        val north = (centerLat + latDelta).coerceIn(-MAX_LAT, MAX_LAT)
        return splitAntimeridian(
            south = south,
            west = centerLon - lonDelta,
            north = north,
            east = centerLon + lonDelta
        )
    }

    fun listingQuery(boxes: List<CuratedTrailBoundingBox>): String? {
        if (boxes.isEmpty()) return null
        val filters = boxes.joinToString(separator = "\n") { box ->
            "  $OVERPASS_RELATION_FILTER(${box.overpassLiteral});"
        }
        return "[out:json][timeout:$LISTING_TIMEOUT_SECONDS];\n(\n$filters\n);\nout tags bb;"
    }

    fun listingWithLinesQuery(boxes: List<CuratedTrailBoundingBox>): String? {
        if (boxes.isEmpty()) return null
        val filters = boxes.joinToString(separator = "\n") { box ->
            "  $OVERPASS_RELATION_FILTER(${box.overpassLiteral});"
        }
        return "[out:json][timeout:$LISTING_TIMEOUT_SECONDS];\n(\n$filters\n);\nout geom;"
    }

    fun geometryQuery(relationIds: List<Long>): String? {
        val validIds = relationIds.filter { it > 0L }.distinct().take(GEOMETRY_BATCH_LIMIT)
        if (validIds.isEmpty()) return null
        val joined = validIds.joinToString(separator = ",")
        return "[out:json][timeout:$GEOMETRY_TIMEOUT_SECONDS];\nrel(id:$joined);\nout geom;"
    }

    fun spanMeters(bounds: CuratedTrailBoundingBox): Double = bounds.spanMeters

    fun isDayHike(bounds: CuratedTrailBoundingBox): Boolean = bounds.spanMeters <= MAXIMUM_SPAN_METERS

    private fun splitAntimeridian(
        south: Double,
        west: Double,
        north: Double,
        east: Double
    ): List<CuratedTrailBoundingBox> {
        if (east - west >= FULL_TURN) {
            return listOf(CuratedTrailBoundingBox(south, -HALF_TURN, north, HALF_TURN))
        }
        val normWest = RouteGeometry.normalizedLongitude(west)
        val normEast = RouteGeometry.normalizedLongitude(east)
        return if (normWest <= normEast) {
            listOf(CuratedTrailBoundingBox(south, normWest, north, normEast))
        } else {
            listOf(
                CuratedTrailBoundingBox(south, normWest, north, HALF_TURN),
                CuratedTrailBoundingBox(south, -HALF_TURN, north, normEast)
            )
        }
    }
}
