package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteSquare
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * One hiking-routes square, ready to draw: its lines joined end to end, each with its bounds, the
 * networks of the routes that share it, and their signs (`DrawnRouteSquare.swift` on iOS).
 *
 * **Joined, because OpenStreetMap cuts a route into many short ways.** A square holds each way
 * once, and a route is dozens of them, split at every junction and bridge; drawn one way at a
 * time, the overview square over the Alps is a hundred thousand lines of two points. Ways that
 * meet end to end are joined here, once, as a square is read: the ends are the same OpenStreetMap
 * node, and simplification keeps ends, so they meet exactly.
 *
 * **Joined only where the same routes run.** A line is a stretch every one of its routes shares,
 * which is what a sign stands along and what [HikingRoutesStyle] strokes by: where a route leaves,
 * the line ends and another begins.
 *
 * **The short way round the antimeridian.** Each step of a line takes the short way, so a line that
 * crosses runs on past ±180°, its first point where the map has it, and its bounds are those of the
 * ground it crosses.
 */
class DrawnRouteSquare private constructor(
    val lines: List<Line>,
    /** Every different sign among the square's routes. */
    val signs: List<WaymarkSign>,
    /** Every line's points, counted. */
    val pointCount: Int,
    /**
     * The ground whose signs are this square's to place, in Web Mercator units, or `null` for a
     * square read on its own, which places every sign along its lines.
     */
    private val ground: Ground? = null
) {
    private val placements = WaymarkPlacements()

    /**
     * About how many bytes the square takes to hold: its lines, and the signs placed so far, which
     * for a square drawn up to the deepest zoom come to half as much again. Points alone say too
     * little: zoomed out, a line is a handful of points, and costs more than they do.
     */
    val byteCount: Long
        get() = lines.size * BYTES_PER_LINE + pointCount * BYTES_PER_POINT + placements.byteCount

    /**
     * Where the square's signs stand at slippy [zoom] ([WaymarkPlacer]), each [measure]d as the
     * layer draws it: placed once a zoom, and no deeper than [WaymarkPlacer.DEEPEST_PLACEMENT_ZOOM].
     */
    fun waymarks(zoom: Int, measure: WaymarkSignMeasure): PlacedWaymarks {
        if (signs.isEmpty()) return PlacedWaymarks.EMPTY
        val placedAt = min(zoom, WaymarkPlacer.DEEPEST_PLACEMENT_ZOOM)
        return placements.at(placedAt) { WaymarkPlacer(this, placedAt, measure).place() }
    }

    /** Whether the point ([x] on the world's own copy, [y]) is this square's to sign. */
    internal fun ownsGround(x: Double, y: Double): Boolean =
        ground == null || (x >= ground.west && x < ground.east && y >= ground.north && y < ground.south)

    /** A square's ground in Web Mercator units, `y` counting south. */
    private class Ground(val west: Double, val east: Double, val north: Double, val south: Double)

    /**
     * A joined line. Coordinates are in degrees; [longitudes] may run past ±180° where the line
     * crosses the antimeridian, and the bounds with them.
     */
    class Line(
        val networks: RouteNetworkSet,
        /** Indices into the square's [signs]: each different sign once, the most important network's first. */
        val signs: List<Int>,
        val latitudes: DoubleArray,
        val longitudes: DoubleArray
    ) {
        val south: Double = latitudes.min()
        val north: Double = latitudes.max()
        val west: Double = longitudes.min()
        val east: Double = longitudes.max()

        val size: Int
            get() = latitudes.size
    }

    companion object {
        /**
         * How many signs of the regional routes and up one line carries, and how many of its
         * local ones': Waymarked Trails' five of each.
         */
        const val MAXIMUM_SIGNS_PER_LINE = 5

        val EMPTY = DrawnRouteSquare(lines = emptyList(), signs = emptyList(), pointCount = 0)

        /**
         * The file's lines, joined end to end where the same routes run, leaving out the ones
         * [square]'s zooms never stroke.
         */
        fun from(file: RouteSquareFile, square: RouteSquare? = null): DrawnRouteSquare {
            val scale = file.coordinateScale.toDouble()
            val routes = RouteSigns(file.routes)
            val grouped = file.lines.filter { it.points.size > 1 }.groupBy { it.routes }
            val drawn = ArrayList<Line>()
            var count = 0
            for (shared in grouped.keys.sortedWith(lexicographic)) {
                val ways = grouped.getValue(shared)
                val networks = routes.networks(shared, fallback = ways.first().network)
                if (square != null && !HikingRoutesStyle.isDrawn(networks, square.level)) continue
                val shown = routes.signsOf(shared)
                for (run in joined(ways.map { it.points })) {
                    val line = line(run, scale, networks, shown)
                    count += line.size
                    drawn.add(line)
                }
            }
            val ground = square?.bounds?.let { bounds ->
                Ground(
                    west = Mercator.unitX(bounds.westLon),
                    east = Mercator.unitX(bounds.eastLon),
                    north = Mercator.unitY(bounds.northLat),
                    south = Mercator.unitY(bounds.southLat)
                )
            }
            return DrawnRouteSquare(lines = drawn, signs = routes.signs, pointCount = count, ground = ground)
        }

        /**
         * [runs] joined wherever one ends where another starts or ends, each run used once. A
         * junction of three keeps going along one of them, and the third starts a line of its own.
         * A line grows at its start as often as at its end, because ways come in OpenStreetMap's
         * order rather than the walking order.
         */
        fun joined(runs: List<List<RouteSquareFile.Point>>): List<List<RouteSquareFile.Point>> = RunJoiner(runs).join()

        private fun line(
            run: List<RouteSquareFile.Point>,
            scale: Double,
            networks: RouteNetworkSet,
            signs: List<Int>
        ): Line {
            val latitudes = DoubleArray(run.size)
            val longitudes = DoubleArray(run.size)
            val fullTurn = FULL_TURN_DEGREES * scale
            var previous = 0.0
            run.forEachIndexed { index, point ->
                var longitude = point.longitude.toDouble()
                if (index > 0) {
                    longitude -= ((longitude - previous) / fullTurn).roundToLong() * fullTurn
                }
                previous = longitude
                latitudes[index] = point.latitude / scale
                longitudes[index] = longitude / scale
            }
            return Line(networks = networks, signs = signs, latitudes = latitudes, longitudes = longitudes)
        }

        private val lexicographic = Comparator<List<Int>> { left, right ->
            val shared = minOf(left.size, right.size)
            (0 until shared).firstOrNull { left[it] != right[it] }
                ?.let { left[it].compareTo(right[it]) }
                ?: left.size.compareTo(right.size)
        }

        private const val FULL_TURN_DEGREES = 360.0

        /**
         * A [Line] with its two arrays before their first number and its share of the lists of signs:
         * 156 over the sixteen overview squares of Germany and the Alps.
         */
        private const val BYTES_PER_LINE = 160L

        /** A latitude and a longitude. */
        private const val BYTES_PER_POINT = 16L
    }
}

/**
 * What a square's routes are drawn as: each one's network, and its sign as an index into a table
 * that holds each different sign once, in the order they were met.
 */
private class RouteSigns(routes: List<RouteSquareFile.Route>) {
    private val networks: List<RouteNetwork> = routes.map { RouteNetwork.fromTag(it.tags[NETWORK_TAG]) }
    private val table = LinkedHashMap<WaymarkSign, Int>()
    private val signOfRoute: List<Int?> = routes.map { route ->
        WaymarkSign.from(route.tags)?.let { sign -> table.getOrPut(sign) { table.size } }
    }

    val signs: List<WaymarkSign> = table.keys.toList()

    /** Every network among [routes], or [fallback]'s for a line that names none this table holds. */
    fun networks(routes: List<Int>, fallback: RouteNetwork): RouteNetworkSet {
        val named = routes.filter { it in networks.indices }
        if (named.isEmpty()) return RouteNetworkSet.of(fallback)
        return named.fold(RouteNetworkSet.EMPTY) { set, index -> set + RouteNetworkSet.of(networks[index]) }
    }

    /**
     * The different signs among [routes], the most important network's first, and no more of the
     * long routes' or of the local ones' than [DrawnRouteSquare.MAXIMUM_SIGNS_PER_LINE] each.
     */
    fun signsOf(routes: List<Int>): List<Int> {
        val different = routes.mapNotNull { signOfRoute.getOrNull(it) }
            .distinct()
            .sortedWith(compareByDescending<Int> { signs[it].network.rank }.thenBy { it })
        val (long, local) = different.partition { signs[it].network > RouteNetwork.LOCAL }
        return long.take(DrawnRouteSquare.MAXIMUM_SIGNS_PER_LINE) + local.take(DrawnRouteSquare.MAXIMUM_SIGNS_PER_LINE)
    }

    private companion object {
        const val NETWORK_TAG = "network"
    }
}

/** Joins one group's runs end to end, each run used once. See [DrawnRouteSquare.joined]. */
private class RunJoiner(private val runs: List<List<RouteSquareFile.Point>>) {
    private val touching = HashMap<RouteSquareFile.Point, MutableList<Int>>()
    private val used = BooleanArray(runs.size)

    init {
        runs.forEachIndexed { index, run ->
            if (run.isNotEmpty()) {
                touching.getOrPut(run.first()) { ArrayList(2) }.add(index)
                touching.getOrPut(run.last()) { ArrayList(2) }.add(index)
            }
        }
    }

    fun join(): List<List<RouteSquareFile.Point>> = runs.indices
        .filter { runs[it].isNotEmpty() }
        .mapNotNull { start -> if (used[start]) null else lineFrom(start) }

    private fun lineFrom(start: Int): List<RouteSquareFile.Point> {
        used[start] = true
        val line = ArrayDeque(runs[start])
        var next = take(line.last())
        while (next.isNotEmpty()) {
            for (index in 1 until next.size) line.addLast(next[index])
            next = take(line.last())
        }
        var previous = take(line.first())
        while (previous.isNotEmpty()) {
            for (index in 1 until previous.size) line.addFirst(previous[index])
            previous = take(line.first())
        }
        return line.toList()
    }

    /** The unused run touching [end], turned to start there, or none. */
    private fun take(end: RouteSquareFile.Point): List<RouteSquareFile.Point> {
        val index = touching[end]?.firstOrNull { !used[it] } ?: return emptyList()
        used[index] = true
        return if (runs[index].first() == end) runs[index] else runs[index].asReversed()
    }
}
