package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HikeLineSketchTest {
    @Test
    fun loopFitsItsLongerSideToTheSquareAndCentersItsShorterSide() {
        // A loop twice as tall as it is wide, closing on its start.
        val loop = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 0.0),
            GeoCoordinate(latitude = 0.0, longitude = 0.01),
            GeoCoordinate(latitude = 0.02, longitude = 0.01),
            GeoCoordinate(latitude = 0.02, longitude = 0.0),
            GeoCoordinate(latitude = 0.0, longitude = 0.0)
        )

        val sketch = requireNotNull(HikeLineSketch.fit(listOf(loop)))
        val run = sketch.runs.single()

        assertThat(run).hasSize(loop.size)
        assertThat(run.maxOf { it.y } - run.minOf { it.y }).isWithin(1e-9).of(1.0)
        assertThat(run.maxOf { it.x } - run.minOf { it.x }).isWithin(1e-6).of(0.5)
        assertThat((run.maxOf { it.x } + run.minOf { it.x }) / 2.0).isWithin(1e-9).of(0.5)
        assertThat(run.first()).isEqualTo(run.last())
        assertThat(sketch.start).isEqualTo(run.first())
    }

    @Test
    fun northIsUpInTheSquare() {
        val northbound = listOf(
            GeoCoordinate(latitude = 47.0, longitude = 12.0),
            GeoCoordinate(latitude = 47.01, longitude = 12.0)
        )

        val run = requireNotNull(HikeLineSketch.fit(listOf(northbound))).runs.single()

        assertThat(run.first().y).isWithin(1e-9).of(1.0)
        assertThat(run.last().y).isWithin(1e-9).of(0.0)
    }

    @Test
    fun outAndBackKeepsItsTurnaroundWhereBothEndsMeet() {
        // There and back along one path: the two ends coincide, so the turnaround stands off the
        // segment between them by the whole line and must never be thinned away.
        val outAndBack = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 0.0),
            GeoCoordinate(latitude = 0.005, longitude = 0.0001),
            GeoCoordinate(latitude = 0.01, longitude = 0.0),
            GeoCoordinate(latitude = 0.005, longitude = -0.0001),
            GeoCoordinate(latitude = 0.0, longitude = 0.0)
        )

        val run = requireNotNull(HikeLineSketch.fit(listOf(outAndBack))).runs.single()

        assertThat(run).hasSize(3)
        assertThat(run.first()).isEqualTo(run.last())
        assertThat(run[1].y).isWithin(1e-9).of(0.0)
        assertThat(run.first().y).isWithin(1e-9).of(1.0)
    }

    @Test
    fun everyPauseStaysCutAndBothPiecesShareOneFrame() {
        val beforePause = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 0.0),
            GeoCoordinate(latitude = 0.01, longitude = 0.0)
        )
        val afterPause = listOf(
            GeoCoordinate(latitude = 0.01, longitude = 0.01),
            GeoCoordinate(latitude = 0.0, longitude = 0.01)
        )

        val sketch = requireNotNull(HikeLineSketch.fit(listOf(beforePause, afterPause)))

        assertThat(sketch.runs).hasSize(2)
        val (first, second) = sketch.runs
        // Nothing joins the end of the first piece to the start of the second.
        assertThat(first.last()).isNotEqualTo(second.first())
        assertThat(first.map { it.x }.distinct().single()).isWithin(1e-6).of(0.0)
        assertThat(second.map { it.x }.distinct().single()).isWithin(1e-6).of(1.0)
        assertThat(sketch.start).isEqualTo(first.first())
    }

    @Test
    fun aPauseNarrowerThanTheStrokeStaysOpen() {
        val beforePause = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 0.0),
            GeoCoordinate(latitude = 0.01, longitude = 0.0)
        )
        val afterPause = listOf(
            GeoCoordinate(latitude = 0.01, longitude = 0.00001),
            GeoCoordinate(latitude = 0.02, longitude = 0.00001)
        )

        val sketch = requireNotNull(HikeLineSketch.fit(listOf(beforePause, afterPause)))

        assertThat(sketch.runs).hasSize(2)
    }

    @Test
    fun loneFixesAreNeitherDrawnNorFitted() {
        val walked = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 0.0),
            GeoCoordinate(latitude = 0.01, longitude = 0.0)
        )
        val loneFix = listOf(GeoCoordinate(latitude = 5.0, longitude = 5.0))

        val sketch = requireNotNull(HikeLineSketch.fit(listOf(loneFix, walked, loneFix)))

        val run = sketch.runs.single()
        assertThat(run).hasSize(2)
        assertThat(run.first().y).isWithin(1e-9).of(1.0)
        assertThat(run.last().y).isWithin(1e-9).of(0.0)
        assertThat(HikeLineSketch.fit(listOf(loneFix))).isNull()
        assertThat(HikeLineSketch.fit(emptyList())).isNull()
    }

    @Test
    fun aLineWithNoExtentSitsInTheMiddleOfTheSquare() {
        val still = GeoCoordinate(latitude = 47.0, longitude = 12.0)

        val run = requireNotNull(HikeLineSketch.fit(listOf(listOf(still, still)))).runs.single()

        assertThat(run).containsExactly(WalkSharePoint(0.5, 0.5), WalkSharePoint(0.5, 0.5))
    }

    @Test
    fun aLineAcrossTheAntimeridianFitsAsTheFewKilometersItCovers() {
        val acrossTheSeam = listOf(
            GeoCoordinate(latitude = 0.0, longitude = 179.995),
            GeoCoordinate(latitude = 0.01, longitude = -179.995)
        )

        val run = requireNotNull(HikeLineSketch.fit(listOf(acrossTheSeam))).runs.single()

        assertThat(run.last().x - run.first().x).isWithin(1e-6).of(1.0)
        assertThat(run.first().y - run.last().y).isWithin(1e-6).of(1.0)
    }

    @Test
    fun wigglesNarrowerThanTheStrokeAreThinnedAndSwitchbacksWiderThanItSurvive() {
        val wiggle = HikeLineSketch.TOLERANCE / 2.0
        val switchback = HikeLineSketch.TOLERANCE * 10.0
        val points = listOf(
            WalkSharePoint(0.0, 0.0),
            WalkSharePoint(0.1, wiggle),
            WalkSharePoint(0.2, -wiggle),
            WalkSharePoint(0.3, 0.0),
            WalkSharePoint(0.5, switchback),
            WalkSharePoint(0.7, 0.0),
            WalkSharePoint(1.0, 0.0)
        )

        val simplified = HikeLineSketch.simplified(points)

        assertThat(simplified).containsExactly(
            WalkSharePoint(0.0, 0.0),
            WalkSharePoint(0.3, 0.0),
            WalkSharePoint(0.5, switchback),
            WalkSharePoint(0.7, 0.0),
            WalkSharePoint(1.0, 0.0)
        ).inOrder()
    }

    @Test
    fun simplifyingKeepsShortRunsWhole() {
        val pair = listOf(WalkSharePoint(0.0, 0.0), WalkSharePoint(1.0, 1.0))

        assertThat(HikeLineSketch.simplified(pair)).isEqualTo(pair)
        assertThat(HikeLineSketch.simplified(emptyList())).isEmpty()
    }

    @Test
    fun aWholeRouteIsCutAtEveryBreakItCarriesAndNeverJoinedAcrossIt() {
        // A shared route in two pieces: the second begins at a break, a hundred meters east.
        val route = listOf(
            RouteCoordinate(latitude = 0.0, longitude = 0.0),
            RouteCoordinate(latitude = 0.01, longitude = 0.0),
            RouteCoordinate(latitude = 0.01, longitude = 0.001, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(latitude = 0.0, longitude = 0.001)
        )

        val sketch = requireNotNull(HikeLineSketch.fitRoute(route))

        assertThat(sketch.runs).hasSize(2)
        val (first, second) = sketch.runs
        assertThat(first.last()).isNotEqualTo(second.first())
        assertThat(sketch).isEqualTo(HikeLineSketch.fit(LibraryLineOutline.runs(route)))
    }

    @Test
    fun aWholeRouteAcrossTheAntimeridianFitsAsTheFewKilometersItCovers() {
        val acrossTheSeam = listOf(
            RouteCoordinate(latitude = 0.0, longitude = 179.995),
            RouteCoordinate(latitude = 0.01, longitude = -179.995)
        )

        val run = requireNotNull(HikeLineSketch.fitRoute(acrossTheSeam)).runs.single()

        assertThat(run.last().x - run.first().x).isWithin(1e-6).of(1.0)
        assertThat(run.first().y - run.last().y).isWithin(1e-6).of(1.0)
    }

    @Test
    fun aRouteWithNoLineInItHasNoSketch() {
        assertThat(HikeLineSketch.fitRoute(emptyList())).isNull()
        assertThat(HikeLineSketch.fitRoute(listOf(RouteCoordinate(latitude = 47.0, longitude = 12.0)))).isNull()
    }

    @Test
    fun aRouteStandingInOnePlaceSitsInTheMiddleAndBrokenPointsAreSkipped() {
        val standing = List(5) { RouteCoordinate(latitude = 47.0, longitude = 12.0) }
        val still = requireNotNull(HikeLineSketch.fitRoute(standing)).runs.flatten()
        assertThat(still.distinct()).containsExactly(WalkSharePoint(x = 0.5, y = 0.5))

        val broken = listOf(
            RouteCoordinate(latitude = Double.NaN, longitude = 12.0),
            RouteCoordinate(latitude = 200.0, longitude = 12.0),
            RouteCoordinate(latitude = 47.0, longitude = Double.POSITIVE_INFINITY)
        )
        assertThat(HikeLineSketch.fitRoute(broken)).isNull()

        val withBrokenPoints = listOf(
            RouteCoordinate(latitude = 47.0, longitude = 12.0),
            RouteCoordinate(latitude = Double.NaN, longitude = 12.0),
            RouteCoordinate(latitude = 47.01, longitude = 12.0),
            RouteCoordinate(latitude = 47.01, longitude = 12.01)
        )
        val points = requireNotNull(HikeLineSketch.fitRoute(withBrokenPoints)).runs.flatten()
        assertThat(points.all { it.x.isFinite() && it.y.isFinite() && it.x in 0.0..1.0 && it.y in 0.0..1.0 }).isTrue()
    }

    @Test
    fun aRouteOfTwoPointsIsOneStrokeAndAHugeOneIsDrawnFromAFewHundredAtMost() {
        val pair = listOf(RouteCoordinate(latitude = 47.0, longitude = 12.0), RouteCoordinate(47.01, 12.0))
        assertThat(requireNotNull(HikeLineSketch.fitRoute(pair)).runs.single()).hasSize(2)

        // A long trail with a pause every thousand points.
        val huge = List(200_000) { index ->
            RouteCoordinate(
                latitude = 47.0 + index * 1e-5,
                longitude = 12.0 + kotlin.math.sin(index / 50.0) * 1e-3,
                boundary = if (index > 0 && index % 1_000 == 0) RouteBoundary.PAUSED else null
            )
        }
        val sketch = requireNotNull(HikeLineSketch.fitRoute(huge))
        assertThat(sketch.runs.sumOf { it.size }).isAtMost(LibraryLineOutline.MAXIMUM_POINTS)
        assertThat(sketch.runs.size).isAtMost(LibraryLineOutline.PAUSE_BUDGET + 1)
    }
}
