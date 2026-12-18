package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A deeper tile drawn from its ancestor, as MapLibre overzooms. */
class MvtOverzoomTest {
    private val parent = TileAddress(z = 14, x = 8_692, y = 5_747)
    private val southEastChild = TileAddress(z = 15, x = 8_692 * 2 + 1, y = 5_747 * 2 + 1)

    @Test
    fun aLineInAChildsQuarterIsScaledAndMovedOntoTheChildsGrid() {
        val line = listOf(MvtPoint(2_100, 2_200), MvtPoint(3_000, 4_000))

        val child = MvtOverzoom.childOf(tileOf(lineFeature(line)), parent, southEastChild)

        val feature = MapboxVectorTile.decode(child).layers.getValue("roads").features.single()
        assertThat(MvtGeometryCodec.decodeLines(feature.geometry))
            .containsExactly(listOf(MvtPoint(104, 304), MvtPoint(1_904, 3_904)))
        assertThat(feature.properties).isEqualTo(mapOf("kind" to MvtValue.Text("path")))
        assertThat(feature.id).isEqualTo(7L)
    }

    @Test
    fun aPolygonKeepsItsRingsAndWinding() {
        val square = MvtPolygon(
            outer = listOf(MvtPoint(0, 0), MvtPoint(4_096, 0), MvtPoint(4_096, 4_096), MvtPoint(0, 4_096))
        )
        val parentTile = tileOf(
            MvtFeature(MvtGeometryType.POLYGON, emptyMap(), MvtGeometryCodec.encodePolygons(listOf(square)))
        )

        val child = MvtOverzoom.childOf(parentTile, parent, southEastChild)

        val feature = MapboxVectorTile.decode(child).layers.getValue("roads").features.single()
        val polygon = MvtGeometryCodec.decodePolygons(feature.geometry).single()
        assertThat(polygon.outer.toSet()).containsExactly(
            MvtPoint(-4_096, -4_096),
            MvtPoint(4_096, -4_096),
            MvtPoint(4_096, 4_096),
            MvtPoint(-4_096, 4_096)
        )
        assertThat(MvtGeometryCodec.twiceSignedArea(polygon.outer)).isGreaterThan(0L)
    }

    @Test
    fun featuresNowhereNearTheChildAreLeftOut() {
        val northWestOnly = lineFeature(listOf(MvtPoint(100, 100), MvtPoint(900, 900)))

        val child = MvtOverzoom.childOf(tileOf(northWestOnly), parent, southEastChild)

        assertThat(MapboxVectorTile.decode(child).layers.getValue("roads").features).isEmpty()
    }

    @Test
    fun twoZoomsDownScalesByFour() {
        val grandchild = TileAddress(z = 16, x = parent.x * 4, y = parent.y * 4)
        val line = listOf(MvtPoint(10, 20), MvtPoint(500, 600))

        val child = MvtOverzoom.childOf(tileOf(lineFeature(line)), parent, grandchild)

        val feature = MapboxVectorTile.decode(child).layers.getValue("roads").features.single()
        assertThat(MvtGeometryCodec.decodeLines(feature.geometry))
            .containsExactly(listOf(MvtPoint(40, 80), MvtPoint(2_000, 2_400)))
    }

    @Test
    fun aTileThatIsNotAnAncestorComesBackAsItWas() {
        val bytes = tileOf(lineFeature(listOf(MvtPoint(1, 1), MvtPoint(2, 2))))
        val stranger = TileAddress(z = 15, x = 1, y = 1)

        assertThat(MvtOverzoom.childOf(bytes, parent, stranger)).isEqualTo(bytes)
    }

    private fun lineFeature(points: List<MvtPoint>) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf("kind" to MvtValue.Text("path")),
        geometry = MvtGeometryCodec.encodeLines(listOf(points)),
        id = 7L
    )

    private fun tileOf(feature: MvtFeature): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(mapOf("roads" to MvtLayer(name = "roads", features = listOf(feature))))
    )
}
