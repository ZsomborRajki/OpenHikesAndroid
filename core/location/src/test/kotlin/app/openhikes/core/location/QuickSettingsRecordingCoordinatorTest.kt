package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.TrailWalkPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class QuickSettingsRecordingCoordinatorTest {
    private fun createCoordinator(
        recording: TileRecordingFake = TileRecordingFake(),
        walk: TileWalkFake = TileWalkFake(),
        locationFeed: LocalFakeLocationFeed = LocalFakeLocationFeed(),
        launchConfig: LaunchConfig = LaunchConfig(disableAutomaticRecovery = true)
    ) = QuickSettingsRecordingCoordinator(
        recordingController = recording,
        trailWalkController = walk,
        locationFeed = locationFeed,
        launchConfigHolder = LaunchConfigHolder(launchConfig)
    )

    @Test
    fun idleWithFinePermissionStartsRecordingImmediately() = runTest {
        val recording = TileRecordingFake()
        val locationFeed = LocalFakeLocationFeed().apply { setPermission(LocationPermissionStatus.GRANTED_FINE) }
        val coordinator = createCoordinator(recording = recording, locationFeed = locationFeed)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.Started)
        assertThat(recording.state.value.isCapturingFixes).isTrue()
    }

    @Test
    fun idleWithoutFinePermissionDefersToForegroundPrompt() = runTest {
        val recording = TileRecordingFake()
        val locationFeed = LocalFakeLocationFeed().apply { setPermission(LocationPermissionStatus.GRANTED_COARSE) }
        val coordinator = createCoordinator(recording = recording, locationFeed = locationFeed)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundPermission)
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
        val locationFeed = LocalFakeLocationFeed().apply { setPermission(LocationPermissionStatus.GRANTED_FINE) }
        val coordinator = createCoordinator(recording = recording, walk = walk, locationFeed = locationFeed)

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsWalkEndConfirmation("Thumsee Loop"))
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

        recording.start()
        recording.nextStopStep = RecordingStopStep.END_EMPTY
        val emptyOutcome = coordinator.toggleRecording()
        assertThat(emptyOutcome).isEqualTo(QuickSettingsToggleOutcome.StoppedEmpty)
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.IDLE)
    }

    @Test
    fun stoppingRecordingHoldingKeepsakesLeavesRecordingRunningAndRequestsDiscardPrompt() = runTest {
        val recording = TileRecordingFake()
        val coordinator = createCoordinator(recording = recording)
        recording.start()
        recording.nextStopStep = RecordingStopStep.CONFIRM_DISCARD

        val outcome = coordinator.toggleRecording()

        assertThat(outcome).isEqualTo(QuickSettingsToggleOutcome.NeedsDiscardConfirmation)
        assertThat(recording.state.value.isActive).isTrue()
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

        assertThat(coordinator.currentControlState(storedSnapshot = null)).isEqualTo(HikeRecordingControlState.IDLE)
        assertThat(coordinator.currentControlState(storedSnapshot = storedPaused))
            .isEqualTo(HikeRecordingControlState.PAUSED)
    }

    @Suppress("TooManyFunctions")
    private class TileRecordingFake : RecordingController {
        private val stateFlow = MutableStateFlow(RecordingSessionState())
        override val state: StateFlow<RecordingSessionState> = stateFlow.asStateFlow()
        override val stats: StateFlow<RecordingStatsSnapshot> = MutableStateFlow(RecordingStatsSnapshot())
        override val trace: StateFlow<RecordingTraceSnapshot> = MutableStateFlow(RecordingTraceSnapshot())
        override val completedSave: StateFlow<CompletedRecordingSave?> = MutableStateFlow(null)

        var nextStopStep: RecordingStopStep = RecordingStopStep.END_EMPTY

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
        override suspend fun resume(expectedSessionId: String?) = Unit
        override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? {
            val id = stateFlow.value.sessionId ?: return null
            return SettledRecordingStop(sessionId = id, step = nextStopStep)
        }
        override suspend fun suggestedTitle(): String = "Morning Hike"
        override suspend fun suggestedTitleForSession(expectedSessionId: String): String = "Morning Hike"
        override suspend fun stop(
            customName: String?,
            offeredTitle: String?,
            expectedSessionId: String?
        ): Result<Hike> {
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
        override suspend fun retrySave(): Result<Hike> = error("Unused")
        override suspend fun discard() {
            stateFlow.value = RecordingSessionState()
        }
        override suspend fun discardSession(expectedSessionId: String): Boolean {
            if (stateFlow.value.sessionId != expectedSessionId) return false
            stateFlow.value = RecordingSessionState()
            return true
        }
        override fun dismissFailure() = Unit
        override fun dismissRecoveryNotice() = Unit
        override suspend fun recoverOpenSession(automaticallyResume: Boolean) = Unit
        override suspend fun flushJournal() = Unit
    }

    @Suppress("TooManyFunctions")
    private class TileWalkFake(initial: TrailWalkSessionState = TrailWalkSessionState()) : TrailWalkController {
        override val sessionState: StateFlow<TrailWalkSessionState> = MutableStateFlow(initial)
        override val progressState: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())
        override fun activeSeconds(): Double = 0.0
        override suspend fun restoreAtLaunch() = Unit
        override fun attachForegroundHike(hike: Hike, profile: RouteProfile) = Unit
        override fun detachForegroundHike(hikeId: HikeId) = Unit
        override suspend fun startByHand(hikeId: HikeId): Boolean = false
        override suspend fun pause(): Boolean = false
        override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun resume(): Boolean = false
        override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
        override fun onAutoFollowChanged(hikeId: HikeId, enabled: Boolean) = Unit
        override fun onHikeDeleted(hikeId: HikeId) = Unit
        override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
        override fun dismissStartNotice() = Unit
        override fun keepFollowingAfterOffTrail() = Unit
        override fun consumeLastEndedWalk() = Unit
        override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
        override fun dismissPermissionIssue() = Unit
        override suspend fun toggleJunctionWarnings() = Unit
        override fun onAppForegrounded() = Unit
    }
}
