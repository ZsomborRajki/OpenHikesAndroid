package app.openhikes.feature.recording

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.RecordingRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun autoStartCarriesItsSeedThroughThePermissionAnswerAndTheScreensStartRetriesIt() = runTest {
        val controller = FakeRecordingController()
        val seed = RecordingSeed(
            startedAtEpochMillis = 1_000L,
            points = listOf(RecordingPoint(47.0, 12.0, 1_000L, 10.0, flags = RecordingPointFlags.CARRIED))
        )
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart(carrying = seed) }
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
        viewModel.takeStartsWhileResumed()
        val store = ViewModelStore().apply { put("rec", viewModel) }
        val collector = launch { viewModel.uiState.collect {} }

        advanceUntilIdle()
        assertThat(viewModel.locationRequests.request.value).isNotNull()
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = false))
        advanceUntilIdle()
        assertThat(controller.unclaimedSeed).isEqualTo(seed)

        // The screen's Start is the retry of that handoff.
        viewModel.onAction(RecordingAction.DismissFailure)
        viewModel.onAction(RecordingAction.Start)
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()
        assertThat(controller.startSeeds).containsExactly(seed)

        // A plain request from the map's Record button carries nothing.
        controller.discard()
        entryCoordinator.requestAutoStart()
        advanceUntilIdle()
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
        advanceUntilIdle()
        assertThat(controller.startSeeds).containsExactly(seed, null).inOrder()

        collector.cancel()
        store.clear()
    }

    @Test
    fun leavingTheScreenAfterAFailedHandoffLetsItsWalkGo() = runTest {
        val controller = FakeRecordingController()
        val seed = RecordingSeed(
            startedAtEpochMillis = 1_000L,
            points = listOf(RecordingPoint(47.0, 12.0, 1_000L, 10.0, flags = RecordingPointFlags.CARRIED))
        )
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart(carrying = seed) }
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
        viewModel.takeStartsWhileResumed()
        val store = ViewModelStore().apply { put("rec", viewModel) }
        val collector = launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.onAction(RecordingAction.PermissionResult(grantedFine = false))
        advanceUntilIdle()
        assertThat(controller.unclaimedSeed).isEqualTo(seed)

        collector.cancel()
        store.clear()

        // A Start on the screen's next visit, however much later, begins where the hiker stands.
        assertThat(controller.unclaimedSeed).isNull()
    }

    @Test
    fun consumesAutoStartClaimsMapTracksLiveCoordinateAndReleasesOnClear() = runTest {
        val controller = FakeRecordingController()
        val entryCoordinator = RecordingEntryCoordinator().apply { requestAutoStart() }
        val coordinator = MapClaimCoordinator()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = coordinator,
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
        viewModel.takeStartsWhileResumed()
        val store = ViewModelStore().apply { put("rec", viewModel) }

        advanceUntilIdle()
        assertThat(controller.startCount).isEqualTo(1)
        assertThat(entryCoordinator.pendingAutoStart.value).isFalse()
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo(RecordingRoute)

        controller.emitTrace(
            RecordingTraceSnapshot(
                hikeId = HikeId("rec-1"),
                points = listOf(RouteCoordinate(latitude = 47.71842, longitude = 12.83177))
            )
        )
        advanceUntilIdle()
        val command = coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(command?.center).isEqualTo(GeoCoordinate(47.71842, 12.83177))
        // Following each new point keeps the camera on the hiker, so My Location keeps tracking.
        assertThat(command?.followsHiker).isTrue()

        store.clear()
        assertThat(coordinator.activeClaim.value).isNull()
    }

    @Test
    fun permissionGatingRequestsRuntimePermissionOutsideSimulatedMode() = runTest {
        val controller = FakeRecordingController()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            assertThat(viewModel.locationRequests.request.value).isNotNull()
            assertThat(controller.startCount).isEqualTo(0)

            viewModel.onAction(RecordingAction.PermissionResult(grantedFine = false))
            advanceUntilIdle()
            val denied = expectMostRecentItem()
            assertThat(viewModel.locationRequests.request.value).isNull()
            assertThat(denied.session.failure).isEqualTo(RecordingFailure.LocationDenied)

            viewModel.onAction(RecordingAction.TryAgain)
            viewModel.onAction(RecordingAction.PermissionResult(grantedFine = true))
            advanceUntilIdle()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun stopFlowHandlesZeroPointDiscardAndPreselectedTitleSaveAndRetry() = runTest {
        val controller = FakeRecordingController()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()

            viewModel.onAction(RecordingAction.Stop)
            advanceUntilIdle()
            val discardedEmpty = expectMostRecentItem()
            assertThat(discardedEmpty.discardCompleted).isTrue()
            viewModel.consumeNavigation()

            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
            controller.emitTrace(
                RecordingTraceSnapshot(
                    hikeId = HikeId(controller.state.value.sessionId!!),
                    points = listOf(
                        RouteCoordinate(47.71842, 12.83177),
                        RouteCoordinate(47.71920, 12.83090)
                    )
                )
            )

            viewModel.onAction(RecordingAction.Stop)
            advanceUntilIdle()
            val askName = expectMostRecentItem()
            assertThat(askName.stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)
            assertThat(viewModel.stopNameDraft.value).isEqualTo(askName.offeredTitle)

            controller.nextStopFailure = IOException("Save failed")
            viewModel.onAction(RecordingAction.ConfirmStopSave)
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.session.canRetrySave).isTrue()

            viewModel.onAction(RecordingAction.RetrySave)
            advanceUntilIdle()
            val saved = expectMostRecentItem()
            assertThat(saved.savedHikeId).isNotNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aColdStopQuestionWaitsForTheRecordingItsJournalRestores() = runTest {
        val controller = FakeRecordingController().apply {
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-cold")
        }
        val entryCoordinator = RecordingEntryCoordinator()
        // The link queues its question before the screen opens, ahead of the shell's recovery.
        entryCoordinator.requestStopQuestion()
        val viewModel = coldLaunchViewModel(controller, entryCoordinator)

        viewModel.uiState.test {
            advanceUntilIdle()

            assertThat(controller.state.value.sessionId).isEqualTo("rec-cold")
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.discardCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStopQuestionWaitsForRecoveryAlreadyStartedByTheShell() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = FakeRecordingController().apply {
            recoverGate = gate
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "restored")
        }
        val entryCoordinator = RecordingEntryCoordinator()
        entryCoordinator.requestStopQuestion()
        launch { controller.recoverOpenSession() }
        runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECOVERING)

        coldLaunchViewModel(controller, entryCoordinator).uiState.test {
            runCurrent()
            assertThat(entryCoordinator.pendingStopQuestion.value).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.recoverCount).isEqualTo(1)
            assertThat(controller.state.value.sessionId).isEqualTo("restored")
            assertThat(controller.discardCount).isEqualTo(0)
            assertThat(controller.stopCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStopQuestionExpiresWhenRecoveryFindsNoRecording() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = FakeRecordingController().apply { recoverGate = gate }
        val entryCoordinator = RecordingEntryCoordinator()
        entryCoordinator.requestStopQuestion()
        launch { controller.recoverOpenSession() }
        runCurrent()

        coldLaunchViewModel(controller, entryCoordinator).uiState.test {
            runCurrent()
            assertThat(entryCoordinator.pendingStopQuestion.value).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(controller.recoverCount).isEqualTo(1)
            assertThat(expectMostRecentItem().stopDialogStep).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aDelayedTileQuestionLeavesTheNextRecordingAlone() = runTest {
        val controller = FakeRecordingController()
        val entry = RecordingEntryCoordinator()
        controller.start()
        controller.holdsKeepsakesForStop = true
        val decision = checkNotNull(controller.settledStopDecision())
        assertThat(decision.step).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
        entry.requestStopPrompt(decision.sessionId)
        controller.discard()
        controller.holdsKeepsakesForStop = false
        controller.start()
        val nextId = checkNotNull(controller.state.value.sessionId)
        assertThat(nextId).isNotEqualTo(decision.sessionId)

        coldLaunchViewModel(controller, entry).uiState.test {
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            assertThat(controller.state.value.sessionId).isEqualTo(nextId)
            assertThat(expectMostRecentItem().stopDialogStep).isNull()

            // The replacement recording must not get the earlier recording's question either.
            controller.holdsKeepsakesForStop = true
            entry.requestStopPrompt(decision.sessionId)
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTileQuestionForTheRestoredRecordingOnlyAsksEvenIfItBecomesEmpty() = runTest {
        val controller = FakeRecordingController().apply {
            holdsKeepsakesForStop = true
            sessionRecoveredAtLaunch = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "rec-cold")
        }
        val entry = RecordingEntryCoordinator()
        entry.requestStopPrompt("rec-cold")
        val screen = coldLaunchViewModel(controller, entry)

        screen.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            assertThat(entry.pendingStopPrompt.value).isNull()
            screen.onAction(RecordingAction.DismissStopDialog)

            entry.requestStopPrompt("rec-cold")
            controller.holdsKeepsakesForStop = false
            advanceUntilIdle()
            assertThat(entry.pendingStopPrompt.value).isNull()
            assertThat(expectMostRecentItem().stopDialogStep).isNull()
            assertThat(controller.state.value.sessionId).isEqualTo("rec-cold")
            assertThat(controller.discardCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun coldLaunchViewModel(controller: FakeRecordingController, entryCoordinator: RecordingEntryCoordinator) =
        RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

    @Test
    fun stopQuestionFromAnExportedLinkAsksButNeverEndsARecordingByItself() = runTest {
        val controller = FakeRecordingController()
        val entryCoordinator = RecordingEntryCoordinator()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = entryCoordinator,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            val sessionId = checkNotNull(controller.state.value.sessionId)

            // Nothing walked and nothing kept: the screen's own Stop would end it, the link must not.
            entryCoordinator.requestStopQuestion()
            advanceUntilIdle()
            val untouched = expectMostRecentItem()
            assertThat(entryCoordinator.pendingStopQuestion.value).isFalse()
            assertThat(untouched.stopDialogStep).isNull()
            assertThat(untouched.discardCompleted).isFalse()
            assertThat(controller.discardCount).isEqualTo(0)
            assertThat(controller.state.value.sessionId).isEqualTo(sessionId)

            // Photos or places make the question the discard confirmation, left for the hiker.
            controller.holdsKeepsakesForStop = true
            entryCoordinator.requestStopQuestion()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
            viewModel.onAction(RecordingAction.DismissStopDialog)
            controller.holdsKeepsakesForStop = false

            // A walked line makes it the save question.
            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
            controller.emitTrace(
                RecordingTraceSnapshot(
                    hikeId = HikeId(sessionId),
                    points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
                )
            )
            entryCoordinator.requestStopQuestion()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)
            assertThat(controller.stopCount).isEqualTo(0)
            assertThat(controller.state.value.sessionId).isEqualTo(sessionId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun reopenedViewModelObservesConfirmedStopCompletingAfterBackNavigation() = runTest {
        val gate = CompletableDeferred<Unit>()
        val controller = FakeRecordingController(externalScope = backgroundScope).apply {
            stopGate = gate
        }
        fun newViewModel() = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )
        val firstVm = newViewModel()
        val firstStore = ViewModelStore().apply { put("first", firstVm) }
        firstVm.onAction(RecordingAction.Start)
        advanceUntilIdle()
        val sessionId = checkNotNull(controller.state.value.sessionId)
        controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
        controller.emitTrace(
            RecordingTraceSnapshot(
                hikeId = HikeId(sessionId),
                points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
            )
        )

        firstVm.onAction(RecordingAction.Stop)
        advanceUntilIdle()
        firstVm.onAction(RecordingAction.ConfirmStopSave)
        runCurrent()
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.SAVING)

        // Pressing Back clears the first ViewModel while finalization is suspended on applicationScope.
        firstStore.clear()

        val secondVm = newViewModel()
        val secondStore = ViewModelStore().apply { put("second", secondVm) }
        secondVm.uiState.test {
            assertThat(expectMostRecentItem().session.phase).isEqualTo(RecordingPhase.SAVING)
            gate.complete(Unit)
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.session.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(settled.savedHikeId).isEqualTo(HikeId(sessionId))
            cancelAndIgnoreRemainingEvents()
        }
        secondStore.clear()
    }

    @Test
    fun discardFromStopNameDialogAsksExplicitConfirmationAndDropsStaleAnswer() = runTest {
        val controller = FakeRecordingController()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            val firstSessionId = checkNotNull(controller.state.value.sessionId)
            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
            controller.emitTrace(
                RecordingTraceSnapshot(
                    hikeId = HikeId(firstSessionId),
                    points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
                )
            )

            viewModel.onAction(RecordingAction.Stop)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stopDialogStep).isEqualTo(RecordingStopStep.ASK_NAME)

            viewModel.onAction(RecordingAction.ConfirmStopDiscard)
            advanceUntilIdle()
            val confirming = expectMostRecentItem()
            assertThat(confirming.stopDialogStep).isNull()
            assertThat(confirming.showDiscardDialog).isTrue()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

            // Replace session externally before confirming discard -> stale confirmation must be dropped.
            controller.stop()
            controller.start()
            val replacementSessionId = checkNotNull(controller.state.value.sessionId)

            viewModel.onAction(RecordingAction.ConfirmDiscard)
            advanceUntilIdle()
            assertThat(controller.state.value.isActive).isTrue()
            assertThat(controller.state.value.sessionId).isEqualTo(replacementSessionId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failedDiscardKeepsTheRecordingAndTryAgainRetriesTheDiscard() = runTest {
        val controller = FakeRecordingController()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            val sessionId = checkNotNull(controller.state.value.sessionId)
            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 120.0, pointCount = 2))
            controller.emitTrace(
                RecordingTraceSnapshot(
                    hikeId = HikeId(sessionId),
                    points = listOf(RouteCoordinate(47.71842, 12.83177), RouteCoordinate(47.71920, 12.83090))
                )
            )
            viewModel.onAction(RecordingAction.Stop)
            advanceUntilIdle()
            viewModel.onAction(RecordingAction.ConfirmStopDiscard)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showDiscardDialog).isTrue()

            controller.nextDiscardFailure = IOException("Database is locked")
            viewModel.onAction(RecordingAction.ConfirmDiscard)
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.discardCompleted).isFalse()
            assertThat(failed.session.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.session.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(failed.session.sessionId).isEqualTo(sessionId)

            // Try again finishes the discard the hiker already confirmed instead of resuming it.
            viewModel.onAction(RecordingAction.TryAgain)
            advanceUntilIdle()
            val discarded = expectMostRecentItem()
            assertThat(discarded.discardCompleted).isTrue()
            assertThat(discarded.discardedHikeId).isEqualTo(HikeId(sessionId))
            assertThat(controller.resumeCount).isEqualTo(0)
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun stopFlowGuardsReplacementRecordingAcrossSettlingAndControllerLocks() = runTest {
        val controller = FakeRecordingController()
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()

            // Session B replaces empty session A while settledStopDecision is suspended.
            val settleGate = CompletableDeferred<Unit>()
            controller.settledStopGate = settleGate
            viewModel.onAction(RecordingAction.Stop)
            runCurrent()
            controller.discard()
            controller.start()
            val secondSessionId = checkNotNull(controller.state.value.sessionId)
            settleGate.complete(Unit)
            advanceUntilIdle()

            assertThat(controller.state.value.isActive).isTrue()
            assertThat(controller.state.value.sessionId).isEqualTo(secondSessionId)
            assertThat(expectMostRecentItem().discardCompleted).isFalse()

            // Session C replaces empty session B after settledStopDecision returns END_EMPTY, before discard lock.
            controller.settledStopGate = null
            val discardGate = CompletableDeferred<Unit>()
            controller.discardGate = discardGate
            viewModel.onAction(RecordingAction.Stop)
            runCurrent()
            controller.discard()
            controller.start()
            val thirdSessionId = checkNotNull(controller.state.value.sessionId)
            discardGate.complete(Unit)
            advanceUntilIdle()

            assertThat(controller.state.value.isActive).isTrue()
            assertThat(controller.state.value.sessionId).isEqualTo(thirdSessionId)
            assertThat(expectMostRecentItem().discardCompleted).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun addPlaceTipWaitsForRecordingFixAndRetiresOnDismiss() = runTest {
        val controller = FakeRecordingController()
        val tipsRepo = FakeFirstRunTipsRepository(initialEnabled = true)
        val viewModel = RecordingViewModel(
            recordingController = controller,
            photoPinWords = EnglishPhotoPinWords,
            appReviewPrompt = FakeAppReviewPrompt(),
            recordingEntryCoordinator = RecordingEntryCoordinator(),
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = tipsRepo,
            mapClaimCoordinator = MapClaimCoordinator(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true, enableSimulatedLocation = true)),
            motionSensorAccess = FakeMotionSensorAccess(),
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            awaitItem()
            viewModel.onAction(RecordingAction.Start)
            advanceUntilIdle()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(expectMostRecentItem().showAddPlaceTip).isFalse()

            controller.emitStats(RecordingStatsSnapshot(distanceMeters = 10.0, pointCount = 1))
            advanceUntilIdle()
            assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            assertThat(expectMostRecentItem().showAddPlaceTip).isTrue()

            viewModel.onAction(RecordingAction.DismissAddPlaceTip)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showAddPlaceTip).isFalse()
            assertThat(tipsRepo.dismissedTips).containsExactly(FirstRunTip.ADD_PLACE)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
