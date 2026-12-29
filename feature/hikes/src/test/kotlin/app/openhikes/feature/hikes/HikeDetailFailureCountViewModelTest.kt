package app.openhikes.feature.hikes

import android.database.SQLException
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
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
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Each failure on the hike page counts, so that TalkBack reads the same error out again. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailFailureCountViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theSameErrorOfAnotherTryIsAFailureOfItsOwn() = runTest {
        val repository = FakeHikeRepository(listOf(sampleDetailHike()))
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onStartRename()
            viewModel.onTitleDraftChange("Sunny Loop")
            val counts = List(2) {
                repository.nextRenameFailure = IOException("Disk error")
                viewModel.onCommitRename()
                advanceUntilIdle()
                val failed = expectMostRecentItem()
                assertThat(failed.actionError).isEqualTo(HikeDetailError.RENAME_FAILED)
                failed.failureCount
            }
            assertThat(counts).containsExactly(1, 2).inOrder()

            viewModel.onDismissMessages()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().actionError).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Whatever left them missing: no connection, or a library that refuses them. */
    @Test
    fun aRetryThatLeavesCommunityPhotosMissingSaysSoEachTime() = runTest {
        val repository = FakeHikeRepository(listOf(sampleDetailHike().copy(importedFromListingId = "osm:r/10411")))
        repository.seedOwedCommunityPhotos(HIKE_ID, CommunityTestFixtures.sampleCommonsPhotos())
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            suspend fun retry(): HikeDetailUiState {
                viewModel.onRetryMissingCommunityPhotos()
                advanceUntilIdle()
                return expectMostRecentItem()
            }

            repository.communityPhotoDownloadsSucceed = false
            val offline = retry()
            assertThat(offline.actionError).isEqualTo(HikeDetailError.COMMUNITY_PHOTOS_RETRY_FAILED)

            repository.communityPhotoDownloadsSucceed = true
            repository.nextCommunityPhotoRetryFailure = SQLException("database or disk is full")
            val refused = retry()
            assertThat(refused.actionError).isEqualTo(HikeDetailError.COMMUNITY_PHOTOS_RETRY_FAILED)
            assertThat(refused.missingCommunityPhotoCount).isEqualTo(2)
            assertThat(listOf(offline.failureCount, refused.failureCount)).containsExactly(1, 2).inOrder()

            val finished = retry()
            assertThat(finished.actionError).isNull()
            assertThat(finished.missingCommunityPhotoCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun eachLocationRefusalIsAFailureOfItsOwn() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val counts = List(2) {
                viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
                val refusal = HikeWalkAction.PermissionResult(grantedFine = false, grantedCoarse = false)
                viewModel.onWalkAction(refusal) { _, _ -> }
                advanceUntilIdle()
                val refused = expectMostRecentItem()
                assertThat(refused.walkSession.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_DENIED)
                refused.failureCount
            }

            assertThat(counts).containsExactly(1, 2).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Else the banner, and TalkBack, would say again that the rename failed. */
    @Test
    fun aLocationRefusalTakesThePlaceOfAnOlderError() = runTest {
        val repository = FakeHikeRepository(listOf(sampleDetailHike()))
        val viewModel = createViewModel(repository)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onStartRename()
            repository.nextRenameFailure = IOException("Disk error")
            viewModel.onCommitRename()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().actionError).isEqualTo(HikeDetailError.RENAME_FAILED)

            viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
            val refusal = HikeWalkAction.PermissionResult(grantedFine = false, grantedCoarse = false)
            viewModel.onWalkAction(refusal) { _, _ -> }
            advanceUntilIdle()
            val refused = expectMostRecentItem()
            assertThat(refused.actionError).isNull()
            assertThat(refused.walkSession.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_DENIED)
            assertThat(refused.failureCount).isEqualTo(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(
        repository: FakeHikeRepository = FakeHikeRepository(listOf(sampleDetailHike()))
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = HIKE_ID.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = repository,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = FakeTrailWalkController(),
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
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )

    private fun sampleDetailHike(): Hike = Hike(
        id = HIKE_ID,
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )

    private companion object {
        val HIKE_ID = HikeId("h1")
    }
}
