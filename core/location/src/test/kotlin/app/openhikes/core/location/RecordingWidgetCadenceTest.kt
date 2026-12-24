package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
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
 * What a recording publishes for the home screen widgets, and when, driven through the recording
 * controller by fixes as a walk sends them: the first line and distance seconds after Start, then
 * the figures as each minute turns, and Pause, Resume and Stop at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingWidgetCadenceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun theWidgetGetsTheFirstLineAtOnceAndKeepsUpWithTheWalkMinuteByMinute() = runTest {
        val harness = createHarness()
        try {
            harness.controller.start()
            val waiting = harness.published()
            assertThat(waiting.pointCount).isEqualTo(0)
            assertThat(waiting.isCapturingFixes).isTrue()

            // The first two fixes, five seconds apart: a line and a distance to draw, at once.
            harness.walk(steps = 2)
            val firstLine = harness.published()
            assertThat(firstLine.pointCount).isEqualTo(2)
            assertThat(firstLine.polyline).hasSize(2)
            assertThat(firstLine.distanceMeters).isGreaterThan(0.0)
            assertThat(firstLine.distanceMeters).isEqualTo(harness.controller.stats.value.distanceMeters)

            // Walking on inside the minute writes nothing more…
            val updatesBefore = harness.dispatcher.trailUpdates
            harness.walk(steps = 10)
            assertThat(harness.controller.stats.value.pointCount).isGreaterThan(2)
            assertThat(harness.published()).isEqualTo(firstLine)

            // …until the minute turns: then the widget has what the recording screen has.
            harness.ticks.tick()
            harness.assertWidgetMatchesRecording()
            assertThat(harness.dispatcher.trailUpdates).isEqualTo(updatesBefore + 1)
            assertThat(harness.dispatcher.clockRedraws).isEqualTo(0)

            // A minute with nothing new only redraws the clock.
            val unchanged = harness.published()
            harness.ticks.tick()
            assertThat(harness.published()).isEqualTo(unchanged)
            assertThat(harness.dispatcher.trailUpdates).isEqualTo(updatesBefore + 1)
            assertThat(harness.dispatcher.clockRedraws).isEqualTo(1)

            harness.walk(steps = 6)
            harness.ticks.tick()
            harness.assertWidgetMatchesRecording()

            harness.walk(steps = 3)
            harness.controller.pause()
            assertThat(harness.published().isCapturingFixes).isFalse()
            harness.assertWidgetMatchesRecording()

            harness.clock.advanceBy(Duration.ofMinutes(3))
            harness.controller.resume()
            assertThat(harness.published().isCapturingFixes).isTrue()

            // After Resume the widget follows the walk as before.
            harness.walk(steps = 8)
            harness.ticks.tick()
            harness.assertWidgetMatchesRecording()
            assertThat(harness.published().pauseIndices).isNotEmpty()

            harness.walk(steps = 2)
            harness.controller.stop(customName = "Ridge Walk", offeredTitle = null).getOrThrow()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.store.loadRecording()).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    /**
     * The process recording a hike dies with the hike on the widgets. The next launch's recovery
     * keeps the hike unsaved (its draft cannot be written): the widgets stop showing a recording
     * under way. A launch whose recovery carries the recording on shows it still.
     */
    @Test
    fun aRecordingKeptAtTheNextLaunchNoLongerShowsAsUnderWay() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val store = SyncWidgetStore()
        val widgets = SyncWidgetDispatcher(store)

        val dying = launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock)
        val ticks = SyncMinuteTicks()
        startSync(dying, store, widgets, ticks, dispatcher)
        dying.walkWithAPause()
        ticks.tick()
        val sessionId = checkNotNull(dying.controller.state.value.sessionId)
        assertThat(store.loadRecording()?.sessionId).isEqualTo(sessionId)
        dying.end()
        assertThat(store.loadRecording()?.isCapturingFixes).isTrue()

        // A launch that brings the recording back shows it as before.
        val resumed = launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock)
        try {
            startSync(resumed, store, widgets, SyncMinuteTicks(), dispatcher)
            resumed.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(resumed.controller.state.value.sessionId).isEqualTo(sessionId)
            assertThat(store.loadRecording()?.sessionId).isEqualTo(sessionId)
        } finally {
            resumed.end()
        }

        // A launch that keeps it unsaved: a hike waits, and no recording is under way.
        val library = LocalFakeHikeRepository().apply { failingDraftClaims = 1 }
        val keeping = launchRecordingEngine(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
        try {
            startSync(keeping, store, widgets, SyncMinuteTicks(), dispatcher)
            val updates = widgets.trailUpdates
            keeping.controller.recoverOpenSession(automaticallyResume = true)
            val state = keeping.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(state.keptRecording?.sessionId).isEqualTo(sessionId)
            assertThat(store.loadRecording()).isNull()
            assertThat(widgets.trailUpdates).isEqualTo(updates + 1)
        } finally {
            keeping.end()
        }
    }

    private fun startSync(
        launch: RecordingEngineLaunch,
        store: SyncWidgetStore,
        widgets: SyncWidgetDispatcher,
        ticks: SyncMinuteTicks,
        dispatcher: CoroutineDispatcher
    ) = RecordingWidgetSync(
        recordingController = launch.controller,
        snapshotStore = store,
        updateDispatcher = widgets,
        clock = launch.clock,
        minuteTicks = ticks,
        defaultDispatcher = dispatcher,
        applicationScope = launch.scope
    ).start()

    private fun TestScope.createHarness(): Harness {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val locationFeed = LocalFakeLocationFeed()
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = LocalFakeHikeRepository(),
            journal = TrackJournal(tempFolder.newFolder(), hikeClock, dispatcher, flushScope = scope),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                LocalFakeHikeReminderNotifier(),
                userSettingsRepository,
                hikeClock,
                scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        val store = SyncWidgetStore()
        val widgetDispatcher = SyncWidgetDispatcher(store)
        val ticks = SyncMinuteTicks()
        RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = widgetDispatcher,
            clock = clock,
            minuteTicks = ticks,
            defaultDispatcher = dispatcher,
            applicationScope = scope
        ).start()
        return Harness(clock, scope, locationFeed, controller, store, widgetDispatcher, ticks)
    }

    private class Harness(
        val clock: TestClock,
        val scope: CoroutineScope,
        private val locationFeed: LocalFakeLocationFeed,
        val controller: DefaultRecordingController,
        val store: SyncWidgetStore,
        val dispatcher: SyncWidgetDispatcher,
        val ticks: SyncMinuteTicks
    ) {
        private var latitude = START_LATITUDE

        /** A hiker walking north at about 1.4 m/s, a fix every five seconds. */
        suspend fun walk(steps: Int) {
            repeat(steps) {
                latitude += STEP_DEGREES
                locationFeed.emitFix(
                    LocationFix(
                        latitude = latitude,
                        longitude = LONGITUDE,
                        timestampEpochMillis = clock.nowEpochMillis(),
                        horizontalAccuracyMeters = 4.0,
                        elevationMeters = 540.0,
                        verticalAccuracyMeters = 3.0,
                        speedMps = 1.4
                    )
                )
                clock.advanceBy(Duration.ofSeconds(FIX_INTERVAL_SECONDS))
            }
        }

        suspend fun published(): SharedRecordingSnapshot = checkNotNull(store.loadRecording())

        suspend fun assertWidgetMatchesRecording() {
            val snapshot = published()
            val stats = controller.stats.value
            assertThat(snapshot.pointCount).isEqualTo(stats.pointCount)
            assertThat(snapshot.distanceMeters).isEqualTo(stats.distanceMeters)
            assertThat(snapshot.polyline).hasSize(controller.trace.value.points.size)
        }
    }

    private companion object {
        const val START_LATITUDE = 47.718
        const val LONGITUDE = 12.83177
        const val STEP_DEGREES = 0.00006
        const val FIX_INTERVAL_SECONDS = 5L
    }
}
