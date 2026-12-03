package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max

/**
 * One quarter-degree square of OpenHikes's pre-built curated OSM hiking trail grid (`TrailCellGrid`).
 */
data class TrailCell(val row: Int, val column: Int)

/**
 * Geographic bounds of a single [TrailCell] in WGS-84 degrees.
 */
data class TrailCellBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/**
 * Global quarter-degree grid contract shared with `tiles.openhikes.app/trails-<build>/11/<col>/<row>.bin`
 * and per-country offline `-trails-<build>.pmtiles` archives.
 */
object TrailCellGrid {
    const val GENERATION = 1
    const val CELLS_PER_DEGREE = 4
    const val ROW_COUNT = 180 * CELLS_PER_DEGREE
    const val COLUMN_COUNT = 360 * CELLS_PER_DEGREE
    const val ARCHIVE_ZOOM = 11
    const val MAXIMUM_ROUTE_SPAN_METERS = 20_000.0
    const val MAXIMUM_MEMBER_COUNT = 500
    const val REACH_METERS = 10_500.0

    private const val QUARTER_TURN_DEGREES = 90.0
    private const val HALF_TURN_DEGREES = 180.0
    private const val METERS_PER_DEGREE_CONSERVATIVE = 110_000.0
    private const val MIN_COS_LATITUDE = 0.01
    private const val NAME_PREFIX = "trails$GENERATION"
    private const val NAME_PARTS = 3

    fun cellContaining(coordinate: GeoCoordinate): TrailCell = TrailCell(
        row = rowOfLatitude(coordinate.latitude),
        column = wrapColumn(unwrappedColumn(coordinate.longitude))
    )

    fun bounds(cell: TrailCell): TrailCellBounds {
        val step = 1.0 / CELLS_PER_DEGREE.toDouble()
        val south = cell.row * step - QUARTER_TURN_DEGREES
        val west = cell.column * step - HALF_TURN_DEGREES
        return TrailCellBounds(
            south = south,
            west = west,
            north = south + step,
            east = west + step
        )
    }

    fun cellsCovering(box: CuratedTrailBoundingBox): List<TrailCell> {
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
        val result = ArrayList<TrailCell>((endRow - startRow + 1) * columns.size)
        for (row in startRow..endRow) {
            for (column in columns) {
                result.add(TrailCell(row = row, column = column))
            }
        }
        return result
    }

    /**
     * Cells whose stored routes (each keyed by midpoint, max span [MAXIMUM_ROUTE_SPAN_METERS])
     * could cross into [box].
     */
    fun cellsReaching(box: CuratedTrailBoundingBox): List<TrailCell> {
        val valid = box.south.isFinite() &&
            box.west.isFinite() &&
            box.north.isFinite() &&
            box.east.isFinite() &&
            box.south <= box.north &&
            box.west <= box.east
        if (!valid) return emptyList()
        val latPad = REACH_METERS / METERS_PER_DEGREE_CONSERVATIVE
        val south = (box.south - latPad).coerceIn(-QUARTER_TURN_DEGREES, QUARTER_TURN_DEGREES)
        val north = (box.north + latPad).coerceIn(-QUARTER_TURN_DEGREES, QUARTER_TURN_DEGREES)
        val poleward = max(abs(south), abs(north))
        val cosLat = max(cos(poleward * PI / HALF_TURN_DEGREES), MIN_COS_LATITUDE)
        val lonPad = REACH_METERS / (METERS_PER_DEGREE_CONSERVATIVE * cosLat)
        val startRow = rowOfLatitude(south)
        val endRow = rowOfLatitude(north)
        val firstCol = unwrappedColumn(box.west - lonPad)
        val lastCol = unwrappedColumn(box.east + lonPad)
        val columns = if (lastCol - firstCol < COLUMN_COUNT) {
            (firstCol..lastCol).map(::wrapColumn)
        } else {
            (0 until COLUMN_COUNT).toList()
        }
        val result = ArrayList<TrailCell>((endRow - startRow + 1) * columns.size)
        for (row in startRow..endRow) {
            for (column in columns) {
                result.add(TrailCell(row = row, column = column))
            }
        }
        return result
    }

    fun recordName(cell: TrailCell): String = "${NAME_PREFIX}_${cell.row}_${cell.column}"

    fun cellNamed(name: String): TrailCell? {
        val parts = name.split('_')
        val row = parts.takeIf { it.size == NAME_PARTS && it[0] == NAME_PREFIX }?.get(1)?.toIntOrNull()
        val column = row?.let { parts[2].toIntOrNull() }
        val validRow = row != null && row in 0 until ROW_COUNT
        val validCol = column != null && column in 0 until COLUMN_COUNT
        return if (validRow && validCol) TrailCell(row = row, column = column) else null
    }

    private fun rowOfLatitude(latitude: Double): Int {
        val index = floor((latitude + QUARTER_TURN_DEGREES) * CELLS_PER_DEGREE).toInt()
        return index.coerceIn(0, ROW_COUNT - 1)
    }

    private fun unwrappedColumn(longitude: Double): Int =
        floor((longitude + HALF_TURN_DEGREES) * CELLS_PER_DEGREE).toInt()

    private fun wrapColumn(column: Int): Int {
        val rem = column % COLUMN_COUNT
        return if (rem < 0) rem + COLUMN_COUNT else rem
    }
}
