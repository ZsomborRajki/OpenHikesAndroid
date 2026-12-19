package app.openhikes.core.location

import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.location.StepEvidenceRecording.Companion.EAST_MID
import app.openhikes.core.location.StepEvidenceRecording.Companion.EAST_STEPS_PER_READING
import app.openhikes.core.location.StepEvidenceRecording.Companion.GAP_SECONDS
import app.openhikes.core.location.StepEvidenceRecording.Companion.LONG_EAST_MID
import app.openhikes.core.location.StepEvidenceRecording.Companion.LONG_GAP_SECONDS
import app.openhikes.core.location.StepEvidenceRecording.Companion.NORTH
import app.openhikes.core.location.StepEvidenceRecording.Companion.SOUTH
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertDrewOnGpsAlone
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertDrewTheLongEastBranch
import app.openhikes.core.location.StepEvidenceRecording.Companion.assertKeptForReview
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.StepCountSample
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Two-branch forks through the recording controller with the step-counter evidence source: a
 * dense approach walk to calibrate the stride, then a GPS gap across the fork. On the matcher's
 * diamond, two branches 4% apart, no count can pick the branch: steps are good to about 30%. On
 * the long fork, the east branch twice as long as the west, a credible count draws the east
 * branch the hiker walked, where GPS alone draws the shorter west one. Every count that is
 * missing, broken, or not this recording's own leaves the gap to GPS alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStepEvidenceTrailMatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aCredibleStepCountDrawsTheClearlyLongerBranchTheHikerWalked() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { withSteps ->
            withRecording(eastMid = LONG_EAST_MID) { gpsAlone ->
                gpsAlone.sensor.isAvailable = false
                withSteps.walkApproach()
                withSteps.crossTheLongFork()
                gpsAlone.walkApproach()
                gpsAlone.crossTheLongFork()

                assertDrewTheLongEastBranch(withSteps.stopAndPrepared())
                assertDrewOnGpsAlone(gpsAlone.stopAndPrepared())
            }
        }
    }

    @Test
    fun aRecordingCarryingAWalkStillResolvesTheForkFromItsOwnSteps() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            val now = recording.clock.now().toEpochMilli()
            // A trail walk's ground, handed over with its own clock: before any step was counted.
            val carried = (0..3).map { index ->
                RecordingPoint(
                    latitude = 47.7100 + index * 0.0010,
                    longitude = SOUTH.longitude,
                    timestampEpochMillis = now - 20 * 60_000L + index * 120_000L,
                    horizontalAccuracyMeters = RecordingSeed.CARRIED_ACCURACY_METERS,
                    flags = RecordingPointFlags.CARRIED
                )
            }
            val seed = RecordingSeed(startedAtEpochMillis = carried.first().timestampEpochMillis, points = carried)
            recording.walkApproach(seed = seed)
            recording.crossTheLongFork()

            assertDrewTheLongEastBranch(recording.stopAndPrepared())
        }
    }

    /** 338 steps across the diamond, about the east branch: the west one is 4% shorter, well within a count's error. */
    @Test
    fun aCredibleCountLeavesBranchesOfAboutTheSameLengthForReview() = runTest {
        withRecording { recording ->
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = EAST_STEPS_PER_READING)
            // The count was credible: what keeps the fork for review is its error, not its absence.
            val evidence = recording.evidenceNow().values.single()
            assertThat(evidence.minimumMeters).isLessThan(DIAMOND_WEST_METERS)
            assertThat(evidence.maximumMeters).isGreaterThan(DIAMOND_EAST_METERS)

            assertKeptForReview(recording.stopAndPrepared())
        }
    }

    @Test
    fun withoutAStepCounterTheForkStaysForTheHikerToReview() = runTest {
        withRecording { recording ->
            recording.sensor.isAvailable = false
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = EAST_STEPS_PER_READING)

            assertKeptForReview(recording.stopAndPrepared())
        }
    }

    @Test
    fun missingReadingsAcrossTheGapLeaveItForReview() = runTest {
        withRecording { recording ->
            recording.walkApproach()
            // Nothing reaches the app until well after the gap's last fix.
            recording.clock.advanceBy(Duration.ofSeconds(GAP_SECONDS))
            recording.locationFeed.emitFix(recording.fixAt(NORTH))
            recording.clock.advanceBy(Duration.ofSeconds(60))
            recording.steps += 13 * EAST_STEPS_PER_READING + 100
            recording.emitSteps()

            assertKeptForReview(recording.stopAndPrepared())
        }
    }

    /** A reboot, or the counter starting over, inside the gap: the count across it is unknown. */
    @Test
    fun aCounterResetInsideTheGapLeavesItForReview() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            recording.walkApproach()
            recording.crossTheGap(
                stepsPerReading = EAST_STEPS_PER_READING,
                resetAfterReading = 6,
                gapSeconds = LONG_GAP_SECONDS
            )

            assertDrewOnGpsAlone(recording.stopAndPrepared())
        }
    }

    /** A count a few steps lower than the one before, and one below zero: neither is a count. */
    @Test
    fun aCountThatGoesBackwardsLeavesTheGapToGpsAlone() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            recording.walkApproach()
            recording.crossTheLongFork { reading ->
                if (reading == 10) recording.sensor.emit(recording.steps - 5)
                if (reading == 12) recording.sensor.emit(-1)
            }

            assertDrewOnGpsAlone(recording.stopAndPrepared())
        }
    }

    @Test
    fun aFewStepsOnTheSpotNeverBendTheRoute() = runTest {
        withRecording { recording ->
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = 2)

            assertKeptForReview(recording.stopAndPrepared())
        }
    }

    @Test
    fun aCountNoHikerCouldStepLeavesItForReview() = runTest {
        withRecording { recording ->
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = 60)

            assertKeptForReview(recording.stopAndPrepared())
        }
    }

    /**
     * Auto-Pause's listener has the counter running while the hiker has not yet agreed to path
     * evidence, and they agree in the middle of the gap with the screen off. The shared
     * registration hands the joining listener its last reading, two minutes old, from before the
     * hiker agreed: it counts as the count when listening began, so the gap, begun before then,
     * has no count. The walk on past the fork calibrates the stride, so the same agreement at the
     * gap's start does settle it.
     */
    @Test
    fun aStaleReadingHandedToALateListenerNeverReachesBackBeforeItListened() = runTest {
        for (agreedAtReading in listOf(12, 0)) {
            withRecording(eastMid = LONG_EAST_MID, settings = NOT_YET_AGREED) { recording ->
                val autoPause = OtherFeatureListener()
                assertThat(recording.sensor.start(autoPause)).isTrue()
                recording.walkApproach()
                assertThat(recording.sensor.listenerCount).isEqualTo(1)
                recording.sensor.holdsBatch = true
                if (agreedAtReading == 0) recording.userSettings.setMotionDisclosureAccepted(2)
                recording.crossTheLongFork { reading ->
                    if (reading == agreedAtReading) recording.userSettings.setMotionDisclosureAccepted(2)
                }
                assertThat(recording.sensor.listenerCount).isEqualTo(2)
                recording.sensor.holdsBatch = false
                recording.sensor.deliverBatch()
                recording.walkOnNorth(fixes = 30)

                if (agreedAtReading == 0) {
                    assertThat(recording.evidenceNow()).hasSize(1)
                    assertDrewTheLongEastBranch(recording.stopAndPrepared())
                } else {
                    assertThat(recording.evidenceNow()).isEmpty()
                    assertDrewOnGpsAlone(recording.stopAndPrepared())
                }
                recording.sensor.stop(autoPause)
            }
        }
    }

    /**
     * A counter whose flush never answers: Stop gives the whole answer three seconds, then saves
     * on GPS alone, and no listener is left behind on the counter.
     */
    @Test
    fun aSensorThatNeverAnswersTimesOutAndTheSaveStillSucceeds() = runTest {
        withRecording { recording ->
            recording.sensor.flushGate = CompletableDeferred()
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = EAST_STEPS_PER_READING)

            val stopAskedAt = testScheduler.currentTime
            val prepared = recording.stopAndPrepared()

            assertThat(testScheduler.currentTime - stopAskedAt)
                .isAtMost(RecordingLiveTrailMatcher.DISTANCE_EVIDENCE_BUDGET_MILLIS)
            assertKeptForReview(prepared)
            assertThat(recording.sensor.listenerCount).isEqualTo(0)
        }
    }

    @Test
    fun stepsWhilePausedAreNotCountedAndCountingResumesWithTheRecording() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            recording.walkApproach()
            recording.controller.pause()
            assertThat(recording.sensor.isListening).isFalse()
            // Walking about at the viewpoint while paused: the stopped counter's readings are lost.
            repeat(6) {
                recording.clock.advanceBy(Duration.ofSeconds(10))
                recording.steps += 18
                recording.emitSteps()
            }
            recording.controller.resume()
            recording.clock.advanceBy(Duration.ofSeconds(1))
            recording.locationFeed.emitFix(recording.fixAt(SOUTH))
            assertThat(recording.sensor.isListening).isTrue()
            recording.emitSteps()
            recording.crossTheLongFork()

            val prepared = recording.stopAndPrepared()

            assertDrewTheLongEastBranch(prepared)
            assertThat(prepared.route.count { it.boundary != null }).isEqualTo(1)
        }
    }

    /**
     * A pause inside the gap: the hiker walked part of it, paused, and walked on before GPS came
     * back. A count never bridges a pause, and nor does the route.
     */
    @Test
    fun aPauseInsideTheGapIsNeverBridgedByTheCount() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            recording.walkApproach()
            recording.crossTheGap(stepsPerReading = 18, gapSeconds = 170, emitSteps = true) { reading ->
                if (reading == 8) {
                    recording.controller.pause()
                    recording.clock.advanceBy(Duration.ofMinutes(5))
                    recording.controller.resume()
                }
            }
            val prepared = recording.stopAndPrepared()

            assertThat(prepared.route.count { it.boundary != null }).isEqualTo(1)
            assertThat(prepared.route.none { it.longitude > EAST_MID.longitude }).isTrue()
        }
    }

    @Test
    fun theLastHikesStepsNeverReachTheNextOne() = runTest {
        withRecording(eastMid = LONG_EAST_MID) { recording ->
            val startedAt = recording.clock.now()
            recording.walkApproach()
            recording.crossTheLongFork()
            assertDrewTheLongEastBranch(recording.stopAndPrepared())
            assertThat(recording.sensor.isListening).isFalse()

            // The same walk at the very same times, with a counter that now stays silent: the
            // first hike's readings would cover every leg if any of them had been kept.
            recording.clock.set(startedAt)
            recording.walkApproach(emitSteps = false)
            recording.crossTheGap(stepsPerReading = 0, emitSteps = false, gapSeconds = LONG_GAP_SECONDS)

            assertDrewOnGpsAlone(recording.stopAndPrepared())
        }
    }

    private suspend fun TestScope.withRecording(
        eastMid: GeoCoordinate = EAST_MID,
        settings: UserSettings = StepEvidenceRecording.AGREED,
        clock: TestClock = TestClock(),
        block: suspend (StepEvidenceRecording) -> Unit
    ) {
        val recording = StepEvidenceRecording(
            testScope = this,
            journalDirectory = tempFolder.newFolder(),
            eastMid = eastMid,
            settings = settings,
            clock = clock
        )
        try {
            block(recording)
        } finally {
            recording.close()
        }
    }

    /** Another feature's listener on the shared counter, as Auto-Pause's motion evidence is. */
    private class OtherFeatureListener : StepCountSensor.Listener {
        val readings = ArrayList<StepCountSample>()

        override fun onReading(sample: StepCountSample) {
            readings += sample
        }

        override fun onDelivered(throughEpochMillis: Long) = Unit
    }

    private companion object {
        val NOT_YET_AGREED = StepEvidenceRecording.AGREED.copy(motionDisclosureAcceptedVersion = 0)

        /** The diamond's branches: south to north through the west and the east midpoint. */
        val DIAMOND_WEST_METERS = RouteGeometry.distanceMeters(SOUTH, StepEvidenceRecording.WEST_MID) +
            RouteGeometry.distanceMeters(StepEvidenceRecording.WEST_MID, NORTH)
        val DIAMOND_EAST_METERS = RouteGeometry.distanceMeters(SOUTH, EAST_MID) +
            RouteGeometry.distanceMeters(EAST_MID, NORTH)
    }
}
