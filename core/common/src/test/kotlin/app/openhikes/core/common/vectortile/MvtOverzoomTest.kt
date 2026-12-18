package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * A deeper tile drawn from its ancestor, as MapLibre overzooms.
 *
 * The south-east child of [parent] covers the parent's `2048..4096` square; in the child's frame a
 * parent point `p` lands at `2p - 4096`, and geometry is kept to the child's square plus a buffer
 * of 256, `-256..4352`.
 */
class MvtOverzoomTest {
    private val parent = TileAddress(z = 14, x = 8_692, y = 5_747)
    private val southEastChild = TileAddress(z = 15, x = 8_692 * 2 + 1, y = 5_747 * 2 + 1)

    @Test
    fun aLineInAChildsQuarterIsScaledAndMovedOntoTheChildsGrid() {
        val line = listOf(MvtPoint(2_100, 2_200), MvtPoint(3_000, 4_000))

        val feature = childFeatures(lineFeature(line)).single()

        assertThat(MvtGeometryCodec.decodeLines(feature.geometry))
            .containsExactly(listOf(MvtPoint(104, 304), MvtPoint(1_904, 3_904)))
        assertThat(feature.properties).isEqualTo(mapOf("kind" to MvtValue.Text("path")))
        assertThat(feature.id).isEqualTo(7L)
    }

    @Test
    fun aLineCrossingTheWestEdgeIsCutAtTheBuffer() {
        val line = listOf(MvtPoint(1_000, 3_000), MvtPoint(3_000, 3_000))

        val feature = childFeatures(lineFeature(line)).single()

        assertThat(MvtGeometryCodec.decodeLines(feature.geometry))
            .containsExactly(listOf(MvtPoint(-256, 1_904), MvtPoint(1_904, 1_904)))
    }

    @Test
    fun aLineCrossingACornerIsCutAtTheCorner() {
        val line = listOf(MvtPoint(1_000, 1_000), MvtPoint(3_000, 3_000))

        val feature = childFeatures(lineFeature(line)).single()

        assertThat(MvtGeometryCodec.decodeLines(feature.geometry))
            .containsExactly(listOf(MvtPoint(-256, -256), MvtPoint(1_904, 1_904)))
    }

    @Test
    fun aLineThatLeavesAndComesBackBecomesTwoParts() {
        // In the child's frame: (1000,1000) south past the edge to (1000,6000), east, and back north.
        val line =
            listOf(MvtPoint(2_548, 2_548), MvtPoint(2_548, 5_048), MvtPoint(3_048, 5_048), MvtPoint(3_048, 2_548))

        val feature = childFeatures(lineFeature(line)).single()

        assertThat(MvtGeometryCodec.decodeLines(feature.geometry)).containsExactly(
            listOf(MvtPoint(1_000, 1_000), MvtPoint(1_000, 4_352)),
            listOf(MvtPoint(2_000, 4_352), MvtPoint(2_000, 1_000))
        ).inOrder()
    }

    @Test
    fun featuresNowhereNearTheChildAreLeftOut() {
        val northWestOnly = lineFeature(listOf(MvtPoint(100, 100), MvtPoint(900, 900)))

        assertThat(childFeatures(northWestOnly)).isEmpty()
    }

    @Test
    fun aLinePassingTheChildByIsLeftOut() {
        // Its bounding box covers the child, but the line itself runs past the north-west corner.
        val diagonal = lineFeature(listOf(MvtPoint(1_000, 2_500), MvtPoint(2_500, 1_000)))

        assertThat(childFeatures(diagonal)).isEmpty()
    }

    @Test
    fun onlyThePointsNearTheChildAreKept() {
        val points = MvtFeature(
            type = MvtGeometryType.POINT,
            properties = emptyMap(),
            geometry = intArrayOf(
                MvtGeometryCodec.command(1, 2),
                zigZag(100),
                zigZag(100),
                zigZag(2_900), // a delta: the second point is (3000, 3000)
                zigZag(2_900)
            )
        )

        val feature = childFeatures(points).single()

        assertThat(decodePoints(feature.geometry)).containsExactly(MvtPoint(1_904, 1_904))
    }

    @Test
    fun aPolygonCoveringTheParentIsCutToTheChildsSquareKeepingItsWinding() {
        val square = MvtPolygon(outer = square(0, 0, 4_096, 4_096))

        val feature = childFeatures(polygonFeature(listOf(square))).single()

        val polygon = MvtGeometryCodec.decodePolygons(feature.geometry).single()
        assertThat(polygon.outer.toSet()).containsExactly(
            MvtPoint(-256, -256),
            MvtPoint(4_096, -256),
            MvtPoint(4_096, 4_096),
            MvtPoint(-256, 4_096)
        )
        assertThat(polygon.holes).isEmpty()
        assertThat(firstRingArea(feature.geometry)).isGreaterThan(0L)
    }

    @Test
    fun aHoleStraddlingTheChildsCornerIsCutAndStaysAHole() {
        // The hole runs from (3000,3000) to (6000,6000) in the child's frame: across its south-east corner.
        val land = MvtPolygon(
            outer = square(-100, -100, 5_200, 5_200),
            holes = listOf(square(3_548, 3_548, 5_048, 5_048))
        )

        val feature = childFeatures(polygonFeature(listOf(land))).single()

        val polygon = MvtGeometryCodec.decodePolygons(feature.geometry).single()
        assertThat(polygon.holes).hasSize(1)
        assertThat(polygon.holes.single().toSet()).containsExactly(
            MvtPoint(3_000, 3_000),
            MvtPoint(4_352, 3_000),
            MvtPoint(4_352, 4_352),
            MvtPoint(3_000, 4_352)
        )
        val areas = ringAreas(feature.geometry)
        assertThat(areas).hasSize(2)
        assertThat(areas[0]).isGreaterThan(0L)
        assertThat(areas[1]).isLessThan(0L)
    }

    @Test
    fun aHoleAwayFromTheChildIsDroppedAndItsExteriorKept() {
        val land = MvtPolygon(outer = square(0, 0, 4_096, 4_096), holes = listOf(square(100, 100, 500, 500)))

        val feature = childFeatures(polygonFeature(listOf(land))).single()

        assertThat(ringAreas(feature.geometry)).hasSize(1)
    }

    @Test
    fun aMultiPolygonKeepsOnlyThePartsNearTheChildAndTheirOwnHoles() {
        val far = MvtPolygon(outer = square(0, 0, 1_000, 1_000), holes = listOf(square(100, 100, 200, 200)))
        val near = MvtPolygon(outer = square(2_200, 2_200, 2_600, 2_600))

        val feature = childFeatures(polygonFeature(listOf(far, near))).single()

        val polygon = MvtGeometryCodec.decodePolygons(feature.geometry).single()
        assertThat(polygon.outer.toSet()).containsExactly(
            MvtPoint(304, 304),
            MvtPoint(1_104, 304),
            MvtPoint(1_104, 1_104),
            MvtPoint(304, 1_104)
        )
        assertThat(polygon.holes).isEmpty()
    }

    @Test
    fun aChildInsideAHoleGetsNothingDrawn() {
        val lake = MvtPolygon(outer = square(0, 0, 4_096, 4_096), holes = listOf(square(1_500, 1_500, 4_096, 4_096)))

        val feature = childFeatures(polygonFeature(listOf(lake))).single()

        // The exterior and the hole both clip to the child's square: what is filled is nothing.
        val areas = ringAreas(feature.geometry)
        assertThat(areas).hasSize(2)
        assertThat(areas[0]).isEqualTo(-areas[1])
    }

    @Test
    fun fourZoomsDownStaysWithinMapLibresSixteenBitGrid() {
        val zoom11 = TileAddress(z = 11, x = 1_086, y = 718)
        val farCorner = TileAddress(z = 15, x = zoom11.x * 16 + 15, y = zoom11.y * 16 + 15)
        val acrossTheParent = lineFeature(listOf(MvtPoint(0, 0), MvtPoint(4_096, 4_096)))
        val wholeParent = polygonFeature(listOf(MvtPolygon(outer = square(0, 0, 4_096, 4_096))))
        val bytes = MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    "roads" to MvtLayer(name = "roads", features = listOf(acrossTheParent)),
                    "land" to MvtLayer(name = "land", features = listOf(wholeParent))
                )
            )
        )

        val child = MapboxVectorTile.decode(MvtOverzoom.childOf(bytes, zoom11, farCorner))

        val road = child.layers.getValue("roads").features.single()
        assertThat(MvtGeometryCodec.decodeLines(road.geometry))
            .containsExactly(listOf(MvtPoint(-256, -256), MvtPoint(4_096, 4_096)))
        val land = child.layers.getValue("land").features.single()
        val everyPoint = MvtGeometryCodec.decodePolygons(land.geometry).single().outer
        assertThat(everyPoint.all { it.x in -256..4_352 && it.y in -256..4_352 }).isTrue()
    }

    @Test
    fun aLayersOwnExtentIsKept() {
        val bytes = MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    "roads" to
                        MvtLayer(
                            name = "roads",
                            extent = 512,
                            features = listOf(lineFeature(listOf(MvtPoint(300, 300), MvtPoint(400, 400))))
                        )
                )
            )
        )

        val layer = MapboxVectorTile.decode(MvtOverzoom.childOf(bytes, parent, southEastChild)).layers.getValue("roads")

        assertThat(layer.extent).isEqualTo(512)
        assertThat(MvtGeometryCodec.decodeLines(layer.features.single().geometry))
            .containsExactly(listOf(MvtPoint(88, 88), MvtPoint(288, 288)))
    }

    @Test
    fun emptyLayersStayAndLayersWithNothingNearAreEmptied() {
        val bytes = MapboxVectorTile.encode(
            MapboxVectorTile(
                mapOf(
                    "empty" to MvtLayer(name = "empty", features = emptyList()),
                    "roads" to
                        MvtLayer(name = "roads", features = listOf(lineFeature(listOf(MvtPoint(1, 1), MvtPoint(9, 9)))))
                )
            )
        )

        val layers = MapboxVectorTile.decode(MvtOverzoom.childOf(bytes, parent, southEastChild)).layers

        assertThat(layers.keys).containsExactly("empty", "roads")
        assertThat(layers.values.flatMap { it.features }).isEmpty()
    }

    @Test
    fun aTileThatDoesNotDecodeFailsAsATileError() {
        val garbage = byteArrayOf(0x1A, 0x7F, 0x01)

        assertThrows(MapboxVectorTileException::class.java) {
            MvtOverzoom.childOf(garbage, parent, southEastChild)
        }
    }

    @Test
    fun aTileThatIsNotAnAncestorComesBackAsItWas() {
        val bytes = tileOf(lineFeature(listOf(MvtPoint(1, 1), MvtPoint(2, 2))))
        val stranger = TileAddress(z = 15, x = 1, y = 1)

        assertThat(MvtOverzoom.childOf(bytes, parent, stranger)).isEqualTo(bytes)
    }

    private fun childFeatures(feature: MvtFeature): List<MvtFeature> =
        MapboxVectorTile.decode(MvtOverzoom.childOf(tileOf(feature), parent, southEastChild))
            .layers.getValue("roads").features

    private fun lineFeature(points: List<MvtPoint>) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf("kind" to MvtValue.Text("path")),
        geometry = MvtGeometryCodec.encodeLines(listOf(points)),
        id = 7L
    )

    private fun polygonFeature(polygons: List<MvtPolygon>) =
        MvtFeature(MvtGeometryType.POLYGON, emptyMap(), MvtGeometryCodec.encodePolygons(polygons))

    private fun tileOf(feature: MvtFeature): ByteArray = MapboxVectorTile.encode(
        MapboxVectorTile(mapOf("roads" to MvtLayer(name = "roads", features = listOf(feature))))
    )

    private fun square(minX: Int, minY: Int, maxX: Int, maxY: Int) =
        listOf(MvtPoint(minX, minY), MvtPoint(maxX, minY), MvtPoint(maxX, maxY), MvtPoint(minX, maxY))

    /** Each ring's twice-signed area, in the order the geometry holds them. */
    private fun ringAreas(geometry: IntArray): List<Long> {
        val areas = ArrayList<Long>()
        val ring = ArrayList<MvtPoint>()
        MvtGeometryCodec.walk(geometry) { command, x, y ->
            if (command == 7) {
                areas.add(MvtGeometryCodec.twiceSignedArea(ring))
                ring.clear()
            } else {
                ring.add(MvtPoint(x, y))
            }
        }
        return areas
    }

    private fun firstRingArea(geometry: IntArray): Long = ringAreas(geometry).first()

    private fun decodePoints(geometry: IntArray): List<MvtPoint> {
        val points = ArrayList<MvtPoint>()
        MvtGeometryCodec.walk(geometry) { _, x, y -> points.add(MvtPoint(x, y)) }
        return points
    }

    private fun zigZag(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
}
