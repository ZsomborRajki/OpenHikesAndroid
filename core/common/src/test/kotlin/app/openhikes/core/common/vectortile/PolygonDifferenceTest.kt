package app.openhikes.core.common.vectortile

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Test

class PolygonDifferenceTest {
    private fun rect(minX: Int, minY: Int, maxX: Int, maxY: Int): MvtPolygon = MvtPolygon(
        outer = listOf(
            MvtPoint(minX, minY),
            MvtPoint(maxX, minY),
            MvtPoint(maxX, maxY),
            MvtPoint(minX, maxY)
        )
    )

    @Test
    fun whollyCoveredSeasonalLakeWithinEdgeToleranceIsDroppedWithoutLeavingSlivers() {
        val basemapLake = rect(1000, 1000, 2000, 2000)
        val extrasLake = rect(1008, 1008, 1992, 1992)

        val remaining = PolygonDifference.subtract(
            subjects = listOf(basemapLake),
            clips = listOf(extrasLake),
            edgeTolerance = 16.0
        )

        assertThat(remaining).isEmpty()
    }

    @Test
    fun partiallySeasonalLakeKeepsPerennialPortionAndRemovesSeasonalCove() {
        val lake = rect(1000, 1000, 3000, 2000)
        val seasonalCove = rect(1000, 1000, 1800, 2000)

        val remaining = PolygonDifference.subtract(
            subjects = listOf(lake),
            clips = listOf(seasonalCove),
            edgeTolerance = 16.0
        )

        assertThat(remaining).hasSize(1)
        val poly = remaining.single()
        val area = abs(MvtGeometryCodec.twiceSignedArea(poly.outer)) / 2L
        assertThat(area).isEqualTo(1200L * 1000L)
        assertThat(poly.outer.minOf { it.x }).isEqualTo(1800)
        assertThat(poly.outer.maxOf { it.x }).isEqualTo(3000)
    }

    @Test
    fun seasonalIslandOrInteriorPatchPunchesCleanHoleInPerennialLake() {
        val lake = rect(500, 500, 3500, 3500)
        val seasonalCenter = rect(1500, 1500, 2500, 2500)

        val remaining = PolygonDifference.subtract(
            subjects = listOf(lake),
            clips = listOf(seasonalCenter),
            edgeTolerance = 16.0
        )

        assertThat(remaining).hasSize(1)
        assertThat(remaining.single().holes).hasSize(1)
        val holeArea = abs(MvtGeometryCodec.twiceSignedArea(remaining.single().holes.single())) / 2L
        assertThat(holeArea).isEqualTo(1000L * 1000L)
    }

    @Test
    fun disjointPerennialLakeIsReturnedUntouched() {
        val perennialLake = rect(200, 200, 1000, 1000)
        val farSeasonal = rect(2500, 2500, 3500, 3500)

        val remaining = PolygonDifference.subtract(listOf(perennialLake), listOf(farSeasonal))
        assertThat(remaining).containsExactly(perennialLake)
    }
}
