package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow

/**
 * What a protected area's name along its edge names: aboriginal lands, whose edge and name are
 * brown, or any other protected area (a national park, a nature reserve, a nature park), whose are
 * green. The extras' `protected_areas` layer files every area under one of these two kinds.
 */
enum class OpenHikesProtectedAreaKind(val key: String) {
    PROTECTED_AREA("protected_area"),
    ABORIGINAL_LANDS("aboriginal_lands");

    companion object {
        fun of(kind: String?): OpenHikesProtectedAreaKind =
            if (kind == ABORIGINAL_LANDS.key) ABORIGINAL_LANDS else PROTECTED_AREA
    }
}

/**
 * Builds the names written along the inside of a national park's, a nature reserve's or other
 * protected area's edge, from one extras tile's `protected_areas` layer, as OpenStreetMap Carto and
 * iOS's `VectorTileLineLabels+Areas` write them: from zoom [FIRST_ZOOM], once the area covers
 * [NAMED_SIZE] square pixels of a 256-pixel tile at the zoom drawn.
 *
 * - **Where the archive cut an area is no edge.** The archive cuts each area along a square
 *   [BUFFER_PIXELS] outside its tile; a ring's sides along that square are left out, and the rest of
 *   the ring is cut into the stretches between them ([stretches]). So no name runs along a tile's
 *   seam, and an area that runs off the tile is named only where its real edge is.
 * - **One name per stretch, wherever the tile's seams fall.** MapLibre repeats a name along a line
 *   from each tile's own start, so two tiles would name one edge either side of their seam. Instead
 *   a name stands only where the edge crosses a grid laid over the whole world [SPACING_DP] apart,
 *   as iOS places it: each crossing lies in exactly one tile, and the tiles on either side of a seam
 *   agree on it. A crossing nearer than three quarters of the spacing along the edge to a
 *   crossing already named gives way, a crossing of a line down the map before one across it, so an edge that
 *   follows a grid line back and forth is named once. Each name gets the piece of edge around its
 *   crossing, for MapLibre to write centered on it.
 * - **Deeper than the tile.** The map draws zooms past the archive's deepest from that tile, which
 *   spreads the grid out. Finer grids, [LEVELS] of them, each half the last, come in a zoom apart
 *   ([PROP_MIN_ZOOM]), so names stay about [SPACING_DP] apart however deep the map is drawn.
 * - **Inside the area, however the map is turned.** A ring keeps the archive's winding, which puts
 *   the area on the right of the line as it runs, holes included; MapLibre offsets a name along a
 *   line to the same side of the line whichever way up it writes it.
 * - **Size and name.** The extras carry an area's [KEY_AREA] and names from zoom 13 where it is that
 *   large by then and from 14 for every other area, so the size is read again for each zoom drawn
 *   ([namedZoom]). The name is in the app's language, else the local one
 *   ([OpenHikesLabelTileComposer.name]); an unnamed area gets its outline and no name.
 *
 * The work is one walk along each named ring: a few areas and a few hundred points a tile, even
 * among Germany's many small reserves at zoom 13 and 14.
 */
object OpenHikesAreaEdgeComposer {
    const val LAYER_PROTECTED_AREAS = "protected_areas"
    const val OUTPUT_AREA_EDGES = "area_edges"
    const val KEY_AREA = "area"
    const val KEY_KIND = "kind"

    const val PROP_LABEL = "label"
    const val PROP_CATEGORY = "category"
    const val PROP_MIN_ZOOM = "min_zoom"
    const val PROP_SORT = "sort"

    /** Carto names a protected area along its edge from this zoom. */
    const val FIRST_ZOOM = 13

    /** The least size of an area named, in square pixels of a 256-pixel tile at the zoom drawn. */
    const val NAMED_SIZE = 192_000.0

    /** How far outside its tile the archive cuts a protected area, in pixels of a 256-pixel tile. */
    const val BUFFER_PIXELS = 8

    /** How far apart along an edge its name stands, in `dp` of a 512-`dp` MapLibre tile. */
    const val SPACING_DP = 500

    /** The grids laid over the world, each half the last, for the zooms drawn past the tile's. */
    const val LEVELS = 4

    private const val STYLE_TILE_PIXELS = 256
    private const val MAPLIBRE_TILE_DP = 512
    private const val LAST_ZOOM = 24
    private const val ZOOM_AREA_FACTOR = 4.0

    /**
     * How near along an edge, as a share of the spacing, a crossing gives way to one named before
     * it: far enough that an edge running along a grid line, or across a corner of the grid, is
     * named once there.
     */
    private const val CLEARANCE_SHARE = 0.75

    /**
     * How a name's course is smoothed ([smoothed]): points every 8 `dp` as the map draws the
     * piece, each averaged with its 3 neighbors either side, twice. Along Berchtesgaden's ridges
     * that keeps the turn from one point to the next under 20 degrees, within 9 `dp` of the edge.
     */
    private const val SMOOTHING_STEP_DP = 8.0
    private const val SMOOTHING_REACH = 3
    private const val SMOOTHING_PASSES = 2

    /** The fewest points a ring, or a course worth smoothing, has. */
    private const val MIN_RING_POINTS = 3

    /**
     * The first zoom an area of [area] square pixels of a 256-pixel tile at zoom 0 is named at: the
     * first from [FIRST_ZOOM] at which it covers more than [NAMED_SIZE], or `null` for none worth
     * naming at any zoom the map draws.
     */
    fun namedZoom(area: Double): Int? {
        if (!area.isFinite() || area <= 0.0) return null
        return (FIRST_ZOOM..LAST_ZOOM).firstOrNull { zoom -> area * ZOOM_AREA_FACTOR.pow(zoom) > NAMED_SIZE }
    }

    /**
     * The [OUTPUT_AREA_EDGES] layer for [tile] from its extras tile's [protectedAreas], in
     * [extent] units, or `null` where nothing is named: below [FIRST_ZOOM], or with no named area.
     */
    fun layer(protectedAreas: MvtLayer?, tile: TileAddress, extent: Int, language: String): MvtLayer? {
        if (protectedAreas == null || tile.z < FIRST_ZOOM) return null
        val buffer = protectedAreas.extent * BUFFER_PIXELS / STYLE_TILE_PIXELS
        val edges = Edges(
            tile = tile,
            extent = extent,
            scale = extent.toDouble() / protectedAreas.extent,
            cut = Cut(min = -buffer, max = protectedAreas.extent + buffer)
        )
        val features = protectedAreas.features.flatMap { feature -> edges.names(feature, language) }
        return features.takeIf { it.isNotEmpty() }?.let { MvtLayer(OUTPUT_AREA_EDGES, extent, it) }
    }

    /** The names along one tile's area edges, [scale]d from the extras tile cut along [cut]. */
    private class Edges(val tile: TileAddress, val extent: Int, val scale: Double, val cut: Cut) {
        private val grid = WorldGrid(tile = tile, extent = extent)

        /** The pieces of [feature]'s edges its name runs along, none for an unnamed area. */
        fun names(feature: MvtFeature, language: String): List<MvtFeature> =
            NamedArea.of(feature, language)?.let { area -> pieces(feature, area) }.orEmpty()

        private fun pieces(feature: MvtFeature, area: NamedArea): List<MvtFeature> =
            MvtGeometryCodec.decodePolygons(feature.geometry)
                .flatMap { polygon -> listOf(polygon.outer) + polygon.holes }
                .flatMap { ring -> stretches(ring, cut) }
                .flatMap { stretch ->
                    val line = Polyline(stretch.map { it.x * scale to it.y * scale })
                    grid.marks(line).mapNotNull { mark ->
                        val step = SMOOTHING_STEP_DP * extent / MAPLIBRE_TILE_DP / (1 shl mark.level)
                        smoothed(line.piece(mark.distance - mark.reach, mark.distance + mark.reach), step)
                            .takeIf { it.size >= 2 }
                            ?.let { piece ->
                                edgeName(
                                    name = area.name,
                                    kind = area.kind,
                                    minZoom = maxOf(area.namedZoom, tile.z + mark.level),
                                    sort = -ln(area.size),
                                    piece = piece
                                )
                            }
                    }
                }
    }

    /** A protected area with a name, a [size] and the first zoom it is named at. */
    private class NamedArea(
        val name: String,
        val kind: OpenHikesProtectedAreaKind,
        val size: Double,
        val namedZoom: Int
    ) {
        companion object {
            /** [feature] as a named area in [language], or `null` for one not named or not an area. */
            fun of(feature: MvtFeature, language: String): NamedArea? {
                val name = OpenHikesLabelTileComposer.name(feature, language)
                    ?.let(OpenHikesLineLabelComposer::oneLine)
                    ?.takeIf { it.isNotEmpty() }
                val size = feature.number(KEY_AREA) ?: return null
                val namedZoom = namedZoom(size)
                return if (feature.type == MvtGeometryType.POLYGON && name != null && namedZoom != null) {
                    NamedArea(name, OpenHikesProtectedAreaKind.of(feature.string(KEY_KIND)), size, namedZoom)
                } else {
                    null
                }
            }
        }
    }

    /**
     * The stretches of the closed [ring] between its sides along the archive's [cut], each running
     * as the ring does. A side lies along the cut where both its ends lie on one of the square's
     * sides. A stretch that runs on across the ring's first point is one stretch, and a ring the cut
     * leaves whole is one stretch back to its start.
     */
    internal fun stretches(ring: List<MvtPoint>, cut: Cut): List<List<MvtPoint>> {
        if (ring.size < MIN_RING_POINTS) return emptyList()
        val closed = ring + ring.first()
        val out = ArrayList<List<MvtPoint>>()
        val current = ArrayList<MvtPoint>()
        for (index in 0 until closed.size - 1) {
            val from = closed[index]
            val to = closed[index + 1]
            if (cut.runsAlong(from, to)) {
                if (current.size > 1) out += current.toList()
                current.clear()
            } else {
                if (current.isEmpty()) current += from
                current += to
            }
        }
        if (current.size > 1) out += current.toList()
        if (out.size > 1 && out.last().last() == out.first().first()) {
            out[0] = out.last() + out.first().drop(1)
            out.removeAt(out.lastIndex)
        }
        return out
    }

    /**
     * [points] smoothed into the course a name can follow: laid out again every [step] units, then
     * each point moved to the mean of its [SMOOTHING_REACH] neighbors either side, twice, the ends
     * kept where they are. A boundary along a ridge or round fields turns sharper from letter to
     * letter than a name may bend; smoothed, it strays only a few `dp` from the edge, less than
     * the name stands inside it.
     */
    internal fun smoothed(points: List<MvtPoint>, step: Double): List<MvtPoint> {
        val line = Polyline(points.map { it.x.toDouble() to it.y.toDouble() })
        if (line.size < MIN_RING_POINTS || line.length <= 0.0 || step <= 0.0) return points
        val count = maxOf(2, (line.length / step).toInt() + 1)
        var course = (0 until count).map { index -> line.at(line.length * index / (count - 1)) }
        repeat(SMOOTHING_PASSES) { course = averaged(course) }
        return course.map { (x, y) -> MvtPoint(Math.round(x).toInt(), Math.round(y).toInt()) }
            .fold(ArrayList()) { out, point ->
                if (out.lastOrNull() != point) out += point
                out
            }
    }

    private fun averaged(course: List<Pair<Double, Double>>): List<Pair<Double, Double>> = course.indices.map { index ->
        val reach = minOf(SMOOTHING_REACH, index, course.lastIndex - index)
        val window = course.subList(index - reach, index + reach + 1)
        window.sumOf { it.first } / window.size to window.sumOf { it.second } / window.size
    }

    /** The square, in a tile's own units, the archive cut its areas along. */
    internal data class Cut(val min: Int, val max: Int) {
        fun runsAlong(from: MvtPoint, to: MvtPoint): Boolean = (from.x == to.x && (from.x == min || from.x == max)) ||
            (from.y == to.y && (from.y == min || from.y == max))
    }

    private fun edgeName(
        name: String,
        kind: OpenHikesProtectedAreaKind,
        minZoom: Int,
        sort: Double,
        piece: List<MvtPoint>
    ) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf(
            PROP_LABEL to MvtValue.Text(name),
            PROP_CATEGORY to MvtValue.Text(kind.key),
            PROP_MIN_ZOOM to MvtValue.IntNum(minZoom.toLong()),
            PROP_SORT to MvtValue.DoubleNum(sort)
        ),
        geometry = MvtGeometryCodec.encodeLines(listOf(piece))
    )

    /** Where a name stands along a stretch, the grid [level] it came from, and its piece's half. */
    internal data class Mark(val distance: Double, val level: Int, val reach: Double)

    /**
     * The grids over the world at [tile]'s zoom, in its [extent] units: the coarsest [SPACING_DP]
     * apart, each finer one half the last.
     */
    internal class WorldGrid(private val tile: TileAddress, private val extent: Int) {
        private val coarsest = SPACING_DP.toDouble() * extent / MAPLIBRE_TILE_DP

        /** Where [line] is named, nearest its start first within each level. */
        fun marks(line: Polyline): List<Mark> {
            val crossings = (0 until LEVELS).flatMap { level -> crossings(line, level) }
                .sortedWith(compareBy<Crossing> { it.level }.thenBy { !it.isDown }.thenBy { it.distance })
            val kept = ArrayList<Crossing>()
            for (crossing in crossings) {
                val clearance = spacing(crossing.level) * CLEARANCE_SHARE
                if (kept.none { line.apart(it.distance, crossing.distance) < clearance }) kept += crossing
            }
            return kept.filter { it.isInTile }
                .sortedWith(compareBy<Crossing> { it.level }.thenBy { it.distance })
                .map { Mark(distance = it.distance, level = it.level, reach = spacing(it.level) / 2) }
        }

        private fun spacing(level: Int): Double = coarsest / (1 shl level)

        private class Crossing(val distance: Double, val level: Int, val isDown: Boolean, val isInTile: Boolean)

        /**
         * Where [line] crosses the lines of grid [level] that no coarser grid has, down and across.
         * A crossing outside the tile is kept for its clearance: the tile beside names it.
         */
        private fun crossings(line: Polyline, level: Int): List<Crossing> {
            val out = ArrayList<Crossing>()
            for (index in 0 until line.size - 1) {
                if (line.lengths[index + 1] > line.lengths[index]) {
                    out += sideCrossings(line, index, level, isDown = true)
                    out += sideCrossings(line, index, level, isDown = false)
                }
            }
            return out
        }

        /** Where side [index] of [line] crosses grid [level]'s lines down ([isDown]) or across. */
        private fun sideCrossings(line: Polyline, index: Int, level: Int, isDown: Boolean): List<Crossing> {
            val step = spacing(level)
            val origin = (if (isDown) tile.x else tile.y).toDouble() * extent
            val (ax, ay) = line.points[index]
            val (bx, by) = line.points[index + 1]
            val a = ((if (isDown) ax else ay) + origin) / step
            val b = ((if (isDown) bx else by) + origin) / step
            if (a == b) return emptyList()
            val length = line.lengths[index + 1] - line.lengths[index]
            // A grid line through a corner is crossed by the side that ends there.
            return (ceil(min(a, b)).toLong()..floor(maxOf(a, b)).toLong())
                .filter { gridLine -> level == 0 || Math.floorMod(gridLine, 2L) != 0L }
                .map { it.toDouble() }
                .filter { gridLine -> gridLine != a }
                .map { gridLine ->
                    val t = (gridLine - a) / (b - a)
                    val x = ax + (bx - ax) * t
                    val y = ay + (by - ay) * t
                    val inTile = x >= 0.0 && x < extent && y >= 0.0 && y < extent
                    Crossing(line.lengths[index] + length * t, level, isDown, inTile)
                }
        }
    }

    /** A stretch of edge in a tile's units, with the distance along it to each of its points. */
    internal class Polyline(val points: List<Pair<Double, Double>>) {
        val size: Int get() = points.size
        val lengths: DoubleArray = DoubleArray(points.size).also { lengths ->
            for (index in 1 until points.size) {
                val (ax, ay) = points[index - 1]
                val (bx, by) = points[index]
                lengths[index] = lengths[index - 1] + hypot(bx - ax, by - ay)
            }
        }
        val length: Double get() = lengths.lastOrNull() ?: 0.0

        /** Whether the stretch comes back to where it started: a ring the cut left whole. */
        val isClosed: Boolean get() = points.size > 2 && points.first() == points.last()

        /** How far apart two places along the stretch are, the short way round a closed one. */
        fun apart(first: Double, second: Double): Double {
            val along = abs(first - second)
            return if (isClosed) min(along, length - along) else along
        }

        /**
         * The piece of the stretch between [from] and [to] along it, running on past a closed
         * stretch's start, at most once round, and cut short at an open one's ends.
         */
        fun piece(from: Double, to: Double): List<MvtPoint> {
            val total = length
            if (total <= 0.0) return emptyList()
            val start = if (isClosed) from else from.coerceAtLeast(0.0)
            val end = if (isClosed) minOf(to, from + total) else to.coerceAtMost(total)
            val vertices = if (isClosed) {
                (floor(start / total).toInt()..floor(end / total).toInt()).flatMap { lap ->
                    (1 until size).map { lap * total + lengths[it] }
                }
            } else {
                lengths.asList()
            }
            val distances = listOf(start) + vertices.filter { it > start && it < end } + end
            return distances.map(::point).fold(ArrayList()) { out, point ->
                if (out.lastOrNull() != point) out += point
                out
            }
        }

        /** The place [distance] along the stretch. */
        fun at(distance: Double): Pair<Double, Double> {
            val index = lengths.indexOfFirst { it >= distance }.coerceIn(1, points.size - 1)
            val span = lengths[index] - lengths[index - 1]
            val t = if (span <= 0.0) 0.0 else ((distance - lengths[index - 1]) / span).coerceIn(0.0, 1.0)
            val (ax, ay) = points[index - 1]
            val (bx, by) = points[index]
            return ax + (bx - ax) * t to ay + (by - ay) * t
        }

        private fun point(distance: Double): MvtPoint {
            val total = length
            val along = if (isClosed) ((distance % total) + total) % total else distance.coerceIn(0.0, total)
            val (x, y) = at(along)
            return MvtPoint(Math.round(x).toInt(), Math.round(y).toInt())
        }
    }
}

private fun MvtFeature.number(key: String): Double? = when (val value = properties[key]) {
    is MvtValue.DoubleNum -> value.value
    is MvtValue.FloatNum -> value.value.toDouble()
    is MvtValue.IntNum -> value.value.toDouble()
    is MvtValue.UintNum -> value.value.toDouble()
    is MvtValue.SintNum -> value.value.toDouble()
    else -> null
}
