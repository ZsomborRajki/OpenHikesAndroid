package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where a line passes real trail forks, read off the trail graph, and which of its ground the graph
 * could not be read for.
 *
 * [forkMeters] are distances along the line, in order, one for each time the line passes a fork: a
 * line through the same fork twice, out and back or round a loop, has it twice. [uncoveredMeters]
 * are the stretches of walked line whose graph regions could not be read (no download, offline, Data
 * Saver), where a missing fork says nothing about the trail.
 */
data class LineForks(
    val forkMeters: List<Double>,
    val uncoveredMeters: List<ClosedFloatingPointRange<Double>> = emptyList()
) {
    /** Whether any ground between [from] and [to] along the line went unread. */
    fun hasUncoveredBetween(from: Double, to: Double): Boolean {
        val low = min(from, to)
        val high = max(from, to)
        return uncoveredMeters.any { it.start < high && it.endInclusive > low }
    }

    fun isUncovered(meters: Double): Boolean = uncoveredMeters.any { meters in it }
}

/**
 * The trail graph's trails as a hiker meets them: which nodes join which, and which nodes are forks,
 * filed in a grid so a line is walked against them once.
 *
 * ## A fork is a node three trails share
 *
 * The graph splits every way at every node, so a node with three or more trail neighbours is a place
 * a line could have gone another way, whether it goes straight on there or turns. Roads the graph
 * keeps as connectors join nothing here, so crossing a lane is not a fork.
 *
 * Shared by Edit Route, which bounds a pulled stretch by the forks either side of it, and by any
 * junction warning that needs the same passes and each fork's [neighbors].
 */
class TrailForkNetwork(graph: TrailGraph) {
    val nodes: Map<Long, TrailGraphNode> = graph.nodes.associateBy { it.id }

    /** Each node's neighbours along a trail, once each. */
    val neighbors: Map<Long, List<Long>>

    /** The nodes [FORK_DEGREE] or more trails leave. */
    val forkNodes: Set<Long>

    private val cells: Map<Cell, List<Long>>

    private data class Cell(val row: Int, val column: Int)

    init {
        val joined = HashMap<Long, MutableSet<Long>>()
        for (edge in graph.edges) {
            if (!edge.isTrail || edge.fromNodeId == edge.toNodeId) continue
            joined.getOrPut(edge.fromNodeId) { HashSet() }.add(edge.toNodeId)
            joined.getOrPut(edge.toNodeId) { HashSet() }.add(edge.fromNodeId)
        }
        neighbors = joined.mapValues { (_, set) -> set.sorted() }
        forkNodes = joined.filterValues { it.size >= FORK_DEGREE }.keys
        val filed = HashMap<Cell, MutableList<Long>>()
        for (id in forkNodes) {
            val node = nodes[id] ?: continue
            val cell = cellOf(node.latitude, node.longitude)
            // Wrapped, so a node mapped at 180° itself is filed where a search across the date line looks.
            filed.getOrPut(Cell(cell.row, wrapped(cell.column))) { ArrayList() }.add(id)
        }
        cells = filed
    }

    /**
     * The fork nodes in the cells a leg from [start] to [end], widened by [reachMeters], overlaps.
     * None for a leg kilometres long, a straight line across a gap, along which no fork is looked for.
     */
    fun forkNodesNear(start: GeoCoordinate, end: GeoCoordinate, reachMeters: Double): List<Long> {
        val searched = if (cells.isEmpty()) null else searchedCells(start, end, reachMeters)
        val found = ArrayList<Long>()
        if (searched != null) {
            val (low, high) = searched
            for (row in low.row..high.row) {
                for (column in low.column..high.column) {
                    cells[Cell(row, wrapped(column))]?.let(found::addAll)
                }
            }
        }
        return found
    }

    private fun searchedCells(start: GeoCoordinate, end: GeoCoordinate, reachMeters: Double): Pair<Cell, Cell>? {
        val latitudeReach = reachMeters / RouteGeometry.METERS_PER_DEGREE_LATITUDE
        val longitudeScale = max(
            cos(start.latitude * PI / HALF_TURN_DEGREES),
            MINIMUM_LONGITUDE_SCALE
        ) * RouteGeometry.METERS_PER_DEGREE_LATITUDE
        val longitudeReach = reachMeters / longitudeScale
        // The leg's span the short way round, so a leg across the antimeridian searches a few cells.
        val span = RouteGeometry.normalizedLongitudeDelta(end.longitude - start.longitude)
        val low = cellOf(
            min(start.latitude, end.latitude) - latitudeReach,
            start.longitude + min(span, 0.0) - longitudeReach
        )
        val high = cellOf(
            max(start.latitude, end.latitude) + latitudeReach,
            start.longitude + max(span, 0.0) + longitudeReach
        )
        val count = (high.row - low.row + 1).toLong() * (high.column - low.column + 1).toLong()
        return if (count <= MAXIMUM_CELLS_PER_LEG) low to high else null
    }

    private companion object {
        const val FORK_DEGREE = 3

        /** About fifty metres of latitude. */
        const val CELL_DEGREES = 0.0005
        const val MAXIMUM_CELLS_PER_LEG = 4_096L
        const val MINIMUM_LONGITUDE_SCALE = 0.01
        const val DEGREES_AROUND = 360.0
        const val HALF_TURN_DEGREES = 180.0
        val COLUMNS_AROUND = (DEGREES_AROUND / CELL_DEGREES).roundToInt()

        fun cellOf(latitude: Double, longitude: Double): Cell = Cell(
            row = floor(latitude / CELL_DEGREES).toInt(),
            column = floor(longitude / CELL_DEGREES).toInt()
        )

        fun wrapped(column: Int): Int {
            val half = COLUMNS_AROUND / 2
            return ((column + half) % COLUMNS_AROUND + COLUMNS_AROUND) % COLUMNS_AROUND - half
        }
    }
}

/**
 * Finds the times a line passes a trail fork (see [TrailForkNetwork]).
 *
 * A node counts when a walked leg passes within [NODE_REACH_METERS] of it: a drawn trail goes
 * through its nodes, a recording wanders a few metres either side. Paused legs and `<trkseg>` breaks
 * are never searched, so a fork is never found across a pause. Hits on one node closer together
 * along the line than [PASS_MERGE_METERS] are one pass, kept where the line came closest.
 */
object TrailForks {
    /** A recording's spread either side of its path, narrower than two paths side by side. */
    const val NODE_REACH_METERS = 15.0
    const val PASS_MERGE_METERS = 30.0

    /** Most passes one line is given: a day's trail meets far fewer; this bounds a park of paths. */
    const val PASS_BUDGET = 500

    /** One time the line goes by a fork node. */
    data class Pass(val nodeId: Long, val distanceMeters: Double)

    /**
     * The forks along [profile] read from [assembled], or `null` where nothing can be said: no graph
     * was read at all, or it is incomplete without naming the ground it lacks.
     *
     * A line given its whole [PASS_BUDGET] has the rest of it, past the last pass kept, marked
     * uncovered: the forks dropped there are not read as no fork.
     */
    fun along(profile: RouteProfile, assembled: AssembledTrailGraph): LineForks? {
        val graph = assembled.graph
        val knowsMissingGround = assembled.isComplete || assembled.missingRegions.isNotEmpty()
        return if (graph == null || !knowsMissingGround) {
            null
        } else {
            val forkMeters = passDistances(profile, graph)
            val unread = uncoveredStretches(profile, assembled.missingRegions)
            LineForks(
                forkMeters = forkMeters,
                uncoveredMeters = if (forkMeters.size < PASS_BUDGET) {
                    unread
                } else {
                    unreadFrom(forkMeters.last(), profile.totalDistanceMeters, unread)
                }
            )
        }
    }

    /** [unread] with everything from [from] to [end] added to it, still ordered and apart. */
    private fun unreadFrom(
        from: Double,
        end: Double,
        unread: List<ClosedFloatingPointRange<Double>>
    ): List<ClosedFloatingPointRange<Double>> {
        val before = unread.filter { it.endInclusive < from }
        val start = unread.firstOrNull { it.endInclusive >= from }?.start?.let { min(it, from) } ?: from
        return before + listOf(start..max(start, end))
    }

    fun passDistances(profile: RouteProfile, graph: TrailGraph): List<Double> =
        if (graph.isEmpty || profile.coordinates.size < 2) {
            emptyList()
        } else {
            passes(profile, TrailForkNetwork(graph)).map { it.distanceMeters }
        }

    /** Every pass of [profile]'s walked line by a fork in [network], ordered along the line. */
    fun passes(profile: RouteProfile, network: TrailForkNetwork): List<Pass> {
        if (network.forkNodes.isEmpty()) return emptyList()
        val distances = profile.distances
        val hits = HashMap<Long, MutableList<Pair<Double, Double>>>()
        walkedLegs(profile) { index, start, end ->
            val length = distances[index + 1] - distances[index]
            for (nodeId in network.forkNodesNear(start, end, NODE_REACH_METERS)) {
                val node = network.nodes[nodeId]
                val projection = node?.let { RouteGeometry.project(it.coordinate, start, end) }
                if (projection != null && projection.offRouteMeters <= NODE_REACH_METERS) {
                    hits.getOrPut(nodeId) { ArrayList() }
                        .add(distances[index] + projection.fraction * length to projection.offRouteMeters)
                }
            }
        }
        return hits.flatMap { (nodeId, nodeHits) -> mergedPasses(nodeId, nodeHits) }
            .sortedBy { it.distanceMeters }
            .take(PASS_BUDGET)
    }

    /** One pass for each run of [hits] (along, off) closer together than [PASS_MERGE_METERS]. */
    private fun mergedPasses(nodeId: Long, hits: List<Pair<Double, Double>>): List<Pass> {
        val passes = ArrayList<Pass>()
        var closest: Pair<Double, Double>? = null
        var lastAlong = Double.NEGATIVE_INFINITY
        for (hit in hits.sortedBy { it.first }) {
            val finished = closest
            if (hit.first - lastAlong > PASS_MERGE_METERS && finished != null) {
                passes.add(Pass(nodeId, finished.first))
                closest = null
            }
            if (closest == null || hit.second < closest.second) closest = hit
            lastAlong = hit.first
        }
        closest?.let { passes.add(Pass(nodeId, it.first)) }
        return passes
    }

    /** Each walked leg of [profile] by its first point's index: never a paused or zero-length one. */
    private inline fun walkedLegs(profile: RouteProfile, action: (Int, GeoCoordinate, GeoCoordinate) -> Unit) {
        val line = profile.coordinates
        val distances = profile.distances
        for (index in 0 until line.lastIndex) {
            if (index !in profile.pausedSegments && distances[index + 1] > distances[index]) {
                action(index, line[index], line[index + 1])
            }
        }
    }

    /**
     * The walked stretches of [profile] that run through any of [missingRegions], widened by
     * [NODE_REACH_METERS] as a fork beside the line is, merged where they touch.
     */
    fun uncoveredStretches(
        profile: RouteProfile,
        missingRegions: Set<TrailGraphRegion>
    ): List<ClosedFloatingPointRange<Double>> {
        if (missingRegions.isEmpty()) return emptyList()
        val distances = profile.distances
        val stretches = ArrayList<ClosedFloatingPointRange<Double>>()
        walkedLegs(profile) { index, start, end ->
            val crossed = TrailGraphCorridor.regionsCovering(
                covering = listOf(start, end),
                maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS,
                marginMeters = NODE_REACH_METERS
            )
            if (crossed.any { it in missingRegions }) {
                val from = distances[index]
                val to = distances[index + 1]
                val last = stretches.lastOrNull()
                if (last != null && last.endInclusive >= from) {
                    stretches[stretches.lastIndex] = last.start..to
                } else {
                    stretches.add(from..to)
                }
            }
        }
        return stretches
    }
}
