package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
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
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.common.vectortile.OpenHikesIconTurn
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sinh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.resource.MapResourceLoadRequest
import org.maplibre.compose.resource.MapResourceProvider
import org.maplibre.compose.resource.MapResourceRequest
import org.maplibre.compose.sources.CustomVectorTileSourceOptions
import org.maplibre.compose.sources.rememberCustomGeometrySource
import org.maplibre.compose.sources.rememberCustomVectorTileSource
import org.maplibre.compose.util.ExperimentalMaplibreComposeApi
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

/**
 * Fixed z15 samples from planet-20261201 and extras-20261201-11 (© OpenStreetMap contributors).
 * The native renderer loads the bundled sprite, composes each point from the archive tags,
 * selects its palette and applies the camera zoom and collision rules. No network or tile cache.
 */
@RunWith(AndroidJUnit4::class)
class OpenHikesPointRenderInstrumentedTest {
    @Test
    fun waterKeepsItsHollowDropAndToiletsKeepTheirTwoFigures() {
        for (kind in listOf("drinking_water", "toilets")) {
            val point = Sample(17009, 11667, 1865, 2903, kind)
            capture(point, zoom = 17.0) { image, dark ->
                // Both icons have blue ink. The droplet is open where the two figures stand.
                val x = image.width / 2
                val y = image.height / 2
                val ink = image.count { color, _ -> color.blue - color.green > 0.1f }
                assertWithMessage("$kind visible dark=$dark").that(ink).isGreaterThan(60)
                val inside = (x - 6 until x + 6).sumOf { column ->
                    (y - 2 until y + 2).count { row ->
                        val color = image[column, row]
                        color.blue - color.green > 0.1f
                    }
                }
                val center = assertWithMessage("$kind shape dark=$dark").that(inside)
                if (kind == "drinking_water") center.isEqualTo(0) else center.isGreaterThan(12)
            }
        }
    }

    @Test
    fun aLiftTerminalGetsASmallSquareWhileARailwayStationKeepsItsTrain() {
        for (detail in listOf("aerialway", "railway")) {
            val station = Sample(17008, 11665, 1024, 1024, "station", detail = detail)
            capture(station, zoom = 16.5) { image, dark ->
                val middle = image.width / 2
                fun Color.isBlue() = blue - red > 0.3f
                val outside = (0 until image.width).any { x ->
                    abs(x - middle) >= 8 && (0 until image.height).any { y -> image[x, y].isBlue() }
                }
                if (detail == "aerialway") {
                    assertWithMessage("lift terminal dark=$dark").that(image[middle, middle].isBlue()).isTrue()
                    assertWithMessage("small square dark=$dark").that(outside).isFalse()
                } else {
                    assertWithMessage("full train icon dark=$dark").that(outside).isTrue()
                }
            }
        }
    }

    @Test
    fun viennaMemorialAppearsAtTheSameScaleAsCartoZoom17() {
        val memorial = Sample(17874, 11362, 1672, 1936, "memorial", minZoom = 17)
        checkInk(memorial, zoom = 15.5, visible = false)
        checkInk(memorial, zoom = 16.5, visible = true)
    }

    @Test
    fun innsbruckBusStopIsVisibleBeforeTheArchiveRankOf18() {
        val stop = Sample(17421, 11489, 2502, 1096, "bus_stop", minZoom = 18, name = "Polizeidirektion")
        capture(stop, zoom = 16.0) { image, dark ->
            val bus = image.count { color, y -> y < image.height / 2 + 20 && color.blue - color.red > 0.2f }
            val name = image.count { color, y -> y > image.height / 2 + 20 && color.blue - color.red > 0.2f }
            assertWithMessage("bus icon dark=$dark").that(bus).isGreaterThan(60)
            assertWithMessage("stop name dark=$dark").that(name).isGreaterThan(20)
        }
    }

    @Test
    fun innsbruckBakeryAppearsInBothPalettes() {
        capture(bakery, zoom = 17.5) { image, dark ->
            val ink = image.count { color, y -> y < image.height / 2 + 20 && color.red > color.green + 0.1f }
            val letters = image.count { color, y ->
                y > image.height / 2 + 20 && color.red > color.green + 0.1f && color.blue > color.green + 0.1f
            }
            assertWithMessage("bakery icon dark=$dark").that(ink).isGreaterThan(20)
            assertWithMessage("bakery name dark=$dark").that(letters).isGreaterThan(20)
        }
    }

    @Test
    fun aRouteSignKeepsItsPlaceOverTheBakery() {
        capture(bakery, zoom = 17.5, sign = bakery.center) { image, dark ->
            val blue = image.count { color, _ -> color.blue > color.red + 0.3f }
            val pink = image.count { color, y -> y < image.height / 2 + 20 && color.red > color.green + 0.1f }
            assertWithMessage("route sign dark=$dark").that(blue).isGreaterThan(20)
            assertWithMessage("colliding bakery icon dark=$dark").that(pink).isEqualTo(0)
        }
    }

    @Test
    fun theShopNameMovesAboveItsIconWhenASignNeedsTheSpaceBelow() {
        // At z17 and 2x each source unit is one pixel. Put the sign across the first line of text.
        capture(bakery, zoom = 17.0, sign = bakery.positionAt(bakery.y + 38)) { image, dark ->
            val middle = image.height / 2
            val sign = image.count { color, y -> y > middle + 20 && color.blue > color.red + 0.3f }
            val name = image.count { color, y -> y < middle - 20 && color.red > color.green + 0.1f }
            assertWithMessage("sign below dark=$dark").that(sign).isGreaterThan(20)
            assertWithMessage("name above dark=$dark").that(name).isGreaterThan(20)
        }
    }

    @Test
    fun theShopInChamonixStartsAsADotAndGainsItsFullMarkAndName() {
        val shop = Sample(17009, 11667, 1690, 2628, "sports", minZoom = 16, name = "Snowleader")
        capture(shop, zoom = 16.5) { image, dark ->
            val dot = image.count { color, _ -> color.red > color.green + 0.1f }
            assertWithMessage("shop dot dark=$dark").that(dot).isGreaterThan(15)
            assertWithMessage("still a dot dark=$dark").that(dot).isLessThan(80)
        }
        capture(shop, zoom = 17.5) { image, dark ->
            val mark = image.count { color, y -> y < image.height / 2 + 20 && color.red > color.green + 0.1f }
            val text = image.count { color, y -> y > image.height / 2 + 20 && color.red > color.green + 0.1f }
            assertWithMessage("sports symbol dark=$dark").that(mark).isGreaterThan(80)
            assertWithMessage("shop name dark=$dark").that(text).isGreaterThan(20)
        }
    }

    @Test
    fun theChamonixBankNameCannotDisplaceTheInformationOfficeFromTheExtras() {
        val bank = Sample(17009, 11667, 1943, 2713, "bank", minZoom = 16, name = "Crédit Agricole")
        val office = Sample(
            17009,
            11667,
            1879,
            2725,
            "information",
            detail = "office",
            name = "Club Alpin Français de Chamonix",
            nearby = bank
        )
        // At z17 and 2x, one source coordinate is one pixel. Check the two symbols separately.
        capture(office, zoom = 17.0) { image, dark ->
            for (point in listOf(office, bank)) {
                val x = image.width / 2 + point.x - office.x
                val y = image.height / 2 + point.y - office.y
                var ink = 0
                for (column in x - 13..x + 13) {
                    for (row in y - 13..y + 13) {
                        val color = image[column, row]
                        if (color.red - color.blue > 0.2f) ink++
                    }
                }
                assertWithMessage("${point.kind} dark=$dark").that(ink).isGreaterThan(30)
            }
        }
    }

    @Test
    fun trailSignsAppearAtWalkingZoomsBeforeCartoShowsThem() {
        // A guidepost and a map from Carto 17, a notice board and a bin from Carto 18.
        for ((sign, first) in listOf(
            Sample(17421, 11489, 1024, 1024, "information", detail = "guidepost") to 16,
            Sample(17421, 11489, 1024, 1024, "information", detail = "map") to 16,
            Sample(17421, 11489, 1024, 1024, "information", detail = "board") to 17,
            Sample(17421, 11489, 1024, 1024, "waste_basket", minZoom = 17) to 17
        )) {
            for (zoom in 15..18) {
                capture(sign, zoom = zoom + 0.5) { image, dark ->
                    val ink = assertWithMessage("${sign.detail ?: sign.kind} z$zoom.5 dark=$dark")
                        .that(image.grayInkInTheMiddle(dark))
                    if (zoom < first) ink.isEqualTo(0) else ink.isGreaterThan(20)
                }
            }
        }
    }

    @Test
    fun anEarlyGuidepostLeavesTheStopItsName() {
        val stop = Sample(17421, 11489, 2502, 1096, "bus_stop", minZoom = 18, name = "Polizeidirektion")
        // At z16 and 2x each source unit is half a pixel: 36 pixels below the stop is its name.
        val sign = Sample(17421, 11489, 2502, 1168, "information", detail = "guidepost", nearby = stop)
        capture(sign, zoom = 16.0) { image, dark ->
            val name = image.count { color, y -> y > image.height / 2 - 14 && color.blue - color.red > 0.2f }
            assertWithMessage("stop name dark=$dark").that(name).isGreaterThan(20)
            assertWithMessage("guidepost over the name dark=$dark").that(image.grayInkInTheMiddle(dark)).isLessThan(20)
        }
    }

    /** The pixels of a gray sign, whose ink stands out from the ground, where the sample's icon goes. */
    private fun PixelMap.grayInkInTheMiddle(dark: Boolean): Int {
        val middle = width / 2 - 14..width / 2 + 14
        return middle.sumOf { x ->
            middle.count { y ->
                val color = this[x, y]
                val isInk = if (dark) color.red > 0.35f else color.red < 0.65f
                isInk && abs(color.red - color.blue) < 0.08f
            }
        }
    }

    private fun checkInk(sample: Sample, zoom: Double, visible: Boolean) = capture(sample, zoom) { image, dark ->
        val ink = image.count { color, _ ->
            abs(color.red - color.green) > 0.1f || abs(color.blue - color.green) > 0.1f
        }
        val assertion = assertWithMessage("${sample.kind} z$zoom dark=$dark").that(ink)
        if (visible) assertion.isGreaterThan(20) else assertion.isEqualTo(0)
    }

    @OptIn(ExperimentalMaplibreComposeApi::class)
    private fun capture(sample: Sample, zoom: Double, sign: Position? = null, check: (PixelMap, Boolean) -> Unit) =
        runBlocking(Dispatchers.Main) {
            val runtime = createMapRuntime { resourceProvider = LocalSymbols() }
            try {
                for (dark in listOf(false, true)) {
                    val ground = if (dark) Color.Black else Color.White
                    val snapshotter = runtime.createSnapshotter(OpenHikesGlyphs.baseStyle) {
                        BackgroundLayer(id = "ground", color = const(ground))
                        val source = rememberCustomVectorTileSource(
                            options = CustomVectorTileSourceOptions { maxZoom = SOURCE_ZOOM },
                            provider = { sample.tile() }
                        )
                        val palette = if (dark) OpenHikesDarkPalette else OpenHikesCartoLightPalette
                        OpenHikesCatalogIcons(source, dark, OpenHikesIconTurn.EARLY)
                        OpenHikesCatalogIcons(source, dark, OpenHikesIconTurn.LOW)
                        OpenHikesDetailLabelLayers(source, palette)
                        OpenHikesCatalogIcons(source, dark)
                        if (sign != null) {
                            // Stand in for a sign with a blue sprite so its ink is unambiguous. The
                            // real sign layers and their own source still compete with the bakery.
                            val signs = rememberCustomGeometrySource {
                                val properties = buildJsonObject {
                                    put(HikingRoutesRenderPlan.SIGN_PROPERTY, JsonPrimitive("carto-amenity-parking"))
                                }
                                FeatureCollection(listOf(Feature(Point(sign), properties)))
                            }
                            HikingRouteSignLayers(signs)
                        }
                        val raw = rememberCustomVectorTileSource(
                            options = CustomVectorTileSourceOptions { maxZoom = SOURCE_ZOOM },
                            provider = { sample.encode() }
                        )
                        OpenHikesPoiLayers(raw, "fixture", palette)
                    }
                    val image = try {
                        snapshotter.capture(DpSize(96.dp, 96.dp)) {
                            cameraPosition = CameraPosition(center = sample.center, zoom = zoom)
                            density = Density(2f)
                        }.toPixelMap()
                    } finally {
                        snapshotter.close()
                    }
                    check(image, dark)
                }
            } finally {
                runtime.close()
            }
        }

    // This fixture is the injection site for the native renderer’s background resource workers.
    @Suppress("InjectDispatcher")
    private class LocalSymbols : MapResourceProvider {
        private val sprites = OpenHikesPointSprites(Dispatchers.IO)
        private val glyphs = OpenHikesGlyphResourceProvider(AndroidGlyphRasterizer(), Dispatchers.Default)

        override fun accepts(request: MapResourceRequest) = true

        override suspend fun load(request: MapResourceLoadRequest): MapResourceLoad =
            if (OpenHikesGlyphs.accepts(request.url)) glyphs.load(request) else sprites.load(request)
    }

    private fun PixelMap.count(matches: (Color, Int) -> Boolean): Int {
        var count = 0
        for (x in 0 until width) {
            for (y in 0 until height) {
                if (matches(this[x, y], y)) count++
            }
        }
        return count
    }

    private class Sample(
        private val tileX: Int,
        private val tileY: Int,
        val x: Int,
        val y: Int,
        val kind: String,
        val minZoom: Int? = null,
        val detail: String? = null,
        val name: String? = null,
        val nearby: Sample? = null
    ) {
        val center = positionAt(y)

        fun positionAt(row: Int) = Position(
            longitude = (tileX + x / EXTENT) / WORLD * 360.0 - 180.0,
            latitude = Math.toDegrees(atan(sinh(PI * (1 - 2 * (tileY + row / EXTENT) / WORLD))))
        )

        private fun point(): MvtFeature {
            val tags = buildMap {
                put("kind", MvtValue.Text(kind))
                name?.let { put("name", MvtValue.Text(it)) }
                detail?.let { put("kind_detail", MvtValue.Text(it)) }
                minZoom?.let { put("min_zoom", MvtValue.IntNum(it.toLong())) }
            }
            return MvtFeature(MvtGeometryType.POINT, tags, intArrayOf(9, x shl 1, y shl 1))
        }

        fun encode(): ByteArray {
            val layer = MvtLayer("pois", features = listOf(point()))
            return MapboxVectorTile.encode(MapboxVectorTile(mapOf("pois" to layer)))
        }

        fun tile(): ByteArray = OpenHikesLabelTileComposer.compose(
            basemapBytes = if (detail == null) encode() else nearby?.encode() ?: byteArrayOf(),
            extrasBytes = if (detail == null) null else encode(),
            language = "en",
            heightText = { "" }
        )
    }

    private companion object {
        val bakery = Sample(17421, 11489, 2254, 1402, "bakery", minZoom = 17, name = "Baguette")
        const val SOURCE_ZOOM = 15
        const val WORLD = 1 shl SOURCE_ZOOM
        const val EXTENT = 4096.0
    }
}
