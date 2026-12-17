package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapboxVectorTileTest {
    @Test
    fun encodeAndDecodeRoundTripsLayersPropertiesAndGeometries() {
        val line = MvtFeature(
            type = MvtGeometryType.LINE_STRING,
            properties = mapOf(
                "kind" to MvtValue.Text("stream"),
                "intermittent" to MvtValue.Bool(true),
                "rank" to MvtValue.IntNum(3L),
                "signed" to MvtValue.SintNum(-12L),
                "ratio" to MvtValue.FloatNum(1.5f),
                "precise" to MvtValue.DoubleNum(2.25)
            ),
            geometry = MvtGeometryCodec.encodeLines(
                listOf(
                    listOf(MvtPoint(100, 200), MvtPoint(500, 900)),
                    listOf(MvtPoint(1200, 1400), MvtPoint(2000, 2200), MvtPoint(2500, 2100))
                )
            ),
            id = 42L
        )
        val lakeWithIsland = MvtPolygon(
            outer = listOf(MvtPoint(1000, 1000), MvtPoint(3000, 1000), MvtPoint(3000, 3000), MvtPoint(1000, 3000)),
            holes = listOf(
                listOf(MvtPoint(1500, 1500), MvtPoint(1500, 2500), MvtPoint(2500, 2500), MvtPoint(2500, 1500))
            )
        )
        val polygonFeature = MvtFeature(
            type = MvtGeometryType.POLYGON,
            properties = mapOf("kind" to MvtValue.Text("lake")),
            geometry = MvtGeometryCodec.encodePolygons(listOf(lakeWithIsland)),
            id = 77L
        )
        val tile = MapboxVectorTile(
            layers = mapOf(
                "water" to MvtLayer(name = "water", extent = 4096, features = listOf(line, polygonFeature)),
                "ignored" to MvtLayer(name = "ignored", extent = 4096, features = emptyList())
            )
        )

        val encoded = MapboxVectorTile.encode(tile)
        val fullDecoded = MapboxVectorTile.decode(encoded)
        assertThat(fullDecoded.layers.keys).containsExactly("water", "ignored")

        val decodedLine = fullDecoded.layers.getValue("water").features[0]
        assertThat(decodedLine.id).isEqualTo(42L)
        assertThat(decodedLine.string("kind")).isEqualTo("stream")
        assertThat(decodedLine.boolean("intermittent")).isTrue()
        assertThat(decodedLine.properties["signed"]).isEqualTo(MvtValue.SintNum(-12L))
        assertThat(MvtGeometryCodec.decodeLines(decodedLine.geometry)).containsExactly(
            listOf(MvtPoint(100, 200), MvtPoint(500, 900)),
            listOf(MvtPoint(1200, 1400), MvtPoint(2000, 2200), MvtPoint(2500, 2100))
        ).inOrder()

        val decodedPoly = fullDecoded.layers.getValue("water").features[1]
        val rings = MvtGeometryCodec.decodePolygons(decodedPoly.geometry)
        assertThat(rings).hasSize(1)
        assertThat(rings[0].outer).hasSize(4)
        assertThat(rings[0].holes).hasSize(1)
        assertThat(MvtGeometryCodec.twiceSignedArea(rings[0].outer)).isGreaterThan(0L)
        assertThat(MvtGeometryCodec.twiceSignedArea(rings[0].holes[0])).isLessThan(0L)

        val filtered = MapboxVectorTile.decode(encoded, layerNames = setOf("water"), propertyKeys = setOf("kind"))
        assertThat(filtered.layers.keys).containsExactly("water")
        assertThat(filtered.layers.getValue("water").features[0].properties.keys).containsExactly("kind")
    }

    @Test
    fun projectFromParentMapsParentCoordinatesIntoTargetQuadrant() {
        val parent = TileAddress(z = 14, x = 100, y = 200)
        val childSE = TileAddress(z = 15, x = 201, y = 401)
        val projected = MvtGeometryCodec.projectFromParent(
            points = listOf(MvtPoint(2048, 2048), MvtPoint(4096, 4096)),
            parentTile = parent,
            targetTile = childSE,
            parentExtent = 4096,
            targetExtent = 4096
        )
        assertThat(projected).containsExactly(MvtPoint(0, 0), MvtPoint(4096, 4096)).inOrder()
    }

    @Test
    fun decodeRejectsMalformedVarint() {
        val bad = byteArrayOf(0x1A, 0xFF.toByte(), 0xFF.toByte())
        val error = runCatching { MapboxVectorTile.decode(bad) }.exceptionOrNull()
        assertThat(error).isInstanceOf(MapboxVectorTileException::class.java)
    }
}
