package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.testing.isShowingDialog
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * Record tapped before the launch knows what the last one left open, with the launch held at each
 * of its steps: the tap waits, and then comes to what a tap after the launch does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordDuringLaunchTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val gate = CompletableDeferred<Unit>()
    private val recorder = FakeRecordingController()
    private val walks = FakeTrailWalkController()
    private val openWalk = TrailWalkSessionState(
        walkedHikeId = HikeId("ridge-loop"),
        walkedHikeTitle = "Ridge Loop",
        phase = TrailWalkPhase.FOLLOWING,
        walkStartedAtEpochMillis = 1_000L
    )
    private val interrupted = RecordingSessionState(
        phase = RecordingPhase.PAUSED,
        sessionId = "interrupted",
        sessionStartedAtEpochMillis = 1_000L
    )

    @Test
    fun whileTheRecorderLooksTheTapWaitsAndThenAsksAboutTheRestoredWalk() = runTest {
        recorder.recoverGate = gate
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()
        assertThat(recorder.state.value.phase).isEqualTo(RecordingPhase.RECOVERING)
        assertWaiting(shell)

        letTheLaunchGoOn()

        assertAskedAboutTheWalk(shell)
    }

    @Test
    fun whileTheWalkIsRestoredTheTapWaitsAndThenAsksAboutIt() = runTest {
        walks.restoreGate = gate
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()
        assertWaiting(shell)

        letTheLaunchGoOn()

        assertAskedAboutTheWalk(shell)
    }

    /** Reading a large library's photos can take long, and nothing the tap comes to depends on it. */
    @Test
    fun beforeTheLaunchComesToItTheTapBeginsTheLookOnce() = runTest {
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce(
            LibraryStorage {
                gate.await()
                LibraryStorageState.DURABLE
            }
        )

        assertAskedAboutTheWalk(shell)

        letTheLaunchGoOn()
        assertThat(recorder.recoverCount).isEqualTo(1)
        assertThat(walks.restoreCalls).isEqualTo(1)
        assertAskedAboutTheWalk(shell)
    }

    @Test
    fun aRecordingTheLookFindsIsOpenedWithoutAskingAboutTheWalk() = runTest {
        recorder.recoverGate = gate
        recorder.sessionRecoveredAtLaunch = interrupted
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()
        assertWaiting(shell)

        letTheLaunchGoOn()

        assertOpensTheRecordingScreen(shell)
        assertThat(recorder.state.value.sessionId).isEqualTo("interrupted")
        assertThat(recorder.startCount).isEqualTo(0)
        assertThat(walks.sessionState.value.isWalkActive).isTrue()
    }

    @Test
    fun aHikeTheLookKeepsOpensItsCardAndLeavesTheWalk() = runTest {
        recorder.recoverGate = gate
        recorder.sessionRecoveredAtLaunch = RecordingSessionState(keptRecording = KeptRecording(sessionId = "kept"))
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()

        letTheLaunchGoOn()

        assertOpensTheRecordingScreen(shell)
        assertThat(walks.sessionState.value.isWalkActive).isTrue()
    }

    @Test
    fun withNothingLeftOpenSeveralTapsOpenTheRecordingScreenOnce() = runTest {
        recorder.recoverGate = gate
        val shell = tapRecordOnce()
        repeat(2) { shell.onRecordTapped() }
        assertWaiting(shell)

        letTheLaunchGoOn()

        assertOpensTheRecordingScreen(shell)
        assertThat(checkNotNull(shell.proceedToRecordingRequest.value).token).isEqualTo(1L)
        assertThat(recorder.startCount).isEqualTo(1)
    }

    /** The recorder can look again under a question already up, as a Start from a shortcut makes it. */
    @Test
    fun anAnswerGivenWhileTheRecorderLooksAgainHoldsOnceItHasLooked() = runTest {
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()
        assertAskedAboutTheWalk(shell)

        recorder.setSessionState(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        advanceUntilIdle()
        assertThat(shell.endWalkForRecordingPrompt.value.isAsking).isTrue()
        shell.onConfirmEndWalkForRecording(openWalk.activeWalkKey)
        advanceUntilIdle()
        assertThat(walks.sessionState.value.isWalkActive).isTrue()

        recorder.setSessionState(RecordingSessionState(recoverySettled = true))
        advanceUntilIdle()

        assertThat(walks.sessionState.value.isWalkActive).isFalse()
        assertOpensTheRecordingScreen(shell)
    }

    @Test
    fun anAnswerIsDroppedWithItsQuestionWhenTheRecorderFindsARecording() = runTest {
        walks.sessionRestoredAtLaunch = openWalk
        val shell = tapRecordOnce()

        recorder.setSessionState(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        advanceUntilIdle()
        shell.onConfirmEndWalkForRecording(openWalk.activeWalkKey)
        recorder.setSessionState(interrupted)
        advanceUntilIdle()

        assertThat(walks.sessionState.value.isWalkActive).isTrue()
        assertThat(shell.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        assertThat(shell.proceedToRecordingRequest.value).isNull()
    }

    private fun TestScope.tapRecordOnce(library: LibraryStorage = LibraryStorage.Durable): MapShellViewModel {
        val shell = createViewModel(library)
        shell.onRecordTapped()
        advanceUntilIdle()
        return shell
    }

    private fun TestScope.letTheLaunchGoOn() {
        gate.complete(Unit)
        advanceUntilIdle()
    }

    private fun assertWaiting(shell: MapShellViewModel) {
        assertThat(shell.isRecordWaiting()).isTrue()
        assertThat(shell.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        assertThat(shell.proceedToRecordingRequest.value).isNull()
    }

    private fun assertAskedAboutTheWalk(shell: MapShellViewModel) {
        assertThat(shell.isRecordWaiting()).isFalse()
        assertThat(shell.endWalkForRecordingPrompt.value.isAsking).isTrue()
        assertThat(shell.proceedToRecordingRequest.value).isNull()
        assertThat(walks.sessionState.value.isWalkActive).isTrue()
    }

    private fun assertOpensTheRecordingScreen(shell: MapShellViewModel) {
        assertThat(shell.isRecordWaiting()).isFalse()
        assertThat(shell.endWalkForRecordingPrompt.value.isShowingDialog).isFalse()
        assertThat(shell.proceedToRecordingRequest.value).isNotNull()
    }

    private fun MapShellViewModel.isRecordWaiting(): Boolean =
        createActivityChrome(walkSession.value).isRecordWaitingFlow.value

    private fun createViewModel(library: LibraryStorage): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = recorder,
        trailWalkController = walks,
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        libraryStorage = library
    )
}
