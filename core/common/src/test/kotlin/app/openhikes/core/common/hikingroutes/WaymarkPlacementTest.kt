package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.Mercator
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import com.google.common.truth.Truth.assertThat
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Test

/**
 * Where a square's signs stand at a zoom: which routes get one, how far apart along a line, never
 * crowding another sign or repeating one close by, only on the square's own ground, and along a
 * line across the antimeridian the short way round (ported from the iOS app's
 * `WaymarkPlacementTests`). Distances are read back in tile pixels at the zoom asked about.
 */
class WaymarkPlacementTest {
    private val square = WaymarkSignMeasure { WaymarkSign.SIDE }

    @Test
    fun onlyTheLongRoutesGetASignAtZoomTwelveAndEveryRouteDoesFromThirteen() {
        val drawn = DrawnRouteSquare.from(
            file(
                listOf(REGIONAL, LOCAL),
                way(listOf(0), 12.8, 12.9),
                way(listOf(1), 12.8, 12.9, latitude = 47.7)
            )
        )
        val far = networks(drawn, drawn.waymarks(12, square))
        val near = networks(drawn, drawn.waymarks(13, square))
        assertThat(far).isNotEmpty()
        assertThat(far.toSet()).containsExactly(RouteNetwork.REGIONAL)
        assertThat(near.toSet()).containsExactly(RouteNetwork.REGIONAL, RouteNetwork.LOCAL)
    }

    @Test
    fun deeperThanTheDeepestPlacementZoomTheSignsKeepThatZoomsPlaces() {
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL), way(listOf(0), 12.8, 12.9)))
        val deepest = WaymarkPlacer.DEEPEST_PLACEMENT_ZOOM
        val placed = places(drawn.waymarks(deepest, square))
        assertThat(placed.size).isGreaterThan(1)
        assertThat(places(drawn.waymarks(deepest + 2, square))).isEqualTo(placed)
        assertThat(drawn.waymarks(deepest - 1, square).size).isLessThan(placed.size)
    }

    /** Squares are let go of by their bytes, and a crowded valley's signs take half as much as its lines. */
    @Test
    fun theSignsPlacedAtEachZoomCountTowardWhatTheSquareTakesToHold() {
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL), way(listOf(0), 12.8, 12.9)))
        val lines = drawn.byteCount
        val signs = listOf(17, 18, 18, 19).map { drawn.waymarks(it, square).size }

        assertThat(signs[1]).isGreaterThan(signs[0])
        assertThat(drawn.byteCount - lines).isEqualTo(20L * (signs[0] + signs[1]))
    }

    @Test
    fun oneLinesSignsStandItsSpacingApartEvenlyFromHalfAStepIn() {
        // 0.1° of longitude is 1,165 tile pixels at zoom 14: room for three.
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL), way(listOf(0), 12.8, 12.9)))
        val west = Mercator.unitX(12.8) * scale(14)
        val length = (Mercator.unitX(12.9) - Mercator.unitX(12.8)) * scale(14)
        val positions = positions(drawn.waymarks(14, square), 14)
        assertThat(positions).hasSize((length / HikingRoutesStyle.waymarkRule(14).spacing).toInt())
        assertThat(positions).hasSize(3)
        positions.forEachIndexed { index, position ->
            assertThat(position).isWithin(0.01).of(west + (index + 0.5) * length / positions.size)
        }
    }

    @Test
    fun aLineShorterThanTheSpacingStillGetsOneSignInItsMiddle() {
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL), way(listOf(0), 12.8, 12.81)))
        val marks = drawn.waymarks(13, square)
        assertThat(marks.size).isEqualTo(1)
        assertThat(marks.x(0)).isWithin(1e-9).of((Mercator.unitX(12.8) + Mercator.unitX(12.81)) / 2)
    }

    @Test
    fun theSignsOfRoutesThatShareALineStandSideBySideAlongItTheMarginApart() {
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL, OTHER), way(listOf(0, 1), 12.8, 12.85)))
        val marks = drawn.waymarks(13, square)
        assertThat((0 until marks.size).map(marks::sign).toSet()).hasSize(2)
        val positions = positions(marks, 13)
        val apart = positions.last() - positions.first()
        assertThat(apart).isAtLeast(WaymarkSign.SIDE + HikingRoutesStyle.waymarkRule(13).margin)
        assertThat(apart).isAtMost(HikingRoutesStyle.POSITION_TOLERANCE)
    }

    @Test
    fun aWideSignIsGivenTheRoomItsWidthNeeds() {
        val wide = WaymarkSignMeasure { 40.0 }
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL, OTHER), way(listOf(0, 1), 12.8, 12.85)))
        val positions = positions(drawn.waymarks(13, wide), 13)
        assertThat(positions.last() - positions.first())
            .isAtLeast(40.0 + HikingRoutesStyle.waymarkRule(13).margin)
    }

    @Test
    fun theSameSignIsNotRepeatedWithinItsDistanceHoweverManyLinesCarryIt() {
        // Two short ways of one waymark, twenty tile pixels apart at zoom 13: nearer than the
        // same sign may stand to itself.
        val drawn = DrawnRouteSquare.from(
            file(
                listOf(LOCAL),
                way(listOf(0), 12.8, 12.81),
                way(listOf(0), 12.8, 12.81, latitude = 47.6023)
            )
        )
        assertThat(drawn.waymarks(13, square).size).isEqualTo(1)
    }

    @Test
    fun aSquarePlacesTheSignsOnItsOwnGroundAndLeavesTheRestOfALineToTheNextSquare() {
        // The square holds longitudes 12.75 to 13; the way runs out of it.
        val file = file(listOf(LOCAL), way(listOf(0), 12.9, 13.1))
        val routeSquare = RouteSquareGrid.square(RouteSquareLevel.DETAIL, 47.6, 12.9)
        val whole = DrawnRouteSquare.from(file).waymarks(14, square)
        val own = DrawnRouteSquare.from(file, routeSquare).waymarks(14, square)
        assertThat(own.size).isGreaterThan(0)
        assertThat(own.size).isLessThan(whole.size)
        val east = Mercator.unitX(routeSquare.bounds.eastLon)
        assertThat((0 until own.size).all { own.x(it) < east }).isTrue()
    }

    /**
     * Taveuni, in Fiji, is cut by the antimeridian. Its way's signs stand along the 0.2° it crosses,
     * on the world's own copy, each placed by the square at the edge of the map it stands on.
     */
    @Test
    fun aWayAcrossTheDateLineHasItsSignsAlongTheGroundItCrossesAtBothEdgesOfTheMap() {
        val file = file(listOf(LOCAL), way(listOf(0), 179.9, -179.9, latitude = -16.8))
        val marks = listOf(179.99, -179.99).flatMap { longitude ->
            val routeSquare = RouteSquareGrid.square(RouteSquareLevel.DETAIL, -16.8, longitude)
            val placed = DrawnRouteSquare.from(file, routeSquare).waymarks(14, square)
            (0 until placed.size).map(placed::x)
        }
        val reach = 0.1 / 360 + 1e-6
        assertThat(marks.all { it >= 0.0 && it < 1.0 }).isTrue()
        assertThat(marks.all { it < reach || it > 1 - reach }).isTrue()
        assertThat(marks.any { it < reach } && marks.any { it > 1 - reach }).isTrue()
    }

    @Test
    fun aSquaresSignsAtAZoomArePlacedOnceAndTheSameEveryTimeTheyAreAskedFor() {
        val drawn = DrawnRouteSquare.from(file(listOf(LOCAL, OTHER), way(listOf(0, 1), 12.8, 12.9)))
        var measured = 0
        val counting = WaymarkSignMeasure {
            measured += 1
            WaymarkSign.SIDE
        }
        val first = drawn.waymarks(13, counting)
        val again = drawn.waymarks(13, counting)
        assertThat(again).isSameInstanceAs(first)
        assertThat(measured).isEqualTo(drawn.signs.size)
        assertThat(drawn.waymarks(14, square).size).isGreaterThan(first.size)
    }

    @Test
    fun aSquareWithNoSignsPlacesNone() {
        val unsigned = RouteSquareFile.Route(4, mapOf("network" to "lwn"))
        val drawn = DrawnRouteSquare.from(file(listOf(unsigned), way(listOf(0), 12.8, 12.9)))
        assertThat(drawn.waymarks(14, square).size).isEqualTo(0)
    }

    private fun networks(drawn: DrawnRouteSquare, placed: PlacedWaymarks): List<RouteNetwork> =
        (0 until placed.size).map { drawn.signs[placed.sign(it)].network }

    private fun places(placed: PlacedWaymarks): List<Pair<Double, Double>> =
        (0 until placed.size).map { placed.x(it) to placed.y(it) }

    /** Where each sign stands along an east-west line, in tile pixels from the map's west edge. */
    private fun positions(placed: PlacedWaymarks, zoom: Int): List<Double> =
        (0 until placed.size).map { placed.x(it) * scale(zoom) }.sorted()

    private fun scale(zoom: Int): Double = 256.0 * 2.0.pow(zoom)

    private companion object {
        val REGIONAL = RouteSquareFile.Route(1, mapOf("network" to "rwn", "ref" to "412"))
        val LOCAL = RouteSquareFile.Route(2, mapOf("network" to "lwn", "osmc:symbol" to "red:white:red_bar"))
        val OTHER = RouteSquareFile.Route(3, mapOf("network" to "lwn", "osmc:symbol" to "blue:white:blue_bar"))

        /** A way due east along [latitude], between two longitudes. */
        fun way(routes: List<Int>, west: Double, east: Double, latitude: Double = 47.6) = RouteSquareFile.Line(
            network = RouteNetwork.LOCAL,
            routes = routes,
            points = listOf(west, east).map { longitude ->
                RouteSquareFile.Point((latitude * 1_000_000).roundToInt(), (longitude * 1_000_000).roundToInt())
            }
        )

        fun file(routes: List<RouteSquareFile.Route>, vararg lines: RouteSquareFile.Line) =
            RouteSquareFile(coordinateScale = 1_000_000, routes = routes, lines = lines.toList())
    }
}
