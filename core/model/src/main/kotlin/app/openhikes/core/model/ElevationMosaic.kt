package app.openhikes.core.model

import kotlin.math.floor

/**
 * Copernicus DEM posts underlying one map tile assembled from all contributing [ElevationSquare]s
 * into a single continuous multi-band grid for fast bilinear sampling across latitude-band
 * boundaries and the antimeridian.
 *
 * Ports iOS `ElevationMosaic.swift` verbatim so Android and iOS sample identical terrain grids.
 */
class ElevationMosaic private constructor(
    private val firstRow: Int,
    private val rows: List<Row>,
    private val posts: FloatArray
) {
    /**
     * Post-row and longitude span covered by a [ReliefHeights.Frame], including margins.
     */
    data class Span(val rows: IntRange, val west: Double, val east: Double) {
        /**
         * Post columns needed on [row] at its latitude band's longitude spacing (unwrapped across
         * the antimeridian when a tile margin reaches past ±180°).
         */
        fun columnsOfRow(row: Int): RowColumns {
            val perDegree = ElevationSquareGrid.postsPerDegreeOfLongitude(
                tileSouth = ElevationSquareGrid.tileSouthOfPostRow(row)
            )
            val first = floor((west + HALF_TURN_DEGREES) * perDegree).toInt()
            val last = floor((east + HALF_TURN_DEGREES) * perDegree).toInt() + 1
            return RowColumns(perDegree = perDegree, range = first..last)
        }

        /**
         * Sorted unique [ElevationSquare]s needed to populate every post in this span.
         */
        val squares: List<ElevationSquare>
            get() {
                val found = LinkedHashSet<ElevationSquare>()
                val perSquare = ElevationSquareGrid.ROWS_PER_SQUARE
                val startSquareRow = rows.first / perSquare
                val endSquareRow = rows.last / perSquare
                for (squareRow in startSquareRow..endSquareRow) {
                    val sampleRow = maxOf(squareRow * perSquare, rows.first)
                    val cols = columnsOfRow(sampleRow)
                    val width = ElevationSquareGrid.columnsPerSquare(squareRow)
                    val firstSquareCol = floor(cols.range.first.toDouble() / width).toInt()
                    val lastSquareCol = floor(cols.range.last.toDouble() / width).toInt()
                    for (column in firstSquareCol..lastSquareCol) {
                        found.add(
                            ElevationSquare(
                                row = squareRow,
                                column = wrapped(column, ElevationSquareGrid.COLUMN_COUNT)
                            )
                        )
                    }
                }
                return found.sortedWith(compareBy<ElevationSquare>({ it.row }, { it.column }))
            }

        companion object {
            fun from(frame: ReliefHeights.Frame): Span {
                val north = frame.latitude(row = 0, offset = 0.0)
                val south = frame.latitude(row = frame.width - 1, offset = 1.0)
                val last = ElevationSquareGrid.POST_ROW_COUNT - 1
                val perDegree = ElevationSquareGrid.POSTS_PER_DEGREE_LATITUDE.toDouble()
                val first = floor((QUARTER_TURN_DEGREES - north) * perDegree).toInt()
                val final = floor((QUARTER_TURN_DEGREES - south) * perDegree).toInt() + 1
                val clampedFirst = first.coerceIn(0, last)
                val clampedLast = final.coerceIn(0, last)
                return Span(
                    rows = clampedFirst..clampedLast,
                    west = frame.longitude(column = 0, offset = 0.0),
                    east = frame.longitude(column = frame.width - 1, offset = 1.0)
                )
            }
        }
    }

    data class RowColumns(val perDegree: Int, val range: IntRange)

    private data class Row(val perDegree: Int, val firstColumn: Int, val count: Int, val offset: Int)

    private sealed interface SquareSlot {
        data class Land(val posts: ElevationSquarePosts) : SquareSlot

        data object Sea : SquareSlot

        data object Missing : SquareSlot
    }

    /**
     * Bilinearly interpolates elevations along [latitude] for every longitude in [longitudes],
     * writing results into [destination] (length >= [longitudes].size).
     */
    fun sampleRowInto(latitude: Double, longitudes: DoubleArray, destination: FloatArray) {
        val position = (QUARTER_TURN_DEGREES - latitude) * ElevationSquareGrid.POSTS_PER_DEGREE_LATITUDE
        val upper = (floor(position).toInt() - firstRow).coerceIn(0, rows.size - 1)
        val lower = minOf(upper + 1, rows.size - 1)
        val southward = (position - (upper + firstRow).toDouble()).coerceIn(0.0, 1.0).toFloat()
        sampleAlong(rows[upper], longitudes, destination)
        if (lower == upper || southward <= 0f) return
        val southRow = rows[lower]
        val southLast = southRow.count - 1
        for (i in longitudes.indices) {
            val southHeight = interpolateRow(southRow, southLast, longitudes[i])
            val northHeight = destination[i]
            destination[i] = northHeight + (southHeight - northHeight) * southward
        }
    }

    private fun sampleAlong(row: Row, longitudes: DoubleArray, destination: FloatArray) {
        val last = row.count - 1
        for (i in longitudes.indices) {
            destination[i] = interpolateRow(row, last, longitudes[i])
        }
    }

    private fun interpolateRow(row: Row, last: Int, longitude: Double): Float {
        val pos = (longitude + HALF_TURN_DEGREES) * row.perDegree - row.firstColumn
        val west = floor(pos).toInt().coerceIn(0, last)
        val east = minOf(west + 1, last)
        val eastward = (pos - west.toDouble()).coerceIn(0.0, 1.0).toFloat()
        val left = posts[row.offset + west]
        return left + (posts[row.offset + east] - left) * eastward
    }

    companion object {
        private const val QUARTER_TURN_DEGREES = 90.0
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_INT = 360

        fun wrapped(value: Int, count: Int): Int = ((value % count) + count) % count

        /**
         * Builds an [ElevationMosaic] for [span] from [squares], where a key mapped to `null`
         * represents sea level (`0 m`) and a missing key means the square is unavailable.
         *
         * Returns `null` when any required square is missing unless [leavingMissingUnknown] is
         * `true`, in which case posts inside missing squares are marked `Float.NaN`.
         */
        fun build(
            span: Span,
            squares: Map<ElevationSquare, ElevationSquarePosts?>,
            leavingMissingUnknown: Boolean = false
        ): ElevationMosaic? {
            val rowCount = span.rows.last - span.rows.first + 1
            val lines = ArrayList<Row>(rowCount)
            val totalPosts = computeTotalPostCount(span)
            val heights = FloatArray(totalPosts)
            var cursor = 0
            for (row in span.rows) {
                val cols = span.columnsOfRow(row)
                val count = cols.range.last - cols.range.first + 1
                lines.add(
                    Row(
                        perDegree = cols.perDegree,
                        firstColumn = cols.range.first,
                        count = count,
                        offset = cursor
                    )
                )
                val filled = fillRow(
                    row = row,
                    cols = cols,
                    squares = squares,
                    leavingMissingUnknown = leavingMissingUnknown,
                    destination = heights,
                    startOffset = cursor
                )
                if (!filled) return null
                cursor += count
            }
            return ElevationMosaic(firstRow = span.rows.first, rows = lines, posts = heights)
        }

        private fun computeTotalPostCount(span: Span): Int {
            var total = 0
            for (row in span.rows) {
                val range = span.columnsOfRow(row).range
                total += range.last - range.first + 1
            }
            return total
        }

        private fun fillRow(
            row: Int,
            cols: RowColumns,
            squares: Map<ElevationSquare, ElevationSquarePosts?>,
            leavingMissingUnknown: Boolean,
            destination: FloatArray,
            startOffset: Int
        ): Boolean {
            val perSquare = ElevationSquareGrid.ROWS_PER_SQUARE
            val squareRow = row / perSquare
            val rowInSquare = row % perSquare
            val width = ElevationSquareGrid.columnsPerSquare(squareRow)
            val around = cols.perDegree * FULL_TURN_INT
            var heldColumn = -1
            var heldSlot: SquareSlot = SquareSlot.Missing
            var offset = startOffset
            for (column in cols.range) {
                val wrappedCol = wrapped(column, around)
                val squareColumn = wrappedCol / width
                if (squareColumn != heldColumn) {
                    heldSlot = lookupSlot(squares, ElevationSquare(row = squareRow, column = squareColumn))
                    if (heldSlot == SquareSlot.Missing && !leavingMissingUnknown) return false
                    heldColumn = squareColumn
                }
                destination[offset++] = readPostHeight(heldSlot, rowInSquare * width + wrappedCol % width)
            }
            return true
        }

        private fun lookupSlot(
            squares: Map<ElevationSquare, ElevationSquarePosts?>,
            square: ElevationSquare
        ): SquareSlot = when {
            square !in squares -> SquareSlot.Missing
            else -> squares[square]?.let { SquareSlot.Land(it) } ?: SquareSlot.Sea
        }

        private fun readPostHeight(slot: SquareSlot, postIndex: Int): Float = when (slot) {
            is SquareSlot.Land -> {
                val raw = slot.posts.heights[postIndex]
                if (raw == ElevationSquarePosts.UNKNOWN) Float.NaN else raw.toFloat()
            }
            SquareSlot.Sea -> 0f
            SquareSlot.Missing -> Float.NaN
        }
    }
}
