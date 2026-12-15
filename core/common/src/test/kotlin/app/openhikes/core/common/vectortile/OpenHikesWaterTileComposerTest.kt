package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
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
}
