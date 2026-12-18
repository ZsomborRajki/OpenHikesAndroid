package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MotionEvidenceTest {
    private val start = 1_767_225_600_000L

    private fun listening(detectsMovement: Boolean = true) =
        MotionEvidence.listening(sinceEpochMillis = start, detectsMovement = detectsMovement)

    private fun MotionEvidence.steps(atSeconds: Long, cumulative: Long): MotionEvidence =
        withSteps(StepCountSample(epochMillis = start + atSeconds * 1_000L, cumulativeSteps = cumulative))

    /** A walk at two steps a second from [fromSeconds] to [toSeconds], reported every second. */
    private fun MotionEvidence.walk(fromSeconds: Long, toSeconds: Long, startCount: Long): MotionEvidence =
        (fromSeconds..toSeconds).fold(this) { evidence, second ->
            evidence.steps(second, startCount + (second - fromSeconds) * 2)
        }

    private fun MotionEvidence.at(seconds: Long): MotionReading = readingAt(start + seconds * 1_000L)

    @Test
    fun saysNothingUntilTheCounterHasReported() {
        val evidence = listening()

        assertThat(evidence.at(0)).isEqualTo(MotionReading.Unknown)
        assertThat(evidence.at(600)).isEqualTo(MotionReading.Unknown)
    }

    @Test
    fun aSteadyWalkIsOnFootAndExpiresOnceItsStepsLeaveTheWindow() {
        val evidence = listening().steps(0, 5_000).walk(fromSeconds = 1, toSeconds = 60, startCount = 5_002)

        val walking = evidence.at(60)
        assertThat(walking.state).isEqualTo(RecordingMotionState.PEDESTRIAN)
        // The last 15 steps were taken over the final 7 s; once the window starts after their
        // first reading at 53 s, fewer than 15 remain.
        assertThat(walking.reconsiderAtEpochMillis).isEqualTo(start + 83_000L)
        assertThat(evidence.at(82).state).isEqualTo(RecordingMotionState.PEDESTRIAN)
        assertThat(evidence.at(83).state).isEqualTo(RecordingMotionState.UNKNOWN)
    }

    @Test
    fun aRestIsStillOnlyOnceBothSensorsStayQuietForTheWholeWindow() {
        val evidence = listening().steps(0, 5_000).walk(fromSeconds = 1, toSeconds = 60, startCount = 5_002)
            .withMovement(start + 58_000L)

        val justStopped = evidence.at(85)
        assertThat(justStopped.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(justStopped.reconsiderAtEpochMillis).isEqualTo(start + 90_000L)
        assertThat(evidence.at(89).state).isEqualTo(RecordingMotionState.UNKNOWN)

        val resting = evidence.at(90)
        assertThat(resting).isEqualTo(MotionReading(RecordingMotionState.STATIONARY))
        assertThat(evidence.at(3_600)).isEqualTo(MotionReading(RecordingMotionState.STATIONARY))
    }

    @Test
    fun movementEndsARestAtOnceAndAWalkReturnsOnFoot() {
        val resting = listening().steps(0, 5_000)
        assertThat(resting.at(30).state).isEqualTo(RecordingMotionState.STATIONARY)

        val stirred = resting.withMovement(start + 100_000L)
        assertThat(stirred.at(100).state).isEqualTo(RecordingMotionState.UNKNOWN)

        val walkingOn = stirred.walk(fromSeconds = 101, toSeconds = 110, startCount = 5_010)
        assertThat(walkingOn.at(110).state).isEqualTo(RecordingMotionState.PEDESTRIAN)
        // The movement belonged to that walk, so the next rest is still again.
        assertThat(walkingOn.at(139).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(walkingOn.at(140).state).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun aRideWithoutStepsIsNeverStillNorOnFootAndNeverCalledCarried() {
        var riding = listening().steps(0, 5_000)
        val states = mutableSetOf<RecordingMotionState>()
        for (second in 8L..600L step 8L) {
            riding = riding.withMovement(start + second * 1_000L)
            states += riding.at(second + 4).state
        }

        assertThat(states).containsExactly(RecordingMotionState.UNKNOWN)
        // A ride the sensor stops noticing must not turn into a rest: still waits for a walk.
        assertThat(riding.at(3_600)).isEqualTo(MotionReading.Unknown)

        val walkedOff = riding.walk(fromSeconds = 3_700, toSeconds = 3_720, startCount = 5_001)
        assertThat(walkedOff.at(3_749).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(walkedOff.at(3_750).state).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun strayStepsOnARideAreNoWalkAndKeepStillnessWithheld() {
        val bumpy = listening().steps(0, 5_000).withMovement(start + 100_000L)
            .steps(120, 5_003)
            .steps(300, 5_009)

        assertThat(bumpy.at(400)).isEqualTo(MotionReading.Unknown)
    }

    @Test
    fun aFewStepsAtAViewpointAreNoWalkAndDelayStillness() {
        val evidence = listening().steps(0, 5_000).steps(40, 5_004).steps(52, 5_010)

        val pacing = evidence.at(55)
        assertThat(pacing.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(pacing.reconsiderAtEpochMillis).isEqualTo(start + 82_000L)
        assertThat(evidence.at(82).state).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun aCountRisingFasterThanAnyGaitSaysNothing() {
        val shaken = listening().steps(0, 5_000).steps(20, 5_200)

        val reading = shaken.at(25)
        assertThat(reading.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(reading.reconsiderAtEpochMillis).isEqualTo(start + 50_000L)
    }

    @Test
    fun aPhoneWithoutASignificantMotionSensorNeverSaysStill() {
        val evidence = listening(detectsMovement = false).steps(0, 5_000)

        assertThat(evidence.at(3_600)).isEqualTo(MotionReading.Unknown)
        assertThat(evidence.walk(fromSeconds = 3_600, toSeconds = 3_630, startCount = 5_001).at(3_630).state)
            .isEqualTo(RecordingMotionState.PEDESTRIAN)
    }

    @Test
    fun aCountReportedOnActivationCountsFromWhenListeningBegan() {
        // The counter's first report carries the time of the last step it ever counted.
        val evidence = listening().withSteps(StepCountSample(epochMillis = start - 7_200_000L, cumulativeSteps = 9_000))

        assertThat(evidence.at(29).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(evidence.at(30).state).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun aReadingOlderThanTheLastIsIgnoredAndADroppedCountStartsOver() {
        val walked = listening().walk(fromSeconds = 0, toSeconds = 20, startCount = 5_000)
        val withStale = walked.steps(5, 4_000)
        assertThat(withStale.at(20)).isEqualTo(walked.at(20))

        val reset = walked.steps(21, 3)
        assertThat(reset.at(21).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(reset.at(51).state).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun keepsOnlyTheReadingsAWindowCanReach() {
        val policy = MotionEvidencePolicy.Standard.copy(maximumSamples = 8)
        val long = (0L..3_600L).fold(MotionEvidence.listening(start, detectsMovement = true, policy = policy)) {
                evidence,
                second
            ->
            evidence.steps(second, 5_000 + second * 2)
        }

        // Eight readings a second apart reach back 7 s: 14 steps, under a walk's minimum, so a
        // bound this tight can only under-claim.
        assertThat(long.at(3_600).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(listening().walk(0, 3_600, 5_000).at(3_600).state).isEqualTo(RecordingMotionState.PEDESTRIAN)
    }
}
