package app.openhikes.core.model

import app.openhikes.core.model.StepCountCredibility.Verdict
import app.openhikes.core.model.StepWalkFixtures.DENSE_LEGS
import app.openhikes.core.model.StepWalkFixtures.FIRST_COUNT
import app.openhikes.core.model.StepWalkFixtures.STEPS_PER_LEG
import app.openhikes.core.model.StepWalkFixtures.T0
import app.openhikes.core.model.StepWalkFixtures.point
import app.openhikes.core.model.StepWalkFixtures.trace
import app.openhikes.core.model.StepWalkFixtures.walk
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StepCountCredibilityTest {
    private val stride = StrideCalibration(0.74)

    private fun StepWalkFixtures.Walk.verdict(calibration: StrideCalibration? = stride): Verdict =
        StepCountCredibility.verdict(sparseFrom, sparseTo, trace, calibration)

    @Test
    fun aWalkingCountAtAHikersPaceIsCredible() {
        assertThat(walk(sparseSteps = 260).verdict()).isEqualTo(Verdict.CREDIBLE)
    }

    @Test
    fun aPointCarriedFromATrailWalkNeverGetsACount() {
        val walk = walk(sparseSteps = 340, lastFlags = RecordingPointFlags.CARRIED)

        assertThat(walk.verdict()).isEqualTo(Verdict.NOT_COVERED)
    }

    @Test
    fun aFewStepsOnTheSpotNearADeadEndAreNoEvidence() {
        // Two fixes 200 s apart a few metres from each other, 20 steps between them.
        val walk = walk(sparseSteps = 20, sparseSeconds = 200, sparseMeters = 4.4)

        assertThat(walk.verdict()).isEqualTo(Verdict.TOO_FEW_STEPS)
    }

    @Test
    fun pacingAroundBelowAWalkingCadenceIsNoEvidence() {
        val walk = walk(sparseSteps = 150, sparseSeconds = 200, sparseMeters = 4.4)

        assertThat(walk.verdict()).isEqualTo(Verdict.TOO_FEW_STEPS)
    }

    @Test
    fun tooFewStepsForHowFarTheFixesMovedIsACarOrAPhoneInABag() {
        // 1.2 km in 130 s with a walking count: the steps cannot have covered it.
        val walk = walk(sparseSteps = 200, sparseMeters = 1_200.0)

        assertThat(walk.verdict()).isEqualTo(Verdict.TOO_SHORT_FOR_FIXES)
    }

    @Test
    fun aCadenceNoHikerCanStepIsNoEvidence() {
        assertThat(walk(sparseSteps = 600).verdict()).isEqualTo(Verdict.TOO_FAST)
    }

    @Test
    fun aDistanceFasterThanAHikerWalksIsNoEvidence() {
        // 440 steps in 130 s is a brisk cadence, but at the longest stride a hiker takes it is a run.
        val walk = walk(sparseSteps = 440)

        assertThat(walk.verdict(StrideCalibration(StrideCalibrator.MAXIMUM_STRIDE_METERS))).isEqualTo(Verdict.TOO_FAST)
    }

    @Test
    fun countsBetweenSparseReadingsAreTooUnsure() {
        // Readings lost around the leg's end: only one reading 120 s before it and one after.
        val walk = walk(sparseSteps = 260)
        val from = walk.sparseFrom
        val trace = trace(
            listOf(
                T0 to 5_000L,
                from.timestampEpochMillis to 5_450L,
                from.timestampEpochMillis + 10_000 to 5_468L,
                walk.sparseTo.timestampEpochMillis + 120_000 to 6_000L
            )
        )

        assertThat(StepCountCredibility.verdict(from, walk.sparseTo, trace, stride)).isEqualTo(Verdict.UNSURE_COUNT)
    }

    @Test
    fun aCounterResetOrRebootInsideTheLegIsNotCovered() {
        val walk = walk(sparseSteps = 260)
        val dense = (0..DENSE_LEGS).map { T0 + it * 10_000L to FIRST_COUNT + it * STEPS_PER_LEG }
        val trace = trace(
            dense + (walk.sparseFrom.timestampEpochMillis + 60_000 to 12L) +
                (walk.sparseTo.timestampEpochMillis to 140L)
        )

        assertThat(StepCountCredibility.verdict(walk.sparseFrom, walk.sparseTo, trace, stride))
            .isEqualTo(Verdict.NOT_COVERED)
    }

    @Test
    fun aLegMarkedNotOnFootIsNoEvidence() {
        val walk = walk(sparseSteps = 340, lastFlags = RecordingPointFlags.NON_PEDESTRIAN)

        assertThat(walk.verdict()).isEqualTo(Verdict.NOT_ON_FOOT)
    }

    @Test
    fun aGapSteeperThanEveryStretchItsStrideWasMeasuredOnIsNoEvidence() {
        // About 190 m walked across the gap, climbing 60 m: a grade of 0.31, on a stride measured on the flat.
        assertThat(walk(sparseSteps = 260, sparseRise = 60.0).verdict()).isEqualTo(Verdict.STEEPER_THAN_CALIBRATION)
        assertThat(walk(sparseSteps = 260, sparseRise = -60.0).verdict()).isEqualTo(Verdict.STEEPER_THAN_CALIBRATION)
        // A few metres of GPS elevation scatter are allowed for.
        assertThat(walk(sparseSteps = 260, sparseRise = 8.0).verdict()).isEqualTo(Verdict.CREDIBLE)
    }

    @Test
    fun aGapNoSteeperThanTheClimbItsStrideWasMeasuredOnIsCredible() {
        val climbing = StrideCalibration(0.74, steepestGrade = 0.3)

        assertThat(walk(sparseSteps = 260, sparseRise = 60.0).verdict(climbing)).isEqualTo(Verdict.CREDIBLE)
    }

    @Test
    fun aGapWithoutAnElevationAtEitherEndCannotShowItIsNotSteeper() {
        val walk = walk(sparseSteps = 260)
        val to = walk.sparseTo.copy(elevationMeters = null)

        assertThat(StepCountCredibility.verdict(walk.sparseFrom, to, walk.trace, stride))
            .isEqualTo(Verdict.STEEPER_THAN_CALIBRATION)
    }

    @Test
    fun withoutAStrideACountSaysNoDistance() {
        val points = listOf(point(0.0, T0), point(178.0, T0 + 130_000))
        val trace = trace(listOf(T0 to 0L, T0 + 130_000 to 300L))

        assertThat(StepCountCredibility.verdict(points[0], points[1], trace, null)).isEqualTo(Verdict.NO_STRIDE)
    }
}
