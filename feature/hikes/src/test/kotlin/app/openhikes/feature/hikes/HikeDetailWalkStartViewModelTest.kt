package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailWalkStartViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun refusedStartShowsDialogUntilDismissedAndStartCanBeTriedAgain() = runTest {
        val hike = sampleDetailHike()
        val walkController = FakeTrailWalkController()
        val viewModel = createViewModel(hike = hike, walkController = walkController)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            walkController.nextStartByHandResult = false
            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.showStartWalkRefusedDialog).isTrue()
            assertThat(refused.isWalkingThisHike).isFalse()

            viewModel.onWalkAction(HikeWalkAction.DismissStartRefused) { _, _ -> }
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showStartWalkRefusedDialog).isFalse()

            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            advanceUntilIdle()
            val started = expectMostRecentItem()
            assertThat(started.walkSession.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
            assertThat(started.showStartWalkRefusedDialog).isFalse()
            assertThat(walkController.startByHandCalls).isEqualTo(2)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStartTapFromThePreviousFrameCannotPauseTheWalkThatJustStarted() = runTest {
        val hike = sampleDetailHike()
        val walk = FakeTrailWalkController()
        val detail = createViewModel(hike, walk)
        detail.uiState.test {
            advanceUntilIdle()
            val start = expectMostRecentItem().walkToggle
            walk.emitStartNotice(hike.id, hike.title)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isWalkingThisHike).isTrue()
            detail.onWalkAction(start) { _, _ -> }
            advanceUntilIdle()
            assertThat(walk.pauseCalls).isEqualTo(0)
            assertThat(walk.startByHandCalls).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun repeatedStartTapQueuedBehindASuccessfulStartShowsNoRefusal() = runTest {
        val hike = sampleDetailHike()
        val walkController = FakeTrailWalkController()
        val viewModel = createViewModel(hike = hike, walkController = walkController)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Both taps land before the first start has gone through.
            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            advanceUntilIdle()

            val state = expectMostRecentItem()
            assertThat(walkController.startByHandCalls).isEqualTo(2)
            assertThat(state.walkSession.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
            assertThat(state.showStartWalkRefusedDialog).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStartThatGaveWayToARecordingStillStartingShowsNoRefusal() = runTest {
        val hike = sampleDetailHike()
        val walkController = FakeTrailWalkController().apply { nextStartByHandResult = false }
        val recordingController = FakeRecordingController().apply { isStartPending = true }
        val viewModel = createViewModel(hike, walkController, recordingController = recordingController)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            advanceUntilIdle()
            assertThat(walkController.startByHandCalls).isEqualTo(1)
            assertThat(expectMostRecentItem().showStartWalkRefusedDialog).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun startRefusedForLocationShowsPermissionIssueInsteadOfStartRefusal() = runTest {
        val hike = sampleDetailHike()
        val walkController = FakeTrailWalkController()
        val viewModel = createViewModel(hike = hike, walkController = walkController)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            walkController.onLocationPermissionDenied(hasCoarse = false)
            walkController.nextStartByHandResult = false
            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.walkSession.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_DENIED)
            assertThat(refused.showStartWalkRefusedDialog).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStartWaitingForLocationIsAnsweredOnce() = runTest {
        val hike = sampleDetailHike()
        val walkController = FakeTrailWalkController()
        val detail = createViewModel(hike, walkController, launchConfig = LaunchConfig.Production)
        detail.uiState.test {
            advanceUntilIdle()
            detail.onWalkAction(detail.uiState.value.walkToggle) { _, _ -> }
            cancelAndIgnoreRemainingEvents()
        }
        repeat(2) {
            detail.onWalkAction(HikeWalkAction.PermissionResult(grantedFine = true, grantedCoarse = true)) { _, _ -> }
            advanceUntilIdle()
        }

        assertThat(walkController.startByHandCalls).isEqualTo(1)
        assertThat(walkController.sessionState.value.walkedHikeId).isEqualTo(hike.id)
    }

    @Test
    fun anAllowThatComesBeforeThePausedWalkIsRestoredResumesIt() = runTest {
        val hike = sampleDetailHike()
        val paused = TrailWalkSessionState(
            walkedHikeId = hike.id,
            phase = TrailWalkPhase.PAUSED,
            walkStartedAtEpochMillis = 1_000L
        )
        val savedState = SavedStateHandle()
        val beforeTheEnd = createViewModel(hike, FakeTrailWalkController(paused), savedState, LaunchConfig.Production)
        val collector = launch { beforeTheEnd.uiState.collect {} }
        advanceUntilIdle()
        beforeTheEnd.onWalkAction(beforeTheEnd.uiState.value.walkToggle) { _, _ -> }
        collector.cancel()

        val walkController = FakeTrailWalkController().apply { sessionRestoredAtLaunch = paused }
        val restored = createViewModel(hike, walkController, savedState.copied(), LaunchConfig.Production)
        restored.onWalkAction(HikeWalkAction.PermissionResult(grantedFine = true, grantedCoarse = true)) { _, _ -> }
        advanceUntilIdle()

        assertThat(walkController.resumeCalls).isEqualTo(1)
        assertThat(walkController.startByHandCalls).isEqualTo(0)
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    /** What a process ended in the background leaves for the next one. */
    private fun SavedStateHandle.copied(): SavedStateHandle = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private fun createViewModel(
        hike: Hike,
        walkController: FakeTrailWalkController,
        savedState: SavedStateHandle = SavedStateHandle(),
        launchConfig: LaunchConfig = LaunchConfig(enableSimulatedLocation = true),
        recordingController: FakeRecordingController = FakeRecordingController()
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = savedState,
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = FakeHikeRepository(listOf(hike)),
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = walkController,
        recordingController = recordingController,
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(launchConfig),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )

    private fun sampleDetailHike(): Hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )
}
