package app.openhikes.core.model

import kotlin.math.floor

/**
 * The kind of network a hiking route is waymarked as (OpenStreetMap's `network` tag on a
 * `route=hiking` relation), declared from least to most important.
 *
 * The wire value of a line's network in an `OHRS` route square is its [rank], its place in that
 * order: a storage contract shared with the iOS app and the build tool.
 */
enum class RouteNetwork {
    /** No `network` tag, or one OpenStreetMap's hiking scheme does not have. */
    OTHER,
    LOCAL,
    REGIONAL,
    NATIONAL,
    INTERNATIONAL;

    val rank: Int
        get() = ordinal

    companion object {
        fun fromTag(tag: String?): RouteNetwork = when (tag) {
            "iwn" -> INTERNATIONAL
            "nwn" -> NATIONAL
            "rwn" -> REGIONAL
            "lwn" -> LOCAL
            else -> OTHER
        }

        fun fromRank(rank: Int): RouteNetwork? = entries.firstOrNull { it.rank == rank }
    }
}

/**
 * One of the four sets of hiking-routes squares on `tiles.openhikes.app`, each simplified to what
 * its zooms can show and holding only the networks they draw.
 *
 * | Level      | Zooms  | Square | Networks    | Archive zoom |
 * |------------|--------|--------|-------------|--------------|
 * | `OVERVIEW` | 7–9    | 4°     | iwn and nwn | 7            |
 * | `REGION`   | 10–11  | 1°     | rwn and up  | 9            |
 * | `AREA`     | 12–13  | 0.5°   | all         | 10           |
 * | `DETAIL`   | 14 on  | 0.25°  | all         | 11           |
 *
 * The zooms are the 256-pixel slippy zooms the iOS app and Waymarked Trails draw at; the archive
 * zoom is the shallowest PMTiles zoom whose grid has room for every square of the level, which is
 * where the square is stored at its own row and column. Both are storage contracts shared with
 * the iOS app and `Scripts/trail-cells.sh`.
 */
enum class RouteSquareLevel(
    val firstZoom: Int,
    val squareDegrees: Double,
    val minimumNetwork: RouteNetwork,
    val archiveZoom: Int
) {
    OVERVIEW(firstZoom = 7, squareDegrees = 4.0, minimumNetwork = RouteNetwork.NATIONAL, archiveZoom = 7),
    REGION(firstZoom = 10, squareDegrees = 1.0, minimumNetwork = RouteNetwork.REGIONAL, archiveZoom = 9),
    AREA(firstZoom = 12, squareDegrees = 0.5, minimumNetwork = RouteNetwork.OTHER, archiveZoom = 10),
    DETAIL(firstZoom = 14, squareDegrees = 0.25, minimumNetwork = RouteNetwork.OTHER, archiveZoom = 11);

    val rowCount: Int
        get() = (HALF_TURN_DEGREES / squareDegrees).toInt()

    val columnCount: Int
        get() = (FULL_TURN_DEGREES / squareDegrees).toInt()

    /** The zooms this level is drawn at, the deepest level open-ended. */
    val zooms: IntRange
        get() = firstZoom until (entries.getOrNull(ordinal + 1)?.firstZoom ?: Int.MAX_VALUE)

    internal val nameToken: String
        get() = "z$firstZoom"

    companion object {
        /** The shallowest zoom the layer draws at all: shallower, a route is a thread across a country. */
        const val MINIMUM_ZOOM = 7

        /** The level drawn at slippy [zoom], or `null` shallower than [MINIMUM_ZOOM]. */
        fun forZoom(zoom: Int): RouteSquareLevel? = entries.lastOrNull { it.firstZoom <= zoom }

        fun forArchiveZoom(zoom: Int): RouteSquareLevel? = entries.firstOrNull { it.archiveZoom == zoom }
    }
}

/**
 * One square of one [RouteSquareLevel]: rows count north from the South Pole and columns east
 * from the antimeridian, so no square name carries a sign.
 */
data class RouteSquare(val level: RouteSquareLevel, val row: Int, val column: Int) {
    /** The ground the square covers, in degrees. */
    val bounds: GeoBoundingBox
        get() {
            val side = level.squareDegrees
            val south = row * side - QUARTER_TURN_DEGREES
            val west = column * side - HALF_TURN_DEGREES
            return GeoBoundingBox(southLat = south, westLon = west, northLat = south + side, eastLon = west + side)
        }
}

/**
 * The squares the hiking-routes layer is filed in and fetched by: which square holds a point,
 * which squares a box needs, and the record names (`routes1_z<zoom>_<row>_<col>`) the iOS app,
 * the build tool and every installed build agree on.
 */
object RouteSquareGrid {
    /** The generation of `OHRS` files these squares hold, and part of every square's name. */
    const val GENERATION = 1

    private const val NAME_PREFIX = "routes$GENERATION"
    private const val NAME_PARTS = 4

    fun square(level: RouteSquareLevel, latitude: Double, longitude: Double): RouteSquare = RouteSquare(
        level = level,
        row = rowOf(level, latitude),
        column = wrapColumn(level, unwrappedColumn(level, longitude))
    )

    /**
     * Every square of [level] that overlaps the box, each once. The box's longitudes run west to
     * east and may go on past ±180°: its columns wrap round to the squares across the
     * antimeridian. Empty for a box that is not one.
     */
    fun squaresCovering(
        level: RouteSquareLevel,
        south: Double,
        west: Double,
        north: Double,
        east: Double
    ): List<RouteSquare> {
        val valid = south.isFinite() &&
            west.isFinite() &&
            north.isFinite() &&
            east.isFinite() &&
            south <= north &&
            west <= east
        if (!valid) return emptyList()
        val firstColumn = unwrappedColumn(level, west)
        val lastColumn = unwrappedColumn(level, east)
        val columns = if (lastColumn - firstColumn < level.columnCount) {
            (firstColumn..lastColumn).map { wrapColumn(level, it) }
        } else {
            (0 until level.columnCount).toList()
        }
        val rows = rowOf(level, south)..rowOf(level, north)
        return rows.flatMap { row -> columns.map { column -> RouteSquare(level, row, column) } }
    }

    fun recordName(square: RouteSquare): String =
        "${NAME_PREFIX}_${square.level.nameToken}_${square.row}_${square.column}"

    /** The square [name] is for, or `null` for a name that is not one of this generation's squares. */
    fun squareNamed(name: String): RouteSquare? {
        val parts = name.split('_').takeIf { it.size == NAME_PARTS && it.first() == NAME_PREFIX } ?: return null
        val (token, rowText, columnText) = parts.drop(1)
        val level = RouteSquareLevel.entries.firstOrNull { it.nameToken == token }
        val row = level?.let { index(rowText, it.rowCount) }
        val column = level?.let { index(columnText, it.columnCount) }
        return if (level != null && row != null && column != null) RouteSquare(level, row, column) else null
    }

    /** The number [text] spells, written as this grid writes it, when it is below [count]. */
    private fun index(text: String, count: Int): Int? =
        text.toIntOrNull()?.takeIf { it in 0 until count && "$it" == text }

    private fun rowOf(level: RouteSquareLevel, latitude: Double): Int =
        floor((latitude + QUARTER_TURN_DEGREES) / level.squareDegrees).toInt().coerceIn(0, level.rowCount - 1)

    private fun unwrappedColumn(level: RouteSquareLevel, longitude: Double): Int =
        floor((longitude + HALF_TURN_DEGREES) / level.squareDegrees).toInt()

    private fun wrapColumn(level: RouteSquareLevel, column: Int): Int {
        val remainder = column % level.columnCount
        return if (remainder < 0) remainder + level.columnCount else remainder
    }
}

private const val QUARTER_TURN_DEGREES = 90.0
private const val HALF_TURN_DEGREES = 180.0
private const val FULL_TURN_DEGREES = 360.0
