package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.isWalkLiveAt
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The phone's clock is changed while no fix arrives, a hiker resting or a recording paused: what
 * Android's word of it does to the notification and the widgets, and that it does it once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WallClockChangeTest {
    private val clock = TestClock()
    private val poster = LocalFakeNotificationPoster()
    private val store = SyncWidgetStore()
    private val dispatcher = SyncWidgetDispatcher(store)
    private val notifications = LiveUpdateNotificationController(
        builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
        poster = poster,
        clock = clock
    )

    @Test
    fun aRestingHikersStopwatchIsPutRightOnceAndStaysRight() = runTest {
        val change = clockChange()
        val startedAt = clock.now()
        val walking = LiveUpdatePayload(
            LiveUpdateKind.FOLLOWING,
            "walk",
            "Thumsee Loop",
            LiveUpdateRunState.FOLLOWING,
            450.0,
            timerStartEpochMillis = startedAt.toEpochMilli()
        )
        notifications.onFollowingUpdate(walking)
        clock.advanceBy(Duration.ofMinutes(10))

        for (seconds in listOf(-3_600L, 3_600L, 3_600L)) {
            clock.set(clock.now().plusSeconds(seconds))
            val posted = poster.posted.size
            change.onTimeChanged()
            change.onTimeChanged()
            assertThat(poster.posted).hasSize(posted + 1)
        }
        val putRight = startedAt.plusSeconds(3_600L).toEpochMilli()
        assertThat(poster.posted.last().`when`).isEqualTo(putRight)

        // The next fix finds it right; so is what a changed preference posts again.
        val posted = poster.posted.size
        notifications.onFollowingUpdate(walking.copy(timerStartEpochMillis = putRight))
        assertThat(poster.posted).hasSize(posted)
        notifications.onPreferencesChanged(liveUpdatesEnabled = true, distanceUnit = DistanceUnit.IMPERIAL)
        assertThat(poster.posted.last().`when`).isEqualTo(putRight)
    }

    @Test
    fun aFixThatComesBeforeAndroidsWordLeavesNothingToPost() = runTest {
        val change = clockChange()
        val recording = LiveUpdatePayload(
            LiveUpdateKind.RECORDING,
            "rec",
            "Ridge",
            LiveUpdateRunState.RECORDING,
            100.0,
            timerStartEpochMillis = clock.nowEpochMillis()
        )
        notifications.onRecordingUpdate(recording)
        clock.set(clock.now().minusSeconds(3_600L))
        notifications.onRecordingUpdate(recording.copy(timerStartEpochMillis = clock.nowEpochMillis()))
        assertThat(poster.posted).hasSize(2)

        change.onTimeChanged()

        assertThat(poster.posted).hasSize(2)
        assertThat(poster.posted.last().`when`).isEqualTo(clock.nowEpochMillis())
    }

    @Test
    fun aRestingHikersWidgetStaysLiveWhenTheClockIsPutForward() = runTest {
        val hike = Hike(
            id = HikeId("thumsee"),
            title = "Thumsee Loop",
            dateEpochMillis = clock.nowEpochMillis(),
            distanceMeters = 4_200.0,
            route = listOf(RouteCoordinate(47.630, 12.860), RouteCoordinate(47.640, 12.870))
        )
        val walks = SyncWalkStub()
        walks.sessionState.value = TrailWalkSessionState(walkedHikeId = hike.id, phase = TrailWalkPhase.FOLLOWING)
        walks.progressState.value = TrailWalkProgressState(hikeId = hike.id, coveredFraction = 0.4)
        val walkSync = walkSync(walks, listOf(hike))
        walkSync.handleUpdate(
            TrailWalkWidgetSync.WalkSyncInput(walks.sessionState.value, walks.progressState.value)
        )
        val change = clockChange(walkSync = walkSync)
        val drawn = dispatcher.trailUpdates

        clock.set(clock.now().plusSeconds(3_600L))
        assertThat(store.loadSelectedTrail()?.isWalkLiveAt(clock.nowEpochMillis())).isFalse()
        change.onTimeChanged()

        assertThat(store.loadSelectedTrail()?.isWalkLiveAt(clock.nowEpochMillis())).isTrue()
        assertThat(store.loadSelectedTrail()?.updatedAtEpochMillis).isEqualTo(clock.nowEpochMillis())
        assertThat(dispatcher.trailUpdates).isEqualTo(drawn + 1)

        // The hiker's next fix, a moment later, has nothing to write for the change.
        clock.advanceBy(Duration.ofSeconds(5))
        walkSync.handleUpdate(
            TrailWalkWidgetSync.WalkSyncInput(walks.sessionState.value, walks.progressState.value)
        )
        assertThat(dispatcher.trailUpdates).isEqualTo(drawn + 1)
    }

    @Test
    fun aPausedRecordingsWidgetSaysWhenItStartedOnTheNewClock() = runTest {
        val startedAt = clock.now()
        val recordings = LocalFakeRecordingController()
        val recordingSync = recordingSync(recordings)
        val paused = RecordingSessionState(
            phase = RecordingPhase.PAUSED,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = startedAt.toEpochMilli()
        )
        recordingSync.handleUpdate(
            RecordingWidgetSync.RecordingSyncInput(
                state = paused,
                stats = RecordingStatsSnapshot(distanceMeters = 100.0, pointCount = 3),
                trace = RecordingTraceSnapshot(hikeId = HikeId("rec-1"), points = emptyList())
            )
        )
        val shownStart = checkNotNull(store.loadRecording()).clockStartEpochMillis
        val change = clockChange(recordingSync = recordingSync)
        val drawn = dispatcher.trailUpdates

        clock.set(clock.now().minusSeconds(3_600L))
        change.onTimeChanged()

        assertThat(store.loadRecording()?.clockStartEpochMillis).isEqualTo(shownStart - 3_600_000L)
        assertThat(store.loadRecording()?.isCapturingFixes).isFalse()
        assertThat(dispatcher.trailUpdates).isEqualTo(drawn + 1)
    }

    /** Android sends the same word for its 12/24-hour switch. */
    @Test
    fun withTheTimeUnchangedTheWidgetsAreOnlyDrawnAgain() = runTest {
        val change = clockChange()
        notifications.onRecordingUpdate(
            LiveUpdatePayload(
                LiveUpdateKind.RECORDING,
                "rec",
                "Ridge",
                LiveUpdateRunState.RECORDING,
                100.0,
                timerStartEpochMillis = clock.nowEpochMillis()
            )
        )

        change.onTimeChanged()

        assertThat(poster.posted).hasSize(1)
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(store.snapshotVersion.value).isEqualTo(0L)
    }

    private fun TestScope.clockChange(
        recordingSync: RecordingWidgetSync = recordingSync(LocalFakeRecordingController()),
        walkSync: TrailWalkWidgetSync = walkSync(SyncWalkStub(), emptyList())
    ) = WallClockChange(
        notificationController = notifications,
        recordingWidgetSync = recordingSync,
        trailWalkWidgetSync = walkSync,
        updateDispatcher = dispatcher,
        applicationScope = TestScope(UnconfinedTestDispatcher(testScheduler))
    )

    private fun TestScope.recordingSync(recordings: RecordingController) = RecordingWidgetSync(
        recordingController = recordings,
        snapshotStore = store,
        updateDispatcher = dispatcher,
        clock = clock,
        minuteTicks = SyncMinuteTicks(),
        defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
        applicationScope = backgroundScope
    )

    private fun TestScope.walkSync(walks: TrailWalkController, hikes: List<Hike>) = TrailWalkWidgetSync(
        trailWalkController = walks,
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(hikes),
        snapshotStore = store,
        updateDispatcher = dispatcher,
        clock = clock,
        defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
        applicationScope = backgroundScope
    )
}
