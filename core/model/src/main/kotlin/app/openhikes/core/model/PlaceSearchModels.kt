package app.openhikes.core.model

import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Geographic bounding box formatted for Overpass filters and place-square overlap checks.
 */
data class PlaceSearchBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    val overpassLiteral: String
        get() = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", south, west, north, east)

    fun overlaps(other: PlaceSearchBox): Boolean =
        other.south <= north && south <= other.north && other.west <= east && west <= other.east

    fun toGeoBoundingBox(): GeoBoundingBox = GeoBoundingBox(
        southLat = south,
        westLon = west,
        northLat = north,
        eastLon = east
    )
}

/**
 * Search region described by center + radius and optional explicit viewport bounds.
 */
data class PlaceSearchArea(val center: GeoCoordinate, val radiusMeters: Double, val bounds: GeoBoundingBox? = null) {
    fun contains(coordinate: GeoCoordinate): Boolean {
        val explicitBounds = bounds
        return if (explicitBounds != null) {
            val lon = RouteGeometry.normalizedLongitude(coordinate.longitude)
            val west = RouteGeometry.normalizedLongitude(explicitBounds.westLon)
            val east = RouteGeometry.normalizedLongitude(explicitBounds.eastLon)
            coordinate.latitude in explicitBounds.southLat..explicitBounds.northLat &&
                (explicitBounds.eastLon - explicitBounds.westLon >= FULL_TURN || longitudeInSpan(lon, west, east))
        } else {
            RouteGeometry.distanceMeters(center, coordinate) <= radiusMeters
        }
    }

    companion object {
        private const val FULL_TURN = 360.0
        private const val HALF_TURN = 180.0
        private const val MIN_COS_LAT = 0.01

        private fun longitudeInSpan(lon: Double, west: Double, east: Double): Boolean = if (west <= east) {
            lon in west..east
        } else {
            lon >= west || lon <= east
        }

        fun fromBounds(bounds: GeoBoundingBox): PlaceSearchArea {
            val latDelta = (bounds.northLat - bounds.southLat).coerceAtLeast(0.0)
            val normWest = RouteGeometry.normalizedLongitude(bounds.westLon)
            val normEast = RouteGeometry.normalizedLongitude(bounds.eastLon)
            val lonSpan = when {
                bounds.eastLon - bounds.westLon >= FULL_TURN -> FULL_TURN
                normWest <= normEast -> normEast - normWest
                else -> (FULL_TURN - normWest) + normEast
            }
            val centerLat = (bounds.southLat + bounds.northLat) / 2.0
            val centerLon = if (lonSpan >= FULL_TURN) {
                0.0
            } else {
                RouteGeometry.normalizedLongitude(normWest + lonSpan / 2.0)
            }
            val center = GeoCoordinate(latitude = centerLat, longitude = centerLon)
            val cosLat = cos(centerLat * PI / HALF_TURN).coerceAtLeast(MIN_COS_LAT)
            val halfLat = (latDelta / 2.0) * RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val halfLon = (lonSpan / 2.0) * RouteGeometry.METERS_PER_DEGREE_LATITUDE * cosLat
            return PlaceSearchArea(
                center = center,
                radiusMeters = max(halfLat, halfLon),
                bounds = bounds
            )
        }
    }
}

/**
 * Reason a remote place search could not complete.
 */
enum class PlaceSearchOutage {
    OFFLINE,

    /** Nothing was asked, because Data Saver is on and the network is metered. */
    DATA_SAVER,
    RATE_LIMITED,
    UNAVAILABLE
}

/**
 * Outcome of querying [TrailPointSource.places].
 */
sealed interface TrailPointSearchResult {
    /** A search may succeed entirely or partly from stored squares, without an outage. */
    data class Places(val places: List<TrailPoint>, val cachedIds: Set<String> = emptySet()) : TrailPointSearchResult

    /** [hasTimedOut] when OpenStreetMap's server was asked and the whole wait for it ran out. */
    data class Failed(val outage: PlaceSearchOutage, val hasTimedOut: Boolean = false) : TrailPointSearchResult
}

/**
 * Seam supplying OpenStreetMap places for corridor, area, and nearby searches.
 */
interface TrailPointSource {
    val isAvailable: Boolean

    suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult

    /**
     * [places] from the pre-built squares alone, for a search whose Overpass request has already
     * timed out: an area they do not cover is refused at once.
     */
    suspend fun placesWithoutOverpass(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult =
        TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE)

    /**
     * What a refused search stands in with: the places this device holds within [area], of the
     * kinds in [symbols] (and any drawn as no known symbol), nearest its center, at most [limit].
     * Filtered before [limit] is spent, so a dense car park never crowds out a summit asked for;
     * see [CachedPlaceStandIn]. Never reaches the network.
     */
    suspend fun cachedPlaces(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>, limit: Int): List<TrailPoint> =
        emptyList()
}

/**
 * One 1°-by-1° square of OpenHikes's pre-built OpenStreetMap places grid (`PlaceSquareGrid`).
 */
data class PlaceSquare(val row: Int, val column: Int)

/**
 * Global 1° grid contract shared with `tiles.openhikes.app/places-<build>/9/<col>/<row>.bin`.
 */
object PlaceSquareGrid {
    const val GENERATION = 1
    const val SQUARES_PER_DEGREE = 1
    const val ROW_COUNT = 180
    const val COLUMN_COUNT = 360
    const val ARCHIVE_ZOOM = 9

    private const val QUARTER_TURN_DEGREES = 90.0
    private const val HALF_TURN_DEGREES = 180.0
    private const val NAME_PREFIX = "places$GENERATION"
    private const val NAME_PARTS = 3

    fun squaresCovering(box: PlaceSearchBox): List<PlaceSquare> {
        val valid = box.south.isFinite() &&
            box.west.isFinite() &&
            box.north.isFinite() &&
            box.east.isFinite() &&
            box.south <= box.north &&
            box.west <= box.east
        if (!valid) return emptyList()
        val startRow = rowOfLatitude(box.south)
        val endRow = rowOfLatitude(box.north)
        val firstCol = unwrappedColumn(box.west)
        val lastCol = unwrappedColumn(box.east)
        val columns = if (lastCol - firstCol < COLUMN_COUNT) {
            (firstCol..lastCol).map(::wrapColumn)
        } else {
            (0 until COLUMN_COUNT).toList()
        }
        val result = ArrayList<PlaceSquare>((endRow - startRow + 1) * columns.size)
        for (row in startRow..endRow) {
            for (column in columns) {
                result.add(PlaceSquare(row = row, column = column))
            }
        }
        return result
    }

    fun recordName(square: PlaceSquare): String = "${NAME_PREFIX}_${square.row}_${square.column}"

    fun squareNamed(name: String): PlaceSquare? {
        val parts = name.split('_')
        val row = parts.takeIf { it.size == NAME_PARTS && it[0] == NAME_PREFIX }?.get(1)?.toIntOrNull()
        val column = row?.let { parts[2].toIntOrNull() }
        val validRow = row != null && row in 0 until ROW_COUNT
        val validCol = column != null && column in 0 until COLUMN_COUNT
        return if (validRow && validCol) {
            PlaceSquare(row = row, column = column)
        } else {
            null
        }
    }

    private fun rowOfLatitude(latitude: Double): Int {
        val index = floor((latitude + QUARTER_TURN_DEGREES) * SQUARES_PER_DEGREE).toInt()
        return index.coerceIn(0, ROW_COUNT - 1)
    }

    private fun unwrappedColumn(longitude: Double): Int =
        floor((longitude + HALF_TURN_DEGREES) * SQUARES_PER_DEGREE).toInt()

    private fun wrapColumn(column: Int): Int {
        val rem = column % COLUMN_COUNT
        return if (rem < 0) rem + COLUMN_COUNT else rem
    }
}

/**
 * OpenStreetMap place tag table, tie-breaking rules, search-box math, and Overpass query builder.
 */
object TrailPointQuery {
    const val MAXIMUM_RADIUS_METERS = 10_000.0
    const val TIMEOUT_SECONDS = 25
    const val MAXIMUM_RESULTS = 40
    const val MAXIMUM_STORED_RESULTS = MAXIMUM_RESULTS * 5
    const val MAXIMUM_SQUARES_PER_SEARCH = 35

    private const val MIN_COS_LAT = 0.01
    private const val HALF_TURN = 180.0
    private const val FULL_TURN = 360.0
    private const val MAX_LAT = 85.0

    data class Kind(
        val key: String,
        val value: String,
        val symbol: TrailPlaceSymbol,
        val includesAreas: Boolean = false
    )

    val kinds: List<Kind> = listOf(
        Kind("natural", "peak", TrailPlaceSymbol.SUMMIT),
        Kind("natural", "saddle", TrailPlaceSymbol.SUMMIT),
        Kind("waterway", "waterfall", TrailPlaceSymbol.WATER),
        Kind("natural", "spring", TrailPlaceSymbol.WATER),
        Kind("amenity", "drinking_water", TrailPlaceSymbol.WATER),
        Kind("tourism", "alpine_hut", TrailPlaceSymbol.SHELTER, includesAreas = true),
        Kind("tourism", "wilderness_hut", TrailPlaceSymbol.SHELTER, includesAreas = true),
        Kind("amenity", "shelter", TrailPlaceSymbol.SHELTER, includesAreas = true),
        Kind("tourism", "viewpoint", TrailPlaceSymbol.VIEWPOINT),
        Kind("tourism", "camp_site", TrailPlaceSymbol.CAMP, includesAreas = true),
        Kind("amenity", "parking", TrailPlaceSymbol.PARKING)
    )

    val searchableSymbols: List<TrailPlaceSymbol> = kinds.map { it.symbol }.distinct()

    fun searchBoxes(area: PlaceSearchArea): List<PlaceSearchBox> {
        if (!area.radiusMeters.isFinite() || area.radiusMeters <= 0.0 || area.radiusMeters > MAXIMUM_RADIUS_METERS) {
            return emptyList()
        }
        val explicit = area.bounds
        return if (explicit != null) {
            splitAntimeridian(explicit.southLat, explicit.westLon, explicit.northLat, explicit.eastLon)
        } else {
            val latDelta = area.radiusMeters / MAP_METERS_PER_DEGREE
            val cosLat = cos(area.center.latitude * PI / HALF_TURN).coerceAtLeast(MIN_COS_LAT)
            val lonDelta = (area.radiusMeters / (MAP_METERS_PER_DEGREE * cosLat)).coerceAtMost(HALF_TURN)
            val south = (area.center.latitude - latDelta).coerceIn(-MAX_LAT, MAX_LAT)
            val north = (area.center.latitude + latDelta).coerceIn(-MAX_LAT, MAX_LAT)
            val west = area.center.longitude - lonDelta
            val east = area.center.longitude + lonDelta
            splitAntimeridian(south, west, north, east)
        }
    }

    fun overpassQuery(
        boxes: List<PlaceSearchBox>,
        symbols: Set<TrailPlaceSymbol> = searchableSymbols.toSet()
    ): String? {
        val asked = kinds.filter { it.symbol in symbols }
        if (boxes.isEmpty() || asked.isEmpty()) return null
        val filters = buildString {
            for (box in boxes) {
                for (kind in asked) {
                    val element = if (kind.includesAreas) "nwr" else "node"
                    append("  $element[\"${kind.key}\"=\"${kind.value}\"](${box.overpassLiteral});\n")
                }
            }
        }.trimEnd('\n')
        return "[out:json][timeout:$TIMEOUT_SECONDS];\n(\n$filters\n);\nout tags bb;"
    }

    /** Every symbol [tags] can be drawn as, the preferred one first. */
    fun symbolsFor(tags: Map<String, String>, isArea: Boolean = false): List<TrailPlaceSymbol> = kinds
        .filter { kind -> (!isArea || kind.includesAreas) && tags[kind.key] == kind.value }
        .map { it.symbol }
        .distinct()

    private fun splitAntimeridian(south: Double, west: Double, north: Double, east: Double): List<PlaceSearchBox> {
        if (east - west >= FULL_TURN) {
            return listOf(PlaceSearchBox(south, -HALF_TURN, north, HALF_TURN))
        }
        val normWest = RouteGeometry.normalizedLongitude(west)
        val normEast = RouteGeometry.normalizedLongitude(east)
        return if (normWest <= normEast) {
            listOf(PlaceSearchBox(south, normWest, north, normEast))
        } else {
            listOf(
                PlaceSearchBox(south, normWest, north, HALF_TURN),
                PlaceSearchBox(south, -HALF_TURN, north, normEast)
            )
        }
    }
}

/**
 * Ranks candidate places against the route line (or area center when no line exists),
 * excluding already marked places first.
 */
object TrailPointRanking {
    fun excluding(placed: List<TrailPoint>, found: List<TrailPoint>): List<TrailPoint> =
        TrailPlaceHolding.unheld(found, placed)

    fun chosen(
        found: List<TrailPoint>,
        route: List<RouteCoordinate>,
        center: GeoCoordinate?,
        limit: Int = TrailPointQuery.MAXIMUM_RESULTS
    ): List<TrailPoint> {
        if (found.size <= limit) return found
        val anchors = TrailPlaceOrder.anchors(found, route)
        return if (anchors.isEmpty()) {
            if (center == null) {
                found.take(limit)
            } else {
                found.map { it to RouteGeometry.distanceMeters(center, it.coordinate) }
                    .sortedBy { it.second }
                    .take(limit)
                    .map { it.first }
            }
        } else {
            found.map { it to (anchors[it.id]?.offRouteMeters ?: Double.POSITIVE_INFINITY) }
                .sortedBy { it.second }
                .take(limit)
                .map { it.first }
        }
    }

    fun offered(
        found: List<TrailPoint>,
        route: List<RouteCoordinate>,
        area: PlaceSearchArea?,
        excluding: List<TrailPoint>,
        limit: Int = TrailPointQuery.MAXIMUM_RESULTS
    ): List<TrailPoint> = chosen(
        found = excluding(excluding, found),
        route = route,
        center = area?.center,
        limit = limit
    )
}

/**
 * Slices a saved hike's walked runs into bounded corridor search circles and merges/filters
 * OpenStreetMap places along the trail without wasting budget across pause transfers.
 */
object TrailPlaceCorridorSearch {
    const val STRETCH_RADIUS_METERS = 5_000.0
    const val MARGIN_METERS = 150.0
    const val MAXIMUM_AREAS = 12

    /** One corridor may include both successful stretches and cached stand-ins. */
    data class Outcome(
        val rows: List<TrailPlaceRow>,
        val outage: PlaceSearchOutage? = null,
        val cachedIds: Set<String> = emptySet()
    ) {
        val places: List<TrailPoint>
            get() = rows.map { it.place }
    }

    fun marginMeters(reaching: Double): Double = max(reaching, TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS) -
        TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS +
        MARGIN_METERS

    fun areas(
        route: List<RouteCoordinate>,
        reaching: Double = TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS
    ): List<PlaceSearchArea> = areas(
        route = route,
        stretchRadius = STRETCH_RADIUS_METERS - MARGIN_METERS,
        margin = marginMeters(reaching),
        maximumAreas = MAXIMUM_AREAS,
        ceiling = TrailPointQuery.MAXIMUM_RADIUS_METERS
    )

    fun areas(
        route: List<RouteCoordinate>,
        stretchRadius: Double,
        margin: Double,
        maximumAreas: Int,
        ceiling: Double
    ): List<PlaceSearchArea> {
        if (route.size <= 1) return emptyList()
        var radius = stretchRadius + margin
        while (true) {
            val cut = cutAreas(route, radius, margin)
            if (cut.size <= maximumAreas || radius >= ceiling) {
                return cut.take(maximumAreas)
            }
            radius = min(radius * 2.0, ceiling)
        }
    }

    /**
     * Asks about each stretch in turn. Overpass is not asked again once a request to it has timed
     * out: a silent server would cost that whole wait again for every stretch left.
     */
    suspend fun search(
        route: List<RouteCoordinate>,
        excluding: List<TrailPoint>,
        source: TrailPointSource,
        symbols: Set<TrailPlaceSymbol>,
        reaching: Double = TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS
    ): Outcome {
        val found = ArrayList<TrailPoint>()
        val cached = ArrayList<TrailPoint>()
        var firstOutage: PlaceSearchOutage? = null
        var hasTimedOut = false
        for (area in areas(route, reaching)) {
            val result = if (hasTimedOut) {
                source.placesWithoutOverpass(area, symbols)
            } else {
                source.places(area, symbols)
            }
            when (result) {
                is TrailPointSearchResult.Places -> result.places.forEach { place ->
                    if (place.id in result.cachedIds) cached.add(place) else found.add(place)
                }
                is TrailPointSearchResult.Failed -> {
                    hasTimedOut = hasTimedOut || result.hasTimedOut
                    if (firstOutage == null) firstOutage = result.outage
                    cached.addAll(source.cachedPlaces(area, symbols, TrailPointQuery.MAXIMUM_STORED_RESULTS))
                }
            }
        }
        // Overlapping stretches can return the same element. Let kept see its live version first.
        val liveIds = found.mapTo(mutableSetOf()) { it.id }
        found.addAll(cached.filterNot { it.id in liveIds })
        val wanted = found.filter { place -> place.isShownAmong(symbols) }
        val rows = kept(wanted, route, excluding, reaching)
        return Outcome(
            rows = rows,
            outage = firstOutage,
            cachedIds = rows.mapNotNullTo(mutableSetOf()) { it.id.takeUnless(liveIds::contains) }
        )
    }

    fun kept(
        found: List<TrailPoint>,
        route: List<RouteCoordinate>,
        excluding: List<TrailPoint>,
        reaching: Double = TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS
    ): List<TrailPlaceRow> {
        val seen = HashSet<String>()
        val unique = found.filter { place ->
            val key = place.osm?.elementKey
            key == null || seen.add(key)
        }
        val fresh = TrailPlaceHolding.unheld(unique, excluding)
        val effectiveReach = max(reaching, TrailPlaceAnchor.TOUCHED_OFF_ROUTE_METERS)
        return TrailPlaceOrder.ordered(fresh, route).filter { row ->
            row.offRouteMeters != null && row.offRouteMeters <= effectiveReach
        }
    }

    private fun cutAreas(route: List<RouteCoordinate>, radius: Double, margin: Double): List<PlaceSearchArea> {
        val result = ArrayList<PlaceSearchArea>()
        var box: CorridorBox? = null
        val runs = route.toTrailRuns()
        val step = radius - margin
        for (run in runs.walkedRuns) {
            val points = densified(route.subList(run.first, run.last + 1), step)
            points.forEachIndexed { offset, point ->
                val current = box
                if (current == null) {
                    box = CorridorBox(point)
                } else {
                    val grown = current.including(point)
                    if (grown.radiusMeters + margin <= radius) {
                        box = grown
                    } else {
                        result.add(current.toArea(margin))
                        val seed = if (offset == 0) point else current.last
                        box = CorridorBox(seed).including(point)
                    }
                }
            }
        }
        box?.let { result.add(it.toArea(margin)) }
        return result
    }

    private fun densified(run: List<RouteCoordinate>, step: Double): List<RouteCoordinate> {
        if (step <= 0.0 || run.size < 2) return run
        val result = ArrayList<RouteCoordinate>(run.size)
        result.add(run.first())
        for (i in 0 until run.lastIndex) {
            val from = run[i]
            val to = run[i + 1]
            val length = RouteGeometry.distanceMeters(from.coordinate, to.coordinate)
            val pieces = ceil(length / step).toInt()
            if (pieces > 1) {
                for (index in 1 until pieces) {
                    val interpolated = RouteGeometry.interpolate(
                        from.coordinate,
                        to.coordinate,
                        index.toDouble() / pieces.toDouble()
                    )
                    result.add(
                        RouteCoordinate(
                            latitude = interpolated.latitude,
                            longitude = interpolated.longitude
                        )
                    )
                }
            }
            result.add(to)
        }
        return result
    }

    private class CorridorBox(
        val south: Double,
        val west: Double,
        val north: Double,
        val east: Double,
        val last: RouteCoordinate,
        val lastLongitude: Double
    ) {
        constructor(point: RouteCoordinate) : this(
            south = point.latitude,
            west = point.longitude,
            north = point.latitude,
            east = point.longitude,
            last = point,
            lastLongitude = point.longitude
        )

        fun including(point: RouteCoordinate): CorridorBox {
            val unwrappedLon = lastLongitude +
                RouteGeometry.normalizedLongitudeDelta(point.longitude - last.longitude)
            return CorridorBox(
                south = min(south, point.latitude),
                west = min(west, unwrappedLon),
                north = max(north, point.latitude),
                east = max(east, unwrappedLon),
                last = point,
                lastLongitude = unwrappedLon
            )
        }

        val center: GeoCoordinate
            get() = GeoCoordinate(
                latitude = (south + north) / 2.0,
                longitude = RouteGeometry.normalizedLongitude((west + east) / 2.0)
            )

        val radiusMeters: Double
            get() = RouteGeometry.distanceMeters(
                GeoCoordinate(south, RouteGeometry.normalizedLongitude(west)),
                GeoCoordinate(north, RouteGeometry.normalizedLongitude(east))
            ) / 2.0

        fun toArea(margin: Double): PlaceSearchArea = PlaceSearchArea(
            center = center,
            radiusMeters = radiusMeters + margin
        )
    }
}

/**
 * Framing and area math for *Places Nearby* during an active recording.
 */
object PlacesNearbyFrame {
    const val MINIMUM_SPAN_METERS = 2_000.0
    const val PADDING = 1.4
    private const val MIN_COS_LAT = 0.01
    private const val HALF_TURN = 180.0
    private const val MAX_LAT = 85.0

    fun region(line: List<GeoCoordinate>, position: GeoCoordinate?): GeoBoundingBox? {
        val points = buildList {
            addAll(line)
            if (position != null) add(position)
        }
        val focus = position ?: points.lastOrNull() ?: return null
        val framed = fitted(points)
        val area = areaOf(framed)
        return if (area.radiusMeters <= TrailPointQuery.MAXIMUM_RADIUS_METERS) {
            framed
        } else {
            fitted(listOf(focus))
        }
    }

    fun areaOf(bounds: GeoBoundingBox): PlaceSearchArea = PlaceSearchArea.fromBounds(bounds)

    private fun fitted(points: List<GeoCoordinate>): GeoBoundingBox {
        val raw = GeoBoundingBox.from(points) ?: GeoBoundingBox(0.0, 0.0, 0.0, 0.0)
        val center = raw.center
        val cosLat = cos(center.latitude * PI / HALF_TURN).coerceAtLeast(MIN_COS_LAT)
        val latMeters = max((raw.northLat - raw.southLat) * MAP_METERS_PER_DEGREE * PADDING, MINIMUM_SPAN_METERS)
        val lonMeters = max(
            (raw.eastLon - raw.westLon) * MAP_METERS_PER_DEGREE * cosLat * PADDING,
            MINIMUM_SPAN_METERS
        )
        val halfLatDeg = (latMeters / 2.0) / MAP_METERS_PER_DEGREE
        val halfLonDeg = ((lonMeters / 2.0) / (MAP_METERS_PER_DEGREE * cosLat)).coerceAtMost(HALF_TURN)
        return GeoBoundingBox(
            southLat = (center.latitude - halfLatDeg).coerceIn(-MAX_LAT, MAX_LAT),
            westLon = RouteGeometry.normalizedLongitude(center.longitude - halfLonDeg),
            northLat = (center.latitude + halfLatDeg).coerceIn(-MAX_LAT, MAX_LAT),
            eastLon = RouteGeometry.normalizedLongitude(center.longitude + halfLonDeg)
        )
    }
}

/**
 * One row of *Places Nearby* with its direct distance from the hiker's origin.
 */
data class PlacesNearbyEntry(val entry: TrailPlaceAroundEntry, val meters: Double?) {
    val id: String
        get() = entry.id

    companion object {
        fun sorted(
            held: List<TrailPlaceRow>,
            candidates: List<TrailPlaceRow>,
            origin: GeoCoordinate?
        ): List<PlacesNearbyEntry> {
            val measured = TrailPlaceAroundEntry.listed(held, candidates).map { item ->
                PlacesNearbyEntry(
                    entry = item,
                    meters = origin?.let { RouteGeometry.distanceMeters(it, item.row.place.coordinate) }
                )
            }
            return measured.sortedBy { it.meters ?: Double.POSITIVE_INFINITY }
        }
    }
}

/**
 * Nearby OSM place matching offered at the top of *Add Place* while recording.
 */
object NearbyPlaceSuggestions {
    const val MATCH_RADIUS_METERS = 150.0
    const val MAXIMUM_SUGGESTIONS = 8

    fun area(around: GeoCoordinate): PlaceSearchArea = PlaceSearchArea(
        center = around,
        radiusMeters = MATCH_RADIUS_METERS
    )

    /**
     * Of [found], one of each element within reach of [around], nearest first, marked as added where
     * [held] has it from OpenStreetMap; the hiker's own places mark none. Left out instead, a spot
     * whose only place is on the hike would read as having none. Only what can still be added counts
     * toward [MAXIMUM_SUGGESTIONS].
     */
    fun suggestions(
        found: List<TrailPoint>,
        around: GeoCoordinate,
        held: List<TrailPoint>
    ): List<TrailPlaceAroundEntry> {
        val seen = HashSet<String>()
        val candidates = ArrayList<Pair<TrailPoint, Double>>()
        for (place in found) {
            val elementKey = place.osm?.elementKey
            if (elementKey != null && seen.add(elementKey)) {
                val distance = RouteGeometry.distanceMeters(around, place.coordinate)
                if (distance <= MATCH_RADIUS_METERS) {
                    candidates.add(place to distance)
                }
            }
        }
        val heldFromMap = held.filter { it.osm != null }
        var room = MAXIMUM_SUGGESTIONS
        return candidates
            .sortedBy { it.second }
            .map { (place, _) ->
                TrailPlaceAroundEntry(
                    row = TrailPlaceRow(place = place),
                    isAdded = TrailPlaceHolding.holds(place, heldFromMap)
                )
            }
            .takeWhile { entry ->
                if (!entry.isAdded) room -= 1
                room >= 0
            }
    }
}
