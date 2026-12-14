package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A square as the layer draws it: OpenStreetMap's short ways joined end to end where the same
 * routes run, whichever way each was drawn, each line carrying its routes' networks and signs, none
 * kept that its zooms never draw, and a line across the antimeridian taken the short way round
 * (ported from the iOS app's `DrawnRouteSquareTests`).
 */
class DrawnRouteSquareTest {
    @Test
    fun waysThatMeetEndToEndAreOneLineWhicheverWayEachWasDrawn() {
        val joined = DrawnRouteSquare.joined(listOf(listOf(b, c), listOf(a, b), listOf(d, c)))
        assertThat(joined).hasSize(1)
        assertThat(joined.single()).isAnyOf(listOf(a, b, c, d), listOf(d, c, b, a))
    }

    @Test
    fun aJunctionOfThreeKeepsGoingAlongOneWayAndStartsALineForTheThird() {
        val joined = DrawnRouteSquare.joined(listOf(listOf(a, b), listOf(b, c), listOf(b, d)))
        assertThat(joined.map { it.size }.sorted()).containsExactly(2, 3).inOrder()
    }

    @Test
    fun waysThatDoNotMeetStayApart() {
        assertThat(DrawnRouteSquare.joined(listOf(listOf(a, b), listOf(c, d)))).hasSize(2)
    }

    @Test
    fun waysThatComeBackToWhereTheyStartedAreOneClosedLine() {
        assertThat(DrawnRouteSquare.joined(listOf(listOf(a, b), listOf(c, b), listOf(c, a))))
            .containsExactly(listOf(a, b, c, a))
    }

    /** OpenStreetMap numbers ways in no walking order, so a line can grow from either of its ends. */
    @Test
    fun aChainOfWaysIsOneLineWhicheverOrderTheyComeInAndWhicheverWayEachWasDrawn() {
        val points = (0..400).map { point(47_500_000, 12_900_000 + it * 100) }
        for (lastWayFirst in listOf(false, true)) {
            for (eachWayReversed in listOf(false, true)) {
                val ways = points.zipWithNext { from, to ->
                    if (eachWayReversed) listOf(to, from) else listOf(from, to)
                }
                val joined = DrawnRouteSquare.joined(if (lastWayFirst) ways.reversed() else ways)
                assertThat(joined).containsExactly(if (eachWayReversed) points.reversed() else points)
            }
        }
    }

    @Test
    fun waysAreJoinedWhereTheSameRoutesRunAndALineEndsWhereARouteLeaves() {
        val drawn = DrawnRouteSquare.from(
            square(
                listOf(0, 1) to listOf(a, b),
                listOf(0, 1) to listOf(b, c),
                listOf(0) to listOf(c, d)
            )
        )
        assertThat(drawn.lines.map { it.size }.sorted()).containsExactly(2, 3).inOrder()
        assertThat(drawn.pointCount).isEqualTo(5)
    }

    @Test
    fun aLineCarriesEveryNetworkAmongItsRoutesAndAnUntaggedRouteCountsAsALocalOne() {
        val drawn = DrawnRouteSquare.from(square(listOf(0, 1, 2) to listOf(a, b), listOf(3) to listOf(c, d)))
        assertThat(drawn.lines.map { it.networks }.toSet()).containsExactly(
            RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.REGIONAL + RouteNetworkSet.LOCAL,
            RouteNetworkSet.LOCAL
        )
    }

    @Test
    fun aLineCarriesEachDifferentSignAmongItsRoutesOnceTheMostImportantNetworksFirst() {
        val drawn = DrawnRouteSquare.from(square(listOf(0, 1, 2, 3) to listOf(a, b)))
        val signs = drawn.lines.single().signs.map { drawn.signs[it] }
        assertThat(signs.map { it.network })
            .containsExactly(RouteNetwork.INTERNATIONAL, RouteNetwork.REGIONAL, RouteNetwork.LOCAL)
            .inOrder()
        assertThat(signs.first().reference).isEqualTo("E4")
        assertThat(drawn.signs).hasSize(3)
    }

    /**
     * Seven long routes' signs and six local ones', two of them met twice, named by the lines in an
     * order of their own: the long half is ordered by network, a tie by when its sign was first met,
     * and each half is cut to five apart from the other.
     */
    @Test
    fun aLineShowsFiveLongRoutesSignsThenFiveLocalOnesEachHalfCutApartFromTheOther() {
        val references = listOf(
            "lwn" to "L1", "rwn" to "R1", null to "L2", "iwn" to "E1", "nwn" to "N1", "lwn" to "L3",
            "rwn" to "R2", "rwn" to "R1", "lwn" to "L4", "nwn" to "N2", "lwn" to "L5", "iwn" to "E2",
            "lwn" to "L6", "rwn" to "R3", "lwn" to "L1"
        )
        val file = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = references.mapIndexed { index, (network, ref) ->
                RouteSquareFile.Route(
                    index.toLong(),
                    buildMap {
                        put("ref", ref)
                        network?.let { put("network", it) }
                    }
                )
            },
            lines = listOf(
                RouteSquareFile.Line(RouteNetwork.INTERNATIONAL, references.indices.reversed().toList(), listOf(a, b)),
                RouteSquareFile.Line(RouteNetwork.REGIONAL, listOf(12, 10, 8, 7, 5, 2, 1, 0, 14), listOf(c, d))
            )
        )
        val drawn = DrawnRouteSquare.from(file)
        assertThat(drawn.signs).hasSize(13)
        val shown = drawn.lines.map { line -> line.signs.map { drawn.signs[it].reference } }
        assertThat(shown).contains(listOf("E1", "E2", "N1", "N2", "R1", "L1", "L2", "L3", "L4", "L5"))
        assertThat(shown).contains(listOf("R1", "L1", "L2", "L3", "L4", "L5"))
    }

    @Test
    fun aSquareKeepsNoLineItsZoomsNeverStrokeLocalRoutesFromACountrysView() {
        val file = square(listOf(2) to listOf(a, b), listOf(1) to listOf(c, d))
        val region = RouteSquareGrid.square(RouteSquareLevel.REGION, latitude = 47.5, longitude = 12.9)
        val area = RouteSquareGrid.square(RouteSquareLevel.AREA, latitude = 47.5, longitude = 12.9)
        assertThat(
            DrawnRouteSquare.from(file, region).lines.map {
                it.networks
            }
        ).containsExactly(RouteNetworkSet.REGIONAL)
        assertThat(DrawnRouteSquare.from(file, area).lines).hasSize(2)
    }

    @Test
    fun aJoinedLinesBoundsHoldEveryPointOfIt() {
        val line = DrawnRouteSquare.from(square(listOf(1) to listOf(a, b), listOf(1) to listOf(b, c))).lines.single()
        assertThat(line.size).isEqualTo(3)
        assertThat(line.south).isEqualTo(47.5)
        assertThat(line.north).isEqualTo(47.502)
        assertThat(line.west).isEqualTo(12.9)
        assertThat(line.east).isEqualTo(12.902)
    }

    /**
     * Taveuni, in Fiji, is cut by the antimeridian. A way across it goes on past the map's edge
     * rather than back across the whole map, so its bounds are those of the ground it crosses.
     */
    @Test
    fun aLineAcrossTheDateLineTakesTheShortWayRoundWhicheverWayItCrosses() {
        val cases = listOf(
            listOf(179.9, -179.9) to listOf(179.9, 180.1),
            listOf(-179.9, 179.9) to listOf(-179.9, -180.1),
            listOf(179.9, -179.9, 179.8) to listOf(179.9, 180.1, 179.8)
        )
        for ((crossing, expected) in cases) {
            val file = RouteSquareFile(
                coordinateScale = 1_000_000,
                routes = listOf(RouteSquareFile.Route(1, mapOf("network" to "nwn"))),
                lines = listOf(
                    RouteSquareFile.Line(
                        RouteNetwork.NATIONAL,
                        listOf(0),
                        crossing.map { point(-16_800_000, Math.round(it * 1_000_000).toInt()) }
                    )
                )
            )
            val line = DrawnRouteSquare.from(file).lines.single()
            assertThat(line.longitudes.toList()).containsExactlyElementsIn(expected).inOrder()
            assertThat(line.east - line.west).isWithin(1e-6).of(expected.max() - expected.min())
        }
    }

    @Test
    fun aRouteNumberTooLongToDrawWholeLeavesItsLineWithoutASign() {
        val file = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(RouteSquareFile.Route(1, mapOf("ref" to "Zuweg Rheinsteig 12", "network" to "rwn"))),
            lines = listOf(RouteSquareFile.Line(RouteNetwork.REGIONAL, listOf(0), listOf(a, b)))
        )
        val drawn = DrawnRouteSquare.from(file)
        assertThat(drawn.lines.single().signs).isEmpty()
        assertThat(drawn.lines.single().networks).isEqualTo(RouteNetworkSet.REGIONAL)
    }

    private companion object {
        fun point(latitude: Int, longitude: Int) = RouteSquareFile.Point(latitude, longitude)

        val a = point(47_500_000, 12_900_000)
        val b = point(47_501_000, 12_901_000)
        val c = point(47_502_000, 12_902_000)
        val d = point(47_503_000, 12_903_000)

        /** A file of four routes (international, regional, local and untagged) and [lines], each along the routes it names. */
        fun square(vararg lines: Pair<List<Int>, List<RouteSquareFile.Point>>) = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(
                RouteSquareFile.Route(1, mapOf("network" to "iwn", "ref" to "E4")),
                RouteSquareFile.Route(2, mapOf("network" to "rwn", "ref" to "412")),
                RouteSquareFile.Route(3, mapOf("network" to "lwn", "ref" to "443")),
                RouteSquareFile.Route(4, mapOf("ref" to "443"))
            ),
            lines = lines.map { (routes, points) -> RouteSquareFile.Line(RouteNetwork.INTERNATIONAL, routes, points) }
        )
    }
}
