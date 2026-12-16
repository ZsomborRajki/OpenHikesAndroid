package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Test

class OpenHikesWaterTileComposerTest {
    private fun lineFeature(kind: String, points: List<MvtPoint>): MvtFeature = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf("kind" to MvtValue.Text(kind)),
        geometry = MvtGeometryCodec.encodeLines(listOf(points))
    )

    private fun polyFeature(kind: String, minX: Int, minY: Int, maxX: Int, maxY: Int): MvtFeature = MvtFeature(
        type = MvtGeometryType.POLYGON,
        properties = mapOf("kind" to MvtValue.Text(kind)),
        geometry = MvtGeometryCodec.encodePolygons(
            listOf(
                MvtPolygon(
                    listOf(
                        MvtPoint(minX, minY),
                        MvtPoint(maxX, minY),
                        MvtPoint(maxX, maxY),
                        MvtPoint(minX, maxY)
                    )
                )
            )
        )
    )

    @Test
    fun splitsSeasonalAndCulvertReachesWithoutErasingPerennialWaterwaysOrCrossingRiver() {
        val stream = lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(3600, 2048)))
        val crossingRiver = lineFeature("river", listOf(MvtPoint(2048, 400), MvtPoint(2048, 3600)))
        val perennialLake = polyFeature("lake", 2600, 2600, 3600, 3600)
        val seasonalLake = polyFeature("lake", 400, 400, 1200, 1200)

        val basemapBytes = MapboxVectorTile.encode(
            MapboxVectorTile(
                layers = mapOf(
                    "water" to MvtLayer(
                        name = "water",
                        features = listOf(stream, crossingRiver, perennialLake, seasonalLake)
                    )
                )
            )
        )
        val extrasBytes = MapboxVectorTile.encode(
            MapboxVectorTile(
                layers = mapOf(
                    "intermittent" to MvtLayer(
                        name = "intermittent",
                        features = listOf(
                            lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(1400, 2048))),
                            polyFeature("water", 400, 400, 1200, 1200)
                        )
                    ),
                    "culverts" to MvtLayer(
                        name = "culverts",
                        features = listOf(
                            lineFeature("stream", listOf(MvtPoint(2500, 2048), MvtPoint(2800, 2048)))
                        )
                    )
                )
            )
        )

        val composed = OpenHikesWaterTileComposer.compose(
            tileZoom = 14,
            basemapBytes = basemapBytes,
            extrasBytes = extrasBytes
        )
        val tile = MapboxVectorTile.decode(composed)

        val waterAreas = tile.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS).features
        assertThat(waterAreas).hasSize(1)
        val remainingPoly = MvtGeometryCodec.decodePolygons(waterAreas.single().geometry).single()
        assertThat(remainingPoly.outer.first().x).isAtLeast(2600)

        val dryAreas = tile.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS).features
        assertThat(dryAreas).hasSize(1)

        val lines = tile.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features
        val riverLines = lines.filter { it.string("kind") == "river" }
        assertThat(riverLines).hasSize(1)
        assertThat(riverLines.single().boolean("intermittent")).isFalse()
        assertThat(riverLines.single().boolean("culvert")).isFalse()

        val streamLines = lines.filter { it.string("kind") == "stream" }
        assertThat(streamLines.count { it.boolean("intermittent") && !it.boolean("culvert") }).isEqualTo(1)
        assertThat(streamLines.count { !it.boolean("intermittent") && it.boolean("culvert") }).isEqualTo(1)
        assertThat(streamLines.count { !it.boolean("intermittent") && !it.boolean("culvert") }).isAtLeast(1)
    }

    @Test
    fun keepsBaseWaterVisibleWhenExtrasAreMissingOrCorrupt() {
        val stream = lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(3600, 2048)))
        val lake = polyFeature("lake", 2400, 2400, 3600, 3600)
        val basemapBytes = MapboxVectorTile.encode(
            MapboxVectorTile(layers = mapOf("water" to MvtLayer(name = "water", features = listOf(stream, lake))))
        )

        for (badExtras in listOf(null, ByteArray(0), byteArrayOf(0x1A, 0xFF.toByte()))) {
            val composed = OpenHikesWaterTileComposer.compose(
                tileZoom = 14,
                basemapBytes = basemapBytes,
                extrasBytes = badExtras
            )
            val decoded = MapboxVectorTile.decode(composed)
            assertThat(decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS).features).hasSize(1)
            assertThat(decoded.layers[OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS]).isNull()
            val lines = decoded.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features
            assertThat(lines).hasSize(1)
            assertThat(lines.single().boolean("intermittent")).isFalse()
            assertThat(lines.single().boolean("culvert")).isFalse()
        }
    }

    @Test
    fun drawsTheBasemapWaterAsItIsWhenTheSeasonalCutRunsOutOfSteps() {
        val stream = lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(3600, 2048)))
        val seasonalLake = polyFeature("lake", 400, 400, 1200, 1200)
        val basemapBytes = waterTile(listOf(stream, seasonalLake))
        val extrasBytes = intermittentTile(
            listOf(
                lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(1400, 2048))),
                polyFeature("water", 400, 400, 1200, 1200)
            )
        )

        val composed = MapboxVectorTile.decode(
            OpenHikesWaterTileComposer.compose(
                tileZoom = 14,
                basemapBytes = basemapBytes,
                extrasBytes = extrasBytes,
                workBudget = 1L
            )
        )

        val areas = composed.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS).features
        assertThat(areas.single().geometry.toList()).isEqualTo(seasonalLake.geometry.toList())
        assertThat(composed.layers[OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS]).isNull()
        val line = composed.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_LINES).features.single()
        assertThat(line.geometry.toList()).isEqualTo(stream.geometry.toList())
        assertThat(line.boolean(OpenHikesWaterTileComposer.PROP_INTERMITTENT)).isFalse()
        assertThat(line.boolean(OpenHikesWaterTileComposer.PROP_CULVERT)).isFalse()
    }

    @Test
    fun boundsTheWorkOfALongShoreUnderALongSeasonalShore() {
        // A lake and a seasonal shore of 20,000 crossing vertices each: cutting one out of the
        // other is some hundreds of millions of steps, seconds on a phone.
        val lake = ringFeature("lake", vertices = 20_000, radius = 1800.0)
        val basemapBytes = waterTile(listOf(lake))
        val extrasBytes = intermittentTile(listOf(ringFeature("water", vertices = 20_000, radius = 1790.0)))

        val composed = MapboxVectorTile.decode(
            OpenHikesWaterTileComposer.compose(tileZoom = 14, basemapBytes = basemapBytes, extrasBytes = extrasBytes)
        )

        val area = composed.layers.getValue(OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS).features.single()
        assertThat(area.geometry.toList()).isEqualTo(lake.geometry.toList())
    }

    @Test
    fun neverThrowsOnTruncatedOrCorruptedTiles() {
        val basemapBytes = waterTile(
            listOf(
                lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(3600, 2048))),
                polyFeature("lake", 2400, 2400, 3600, 3600)
            )
        )
        val extrasBytes = intermittentTile(
            listOf(
                lineFeature("stream", listOf(MvtPoint(400, 2048), MvtPoint(1400, 2048))),
                polyFeature("water", 2600, 2600, 3000, 3000)
            )
        )
        val random = Random(seed = 151)
        val damaged = buildList {
            for (length in 0 until basemapBytes.size) add(basemapBytes.copyOf(length) to extrasBytes)
            for (length in 0 until extrasBytes.size) add(basemapBytes to extrasBytes.copyOf(length))
            repeat(500) {
                val basemap = basemapBytes.copyOf()
                val extras = extrasBytes.copyOf()
                basemap[random.nextInt(basemap.size)] = random.nextInt().toByte()
                extras[random.nextInt(extras.size)] = random.nextInt().toByte()
                add(basemap to extras)
            }
        }

        for ((basemap, extras) in damaged) {
            val composed = OpenHikesWaterTileComposer.compose(
                tileZoom = 14,
                basemapBytes = basemap,
                extrasBytes = extras
            )
            MapboxVectorTile.decode(composed)
        }
    }

    private fun waterTile(features: List<MvtFeature>): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(layers = mapOf("water" to MvtLayer(name = "water", features = features)))
    )

    private fun intermittentTile(features: List<MvtFeature>): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(layers = mapOf("intermittent" to MvtLayer(name = "intermittent", features = features)))
    )

    private fun ringFeature(kind: String, vertices: Int, radius: Double): MvtFeature {
        val ring = List(vertices) { i ->
            val angle = 2 * PI * i / vertices
            val r = radius + if (i % 2 == 0) WOBBLE else -WOBBLE
            MvtPoint((CENTER + r * cos(angle)).roundToInt(), (CENTER + r * sin(angle)).roundToInt())
        }
        return MvtFeature(
            type = MvtGeometryType.POLYGON,
            properties = mapOf("kind" to MvtValue.Text(kind)),
            geometry = MvtGeometryCodec.encodePolygons(listOf(MvtPolygon(ring)))
        )
    }

    private companion object {
        const val CENTER = 2048.0
        const val WOBBLE = 30.0
    }
}
