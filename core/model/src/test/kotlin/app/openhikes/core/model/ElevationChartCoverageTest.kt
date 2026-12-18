package app.openhikes.core.model

import app.openhikes.core.model.ElevationChartCoverage.Band
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ElevationChartCoverageTest {
    @Test
    fun walkOverTheFirstStretchIsHikedThenLeftOut() {
        val bands = ElevationChartCoverage(listOf(0.0..620.0)).bands(totalMeters = 1_000.0)

        assertThat(bands).containsExactly(hiked(0.0, 0.62), leftOut(0.62, 1.0)).inOrder()
    }

    @Test
    fun gapsBeforeBetweenAndAfterStretchesAreLeftOut() {
        val bands = ElevationChartCoverage(listOf(100.0..400.0, 600.0..800.0)).bands(totalMeters = 1_000.0)

        assertThat(bands).containsExactly(
            leftOut(0.0, 0.1),
            hiked(0.1, 0.4),
            leftOut(0.4, 0.6),
            hiked(0.6, 0.8),
            leftOut(0.8, 1.0)
        ).inOrder()
    }

    @Test
    fun wholeTrailIsOneHikedBand() {
        assertThat(ElevationChartCoverage(listOf(0.0..1_000.0)).bands(1_000.0)).containsExactly(hiked(0.0, 1.0))
    }

    @Test
    fun noStretchesLeaveTheWholeGraphOut() {
        assertThat(ElevationChartCoverage(emptyList()).bands(1_000.0)).containsExactly(leftOut(0.0, 1.0))
    }

    @Test
    fun unorderedOverlappingAndOverlongRangesAreHeldToTheGraph() {
        val bands = ElevationChartCoverage(listOf(500.0..1_200.0, 0.0..300.0, 200.0..400.0)).bands(1_000.0)

        assertThat(bands).containsExactly(
            hiked(0.0, 0.4),
            leftOut(0.4, 0.5),
            hiked(0.5, 1.0)
        ).inOrder()
    }

    @Test
    fun stretchesThatMeetAreOneBand() {
        assertThat(ElevationChartCoverage(listOf(0.0..250.0, 250.0..500.0)).bands(1_000.0))
            .containsExactly(hiked(0.0, 0.5), leftOut(0.5, 1.0))
            .inOrder()
    }

    @Test
    fun aRangeWithNoWidthIsDropped() {
        assertThat(ElevationChartCoverage(listOf(300.0..300.0)).bands(1_000.0)).containsExactly(leftOut(0.0, 1.0))
    }

    @Test
    fun aGraphWithNoLengthHasNoBands() {
        assertThat(ElevationChartCoverage(listOf(0.0..100.0)).bands(0.0)).isEmpty()
        assertThat(ElevationChartCoverage(listOf(0.0..100.0)).bands(Double.NaN)).isEmpty()
    }

    @Test
    fun coversTellsAHikedPointFromOneLeftOut() {
        val coverage = ElevationChartCoverage(listOf(100.0..400.0, 700.0..900.0))

        assertThat(coverage.covers(250.0)).isTrue()
        assertThat(coverage.covers(700.0)).isTrue()
        assertThat(coverage.covers(500.0)).isFalse()
        assertThat(coverage.covers(950.0)).isFalse()
        assertThat(ElevationChartCoverage(emptyList()).covers(0.0)).isFalse()
    }

    @Test
    fun aWalkAlongAnotherLineCoversNothingOnThisOne() {
        val walk = HikeWalk(
            id = "w",
            hikeId = HikeId("h"),
            startedAtEpochMillis = 0L,
            endedAtEpochMillis = 1L,
            distanceMeters = 500.0,
            durationSeconds = 600.0,
            coveredIntervals = listOf(0.0, 500.0),
            furthestDistanceMeters = 500.0,
            routeDistanceMeters = 1_000.0,
            routeRevision = "walked-line"
        )

        assertThat(ElevationChartCoverage.of(walk, revision = "walked-line").ranges).isEqualTo(walk.coverage.ranges)
        assertThat(ElevationChartCoverage.of(walk, revision = "edited-line").ranges).isEmpty()
    }

    private fun hiked(start: Double, end: Double) = Band(start, end, isCovered = true)

    private fun leftOut(start: Double, end: Double) = Band(start, end, isCovered = false)
}
