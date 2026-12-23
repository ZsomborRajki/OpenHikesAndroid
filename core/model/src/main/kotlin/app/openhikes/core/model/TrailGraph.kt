package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Node in a compact, cacheable OSM walking/connector graph.
 */
@Serializable
data class TrailGraphNode(val id: Long, val latitude: Double, val longitude: Double) {
    val coordinate: GeoCoordinate
        get() = GeoCoordinate(latitude = latitude, longitude = longitude)
}

/**
 * Stable identifier for one segment of an OpenStreetMap way.
 */
@Serializable
data class TrailGraphEdgeId(@SerialName("wayID") val wayId: Long, val segmentIndex: Int)

/**
 * Directed-endpoint undirected edge in an OSM [TrailGraph], retaining highway & trail metadata.
 */
@Serializable
data class TrailGraphEdge(
    val id: TrailGraphEdgeId,
    @SerialName("fromNodeID") val fromNodeId: Long,
    @SerialName("toNodeID") val toNodeId: Long,
    val lengthMeters: Double,
    val name: String? = null,
    val hikingRouteName: String? = null,
    val sacScale: String? = null,
    val trailVisibility: String? = null,
    val access: String? = null,
    val surface: String? = null,
    val tracktype: String? = null,
    val highway: String? = null
) {
    val displayName: String?
        get() = hikingRouteName ?: name

    val isTrail: Boolean
        get() = TrailGraphHighway.isTrail(highway)
}

/**
 * Compact OSM trail and road-connector graph used for trail-maker routing and route editing.
 */
@Serializable
data class TrailGraph(val nodes: List<TrailGraphNode> = emptyList(), val edges: List<TrailGraphEdge> = emptyList()) {
    val isEmpty: Boolean
        get() = nodes.isEmpty() || edges.isEmpty()

    /**
     * Merges [other] into this graph deduplicating nodes and edges by identity, preferring [other].
     */
    fun merging(other: TrailGraph): TrailGraph = when {
        other.isEmpty -> this
        isEmpty -> other
        else -> Builder().apply {
            add(this@TrailGraph)
            add(other)
        }.build()
    }

    /**
     * Single-pass accumulator merging multiple [TrailGraph]s with one deduplication pass and sort.
     */
    class Builder {
        private val nodesById = HashMap<Long, TrailGraphNode>()
        private val edgesById = HashMap<TrailGraphEdgeId, TrailGraphEdge>()

        fun add(graph: TrailGraph) {
            if (graph.isEmpty) return
            for (node in graph.nodes) nodesById[node.id] = node
            for (edge in graph.edges) edgesById[edge.id] = edge
        }

        fun build(): TrailGraph = if (nodesById.isEmpty() || edgesById.isEmpty()) {
            Empty
        } else {
            TrailGraph(
                nodes = nodesById.values.sortedBy { it.id },
                edges = edgesById.values.sortedWith(
                    compareBy<TrailGraphEdge> { it.id.wayId }.thenBy { it.id.segmentIndex }
                )
            )
        }
    }

    companion object {
        val Empty = TrailGraph()

        fun merge(graphs: Iterable<TrailGraph>): TrailGraph = Builder().apply {
            for (graph in graphs) add(graph)
        }.build()
    }
}

/**
 * OpenStreetMap `highway` classifications and relative walking costs for trail-maker routing.
 */
object TrailGraphHighway {
    private const val COST_AS_TRAIL = 1.0
    private const val COST_LANE = 1.2
    private const val COST_STREET = 1.5
    private const val COST_THROUGH_ROAD = 2.0
    private const val COST_MAIN_ROAD = 3.0
    private const val COST_MAJOR_ROAD = 4.0

    val trails: Set<String> = setOf(
        "path",
        "footway",
        "track",
        "bridleway",
        "steps",
        "cycleway",
        "via_ferrata"
    )

    val connectorCosts: Map<String, Double> = mapOf(
        "pedestrian" to COST_AS_TRAIL,
        "living_street" to COST_LANE,
        "service" to COST_LANE,
        "residential" to COST_STREET,
        "unclassified" to COST_STREET,
        "road" to COST_STREET,
        "tertiary" to COST_THROUGH_ROAD,
        "tertiary_link" to COST_THROUGH_ROAD,
        "secondary" to COST_MAIN_ROAD,
        "secondary_link" to COST_MAIN_ROAD,
        "primary" to COST_MAJOR_ROAD,
        "primary_link" to COST_MAJOR_ROAD
    )

    /**
     * Ways Trail Maker's *Walking* mode leaves out: a via ferrata, a path rated beyond
     * `mountain_hiking` on the SAC scale, and a path whose trace is mapped as hard to find. Apple's
     * walking directions, which the iOS app asks for this mode, do not send a walker up those either.
     */
    private val scrambles: Set<String> = setOf("via_ferrata")
    private val demandingSacScales: Set<String> = setOf(
        "demanding_mountain_hiking",
        "alpine_hiking",
        "demanding_alpine_hiking",
        "difficult_alpine_hiking"
    )
    private val faintVisibilities: Set<String> = setOf("bad", "horrible", "no")

    /** Busier roads cost a walker a little more than their length; everything else costs its length. */
    private const val EASY_COST_THROUGH_ROAD = 1.2
    private const val EASY_COST_MAIN_ROAD = 1.4
    private const val EASY_COST_MAJOR_ROAD = 1.6
    private val easyWalkingCosts: Map<String, Double> = mapOf(
        "tertiary" to EASY_COST_THROUGH_ROAD,
        "tertiary_link" to EASY_COST_THROUGH_ROAD,
        "secondary" to EASY_COST_MAIN_ROAD,
        "secondary_link" to EASY_COST_MAIN_ROAD,
        "primary" to EASY_COST_MAJOR_ROAD,
        "primary_link" to EASY_COST_MAJOR_ROAD
    )

    fun isTrail(highway: String?): Boolean = highway == null || trails.contains(highway)

    fun walkingCost(highway: String?): Double = highway?.let { connectorCosts[it] } ?: COST_AS_TRAIL

    /** Whether Trail Maker's *Walking* mode may route along [edge]. */
    fun isEasyWalking(edge: TrailGraphEdge): Boolean {
        val sacScale = edge.sacScale?.trim()?.lowercase()
        val visibility = edge.trailVisibility?.trim()?.lowercase()
        return edge.highway !in scrambles &&
            sacScale !in demandingSacScales &&
            visibility !in faintVisibilities
    }

    fun easyWalkingCost(highway: String?): Double = highway?.let { easyWalkingCosts[it] } ?: COST_AS_TRAIL
}

/**
 * Slippy-map z12 region coordinate addressed by [TrailGraphProvider] and `routing` archives.
 */
data class TrailGraphRegion(val zoom: Int, val x: Int, val y: Int) {
    fun toTileAddress(): TileAddress = TileAddress(z = zoom, x = x, y = y)

    fun toGeoBoundingBox(): GeoBoundingBox = toTileAddress().toGeoBoundingBox()
}

/**
 * Slippy-map grid and naming rules shared with `tiles.openhikes.app` `routing` PMTiles archives.
 */
object TrailGraphSquareGrid {
    const val GENERATION = 1
    const val REGION_ZOOM = 12
    const val SQUARE_PREFIX = "routing$GENERATION"
    private const val NAME_SEPARATOR = '_'
    private const val NAME_PART_COUNT = 4
    private const val HALF_TURN_DEGREES = 180.0
    private const val FULL_TURN_DEGREES = 360.0
    private const val FOUR_PI = 4.0 * kotlin.math.PI
    private const val HALF = 0.5

    fun tilesPerSide(zoom: Int = REGION_ZOOM): Int = 1 shl zoom

    fun regionContaining(coordinate: GeoCoordinate, zoom: Int = REGION_ZOOM): TrailGraphRegion = TrailGraphRegion(
        zoom = zoom,
        x = tileX(coordinate.longitude, zoom),
        y = tileY(coordinate.latitude, zoom)
    )

    fun tileX(longitude: Double, zoom: Int = REGION_ZOOM): Int {
        val count = tilesPerSide(zoom)
        val raw = floor((longitude + HALF_TURN_DEGREES) / FULL_TURN_DEGREES * count).toInt()
        return raw.coerceIn(0, count - 1)
    }

    fun tileY(latitude: Double, zoom: Int = REGION_ZOOM): Int {
        val count = tilesPerSide(zoom)
        val clamped = latitude.coerceIn(-Mercator.LATITUDE_LIMIT, Mercator.LATITUDE_LIMIT)
        val sine = sin(clamped * kotlin.math.PI / HALF_TURN_DEGREES)
        val unit = HALF - ln((1.0 + sine) / (1.0 - sine)) / FOUR_PI
        return floor(unit * count).toInt().coerceIn(0, count - 1)
    }

    fun squareName(region: TrailGraphRegion): String =
        "$SQUARE_PREFIX${NAME_SEPARATOR}z${region.zoom}$NAME_SEPARATOR${region.x}$NAME_SEPARATOR${region.y}"

    fun regionFromSquareName(name: String): TrailGraphRegion? {
        val parts = name.split(NAME_SEPARATOR)
        val validHeader = parts.size == NAME_PART_COUNT && parts[0] == SQUARE_PREFIX && parts[1] == "z$REGION_ZOOM"
        val validRange = 0 until tilesPerSide(REGION_ZOOM)
        val x = if (validHeader) parts[2].toIntOrNull()?.takeIf { it in validRange } else null
        val y = if (validHeader) parts[3].toIntOrNull()?.takeIf { it in validRange } else null
        return if (x != null && y != null) {
            TrailGraphRegion(zoom = REGION_ZOOM, x = x, y = y)
        } else {
            null
        }
    }

    /**
     * Shortest antimeridian longitude shift (`+360`, `-360`, or `0`) from [startLon] to [endLon].
     */
    fun turn(startLon: Double, endLon: Double): Double {
        val step = endLon - startLon
        return when {
            step > HALF_TURN_DEGREES -> -FULL_TURN_DEGREES
            step < -HALF_TURN_DEGREES -> FULL_TURN_DEGREES
            else -> 0.0
        }
    }

    /**
     * Center coordinates of the up-to-eight slippy-map regions surrounding the one containing
     * [coordinate], clamping latitude rows and wrapping longitude columns across the antimeridian.
     */
    fun neighboringRegionCenters(coordinate: GeoCoordinate, zoom: Int = REGION_ZOOM): List<GeoCoordinate> {
        val region = regionContaining(coordinate, zoom)
        val count = tilesPerSide(zoom)
        val neighbors = ArrayList<GeoCoordinate>(NEIGHBOR_COUNT)
        for (deltaY in -1..1) {
            val row = region.y + deltaY
            if (row !in 0 until count) continue
            for (deltaX in -1..1) {
                if (deltaX == 0 && deltaY == 0) continue
                val wrappedX = Math.floorMod(region.x + deltaX, count)
                neighbors.add(TrailGraphRegion(zoom = zoom, x = wrappedX, y = row).toTileAddress().centerCoordinate())
            }
        }
        return neighbors
    }

    private const val NEIGHBOR_COUNT = 8
}

/**
 * Enumerates every z12 routing graph tile crossed by a straight leg or corridor in Web Mercator
 * space so short diagonal legs never skip over an intermediate corner tile.
 */
object TrailGraphCorridor {
    const val MAXIMUM_GAP_REGIONS = 8
    const val MAXIMUM_REGIONS = 12

    /**
     * Splits [points] at every [RecordingPointFlags.RESUMED] fix so graph lookups follow what was
     * walked and never sweep a paused transfer. A run of a single fix, as right after a resume or
     * between two pauses, is kept: the matcher still snaps that fix and needs its region's graph.
     */
    fun walkedRuns(points: List<RecordingPoint>): List<List<GeoCoordinate>> {
        val pauseIndices = points.indices.filter { points[it].hasFlag(RecordingPointFlags.RESUMED) }
        return TrailRuns(pointCount = points.size, pauseIndices = pauseIndices).pieces.map { range ->
            points.subList(range.first, range.last + 1).map { it.coordinate }
        }
    }

    /**
     * Returns one coordinate pair per genuine GPS gap ([TrailMatcher.isGap]) so corridor
     * prefetching never bridges across pauses or between unrelated gaps.
     */
    fun gapBridgingRuns(points: List<RecordingPoint>): List<List<GeoCoordinate>> {
        if (points.size < 2) return emptyList()
        val runs = ArrayList<List<GeoCoordinate>>()
        for (index in 1 until points.size) {
            val previous = points[index - 1]
            val current = points[index]
            if (TrailMatcher.isGap(previous, current)) {
                runs.add(listOf(previous.coordinate, current.coordinate))
            }
        }
        return runs
    }

    /**
     * Returns every tile at [zoom] intersected by the straight Mercator segment from [ends.start]
     * to [ends.end], ordered from start to end and capped at [maxRegions].
     */
    fun regionsAlong(
        ends: TrailLegEnds,
        zoom: Int = TrailGraphSquareGrid.REGION_ZOOM,
        maxRegions: Int = MAXIMUM_REGIONS
    ): List<TrailGraphRegion> = regionsCoveringRuns(
        runs = listOf(listOf(ends.start, ends.end)),
        marginMeters = 0.0,
        zoom = zoom,
        maxRegions = maxRegions
    )

    /**
     * Returns every distinct tile at [zoom] intersected by the polyline [covering] (expanded by
     * [marginMeters] when positive), ordered by first visit and capped at [maxRegions].
     */
    fun regionsCovering(
        covering: List<GeoCoordinate>,
        zoom: Int = TrailGraphSquareGrid.REGION_ZOOM,
        maxRegions: Int = MAXIMUM_REGIONS,
        marginMeters: Double = 0.0
    ): List<TrailGraphRegion> = regionsCoveringRuns(
        runs = listOf(covering),
        marginMeters = marginMeters,
        zoom = zoom,
        maxRegions = maxRegions
    )

    /**
     * Returns the union of tiles at [zoom] intersected by every walked polyline in [runs] —
     * excluding gaps between runs and expanding each walked segment by [marginMeters] so nearby
     * parallel OSM ways in adjacent tiles are never missed — capped at [maxRegions].
     */
    fun regionsCoveringRuns(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double = 0.0,
        zoom: Int = TrailGraphSquareGrid.REGION_ZOOM,
        maxRegions: Int = MAXIMUM_REGIONS
    ): List<TrailGraphRegion> = TrailCorridorSweeper.regionsCoveringRuns(runs, marginMeters, zoom, maxRegions)

    /**
     * Returns [ends.start], one interior representative coordinate for every intermediate tile
     * crossed in Web Mercator space, and [ends.end].
     */
    fun corridorAlong(ends: TrailLegEnds): List<GeoCoordinate> {
        val startRegion = TrailGraphSquareGrid.regionContaining(ends.start)
        val endRegion = TrailGraphSquareGrid.regionContaining(ends.end)
        val crossed = regionsAlong(ends)
        return buildList {
            add(ends.start)
            for (region in crossed) {
                if (region != startRegion && region != endRegion) {
                    add(region.toTileAddress().centerCoordinate())
                }
            }
            add(ends.end)
        }
    }
}

private object TrailCorridorSweeper {
    private const val CORNER_TIE_EPSILON = 1e-12
    private const val EARTH_CIRCUMFERENCE_METERS = 2.0 * PI * 6_371_008.8
    private const val DEGREES_IN_HALF_TURN = 180.0
    private const val MIN_COS_LATITUDE = 1e-6
    private const val MARGIN_SAFETY_FACTOR = 1.0 + 1e-6
    private val CORNER_SIGNS = listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)

    private data class TileSweep(val count: Int, val zoom: Int, val maxRegions: Int)

    fun regionsCoveringRuns(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double,
        zoom: Int,
        maxRegions: Int
    ): List<TrailGraphRegion> {
        if (runs.isEmpty() || maxRegions <= 0) return emptyList()
        val sweep = TileSweep(
            count = TrailGraphSquareGrid.tilesPerSide(zoom),
            zoom = zoom,
            maxRegions = maxRegions
        )
        val collected = LinkedHashSet<TrailGraphRegion>()
        for (run in runs) {
            if (collected.size >= maxRegions) break
            collectRunRegions(run, marginMeters, sweep, collected)
        }
        return collected.toList()
    }

    private fun collectRunRegions(
        run: List<GeoCoordinate>,
        marginMeters: Double,
        sweep: TileSweep,
        collected: MutableSet<TrailGraphRegion>
    ) {
        if (run.isEmpty()) return
        if (run.size == 1) {
            val point = run.first()
            val x = Mercator.unitX(point.longitude) * sweep.count
            val y = Mercator.unitY(point.latitude) * sweep.count
            val pad = marginInTiles(point, point, marginMeters, sweep.count)
            addPointBox(x, y, pad, sweep, collected)
            return
        }
        var index = 0
        while (index < run.lastIndex && collected.size < sweep.maxRegions) {
            collectSegmentRegions(run[index], run[index + 1], marginMeters, sweep, collected)
            index += 1
        }
    }

    private fun collectSegmentRegions(
        from: GeoCoordinate,
        to: GeoCoordinate,
        marginMeters: Double,
        sweep: TileSweep,
        collected: MutableSet<TrailGraphRegion>
    ) {
        val x0 = Mercator.unitX(from.longitude) * sweep.count
        val y0 = Mercator.unitY(from.latitude) * sweep.count
        val shiftedToLon = to.longitude + TrailGraphSquareGrid.turn(from.longitude, to.longitude)
        val x1 = Mercator.unitX(shiftedToLon) * sweep.count
        val y1 = Mercator.unitY(to.latitude) * sweep.count

        sweepMercatorSegment(x0, y0, x1, y1, sweep, collected)
        val pad = marginInTiles(from, to, marginMeters, sweep.count)
        if (pad <= 0.0 || collected.size >= sweep.maxRegions) return

        addPointBox(x0, y0, pad, sweep, collected)
        addPointBox(x1, y1, pad, sweep, collected)
        for ((sx, sy) in CORNER_SIGNS) {
            if (collected.size >= sweep.maxRegions) break
            sweepMercatorSegment(
                x0 = x0 + sx * pad,
                y0 = clampY(y0 + sy * pad, sweep.count),
                x1 = x1 + sx * pad,
                y1 = clampY(y1 + sy * pad, sweep.count),
                sweep = sweep,
                collected = collected
            )
        }
    }

    private fun addPointBox(
        x: Double,
        y: Double,
        pad: Double,
        sweep: TileSweep,
        collected: MutableSet<TrailGraphRegion>
    ) {
        val minX = floor(x - pad).toInt()
        val maxX = floor(x + pad).toInt()
        val minY = floor(y - pad).toInt().coerceIn(0, sweep.count - 1)
        val maxY = floor(y + pad).toInt().coerceIn(0, sweep.count - 1)
        for (ix in minX..maxX) {
            for (iy in minY..maxY) {
                if (collected.size >= sweep.maxRegions) return
                collected.add(TrailGraphRegion(zoom = sweep.zoom, x = Math.floorMod(ix, sweep.count), y = iy))
            }
        }
    }

    private fun marginInTiles(from: GeoCoordinate, to: GeoCoordinate, marginMeters: Double, count: Int): Double {
        if (!marginMeters.isFinite() || marginMeters <= 0.0) return 0.0
        val maxAbsLat = max(abs(from.latitude), abs(to.latitude)).coerceAtMost(Mercator.LATITUDE_LIMIT)
        val cosLat = cos(maxAbsLat * PI / DEGREES_IN_HALF_TURN).coerceAtLeast(MIN_COS_LATITUDE)
        val metersPerTile = EARTH_CIRCUMFERENCE_METERS * cosLat / count.toDouble()
        return (marginMeters * MARGIN_SAFETY_FACTOR) / metersPerTile
    }

    private fun clampY(y: Double, count: Int): Double = y.coerceIn(0.0, count.toDouble() - CORNER_TIE_EPSILON)

    @Suppress("LongParameterList")
    private fun sweepMercatorSegment(
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        sweep: TileSweep,
        collected: MutableSet<TrailGraphRegion>
    ) {
        if (collected.size >= sweep.maxRegions) return
        var ix = floor(x0).toInt()
        var iy = floor(y0).toInt().coerceIn(0, sweep.count - 1)
        val endIx = floor(x1).toInt()
        val endIy = floor(y1).toInt().coerceIn(0, sweep.count - 1)

        collected.add(TrailGraphRegion(zoom = sweep.zoom, x = Math.floorMod(ix, sweep.count), y = iy))

        val stepX = (endIx - ix).coerceIn(-1, 1)
        val stepY = (endIy - iy).coerceIn(-1, 1)
        val dx = x1 - x0
        val dy = y1 - y0
        var tMaxX = initialAxisTMax(coord = x0, cell = ix, step = stepX, delta = dx)
        var tMaxY = initialAxisTMax(coord = y0, cell = iy, step = stepY, delta = dy)
        val tDeltaX = axisTDelta(step = stepX, delta = dx)
        val tDeltaY = axisTDelta(step = stepY, delta = dy)

        while ((ix != endIx || iy != endIy) && collected.size < sweep.maxRegions) {
            val diff = tMaxX - tMaxY
            if (diff < -CORNER_TIE_EPSILON) {
                ix += stepX
                tMaxX += tDeltaX
            } else if (diff > CORNER_TIE_EPSILON) {
                iy = (iy + stepY).coerceIn(0, sweep.count - 1)
                tMaxY += tDeltaY
            } else {
                ix += stepX
                iy = (iy + stepY).coerceIn(0, sweep.count - 1)
                tMaxX += tDeltaX
                tMaxY += tDeltaY
            }
            collected.add(TrailGraphRegion(zoom = sweep.zoom, x = Math.floorMod(ix, sweep.count), y = iy))
        }
    }

    private fun initialAxisTMax(coord: Double, cell: Int, step: Int, delta: Double): Double = when {
        step > 0 && abs(delta) > 0.0 -> ((cell + 1).toDouble() - coord) / delta
        step < 0 && abs(delta) > 0.0 -> (cell.toDouble() - coord) / delta
        else -> Double.POSITIVE_INFINITY
    }

    private fun axisTDelta(step: Int, delta: Double): Double = when {
        step > 0 && abs(delta) > 0.0 -> 1.0 / delta
        step < 0 && abs(delta) > 0.0 -> -1.0 / delta
        else -> Double.POSITIVE_INFINITY
    }
}

/**
 * Combined routing graph covering a corridor together with any partial outage encountered.
 *
 * [isComplete] is `true` only when every region crossed by the request was answered without error
 * or truncation, so whole-route trail analysis never reports undownloaded regions as unmapped.
 * [missingRegions] names the regions that could not be read, where a provider knows them; an
 * incomplete graph naming none leaves which ground is missing unknown.
 */
data class AssembledTrailGraph(
    val graph: TrailGraph?,
    val outage: TrailLegOutage? = null,
    val isComplete: Boolean = (outage == null),
    val missingRegions: Set<TrailGraphRegion> = emptySet()
)

/**
 * Seam providing [TrailGraph] regions covering a corridor of coordinates.
 *
 * Reading the regions and merging them into one graph happen off the caller's thread, so a caller
 * switches dispatchers only for its own work on the graph it gets.
 */
interface TrailGraphProvider {
    val isAvailable: Boolean
        get() = true

    /**
     * Advances whenever the graph's sources change, such as an offline area installed, updated, or
     * removed, so a router drops answers it found over the graph as it was before.
     */
    val coverageRevision: Long
        get() = 0L

    suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph

    /**
     * Assembles every graph region intersecting the walked polylines in [runs] (expanded by
     * [marginMeters]) without traversing gaps between separate runs.
     */
    suspend fun assembledGraphForRuns(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double = 0.0
    ): AssembledTrailGraph = assembledGraph(runs.flatten())

    /**
     * Merges only already-cached graph regions covering [covering] without reaching the network.
     * Used by Trail Maker shading so moving pins never triggers extra routing-square downloads.
     */
    suspend fun cachedGraphOnly(covering: List<GeoCoordinate>): TrailGraph? = null

    /**
     * Merges already-cached graph regions covering the walked polylines in [runs] (expanded by
     * [marginMeters]) without reaching the network or traversing gaps between runs.
     */
    suspend fun cachedGraphOnlyForRuns(runs: List<List<GeoCoordinate>>, marginMeters: Double = 0.0): TrailGraph? =
        cachedGraphOnly(runs.flatten())

    /**
     * Best-effort prefetch of the routing region containing [coordinate] onto disk cache so live
     * trail matching and gap bridging have graphs ready before signal drops.
     *
     * Pass [speculative] = `true` for background recording prefetches (which respect the
     * speculative network policy) and `false` for user-triggered Stop-time corridor fetches.
     *
     * @return `true` if the square is now cached locally (or already present / served by a fixture),
     * or `false` if fetching was skipped, blocked by network policy, or failed.
     */
    suspend fun prefetchAround(coordinate: GeoCoordinate, speculative: Boolean = true): Boolean = false

    companion object {
        const val MAX_NETWORK_REGIONS = 24
        const val MAX_ASSEMBLED_REGIONS = MAX_NETWORK_REGIONS * 10
    }
}
