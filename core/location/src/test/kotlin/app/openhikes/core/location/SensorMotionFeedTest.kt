package app.openhikes.core.location

import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.FakeSignificantMotionSensor
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SensorMotionFeedTest {
    private val clock = TestClock()
    private val steps = FakeStepCountSensor(clock)
    private val movement = FakeSignificantMotionSensor()
    private var count = 20_000L

    @Test
    fun withoutAccessNothingRegistersAndTheStateStaysUnknown() = runTest {
        val access = FakeMotionSensorAccess(granted = false)
        withFeed(access) { feed ->
            feed.start()

            assertThat(steps.isListening).isFalse()
            assertThat(movement.isListening).isFalse()
            assertThat(access.refreshCount).isEqualTo(1)
            pass(seconds = 120)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aWalkThenARestAreHeardAndStopReleasesBothSensors() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            walk(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            // Standing still: the walk expires and, with both sensors quiet for 30 s, a rest.
            pass(seconds = 29)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            pass(seconds = 1)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)

            feed.stop()
            assertThat(steps.isListening).isFalse()
            assertThat(movement.isListening).isFalse()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            walk(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aRideWithoutStepsNeverTurnsIntoARest() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            pass(seconds = 30)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)

            // The car pulls away; the sensor fires once and never again for the whole ride.
            movement.move()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.MOVING)
            pass(seconds = 30)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            pass(seconds = 1_800)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aRestIsStillOnlyOnceAFlushConfirmsTheCounterHadNothingWaiting() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            pass(seconds = 29)
            assertThat(steps.flushCount).isEqualTo(0)
            pass(seconds = 1)
            assertThat(steps.flushCount).isEqualTo(1)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)

            // While still, the counter is asked again every ten seconds and the rest holds.
            pass(seconds = 60)
            assertThat(steps.flushCount).isEqualTo(7)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)
        }
    }

    @Test
    fun stepsWaitingInTheBatchAreNeverTakenForARest() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            // The screen goes off and the hiker walks on: the counter keeps every step to itself.
            steps.holdsBatch = true
            walk(seconds = 29)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)

            // The quiet window ends: the flush asked for delivers the walk before anything is said.
            walk(seconds = 1)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)
        }
    }

    @Test
    fun aCounterThatNeverConfirmsItsBatchNeverSaysStillAndIsNotAskedInALoop() = runTest {
        steps.completesFlushes = false
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            pass(seconds = 600)

            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            assertThat(steps.flushCount).isAtMost(60)
        }
    }

    @Test
    fun stillnessExpiresOnItsOwnOnceTheCounterStopsConfirmingIt() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            pass(seconds = 30)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)

            steps.completesFlushes = false
            pass(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)
            pass(seconds = 1)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            assertThat(feed.currentState()).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun theSensorsFollowTheAutoPauseSwitch() = runTest {
        val settings = LocalFakeUserSettingsRepository(UserSettings(autoPauseEnabled = false))
        withFeed(settings = settings) { feed ->
            feed.start()
            assertThat(steps.isListening).isFalse()
            assertThat(movement.isListening).isFalse()

            settings.setAutoPauseEnabled(true)
            assertThat(steps.listenerCount).isEqualTo(1)
            assertThat(movement.isListening).isTrue()

            settings.setAutoPauseEnabled(false)
            assertThat(steps.isListening).isFalse()
            assertThat(movement.isListening).isFalse()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun accessGrantedMidRecordingStartsTheSensorsAndWithdrawnReleasesThem() = runTest {
        val access = FakeMotionSensorAccess(granted = false)
        withFeed(access) { feed ->
            feed.start()
            assertThat(steps.isListening).isFalse()

            access.grant()
            assertThat(steps.listenerCount).isEqualTo(1)
            assertThat(movement.isListening).isTrue()
            steps.emit(count)
            walk(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            access.revoke()
            assertThat(steps.isListening).isFalse()
            assertThat(movement.isListening).isFalse()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)

            feed.stop()
            access.grant()
            assertThat(steps.isListening).isFalse()
        }
    }

    @Test
    fun everyStartBeginsAFreshRunWithOneListenerAndNothingCarriedOver() = runTest {
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            walk(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            feed.start()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            assertThat(steps.listenerCount).isEqualTo(1)
            assertThat(steps.startCount).isEqualTo(2)
            assertThat(steps.stopCount).isEqualTo(1)
            assertThat(movement.startCount).isEqualTo(2)
            assertThat(movement.stopCount).isEqualTo(1)

            // The earlier walk is not this run's: one reading of the counter is no walk.
            steps.emit(count)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aPhoneWithoutASignificantMotionSensorWalksButNeverRests() = runTest {
        movement.isAvailable = false
        withFeed { feed ->
            feed.start()
            steps.emit(count)
            walk(seconds = 20)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            pass(seconds = 600)
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aPhoneWithoutAStepCounterLeavesTheMovementSensorAlone() = runTest {
        steps.isAvailable = false
        withFeed { feed ->
            feed.start()

            assertThat(movement.isListening).isFalse()
            assertThat(feed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    private suspend fun TestScope.withFeed(
        access: FakeMotionSensorAccess = FakeMotionSensorAccess(),
        settings: LocalFakeUserSettingsRepository = LocalFakeUserSettingsRepository(),
        body: suspend TestScope.(SensorMotionFeed) -> Unit
    ) {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            body(SensorMotionFeed(steps, movement, access, settings, scope))
        } finally {
            scope.cancel()
        }
    }

    /** Two steps a second for [seconds], the counter reporting every second. */
    private fun TestScope.walk(seconds: Int) {
        repeat(seconds) {
            pass(seconds = 1)
            count += 2
            steps.emit(count)
        }
    }

    /** Moves the clock the readings are stamped on and the feed's timers on together. */
    private fun TestScope.pass(seconds: Int) {
        repeat(seconds) {
            clock.advanceBy(Duration.ofSeconds(1))
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()
        }
    }
}
