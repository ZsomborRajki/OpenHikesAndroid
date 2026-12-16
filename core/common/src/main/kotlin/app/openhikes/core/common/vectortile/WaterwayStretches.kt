package app.openhikes.core.common.vectortile

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class WaterwayStretchLine(val parts: List<List<MvtPoint>>, val reach: Double)

data class SplitWaterway(val along: List<List<MvtPoint>>, val rest: List<List<MvtPoint>>)

/**
 * Spatial matcher partitioning basemap waterway polylines into stretches running along vector
 * extras (`intermittent` or `culverts`) and unaffected stretches, rejecting perpendicular crossings.
 */
class WaterwayStretches(
    lines: List<WaterwayStretchLine>,
    extent: Int,
    private val pieceLength: Double,
    buffer: Double = DEFAULT_BUFFER_RATIO * extent,
    private val budget: VectorTileWorkBudget = VectorTileWorkBudget.unlimited()
) {
    private val cellSize: Double = extent.toDouble() / CELLS_ACROSS
    private val minBound: Double = -buffer
    private val maxBound: Double = extent.toDouble() + buffer
    private val cells: Map<Long, List<Segment>> = buildIndex(lines)

    val isEmpty: Boolean
        get() = cells.isEmpty()

    fun split(parts: List<List<MvtPoint>>): SplitWaterway? {
        if (cells.isEmpty()) return null
        val along = ArrayList<List<MvtPoint>>()
        val rest = ArrayList<List<MvtPoint>>()
        for (part in parts) {
            splitPart(part, along, rest)
        }
        return if (along.isEmpty()) null else SplitWaterway(along = along, rest = rest)
    }

    private fun splitPart(part: List<MvtPoint>, along: MutableList<List<MvtPoint>>, rest: MutableList<List<MvtPoint>>) {
        if (part.size < 2) return
        val current = ArrayList<MvtPoint>()
        var isAlong = false

        fun finish() {
            if (current.size >= 2) {
                val target = if (isAlong) along else rest
                target.add(current.toList())
            }
            current.clear()
        }

        for (i in 0 until part.lastIndex) {
            val start = part[i]
            val end = part[i + 1]
            val pieces = subdivide(start, end)
            for (j in 0 until pieces.lastIndex) {
                val from = pieces[j]
                val runs = runsAlong(from, pieces[j + 1])
                if (current.isEmpty() || runs != isAlong) {
                    if (current.isNotEmpty()) {
                        appendPoint(current, from.toMvtPoint())
                        finish()
                    }
                    appendPoint(current, from.toMvtPoint())
                    isAlong = runs
                }
            }
            appendPoint(current, end)
        }
        finish()
    }

    private fun subdivide(start: MvtPoint, end: MvtPoint): List<Pt> {
        val dx = (end.x - start.x).toDouble()
        val dy = (end.y - start.y).toDouble()
        val p0 = Pt(start.x.toDouble(), start.y.toDouble())
        val p1 = Pt(end.x.toDouble(), end.y.toDouble())
        if (!isNearTile(start.x.toDouble(), start.y.toDouble(), dx, dy) || pieceLength <= 0.0) {
            return listOf(p0, p1)
        }
        val count = min(max(ceil(hypot(dx, dy) / pieceLength).toInt(), 1), MAX_PIECES_PER_SEGMENT)
        budget.spend(count.toLong())
        return List(count + 1) { step ->
            val t = step.toDouble() / count.toDouble()
            Pt(start.x + t * dx, start.y + t * dy)
        }
    }

    private fun runsAlong(start: Pt, end: Pt): Boolean {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val nearAndNonZero = (dx != 0.0 || dy != 0.0) && isNearTile(start.x, start.y, dx, dy)
        if (!nearAndNonZero) return false
        val mid = Pt(start.x + dx * HALF, start.y + dy * HALF)
        return lies(start, null) && lies(end, null) && lies(mid, Pt(dx, dy))
    }

    private fun isNearTile(x: Double, y: Double, dx: Double, dy: Double): Boolean {
        val minX = min(x, x + dx) - cellSize
        val maxX = max(x, x + dx) + cellSize
        val minY = min(y, y + dy) - cellSize
        val maxY = max(y, y + dy) + cellSize
        return maxX >= minBound && minX <= maxBound && maxY >= minBound && minY <= maxBound
    }

    private fun lies(point: Pt, run: Pt?): Boolean {
        val bucket = cells[cellKey(cellIndex(point.x), cellIndex(point.y))] ?: return false
        budget.spend(bucket.size.toLong())
        return bucket.any { seg ->
            seg.distanceTo(point) <= seg.reach && (run == null || seg.runsParallel(run))
        }
    }

    private fun buildIndex(lines: List<WaterwayStretchLine>): Map<Long, List<Segment>> {
        if (lines.isEmpty() || cellSize <= 0.0) return emptyMap()
        val minCellX = cellIndex(minBound) - 1
        val maxCellX = cellIndex(maxBound) + 1
        val minCellY = cellIndex(minBound) - 1
        val maxCellY = cellIndex(maxBound) + 1
        val map = HashMap<Long, MutableList<Segment>>()

        for (line in lines) {
            if (line.reach <= 0.0) continue
            for (part in line.parts) {
                indexPart(part, line.reach, minCellX..maxCellX, minCellY..maxCellY, map)
            }
        }
        return map
    }

    private fun indexPart(
        part: List<MvtPoint>,
        reach: Double,
        xLimit: IntRange,
        yLimit: IntRange,
        map: MutableMap<Long, MutableList<Segment>>
    ) {
        for (i in 0 until part.lastIndex) {
            val seg = Segment(part[i], part[i + 1], reach)
            val xs = cellIndex(min(part[i].x, part[i + 1].x) - reach)..cellIndex(
                max(part[i].x, part[i + 1].x) + reach
            )
            val ys = cellIndex(min(part[i].y, part[i + 1].y) - reach)..cellIndex(
                max(part[i].y, part[i + 1].y) + reach
            )
            if (outsideCellBounds(xs, ys, xLimit, yLimit)) continue
            budget.spend(
                (min(xs.last, xLimit.last) - max(xs.first, xLimit.first) + 1).toLong() *
                    (min(ys.last, yLimit.last) - max(ys.first, yLimit.first) + 1)
            )
            for (cx in max(xs.first, xLimit.first)..min(xs.last, xLimit.last)) {
                for (cy in max(ys.first, yLimit.first)..min(ys.last, yLimit.last)) {
                    map.getOrPut(cellKey(cx, cy)) { ArrayList(2) }.add(seg)
                }
            }
        }
    }

    private fun outsideCellBounds(xs: IntRange, ys: IntRange, xLimit: IntRange, yLimit: IntRange): Boolean =
        xs.last < xLimit.first || xs.first > xLimit.last || ys.last < yLimit.first || ys.first > yLimit.last

    private fun cellIndex(coord: Double): Int = floor(coord / cellSize).toInt()

    private fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl Int.SIZE_BITS) or (cy.toLong() and INT_MASK)

    private fun appendPoint(points: MutableList<MvtPoint>, point: MvtPoint) {
        if (points.isEmpty() || points.last() != point) {
            points.add(point)
        }
    }

    private data class Pt(val x: Double, val y: Double) {
        fun toMvtPoint(): MvtPoint = MvtPoint(x.roundToInt(), y.roundToInt())
    }

    private class Segment(start: MvtPoint, end: MvtPoint, val reach: Double) {
        private val sx = start.x.toDouble()
        private val sy = start.y.toDouble()
        private val dx = (end.x - start.x).toDouble()
        private val dy = (end.y - start.y).toDouble()
        private val lengthSq = dx * dx + dy * dy
        private val length = hypot(dx, dy)

        fun distanceTo(point: Pt): Double {
            val t = if (lengthSq > 0.0) {
                ((point.x - sx) * dx + (point.y - sy) * dy) / lengthSq
            } else {
                0.0
            }.coerceIn(0.0, 1.0)
            return hypot(point.x - (sx + t * dx), point.y - (sy + t * dy))
        }

        fun runsParallel(other: Pt): Boolean {
            val denom = length * hypot(other.x, other.y)
            if (denom <= 0.0) return false
            return abs(dx * other.y - dy * other.x) <= MAX_TURN_SINE * denom
        }
    }

    private companion object {
        const val CELLS_ACROSS = 16.0
        const val MAX_PIECES_PER_SEGMENT = 1024
        const val MAX_TURN_SINE = 0.5
        const val DEFAULT_BUFFER_RATIO = 0.125
        const val HALF = 0.5
        const val INT_MASK = 0xFFFF_FFFFL
    }
}
