package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Single member way of an OpenStreetMap `route=hiking` relation.
 */
data class RawTrailWay(val role: String, val coordinates: List<GeoCoordinate>)

/**
 * Decoded relation metadata and member ways prior to trail polyline assembly.
 */
data class RawTrailRelation(val relationId: Long, val tags: Map<String, String>, val ways: List<RawTrailWay>)

/**
 * Pre-filtered relation candidate ranked by distance from the search center for lazy assembly.
 */
data class TrailCellCandidate(
    val relation: RawTrailRelation,
    val title: String,
    val facts: CuratedTrailFacts,
    val notes: String?,
    val distanceFromCenterMeters: Double
)

/**
 * Pure-JVM geometry assembler and Liang-Barsky bounding-box clipper for curated OpenStreetMap
 * `route=hiking` relations.
 *
 * Joins unordered way members end-to-end (reversing ways as needed) into connected runs, retains
 * the longest connected run when it represents at least [MINIMUM_CONNECTED_SHARE] of the total way
 * length, and rejects relations whose assembled span exceeds [CuratedTrailQuery.MAXIMUM_SPAN_METERS].
 */
object CuratedTrailAssembler {
    const val MINIMUM_CONNECTED_SHARE = 0.6
    const val LOOP_CLOSURE_METERS = 150.0
    const val MINIMUM_ROUTE_METERS = 100.0
    val MAIN_ROLES: Set<String> = setOf("", "forward", "backward", "main")

    private const val MINIMUM_WAY_POINTS = 2
    private const val ANTIMERIDIAN_HALF_TURN = 180.0

    private data class WayRun(val points: List<GeoCoordinate>, val lengthMeters: Double)

    fun assemble(
        relationId: Long,
        title: String,
        tags: Map<String, String>,
        ways: List<RawTrailWay>,
        facts: CuratedTrailFacts,
        notes: String? = null
    ): CuratedTrail? {
        val candidateWays = selectMainWays(ways)
        val totalLength = candidateWays.sumOf { RouteGeometry.lengthMeters(it) }
        val bestRun = if (candidateWays.isNotEmpty() && totalLength >= MINIMUM_ROUTE_METERS) {
            buildConnectedRuns(candidateWays).maxByOrNull { it.lengthMeters }
        } else {
            null
        }
        val bounds = bestRun?.takeIf {
            it.lengthMeters >= MINIMUM_ROUTE_METERS && it.lengthMeters / totalLength >= MINIMUM_CONNECTED_SHARE
        }?.let { CuratedTrailBoundingBox.from(it.points) }?.takeIf(CuratedTrailQuery::isDayHike)
        return if (bestRun != null && bounds != null) {
            val resolvedShape = resolveShape(tags = tags, points = bestRun.points, explicit = facts.shape)
            val route = bestRun.points.map { coord ->
                RouteCoordinate(latitude = coord.latitude, longitude = coord.longitude)
            }
            CuratedTrail(
                relationId = relationId,
                title = title,
                route = route,
                distanceMeters = bestRun.lengthMeters,
                trailhead = bestRun.points.first(),
                bounds = bounds,
                facts = facts.copy(shape = resolvedShape),
                notes = notes
            )
        } else {
            null
        }
    }

    /**
     * Assembles candidates lazily in nearest-first order until [limit] valid trails are produced.
     */
    fun drawn(candidates: List<TrailCellCandidate>, limit: Int): List<CuratedTrail> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val sorted = candidates.sortedWith(
            compareBy<TrailCellCandidate> { it.distanceFromCenterMeters }
                .thenBy { it.relation.relationId }
        )
        return drawnInOrder(sorted, limit)
    }

    /**
     * Assembles [orderedCandidates] lazily in the caller's exact priority order (for example,
     * prefix-first name rank followed by distance) until [limit] valid trails are produced.
     */
    fun drawnInOrder(orderedCandidates: List<TrailCellCandidate>, limit: Int): List<CuratedTrail> {
        if (limit <= 0 || orderedCandidates.isEmpty()) return emptyList()
        val drawn = ArrayList<CuratedTrail>(min(limit, orderedCandidates.size))
        for (candidate in orderedCandidates) {
            if (drawn.size >= limit) break
            val assembled = assemble(
                relationId = candidate.relation.relationId,
                title = candidate.title,
                tags = candidate.relation.tags,
                ways = candidate.relation.ways,
                facts = candidate.facts,
                notes = candidate.notes
            )
            if (assembled != null) drawn.add(assembled)
        }
        return drawn
    }

    /**
     * Whether at least one point of [ways] falls inside the circle defined by [area], testing the
     * relation's bounding [bounds] first (antimeridian-safe) to avoid scanning points of distant
     * routes standing outside the circle in a search box's corner.
     */
    fun reachesCircle(bounds: CuratedTrailBoundingBox, ways: List<RawTrailWay>, area: CommunitySearchArea): Boolean {
        val center = area.center
        val radius = area.radiusMeters
        val validRadius = radius.isFinite() && radius > 0.0
        return validRadius &&
            nearestBoxDistanceMeters(center, bounds) <= radius &&
            ways.any { way ->
                way.coordinates.any { coord -> RouteGeometry.distanceMeters(center, coord) <= radius }
            }
    }

    fun relationIntersectsAnyBox(ways: List<RawTrailWay>, boxes: List<CuratedTrailBoundingBox>): Boolean {
        if (boxes.isEmpty()) return false
        return ways.any { way -> wayIntersectsAnyBox(way.coordinates, boxes) }
    }

    fun wayIntersectsAnyBox(points: List<GeoCoordinate>, boxes: List<CuratedTrailBoundingBox>): Boolean = when {
        points.isEmpty() -> false
        points.size == 1 -> boxes.any { box -> pointInBox(points.first(), box) }
        else -> (0 until points.lastIndex).any { index ->
            val a = points[index]
            val b = points[index + 1]
            boxes.any { box -> segmentIntersectsBox(a, b, box) }
        }
    }

    /**
     * Liang-Barsky segment-rectangle intersection in WGS-84 degree space.
     *
     * Antimeridian-crossing segments (`|lonB - lonA| > 180°`) are unwrapped along the shorter
     * longitudinal span and clipped on both sides of `±180°` so split search boxes never drop
     * trails that cross the date line.
     */
    fun segmentIntersectsBox(a: GeoCoordinate, b: GeoCoordinate, box: CuratedTrailBoundingBox): Boolean {
        val rawDx = b.longitude - a.longitude
        return when {
            pointInBox(a, box) || pointInBox(b, box) -> true
            kotlin.math.abs(rawDx) <= ANTIMERIDIAN_HALF_TURN ->
                clipSegmentToBox(a.longitude, a.latitude, b.longitude, b.latitude, box)
            else -> {
                val unwrappedDx = if (rawDx > 0.0) rawDx - FULL_TURN_DEGREES else rawDx + FULL_TURN_DEGREES
                val x1 = a.longitude + unwrappedDx
                val shift = if (x1 > ANTIMERIDIAN_HALF_TURN) -FULL_TURN_DEGREES else FULL_TURN_DEGREES
                clipSegmentToBox(a.longitude, a.latitude, x1, b.latitude, box) ||
                    clipSegmentToBox(a.longitude + shift, a.latitude, x1 + shift, b.latitude, box)
            }
        }
    }

    private fun selectMainWays(ways: List<RawTrailWay>): List<List<GeoCoordinate>> {
        val valid = ways.filter { it.coordinates.size >= MINIMUM_WAY_POINTS }
        val main = valid.filter { it.role.trim().lowercase() in MAIN_ROLES }
        val chosen = if (main.isNotEmpty()) main else valid
        return chosen.map { it.coordinates }
    }

    private fun buildConnectedRuns(ways: List<List<GeoCoordinate>>): List<WayRun> {
        val used = BooleanArray(ways.size)
        val byEndpoint = HashMap<EndpointKey, MutableList<Int>>(ways.size * 2)
        ways.forEachIndexed { index, points ->
            byEndpoint.getOrPut(endpointKey(points.first())) { ArrayList() }.add(index)
            byEndpoint.getOrPut(endpointKey(points.last())) { ArrayList() }.add(index)
        }
        val runs = ArrayList<WayRun>()
        for (seedIndex in ways.indices) {
            if (used[seedIndex]) continue
            used[seedIndex] = true
            val chain = ArrayDeque<GeoCoordinate>(ways[seedIndex].size)
            ways[seedIndex].forEach(chain::addLast)
            extendChain(chain = chain, ways = ways, used = used, byEndpoint = byEndpoint, atEnd = true)
            extendChain(chain = chain, ways = ways, used = used, byEndpoint = byEndpoint, atEnd = false)
            val list = chain.toList()
            runs.add(WayRun(points = list, lengthMeters = RouteGeometry.lengthMeters(list)))
        }
        return runs
    }

    private fun extendChain(
        chain: ArrayDeque<GeoCoordinate>,
        ways: List<List<GeoCoordinate>>,
        used: BooleanArray,
        byEndpoint: Map<EndpointKey, List<Int>>,
        atEnd: Boolean
    ) {
        while (true) {
            val anchor = if (atEnd) chain.last() else chain.first()
            val key = endpointKey(anchor)
            val nextIndex = byEndpoint[key]?.firstOrNull { !used[it] } ?: return
            used[nextIndex] = true
            val nextWay = ways[nextIndex]
            val startsAtAnchor = endpointKey(nextWay.first()) == key
            if (atEnd) {
                val oriented = if (startsAtAnchor) nextWay else nextWay.asReversed()
                for (i in 1 until oriented.size) chain.addLast(oriented[i])
            } else {
                val oriented = if (startsAtAnchor) nextWay.asReversed() else nextWay
                for (i in oriented.lastIndex - 1 downTo 0) chain.addFirst(oriented[i])
            }
        }
    }

    private fun resolveShape(
        tags: Map<String, String>,
        points: List<GeoCoordinate>,
        explicit: TrailShape?
    ): TrailShape {
        if (explicit != null) return explicit
        return when (tags["roundtrip"]?.trim()?.lowercase()) {
            "yes" -> TrailShape.LOOP
            "no" -> TrailShape.POINT_TO_POINT
            else -> if (RouteGeometry.distanceMeters(points.first(), points.last()) <= LOOP_CLOSURE_METERS) {
                TrailShape.LOOP
            } else {
                TrailShape.POINT_TO_POINT
            }
        }
    }
}

private const val FULL_TURN_DEGREES = 360.0
private const val ENDPOINT_QUANTIZATION_FACTOR = 10_000_000.0

private data class EndpointKey(val lat: Long, val lon: Long)

private fun endpointKey(coord: GeoCoordinate): EndpointKey = EndpointKey(
    lat = (coord.latitude * ENDPOINT_QUANTIZATION_FACTOR).roundToLong(),
    lon = (coord.longitude * ENDPOINT_QUANTIZATION_FACTOR).roundToLong()
)

private fun nearestBoxDistanceMeters(center: GeoCoordinate, bounds: CuratedTrailBoundingBox): Double {
    val clampedLat = center.latitude.coerceIn(bounds.south, bounds.north)
    var best = Double.POSITIVE_INFINITY
    for (offset in doubleArrayOf(0.0, -FULL_TURN_DEGREES, FULL_TURN_DEGREES)) {
        val shiftedLon = (center.longitude + offset).coerceIn(bounds.west, bounds.east)
        val dist = RouteGeometry.distanceMeters(
            center,
            GeoCoordinate(latitude = clampedLat, longitude = RouteGeometry.normalizedLongitude(shiftedLon))
        )
        if (dist < best) best = dist
    }
    return best
}

private fun pointInBox(point: GeoCoordinate, box: CuratedTrailBoundingBox): Boolean =
    point.latitude in box.south..box.north && point.longitude in box.west..box.east

private fun clipSegmentToBox(ax: Double, ay: Double, bx: Double, by: Double, box: CuratedTrailBoundingBox): Boolean {
    val dx = bx - ax
    val dy = by - ay
    var t0 = 0.0
    var t1 = 1.0
    val clip = doubleArrayOf(
        -dx,
        ax - box.west,
        dx,
        box.east - ax,
        -dy,
        ay - box.south,
        dy,
        box.north - ay
    )
    var intersects = true
    var i = 0
    while (i < clip.size && intersects) {
        val p = clip[i]
        val q = clip[i + 1]
        if (p == 0.0) {
            if (q < 0.0) intersects = false
        } else {
            val ratio = q / p
            if (p < 0.0) {
                if (ratio > t1) intersects = false else t0 = max(t0, ratio)
            } else {
                if (ratio < t0) intersects = false else t1 = min(t1, ratio)
            }
        }
        i += 2
    }
    return intersects && t0 <= t1
}
