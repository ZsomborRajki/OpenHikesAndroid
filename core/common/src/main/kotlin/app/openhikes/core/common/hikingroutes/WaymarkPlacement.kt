package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.WaymarkRule
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** A sign's width in tile pixels, as the layer draws it: square, or as wide as its text needs. */
fun interface WaymarkSignMeasure {
    fun width(sign: WaymarkSign): Double
}

/**
 * Where a square's signs stand at one slippy zoom, in Web Mercator units on the world's own copy
 * (`x` in `[0, 1)`), each an index into the square's [DrawnRouteSquare.signs]. Kept in arrays: a
 * dense square places tens of thousands.
 */
class PlacedWaymarks internal constructor(
    private val xs: DoubleArray,
    private val ys: DoubleArray,
    private val signIndices: IntArray
) {
    val size: Int
        get() = signIndices.size

    fun x(index: Int): Double = xs[index]

    fun y(index: Int): Double = ys[index]

    fun sign(index: Int): Int = signIndices[index]

    companion object {
        val EMPTY = PlacedWaymarks(DoubleArray(0), DoubleArray(0), IntArray(0))
    }
}

/**
 * A square's signs at each zoom it has been drawn at, placed once by the first tile that asks
 * while any other waits for the same answer (`DrawnRouteSquare+Waymarks.swift` on iOS).
 *
 * Each zoom waits only for its own placing: zoomed in quickly, a tile of the new zoom is never held
 * up behind the placing of a zoom the camera has just left.
 */
internal class WaymarkPlacements {
    private val placed = ConcurrentHashMap<Int, Lazy<PlacedWaymarks>>()

    /** What the signs placed so far take to hold. */
    val byteCount: Long
        get() = placed.values.sumOf { if (it.isInitialized()) it.value.size * BYTES_PER_SIGN else 0L }

    fun at(zoom: Int, place: () -> PlacedWaymarks): PlacedWaymarks =
        placed.computeIfAbsent(zoom) { lazy(LazyThreadSafetyMode.SYNCHRONIZED, place) }.value

    private companion object {
        /** Where a sign stands, and which it is. */
        const val BYTES_PER_SIGN = 20L
    }
}

/**
 * One square's signs being placed at one slippy zoom; every distance is in that zoom's tile pixels.
 *
 * The rules are Waymarked Trails', as the iOS app reads them ([HikingRoutesStyle.waymarkRule]).
 * Each line is offered a sign for each of its routes, the longest lines first and every line's
 * first sign before any line's second, one every [WaymarkRule.spacing] evenly along it and one in
 * the middle of a shorter line. A sign that would stand within the [WaymarkRule.margin] of another,
 * or within the [WaymarkRule.repeatDistance] of one the same as itself, is moved along its line
 * [HikingRoutesStyle.POSITION_STEP] at a time, and left out when no place within
 * [HikingRoutesStyle.POSITION_TOLERANCE] is clear. That is what puts the signs of routes that share
 * a way side by side along it, none hiding another, and what keeps a valley of short lines from
 * showing one waymark forty times.
 *
 * **Placed once for a square and a zoom, never tile by tile**, so every tile shows the same signs
 * and a sign across two tiles is one sign. A square places only the signs that stand on its own
 * ground, so two squares never both place one; along a square's edge, two may crowd, and MapLibre's
 * own collision settles those.
 */
internal class WaymarkPlacer(private val square: DrawnRouteSquare, zoom: Int, measure: WaymarkSignMeasure) {
    private val rule = HikingRoutesStyle.waymarkRule(zoom)

    /** Tile pixels in a Web Mercator unit. */
    private val scale = TILE_PIXELS * 2.0.pow(zoom)
    private val widths = DoubleArray(square.signs.size) { measure.width(square.signs[it]) }
    private val boxes = ArrayList<Box>()
    private val cells = HashMap<Long, MutableList<Int>>()
    private val xs = ArrayList<Double>()
    private val ys = ArrayList<Double>()
    private val placedSigns = ArrayList<Int>()

    fun place(): PlacedWaymarks {
        if (square.signs.isEmpty()) return PlacedWaymarks.EMPTY
        val shown = square.lines.map { line -> line.signs.filter { square.signs[it].network >= rule.minimumNetwork } }
        // Only a line with a sign to show is measured: zoomed out, most lines show none.
        val tracks = square.lines.indices.filter { shown[it].isNotEmpty() }.associateWith { Track(square.lines[it]) }
        val longestFirst = tracks.keys.sortedWith(compareByDescending<Int> { tracks.getValue(it).length }.thenBy { it })
        val most = longestFirst.maxOfOrNull { shown[it].size } ?: 0
        for (rank in 0 until most) {
            for (index in longestFirst) {
                if (shown[index].size > rank) place(shown[index][rank], tracks.getValue(index))
            }
        }
        return PlacedWaymarks(xs.toDoubleArray(), ys.toDoubleArray(), placedSigns.toIntArray())
    }

    /** Offers [track] the sign [sign]: one every spacing, evenly, and one in the middle of a shorter line. */
    private fun place(sign: Int, track: Track) {
        val length = track.length * scale
        val count = max(1, (length / rule.spacing).toInt())
        for (position in 0 until count) {
            val wanted = (position + HALF) * length / count
            SHIFTS.any { shift -> tryAt(sign, track, wanted + shift, length) }
        }
    }

    /** Stands [sign] [along] tile pixels into [track] if that is on the line, the square's ground, and clear. */
    private fun tryAt(sign: Int, track: Track, along: Double, length: Double): Boolean {
        if (along < 0 || along > length) return false
        val x = Mercator.wrappedUnitX(track.x(along / scale))
        val y = track.y(along / scale)
        return square.ownsGround(x, y) && take(sign, x * scale, y * scale)
    }

    /** Stands [sign] at the tile pixel ([x], [y]) unless it would crowd one already placed. */
    private fun take(sign: Int, x: Double, y: Double): Boolean {
        val box = Box(x, y, widths[sign] / 2, WaymarkSign.SIDE / 2, sign)
        val reach = max(rule.margin, rule.repeatDistance)
        val crowded = anyCell(box, reach) { cell ->
            cells[cell]?.any { index ->
                val other = boxes[index]
                other.within(box, rule.margin) || (other.sign == sign && other.within(box, rule.repeatDistance))
            } == true
        }
        if (crowded) return false
        anyCell(box, 0.0) { cell ->
            cells.getOrPut(cell) { ArrayList(2) }.add(boxes.size)
            false
        }
        boxes.add(box)
        xs.add(x / scale)
        ys.add(y / scale)
        placedSigns.add(sign)
        return true
    }

    /**
     * Whether [test] holds for any cell [box], grown by [around], touches; every cell is tried until
     * one does. Walked in place rather than listed: a square tries every sign at up to fifty places.
     */
    private inline fun anyCell(box: Box, around: Double, test: (Long) -> Boolean): Boolean {
        val firstColumn = floor((box.x - box.halfWidth - around) / CELL_SIDE).toLong()
        val lastColumn = floor((box.x + box.halfWidth + around) / CELL_SIDE).toLong()
        val firstRow = floor((box.y - box.halfHeight - around) / CELL_SIDE).toLong()
        val lastRow = floor((box.y + box.halfHeight + around) / CELL_SIDE).toLong()
        for (column in firstColumn..lastColumn) {
            for (row in firstRow..lastRow) {
                if (test((column shl CELL_KEY_SHIFT) xor (row and CELL_ROW_MASK))) return true
            }
        }
        return false
    }

    /** A placed sign's box, in tile pixels. */
    private class Box(val x: Double, val y: Double, val halfWidth: Double, val halfHeight: Double, val sign: Int) {
        /** Whether [other], grown by [room] on every side, overlaps this box. */
        fun within(other: Box, room: Double): Boolean =
            kotlin.math.abs(x - other.x) < halfWidth + other.halfWidth + room &&
                kotlin.math.abs(y - other.y) < halfHeight + other.halfHeight + room
    }

    /** A line in Web Mercator units, and how far along it each of its points is. */
    private class Track(line: DrawnRouteSquare.Line) {
        private val xs = DoubleArray(line.size) { Mercator.unitX(line.longitudes[it]) }
        private val ys = DoubleArray(line.size) { Mercator.unitY(line.latitudes[it]) }
        private val distances = DoubleArray(line.size).also { distances ->
            for (index in 1 until line.size) {
                val step = hypot(xs[index] - xs[index - 1], ys[index] - ys[index - 1])
                distances[index] = distances[index - 1] + step
            }
        }

        val length: Double
            get() = distances.last()

        fun x(distance: Double): Double = at(distance, xs)

        fun y(distance: Double): Double = at(distance, ys)

        private fun at(distance: Double, values: DoubleArray): Double {
            // The first point at least [distance] along.
            var low = 0
            var high = distances.size - 1
            while (low < high) {
                val middle = (low + high) ushr 1
                if (distances[middle] >= distance) high = middle else low = middle + 1
            }
            if (low == 0) return values[0]
            val span = distances[low] - distances[low - 1]
            val share = if (span > 0) (distance - distances[low - 1]) / span else 0.0
            return values[low - 1] + (values[low] - values[low - 1]) * min(1.0, share)
        }
    }

    companion object {
        /**
         * The deepest slippy zoom signs are placed for: each zoom deeper doubles the pixels along a
         * square's lines, and deeper than this a square keeps this zoom's places, so the signs stand
         * as far apart on the ground as they do there, and further apart on the screen.
         */
        const val DEEPEST_PLACEMENT_ZOOM = 18

        /** The pixels of a 256-pixel tile in a Web Mercator unit at zoom 0. */
        private const val TILE_PIXELS = 256.0
        private const val HALF = 0.5

        /** A cell's side: wide enough that a sign and the room around it touch a handful of cells. */
        private const val CELL_SIDE = 128.0
        private const val CELL_KEY_SHIFT = 32
        private const val CELL_ROW_MASK = 0xFFFF_FFFFL

        /** How far a sign is moved along its line from where the spacing puts it, nearest first. */
        private val SHIFTS: DoubleArray = run {
            val steps = max(1, (HikingRoutesStyle.POSITION_TOLERANCE / HikingRoutesStyle.POSITION_STEP).toInt())
            val shifts = DoubleArray(2 * steps + 1)
            for (step in 1..steps) {
                shifts[2 * step - 1] = step * HikingRoutesStyle.POSITION_STEP
                shifts[2 * step] = -step * HikingRoutesStyle.POSITION_STEP
            }
            shifts
        }
    }
}
