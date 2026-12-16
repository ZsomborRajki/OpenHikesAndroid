package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The trails of a [TrailGraph] as a hiker meets them, for [TrailJunctionFinder]: which nodes join
 * which along a trail, and which nodes three or more trails leave.
 *
 * Neighbors are counted by node, not by way, so a way split where its tags change (two ways
 * sharing one node) is not a junction, two ways drawn over the same nodes count once, and roads
 * (not [TrailGraphEdge.isTrail]) are left out, so crossing or touching a road is not a fork.
 * Routing squares keep every way whole with its OpenStreetMap node IDs, so a square's edge adds
 * no node either. Junction nodes are filed in a grid of about fifty meters so one walk along a
 * day's line finds every node it passes without scanning the graph per leg.
 */
internal class TrailJunctionNetwork(graph: TrailGraph) {
    val nodes: Map<Long, TrailGraphNode>
    private val neighbors: Map<Long, LongArray>
    private val cells: Map<Cell, List<Long>>
    val hasJunctions: Boolean

    /** One time the line goes by a junction node, inside one walked [run]. */
    data class Pass(val nodeId: Long, val distanceMeters: Double, val run: IntRange)

    private data class Cell(val row: Int, val column: Int)

    private data class CellBounds(val low: Cell, val high: Cell)

    private data class NodeHit(val alongMeters: Double, val offsetMeters: Double)

    init {
        val nodeMap = HashMap<Long, TrailGraphNode>(graph.nodes.size)
        for (node in graph.nodes) nodeMap[node.id] = node
        nodes = nodeMap
        val joined = HashMap<Long, MutableSet<Long>>()
        for (edge in graph.edges) {
            val usable = edge.isTrail &&
                edge.fromNodeId != edge.toNodeId &&
                nodeMap.containsKey(edge.fromNodeId) &&
                nodeMap.containsKey(edge.toNodeId)
            if (usable) {
                joined.getOrPut(edge.fromNodeId) { HashSet(INITIAL_NEIGHBORS) }.add(edge.toNodeId)
                joined.getOrPut(edge.toNodeId) { HashSet(INITIAL_NEIGHBORS) }.add(edge.fromNodeId)
            }
        }
        neighbors = joined.mapValues { (_, ids) -> ids.toLongArray().apply { sort() } }
        val filed = HashMap<Cell, MutableList<Long>>()
        for ((nodeId, adjacent) in neighbors) {
            if (adjacent.size < JUNCTION_DEGREE) continue
            val node = nodeMap.getValue(nodeId)
            val raw = cellOf(node.latitude, node.longitude)
            filed.getOrPut(Cell(row = raw.row, column = wrapped(raw.column))) { ArrayList(1) }.add(nodeId)
        }
        cells = filed
        hasJunctions = filed.isNotEmpty()
    }

    /**
     * Every pass of [profile]'s walked runs by a junction node within [reachMeters], ordered along
     * the line. Hits on one node closer than [mergeMeters] along one run are one pass; a run never
     * reaches across a pause or `<trkseg>` break, so a node walked by before and after one is two.
     */
    fun passes(
        profile: RouteProfile,
        reachMeters: Double,
        mergeMeters: Double,
        checkActive: () -> Unit
    ): List<Pass> {
        val found = ArrayList<Pass>()
        for (run in profile.trailRuns.walkedRuns) {
            checkActive()
            for ((nodeId, hits) in hitsInRun(profile, run, reachMeters)) {
                mergeHits(nodeId, hits, run, mergeMeters, found)
            }
        }
        found.sortBy { it.distanceMeters }
        return found
    }

    /**
     * The bearing of each trail leaving [node], read [armMeters] along it through nodes that join
     * nothing else, or where it first meets another junction or ends. A dead end shorter than
     * [minimumMeters] is a mapping stub, not a choice, and is left out.
     */
    fun wayBearings(node: TrailGraphNode, armMeters: Double, minimumMeters: Double): List<Double> {
        val adjacent = neighbors[node.id] ?: return emptyList()
        val bearings = ArrayList<Double>(adjacent.size)
        for (firstId in adjacent) {
            armBearing(node, firstId, armMeters, minimumMeters)?.let(bearings::add)
        }
        return bearings
    }

    private fun hitsInRun(profile: RouteProfile, run: IntRange, reachMeters: Double): Map<Long, List<NodeHit>> {
        val line = profile.coordinates
        val distances = profile.distances
        val hits = HashMap<Long, MutableList<NodeHit>>()
        for (index in run.first until run.last) {
            val length = distances[index + 1] - distances[index]
            if (length <= 0.0) continue
            val start = line[index]
            val end = line[index + 1]
            val bounds = searchedCells(start, end, reachMeters) ?: continue
            for (row in bounds.low.row..bounds.high.row) {
                for (column in bounds.low.column..bounds.high.column) {
                    val filed = cells[Cell(row = row, column = wrapped(column))] ?: continue
                    for (nodeId in filed) {
                        val projection = RouteGeometry.project(nodes.getValue(nodeId).coordinate, start, end)
                        if (projection.offRouteMeters <= reachMeters) {
                            val along = distances[index] + projection.fraction * length
                            hits.getOrPut(nodeId) { ArrayList(2) }.add(NodeHit(along, projection.offRouteMeters))
                        }
                    }
                }
            }
        }
        return hits
    }

    private fun mergeHits(
        nodeId: Long,
        hits: List<NodeHit>,
        run: IntRange,
        mergeMeters: Double,
        out: MutableList<Pass>
    ) {
        var closest: NodeHit? = null
        var lastAlong = Double.NEGATIVE_INFINITY
        for (hit in hits.sortedBy { it.alongMeters }) {
            if (closest != null && hit.alongMeters - lastAlong > mergeMeters) {
                out.add(Pass(nodeId = nodeId, distanceMeters = closest.alongMeters, run = run))
                closest = null
            }
            if (closest == null || hit.offsetMeters < closest.offsetMeters) closest = hit
            lastAlong = hit.alongMeters
        }
        if (closest != null) out.add(Pass(nodeId = nodeId, distanceMeters = closest.alongMeters, run = run))
    }

    private fun armBearing(origin: TrailGraphNode, firstId: Long, armMeters: Double, minimumMeters: Double): Double? {
        var previous = origin
        var current = nodes[firstId] ?: return null
        var walked = 0.0
        var edge = RouteGeometry.distanceMeters(previous.coordinate, current.coordinate)
        while (walked + edge < armMeters) {
            val onward = neighbors[current.id]
            val nextId = if (onward != null && onward.size == 2) onward.firstOrNull { it != previous.id } else null
            val next = if (nextId != null && nextId != origin.id) nodes[nextId] else null
            if (next == null) break
            walked += edge
            edge = RouteGeometry.distanceMeters(current.coordinate, next.coordinate)
            previous = current
            current = next
        }
        val length = walked + edge
        val isDeadEnd = (neighbors[current.id]?.size ?: 0) <= 1
        return if (length < minimumMeters && isDeadEnd) {
            null
        } else {
            val end = if (length > armMeters && edge > 0.0) {
                RouteGeometry.interpolate(previous.coordinate, current.coordinate, (armMeters - walked) / edge)
            } else {
                current.coordinate
            }
            RouteGeometry.bearing(from = origin.coordinate, to = end)
        }
    }

    companion object {
        const val JUNCTION_DEGREE = 3
        private const val INITIAL_NEIGHBORS = 4
        private const val CELL_DEGREES = 0.0005
        private const val MAXIMUM_CELLS_PER_LEG = 4096L
        private const val MINIMUM_LONGITUDE_SCALE = 0.01
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0
        private val COLUMNS_AROUND = (FULL_TURN_DEGREES / CELL_DEGREES).roundToInt()

        /**
         * Whether a leg from [start] to [end] is short enough to be searched for junctions: one
         * spanning more grid cells than a leg may is kilometers long, a straight line across a gap
         * or a jump in a corrupt file, and nothing is announced along it.
         */
        fun searches(start: GeoCoordinate, end: GeoCoordinate, reachMeters: Double): Boolean =
            searchedCells(start, end, reachMeters) != null

        private fun cellOf(latitude: Double, longitude: Double): Cell = Cell(
            row = floor(latitude / CELL_DEGREES).toInt(),
            column = floor(longitude / CELL_DEGREES).toInt()
        )

        /** [column] counted round the world, so a search across the antimeridian finds its nodes. */
        private fun wrapped(column: Int): Int {
            val half = COLUMNS_AROUND / 2
            return Math.floorMod(column + half, COLUMNS_AROUND) - half
        }

        private fun searchedCells(start: GeoCoordinate, end: GeoCoordinate, reachMeters: Double): CellBounds? {
            val latitudeReach = reachMeters / RouteGeometry.METERS_PER_DEGREE_LATITUDE
            val metersPerLongitude = max(
                RouteGeometry.METERS_PER_DEGREE_LATITUDE * cos(start.latitude * PI / HALF_TURN_DEGREES),
                MINIMUM_LONGITUDE_SCALE * RouteGeometry.METERS_PER_DEGREE_LATITUDE
            )
            val longitudeReach = reachMeters / metersPerLongitude
            val span = RouteGeometry.normalizedLongitudeDelta(end.longitude - start.longitude)
            val low = cellOf(
                latitude = min(start.latitude, end.latitude) - latitudeReach,
                longitude = start.longitude + min(span, 0.0) - longitudeReach
            )
            val high = cellOf(
                latitude = max(start.latitude, end.latitude) + latitudeReach,
                longitude = start.longitude + max(span, 0.0) + longitudeReach
            )
            val rows = high.row.toLong() - low.row.toLong() + 1L
            val columns = high.column.toLong() - low.column.toLong() + 1L
            val searchable = rows in 1L..MAXIMUM_CELLS_PER_LEG &&
                columns in 1L..MAXIMUM_CELLS_PER_LEG &&
                rows * columns <= MAXIMUM_CELLS_PER_LEG
            return if (searchable) CellBounds(low, high) else null
        }
    }
}
