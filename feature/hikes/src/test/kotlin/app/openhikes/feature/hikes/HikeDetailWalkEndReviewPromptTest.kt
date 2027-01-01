package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.TrailWalkEnd
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.AppReviewMoment
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkEndReason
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The hike sheet's *End and Save Hike* asks for the store's rating prompt only when the walk it
 * kept covered its trail. A walk ended partway, or an End the store refused, asks nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailWalkEndReviewPromptTest {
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
    private val walkController = FakeTrailWalkController()
    private val reviewPrompt = FakeAppReviewPrompt()
    private val hikes = FakeHikeRepository(listOf(hike))

    @Test
    fun endAndSaveHikeOnceTheWalkCoveredItsTrailAsksOnce() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            awaitItem()
            startWalking(viewModel)

            walkController.nextEndResult = TrailWalkEnd.Kept(walk(covering = 980.0, of = 1_000.0))
            viewModel.onWalkAction(HikeWalkAction.RequestEndWalk) { _, _ -> }
            advanceUntilIdle()
            assertThat(reviewPrompt.asked).isEmpty() // asking whether to end is not a finish
            viewModel.onWalkAction(HikeWalkAction.ConfirmEndWalk) { _, _ -> }
            advanceUntilIdle()

            // The summary opens all the same: nothing waits on the store.
            assertThat(viewModel.savedWalks.pending.value).hasSize(1)
            assertThat(reviewPrompt.asked).containsExactly(AppReviewMoment.TRAIL_FINISHED)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun endAndSaveHikePartwayAlongAsksNothing() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            awaitItem()
            startWalking(viewModel)

            walkController.nextEndResult = TrailWalkEnd.Kept(walk(covering = 500.0, of = 1_000.0))
            viewModel.onWalkAction(HikeWalkAction.RequestEndWalk) { _, _ -> }
            viewModel.onWalkAction(HikeWalkAction.ConfirmEndWalk) { _, _ -> }
            advanceUntilIdle()

            assertThat(walkController.endCalls).isEqualTo(1)
            assertThat(reviewPrompt.asked).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anEndTheStoreRefusedAsksNothing() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            awaitItem()
            startWalking(viewModel)

            walkController.nextEndResult = TrailWalkEnd.Refused
            viewModel.onWalkAction(HikeWalkAction.RequestEndWalk) { _, _ -> }
            viewModel.onWalkAction(HikeWalkAction.ConfirmEndWalk) { _, _ -> }
            advanceUntilIdle()

            assertThat(expectMostRecentItem().showEndWalkRefusedDialog).isTrue()
            assertThat(reviewPrompt.asked).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anEndConfirmedAfterTheWalkFinishedByItselfOpensItsSummaryAndAsksNothingMore() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            awaitItem()
            startWalking(viewModel)
            val startedAt = checkNotNull(walkController.sessionState.value.activeWalkKey).startedAtEpochMillis
            viewModel.onWalkAction(HikeWalkAction.RequestEndWalk) { _, _ -> }
            val finished = walk(covering = 1_000.0, of = 1_000.0)
                .copy(startedAtEpochMillis = startedAt, endReason = TrailWalkEndReason.REACHED_END)
            hikes.seedWalkForTest(walk(covering = 500.0, of = 1_000.0))
            hikes.seedWalkForTest(finished)

            walkController.nextEndResult = TrailWalkEnd.Stale
            viewModel.onWalkAction(HikeWalkAction.ConfirmEndWalk) { _, _ -> }
            advanceUntilIdle()

            assertThat(viewModel.savedWalks.take()).isEqualTo(finished.id)
            assertThat(reviewPrompt.asked).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun TestScope.startWalking(viewModel: HikeDetailViewModel) {
        advanceUntilIdle()
        viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
        advanceUntilIdle()
        assertThat(walkController.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    private fun walk(covering: Double, of: Double) = HikeWalk(
        id = "walk-$covering",
        hikeId = hike.id,
        startedAtEpochMillis = 0L,
        endedAtEpochMillis = 3_600_000L,
        distanceMeters = covering,
        durationSeconds = 3_000.0,
        coveredIntervals = listOf(0.0, covering),
        furthestDistanceMeters = covering,
        routeDistanceMeters = of,
        endReason = TrailWalkEndReason.ENDED
    )

    private fun createViewModel(): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = reviewPrompt,
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = hikes,
        userSettingsRepository = FakeUserSettingsRepository(),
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
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}
