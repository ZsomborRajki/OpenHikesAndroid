package app.openhikes.core.model

import kotlin.math.floor

/**
 * Pure-JVM marching-squares contour tracer extracting seam-aligned plain and index contour runs
 * from a tile's [ReliefHeights], oriented deterministically with higher ground on the left.
 *
 * Ports iOS `ReliefContours.swift` verbatim.
 */
object ReliefContours {
    /** Fewest cell-side crossings a closed loop must span to survive noise filtering. */
    const val SHORTEST_LOOP = 10

    /** Cells traced beyond each tile edge so edge-straddling noise loops are rejected consistently. */
    const val OVERLAP = SHORTEST_LOOP / 2

    private const val FEET_TO_METERS = 0.3048
    private const val MIN_CONTOUR_ZOOM = 12
    private const val ZOOM_12 = 12
    private const val ZOOM_13 = 13
    private const val ZOOM_14 = 14
    private const val METERS_Z12 = 100.0
    private const val METERS_Z13 = 50.0
    private const val METERS_Z14 = 20.0
    private const val METERS_Z15_PLUS = 10.0
    private const val FEET_Z12 = 400.0
    private const val FEET_Z13 = 200.0
    private const val FEET_Z14 = 80.0
    private const val FEET_Z15_PLUS = 40.0
    private const val INDEX_EVERY_FIVE = 5
    private const val INDEX_EVERY_FOUR = 4
    private const val SADDLE_CORNERS = 4
    private const val PAIR_CORNERS = 2
    private const val SADDLE_DIVISOR = 4f

    enum class Unit(val meters: Double) {
        FEET(FEET_TO_METERS),
        METERS(1.0);

        companion object {
            fun fromDistanceUnit(distanceUnit: DistanceUnit): Unit = when (distanceUnit) {
                DistanceUnit.METRIC -> METERS
                DistanceUnit.IMPERIAL -> FEET
            }
        }
    }

    data class Interval(val everyMeters: Double, val indexEvery: Int)

    data class Look(val plainAlpha: Float, val indexAlpha: Float) {
        fun interval(zoom: Int, unit: Unit = Unit.METERS): Interval? {
            if (zoom < MIN_CONTOUR_ZOOM) return null
            val raw: Pair<Double, Int> = when (unit) {
                Unit.METERS -> when (zoom) {
                    ZOOM_12 -> METERS_Z12 to INDEX_EVERY_FIVE
                    ZOOM_13 -> METERS_Z13 to INDEX_EVERY_FOUR
                    ZOOM_14 -> METERS_Z14 to INDEX_EVERY_FIVE
                    else -> METERS_Z15_PLUS to INDEX_EVERY_FIVE
                }
                Unit.FEET -> when (zoom) {
                    ZOOM_12 -> FEET_Z12 to INDEX_EVERY_FIVE
                    ZOOM_13 -> FEET_Z13 to INDEX_EVERY_FIVE
                    ZOOM_14 -> FEET_Z14 to INDEX_EVERY_FIVE
                    else -> FEET_Z15_PLUS to INDEX_EVERY_FIVE
                }
            }
            return Interval(everyMeters = raw.first * unit.meters, indexEvery = raw.second)
        }

        companion object {
            private const val LIGHT_PLAIN_ALPHA = 0.32f
            private const val LIGHT_INDEX_ALPHA = 0.46f
            private const val DARK_PLAIN_ALPHA = 0.24f
            private const val DARK_INDEX_ALPHA = 0.40f

            val LIGHT = Look(plainAlpha = LIGHT_PLAIN_ALPHA, indexAlpha = LIGHT_INDEX_ALPHA)
            val DARK = Look(plainAlpha = DARK_PLAIN_ALPHA, indexAlpha = DARK_INDEX_ALPHA)
        }
    }

    /** Sample-grid point where `(x, y)` spans `[0, heights.width - 1]`. */
    data class Point(val x: Float, val y: Float)

    /** One joined contour run in sample-grid coordinates with higher ground on its left. */
    data class Run(val heightMeters: Double, val isIndex: Boolean, val points: List<Point>, val isClosed: Boolean)

    /**
     * Traces all contour runs of [heights] every [everyMeters] metres, marking every
     * [indexEvery]-th multiple as an index contour.
     */
    fun lines(heights: ReliefHeights, everyMeters: Double, indexEvery: Int): List<Run> {
        val crossingsByLevel = HashMap<Int, Crossings>()
        val width = heights.width
        val firstCell = maxOf(heights.margin - 1 - OVERLAP, 0)
        val endCell = minOf(heights.margin + heights.side + OVERLAP, width - 1)
        val step = everyMeters.toFloat()
        val samples = heights.heights
        for (row in firstCell until endCell) {
            val topRow = row * width
            val bottomRow = (row + 1) * width
            for (column in firstCell until endCell) {
                val cell = Cell(
                    column = column,
                    row = row,
                    nw = samples[topRow + column],
                    ne = samples[topRow + column + 1],
                    se = samples[bottomRow + column + 1],
                    sw = samples[bottomRow + column]
                )
                val levels = cell.levels(step) ?: continue
                for (level in levels) {
                    val bucket = crossingsByLevel.getOrPut(level) { Crossings() }
                    cell.cross(level.toFloat() * step, bucket)
                }
            }
        }
        val runs = ArrayList<Run>()
        for (level in crossingsByLevel.keys.sorted()) {
            val isIndex = level % indexEvery == 0
            val joined = crossingsByLevel[level]?.runs().orEmpty()
            for (run in joined) {
                runs.add(
                    Run(
                        heightMeters = level.toDouble() * everyMeters,
                        isIndex = isIndex,
                        points = run.places.map { it.toPoint() },
                        isClosed = run.isClosed
                    )
                )
            }
        }
        return runs
    }

    private enum class Side {
        NORTH,
        EAST,
        SOUTH,
        WEST
    }

    private class Cell(val column: Int, val row: Int, val nw: Float, val ne: Float, val se: Float, val sw: Float) {
        fun levels(step: Float): IntRange? {
            if ((nw + ne + se + sw).isNaN()) return null
            val lowest = minOf(minOf(nw, ne), minOf(se, sw))
            val highest = maxOf(maxOf(nw, ne), maxOf(se, sw))
            val first = floor((lowest / step).toDouble()).toInt() + 1
            val last = floor((highest / step).toDouble()).toInt()
            return if (first <= last) first..last else null
        }

        fun cross(height: Float, crossings: Crossings) {
            val above0 = nw >= height
            val above1 = ne >= height
            val above2 = se >= height
            val above3 = sw >= height
            val sides = ArrayList<Side>(SADDLE_CORNERS)
            if (above0 != above1) sides.add(Side.NORTH)
            if (above1 != above2) sides.add(Side.EAST)
            if (above3 != above2) sides.add(Side.SOUTH)
            if (above0 != above3) sides.add(Side.WEST)
            when (sides.size) {
                PAIR_CORNERS -> crossings.join(pointOn(sides[0], height), pointOn(sides[1], height))
                SADDLE_CORNERS -> {
                    val middle = (nw + ne + se + sw) / SADDLE_DIVISOR
                    val roundNorthWest = (middle >= height) != above0
                    if (roundNorthWest) {
                        crossings.join(pointOn(Side.NORTH, height), pointOn(Side.WEST, height))
                        crossings.join(pointOn(Side.EAST, height), pointOn(Side.SOUTH, height))
                    } else {
                        crossings.join(pointOn(Side.NORTH, height), pointOn(Side.EAST, height))
                        crossings.join(pointOn(Side.SOUTH, height), pointOn(Side.WEST, height))
                    }
                }
            }
        }

        private fun pointOn(side: Side, height: Float): Place = when (side) {
            Side.NORTH -> makePlace(column, row, isAcross = true, from = nw, to = ne, height = height)
            Side.SOUTH -> makePlace(column, row + 1, isAcross = true, from = sw, to = se, height = height)
            Side.WEST -> makePlace(column, row, isAcross = false, from = nw, to = sw, height = height)
            Side.EAST -> makePlace(column + 1, row, isAcross = false, from = ne, to = se, height = height)
        }

        private fun makePlace(
            sideCol: Int,
            sideRow: Int,
            isAcross: Boolean,
            from: Float,
            to: Float,
            height: Float
        ): Place = Place(
            column = sideCol,
            row = sideRow,
            isAcross = isAcross,
            along = ((height - from) / (to - from)).coerceIn(0f, 1f),
            risesToStart = from >= height
        )
    }

    private class Place(
        val column: Int,
        val row: Int,
        val isAcross: Boolean,
        val along: Float,
        val risesToStart: Boolean
    ) : Comparable<Place> {
        fun toPoint(): Point = if (isAcross) {
            Point(x = column.toFloat() + along, y = row.toFloat())
        } else {
            Point(x = column.toFloat(), y = row.toFloat() + along)
        }

        val uphillDx: Float
            get() = if (isAcross) (if (risesToStart) -1f else 1f) else 0f

        val uphillDy: Float
            get() = if (isAcross) 0f else (if (risesToStart) -1f else 1f)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Place) return false
            return column == other.column && row == other.row && isAcross == other.isAcross
        }

        override fun hashCode(): Int {
            var result = column
            result = HASH_PRIME * result + row
            result = HASH_PRIME * result + if (isAcross) 1 else 0
            return result
        }

        override fun compareTo(other: Place): Int = when {
            row != other.row -> row.compareTo(other.row)
            column != other.column -> column.compareTo(other.column)
            else -> (if (isAcross) 0 else 1).compareTo(if (other.isAcross) 0 else 1)
        }

        private companion object {
            const val HASH_PRIME = 31
        }
    }

    private data class JoinedRun(val places: List<Place>, val isClosed: Boolean)

    private class Crossings {
        private val neighbors = HashMap<Place, MutableList<Place>>()

        fun join(from: Place, to: Place) {
            if (from == to) return
            neighbors.getOrPut(from) { ArrayList(2) }.add(to)
            neighbors.getOrPut(to) { ArrayList(2) }.add(from)
        }

        fun runs(): List<JoinedRun> {
            val visited = HashSet<Place>(neighbors.size)
            val open = collectOpenRuns(visited)
            val closed = collectClosedRuns(visited)
            return open + closed
        }

        private fun collectOpenRuns(visited: MutableSet<Place>): List<JoinedRun> {
            val starts = neighbors.entries
                .filter { it.value.size == 1 }
                .map { it.key }
                .sorted()
            val open = ArrayList<JoinedRun>()
            for (start in starts) {
                if (start in visited) continue
                val chain = traceFrom(start, visited)
                if (chain.size > 1) {
                    open.add(JoinedRun(places = uphillOnLeft(chain, isClosed = false), isClosed = false))
                }
            }
            return open
        }

        private fun collectClosedRuns(visited: MutableSet<Place>): List<JoinedRun> {
            val closed = ArrayList<JoinedRun>()
            for (start in neighbors.keys) {
                if (start in visited) continue
                val chain = traceFrom(start, visited)
                val firstIdx = if (chain.size >= SHORTEST_LOOP) chain.indices.minByOrNull { chain[it] } else null
                if (firstIdx != null) {
                    val rotated = ArrayList<Place>(chain.size)
                    for (i in chain.indices) {
                        rotated.add(chain[(firstIdx + i) % chain.size])
                    }
                    closed.add(JoinedRun(places = uphillOnLeft(rotated, isClosed = true), isClosed = true))
                }
            }
            closed.sortWith(compareBy { it.places.first() })
            return closed
        }

        private fun traceFrom(start: Place, visited: MutableSet<Place>): List<Place> {
            val run = ArrayList<Place>()
            run.add(start)
            visited.add(start)
            var current = start
            while (true) {
                val next = neighbors[current]?.firstOrNull { it !in visited } ?: break
                run.add(next)
                visited.add(next)
                current = next
            }
            return run
        }

        private fun uphillOnLeft(places: List<Place>, isClosed: Boolean): List<Place> {
            var turn = 0.0
            for (i in 0 until places.lastIndex) {
                val from = places[i]
                val to = places[i + 1]
                val pFrom = from.toPoint()
                val pTo = to.toPoint()
                val dx = (pTo.x - pFrom.x).toDouble()
                val dy = (pTo.y - pFrom.y).toDouble()
                turn += dx * from.uphillDy - dy * from.uphillDx
                turn += dx * to.uphillDy - dy * to.uphillDx
            }
            if (turn <= 0.0) return places
            return if (isClosed) {
                buildList(places.size) {
                    add(places[0])
                    for (i in places.lastIndex downTo 1) add(places[i])
                }
            } else {
                places.asReversed()
            }
        }
    }
}
