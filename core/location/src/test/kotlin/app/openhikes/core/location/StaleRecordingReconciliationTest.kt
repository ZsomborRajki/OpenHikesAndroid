package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Reconciles a stale `recording.json` left behind when a prior process ended between finishing its
 * journal and clearing widget storage, exercising fresh [DefaultRecordingController],
 * [RecordingWidgetSync], and [QuickSettingsRecordingCoordinator] instances over real [TrackJournal]
 * files.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StaleRecordingReconciliationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun coldTileStopTapWithNoJournalClearsStaleSnapshotAndNeverStarts() = runTest {
        val journalDir = tempFolder.newFolder("no-journal-tile")
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        store.saveRecording(staleSnapshot("rec-a", clock.nowEpochMillis()))

        val launch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        try {
            val sync = startWidgetSync(launch, store, dispatcher, clock)
            runCurrent()
            // Initial idle emission must retain cold-start display while truth is unknown.
            assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-a")

            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = launch.controller,
                trailWalkController = IdleWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                snapshotStore = store,
                updateDispatcher = dispatcher
            )
            val presented = coordinator.currentPresentation(store.loadRecording()).controlState
            assertThat(presented).isEqualTo(HikeRecordingControlState.RECORDING)

            val outcome = coordinator.toggleRecording(presentedControlState = presented)
            runCurrent()

            assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.AlreadyStopped)
            assertThat(store.loadRecording()).isNull()
            assertThat(dispatcher.trailUpdates).isEqualTo(1)
            assertThat(dispatcher.tileUpdates).isGreaterThan(0)
            assertThat(coordinator.currentPresentation(store.loadRecording()).controlState)
                .isEqualTo(HikeRecordingControlState.IDLE)
            assertThat(sync).isNotNull()
        } finally {
            launch.end()
        }
    }

    @Test
    fun coldTileStopTapWithAlreadySavedJournalClearsStaleSnapshotAndNeverStarts() = runTest {
        val journalDir = tempFolder.newFolder("saved-journal-tile")
        val clock = TestClock(startInstant)
        seedSavedJournal(journalDir, "rec-a", clock)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        store.saveRecording(staleSnapshot("rec-a", clock.nowEpochMillis()))

        val launch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        try {
            startWidgetSync(launch, store, dispatcher, clock)
            runCurrent()
            assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-a")

            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = launch.controller,
                trailWalkController = IdleWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                snapshotStore = store,
                updateDispatcher = dispatcher
            )
            val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.RECORDING)
            runCurrent()

            assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.AlreadyStopped)
            assertThat(store.loadRecording()).isNull()
            assertThat(dispatcher.trailUpdates).isEqualTo(1)
            assertThat(dispatcher.tileUpdates).isGreaterThan(0)
            assertThat(launch.journal.loadSession()).isNull()
        } finally {
            launch.end()
        }
    }

    @Test
    fun foregroundLaunchReconcilesStaleSnapshotOnceRecoverySettlesWithoutPolling() = runTest {
        val journalDir = tempFolder.newFolder("foreground-launch")
        val clock = TestClock(startInstant)
        seedSavedJournal(journalDir, "rec-a", clock)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        store.saveRecording(staleSnapshot("rec-a", clock.nowEpochMillis()))

        val launch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        try {
            startWidgetSync(launch, store, dispatcher, clock)
            runCurrent()
            // Before recoverOpenSession runs, recording.json is retained and not read by sync.
            assertThat(store.loadRecordingCalls).isEqualTo(0)

            launch.controller.recoverOpenSession(automaticallyResume = true)
            runCurrent()

            assertThat(store.loadRecording()).isNull()
            assertThat(dispatcher.trailUpdates).isEqualTo(1)
            assertThat(dispatcher.tileUpdates).isGreaterThan(0)
            val readsAfterSettle = store.loadRecordingCalls

            // Calling recoverOpenSession again must not poll loadRecording again.
            launch.controller.recoverOpenSession(automaticallyResume = true)
            runCurrent()
            assertThat(store.loadRecordingCalls).isEqualTo(readsAfterSettle)
        } finally {
            launch.end()
        }
    }

    @Test
    fun recoverableSessionOnEmptyTemporaryLibraryIsRestoredAndNeverTreatedAsStopped() = runTest {
        val journalDir = tempFolder.newFolder("recoverable-temp-library")
        val clock = TestClock(startInstant)
        seedOpenJournal(journalDir, "rec-a", clock)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        store.saveRecording(staleSnapshot("rec-a", clock.nowEpochMillis()))

        // Empty temporary library: must never be used as evidence that rec-a stopped.
        val launch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = TEMPORARY_LIBRARY,
            clock = clock,
            hikeRepository = LocalFakeHikeRepository()
        )
        try {
            startWidgetSync(launch, store, dispatcher, clock)
            runCurrent()
            assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-a")

            launch.controller.recoverOpenSession(automaticallyResume = false)
            runCurrent()

            assertThat(launch.controller.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(launch.controller.state.value.sessionId).isEqualTo("rec-a")
            assertThat(store.loadRecording()?.sessionId).isEqualTo("rec-a")
        } finally {
            launch.end()
        }
    }

    @Test
    fun unreadableJournalClearsStaleSnapshotAndStopTapNeverBecomesStart() = runTest {
        val journalDir = tempFolder.newFolder("unreadable-journal")
        val clock = TestClock(startInstant)
        File(journalDir, TrackJournal.JOURNAL_FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        File(journalDir, TrackJournal.METADATA_FILE_NAME).writeText("{not-json")
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        store.saveRecording(staleSnapshot("rec-a", clock.nowEpochMillis()))

        val launch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = LibraryStorage.Durable,
            clock = clock
        )
        try {
            startWidgetSync(launch, store, dispatcher, clock)
            runCurrent()

            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = launch.controller,
                trailWalkController = IdleWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                snapshotStore = store,
                updateDispatcher = dispatcher
            )
            val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.PAUSED)
            runCurrent()

            assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedKept)
            assertThat(launch.controller.state.value.keptRecording)
                .isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
            assertThat(store.loadRecording()).isNull()
            assertThat(dispatcher.trailUpdates).isEqualTo(1)
        } finally {
            launch.end()
        }
    }

    @Test
    fun keptRecordingWaitingForLibraryClearsStaleSnapshotAndStopTapReturnsStoppedKept() = runTest {
        val journalDir = tempFolder.newFolder("kept-recording")
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)

        // First process: start and stop on a temporary library so the journal is kept on disk.
        val firstLaunch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = TEMPORARY_LIBRARY,
            clock = clock
        )
        try {
            firstLaunch.controller.start()
            val sessionId = checkNotNull(firstLaunch.controller.state.value.sessionId)
            firstLaunch.locationFeed.emitFix(fix(47.6300, 12.8600, clock.nowEpochMillis()))
            clock.advanceBy(Duration.ofSeconds(10))
            firstLaunch.locationFeed.emitFix(fix(47.6310, 12.8610, clock.nowEpochMillis()))
            runCurrent()
            firstLaunch.controller.stop(customName = "Kept Hike")
            runCurrent()
            // Simulate process ending before widget storage was cleared.
            store.saveRecording(staleSnapshot(sessionId, clock.nowEpochMillis()))
        } finally {
            firstLaunch.end()
        }

        // Second process: still on temporary library; kept recording is held and Stop tap never starts.
        val secondLaunch = launchRecordingEngine(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = journalDir,
            libraryStorage = TEMPORARY_LIBRARY,
            clock = clock
        )
        try {
            startWidgetSync(secondLaunch, store, dispatcher, clock)
            runCurrent()
            assertThat(store.loadRecording()).isNotNull()

            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = secondLaunch.controller,
                trailWalkController = IdleWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                snapshotStore = store,
                updateDispatcher = dispatcher
            )
            val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.RECORDING)
            runCurrent()

            assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedKept)
            assertThat(secondLaunch.controller.state.value.keptRecording?.waitsFor)
                .isEqualTo(KeptRecordingWait.LIBRARY)
            assertThat(store.loadRecording()).isNull()
            assertThat(dispatcher.trailUpdates).isEqualTo(1)
        } finally {
            secondLaunch.end()
        }
    }

    private fun TestScope.startWidgetSync(
        launch: RecordingEngineLaunch,
        store: SyncWidgetStore,
        dispatcher: SyncWidgetDispatcher,
        clock: TestClock
    ): RecordingWidgetSync = RecordingWidgetSync(
        recordingController = launch.controller,
        snapshotStore = store,
        updateDispatcher = dispatcher,
        clock = clock,
        minuteTicks = object : MinuteTicks {
            override val ticks: Flow<Unit> = emptyFlow()
        },
        defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
        applicationScope = launch.scope
    ).also { it.start() }

    private suspend fun TestScope.seedOpenJournal(journalDir: File, sessionId: String, clock: TestClock) {
        val journal = TrackJournal(
            directory = journalDir,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.nowEpochMillis(), title = "Morning Hike")
        journal.append(point(47.6300, 12.8600, clock.nowEpochMillis()))
        clock.advanceBy(Duration.ofSeconds(10))
        journal.append(point(47.6310, 12.8610, clock.nowEpochMillis()))
        journal.flush()
    }

    private suspend fun TestScope.seedSavedJournal(journalDir: File, sessionId: String, clock: TestClock) {
        val journal = TrackJournal(
            directory = journalDir,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        journal.start(sessionId = sessionId, startedAtEpochMillis = clock.nowEpochMillis(), title = "Morning Hike")
        journal.append(point(47.6300, 12.8600, clock.nowEpochMillis()))
        clock.advanceBy(Duration.ofSeconds(10))
        journal.append(point(47.6310, 12.8610, clock.nowEpochMillis()))
        journal.flush()
        journal.markSaved(sessionId)
    }

    private fun fix(lat: Double, lon: Double, timestampMillis: Long) = LocationFix(
        latitude = lat,
        longitude = lon,
        timestampEpochMillis = timestampMillis,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 600.0,
        speedMps = 1.4
    )

    private fun point(lat: Double, lon: Double, timestampMillis: Long) = RecordingPoint(
        latitude = lat,
        longitude = lon,
        timestampEpochMillis = timestampMillis,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 600.0,
        speedMps = 1.4
    )

    private fun staleSnapshot(sessionId: String, nowEpochMillis: Long) = SharedRecordingSnapshot(
        sessionId = sessionId,
        startedAtEpochMillis = nowEpochMillis - 60_000L,
        distanceMeters = 500.0,
        pointCount = 10,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.631, 12.861)),
        isCapturingFixes = true,
        updatedAtEpochMillis = nowEpochMillis
    )

    @Suppress("TooManyFunctions")
    private class IdleWalk : TrailWalkController {
        override val sessionState: StateFlow<TrailWalkSessionState> = MutableStateFlow(TrailWalkSessionState())
        override val progressState: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())
        override fun activeSeconds(): Double = 0.0
        override suspend fun restoreAtLaunch() = Unit
        override fun selectForegroundHike(hikeId: HikeId) = Unit
        override fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long?) = Unit
        override fun detachForegroundHike(hikeId: HikeId) = Unit
        override suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long?): Boolean = false
        override suspend fun pause(): Boolean = false
        override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun resume(): Boolean = false
        override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
        override suspend fun commitSyncedFollow(
            hikeId: HikeId,
            enabled: Boolean,
            commit: suspend () -> Boolean
        ): Boolean = commit()

        override suspend fun setAutoFollowEnabled(
            hikeId: HikeId,
            enabled: Boolean,
            expectedGeneration: Long?
        ): Boolean = true
        override fun onHikeDeleted(hikeId: HikeId) = Unit
        override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
        override fun dismissStartNotice() = Unit
        override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = Unit
        override fun consumeLastEndedWalk() = Unit
        override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
        override fun dismissPermissionIssue() = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean = true
        override fun onAppForegrounded() = Unit
    }
}
