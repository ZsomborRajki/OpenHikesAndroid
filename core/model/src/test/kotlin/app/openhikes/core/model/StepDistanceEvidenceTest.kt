package app.openhikes.core.model

import app.openhikes.core.model.StepWalkFixtures.LEG_METERS
import app.openhikes.core.model.StepWalkFixtures.STEPS_PER_LEG
import app.openhikes.core.model.StepWalkFixtures.T0
import app.openhikes.core.model.StepWalkFixtures.walk
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StepDistanceEvidenceTest {
    private fun StepWalkFixtures.Walk.gapDistances(): Map<Int, GapDistanceEvidence> =
        StepDistanceEvidence.gapDistances(points, trace, listOf(sparseLeg))

    @Test
    fun aCountOnlyBoundedBetweenReadingsWidensTheRange() {
        val evidence = StepDistanceEvidence.evidence(StepCountSpan(290, 310), StrideCalibration(0.74))

        assertThat(evidence.distanceMeters).isWithin(1e-9).of(300 * 0.74)
        assertThat(evidence.minimumMeters).isWithin(1e-9).of(290 * 0.74 / 1.3)
        assertThat(evidence.maximumMeters).isWithin(1e-9).of(310 * 0.74 / 0.7)
    }

    @Test
    fun aCredibleCountBecomesTheLegDistance() {
        // 260 steps over 130 s: two a second, near the dense walk's 1.8.
        val walk = walk(sparseSteps = 260)
        val stride = LEG_METERS / STEPS_PER_LEG

        val distances = walk.gapDistances()

        assertThat(distances.keys).containsExactly(walk.sparseLeg)
        val evidence = distances.getValue(walk.sparseLeg)
        assertThat(evidence.distanceMeters).isWithin(2.0).of(260 * stride)
        // A steady calibration walk is given the floor: the count may read 30% high or low.
        assertThat(evidence.minimumMeters).isWithin(2.0).of(260 * stride / 1.3)
        assertThat(evidence.maximumMeters).isWithin(2.0).of(260 * stride / 0.7)
    }

    @Test
    fun aCountThatIsNotCredibleGivesNothing() {
        assertThat(walk(sparseSteps = 340, lastFlags = RecordingPointFlags.CARRIED).gapDistances()).isEmpty()
        assertThat(walk(sparseSteps = 20, sparseSeconds = 200, sparseMeters = 4.4).gapDistances()).isEmpty()
    }

    @Test
    fun aGapSteeperThanItsCalibrationGivesNothing() {
        assertThat(walk(sparseSteps = 260, sparseRise = 60.0).gapDistances()).isEmpty()
    }

    @Test
    fun aLegWithoutAStrideGivesNothing() {
        assertThat(walk(sparseSteps = 390).gapDistances()).isEmpty()
    }

    @Test
    fun anEmptyTraceGivesNothing() {
        val walk = walk(sparseSteps = 260)

        assertThat(StepDistanceEvidence.gapDistances(walk.points, StepCountLog().snapshot(T0), listOf(walk.sparseLeg)))
            .isEmpty()
    }
}
