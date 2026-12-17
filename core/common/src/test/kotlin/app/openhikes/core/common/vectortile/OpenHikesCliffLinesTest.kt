package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesCliffLinesTest {
    private val eastward = listOf(MvtPoint(100, 2000), MvtPoint(2000, 2000), MvtPoint(3900, 2100))
    private val westward = eastward.reversed()

    private fun line(points: List<MvtPoint>, type: MvtGeometryType = MvtGeometryType.LINE_STRING, vararg properties: Pair<String, MvtValue>) =
        MvtFeature(type = type, properties = properties.toMap(), geometry = MvtGeometryCodec.encodeLines(listOf(points)))

    private fun kind(value: String) = "kind" to MvtValue.Text(value)

    private fun tile(vararg layers: Pair<String, List<MvtFeature>>): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(layers.associate { (name, features) -> name to MvtLayer(name = name, features = features) })
    )

    private fun layer(bytes: ByteArray?, name: String): List<MvtFeature> {
        if (bytes == null || bytes.isEmpty()) return emptyList()
        return MapboxVectorTile.decode(bytes).layers[name]?.features.orEmpty()
    }

    private fun cliffs(bytes: ByteArray?) = layer(bytes, OpenHikesCliffLines.OUTPUT_CLIFFS)

    private fun MvtFeature.points(): List<List<MvtPoint>> = MvtGeometryCodec.decodeLines(geometry)

    private fun MvtFeature.minZoom(): Long = (properties[OpenHikesCliffLines.PROP_MIN_ZOOM] as MvtValue.IntNum).value

    @Test
    fun keepsEachExtrasDropInTheDirectionItWasMappedWithItsKindAndZoom() {
        val extras = tile(
            "cliffs" to listOf(
                line(eastward, properties = arrayOf(kind("cliff"))),
                line(westward, properties = arrayOf(kind("cliff"))),
                line(eastward, properties = arrayOf(kind("embankment"))),
                line(eastward)
            )
        )

        val drawn = cliffs(OpenHikesPathTileComposer.composeFromExtras(extras))

        // The lower ground is on the right of the way's direction: turning a line would turn its teeth.
        assertThat(drawn.map { it.points().single() }).containsExactly(eastward, westward, eastward, eastward).inOrder()
        assertThat(drawn.map { it.string("kind") }).containsExactly("cliff", "cliff", "embankment", "cliff").inOrder()
        assertThat(drawn.map { it.boolean("oriented") }).containsExactly(true, true, true, true)
        assertThat(drawn.map { it.minZoom() }).containsExactly(13L, 13L, 15L, 13L).inOrder()
    }

    @Test
    fun drawsTheBasemapCliffsPlainOnlyWhereTheExtrasDidNotArrive() {
        val basemap = tile(
            "earth" to listOf(
                line(eastward, properties = arrayOf(kind("cliff"), "min_zoom" to MvtValue.IntNum(12))),
                line(westward, properties = arrayOf(kind("cliff"), "min_zoom" to MvtValue.IntNum(14))),
                line(eastward, properties = arrayOf(kind("earth"))),
                MvtFeature(
                    type = MvtGeometryType.POLYGON,
                    properties = mapOf(kind("cliff")),
                    geometry = MvtGeometryCodec.encodeLines(listOf(eastward))
                )
            )
        )

        assertThat(OpenHikesPathTileComposer.composeFromExtras(null)).isNull()
        val drawn = cliffs(OpenHikesPathTileComposer.composeFromBasemap(basemap))

        assertThat(drawn.map { it.points().single() }).containsExactly(eastward, westward).inOrder()
        // Nothing says which side a basemap cliff falls away on: no teeth, never a guess.
        assertThat(drawn.map { it.boolean("oriented") }).containsExactly(false, false)
        assertThat(drawn.map { it.string("kind") }).containsExactly("cliff", "cliff")
        assertThat(drawn.map { it.minZoom() }).containsExactly(13L, 14L).inOrder()
    }

    @Test
    fun anExtrasTileWithoutCliffsLeavesNoneForTheBasemapToDrawUnderIt() {
        val extras = tile("paths" to listOf(line(eastward, properties = arrayOf(kind("footway")))))

        val composed = OpenHikesPathTileComposer.composeFromExtras(extras)

        assertThat(composed).isNotNull()
        assertThat(cliffs(composed)).isEmpty()
        assertThat(layer(composed, OpenHikesPathTileComposer.OUTPUT_PATHS)).hasSize(1)
    }

    @Test
    fun aDropKeepsItsDirectionInBothTilesItIsCutInto() {
        // A cliff running east across the line between two zoom-15 tiles, from their zoom-14 parent.
        val acrossTiles = listOf(MvtPoint(1000, 1000), MvtPoint(2048, 1000), MvtPoint(3000, 1100))
        val extras = tile(
            "cliffs" to listOf(
                line(acrossTiles, properties = arrayOf(kind("cliff"))),
                line(acrossTiles.reversed(), properties = arrayOf(kind("cliff")))
            )
        )
        val parent = TileAddress(z = 14, x = 10, y = 10)

        for (target in listOf(TileAddress(z = 15, x = 20, y = 20), TileAddress(z = 15, x = 21, y = 20))) {
            val drawn = cliffs(OpenHikesPathTileComposer.composeFromExtras(extras, parent, target))
            val (east, west) = drawn.map { it.points().single() }
            assertThat(east.first().x).isLessThan(east.last().x)
            assertThat(west.first().x).isGreaterThan(west.last().x)
            assertThat(west).isEqualTo(east.reversed())
        }
    }

    @Test
    fun readsAnEmbankmentByItsNameAndAnyOtherDropAsACliff() {
        assertThat(OpenHikesCliffKind.of("embankment")).isEqualTo(OpenHikesCliffKind.EMBANKMENT)
        assertThat(OpenHikesCliffKind.of("cliff")).isEqualTo(OpenHikesCliffKind.CLIFF)
        assertThat(OpenHikesCliffKind.of(null)).isEqualTo(OpenHikesCliffKind.CLIFF)
        assertThat(OpenHikesCliffKind.EMBANKMENT.firstZoom).isGreaterThan(OpenHikesCliffKind.CLIFF.firstZoom)
    }
}
