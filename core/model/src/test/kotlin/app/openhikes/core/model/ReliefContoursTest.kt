package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Test

class ReliefContoursTest {
    private fun syntheticHeights(side: Int = 32, margin: Int = 4, heightAt: (Int, Int) -> Float): ReliefHeights {
        val width = side + 2 * margin
        val values = FloatArray(width * width)
        for (row in 0 until width) {
            for (col in 0 until width) {
                values[row * width + col] = heightAt(col, row)
            }
        }
        return ReliefHeights(
            tile = TileAddress(z = 13, x = 4390, y = 2857),
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 12f }
        )
    }

    private fun turning(points: List<ReliefContours.Point>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return sum
    }

    @Test
    fun hillsidePlaneHasEvenStraightLinesAndExactHeightsOrderedLowestFirst() {
        val hillside = syntheticHeights { _, row -> 1003f - row * 10f }
        val runs = ReliefContours.lines(hillside, everyMeters = 50.0, indexEvery = 5)

        assertThat(runs.map { it.heightMeters }).containsExactly(
            650.0,
            700.0,
            750.0,
            800.0,
            850.0,
            900.0,
            950.0,
            1000.0
        ).inOrder()
        assertThat(runs.filter { it.isIndex }.map { it.heightMeters }).containsExactly(750.0, 1000.0).inOrder()
        assertThat(runs.all { !it.isClosed }).isTrue()
        for (run in runs) {
            val ys = run.points.map { it.y }
            assertThat(ys.all { abs(it - ys.first()) < 0.001f }).isTrue()
            // Higher ground to the north -> uphill on left means running eastward (+x).
            assertThat(run.points.last().x - run.points.first().x).isGreaterThan(0f)
        }
    }

    @Test
    fun summitHasClosedLoopsOrientedWithSummitOnLeftAndHollowOpposite() {
        val summit = syntheticHeights { col, row ->
            val dx = (col - 20).toFloat()
            val dy = (row - 20).toFloat()
            1003f - sqrt(dx * dx + dy * dy) * 10f
        }
        val hollow = syntheticHeights { col, row ->
            val dx = (col - 20).toFloat()
            val dy = (row - 20).toFloat()
            603f + sqrt(dx * dx + dy * dy) * 10f
        }
        val round = ReliefContours.lines(summit, everyMeters = 20.0, indexEvery = 5).filter { it.isClosed }
        val within = ReliefContours.lines(hollow, everyMeters = 20.0, indexEvery = 5).filter { it.isClosed }

        assertThat(round.size).isAtLeast(5)
        assertThat(within.size).isAtLeast(5)
        assertThat(round.all { turning(it.points) < 0.0 }).isTrue()
        assertThat(within.all { turning(it.points) > 0.0 }).isTrue()
        for (run in round) {
            val radii = run.points.map { hypot(it.x - 20f, it.y - 20f) }
            assertThat(radii.max() - radii.min()).isLessThan(0.5f)
            val northY = run.points.minOf { it.y }
            assertThat(run.points.first().y - northY).isLessThan(1f)
            assertThat(run.points.last()).isNotEqualTo(run.points.first())
        }
    }

    @Test
    fun crumbsLevelGroundAndNanAreExcludedAndOverlapBoundsEnforced() {
        val bump = syntheticHeights { col, row -> if (col == 20 && row == 20) 101f else 99f }
        assertThat(ReliefContours.lines(bump, everyMeters = 100.0, indexEvery = 5)).isEmpty()

        for (level in listOf(640f, 700f)) {
            val flat = syntheticHeights { _, _ -> level }
            assertThat(ReliefContours.lines(flat, everyMeters = 100.0, indexEvery = 5)).isEmpty()
        }

        val withNan = syntheticHeights { col, row -> if (col in 18..22) Float.NaN else 1000f - row * 10f }
        val points = ReliefContours.lines(withNan, everyMeters = 50.0, indexEvery = 5).flatMap { it.points }
        assertThat(points).isNotEmpty()
        assertThat(points.all { it.x !in 17.001f..22.999f }).isTrue()

        val padded = syntheticHeights(side = 16, margin = 12) { _, row -> 1003f - row * 10f }
        val paddedPoints = ReliefContours.lines(padded, everyMeters = 50.0, indexEvery = 5).flatMap { it.points }
        val first = (padded.margin - 1 - ReliefContours.OVERLAP).toFloat()
        val last = (padded.margin + padded.side + ReliefContours.OVERLAP).toFloat()
        assertThat(paddedPoints.minOf { it.x }).isEqualTo(first)
        assertThat(paddedPoints.maxOf { it.x }).isEqualTo(last)
    }

    @Test
    fun intervalsInMetersAndFeetAndDarkAlphasMatchSpec() {
        val light = ReliefContours.Look.LIGHT
        val dark = ReliefContours.Look.DARK
        assertThat(light.interval(11, ReliefContours.Unit.METERS)).isNull()
        assertThat(light.interval(12, ReliefContours.Unit.METERS)?.everyMeters).isEqualTo(100.0)
        assertThat(light.interval(13, ReliefContours.Unit.METERS)?.everyMeters).isEqualTo(50.0)
        assertThat(light.interval(14, ReliefContours.Unit.METERS)?.everyMeters).isEqualTo(20.0)
        assertThat(light.interval(15, ReliefContours.Unit.METERS)?.everyMeters).isEqualTo(10.0)
        assertThat(light.interval(19, ReliefContours.Unit.METERS)?.everyMeters).isEqualTo(10.0)

        assertThat(light.interval(11, ReliefContours.Unit.FEET)).isNull()
        val z15Feet = checkNotNull(light.interval(15, ReliefContours.Unit.FEET))
        assertThat(z15Feet.everyMeters / ReliefContours.Unit.FEET.meters).isWithin(1e-9).of(40.0)
        assertThat((z15Feet.everyMeters * z15Feet.indexEvery / ReliefContours.Unit.FEET.meters).roundToInt())
            .isEqualTo(200)
        assertThat(ReliefContours.Unit.fromDistanceUnit(DistanceUnit.METRIC)).isEqualTo(ReliefContours.Unit.METERS)
        assertThat(ReliefContours.Unit.fromDistanceUnit(DistanceUnit.IMPERIAL)).isEqualTo(ReliefContours.Unit.FEET)

        assertThat(dark.plainAlpha).isLessThan(light.plainAlpha)
        assertThat(dark.indexAlpha).isLessThan(light.indexAlpha)
        assertThat(dark.indexAlpha).isGreaterThan(dark.plainAlpha)
    }

    @Test
    fun neighborsMeetAtSharedEdgeAcrossLongitudeAndLatitudeBandChange() {
        val rugged: (Double, Double) -> Double = { lat, lon ->
            1500.0 + 600.0 * sin(lat * 900.0) * cos(lon * 700.0)
        }
        val west = TileAddress(z = 13, x = 4390, y = 2857)
        val east = TileAddress(z = west.z, x = west.x + 1, y = west.y)
        val left = checkNotNull(ReliefHeights.sample(west, ReliefHeightsTest.buildSquares(west, rugged)))
        val right = checkNotNull(ReliefHeights.sample(east, ReliefHeightsTest.buildSquares(east, rugged)))
        val leftY = crossingsAtColumn(left, left.margin + left.side - 1)
        val rightY = crossingsAtColumn(right, right.margin - 1)
        assertThat(leftY.size).isGreaterThan(10)
        assertThat(leftY.size).isEqualTo(rightY.size)
        for (i in leftY.indices) {
            assertThat(leftY[i]).isWithin(0.01f).of(rightY[i])
        }

        val ridge: (Double, Double) -> Double = { lat, lon ->
            1200.0 + 500.0 * cos(lon * 1500.0) + 80.0 * sin(lat * 2000.0)
        }
        val north = TileAddress(z = 14, x = 9056, y = 5556)
        val south = TileAddress(z = 14, x = 9056, y = 5557)
        val upper = checkNotNull(ReliefHeights.sample(north, ReliefHeightsTest.buildSquares(north, ridge)))
        val lower = checkNotNull(ReliefHeights.sample(south, ReliefHeightsTest.buildSquares(south, ridge)))
        val upperX = crossingsAtRow(upper, upper.margin + upper.side - 1).map { it - upper.margin }
        val lowerX = crossingsAtRow(lower, lower.margin - 1).map { it - lower.margin }
        assertThat(upperX.size).isGreaterThan(10)
        assertThat(upperX.size).isEqualTo(lowerX.size)
        for (i in upperX.indices) {
            assertThat(upperX[i]).isWithin(0.01f).of(lowerX[i])
        }
    }

    private fun crossingsAtColumn(heights: ReliefHeights, column: Int): List<Float> =
        ReliefContours.lines(heights, everyMeters = 50.0, indexEvery = 5)
            .flatMap { it.points }
            .filter { it.x == column.toFloat() }
            .map { it.y }
            .sorted()

    private fun crossingsAtRow(heights: ReliefHeights, row: Int): List<Float> =
        ReliefContours.lines(heights, everyMeters = 50.0, indexEvery = 5)
            .flatMap { it.points }
            .filter { it.y == row.toFloat() }
            .map { it.x }
            .sorted()
}
