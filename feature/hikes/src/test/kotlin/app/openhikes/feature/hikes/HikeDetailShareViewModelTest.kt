package app.openhikes.feature.hikes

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
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Sharing a hike's GPX file or photo archive through Android's share sheet from Hike Detail. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailShareViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun sharingWritesTheFileOnceAndHandsItToTheShareSheetUntilOpened() = runTest {
        val hike = sampleDetailHike()
        val repo = FakeHikeRepository(listOf(hike))
        val gate = CompletableDeferred<Unit>()
        repo.shareGate = gate
        val viewModel = createViewModel(hike, repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.GPX))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().share).isEqualTo(HikeShareState(preparing = HikeExportFormat.GPX))

            // A second tap while the file is written shares once.
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            gate.complete(Unit)
            advanceUntilIdle()
            val ready = expectMostRecentItem().share.ready
            assertThat(repo.preparedShareFiles).containsExactly(ready)
            assertThat(ready?.mimeType).isEqualTo("application/gpx+xml")
            assertThat(ready?.displayName).startsWith("Thumsee Loop-")
            assertThat(ready?.displayName).endsWith(".gpx")

            viewModel.onShareSheetOpened(opened = true)
            advanceUntilIdle()
            val afterSheet = expectMostRecentItem()
            assertThat(afterSheet.share).isEqualTo(HikeShareState())
            assertThat(afterSheet.actionError).isNull()

            // The archive is offered once the first share is done.
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().share.ready?.mimeType).isEqualTo("application/zip")
            assertThat(repo.preparedShareFiles).hasSize(2)
            assertThat(repo.lastExportedUri).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aShareThatCannotBeWrittenOrOpenedSaysSo() = runTest {
        val hike = sampleDetailHike()
        val repo = FakeHikeRepository(listOf(hike))
        val viewModel = createViewModel(hike, repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            repo.nextShareFailure = IOException("Disk full")
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.GPX))
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.share).isEqualTo(HikeShareState())
            assertThat(failed.actionError).isEqualTo(HikeDetailError.SHARE_FAILED)

            viewModel.onDismissMessages()
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.GPX))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().share.ready).isNotNull()
            viewModel.onShareSheetOpened(opened = false)
            advanceUntilIdle()
            val unopened = expectMostRecentItem()
            assertThat(unopened.share).isEqualTo(HikeShareState())
            assertThat(unopened.actionError).isEqualTo(HikeDetailError.SHARE_FAILED)

            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(hike: Hike, repo: FakeHikeRepository): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hike.id.value,
        hikeRepository = repo,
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
        mapProviderKeys = MapProviderKeys.Empty,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher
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
