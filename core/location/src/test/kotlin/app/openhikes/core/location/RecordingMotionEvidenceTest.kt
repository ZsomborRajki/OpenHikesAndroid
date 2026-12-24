package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeSignificantMotionSensor
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Auto-Pause with the phone's own motion sensors, through the recorder and the real
 * [SensorMotionFeed] over fake sensors, positions, and clock, at the default five-minute stop.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingMotionEvidenceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aRestIndoorsWithoutGpsPausesOnceThePhoneIsStill() = runTest {
        withHarness { harness ->
            harness.startWalking(seconds = 60)

            // Into a hut: GPS is gone, and the hiker sits down.
            harness.stand(seconds = 30, withFixes = false)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)
            harness.stand(seconds = 270, withFixes = false)

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(harness.controller.state.value.isAutoPaused).isTrue()
            // The sensors keep listening through Auto-Pause, ready for the walk on.
            assertThat(harness.steps.listenerCount).isEqualTo(1)
            assertThat(harness.movement.isListening).isTrue()
        }
    }

    @Test
    fun withoutMotionAccessTheSameRestKeepsRecordingAsBefore() = runTest {
        withHarness(access = FakeMotionSensorAccess(granted = false)) { harness ->
            harness.startWalking(seconds = 60)
            harness.stand(seconds = 400, withFixes = false)

            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
        }
    }

    @Test
    fun aWalkThroughAGpsOutageIsNeverCalledAStop() = runTest {
        withHarness { harness ->
            harness.walkPastASignIntoAGorge()

            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.controller.state.value.isAutoPaused).isFalse()
            assertThat(harness.controller.trace.value.points.map { it.boundary }).doesNotContain(RouteBoundary.PAUSED)
        }
    }

    @Test
    fun onPositionsAloneTheSameGorgeLooksLikeAStop() = runTest {
        withHarness(access = FakeMotionSensorAccess(granted = false)) { harness ->
            harness.walkPastASignIntoAGorge()

            assertThat(harness.controller.trace.value.points.map { it.boundary }).contains(RouteBoundary.PAUSED)
        }
    }

    @Test
    fun aDriveAwayFromAnAutoPausedStopStaysPausedWhileTheSensorsStaySilent() = runTest {
        // The car pulls away and the significant-motion sensor, which Android lets miss a
        // movement, never fires: the phone still looks still. GPS speed must keep the stop.
        val drive: suspend Harness.() -> Unit = {
            startWalking(seconds = 60)
            stand(seconds = 300, withFixes = true)
            assertThat(controller.state.value.isAutoPaused).isTrue()
            repeat(120) {
                pass(seconds = 5)
                northMeters += 75.0
                locationFeed.emitFix(fixHere(speedMps = 15.0))
                assertThat(controller.state.value.isAutoPaused).isTrue()
            }
        }
        val withSensors = outcome(FakeMotionSensorAccess()) {
            drive()
            assertThat(motionFeed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)
            walk(seconds = 60)
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)
        }
        val withoutSensors = outcome(FakeMotionSensorAccess(granted = false)) {
            drive()
            walk(seconds = 60)
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        }

        withSensors.assertNoWorseThan(withoutSensors)
    }

    @Test
    fun rollingOnFromARestThroughAGpsOutageIsNeverPausedWithTheSensors() = runTest {
        // A wheelchair or a pushchair: no counted steps, the significant-motion sensor firing
        // now and then. The rest before it must not outlive the roll into a six-minute outage.
        val roll: suspend Harness.() -> Unit = {
            startRecordingStanding(seconds = 35)
            roll(seconds = 120, withFixes = true, moveEverySeconds = 20)
            roll(seconds = 360, withFixes = false, moveEverySeconds = 20)
            roll(seconds = 30, withFixes = true, moveEverySeconds = 20)
        }
        val withSensors = outcome(FakeMotionSensorAccess()) {
            roll()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        }
        val withoutSensors = outcome(FakeMotionSensorAccess(granted = false)) { roll() }

        assertThat(withSensors.firstAutoPausedSecond).isNull()
        withSensors.assertNoWorseThan(withoutSensors)
    }

    @Test
    fun aRollTheSensorStopsNoticingIsNeverTakenForARest() = runTest {
        // As above, but the sensor fires once as the roll begins and never again.
        val roll: suspend Harness.() -> Unit = {
            startRecordingStanding(seconds = 35)
            movement.move()
            roll(seconds = 120, withFixes = true, moveEverySeconds = null)
            roll(seconds = 360, withFixes = false, moveEverySeconds = null)
            roll(seconds = 30, withFixes = true, moveEverySeconds = null)
        }
        val withSensors = outcome(FakeMotionSensorAccess()) { roll() }
        val withoutSensors = outcome(FakeMotionSensorAccess(granted = false)) { roll() }

        assertThat(withSensors.firstAutoPausedSecond).isNull()
        withSensors.assertNoWorseThan(withoutSensors)
    }

    @Test
    fun aScrambleWithFewCountedStepsThroughAGpsOutageIsNeverPausedWithTheSensors() = runTest {
        // Hands on rock: a step counted every few seconds, never a walking cadence.
        val scramble: suspend Harness.() -> Unit = {
            startRecordingStanding(seconds = 35)
            repeat(96) {
                roll(seconds = 5, withFixes = it < 24 || it >= 90, moveEverySeconds = null)
                stepCount += 1
                steps.emit(stepCount)
            }
        }
        val withSensors = outcome(FakeMotionSensorAccess()) { scramble() }
        val withoutSensors = outcome(FakeMotionSensorAccess(granted = false)) { scramble() }

        assertThat(withSensors.firstAutoPausedSecond).isNull()
        withSensors.assertNoWorseThan(withoutSensors)
    }

    @Test
    fun theSensorsAreReadOnlyWhileAutoPauseIsOn() = runTest {
        val settings = LocalFakeUserSettingsRepository(UserSettings(autoPauseEnabled = false))
        withHarness(settings = settings) { harness ->
            harness.startWalking(seconds = 20)
            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()

            settings.setAutoPauseEnabled(true)
            assertThat(harness.steps.listenerCount).isEqualTo(1)
            assertThat(harness.movement.isListening).isTrue()
            harness.steps.emit(harness.stepCount)
            harness.walk(seconds = 20)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            settings.setAutoPauseEnabled(false)
            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun pointsTakenAtARestCarryNoStillnessMarkSoTheSensorsNeverChangeDistance() = runTest {
        withHarness { harness ->
            harness.startWalking(seconds = 60)
            harness.stand(seconds = 100, withFixes = true)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.STATIONARY)

            assertThat(harness.journalPoints().map { it.flags and RecordingPointFlags.MOTION_STATIONARY }.toSet())
                .containsExactly(RecordingPointFlags.NONE)
        }
    }

    @Test
    fun aManualPauseReleasesTheSensorsAndResumeStartsAFreshRun() = runTest {
        withHarness { harness ->
            harness.startWalking(seconds = 20)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            harness.controller.pause()
            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            harness.walk(seconds = 20, withFixes = false)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)

            harness.controller.resume()
            assertThat(harness.steps.listenerCount).isEqualTo(1)
            assertThat(harness.movement.isListening).isTrue()
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            harness.steps.emit(harness.stepCount)
            harness.walk(seconds = 20)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)
        }
    }

    @Test
    fun withdrawnAccessReleasesTheSensorsAndTheRecordingGoesOnOnGpsAlone() = runTest {
        val access = FakeMotionSensorAccess()
        withHarness(access = access) { harness ->
            harness.startWalking(seconds = 30)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)

            access.revoke()
            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)

            val pointsBefore = harness.controller.stats.value.pointCount
            harness.walk(seconds = 30)
            assertThat(harness.controller.stats.value.pointCount).isGreaterThan(pointsBefore)
            harness.stand(seconds = 400, withFixes = false)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        }
    }

    @Test
    fun aRecordingRecoveredAfterProcessDeathListensAfresh() = runTest {
        val journalDir = seedOpenJournal()
        withHarness(journalDir = journalDir) { harness ->
            harness.pass(seconds = 120)
            harness.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(harness.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(harness.steps.listenerCount).isEqualTo(1)
            assertThat(harness.steps.startCount).isEqualTo(1)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            harness.steps.emit(harness.stepCount)
            harness.walk(seconds = 20)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)
        }
    }

    @Test
    fun aRecordingRecoveredWithAccessWithdrawnResumesOnGpsAlone() = runTest {
        // Android ends the process when a permission is withdrawn, so this is how a mid-recording
        // withdrawal comes back.
        val journalDir = seedOpenJournal()
        withHarness(access = FakeMotionSensorAccess(granted = false), journalDir = journalDir) { harness ->
            harness.pass(seconds = 120)
            harness.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(harness.controller.state.value.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(harness.steps.isListening).isFalse()
            harness.walk(seconds = 20)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
        }
    }

    @Test
    fun aSecondRecordingStartsWithOneListenerAndNoStaleMotion() = runTest {
        withHarness { harness ->
            harness.startWalking(seconds = 30)
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.PEDESTRIAN)
            assertThat(harness.controller.stop(offeredTitle = "Morning Hike").isSuccess).isTrue()
            assertThat(harness.steps.isListening).isFalse()
            assertThat(harness.movement.isListening).isFalse()
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)

            harness.controller.start()
            assertThat(harness.steps.listenerCount).isEqualTo(1)
            assertThat(harness.steps.startCount).isEqualTo(2)
            assertThat(harness.movement.startCount).isEqualTo(2)
            harness.steps.emit(harness.stepCount)
            harness.locationFeed.emitFix(harness.fixHere(speedMps = 0.0))
            assertThat(harness.motionFeed.motionState.value).isEqualTo(RecordingMotionState.UNKNOWN)
            assertThat(harness.journalPoints().single().flags).isEqualTo(RecordingPointFlags.NONE)
        }
    }

    /** A walk, a 40 s stop at a sign with GPS, then six minutes on through a gorge GPS cannot see, and out. */
    private suspend fun Harness.walkPastASignIntoAGorge() {
        startWalking(seconds = 60)
        stand(seconds = 40, withFixes = true)
        walk(seconds = 360, withFixes = false)
        walk(seconds = 30)
    }

    /** A journal a recording left open when its process died. */
    private suspend fun TestScope.seedOpenJournal(): File {
        val journalDir = tempFolder.newFolder()
        val seedClock = TestClock()
        val journal = TrackJournal(journalDir, seedClock, UnconfinedTestDispatcher(testScheduler))
        val startedAt = seedClock.now().toEpochMilli()
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = startedAt, title = "Ridge")
        journal.append(pointAt(startedAt, northMeters = 0.0))
        journal.append(pointAt(startedAt + 10_000L, northMeters = 14.0))
        journal.close()
        return journalDir
    }

    /** What became of a recording: when it was first auto-paused, and the distance it kept. */
    private data class Outcome(val firstAutoPausedSecond: Long?, val distanceMeters: Double) {
        /** Never paused earlier, and never less distance, than [baseline] on GPS alone. */
        fun assertNoWorseThan(baseline: Outcome) {
            if (firstAutoPausedSecond != null) {
                assertThat(baseline.firstAutoPausedSecond).isNotNull()
                assertThat(firstAutoPausedSecond).isAtLeast(checkNotNull(baseline.firstAutoPausedSecond))
            }
            assertThat(distanceMeters).isAtLeast(baseline.distanceMeters - DISTANCE_TOLERANCE_METERS)
        }
    }

    private suspend fun TestScope.outcome(
        access: FakeMotionSensorAccess,
        scenario: suspend Harness.() -> Unit
    ): Outcome {
        var outcome: Outcome? = null
        withHarness(access = access) { harness ->
            harness.scenario()
            outcome = Outcome(harness.firstAutoPausedSecond, harness.controller.stats.value.distanceMeters)
        }
        return checkNotNull(outcome)
    }

    private suspend fun TestScope.withHarness(
        access: FakeMotionSensorAccess = FakeMotionSensorAccess(),
        journalDir: File = tempFolder.newFolder(),
        settings: LocalFakeUserSettingsRepository = LocalFakeUserSettingsRepository(),
        body: suspend (Harness) -> Unit
    ) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val steps = FakeStepCountSensor(clock)
        val movement = FakeSignificantMotionSensor()
        val userSettingsRepository = settings
        val motionFeed = SensorMotionFeed(steps, movement, access, userSettingsRepository, scope)
        val locationFeed = LocalFakeLocationFeed()
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = motionFeed,
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = LocalFakeHikeRepository(),
            journal = journal,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = hikeClock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        try {
            body(Harness(this, clock, steps, movement, motionFeed, locationFeed, journal, controller))
        } finally {
            scope.cancel()
        }
    }

    private class Harness(
        val test: TestScope,
        val clock: TestClock,
        val steps: FakeStepCountSensor,
        val movement: FakeSignificantMotionSensor,
        val motionFeed: SensorMotionFeed,
        val locationFeed: LocalFakeLocationFeed,
        val journal: TrackJournal,
        val controller: DefaultRecordingController
    ) {
        suspend fun journalPoints(): List<RecordingPoint> {
            controller.flushJournal()
            return checkNotNull(journal.loadSession()).points
        }

        var stepCount: Long = 30_000L
        var northMeters: Double = 0.0
        private var second: Long = 0L

        /** The second of the recording at which Auto-Pause first paused it, if it has. */
        var firstAutoPausedSecond: Long? = null
            private set

        /** Starts a recording standing still at the trailhead for [seconds], GPS on. */
        suspend fun startRecordingStanding(seconds: Int) {
            controller.start()
            steps.emit(stepCount)
            locationFeed.emitFix(fixHere(speedMps = 0.0))
            stand(seconds, withFixes = true)
        }

        /**
         * Moving on at walking pace without a counted step, the significant-motion sensor firing
         * every [moveEverySeconds] (never, when `null`), GPS every five seconds when [withFixes].
         */
        suspend fun roll(seconds: Int, withFixes: Boolean, moveEverySeconds: Int?) {
            repeat(seconds) {
                pass(seconds = 1)
                northMeters += WALKING_SPEED_MPS
                if (moveEverySeconds != null && second % moveEverySeconds == 0L) movement.move()
                if (withFixes && second % FIX_INTERVAL_SECONDS == 0L) locationFeed.emitFix(fixHere(WALKING_SPEED_MPS))
            }
        }

        /** Starts a recording, with the counter's report on activation, and walks off. */
        suspend fun startWalking(seconds: Int) {
            controller.start()
            steps.emit(stepCount)
            locationFeed.emitFix(fixHere(speedMps = 0.0))
            walk(seconds)
        }

        /** Two steps a second at 1.4 m/s, the counter reporting every second and GPS every five. */
        suspend fun walk(seconds: Int, withFixes: Boolean = true) {
            repeat(seconds) {
                pass(seconds = 1)
                northMeters += WALKING_SPEED_MPS
                stepCount += 2
                steps.emit(stepCount)
                if (withFixes && second % FIX_INTERVAL_SECONDS == 0L) locationFeed.emitFix(fixHere(WALKING_SPEED_MPS))
            }
        }

        suspend fun stand(seconds: Int, withFixes: Boolean) {
            repeat(seconds) {
                pass(seconds = 1)
                if (withFixes && second % FIX_INTERVAL_SECONDS == 0L) locationFeed.emitFix(fixHere(speedMps = 0.0))
            }
        }

        /** Moves the wall clock, the sensors' clock, and every timer on together. */
        fun pass(seconds: Int) {
            repeat(seconds) {
                second += 1
                clock.advanceBy(Duration.ofSeconds(1))
                test.testScheduler.advanceTimeBy(1_000L)
                test.testScheduler.runCurrent()
                if (firstAutoPausedSecond == null && controller.state.value.isAutoPaused) firstAutoPausedSecond = second
            }
        }

        fun fixHere(speedMps: Double): LocationFix = LocationFix(
            latitude = START_LATITUDE + northMeters / METERS_PER_DEGREE,
            longitude = START_LONGITUDE,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 540.0,
            verticalAccuracyMeters = 3.0,
            speedMps = speedMps
        )
    }

    private fun pointAt(epochMillis: Long, northMeters: Double) = RecordingPoint(
        latitude = START_LATITUDE + northMeters / METERS_PER_DEGREE,
        longitude = START_LONGITUDE,
        timestampEpochMillis = epochMillis,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        flags = RecordingPointFlags.NONE
    )

    private companion object {
        const val START_LATITUDE = 47.71842
        const val START_LONGITUDE = 12.83177
        const val METERS_PER_DEGREE = 111_195.0
        const val WALKING_SPEED_MPS = 1.4
        const val FIX_INTERVAL_SECONDS = 5L
        const val DISTANCE_TOLERANCE_METERS = 0.5
    }
}
