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

    /** The counter's word, from a completed flush, that every reading up to [atSeconds] is delivered. */
    private fun MotionEvidence.delivered(atSeconds: Long): MotionEvidence = withDelivered(start + atSeconds * 1_000L)

    /** The state at [seconds] once a flush asked for then has completed. */
    private fun MotionEvidence.confirmedAt(seconds: Long): RecordingMotionState = delivered(seconds).at(seconds).state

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

        // The sensor fired late in the walk: moving for half a minute after it.
        assertThat(evidence.at(85).state).isEqualTo(RecordingMotionState.MOVING)
        val justStopped = evidence.at(88)
        assertThat(justStopped.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(justStopped.reconsiderAtEpochMillis).isEqualTo(start + 90_000L)
        assertThat(justStopped.flushFromEpochMillis).isEqualTo(start + 90_000L)
        assertThat(evidence.confirmedAt(89)).isEqualTo(RecordingMotionState.UNKNOWN)

        val resting = evidence.delivered(90).at(90)
        assertThat(resting.state).isEqualTo(RecordingMotionState.STATIONARY)
        // Asked again after 10 s, and no longer still 20 s after the last word unless it is.
        assertThat(resting.flushFromEpochMillis).isEqualTo(start + 100_000L)
        assertThat(resting.reconsiderAtEpochMillis).isEqualTo(start + 110_001L)
        assertThat(evidence.confirmedAt(3_600)).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun quietWithoutTheCountersWordIsNoRestAndStillnessExpiresWithoutIt() {
        val quiet = listening().steps(0, 5_000)

        // Silence from a batching counter proves nothing: the batch may hold a walk.
        val unconfirmed = quiet.at(600)
        assertThat(unconfirmed.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(unconfirmed.flushFromEpochMillis).isEqualTo(start + 30_000L)
        // A flush asked for before the quiet window ended cannot vouch for all of it.
        assertThat(quiet.delivered(29).at(31).state).isEqualTo(RecordingMotionState.UNKNOWN)

        val confirmed = quiet.delivered(40)
        assertThat(confirmed.at(60).state).isEqualTo(RecordingMotionState.STATIONARY)
        val lapsed = confirmed.at(61)
        assertThat(lapsed.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(lapsed.flushFromEpochMillis).isEqualTo(start + 30_000L)
    }

    @Test
    fun aWalkTheBatchHeldBackEndsStillnessOnceItArrives() {
        // The hiker walked from 40 s to 70 s with the screen off; the phone saw nothing until it woke.
        val asSeenBefore = listening().steps(0, 5_000)
        val woken = asSeenBefore.walk(fromSeconds = 40, toSeconds = 70, startCount = 5_001)

        assertThat(woken.confirmedAt(80)).isEqualTo(RecordingMotionState.PEDESTRIAN)
        assertThat(woken.confirmedAt(99)).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(woken.confirmedAt(100)).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun movementEndsARestAtOnceAndAWalkReturnsOnFoot() {
        val resting = listening().steps(0, 5_000).delivered(95)
        assertThat(resting.at(95).state).isEqualTo(RecordingMotionState.STATIONARY)

        val stirred = resting.withMovement(start + 100_000L)
        val moving = stirred.at(100)
        assertThat(moving.state).isEqualTo(RecordingMotionState.MOVING)
        assertThat(moving.reconsiderAtEpochMillis).isEqualTo(start + 130_000L)

        val walkingOn = stirred.walk(fromSeconds = 101, toSeconds = 110, startCount = 5_010)
        assertThat(walkingOn.at(110).state).isEqualTo(RecordingMotionState.PEDESTRIAN)
        // The movement belonged to that walk, so the next rest is still again.
        assertThat(walkingOn.confirmedAt(139)).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(walkingOn.confirmedAt(140)).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun movementWithoutAWalkingCadenceIsMovingAndNeverTurnsIntoARest() {
        // A wheelchair, a pushchair, or a phone on a handlebar: the sensor fires, few steps count.
        val rolling = listening().steps(0, 5_000).delivered(40).withMovement(start + 45_000L).steps(50, 5_002)

        assertThat(rolling.at(45).state).isEqualTo(RecordingMotionState.MOVING)
        assertThat(rolling.at(74).state).isEqualTo(RecordingMotionState.MOVING)
        // The roll goes on smoothly enough that the sensor never fires again: still waits for a walk.
        assertThat(rolling.delivered(3_600).at(3_600)).isEqualTo(MotionReading.Unknown)
    }

    @Test
    fun aRideWithoutStepsIsNeverStillNorOnFootAndNeverCalledCarried() {
        var riding = listening().steps(0, 5_000)
        val states = mutableSetOf<RecordingMotionState>()
        for (second in 8L..600L step 8L) {
            riding = riding.withMovement(start + second * 1_000L)
            states += riding.at(second + 4).state
        }

        assertThat(states).containsExactly(RecordingMotionState.MOVING)
        // A ride the sensor stops noticing must not turn into a rest: still waits for a walk.
        assertThat(riding.delivered(3_600).at(3_600)).isEqualTo(MotionReading.Unknown)

        val walkedOff = riding.walk(fromSeconds = 3_700, toSeconds = 3_720, startCount = 5_001)
        assertThat(walkedOff.confirmedAt(3_749)).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(walkedOff.confirmedAt(3_750)).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun strayStepsOnARideAreNoWalkAndKeepStillnessWithheld() {
        val bumpy = listening().steps(0, 5_000).withMovement(start + 100_000L)
            .steps(120, 5_003)
            .steps(300, 5_009)

        assertThat(bumpy.delivered(400).at(400)).isEqualTo(MotionReading.Unknown)
    }

    @Test
    fun aFewStepsAtAViewpointAreNoWalkAndDelayStillness() {
        val evidence = listening().steps(0, 5_000).steps(40, 5_004).steps(52, 5_010)

        val pacing = evidence.at(55)
        assertThat(pacing.state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(pacing.reconsiderAtEpochMillis).isEqualTo(start + 82_000L)
        assertThat(evidence.confirmedAt(81)).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(evidence.confirmedAt(82)).isEqualTo(RecordingMotionState.STATIONARY)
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

        assertThat(evidence.delivered(3_600).at(3_600)).isEqualTo(MotionReading.Unknown)
        assertThat(evidence.walk(fromSeconds = 3_600, toSeconds = 3_630, startCount = 5_001).at(3_630).state)
            .isEqualTo(RecordingMotionState.PEDESTRIAN)
    }

    @Test
    fun aCountReportedOnActivationCountsFromWhenListeningBegan() {
        // The counter's first report carries the time of the last step it ever counted.
        val evidence = listening().withSteps(StepCountSample(epochMillis = start - 7_200_000L, cumulativeSteps = 9_000))

        assertThat(evidence.confirmedAt(29)).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(evidence.confirmedAt(30)).isEqualTo(RecordingMotionState.STATIONARY)
    }

    @Test
    fun aReadingOlderThanTheLastIsIgnoredAndADroppedCountStartsOver() {
        val walked = listening().walk(fromSeconds = 0, toSeconds = 20, startCount = 5_000)
        val withStale = walked.steps(5, 4_000)
        assertThat(withStale.at(20)).isEqualTo(walked.at(20))

        val reset = walked.steps(21, 3)
        assertThat(reset.at(21).state).isEqualTo(RecordingMotionState.UNKNOWN)
        assertThat(reset.confirmedAt(51)).isEqualTo(RecordingMotionState.STATIONARY)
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
