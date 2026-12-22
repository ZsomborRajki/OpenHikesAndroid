package app.openhikes.core.location

import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.isWalkLiveAt
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class RecordingAndWalkWidgetSyncTest {
    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun recordingSyncPublishesStartFirstFixFirstLineAndBackstopAndClearsOnIdle() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val sync = RecordingWidgetSync(
            recordingController = LocalFakeRecordingController(),
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        val waitingState = RecordingSessionState(
            phase = RecordingPhase.WAITING_FOR_FIX,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = clock.nowEpochMillis()
        )
        sync.handleUpdate(recordingInput(waitingState))
        assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-1")
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(1)

        val p1 = RouteCoordinate(47.63, 12.86, elevationMeters = 600.0)
        val recordingState = waitingState.copy(phase = RecordingPhase.RECORDING)
        sync.handleUpdate(recordingInput(recordingState, distance = 0.0, points = 1, trace = listOf(p1)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(1)
        assertThat(dispatcher.trailUpdates).isEqualTo(2)

        // The line's second point is the first line and distance the widget can draw: written at
        // once. The recording's figures change one update before its line does, and the line is
        // what is waited for.
        clock.advanceBy(Duration.ofSeconds(5))
        val p2 = RouteCoordinate(47.631, 12.861, elevationMeters = 610.0)
        sync.handleUpdate(recordingInput(recordingState, distance = 130.0, points = 2, trace = listOf(p1)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(1)
        assertThat(dispatcher.trailUpdates).isEqualTo(2)
        sync.handleUpdate(recordingInput(recordingState, distance = 130.0, points = 2, trace = listOf(p1, p2)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(2)
        assertThat(store.loadRecording()?.polyline).hasSize(2)
        assertThat(dispatcher.trailUpdates).isEqualTo(3)

        // Later fixes wait for the minute, or for the backstop when no minute comes.
        clock.advanceBy(Duration.ofSeconds(30))
        sync.handleUpdate(recordingInput(recordingState, distance = 180.0, points = 3, trace = listOf(p1, p2)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(2)
        assertThat(dispatcher.trailUpdates).isEqualTo(3)

        clock.advanceBy(Duration.ofMillis(TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS))
        sync.handleUpdate(recordingInput(recordingState, distance = 900.0, points = 25, trace = listOf(p1, p2)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(25)
        assertThat(dispatcher.trailUpdates).isEqualTo(4)

        sync.handleUpdate(recordingInput(RecordingSessionState(phase = RecordingPhase.IDLE)))
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(5)
        assertThat(dispatcher.tileUpdates).isEqualTo(3)
    }

    @Test
    fun coldStartRetainsStoredRecordingUntilRecoverySettlesThenClearsOnceWithoutPolling() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val controller = ControllableSyncRecordingController()
        val staleA = activeRecordingSnapshot(
            coord = app.openhikes.core.model.GeoCoordinate(47.63, 12.86),
            nowEpochMillis = clock.nowEpochMillis()
        ).copy(sessionId = "rec-a")
        store.saveRecording(staleA)
        val sync = RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        // Initial cold IDLE (truth unknown) and RECOVERING must never clear stored recording A.
        sync.handleUpdate(recordingInput(controller.state.value))
        assertThat(store.loadRecording()).isEqualTo(staleA)
        assertThat(dispatcher.trailUpdates).isEqualTo(0)

        controller.stateFlow.value = RecordingSessionState(phase = RecordingPhase.RECOVERING)
        sync.handleUpdate(recordingInput(controller.state.value))
        assertThat(store.loadRecording()).isEqualTo(staleA)
        assertThat(dispatcher.trailUpdates).isEqualTo(0)

        // Once recovery settles to IDLE, stale A is cleared and both widgets + tile are refreshed.
        val readsBeforeSettle = store.loadRecordingCalls
        controller.stateFlow.value = RecordingSessionState(phase = RecordingPhase.IDLE, recoverySettled = true)
        sync.handleUpdate(recordingInput(controller.state.value))
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(2) // RECOVERING + cleared
        assertThat(store.loadRecordingCalls - readsBeforeSettle).isEqualTo(2) // 1 in reconcile + 1 in assert above

        // Subsequent IDLE emissions must not poll loadRecording again.
        val readsAfterSettle = store.loadRecordingCalls
        sync.handleUpdate(recordingInput(RecordingSessionState(phase = RecordingPhase.IDLE, recoverySettled = true)))
        sync.handleUpdate(recordingInput(RecordingSessionState(phase = RecordingPhase.IDLE, recoverySettled = true)))
        assertThat(store.loadRecordingCalls).isEqualTo(readsAfterSettle)
    }

    @Test
    fun coldStartWithRecoverableSessionKeepsStoredSnapshotWithoutClearing() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val controller = ControllableSyncRecordingController()
        val storedA = activeRecordingSnapshot(
            coord = app.openhikes.core.model.GeoCoordinate(47.63, 12.86),
            nowEpochMillis = clock.nowEpochMillis()
        ).copy(sessionId = "rec-a")
        store.saveRecording(storedA)
        val sync = RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        sync.handleUpdate(recordingInput(controller.state.value))
        controller.stateFlow.value = RecordingSessionState(phase = RecordingPhase.RECOVERING)
        sync.handleUpdate(recordingInput(controller.state.value))
        controller.stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.PAUSED,
            sessionId = "rec-a",
            sessionStartedAtEpochMillis = clock.nowEpochMillis(),
            recoverySettled = true
        )
        sync.handleUpdate(recordingInput(controller.state.value, distance = 400.0, points = 12))

        assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-a")
    }

    @Test
    fun coldStartClearsStaleRecordingWhenRecoverySettlesToKeptOrUnreadable() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val controller = ControllableSyncRecordingController()
        val staleA = activeRecordingSnapshot(
            coord = app.openhikes.core.model.GeoCoordinate(47.63, 12.86),
            nowEpochMillis = clock.nowEpochMillis()
        ).copy(sessionId = "rec-a")
        store.saveRecording(staleA)
        val sync = RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        controller.stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.IDLE,
            keptRecording = KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY),
            recoverySettled = true
        )
        sync.handleUpdate(recordingInput(controller.state.value))

        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(1)
    }

    @Test
    fun staleRecordingAIsClearedWhenRecoveryOfAnotherEndedJournalSettlesKept() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val controller = ControllableSyncRecordingController()
        val staleA = activeRecordingSnapshot(
            coord = app.openhikes.core.model.GeoCoordinate(47.63, 12.86),
            nowEpochMillis = clock.nowEpochMillis()
        ).copy(sessionId = "rec-a")
        store.saveRecording(staleA)
        val sync = RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        // The journal holds B, ended but unsaved, which no snapshot was ever written for.
        sync.handleUpdate(recordingInput(controller.state.value))
        controller.stateFlow.value = RecordingSessionState(phase = RecordingPhase.RECOVERING, sessionId = "rec-b")
        sync.handleUpdate(recordingInput(controller.state.value))
        assertThat(store.loadRecording()).isEqualTo(staleA)

        controller.stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.IDLE,
            keptRecording = KeptRecording(sessionId = "rec-b", waitsFor = KeptRecordingWait.LIBRARY),
            recoverySettled = true
        )
        sync.handleUpdate(recordingInput(controller.state.value))

        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(2) // RECOVERING + cleared

        // Settled, later idle updates read nothing more.
        val readsAfterSettle = store.loadRecordingCalls
        sync.handleUpdate(recordingInput(controller.state.value))
        assertThat(store.loadRecordingCalls).isEqualTo(readsAfterSettle)
    }

    @Test
    fun coldStartCleanupOfStaleRecordingANeverClearsNewerRecordingB() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val controller = ControllableSyncRecordingController()
        val staleA = activeRecordingSnapshot(
            coord = app.openhikes.core.model.GeoCoordinate(47.63, 12.86),
            nowEpochMillis = clock.nowEpochMillis()
        ).copy(sessionId = "rec-a")
        val newerB = staleA.copy(sessionId = "rec-b")
        store.saveRecording(staleA)
        // Simulate B writing its snapshot right before cleanup of A calls clearRecording("rec-a").
        store.beforeClearRecording = { store.saveRecording(newerB) }
        val sync = RecordingWidgetSync(
            recordingController = controller,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        controller.stateFlow.value = RecordingSessionState(phase = RecordingPhase.IDLE, recoverySettled = true)
        sync.handleUpdate(recordingInput(controller.state.value))

        assertThat(store.loadRecording()).isEqualTo(newerB)
        assertThat(dispatcher.trailUpdates).isEqualTo(0)
        assertThat(dispatcher.tileUpdates).isEqualTo(0)
    }

    @Test
    fun aMinuteThatWaitedWhileStopSavesTheRecordingWritesNothing() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val sync = recordingSync(clock, store, dispatcher)
        val recording = RecordingSessionState(
            phase = RecordingPhase.RECORDING,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val p1 = RouteCoordinate(47.63, 12.86)
        val p2 = RouteCoordinate(47.631, 12.861)
        val p3 = RouteCoordinate(47.632, 12.862)
        sync.handleUpdate(recordingInput(recording, distance = 130.0, points = 2, trace = listOf(p1, p2)))
        // A fix after the last write, not yet written when Stop is pressed.
        sync.handleUpdate(recordingInput(recording, distance = 260.0, points = 3, trace = listOf(p1, p2, p3)))
        val written = checkNotNull(store.loadRecording())
        assertThat(written.pointCount).isEqualTo(2)
        val updates = dispatcher.trailUpdates

        // Stop: the recording is being saved. The minute that waited for it writes nothing.
        sync.handleUpdate(recordingInput(recording.copy(phase = RecordingPhase.SAVING), points = 3))
        sync.onMinuteTick()
        assertThat(store.loadRecording()).isEqualTo(written)
        assertThat(dispatcher.trailUpdates).isEqualTo(updates)

        // Saved: the widgets no longer show a recording, and a later minute brings none back.
        sync.handleUpdate(recordingInput(RecordingSessionState(phase = RecordingPhase.IDLE)))
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)
        sync.onMinuteTick()
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)
    }

    @Test
    fun withNoTrailWidgetPlacedTheMinuteWritesNothingAndAWidgetPlacedThenCatchesUp() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store).apply { widgetPlaced = false }
        val sync = recordingSync(clock, store, dispatcher)
        val recording = RecordingSessionState(
            phase = RecordingPhase.RECORDING,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val p1 = RouteCoordinate(47.63, 12.86)
        val p2 = RouteCoordinate(47.631, 12.861)
        val p3 = RouteCoordinate(47.632, 12.862)
        val p4 = RouteCoordinate(47.633, 12.863)
        // What changes what the widgets say is written whether or not one is placed.
        sync.handleUpdate(recordingInput(recording, distance = 130.0, points = 2, trace = listOf(p1, p2)))
        assertThat(store.loadRecording()?.pointCount).isEqualTo(2)
        val updates = dispatcher.trailUpdates

        sync.handleUpdate(recordingInput(recording, distance = 260.0, points = 3, trace = listOf(p1, p2, p3)))
        sync.onMinuteTick()
        assertThat(store.loadRecording()?.pointCount).isEqualTo(2)
        assertThat(dispatcher.trailUpdates).isEqualTo(updates)

        // A widget placed now is drawn from the walk as it is, not as it was a minute ago.
        dispatcher.widgetPlaced = true
        sync.catchUpForWidget()
        assertThat(store.loadRecording()?.pointCount).isEqualTo(3)
        assertThat(store.loadRecording()?.polyline).hasSize(3)
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)
        sync.catchUpForWidget()
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 1)

        // A minute may publish the figures before the corresponding line arrives.
        sync.handleUpdate(recordingInput(recording, distance = 390.0, points = 4, trace = listOf(p1, p2, p3)))
        sync.onMinuteTick()
        assertThat(store.loadRecording()?.pointCount).isEqualTo(4)
        assertThat(store.loadRecording()?.polyline).hasSize(3)
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 2)

        sync.handleUpdate(recordingInput(recording, distance = 390.0, points = 4, trace = listOf(p1, p2, p3, p4)))
        sync.onMinuteTick()
        assertThat(store.loadRecording()?.polyline).hasSize(4)
        assertThat(dispatcher.trailUpdates).isEqualTo(updates + 3)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aRecordingCapturingFixesRedrawsItsClockAsEachMinuteTurnsAndAPausedOneDoesNot() = runTest {
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val recordingController = LocalFakeRecordingController()
        val ticks = SyncMinuteTicks()
        val sync = RecordingWidgetSync(
            recordingController = recordingController,
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = TestClock(startInstant),
            minuteTicks = ticks,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        sync.start()
        runCurrent()
        // No recording: nothing listens for the minute.
        assertThat(ticks.listeners).isEqualTo(0)

        recordingController.start()
        runCurrent()
        ticks.tick()
        runCurrent()
        ticks.tick()
        runCurrent()
        assertThat(ticks.listeners).isEqualTo(1)
        assertThat(dispatcher.clockRedraws).isEqualTo(2)

        recordingController.pause(expectedSessionId = null)
        runCurrent()
        ticks.tick()
        runCurrent()
        assertThat(ticks.listeners).isEqualTo(0)
        assertThat(dispatcher.clockRedraws).isEqualTo(2)

        recordingController.resume(expectedSessionId = null)
        runCurrent()
        ticks.tick()
        runCurrent()
        assertThat(dispatcher.clockRedraws).isEqualTo(3)

        recordingController.discard()
        runCurrent()
        assertThat(ticks.listeners).isEqualTo(0)
    }

    @Test
    fun recordingSnapshotCarriesTheSessionsOwnClock() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val recordingController = LocalFakeRecordingController().apply { elapsed = 1_740.0 }
        val sync = RecordingWidgetSync(
            recordingController = recordingController,
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            minuteTicks = SyncMinuteTicks(),
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        // A recording paused for a while: its clock has run less than the time since it started.
        val state = RecordingSessionState(
            phase = RecordingPhase.PAUSED,
            sessionId = "rec-1",
            sessionStartedAtEpochMillis = clock.nowEpochMillis() - 3_600_000L
        )
        sync.handleUpdate(recordingInput(state, distance = 2_000.0, points = 40))

        val saved = checkNotNull(store.loadRecording())
        assertThat(saved.elapsedSeconds).isEqualTo(1_740.0)
        assertThat(saved.recordedSeconds).isEqualTo(1_740.0)
    }

    @Test
    fun walkSnapshotCarriesTheMatchDirectionAndClimbStillAhead() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val repository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        val sync = TrailWalkWidgetSync(
            trailWalkController = SyncWalkStub(),
            hikeRepository = repository,
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val walkSession = TrailWalkSessionState(
            walkedHikeId = hike.id,
            walkedHikeTitle = hike.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val walkProgress = TrailWalkProgressState(
            hikeId = hike.id,
            coveredFraction = 0.5,
            metersLeft = 700.0,
            secondsLeft = 600.0,
            ascentLeftMeters = 80.0,
            lastMatchedDistanceMeters = 400.0,
            direction = TrailWalkDirection.TOWARDS_START,
            routeRevision = TrailWalkRecord.routeRevision(hike.route)
        )

        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))

        val saved = checkNotNull(store.loadSelectedTrail())
        assertThat(saved.walk?.ascentLeftMeters).isEqualTo(80.0)
        assertThat(saved.elevationProfileMeters).isNotEmpty()
        assertThat(saved.widgetPosition?.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
        assertThat(saved.liveFix?.distanceAlongRouteMeters).isEqualTo(400.0)
        assertThat(saved.progressFraction).isEqualTo(0.5)

        // The library has committed a reversal but the controller still measures the original.
        val revised = hike.copy(route = hike.route.reversed())
        repository.replaceHikes(listOf(revised))
        clock.advanceBy(Duration.ofMinutes(1))
        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))

        val refreshed = checkNotNull(store.loadSelectedTrail())
        assertThat(refreshed.polyline.first()).isEqualTo(revised.route.first().coordinate)
        assertThat(refreshed.widgetPosition).isNull()
        assertThat(refreshed.progressFraction).isEqualTo(saved.progressFraction)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aWalkFollowedWhileTheHikerStandsStillIsWrittenAgainBeforeItWouldReadAsNotLive() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val walkController = SyncWalkStub()
        val sync = TrailWalkWidgetSync(
            trailWalkController = walkController,
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val following = TrailWalkSessionState(
            walkedHikeId = hike.id,
            walkedHikeTitle = hike.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        walkController.progressState.value = TrailWalkProgressState(
            hikeId = hike.id,
            coveredFraction = 0.5,
            metersLeft = 700.0,
            secondsLeft = 600.0,
            lastMatchedDistanceMeters = 400.0
        )
        walkController.sessionState.value = following
        sync.start()
        runCurrent()
        val firstWrite = checkNotNull(store.loadSelectedTrail()).updatedAtEpochMillis

        // A lunch stop: the walk is still followed, but nothing about its progress changes.
        val beat = Duration.ofMillis(TrailWidgetPolicy.WALK_HEARTBEAT_MILLIS)
        repeat(4) {
            clock.advanceBy(beat)
            advanceTimeBy(beat.toMillis())
            runCurrent()
            val written = checkNotNull(store.loadSelectedTrail())
            assertThat(written.updatedAtEpochMillis).isEqualTo(clock.nowEpochMillis())
            assertThat(written.isWalkLiveAt(clock.nowEpochMillis() + beat.toMillis())).isTrue()
        }
        assertThat(store.loadSelectedTrail()?.updatedAtEpochMillis).isGreaterThan(firstWrite)

        // A paused walk runs nothing on with the clock, so nothing beats for it.
        walkController.sessionState.value = following.copy(phase = TrailWalkPhase.PAUSED)
        runCurrent()
        val pausedWrite = checkNotNull(store.loadSelectedTrail()).updatedAtEpochMillis
        clock.advanceBy(beat.multipliedBy(3))
        advanceTimeBy(beat.multipliedBy(3).toMillis())
        runCurrent()
        assertThat(store.loadSelectedTrail()?.updatedAtEpochMillis).isEqualTo(pausedWrite)
    }

    @Test
    fun trailWalkSyncUpdatesSnapshotAndSuppressesWidgetRedrawWhileRecordingOwnsWidget() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val sync = TrailWalkWidgetSync(
            trailWalkController = SyncWalkStub(),
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        store.saveRecording(activeRecordingSnapshot(hike.route.first().coordinate, clock.nowEpochMillis()))

        val walkSession = TrailWalkSessionState(
            walkedHikeId = hike.id,
            walkedHikeTitle = hike.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val walkProgress = TrailWalkProgressState(
            hikeId = hike.id,
            coveredFraction = 0.5,
            metersLeft = 700.0,
            secondsLeft = 600.0,
            lastMatchedDistanceMeters = 400.0
        )

        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))
        val savedTrail = checkNotNull(store.loadSelectedTrail())
        assertThat(savedTrail.hikeId).isEqualTo(hike.id)
        assertThat(savedTrail.walk?.state).isEqualTo(SharedTrailSnapshot.Walk.State.ACTIVE)
        assertThat(savedTrail.walk?.coveredFraction).isWithin(1e-6).of(0.5)
        assertThat(savedTrail.liveFix).isNotNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(0)
        assertThat(dispatcher.suppressedUpdates).isEqualTo(1)

        store.clearRecording()
        sync.handleUpdate(
            TrailWalkWidgetSync.WalkSyncInput(walkSession.copy(phase = TrailWalkPhase.PAUSED), walkProgress)
        )
        assertThat(store.loadSelectedTrail()?.walk?.state).isEqualTo(SharedTrailSnapshot.Walk.State.PAUSED)
        assertThat(dispatcher.trailUpdates).isEqualTo(1)

        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(TrailWalkSessionState(), TrailWalkProgressState()))
        assertThat(store.loadSelectedTrail()?.walk).isNull()
        assertThat(store.loadSelectedTrail()?.liveFix).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(2)
    }

    @Test
    fun walkProgressNeverOverwritesDifferentSelectedTrailWhileStillUpdatingPinnedWalkedTrail() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val trailA = sampleWalkHike(clock.nowEpochMillis())
        val trailB = trailA.copy(id = HikeId("other-trail"), title = "Alpine Ridge")
        store.saveSelectedTrail(SharedTrailSnapshot.fromHike(trailB, updatedAtEpochMillis = clock.nowEpochMillis()))
        store.savePinnedTrail(SharedTrailSnapshot.fromHike(trailA, updatedAtEpochMillis = clock.nowEpochMillis()))
        val sync = TrailWalkWidgetSync(
            trailWalkController = SyncWalkStub(),
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(trailA, trailB)),
            snapshotStore = store,
            updateDispatcher = dispatcher,
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )

        val walkSession = TrailWalkSessionState(
            walkedHikeId = trailA.id,
            walkedHikeTitle = trailA.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val walkProgress = TrailWalkProgressState(
            hikeId = trailA.id,
            coveredFraction = 0.4,
            metersLeft = 900.0,
            secondsLeft = 500.0,
            lastMatchedDistanceMeters = 300.0
        )

        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))

        assertThat(store.loadSelectedTrail()?.hikeId).isEqualTo(trailB.id)
        assertThat(store.loadSelectedTrail()?.walk).isNull()
        assertThat(store.loadPinnedTrail(trailA.id)?.walk?.coveredFraction).isWithin(1e-6).of(0.4)
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
    }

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

    private fun activeRecordingSnapshot(
        coord: app.openhikes.core.model.GeoCoordinate,
        nowEpochMillis: Long
    ): SharedRecordingSnapshot = SharedRecordingSnapshot(
        sessionId = "rec-active",
        startedAtEpochMillis = nowEpochMillis,
        distanceMeters = 400.0,
        pointCount = 12,
        polyline = listOf(coord),
        updatedAtEpochMillis = nowEpochMillis
    )

    @Suppress("TooManyFunctions")
    private class ControllableSyncRecordingController : RecordingController by LocalFakeRecordingController() {
        val stateFlow = MutableStateFlow(RecordingSessionState())
        override val state: StateFlow<RecordingSessionState> = stateFlow
    }

    @Suppress("TooManyFunctions")
    private class SyncWalkStub(
        override val sessionState: MutableStateFlow<TrailWalkSessionState> = MutableStateFlow(TrailWalkSessionState()),
        override val progressState: MutableStateFlow<TrailWalkProgressState> =
            MutableStateFlow(TrailWalkProgressState())
    ) : TrailWalkController {
        override fun activeSeconds(): Double = 600.0
        override suspend fun restoreAtLaunch() = Unit
        override fun attachForegroundHike(hike: Hike, profile: RouteProfile) = Unit
        override fun detachForegroundHike(hikeId: HikeId) = Unit
        override suspend fun startByHand(hikeId: HikeId): Boolean = false
        override suspend fun pause(): Boolean = false
        override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun resume(): Boolean = false
        override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
        override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean = true
        override fun onHikeDeleted(hikeId: HikeId) = Unit
        override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
        override fun dismissStartNotice() = Unit
        override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = Unit
        override fun consumeLastEndedWalk() = Unit
        override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
        override fun dismissPermissionIssue() = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
        override fun onAppForegrounded() = Unit
    }
}
