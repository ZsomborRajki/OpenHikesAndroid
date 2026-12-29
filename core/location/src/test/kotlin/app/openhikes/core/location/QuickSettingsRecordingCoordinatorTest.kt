package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.TrailWalkPhase
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class QuickSettingsRecordingCoordinatorTest {
    private fun createCoordinator(
        recording: TileRecordingFake = TileRecordingFake(),
        walk: TileWalkFake = TileWalkFake(),
        launchConfig: LaunchConfig = LaunchConfig(disableAutomaticRecovery = true),
        snapshotStore: SyncWidgetStore = SyncWidgetStore(),
        updateDispatcher: SyncWidgetDispatcher = SyncWidgetDispatcher(snapshotStore)
    ) = QuickSettingsRecordingCoordinator(
        recordingController = recording,
        trailWalkController = walk,
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        snapshotStore = snapshotStore,
        updateDispatcher = updateDispatcher
    )

    @Test
    fun idleAlwaysHandsOffToForegroundActivityEvenWhenFinePermissionIsGranted() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundStart)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun idleWhileWalkingRequestsWalkEndConfirmationRatherThanEndingWalkSilently() = runTest {
        val recording = TileRecordingFake()
        val walk = TileWalkFake(
            TrailWalkSessionState(
                walkedHikeId = HikeId("thumsee"),
                walkedHikeTitle = "Thumsee Loop",
                phase = TrailWalkPhase.FOLLOWING,
                walkStartedAtEpochMillis = 1_750_000_000_000L
            )
        )
        val coordinator = createCoordinator(recording = recording, walk = walk)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsWalkEndConfirmation)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun stoppingWithWalkedLegSavesDirectlyAndEmptyRecordingEndsCleanly() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)

        recording.start()
        recording.nextStopStep = RecordingStopStep.ASK_NAME
        val savedOutcome = coordinator.toggleRecording()
        assertThat(savedOutcome).isEqualTo(QuickSettingsToggleOutcome.StoppedSaved(HikeId("saved-1")))
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        // The tile shows no name, so it offers none: the save names the walk with what it has by then.
        assertThat(recording.offeredTitles).containsExactly(null)

        recording.start()
        recording.nextStopStep = RecordingStopStep.END_EMPTY
        recording.nextDiscardIfEmptyResult = EmptySessionDiscardResult.Discarded
        val emptyOutcome = coordinator.toggleRecording()
        assertThat(emptyOutcome).isEqualTo(QuickSettingsToggleOutcome.StoppedEmpty)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    /**
     * A launch that could not open the hike library keeps a stopped recording to save later: the
     * tile says so rather than that it was saved, and offers no retry, which could not help.
     */
    @Test
    fun aStopOnALaunchThatCannotOpenTheLibraryReportsTheRecordingKept() = runTest {
        val recording = TileRecordingFake().apply { keepsStopsUnsaved = true }
        val coordinator = createCoordinator(recording = recording)

        recording.start()
        recording.nextStopStep = RecordingStopStep.ASK_NAME
        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedKept)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
        assertThat(recording.state.value.canRetrySave).isFalse()
    }

    /** The journal holds the kept recording until it is saved, so a Start shows it instead. */
    @Test
    fun foregroundStartShowsAKeptRecordingInsteadOfStartingAnother() = runTest {
        val recording = TileRecordingFake().apply {
            recoverableSession = RecordingSessionState(
                libraryUnavailable = true,
                keptRecording = KeptRecording("rec-kept")
            )
        }
        val coordinator = createCoordinator(recording = recording, launchConfig = LaunchConfig())

        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun aStartTapNeverStopsARecordingThatStartedDuringUnlock() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        val drawn = coordinator.currentPresentation(null)
        recording.start()

        val outcome = coordinator.toggleRecording(drawn.controlState, drawn.sessionId)

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(recording.stopCount).isEqualTo(0)
    }

    @Test
    fun aStopMeantForAnotherRecordingEndsNothing() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)

        recording.start()
        recording.nextStopStep = RecordingStopStep.ASK_NAME
        val outcome = coordinator.stopActiveRecording(expectedSessionId = "an-earlier-recording")

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(coordinator.stopActiveRecording(expectedSessionId = "rec-1"))
            .isEqualTo(QuickSettingsToggleOutcome.StoppedSaved(HikeId("saved-1")))
    }

    @Test
    fun secondFixArrivingBeforeEmptyDiscardSavesHikeInsteadOfDiscarding() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.END_EMPTY
        recording.nextDiscardIfEmptyResult = EmptySessionDiscardResult.NotEmpty(RecordingStopStep.ASK_NAME)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedSaved(HikeId("saved-1")))
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun keepsakeArrivingBeforeEmptyDiscardRequestsConfirmationInsteadOfDiscarding() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.END_EMPTY
        recording.nextDiscardIfEmptyResult = EmptySessionDiscardResult.NotEmpty(RecordingStopStep.CONFIRM_DISCARD)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsDiscardConfirmation("rec-1"))
        assertThat(recording.state.value.isActive).isTrue()
    }

    @Test
    fun stoppingRecordingHoldingKeepsakesLeavesRecordingRunningAndRequestsDiscardPrompt() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.CONFIRM_DISCARD

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsDiscardConfirmation("rec-1"))
        assertThat(recording.state.value.isActive).isTrue()
    }

    @Test
    fun failedFinalSaveOpensRetryScreenOnEveryTapAndKeepsRecordingUntilRetrySucceeds() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.ASK_NAME
        recording.failNextFinalSave = true

        val firstTap = coordinator.toggleRecording()

        assertThat(firstTap).isEqualTo(QuickSettingsToggleOutcome.NeedsSaveRetry("rec-1"))
        assertThat(recording.state.value.sessionId).isEqualTo("rec-1")
        val retry = coordinator.currentPresentation(storedSnapshot = null)
        assertThat(retry.controlState).isEqualTo(HikeRecordingControlState.SAVE_FAILED)

        val secondTap = coordinator.toggleRecording(retry.controlState, retry.sessionId)

        assertThat(secondTap).isEqualTo(QuickSettingsToggleOutcome.NeedsSaveRetry("rec-1"))
        assertThat(recording.stopCount).isEqualTo(1)
        assertThat(recording.state.value.canRetrySave).isTrue()

        assertThat(recording.retrySave().isSuccess).isTrue()
        assertThat(coordinator.currentPresentation(storedSnapshot = null).controlState)
            .isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(coordinator.toggleRecording(retry.controlState, retry.sessionId))
            .isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
    }

    @Test
    fun staleRetrySaveNeverStopsAnActiveRecording() = runTest {
        val recording = TileRecordingFake().apply { nextStopStep = RecordingStopStep.ASK_NAME }
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        val active = recording.state.value

        assertThat(coordinator.toggleRecording(HikeRecordingControlState.SAVE_FAILED, "rec-old"))
            .isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(coordinator.toggleRecording(HikeRecordingControlState.SAVE_FAILED, active.sessionId))
            .isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(recording.stopCount).isEqualTo(0)
        assertThat(recording.state.value).isEqualTo(active)
    }

    @Test
    fun retrySaveRequiresTheIdOfTheFailedRecording() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.ASK_NAME
        recording.failNextFinalSave = true
        assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.NeedsSaveRetry("rec-1"))
        val failed = recording.state.value

        assertThat(coordinator.toggleRecording(HikeRecordingControlState.SAVE_FAILED, "rec-old"))
            .isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(coordinator.toggleRecording(HikeRecordingControlState.SAVE_FAILED, null))
            .isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(recording.state.value).isEqualTo(failed)
    }

    @Test
    fun failedEmptyDiscardCleanupOpensRecordingScreenAndNextTapFinishesTheDiscard() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.END_EMPTY
        recording.nextDiscardIfEmptyResult = EmptySessionDiscardResult.CleanupFailed

        assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.NeedsDiscardRetry)
        assertThat(recording.state.value.failure).isInstanceOf(RecordingFailure.Discard::class.java)

        // The next tap finishes the discard the hiker asked for; it never saves the recording.
        assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.StoppedEmpty)
        assertThat(recording.stopCount).isEqualTo(0)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun coldStartControlStateFallsBackToStoredRecordingSnapshot() {
        val coordinator = createCoordinator()
        val storedPaused = SharedRecordingSnapshot(
            sessionId = "rec-cold",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 500.0,
            pointCount = 10,
            polyline = listOf(GeoCoordinate(47.63, 12.86)),
            isCapturingFixes = false,
            updatedAtEpochMillis = 1_750_000_100_000L
        )

        assertThat(coordinator.currentPresentation(storedSnapshot = null).controlState)
            .isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(coordinator.currentPresentation(storedSnapshot = storedPaused).controlState)
            .isEqualTo(HikeRecordingControlState.PAUSED)
    }

    @Test
    fun coldStopTapWithStaleSnapshotAndNoJournalClearsSnapshotAndNeverBecomesStart() = runTest {
        val recording = TileRecordingFake()
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val staleA = SharedRecordingSnapshot(
            sessionId = "rec-stale-a",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 500.0,
            pointCount = 10,
            polyline = listOf(GeoCoordinate(47.63, 12.86)),
            isCapturingFixes = true,
            updatedAtEpochMillis = 1_750_000_100_000L
        )
        store.saveRecording(staleA)
        val coordinator = createCoordinator(
            recording = recording,
            launchConfig = LaunchConfig(),
            snapshotStore = store,
            updateDispatcher = dispatcher
        )

        assertThat(coordinator.currentPresentation(staleA).controlState).isEqualTo(HikeRecordingControlState.RECORDING)

        val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.RECORDING)

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.AlreadyStopped)
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(1)
        assertThat(coordinator.currentPresentation(staleA).controlState).isEqualTo(HikeRecordingControlState.IDLE)

        // Now that the tile shows Start, the next tap starts normally.
        assertThat(coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.IDLE))
            .isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundStart)
    }

    @Test
    fun coldStopTapWithStaleSnapshotAndKeptRecordingNeverBecomesStart() = runTest {
        val recording = TileRecordingFake().apply {
            recoverableSession = RecordingSessionState(
                phase = RecordingPhase.IDLE,
                keptRecording = KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY)
            )
        }
        val store = SyncWidgetStore()
        val dispatcher = SyncWidgetDispatcher(store)
        val staleA = SharedRecordingSnapshot(
            sessionId = "rec-stale-a",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 500.0,
            pointCount = 10,
            polyline = listOf(GeoCoordinate(47.63, 12.86)),
            isCapturingFixes = false,
            updatedAtEpochMillis = 1_750_000_100_000L
        )
        store.saveRecording(staleA)
        val coordinator = createCoordinator(
            recording = recording,
            launchConfig = LaunchConfig(),
            snapshotStore = store,
            updateDispatcher = dispatcher
        )

        val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.PAUSED)

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedKept)
        assertThat(store.loadRecording()).isNull()
        assertThat(dispatcher.trailUpdates).isEqualTo(1)
        assertThat(dispatcher.tileUpdates).isEqualTo(1)
    }

    @Test
    fun coldStopTapWithRecoverableSessionRestoresAndStopsIt() = runTest {
        val recording = TileRecordingFake().apply {
            nextStopStep = RecordingStopStep.ASK_NAME
            recoverableSession = RecordingSessionState(
                phase = RecordingPhase.PAUSED,
                sessionId = "rec-a",
                sessionStartedAtEpochMillis = 1_750_000_000_000L
            )
        }
        val store = SyncWidgetStore()
        val staleA = SharedRecordingSnapshot(
            sessionId = "rec-a",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 500.0,
            pointCount = 10,
            polyline = listOf(GeoCoordinate(47.63, 12.86)),
            isCapturingFixes = false,
            updatedAtEpochMillis = 1_750_000_100_000L
        )
        store.saveRecording(staleA)
        val coordinator = createCoordinator(
            recording = recording,
            launchConfig = LaunchConfig(),
            snapshotStore = store
        )

        val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.PAUSED)

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.StoppedSaved(HikeId("saved-1")))
        assertThat(recording.stopCount).isEqualTo(1)
    }

    @Test
    fun staleStopForOneRecordingNeverEndsAnotherStartedWhileRecoveryWaits() = runTest {
        val recording = TileRecordingFake().apply { nextStopStep = RecordingStopStep.ASK_NAME }
        val restoreGate = CompletableDeferred<Unit>()
        val store = SyncWidgetStore()
        store.saveRecording(
            SharedRecordingSnapshot(
                sessionId = "rec-stale-a",
                startedAtEpochMillis = 1_750_000_000_000L,
                distanceMeters = 500.0,
                pointCount = 10,
                polyline = listOf(GeoCoordinate(47.63, 12.86)),
                isCapturingFixes = true,
                updatedAtEpochMillis = 1_750_000_100_000L
            )
        )
        val coordinator = createCoordinator(
            recording = recording,
            walk = TileWalkFake(restoreGate = restoreGate),
            launchConfig = LaunchConfig(),
            snapshotStore = store
        )
        val presented = coordinator.currentPresentation(store.loadRecording())
        assertThat(presented.controlState).isEqualTo(HikeRecordingControlState.RECORDING)
        assertThat(presented.sessionId).isEqualTo("rec-stale-a")

        val tap = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.toggleRecording(
                presentedControlState = presented.controlState,
                presentedSessionId = presented.sessionId
            )
        }
        assertThat(tap.isCompleted).isFalse()
        // Recording B starts while the tap for A waits on the launch's restoration.
        recording.start()
        restoreGate.complete(Unit)

        assertThat(tap.await()).isEqualTo(QuickSettingsToggleOutcome.RecordingChanged)
        assertThat(recording.stopCount).isEqualTo(0)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(recording.state.value.sessionId).isEqualTo("rec-1")
    }

    @Test
    fun tapPresentedAsStopAfterRecoveryAlreadyClearedSnapshotNeverBecomesStart() = runTest {
        val recording = TileRecordingFake()
        recording.recoverOpenSession()
        val coordinator = createCoordinator(recording = recording, launchConfig = LaunchConfig())

        val outcome = coordinator.toggleRecording(presentedControlState = HikeRecordingControlState.RECORDING)

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.AlreadyStopped)
    }

    @Test
    fun foregroundStartWaitsForRecoveryAlreadyRunningInTheShell() = runTest {
        val recording = TileRecordingFake(RecordingPhase.RECOVERING)
        val coordinator = createCoordinator(recording = recording, launchConfig = LaunchConfig())

        val handoff = async(start = CoroutineStart.UNDISPATCHED) { coordinator.foregroundStartHandoff() }
        assertThat(handoff.isCompleted).isFalse()
        recording.discard()

        assertThat(handoff.await()).isEqualTo(RecordingStartHandoff.START)
        assertThat(recording.recoverCalls).isEmpty()
    }

    @Test
    fun foregroundStartFromIdleSettlesRecoveryAsALaunchDoesAndThenStartsHere() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording, launchConfig = LaunchConfig())

        val handoff = coordinator.foregroundStartHandoff()

        assertThat(handoff).isEqualTo(RecordingStartHandoff.START)
        // In the foreground the interrupted session may resume capturing, as an ordinary launch does.
        assertThat(recording.recoverCalls).containsExactly(true)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun foregroundStartShowsAnInterruptedRecordingItRestoresInsteadOfStartingAnother() = runTest {
        val recording = TileRecordingFake().apply {
            recoverableSession = RecordingSessionState(
                phase = RecordingPhase.PAUSED,
                sessionId = "rec-interrupted",
                sessionStartedAtEpochMillis = 1_750_000_000_000L
            )
        }
        val coordinator = createCoordinator(recording = recording, launchConfig = LaunchConfig())

        val handoff = coordinator.foregroundStartHandoff()

        assertThat(handoff).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
        assertThat(recording.state.value.sessionId).isEqualTo("rec-interrupted")
    }

    @Test
    fun foregroundStartWhileFollowingATrailAsksBeforeEndingTheWalk() = runTest {
        val coordinator = createCoordinator(walk = TileWalkFake(followingThumsee()))

        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.CONFIRM_WALK_END)
    }

    @Test
    fun aColdStartWaitsForTheSavedWalkAndAsksBeforeEndingIt() = runTest {
        val coordinator = createCoordinator(walk = TileWalkFake(restoredAtLaunch = followingThumsee()))

        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.CONFIRM_WALK_END)
    }

    @Test
    fun aColdTileStartAlsoSeesTheRestoredWalk() = runTest {
        val coordinator = createCoordinator(walk = TileWalkFake(restoredAtLaunch = followingThumsee()))

        assertThat(coordinator.toggleRecording())
            .isEqualTo(QuickSettingsToggleOutcome.NeedsWalkEndConfirmation)
    }

    @Test
    fun foregroundStartShowsARecordingUnderWayEvenWhileATrailIsFollowed() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording, walk = TileWalkFake(followingThumsee()))
        recording.start()

        assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
        assertThat(recording.state.value.sessionId).isEqualTo("rec-1")
        assertThat(recording.recoverCalls).isEmpty()
    }

    private fun followingThumsee() = TrailWalkSessionState(
        walkedHikeId = HikeId("thumsee"),
        walkedHikeTitle = "Thumsee Loop",
        phase = TrailWalkPhase.FOLLOWING,
        walkStartedAtEpochMillis = 1_750_000_000_000L
    )

    @Suppress("TooManyFunctions")
    private class TileRecordingFake(phase: RecordingPhase = RecordingPhase.IDLE) : RecordingController {
        private val stateFlow = MutableStateFlow(RecordingSessionState(phase = phase))
        override val state: StateFlow<RecordingSessionState> = stateFlow.asStateFlow()
        override val stats: StateFlow<RecordingStatsSnapshot> = MutableStateFlow(RecordingStatsSnapshot())
        override val trace: StateFlow<RecordingTraceSnapshot> = MutableStateFlow(RecordingTraceSnapshot())
        override val completedSave: StateFlow<CompletedRecordingSave?> = MutableStateFlow(null)

        var nextStopStep: RecordingStopStep = RecordingStopStep.END_EMPTY
        var nextDiscardIfEmptyResult: EmptySessionDiscardResult? = null
        var failNextFinalSave = false
        var keepsStopsUnsaved = false
        var stopCount = 0
            private set
        val offeredTitles = mutableListOf<String?>()

        override fun elapsedSeconds(): Double = 0.0
        override fun photoCoordinateAt(shutterEpochMillis: Long?): GeoCoordinate? = null
        override fun consumeCompletedSave(hikeId: HikeId) = Unit
        override suspend fun start() {
            stateFlow.value = RecordingSessionState(
                phase = RecordingPhase.RECORDING,
                sessionId = "rec-1",
                sessionStartedAtEpochMillis = 1_750_000_000_000L
            )
        }
        override suspend fun onPermissionResult(grantedFine: Boolean) = Unit
        override suspend fun pause(expectedSessionId: String?) = Unit
        override suspend fun resume(expectedSessionId: String?): RecordingFailure? = null
        override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? {
            val id = stateFlow.value.sessionId ?: return null
            return SettledRecordingStop(sessionId = id, step = nextStopStep)
        }
        override suspend fun suggestedTitleForSession(expectedSessionId: String): String = "Morning Hike"
        override suspend fun stop(
            customName: String?,
            offeredTitle: String?,
            expectedSessionId: String?
        ): Result<Hike> {
            stopCount += 1
            offeredTitles += offeredTitle
            if (failNextFinalSave) {
                failNextFinalSave = false
                stateFlow.value = stateFlow.value.copy(
                    phase = RecordingPhase.FAILED,
                    failure = RecordingFailure.Save("Disk full"),
                    canRetrySave = true
                )
                return Result.failure(IOException("Disk full"))
            }
            return if (keepsStopsUnsaved) kept() else saved(offeredTitle)
        }
        override suspend fun retrySave(): Result<Hike> {
            if (!stateFlow.value.canRetrySave) return Result.failure(IllegalStateException("Nothing to retry"))
            return saved(offeredTitle = null)
        }
        private fun kept(): Result<Hike> {
            val id = checkNotNull(stateFlow.value.sessionId)
            stateFlow.value = RecordingSessionState(libraryUnavailable = true, keptRecording = KeptRecording(id))
            return Result.failure(RecordingKeptException(id))
        }
        private fun saved(offeredTitle: String?): Result<Hike> {
            stateFlow.value = RecordingSessionState()
            return Result.success(
                Hike(
                    id = HikeId("saved-1"),
                    title = offeredTitle ?: "Morning Hike",
                    dateEpochMillis = 1_750_000_000_000L,
                    distanceMeters = 1_200.0,
                    route = listOf(RouteCoordinate(47.63, 12.86), RouteCoordinate(47.632, 12.862))
                )
            )
        }
        override suspend fun discard() {
            stateFlow.value = RecordingSessionState()
        }
        override suspend fun discardSession(expectedSessionId: String): Boolean {
            if (stateFlow.value.sessionId != expectedSessionId) return false
            stateFlow.value = RecordingSessionState()
            return true
        }
        override suspend fun discardSessionIfEmpty(expectedSessionId: String): EmptySessionDiscardResult {
            val result = when {
                stateFlow.value.sessionId != expectedSessionId -> EmptySessionDiscardResult.StaleOrBusy
                nextDiscardIfEmptyResult != null -> checkNotNull(nextDiscardIfEmptyResult)
                nextStopStep == RecordingStopStep.END_EMPTY -> EmptySessionDiscardResult.Discarded
                else -> EmptySessionDiscardResult.NotEmpty(nextStopStep)
            }
            if (result == EmptySessionDiscardResult.Discarded) {
                stateFlow.value = RecordingSessionState()
            }
            if (result == EmptySessionDiscardResult.CleanupFailed) {
                nextDiscardIfEmptyResult = null
                stateFlow.value = stateFlow.value.copy(
                    phase = RecordingPhase.FAILED,
                    failure = RecordingFailure.Discard("Database is locked")
                )
            }
            return result
        }
        override fun dismissFailure() = Unit
        override fun dismissRecoveryNotice() = Unit
        var recoverableSession: RecordingSessionState? = null
        val recoverCalls = mutableListOf<Boolean>()
        override suspend fun recoverOpenSession(automaticallyResume: Boolean) {
            recoverCalls += automaticallyResume
            val recovered = recoverableSession
            stateFlow.value = recovered?.copy(recoverySettled = true)
                ?: stateFlow.value.copy(recoverySettled = true)
        }
        override suspend fun flushJournal() = Unit
    }

    @Suppress("TooManyFunctions")
    private class TileWalkFake(
        initial: TrailWalkSessionState = TrailWalkSessionState(),
        private val restoredAtLaunch: TrailWalkSessionState? = null,
        private val restoreGate: CompletableDeferred<Unit>? = null
    ) : TrailWalkController {
        override val sessionState = MutableStateFlow(initial)
        override val progressState: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())
        override fun activeSeconds(): Double = 0.0
        override suspend fun restoreAtLaunch() {
            restoreGate?.await()
            restoredAtLaunch?.let { sessionState.value = it }
        }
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
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
        override fun onAppForegrounded() = Unit
    }
}
