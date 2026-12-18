package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The hike sheet's Follow This Trail, Junction Warnings and place Pins switches when their change
 * fails to save, is slow to save, or is overtaken: the switch, the store and the walk engine must
 * end on the same value, and a failure is offered again as state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailControlSaveViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )
    private val repo = FakeHikeRepository(listOf(hike))
    private val settings = FakeUserSettingsRepository()
    private val walkController = FakeTrailWalkController()

    @Test
    fun followThatFailsToSaveLeavesTheSwitchAndTheRunningWalkAloneAndCanBeRetried() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            startWalk(viewModel)
            repo.nextAutoFollowFailure = IOException("Disk full")

            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.hike?.autoFollowEnabled).isTrue()
            assertThat(failed.followSwitchShows()).isTrue()
            assertThat(walkController.autoFollowChanges).isEmpty()
            assertThat(failed.walkSession.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
            assertThat(failed.failedControlSaves).containsExactly(HikeControl.FOLLOW_TRAIL)

            viewModel.onControlSaveAction(HikeControlSaveAction.RETRY)
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.hike?.autoFollowEnabled).isFalse()
            assertThat(retried.followSwitchShows()).isFalse()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false)
            assertThat(retried.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStorageErrorThrownWhileSavingFollowIsShownInsteadOfEscaping() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.nextAutoFollowException = IllegalStateException("database is locked")

            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.hike?.autoFollowEnabled).isTrue()
            assertThat(failed.failedControlSaves).containsExactly(HikeControl.FOLLOW_TRAIL)
            assertThat(walkController.autoFollowChanges).isEmpty()

            viewModel.onControlSaveAction(HikeControlSaveAction.DISMISS)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aHikeDeletedWhileFollowSavesNeitherTouchesTheEngineNorAsksToRetry() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate

            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()
            assertThat(repo.deleteHike(hike.id).isSuccess).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(walkController.autoFollowChanges).isEmpty()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun twoQuickFollowChangesEndOnTheLatestInTheStoreTheEngineAndTheSwitch() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate

            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()
            // The switch moves under the finger while the write runs; the store and engine wait for it.
            val saving = expectMostRecentItem()
            assertThat(saving.followSwitchShows()).isFalse()
            assertThat(saving.hike?.autoFollowEnabled).isTrue()
            assertThat(walkController.autoFollowChanges).isEmpty()
            // The second tap asks for the opposite of what the switch now shows.
            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(!saving.followSwitchShows())) { _, _ -> }
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.hike?.autoFollowEnabled).isTrue()
            assertThat(settled.followSwitchShows()).isTrue()
            assertThat(settled.requestedControlValues).isEmpty()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFollowChangeQueuedWhenTheSheetClosesIsStillTheOneThatIsStored() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("detail", viewModel) }
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()
            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(true)) { _, _ -> }
            cancelAndIgnoreRemainingEvents()
            store.clear()
            gate.complete(Unit)
            advanceUntilIdle()
        }

        assertThat(repo.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
        assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()
    }

    @Test
    fun aLateFailureOfAnOvertakenFollowChangeRaisesNoError() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            repo.nextAutoFollowFailure = IOException("Disk full")

            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()
            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(true)) { _, _ -> }
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.failedControlSaves).isEmpty()
            assertThat(settled.hike?.autoFollowEnabled).isTrue()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to true)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFollowWriteUnderWayWhenTheSheetClosesStillReachesTheEngine() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("detail", viewModel) }
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            viewModel.onWalkAction(HikeWalkAction.SetAutoFollow(false)) { _, _ -> }
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
            store.clear()
            gate.complete(Unit)
            advanceUntilIdle()
        }

        assertThat(repo.observeHike(hike.id).first()?.autoFollowEnabled).isFalse()
        assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false)
    }

    @Test
    fun junctionWarningsThatFailToSaveStayOffWithoutTheTrailDataNoteAndCanBeRetried() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            startWalk(viewModel)
            walkController.setSession(
                walkController.sessionState.value.copy(junctionCoverage = TrailJunctionCoverage.NONE)
            )
            walkController.nextJunctionWarningsSaveFails = true

            viewModel.onWalkAction(HikeWalkAction.ToggleJunctionWarnings) { _, _ -> }
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            val failedChip = checkNotNull(failed.junctionWarningsChip(viewModel))
            assertThat(failedChip.isEnabled).isFalse()
            assertThat(failedChip.coverageNoticeRes).isNull()
            assertThat(failed.failedControlSaves).containsExactly(HikeControl.JUNCTION_WARNINGS)
            assertThat(failed.walkSession.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

            viewModel.onControlSaveAction(HikeControlSaveAction.RETRY)
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(checkNotNull(retried.junctionWarningsChip(viewModel)).isEnabled).isTrue()
            assertThat(retried.failedControlSaves).isEmpty()
            assertThat(walkController.junctionWarningsSaves).containsExactly(true)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun turningWarningsOnAndStraightBackOffDuringASlowSaveEndsWithThemOff() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            startWalk(viewModel)
            val gate = CompletableDeferred<Unit>()
            walkController.junctionWarningsGate = gate

            viewModel.onWalkAction(HikeWalkAction.ToggleJunctionWarnings) { _, _ -> }
            advanceUntilIdle()
            val saving = expectMostRecentItem()
            assertThat(checkNotNull(saving.junctionWarningsChip(viewModel)).isEnabled).isTrue()
            assertThat(saving.walkSession.isJunctionWarningsEnabled).isFalse()
            viewModel.onWalkAction(HikeWalkAction.ToggleJunctionWarnings) { _, _ -> }
            advanceUntilIdle()
            assertThat(checkNotNull(expectMostRecentItem().junctionWarningsChip(viewModel)).isEnabled).isFalse()
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(checkNotNull(settled.junctionWarningsChip(viewModel)).isEnabled).isFalse()
            assertThat(settled.walkSession.isJunctionWarningsEnabled).isFalse()
            assertThat(walkController.junctionWarningsSaves).containsExactly(true, false).inOrder()
            assertThat(settled.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pinsThatFailToSaveKeepTheMapPinsAndCanBeRetried() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            settings.nextWriteFailure = IOException("Disk full")

            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.showsPlacePins).isTrue()
            assertThat(settings.currentSettings.showsPlacePins).isTrue()
            assertThat(failed.failedControlSaves).containsExactly(HikeControl.PLACE_PINS)

            viewModel.onControlSaveAction(HikeControlSaveAction.RETRY)
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.showsPlacePins).isFalse()
            assertThat(retried.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aNewerPinsChoiceWaitingBehindAFailingOneIsTheOneThatCounts() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            settings.placePinsGate = gate
            settings.nextWriteFailure = IOException("Disk full")

            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()
            viewModel.onSetShowPlacePins(true)
            viewModel.onSetShowPlacePins(false)
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.showsPlacePins).isFalse()
            assertThat(settings.currentSettings.showsPlacePins).isFalse()
            assertThat(settled.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun HikeDetailUiState.followSwitchShows(): Boolean =
        requestedControlValues[HikeControl.FOLLOW_TRAIL] ?: checkNotNull(hike).autoFollowEnabled

    private fun TestScope.startWalk(viewModel: HikeDetailViewModel) {
        advanceUntilIdle()
        viewModel.onWalkAction(HikeWalkAction.ToggleWalk) { _, _ -> }
        advanceUntilIdle()
    }

    private fun HikeDetailUiState.junctionWarningsChip(viewModel: HikeDetailViewModel) = sheetContextActions(
        onWalkAction = { action -> viewModel.onWalkAction(action) { _, _ -> } },
        onPlaceAction = {},
        onPhotoAction = {}
    ).junctionWarnings

    private fun createViewModel(): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = repo,
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = walkController,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(isAvailable = false),
        mapProviderKeys = MapProviderKeys.Empty,
        proEntitlementRepository = FakeProEntitlementRepository(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        watchTrailSender = FakeWatchTrailSender()
    )
}
