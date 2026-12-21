package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.roundToInt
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
 * Draws seeded basemap tiles through the real road and ground-pattern layers in MapLibre's own
 * renderer, offline, so a filter MapLibre would refuse or a feature no layer matches shows as a
 * blank picture rather than as a missing pier, railway, or forest on a hiker's map.
 */
@RunWith(AndroidJUnit4::class)
class OpenHikesMapDetailRenderInstrumentedTest {
    @Test
    fun aPierIsDrawnAsAWalkableRoad() {
        val image = captureRoad("path", "pier")

        assertWithMessage("red pier pixels").that(image.count { it.isRed() }).isGreaterThan(MIN_LINE_INK)
    }

    @Test
    fun aRailwayWithoutDetailIsStillDrawn() {
        val image = captureRoad("rail", detail = null)

        assertWithMessage("red railway pixels").that(image.count { it.isRed() }).isGreaterThan(MIN_LINE_INK)
    }

    @Test
    fun aRailwayWithAnUnknownDetailFallsBackToTheLightRailLook() {
        val image = captureRoad("rail", "funicular")

        assertWithMessage("red railway pixels").that(image.count { it.isRed() }).isGreaterThan(MIN_LINE_INK)
    }

    @Test
    fun aFootpathIsLeftToThePathLayers() {
        val image = captureRoad("path", "footway")

        assertWithMessage("red footway pixels").that(image.count { it.isRed() }).isAtMost(MAX_STRAY_INK)
    }

    @Test
    fun theChairliftsAboveChamonixAreInTheExtrasRoads() {
        val chair = captureRoad("aerialway", "chair_lift", extras = true)
        val cable = captureRoad("aerialway", "cable_car")
        val street = captureRoad("path", "pedestrian", extras = true)

        assertWithMessage("extras chairlift").that(chair.count { it.isRed() }).isGreaterThan(MIN_LINE_INK)
        assertWithMessage("basemap cable car").that(cable.count { it.isRed() }).isGreaterThan(MIN_LINE_INK)
        assertWithMessage("no second street").that(street.count { it.isRed() }).isAtMost(MAX_STRAY_INK)
    }

    @Test
    fun aLiftTerminalGetsASmallSquareWhileARailwayStationKeepsItsTrain() {
        fun station(detail: String): PixelMap {
            val provider = SeededProvider { y ->
                val station = MvtFeature(
                    MvtGeometryType.POINT,
                    mapOf("kind" to MvtValue.Text("station"), "kind_detail" to MvtValue.Text(detail)),
                    intArrayOf(9, EXTENT, y shl 1)
                )
                MvtLayer("pois", EXTENT, listOf(station))
            }
            return capture(Color.White, ROAD_ZOOM, Scene(provider, RED_ROADS, Layer.POIS))
        }

        val lift = station("aerialway")
        val train = station("railway")
        val middle = lift.width / 2
        val outer = (8 * DENSITY).toInt()
        fun PixelMap.outsideSquare() = (0 until width).any { x ->
            abs(x - middle) >= outer / 2 && (0 until height).any { y -> this[x, y].isRed() }
        }
        assertWithMessage("lift terminal").that(lift[middle, middle].isRed()).isTrue()
        assertWithMessage("small square").that(lift.outsideSquare()).isFalse()
        assertWithMessage("full train icon").that(train.outsideSquare()).isTrue()
    }

    @Test
    fun forestTextureIsDrawnInLightAndDarkBelowAndAboveTheSourcesLastZoom() {
        for (palette in listOf(OpenHikesCartoLightPalette, OpenHikesDarkPalette)) {
            for (zoom in listOf(SOURCE_MAX_ZOOM - 0.5, SOURCE_MAX_ZOOM + 1.5)) {
                val image = capturePattern(palette, zoom, "forest")
                val earth = palette.earth
                val inked = image.count { it.differsFrom(earth) }
                val total = image.width * image.height
                val message = "forest texture at z$zoom on ${earth.toArgb().toUInt().toString(HEX)}: $inked of $total"
                assertWithMessage(message).that(inked).isGreaterThan(total / MIN_TEXTURE_DIVISOR)
                // A pattern, not a flat fill: some ground still shows between the trees.
                assertWithMessage(message).that(inked).isLessThan(total - total / MIN_TEXTURE_DIVISOR)
            }
        }
    }

    @Test
    fun openGrasslandHasSparseBladesAndGardensStayPlain() {
        for (palette in listOf(OpenHikesCartoLightPalette, OpenHikesDarkPalette)) {
            val meadow = capturePattern(palette, ROAD_ZOOM, "grassland")
            val garden = capturePattern(palette, ROAD_ZOOM, "garden")
            val ink = meadow.count { it.differsFrom(palette.earth) }
            assertWithMessage("grassland blades").that(ink).isGreaterThan(MIN_LINE_INK)
            assertWithMessage("open ground").that(ink).isLessThan(meadow.width * meadow.height / 4)
            assertWithMessage("garden").that(garden.count { it.differsFrom(palette.earth) }).isAtMost(MAX_STRAY_INK)
        }
    }

    @Test
    fun mappedTreesAndRowsGrowWithTheCameraBeyondTheArchiveZoom() {
        val trees = SeededProvider { y ->
            val tree = MvtFeature(
                MvtGeometryType.POINT,
                mapOf("kind" to MvtValue.Text("tree")),
                intArrayOf(9, EXTENT, y shl 1)
            )
            val row = MvtFeature(
                MvtGeometryType.LINE_STRING,
                mapOf("kind" to MvtValue.Text("tree_row")),
                MvtGeometryCodec.encodeLines(listOf(listOf(MvtPoint(0, y + BUFFER), MvtPoint(EXTENT, y + BUFFER))))
            )
            MvtLayer("trees", EXTENT, listOf(tree, row))
        }
        for (palette in listOf(OpenHikesCartoLightPalette, OpenHikesDarkPalette)) {
            val scene = Scene(trees, palette, Layer.TREES)
            val near = capture(palette.earth, 17.0, scene)
            val far = capture(palette.earth, 15.0, scene)
            val nearPixels = near.count { it.differsFrom(palette.earth) }
            assertWithMessage("larger crowns").that(nearPixels)
                .isGreaterThan(far.count { it.differsFrom(palette.earth) } * 2)
            assertWithMessage("individual tree").that(near[near.width / 2, near.height / 2].differsFrom(palette.earth))
                .isTrue()
            assertWithMessage("row").that(nearPixels).isGreaterThan(near.width * 4)
        }
    }

    private fun captureRoad(kind: String, detail: String?, extras: Boolean = false): PixelMap {
        val properties = buildMap {
            put("kind", MvtValue.Text(kind))
            detail?.let { put("kind_detail", MvtValue.Text(it)) }
        }
        val provider = SeededProvider { y ->
            val line = listOf(MvtPoint(-BUFFER, y), MvtPoint(EXTENT + BUFFER, y))
            MvtLayer(
                "roads",
                EXTENT,
                listOf(MvtFeature(MvtGeometryType.LINE_STRING, properties, MvtGeometryCodec.encodeLines(listOf(line))))
            )
        }
        val layer = if (extras) Layer.EXTRAS_ROADS else Layer.ROADS
        return capture(background = Color.White, zoom = ROAD_ZOOM, scene = Scene(provider, RED_ROADS, layer))
    }

    private fun capturePattern(palette: OpenHikesVectorPalette, zoom: Double, kind: String): PixelMap {
        val provider = SeededProvider { _ ->
            val ring = listOf(
                MvtPoint(-BUFFER, -BUFFER),
                MvtPoint(EXTENT + BUFFER, -BUFFER),
                MvtPoint(EXTENT + BUFFER, EXTENT + BUFFER),
                MvtPoint(-BUFFER, EXTENT + BUFFER)
            )
            val area = MvtFeature(
                MvtGeometryType.POLYGON,
                mapOf("kind" to MvtValue.Text(kind)),
                MvtGeometryCodec.encodePolygons(listOf(MvtPolygon(ring)))
            )
            MvtLayer("landuse", EXTENT, listOf(area))
        }
        return capture(background = palette.earth, zoom = zoom, scene = Scene(provider, palette, Layer.GROUND))
    }

    private enum class Layer { ROADS, EXTRAS_ROADS, TREES, GROUND, POIS }

    private class Scene(val provider: VectorTileProvider, val palette: OpenHikesVectorPalette, val layer: Layer)

    private fun capture(background: Color, zoom: Double, scene: Scene): PixelMap = runBlocking(Dispatchers.Main) {
        val style = """{"version":8,"sources":{},"layers":[""" +
            """{"id":"ground","type":"background","paint":{"background-color":"${background.hex()}"}}]}"""
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Json(style)) { SceneLayers(scene) }
        val image: ImageBitmap = try {
            snapshotter.capture(DpSize(SIZE_DP.dp, SIZE_DP.dp)) {
                cameraPosition = CameraPosition(
                    center = Position(longitude = longitude(WORLD_X), latitude = latitude(WORLD_Y)),
                    zoom = zoom
                )
                density = Density(DENSITY)
            }
        } finally {
            snapshotter.close()
        }
        image.toPixelMap()
    }

    /** One layer in every tile, a line through the camera's latitude written at [y] in tile units. */
    private class SeededProvider(private val layer: (y: Int) -> MvtLayer) : VectorTileProvider {
        override suspend fun loadTile(tile: TileCoordinate): ByteArray {
            val tiles = (1 shl tile.zoomLevel).toDouble()
            val y = ((WORLD_Y * tiles - tile.y) * EXTENT).roundToInt()
            val written = layer(y)
            return MapboxVectorTile.encode(MapboxVectorTile(mapOf(written.name to written)))
        }
    }

    private companion object {
        const val EXTENT = 4096
        const val BUFFER = 64
        const val SIZE_DP = 160
        const val DENSITY = 2f
        const val ROAD_ZOOM = 16.5
        const val SOURCE_MAX_ZOOM = 15.0
        const val MIN_LINE_INK = 200
        const val MAX_STRAY_INK = 10
        const val MIN_TEXTURE_DIVISOR = 50
        const val INK_MIN = 0.7f
        const val INK_MAX_OTHER = 0.4f
        const val GROUND_TOLERANCE = 0.03f
        const val HEX = 16

        /** Mid-tile of a zoom-15 tile, so the seeded line never lies on a tile's edge. */
        const val WORLD_X = (17665 + 0.5) / (1 shl 15)
        const val WORLD_Y = (10976 + 0.5) / (1 shl 15)

        /** Every road, path-road, and railway ink in pure red on white, so any match is easy to see. */
        val RED_ROADS = OpenHikesCartoLightPalette.copy(
            pedestrianRoad = Color.Red,
            pedestrianCasing = Color.Red,
            railway = Color.Red,
            railwayDash = Color.Red,
            railwayMinor = Color.Red,
            aerialway = Color.Red,
            aerialwayTick = Color.Red,
            poiTransit = Color.Red
        )

        fun longitude(worldX: Double): Double = worldX * 360.0 - 180.0

        fun latitude(worldY: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * worldY))))

        fun Color.hex(): String = "#" + (toArgb() and 0xFFFFFF).toString(HEX).padStart(6, '0')

        fun Color.isRed(): Boolean = red > INK_MIN && green < INK_MAX_OTHER && blue < INK_MAX_OTHER

        fun Color.differsFrom(other: Color): Boolean = abs(red - other.red) > GROUND_TOLERANCE ||
            abs(green - other.green) > GROUND_TOLERANCE ||
            abs(blue - other.blue) > GROUND_TOLERANCE

        fun PixelMap.count(predicate: (Color) -> Boolean): Int {
            var n = 0
            for (y in 0 until height) for (x in 0 until width) if (predicate(this[x, y])) n++
            return n
        }

        @Composable
        @MaplibreComposable
        fun SceneLayers(scene: Scene) {
            val source = rememberCustomVectorTileSource(
                options = CustomVectorTileSourceOptions {
                    minZoom = 0
                    maxZoom = SOURCE_MAX_ZOOM.toInt()
                },
                provider = scene.provider
            )
            when (scene.layer) {
                Layer.POIS -> {
                    val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
                    CompositionLocalProvider(LocalResources provides resources) {
                        OpenHikesPoiLayers(source = source, idPrefix = "stations", palette = scene.palette)
                    }
                }
                Layer.TREES -> OpenHikesTreeLayers(source = source, palette = scene.palette)
                Layer.GROUND -> OpenHikesGroundPatternLayers(basemapSource = source, palette = scene.palette)
                Layer.ROADS, Layer.EXTRAS_ROADS -> {
                    val empty = rememberCustomVectorTileSource { byteArrayOf() }
                    val extras = scene.layer == Layer.EXTRAS_ROADS
                    OpenHikesBuiltLayers(
                        basemapSource = if (extras) empty else source,
                        extrasSource = if (extras) source else empty,
                        palette = scene.palette
                    )
                }
            }
        }
    }
}
