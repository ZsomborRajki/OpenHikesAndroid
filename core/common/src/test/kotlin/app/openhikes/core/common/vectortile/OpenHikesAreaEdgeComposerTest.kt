package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Test

class OpenHikesAreaEdgeComposerTest {
    private val extent = 4096

    /** Where the archive cuts an area that runs off the tile: 8 pixels of 256 outside it. */
    private val cutLow = -128
    private val cutHigh = 4224

    /** Nationalpark Berchtesgaden's size at zoom 0, as the extras carry it. */
    private val nationalParkSize = 0.018628824409063327

    /** The shared edge of two reserves, down the middle of the tile. */
    private val sharedX = 2048

    /** A tile at zoom 14 whose rows hold one coarse grid line, 4000 units apart. */
    private val tile = TileAddress(z = 14, x = 8780, y = 5722)

    private fun area(ring: List<MvtPoint>, vararg properties: Pair<String, Any>) = MvtFeature(
        type = MvtGeometryType.POLYGON,
        properties = properties.associate { (key, value) ->
            key to when (value) {
                is String -> MvtValue.Text(value)
                else -> MvtValue.DoubleNum((value as Number).toDouble())
            }
        },
        geometry = MvtGeometryCodec.encodePolygons(listOf(MvtPolygon(ring)))
    )

    private fun rectangle(left: Int, top: Int, right: Int, bottom: Int) =
        listOf(MvtPoint(left, top), MvtPoint(right, top), MvtPoint(right, bottom), MvtPoint(left, bottom))

    /** Two reserves meeting along [sharedX], each running off the tile on its other three sides. */
    private val twoReserves = listOf(
        area(
            rectangle(cutLow, cutLow, sharedX, cutHigh),
            "name" to "Nationalpark Berchtesgaden",
            "area" to nationalParkSize,
            "kind" to "protected_area"
        ),
        area(
            rectangle(sharedX, cutLow, cutHigh, cutHigh),
            "name" to "Naturschutzgebiet Kalkhochalpen",
            "name:en" to "Kalkhochalpen Nature Reserve",
            "area" to nationalParkSize / 2,
            "kind" to "protected_area"
        )
    )

    private fun layer(vararg features: MvtFeature) = MvtLayer(name = "protected_areas", features = features.toList())

    private data class Named(val label: String, val kind: String, val minZoom: Long, val points: List<MvtPoint>)

    private fun named(layer: MvtLayer?): List<Named> = layer?.features.orEmpty().map { feature ->
        Named(
            label = feature.string(OpenHikesAreaEdgeComposer.PROP_LABEL)!!,
            kind = feature.string(OpenHikesAreaEdgeComposer.PROP_CATEGORY)!!,
            minZoom = (feature.properties[OpenHikesAreaEdgeComposer.PROP_MIN_ZOOM] as MvtValue.IntNum).value,
            points = MvtGeometryCodec.decodeLines(feature.geometry).single()
        )
    }

    private fun compose(features: List<MvtFeature>, at: TileAddress = tile, language: String = "de") = named(
        OpenHikesAreaEdgeComposer.layer(layer(*features.toTypedArray()), at, extent, language)
    )

    @Test
    fun namesAnAreaFromTheZoomItCoversEnoughOfTheMap() {
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(nationalParkSize)).isEqualTo(13)
        // A large area is named from zoom 13 and no sooner, however large.
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(1.0)).isEqualTo(13)
        // A small reserve of 1,846 square pixels at zoom 14 waits for zoom 18.
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(1_846.0 / Math.pow(4.0, 14.0))).isEqualTo(18)
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(1e-12)).isNull()
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(0.0)).isNull()
        assertThat(OpenHikesAreaEdgeComposer.namedZoom(Double.NaN)).isNull()
    }

    @Test
    fun namesTwoAdjoiningReservesEachOnItsOwnSideOfTheirEdgeAndNeverAlongTheCut() {
        val names = compose(twoReserves, language = "en")

        assertThat(names.map { it.label }.toSet())
            .containsExactly("Nationalpark Berchtesgaden", "Kalkhochalpen Nature Reserve")
        // Only the shared edge is real: every piece runs along it, none along the archive's cut.
        for (name in names) {
            assertThat(name.points.all { it.x == sharedX }).isTrue()
        }
        // The archive winds an area's ring with the area on its right: down the edge for the reserve
        // to the west of it, up the edge for the one to the east, so each name stands in its own.
        val west = names.filter { it.label == "Nationalpark Berchtesgaden" }
        val east = names.filter { it.label == "Kalkhochalpen Nature Reserve" }
        assertThat(west).isNotEmpty()
        assertThat(west.all { it.points.last().y > it.points.first().y }).isTrue()
        assertThat(east.all { it.points.last().y < it.points.first().y }).isTrue()
        // Both are named at the same grid crossings: one name each side of the edge, not a stack.
        assertThat(west.filter { it.minZoom == 14L }.size).isEqualTo(east.filter { it.minZoom == 14L }.size)
        assertThat(west.filter { it.minZoom == 14L }).isNotEmpty()
        assertThat(names.map { it.kind }.toSet()).containsExactly("protected_area")
    }

    @Test
    fun writesTheNameInTheAppLanguageAndElseTheLocalOne() {
        assertThat(compose(twoReserves, language = "en").map { it.label }.toSet())
            .containsExactly("Nationalpark Berchtesgaden", "Kalkhochalpen Nature Reserve")
        assertThat(compose(twoReserves, language = "de").map { it.label }.toSet())
            .containsExactly("Nationalpark Berchtesgaden", "Naturschutzgebiet Kalkhochalpen")
    }

    @Test
    fun leavesOutUnnamedAreasAreasWithoutASizeAndZoomsBeforeThirteen() {
        val unnamed = area(rectangle(cutLow, cutLow, sharedX, cutHigh), "area" to nationalParkSize)
        val sizeless = area(rectangle(cutLow, cutLow, sharedX, cutHigh), "name" to "Ohne Grösse")
        val blank = area(rectangle(cutLow, cutLow, sharedX, cutHigh), "name" to "  ", "area" to nationalParkSize)

        assertThat(compose(listOf(unnamed, sizeless, blank))).isEmpty()
        assertThat(OpenHikesAreaEdgeComposer.layer(layer(*twoReserves.toTypedArray()), tile.copy(z = 12), extent, "de"))
            .isNull()
        assertThat(OpenHikesAreaEdgeComposer.layer(null, tile, extent, "de")).isNull()
    }

    @Test
    fun brownsAboriginalLands() {
        val lands = area(
            rectangle(cutLow, cutLow, sharedX, cutHigh),
            "name" to "Uluru",
            "area" to nationalParkSize,
            "kind" to "aboriginal_lands"
        )

        assertThat(compose(listOf(lands)).map { it.kind }.toSet()).containsExactly("aboriginal_lands")
    }

    @Test
    fun namesOneEdgeOnceAcrossTheSeamBetweenTwoTiles() {
        // A long straight edge down two tiles one above the other, as each tile's extras carry it.
        val below = tile.copy(y = tile.y + 1)
        val world = listOf(tile, below).flatMap { at ->
            compose(listOf(twoReserves.first()), at = at).filter { it.minZoom == 14L }.map { name ->
                (name.points.first().y + name.points.last().y) / 2 + at.y.toLong() * extent
            }
        }.sorted()

        assertThat(world).isNotEmpty()
        assertThat(world.zipWithNext { a, b -> b - a }.all { it >= 0.75 * 4_000 - 2 }).isTrue()
    }

    @Test
    fun namesAnEdgeAlongAGridLineOnceASpacing() {
        // A field edge running down a grid line 4,000 units across the world, back and forth over it.
        val gridX = 4_000 - (tile.x.toLong() * extent % 4_000).toInt()
        val wiggle = (0..20).map { step -> MvtPoint(if (step % 2 == 0) gridX - 8 else gridX + 8, cutLow + step * 200) }
        val ring = wiggle + listOf(MvtPoint(cutHigh, cutHigh), MvtPoint(cutHigh, cutLow))
        val reserve = area(ring.reversed(), "name" to "Grenzwald", "area" to nationalParkSize)

        val coarse = compose(listOf(reserve)).filter { it.minZoom == 14L }

        // Twenty crossings in 4,000 units, named no nearer than three quarters of the spacing apart.
        assertThat(coarse.size).isIn(1..2)
    }

    @Test
    fun addsFinerNamesForEachZoomDrawnPastTheTile() {
        val names = compose(listOf(twoReserves.first()))
        val byZoom = names.groupingBy { it.minZoom }.eachCount()

        // Each finer grid adds names between the coarser one's, a zoom apart.
        assertThat(byZoom.keys).containsAtLeast(14L, 15L, 16L, 17L)
        assertThat(byZoom.getValue(17L)).isGreaterThan(byZoom.getValue(15L))
    }

    @Test
    fun namesASmallReserveFromItsOwnZoomRoundItsWholeRing() {
        val ring = rectangle(1_000, 1_000, 2_500, 2_500)
        val reserve = area(ring, "name" to "Riemeisterfenn", "area" to 1_846.0 / Math.pow(4.0, 14.0))

        val names = compose(listOf(reserve))

        assertThat(names).isNotEmpty()
        assertThat(names.all { it.minZoom >= 18L }).isTrue()
        // Every piece follows the ring, its corners smoothed, inside the reserve.
        for (name in names) {
            assertThat(name.points.all { it.x in 1_000..2_500 && it.y in 1_000..2_500 }).isTrue()
            assertThat(length(name.points)).isGreaterThan(0.0)
        }
    }

    @Test
    fun smoothsAZigzagEdgeIntoACourseANameCanFollow() {
        // A ridge's boundary turning 90 degrees every 40 units, as field and ridge edges do.
        val zigzag = (0..40).map { step -> MvtPoint(step * 40, if (step % 2 == 0) 0 else 40) }

        val course = OpenHikesAreaEdgeComposer.smoothed(zigzag, step = 64.0)

        assertThat(course.first()).isEqualTo(zigzag.first())
        assertThat(course.last()).isEqualTo(zigzag.last())
        assertThat(course.zipWithNext().zipWithNext().maxOf { (a, b) -> turn(a.first, a.second, b.second) })
            .isLessThan(30.0)
        assertThat(course.all { it.y in 0..40 }).isTrue()
    }

    @Test
    fun cutsARingIntoTheStretchesBetweenTheArchiveCuts() {
        val cut = OpenHikesAreaEdgeComposer.Cut(min = cutLow, max = cutHigh)
        val ring = listOf(
            MvtPoint(cutLow, cutLow),
            MvtPoint(1_000, cutLow),
            MvtPoint(1_200, 2_000),
            MvtPoint(cutLow, 2_100)
        )

        val stretches = OpenHikesAreaEdgeComposer.stretches(ring, cut)

        // The sides along the cut's top and left are no edge; the one stretch between them is.
        val edge = listOf(MvtPoint(1_000, cutLow), MvtPoint(1_200, 2_000), MvtPoint(cutLow, 2_100))
        assertThat(stretches).containsExactly(edge)
        // A ring the cut leaves whole is one stretch back to its start.
        val whole = rectangle(10, 10, 20, 20)
        assertThat(OpenHikesAreaEdgeComposer.stretches(whole, cut)).containsExactly(whole + whole.first())
    }

    private fun turn(a: MvtPoint, b: MvtPoint, c: MvtPoint): Double {
        val first = Math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        val second = Math.atan2((c.y - b.y).toDouble(), (c.x - b.x).toDouble())
        val delta = Math.toDegrees(second - first)
        return abs(((delta + 540.0) % 360.0) - 180.0)
    }

    private fun length(points: List<MvtPoint>): Double =
        points.zipWithNext { a, b -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }.sum()
}
