package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.WaymarkSignMeasure
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import app.openhikes.core.model.TileAddress
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

/**
 * One 512-pixel tile of the hiking-routes `CustomGeometrySource`: which squares it needs, and the
 * lines of those squares that reach into it, as MapLibre features.
 *
 * **A tile needs every square its reach overlaps**, a line's width or a sign's span around it, so a
 * line never stops at the edge of a square, and that reach crosses the antimeridian: a tile at one
 * edge of the map needs the squares at the other, whose lines are moved a world's width to meet it.
 *
 * **Only what the tile can show.** A line is cut to the stretches whose steps reach the tile, and
 * a vertex closer than half a pixel to the one kept before it is left out: zoomed out, most of a
 * line's vertices are inside one pixel, and every one of them would be written out and parsed again.
 * So is a stretch no longer than [TOLERANCE_DP], which MapLibre never draws: it drops every line that
 * short from a tile as it reads it.
 *
 * **One feature for all the lines that look the same** ([MultiLineString]): a line's layers know it by
 * its networks alone. MapLibre Compose hands a tile over as GeoJSON text, held whole more than once as
 * it is written, and the tile over western Germany at zoom 6 was 7.2 million characters for 50,000
 * lines, two thirds of them the words around each line rather than its points. It is 1.6 million now.
 *
 * **Signs stand where their square placed them** ([DrawnRouteSquare.waymarks]), one point feature a
 * sign: placed once for a square and a zoom, so every tile shows the same signs, and MapLibre draws
 * a point only in the tile it stands in.
 */
internal object HikingRoutesTileFeatures {
    /** How far beside a tile its features reach, in dp: the source's buffer, past the widest line and sign. */
    const val REACH_DP = 64
    private const val TILE_SIZE_DP = 512.0
    private const val MINIMUM_STEP_DP = 0.5

    /** The source's simplification tolerance, in dp: MapLibre drops a line no longer than it from a tile. */
    const val TOLERANCE_DP = 0.375f
    private const val FULL_TURN_DEGREES = 360.0
    private val WORLD_SHIFTS = doubleArrayOf(0.0, -FULL_TURN_DEGREES, FULL_TURN_DEGREES)

    val EMPTY = FeatureCollection<Geometry, JsonObject>(emptyList())

    /** The level the tile draws, or `null` shallower than the layer draws at all. */
    fun level(tile: TileAddress): RouteSquareLevel? =
        RouteSquareLevel.forZoom(HikingRoutesRenderPlan.slippyZoom(tile.z))

    /** Every square of the tile's level its reach overlaps, across the antimeridian too. */
    fun neededSquares(tile: TileAddress): List<RouteSquare> {
        val level = level(tile) ?: return emptyList()
        val reach = Reach(tile)
        return RouteSquareGrid.squaresCovering(level, reach.south, reach.west, reach.north, reach.east)
    }

    fun build(
        tile: TileAddress,
        squares: List<DrawnRouteSquare>,
        measure: WaymarkSignMeasure
    ): FeatureCollection<Geometry, JsonObject> {
        val reach = Reach(tile)
        val features = ArrayList<Feature<Geometry, JsonObject>>()
        val piecesByNetworks = TreeMap<Int, MutableList<List<Position>>>()
        for (square in squares) {
            for (line in square.lines) {
                for (shift in WORLD_SHIFTS) {
                    if (!reach.overlaps(line, shift)) continue
                    val pieces = reach.pieces(line, shift)
                    if (pieces.isNotEmpty()) piecesByNetworks.getOrPut(line.networks.bits) { ArrayList() } += pieces
                }
            }
        }
        for ((networks, pieces) in piecesByNetworks) {
            val props = buildJsonObject { put(HikingRoutesRenderPlan.NETWORKS_PROPERTY, JsonPrimitive(networks)) }
            features.add(Feature(geometry = MultiLineString(pieces), properties = props))
        }
        for (square in squares) addSigns(features, square, reach, HikingRoutesRenderPlan.slippyZoom(tile.z), measure)
        return FeatureCollection(features)
    }

    /** Every sign [square] placed at slippy [zoom] that stands in the tile, as a point. */
    private fun addSigns(
        features: MutableList<Feature<Geometry, JsonObject>>,
        square: DrawnRouteSquare,
        reach: Reach,
        zoom: Int,
        measure: WaymarkSignMeasure
    ) {
        val placed = square.waymarks(zoom, measure)
        val properties = arrayOfNulls<JsonObject>(square.signs.size)
        for (index in 0 until placed.size) {
            for (shift in WORLD_SHIFTS) {
                val x = placed.x(index) + shift / FULL_TURN_DEGREES
                if (!reach.holds(x, placed.y(index))) continue
                val sign = placed.sign(index)
                val props = properties[sign] ?: buildJsonObject {
                    val id = HikingRouteSignImage.id(square.signs[sign])
                    put(HikingRoutesRenderPlan.SIGN_PROPERTY, JsonPrimitive(id))
                }.also { properties[sign] = it }
                val latitude = Mercator.latitude(placed.y(index))
                val position = Position(longitude = Mercator.longitude(x), latitude = latitude)
                features.add(Feature(geometry = Point(position), properties = props))
            }
        }
    }

    /** The tile and the [REACH_DP] around it, in degrees and in Web Mercator units. */
    private class Reach(tile: TileAddress) {
        private val tilesAcross = (1L shl tile.z).toDouble()
        private val margin = REACH_DP / (TILE_SIZE_DP * tilesAcross)
        private val step = MINIMUM_STEP_DP / (TILE_SIZE_DP * tilesAcross)
        private val tolerance = TOLERANCE_DP / (TILE_SIZE_DP * tilesAcross)
        private val tileLeft = tile.x / tilesAcross
        private val tileRight = (tile.x + 1) / tilesAcross
        private val tileTop = tile.y / tilesAcross
        private val tileBottom = (tile.y + 1) / tilesAcross
        private val left = tile.x / tilesAcross - margin
        private val right = (tile.x + 1) / tilesAcross + margin
        private val top = (tile.y / tilesAcross - margin).coerceAtLeast(0.0)
        private val bottom = ((tile.y + 1) / tilesAcross + margin).coerceAtMost(1.0)

        val west = Mercator.longitude(left)
        val east = Mercator.longitude(right)
        val north = Mercator.latitude(top)
        val south = Mercator.latitude(bottom)

        /** Whether the point at Web Mercator ([x], [y]) stands in the tile itself, not only in its reach. */
        fun holds(x: Double, y: Double): Boolean = x >= tileLeft && x < tileRight && y >= tileTop && y < tileBottom

        fun overlaps(line: DrawnRouteSquare.Line, shift: Double): Boolean = line.east + shift >= west &&
            line.west + shift <= east &&
            line.north >= south &&
            line.south <= north

        /** The stretches of [line], moved by [shift] degrees, whose steps reach the tile. */
        fun pieces(line: DrawnRouteSquare.Line, shift: Double): List<List<Position>> {
            val pieces = ArrayList<List<Position>>()
            val piece = ArrayList<Position>()
            var keptX = Double.NaN
            var keptY = Double.NaN
            var previousX = unitX(line, 0, shift)
            var previousY = Mercator.unitY(line.latitudes[0])
            for (index in 1 until line.size) {
                val x = unitX(line, index, shift)
                val y = Mercator.unitY(line.latitudes[index])
                val reaches = maxOf(previousX, x) >= left &&
                    minOf(previousX, x) <= right &&
                    maxOf(previousY, y) >= top &&
                    minOf(previousY, y) <= bottom
                if (reaches) {
                    if (piece.isEmpty()) {
                        piece.add(position(line, index - 1, shift))
                        keptX = previousX
                        keptY = previousY
                    }
                    val isLast = index == line.size - 1
                    if (isLast || abs(x - keptX) >= step || abs(y - keptY) >= step) {
                        piece.add(position(line, index, shift))
                        keptX = x
                        keptY = y
                    }
                } else if (piece.isNotEmpty()) {
                    piece.close(line, index - 1, shift)?.let(pieces::add)
                }
                previousX = x
                previousY = y
            }
            piece.close(line, line.size - 1, shift)?.let(pieces::add)
            return pieces
        }

        /**
         * The piece ending at [lastIndex], which it always reaches so joined lines still meet, or
         * `null` for none or one MapLibre would not draw; this list is emptied for the next piece.
         */
        private fun MutableList<Position>.close(
            line: DrawnRouteSquare.Line,
            lastIndex: Int,
            shift: Double
        ): List<Position>? {
            if (isEmpty()) return null
            val last = position(line, lastIndex, shift)
            if (last() != last) add(last)
            val closed = if (isDrawn(this)) toList() else null
            clear()
            return closed
        }

        /** Whether [piece] is longer than the source's tolerance, as MapLibre measures it. */
        private fun isDrawn(piece: List<Position>): Boolean {
            var length = 0.0
            for (index in 1 until piece.size) {
                val from = piece[index - 1]
                val to = piece[index]
                length += hypot(
                    Mercator.unitX(to.longitude) - Mercator.unitX(from.longitude),
                    Mercator.unitY(to.latitude) - Mercator.unitY(from.latitude)
                )
                if (length > tolerance) return true
            }
            return false
        }

        private fun unitX(line: DrawnRouteSquare.Line, index: Int, shift: Double): Double =
            Mercator.unitX(line.longitudes[index] + shift)

        private fun position(line: DrawnRouteSquare.Line, index: Int, shift: Double): Position =
            Position(longitude = line.longitudes[index] + shift, latitude = line.latitudes[index])
    }
}
