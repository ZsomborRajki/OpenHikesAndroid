package app.openhikes.core.location

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What the home screen widgets are given of a recording and a followed walk once the phone's clock was changed. */
class WidgetSyncClockChangeTest {
    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun theRecordingWidgetKeepsUpAfterAClockChange() = runTest {
        for (change in listOf(-3_600L, 3_600L)) {
            val clock = TestClock(startInstant)
            val store = SyncWidgetStore()
            val dispatcher = SyncWidgetDispatcher(store)
            val sync = recordingSync(clock, store, dispatcher)
            val state = RecordingSessionState(
                phase = RecordingPhase.RECORDING,
                sessionId = "rec-1",
                sessionStartedAtEpochMillis = clock.nowEpochMillis()
            )
            sync.handleUpdate(recordingInput(state, distance = 100.0, points = 3))
            clock.set(clock.now().plusSeconds(change))
            val updates = dispatcher.trailUpdates

            // Standing still: the clock the widget runs on from the snapshot is put right, once.
            sync.onMinuteTick()
            assertThat(store.loadRecording()?.updatedAtEpochMillis).isEqualTo(clock.nowEpochMillis())
            assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)
            clock.advanceBy(Duration.ofMinutes(1))
            sync.onMinuteTick()
            assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)
        }
    }

    @Test
    fun theWidgetsBackstopAndAWalksNextSnapshotWaitNoLongerWhenTheClockIsPutBack() = runTest {
        val clock = TestClock(startInstant)
        val recordingStore = SyncWidgetStore()
        val recordingSync = recordingSync(clock, recordingStore, SyncWidgetDispatcher(recordingStore))
        val state = RecordingSessionState(
            phase = RecordingPhase.RECORDING,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val walkStore = SyncWidgetStore()
        val walkSync = TrailWalkWidgetSync(
            trailWalkController = SyncWalkStub(),
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            snapshotStore = walkStore,
            updateDispatcher = SyncWidgetDispatcher(walkStore),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val session = TrailWalkSessionState(walkedHikeId = hike.id, phase = TrailWalkPhase.FOLLOWING)
        fun walkAt(fraction: Double) = TrailWalkWidgetSync.WalkSyncInput(
            session,
            TrailWalkProgressState(hikeId = hike.id, coveredFraction = fraction)
        )
        recordingSync.handleUpdate(recordingInput(state, distance = 100.0, points = 3))
        walkSync.handleUpdate(walkAt(0.1))

        clock.set(clock.now().minusSeconds(3_600L))
        clock.advanceBy(Duration.ofMillis(TrailWidgetPolicy.WALK_SNAPSHOT_THROTTLE_MILLIS))
        walkSync.handleUpdate(walkAt(0.2))
        assertThat(walkStore.loadSelectedTrail()?.walk?.coveredFraction).isEqualTo(0.2)

        clock.advanceBy(Duration.ofMillis(TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS))
        recordingSync.handleUpdate(recordingInput(state, distance = 900.0, points = 25))
        assertThat(recordingStore.loadRecording()?.pointCount).isEqualTo(25)
    }

    private fun TestScope.recordingSync(
        clock: TestClock,
        store: SyncWidgetStore,
        dispatcher: SyncWidgetDispatcher
    ): RecordingWidgetSync = RecordingWidgetSync(
        recordingController = LocalFakeRecordingController(),
        snapshotStore = store,
        updateDispatcher = dispatcher,
        clock = clock,
        minuteTicks = SyncMinuteTicks(),
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        applicationScope = backgroundScope
    )

    private fun recordingInput(
        state: RecordingSessionState,
        distance: Double = 0.0,
        points: Int = 0,
        trace: List<RouteCoordinate> = emptyList()
    ): RecordingWidgetSync.RecordingSyncInput = RecordingWidgetSync.RecordingSyncInput(
        state = state,
        stats = RecordingStatsSnapshot(distanceMeters = distance, pointCount = points),
        trace = RecordingTraceSnapshot(hikeId = state.sessionId?.let(::HikeId), points = trace)
    )

    private fun sampleWalkHike(nowEpochMillis: Long): Hike = Hike(
        id = HikeId("thumsee"),
        title = "Thumsee Loop",
        dateEpochMillis = nowEpochMillis,
        distanceMeters = 4_200.0,
        tintHex = "#34C759FF",
        route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 530.0),
            RouteCoordinate(47.635, 12.865, elevationMeters = 620.0),
            RouteCoordinate(47.640, 12.870, elevationMeters = 700.0)
        )
    )
}
