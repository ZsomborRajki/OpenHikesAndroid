package app.openhikes.core.model

import app.openhikes.core.model.StepWalkFixtures.DENSE_LEGS
import app.openhikes.core.model.StepWalkFixtures.FIRST_COUNT
import app.openhikes.core.model.StepWalkFixtures.LEG_METERS
import app.openhikes.core.model.StepWalkFixtures.LEG_SECONDS
import app.openhikes.core.model.StepWalkFixtures.STEPS_PER_LEG
import app.openhikes.core.model.StepWalkFixtures.T0
import app.openhikes.core.model.StepWalkFixtures.point
import app.openhikes.core.model.StepWalkFixtures.trace
import app.openhikes.core.model.StepWalkFixtures.walk
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StrideCalibratorTest {
    private fun StepWalkFixtures.Walk.stride(): StrideCalibration? =
        StrideCalibrator(points, trace).forLeg(sparseFrom, sparseTo)

    @Test
    fun aLegsStrideComesFromThisRecordingsDenseLegs() {
        val walk = walk(sparseSteps = 260)

        val stride = walk.stride()!!

        assertThat(stride.meters).isWithin(0.01).of(LEG_METERS / STEPS_PER_LEG)
    }

    @Test
    fun gpsScatterBetweenCloseFixesDoesNotStretchTheStride() {
        // 120 fixes 5 m apart due north, each thrown 3 m east or west of the path: fix to fix the
        // walk measures 56% too long. 7 steps per 4 s leg: a true stride of 5 / 7 m. Then a 130 s
        // leg at the same pace.
        val eastDegrees = 3.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(StepWalkFixtures.LATITUDE)))
        val scattered = (0..120).map { index ->
            point(northMeters = index * 5.0, millis = T0 + index * 4_000L).let {
                it.copy(longitude = it.longitude + if (index % 2 == 0) eastDegrees else -eastDegrees)
            }
        }
        val gapEnd = point(northMeters = 120 * 5.0 + 160.0, millis = scattered.last().timestampEpochMillis + 130_000)
        val readings = scattered.mapIndexed { index, point -> point.timestampEpochMillis to 7L * index } +
            (gapEnd.timestampEpochMillis to 7L * 120 + 227)

        val stride = StrideCalibrator(scattered + gapEnd, trace(readings)).forLeg(scattered.last(), gapEnd)!!

        assertThat(stride.meters).isWithin(0.03 * 5.0 / 7.0).of(5.0 / 7.0)
    }

    @Test
    fun aSteadyStrideGetsTheFloorOfThirtyPercent() {
        assertThat(walk(sparseSteps = 260).stride()!!.relativeError).isEqualTo(StrideCalibrator.MINIMUM_RELATIVE_ERROR)
    }

    @Test
    fun aStrideThatStraysAtTheLegsPaceWidensTheError() {
        // The same 1.8 steps a second throughout, with long strides on the first half and short
        // ones on the second: 0.95 m, then 0.51 m.
        val walk = walk(sparseSteps = 234, legMeters = { if (it < 13) 17.1 else 9.2 })

        val stride = walk.stride()!!

        assertThat(stride.relativeError).isGreaterThan(StrideCalibrator.MINIMUM_RELATIVE_ERROR)
        assertThat(stride.relativeError).isAtMost(StrideCalibrator.MAXIMUM_RELATIVE_ERROR)
    }

    @Test
    fun aStrideTooErraticToSayAnythingGivesNoStride() {
        // 1.1 m strides, then 0.33 m ones, at the same pace: no single stride describes this walk.
        val walk = walk(sparseSteps = 234, legMeters = { if (it < 13) 19.8 else 5.9 })

        assertThat(walk.stride()).isNull()
    }

    /**
     * A climb stepped at 1.2 a second with 0.55 m strides, then the flat at 1.8 with 0.74 m ones,
     * then a gap: the leg takes the stride walked at its own pace, never the two mixed.
     */
    @Test
    fun aLegTakesTheStrideWalkedAtItsOwnPace() {
        val climb = (0..40).map { point(northMeters = it * 6.6, millis = T0 + it * 10_000L) }
        val walked =
            climb + (1..40).map { point(northMeters = 40 * 6.6 + it * 13.3, millis = T0 + (40 + it) * 10_000L) }
        val readings = walked.mapIndexed { index, point ->
            point.timestampEpochMillis to FIRST_COUNT + 12L * minOf(index, 40) + 18L * maxOf(0, index - 40)
        }
        val end = walked.last()

        fun strideForGap(seconds: Long, steps: Long): Double? {
            val to = point(
                northMeters = 40 * 6.6 + 40 * 13.3 + 167.0,
                millis =
                end.timestampEpochMillis + seconds * 1_000
            )
            val trace = trace(readings + (to.timestampEpochMillis to readings.last().second + steps))
            return StrideCalibrator(walked + to, trace).forLeg(end, to)?.meters
        }

        assertThat(strideForGap(seconds = 130, steps = 234)).isWithin(0.02).of(13.3 / 18)
        assertThat(strideForGap(seconds = 200, steps = 240)).isWithin(0.02).of(6.6 / 12)
    }

    /**
     * The same climb and flat, then a gap walked on the flat at 1.8 steps a second with a 100 s
     * rest halfway: over its whole time it averages 1.02 a second, the climb's pace, but it was
     * walked at the flat's, and takes the flat's stride.
     */
    @Test
    fun aRestInsideTheGapDoesNotLendItTheStrideOfASlowerPace() {
        val climb = (0..40).map { point(northMeters = it * 6.6, millis = T0 + it * 10_000L) }
        val walked =
            climb + (1..40).map { point(northMeters = 40 * 6.6 + it * 13.3, millis = T0 + (40 + it) * 10_000L) }
        val readings = walked.mapIndexed { index, point ->
            point.timestampEpochMillis to FIRST_COUNT + 12L * minOf(index, 40) + 18L * maxOf(0, index - 40)
        }
        val end = walked.last()
        val last = readings.last().second
        val gap = (1..6).map { end.timestampEpochMillis + it * 10_000L to last + 18L * it } +
            (7..13).map { end.timestampEpochMillis + 100_000L + it * 10_000L to last + 18L * it }
        val to = point(northMeters = 40 * 6.6 + 40 * 13.3 + 173.0, millis = gap.last().first)

        val stride = StrideCalibrator(walked + to, trace(readings + gap)).forLeg(end, to)

        assertThat(stride!!.meters).isWithin(0.02).of(13.3 / 18)
    }

    @Test
    fun aCalibrationKnowsTheSteepestStretchItWasMeasuredOn() {
        // Each dense leg climbs 2 m over 13.34 m.
        val stride = walk(sparseSteps = 260, legRise = 2.0).stride()!!

        assertThat(stride.steepestGrade).isWithin(0.01).of(2.0 / LEG_METERS)
        assertThat(walk(sparseSteps = 260).stride()!!.steepestGrade).isEqualTo(0.0)
    }

    @Test
    fun aLegAtAPaceNoCalibrationWalkedHasNoStride() {
        // The dense walk was stepped at 1.8 a second; 390 steps in 130 s is 3 a second.
        assertThat(walk(sparseSteps = 390).stride()).isNull()
    }

    @Test
    fun calibrationHoursAwayFromTheLegIsNotUsed() {
        // The dense walk, two hours without a fix, then a 130 s leg stepped at the walk's pace.
        val dense = walk(sparseSteps = 260).points.dropLast(1)
        val gapStart = point(
            northMeters = DENSE_LEGS * LEG_METERS + 222.0,
            millis =
            dense.last().timestampEpochMillis + HOURS_2
        )
        val gapEnd = point(
            northMeters = DENSE_LEGS * LEG_METERS + 400.0,
            millis =
            gapStart.timestampEpochMillis + 130_000
        )
        val readings = dense.mapIndexed { index, point ->
            point.timestampEpochMillis to
                FIRST_COUNT + index * STEPS_PER_LEG
        }
        val last = readings.last().second
        val trace = trace(
            readings + (gapStart.timestampEpochMillis to last + 10) + (gapEnd.timestampEpochMillis to last + 250)
        )
        val calibrator = StrideCalibrator(dense + gapStart + gapEnd, trace)

        assertThat(calibrator.blocks).isNotEmpty()
        assertThat(calibrator.forLeg(gapStart, gapEnd)).isNull()
    }

    @Test
    fun littleCalibrationWidensTheErrorMoreThanMuch() {
        // Blocks of 100 steps alternating 0.55 m and 0.95 m strides: 0.75 m on average.
        fun blocks(count: Int) = (0 until count).map { index ->
            StrideCalibrator.CalibrationBlock(
                startEpochMillis = T0 + index * 60_000L,
                endEpochMillis = T0 + (index + 1) * 60_000L,
                meters = if (index % 2 == 0) 55.0 else 95.0,
                steps = 100.0
            )
        }

        val scarce = StrideCalibrator.calibrationOf(blocks(4))!!
        val ample = StrideCalibrator.calibrationOf(blocks(16))!!

        assertThat(scarce.meters).isWithin(1e-9).of(0.75)
        assertThat(ample.meters).isWithin(1e-9).of(0.75)
        assertThat(ample.relativeError).isGreaterThan(StrideCalibrator.MINIMUM_RELATIVE_ERROR)
        assertThat(scarce.relativeError).isGreaterThan(ample.relativeError)
        assertThat(StrideCalibrator.calibrationOf(blocks(2))).isNull()
    }

    @Test
    fun withoutDenseLegsToCalibrateThereIsNoStride() {
        val points = listOf(point(0.0, T0), point(178.0, T0 + 130_000))
        val trace = trace(listOf(T0 to 0L, T0 + 130_000 to 300L))

        assertThat(StrideCalibrator(points, trace).forLeg(points[0], points[1])).isNull()
    }

    @Test
    fun aStrideNoHumanTakesIsRejected() {
        // The dense walk moved 333 m on 300 steps: 1.11 m a step is longer than any hiking stride.
        val walk = walk(sparseSteps = 156, stepsPerLeg = { 12L })

        assertThat(walk.stride()).isNull()
    }

    /**
     * A counter whose first reading comes a moment after the first fix (a sensor that reports only
     * at the next step after it is registered) costs the stretch's first leg, not the stretch.
     */
    @Test
    fun aFirstReadingAfterTheFirstFixCostsOneLegOfCalibration() {
        val onTime = walk(sparseSteps = 260)
        val onTimeBlocks = StrideCalibrator(onTime.points, onTime.trace).blocks

        for (delayMillis in listOf(1_000L, 5_000L, 9_000L)) {
            val late = walk(sparseSteps = 260, firstReadingMillis = T0 + delayMillis)
            val calibrator = StrideCalibrator(late.points, late.trace)

            assertThat(calibrator.blocks.size).isAtLeast(onTimeBlocks.size - 1)
            assertThat(calibrator.blocks.first().startEpochMillis).isEqualTo(T0 + LEG_SECONDS * 1_000)
            assertThat(calibrator.forLeg(late.sparseFrom, late.sparseTo)!!.meters)
                .isWithin(0.01)
                .of(LEG_METERS / STEPS_PER_LEG)
        }
    }

    /** A counter that starts over mid-stretch (a reset or a reboot) calibrates again from its next reading on. */
    @Test
    fun aCounterResetMidStretchCalibratesAgainAfterIt() {
        val walk = walk(sparseSteps = 260)
        val resetAt = 13
        val readings = walk.points.mapIndexed { index, point ->
            val count = if (index <
                resetAt
            ) {
                FIRST_COUNT + index * STEPS_PER_LEG
            } else {
                3L + (index - resetAt) * STEPS_PER_LEG
            }
            point.timestampEpochMillis to count
        }.dropLast(1) + (walk.sparseTo.timestampEpochMillis to 3L + (DENSE_LEGS - resetAt) * STEPS_PER_LEG + 260)
        val resetMillis = walk.points[resetAt].timestampEpochMillis

        val calibrator = StrideCalibrator(walk.points, trace(readings))

        assertThat(calibrator.blocks.filter { it.startEpochMillis >= resetMillis }).hasSize(2)
        assertThat(calibrator.forLeg(walk.sparseFrom, walk.sparseTo)).isNotNull()
    }

    private companion object {
        const val HOURS_2 = 7_200_000L
    }
}
