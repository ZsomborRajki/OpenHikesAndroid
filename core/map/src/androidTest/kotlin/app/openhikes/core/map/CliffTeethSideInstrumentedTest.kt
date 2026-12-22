package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
 * Which side of a line MapLibre lays the bottom of a `line-pattern` picture on is not in the style
 * specification, and a hiker reads the falling side of a cliff from it. These tests draw one
 * seeded cliff through the real composed source and [OpenHikesTerrainLineLayers] in MapLibre's own
 * renderer, and look for the teeth on either side of it: on the right of the way's direction
 * (OpenStreetMap's lower side) whichever way the map is turned or tilted, across a tile's edge and
 * where a parent tile is projected into its children, and on neither side of a cliff that only the
 * basemap had.
 */
@RunWith(AndroidJUnit4::class)
class CliffTeethSideInstrumentedTest {
    @Test
    fun aCliffRunningEastHasItsTeethToTheSouth() {
        val image = capture(Seed(direction = EAST))

        assertTeeth(image, expected = Side.BELOW)
    }

    @Test
    fun aCliffRunningWestHasItsTeethToTheNorth() {
        val image = capture(Seed(direction = WEST))

        assertTeeth(image, expected = Side.ABOVE)
    }

    @Test
    fun theTeethTurnWithTheMap() {
        val image = capture(Seed(direction = EAST, bearing = 180.0))

        assertTeeth(image, expected = Side.ABOVE, north = Side.BELOW)
    }

    @Test
    fun theTeethStayOnTheirSideOnATiltedMap() {
        val image = capture(Seed(direction = EAST, pitch = 55.0))

        assertTeeth(image, expected = Side.BELOW)
    }

    @Test
    fun theSmallerTeethBelowZoomFifteenStandOnTheSameSide() {
        val image = capture(Seed(direction = EAST, zoom = 14.5))

        assertTeeth(image, expected = Side.BELOW)
    }

    @Test
    fun aCliffOnATilesEdgeDrawnFromItsParentTileKeepsItsSide() {
        // Offline without Extra Detail: zoom-15 tiles drawn from zoom-14 extras, the cliff on the
        // line between two of them.
        val image = capture(Seed(direction = EAST, extrasMaxZoom = 14, onTileEdge = true))

        assertTeeth(image, expected = Side.BELOW)
    }

    @Test
    fun aCliffOnlyTheBasemapHadIsDrawnWithoutTeeth() {
        val image = capture(Seed(direction = EAST, extrasFail = true))

        assertTeeth(image, expected = Side.NEITHER)
    }

    private enum class Side { ABOVE, BELOW, NEITHER }

    private data class Seed(
        val direction: Int,
        val zoom: Double = 15.5,
        val bearing: Double = 0.0,
        val pitch: Double = 0.0,
        val extrasMaxZoom: Int = 15,
        val onTileEdge: Boolean = false,
        val extrasFail: Boolean = false
    ) {
        /** The camera's latitude in Web Mercator's 0..1 world, mid-tile or on a zoom-15 tile's edge. */
        val worldY: Double = (EDGE_TILE_Y + if (onTileEdge) 0.0 else 0.5) / (1 shl EDGE_ZOOM)
        val worldX: Double = (EDGE_TILE_X + 0.5) / (1 shl EDGE_ZOOM)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun capture(seed: Seed): ImageBitmap = runBlocking(Dispatchers.Main) {
        val paths = OpenHikesPathTileProvider(
            basemapProvider = SeededProvider(seed, layer = "earth"),
            extrasProvider = if (seed.extrasFail) FailingProvider else SeededProvider(seed, layer = "cliffs"),
            extrasMaxZoom = seed.extrasMaxZoom,
            extrasRetries = ExtrasTileRetryTracker(OnlinePolicy, nowMs = { 0L }),
            defaultDispatcher = UnconfinedTestDispatcher()
        )
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Json(styleWithNorth(seed))) {
            SeededCliffs(paths)
        }
        try {
            snapshotter.capture(DpSize(SIZE_DP.dp, SIZE_DP.dp)) {
                cameraPosition = CameraPosition(
                    center = Position(longitude = longitude(seed.worldX), latitude = latitude(seed.worldY)),
                    zoom = seed.zoom,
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
     * Counts the cliff's ink on each side of its line, which runs across the middle of the picture,
     * after checking the blue band says where north is on it.
     */
    private fun assertTeeth(image: ImageBitmap, expected: Side, north: Side = Side.ABOVE) {
        val pixels = image.toPixelMap()
        val inked = IntArray(pixels.height) { y -> (0 until pixels.width).count { x -> pixels[x, y].isCliff() } }
        val lineRows = inked.indices.filter { inked[it] > pixels.width / 2 }
        assertWithMessage("the cliff's line across the picture").that(lineRows).isNotEmpty()
        val band = (BAND_DP * DENSITY).roundToInt()
        val gap = (GAP_DP * DENSITY).roundToInt()
        val above = (lineRows.first() - gap - band until lineRows.first() - gap).sumOf { inked[it] }
        val below = (lineRows.last() + gap + 1..lineRows.last() + gap + band).sumOf { inked[it] }
        val counts = "ink above $above, below $below, line rows $lineRows"
        val northAbove = pixels[pixels.width / 2, 0].isNorth()
        val northBelow = pixels[pixels.width / 2, pixels.height - 1].isNorth()
        assertWithMessage("the north band's side").that(sideOf(northAbove, northBelow)).isEqualTo(north)
        when (expected) {
            Side.ABOVE -> {
                assertWithMessage(counts).that(above).isGreaterThan(MIN_TEETH_INK)
                assertWithMessage(counts).that(below).isAtMost(MAX_STRAY_INK)
            }
            Side.BELOW -> {
                assertWithMessage(counts).that(below).isGreaterThan(MIN_TEETH_INK)
                assertWithMessage(counts).that(above).isAtMost(MAX_STRAY_INK)
            }
            Side.NEITHER -> {
                assertWithMessage(counts).that(above).isAtMost(MAX_STRAY_INK)
                assertWithMessage(counts).that(below).isAtMost(MAX_STRAY_INK)
            }
        }
    }

    private fun sideOf(above: Boolean, below: Boolean): Side = when {
        above && !below -> Side.ABOVE
        below && !above -> Side.BELOW
        else -> Side.NEITHER
    }

    private fun Color.isNorth(): Boolean = blue > INK_MIN && red < INK_MAX_OTHER && green < INK_MAX_OTHER

    private fun Color.isCliff(): Boolean = red > INK_MIN && green < INK_MAX_OTHER && blue < INK_MAX_OTHER

    /** One horizontal cliff through the camera's latitude, in every tile it touches, on both edges. */
    private class SeededProvider(private val seed: Seed, private val layer: String) : VectorTileProvider {
        override suspend fun loadTile(tile: TileCoordinate): ByteArray {
            val tiles = (1 shl tile.zoomLevel).toDouble()
            val y = ((seed.worldY * tiles - tile.y) * EXTENT).roundToInt()
            if (y !in -BUFFER..EXTENT + BUFFER) return ByteArray(0)
            val east = listOf(MvtPoint(-BUFFER, y), MvtPoint(EXTENT / 2, y), MvtPoint(EXTENT + BUFFER, y))
            val points = if (seed.direction == EAST) east else east.reversed()
            val cliff = MvtFeature(
                type = MvtGeometryType.LINE_STRING,
                properties = mapOf("kind" to MvtValue.Text("cliff")),
                geometry = MvtGeometryCodec.encodeLines(listOf(points))
            )
            return MapboxVectorTile.encode(MapboxVectorTile(mapOf(layer to MvtLayer(layer, EXTENT, listOf(cliff)))))
        }
    }

    private object FailingProvider : VectorTileProvider {
        override suspend fun loadTile(tile: TileCoordinate): ByteArray = throw IOException("no extras")
    }

    private object OnlinePolicy : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(TileNetworkConditions())
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkDecision.Allowed
    }

    private companion object {
        const val EAST = 1
        const val WEST = -1
        const val EXTENT = 4096
        const val BUFFER = 64
        const val EDGE_ZOOM = 15
        const val EDGE_TILE_X = 17665
        const val EDGE_TILE_Y = 10976
        const val SIZE_DP = 200
        const val DENSITY = 2f
        const val BAND_DP = 8f
        const val GAP_DP = 0.5f
        const val MIN_TEETH_INK = 100
        const val MAX_STRAY_INK = 10
        const val INK_MIN = 0.7f
        const val INK_MAX_OTHER = 0.6f

        /** A cliff in pure red on white, so its ink is easy to tell from anything else. */
        val RED_PALETTE = OpenHikesCartoLightPalette.copy(cliff = Color.Red, embankment = Color.Red)

        /** Degrees of latitude between the cliff and the blue band that marks the north. */
        const val NORTH_GAP_DEGREES = 0.0004
        const val NORTH_DEPTH_DEGREES = 0.01

        /**
         * White ground, and a blue band north of the cliff, so a picture read upside down or a map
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

        @Composable
        @MaplibreComposable
        fun SeededCliffs(paths: VectorTileProvider) {
            val source = rememberCustomVectorTileSource(
                options = CustomVectorTileSourceOptions {
                    minZoom = 0
                    maxZoom = 16
                },
                provider = paths
            )
            OpenHikesTerrainLineLayers(cliffSource = source, extrasSource = source, palette = RED_PALETTE)
        }
    }
}
