package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtValue
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.sources.CustomVectorTileSourceOptions
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.compose.sources.rememberCustomVectorTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Position

/**
 * Which side of a polygon's ring MapLibre lays a positive `line-offset` on is not in the style
 * specification, and the pale band inside a protected area's edge is what tells a hiker which side
 * of the line the area lies on. These tests draw seeded areas through
 * [OpenHikesProtectedAreaEdgeLayers] in MapLibre's own renderer, an edge running east to west
 * through the middle of the picture, and look for the band on either side of it: inside the area
 * whichever side of the edge it lies, for a hole, for two areas sharing the edge, and on a turned
 * or tilted map.
 */
@RunWith(AndroidJUnit4::class)
class ProtectedAreaBandSideInstrumentedTest {
    @Test
    fun anAreaSouthOfItsEdgeHasItsBandToTheSouth() {
        val image = capture(Seed(areas = listOf(Area.SOUTH)))

        assertBand(image, expected = setOf(Side.SOUTH))
    }

    @Test
    fun anAreaNorthOfItsEdgeHasItsBandToTheNorth() {
        val image = capture(Seed(areas = listOf(Area.NORTH)))

        assertBand(image, expected = setOf(Side.NORTH))
    }

    @Test
    fun anAreaAroundAHoleHasItsBandOutsideTheHole() {
        val image = capture(Seed(areas = listOf(Area.AROUND_A_HOLE_TO_THE_SOUTH)))

        assertBand(image, expected = setOf(Side.NORTH))
    }

    @Test
    fun twoAreasSharingAnEdgeEachHaveTheirBandOnTheirOwnSide() {
        val image = capture(Seed(areas = listOf(Area.NORTH, Area.SOUTH)))

        assertBand(image, expected = setOf(Side.NORTH, Side.SOUTH))
    }

    @Test
    fun theBandTurnsWithTheMap() {
        listOf(90.0, 180.0, 270.0).forEach { bearing ->
            val image = capture(Seed(areas = listOf(Area.SOUTH), bearing = bearing))

            assertBand(image, expected = setOf(Side.SOUTH), bearing = bearing)
        }
    }

    @Test
    fun theBandStaysInsideOnATiltedMap() {
        val image = capture(Seed(areas = listOf(Area.NORTH), pitch = 50.0))

        assertBand(image, expected = setOf(Side.NORTH))
    }

    private enum class Side { NORTH, SOUTH }

    /** How a seeded area lies against the edge through the middle of the picture. */
    private enum class Area {
        SOUTH,
        NORTH,
        AROUND_A_HOLE_TO_THE_SOUTH
    }

    private data class Seed(val areas: List<Area>, val bearing: Double = 0.0, val pitch: Double = 0.0) {
        val worldY: Double = (TILE_Y + 0.5) / (1 shl TILE_ZOOM)
        val worldX: Double = (TILE_X + 0.5) / (1 shl TILE_ZOOM)
    }

    private fun capture(seed: Seed): ImageBitmap = runBlocking(Dispatchers.Main) {
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Json(styleWithNorth(seed))) {
            SeededEdges(SeededProvider(seed))
        }
        try {
            snapshotter.capture(DpSize(SIZE_DP.dp, SIZE_DP.dp)) {
                cameraPosition = CameraPosition(
                    center = Position(longitude = longitude(seed.worldX), latitude = latitude(seed.worldY)),
                    zoom = ZOOM,
                    bearing = seed.bearing,
                    pitch = seed.pitch
                )
                density = Density(DENSITY)
            }
        } finally {
            snapshotter.close()
        }
    }

    /**
     * Counts the band's pale ink within [BAND_DP] either side of the edge, which runs through the
     * middle of the picture, past the solid line's own soft rim, after checking the blue band says
     * where north is on it.
     */
    private fun assertBand(image: ImageBitmap, expected: Set<Side>, bearing: Double = 0.0) {
        val pixels = image.toPixelMap()
        val radians = Math.toRadians(bearing)
        // North on the picture, with its y running down.
        val northX = -sin(radians)
        val northY = -cos(radians)
        val center = pixels.width / 2.0
        val reach = center - MARGIN_PX
        val north = pixels[(center + northX * reach).roundToInt(), (center + northY * reach).roundToInt()]
        assertWithMessage("the north band at bearing $bearing").that(north.isNorth()).isTrue()

        var northInk = 0
        var southInk = 0
        val band = BAND_DP * DENSITY
        forEachPixel(pixels) { x, y, color ->
            val towardNorth = (x - center) * northX + (y - center) * northY
            if (color.isBand()) {
                if (towardNorth in LINE_PX..band) northInk++
                if (towardNorth in -band..-LINE_PX) southInk++
            }
        }
        val counts = "band ink north $northInk, south $southInk at bearing $bearing"
        for (side in Side.entries) {
            val ink = if (side == Side.NORTH) northInk else southInk
            if (side in expected) {
                assertWithMessage(counts).that(ink).isGreaterThan(MIN_BAND_INK)
            } else {
                assertWithMessage(counts).that(ink).isAtMost(MAX_STRAY_INK)
            }
        }
    }

    private inline fun forEachPixel(pixels: PixelMap, visit: (x: Int, y: Int, color: Color) -> Unit) {
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) visit(x, y, pixels[x, y])
        }
    }

    private fun Color.isNorth(): Boolean = blue > INK_MIN && red < INK_MAX_OTHER && green < INK_MAX_OTHER

    /** The band's red at a fifth over white: pink, neither the white ground nor the solid edge. */
    private fun Color.isBand(): Boolean = red > INK_MIN && green in BAND_MIN..BAND_MAX && blue in BAND_MIN..BAND_MAX

    /**
     * The areas a [Seed] names, in every tile they reach, cut along the archive's buffer as the
     * extras cut them. Rings are written as given, in the extras' winding: an outer ring clockwise
     * on the map, a hole counterclockwise.
     */
    private class SeededProvider(private val seed: Seed) : VectorTileProvider {
        override suspend fun loadTile(tile: TileCoordinate): ByteArray {
            val tiles = (1 shl tile.zoomLevel).toDouble()
            val y = ((seed.worldY * tiles - tile.y) * EXTENT).roundToInt().coerceIn(-BUFFER, EXTENT + BUFFER)
            val features = seed.areas.mapNotNull { area -> feature(rings(area, y)) }
            if (features.isEmpty()) return ByteArray(0)
            val layer = MvtLayer(OpenHikesProtectedAreaStyle.LAYER, EXTENT, features)
            return MapboxVectorTile.encode(MapboxVectorTile(mapOf(layer.name to layer)))
        }

        private fun rings(area: Area, y: Int): List<List<MvtPoint>> {
            val low = -BUFFER
            val high = EXTENT + BUFFER
            return when (area) {
                Area.SOUTH -> listOf(
                    listOf(MvtPoint(low, y), MvtPoint(high, y), MvtPoint(high, high), MvtPoint(low, high))
                )
                Area.NORTH -> listOf(
                    listOf(MvtPoint(high, y), MvtPoint(low, y), MvtPoint(low, low), MvtPoint(high, low))
                )
                Area.AROUND_A_HOLE_TO_THE_SOUTH -> listOf(
                    listOf(MvtPoint(low, low), MvtPoint(high, low), MvtPoint(high, high), MvtPoint(low, high)),
                    listOf(
                        MvtPoint(-HOLE_MARGIN, y),
                        MvtPoint(-HOLE_MARGIN, EXTENT + HOLE_MARGIN),
                        MvtPoint(EXTENT + HOLE_MARGIN, EXTENT + HOLE_MARGIN),
                        MvtPoint(EXTENT + HOLE_MARGIN, y)
                    )
                )
            }.filter { ring -> ring.distinct().size >= 3 && ring.map { it.y }.distinct().size > 1 }
        }

        private fun feature(rings: List<List<MvtPoint>>): MvtFeature? = rings.takeIf { it.isNotEmpty() }?.let {
            MvtFeature(
                type = MvtGeometryType.POLYGON,
                properties = mapOf("kind" to MvtValue.Text("protected_area")),
                geometry = encodeRingsAsGiven(it)
            )
        }
    }

    private companion object {
        const val EXTENT = 4096
        const val BUFFER = 128
        const val HOLE_MARGIN = 64
        const val TILE_ZOOM = 14
        const val TILE_X = 8781
        const val TILE_Y = 5721
        const val ZOOM = 14.5
        const val SIZE_DP = 200
        const val DENSITY = 2f
        const val MARGIN_PX = 4

        /** The band's widest reach inside the edge, 6 `dp` at zoom 14, and a little over. */
        const val BAND_DP = 8.0

        /** Past the solid edge, 1.6 `dp` wide, and its soft rim, in pixels from its middle. */
        const val LINE_PX = 3.0
        const val MIN_BAND_INK = 400
        const val MAX_STRAY_INK = 10
        const val INK_MIN = 0.7f
        const val INK_MAX_OTHER = 0.6f
        const val BAND_MIN = 0.7f
        const val BAND_MAX = 0.9f

        /** An edge in pure red on white, so the band's pink is easy to tell from anything else. */
        val RED_PALETTE = OpenHikesCartoLightPalette.copy(protectedAreaEdge = Color.Red)

        /** Degrees of latitude between the edge and the blue band that marks the north. */
        const val NORTH_GAP_DEGREES = 0.0004
        const val NORTH_DEPTH_DEGREES = 0.05

        /**
         * White ground, and a blue band north of the edge, so a picture read upside down or a map
         * turned the wrong way shows in the test rather than in a wrong side.
         */
        fun styleWithNorth(seed: Seed): String {
            val south = latitude(seed.worldY) + NORTH_GAP_DEGREES
            val north = south + NORTH_DEPTH_DEGREES
            val west = longitude(seed.worldX) - 1
            val east = longitude(seed.worldX) + 1
            val ring = "[[$west,$south],[$east,$south],[$east,$north],[$west,$north],[$west,$south]]"
            val band = """{"type":"geojson","data":{"type":"Polygon","coordinates":[$ring]}}"""
            return """{"version":8,"sources":{"north":$band},"layers":[""" +
                """{"id":"white","type":"background","paint":{"background-color":"#ffffff"}},""" +
                """{"id":"north","type":"fill","source":"north","paint":{"fill-color":"#0000ff"}}]}"""
        }

        fun longitude(worldX: Double): Double = worldX * 360.0 - 180.0

        fun latitude(worldY: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * worldY))))

        /**
         * A polygon's rings in vector tile commands, each as given: the codec's own encoder turns
         * every ring to the specification's winding, and these tests choose theirs.
         */
        fun encodeRingsAsGiven(rings: List<List<MvtPoint>>): IntArray {
            val out = ArrayList<Int>()
            var cursorX = 0
            var cursorY = 0
            for (ring in rings) {
                out += command(id = MOVE_TO, count = 1)
                out += zigZag(ring[0].x - cursorX)
                out += zigZag(ring[0].y - cursorY)
                cursorX = ring[0].x
                cursorY = ring[0].y
                out += command(id = LINE_TO, count = ring.size - 1)
                for (point in ring.drop(1)) {
                    out += zigZag(point.x - cursorX)
                    out += zigZag(point.y - cursorY)
                    cursorX = point.x
                    cursorY = point.y
                }
                out += command(id = CLOSE_PATH, count = 1)
            }
            return out.toIntArray()
        }

        const val MOVE_TO = 1
        const val LINE_TO = 2
        const val CLOSE_PATH = 7

        fun command(id: Int, count: Int): Int = (count shl 3) or id

        fun zigZag(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)

        @Composable
        @MaplibreComposable
        fun SeededEdges(extras: VectorTileProvider) {
            val source = rememberCustomVectorTileSource(
                options = CustomVectorTileSourceOptions {
                    minZoom = 0
                    maxZoom = TILE_ZOOM
                },
                provider = extras
            )
            OpenHikesProtectedAreaEdgeLayers(source = source, palette = RED_PALETTE)
        }
    }
}
