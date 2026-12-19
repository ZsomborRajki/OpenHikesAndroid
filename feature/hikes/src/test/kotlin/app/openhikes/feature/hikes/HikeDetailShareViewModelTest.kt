package app.openhikes.feature.hikes

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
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
import kotlinx.coroutines.test.TestScope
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

    @Test
    fun sharingAnOverLimitArchiveReportsArchiveTooLargeBeforeOpeningShareSheet() = runTest {
        val photo = HikePhoto(id = "big", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val hike = sampleDetailHike().copy(photos = listOf(photo))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("big", ByteArray(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES.toInt() + 1))
        }
        val viewModel = createViewModel(hike, repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.share).isEqualTo(HikeShareState())
            assertThat(failed.actionError).isEqualTo(HikeDetailError.ARCHIVE_TOO_LARGE)
            assertThat(repo.preparedShareFiles).isEmpty()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun oversizedArchiveShowsActionableErrorBeforeOpeningPickerAndNeverMarksSaveSuccess() = runTest {
        val overLimitRoute = List(260_000) { index ->
            RouteCoordinate(
                latitude = 47.7180 + index * 0.000001,
                longitude = 12.8310 + index * 0.000001,
                elevationMeters = 530.0,
                timestampEpochMillis = index * 1_000L
            )
        }
        val oversizedHike = sampleDetailHike().copy(route = overLimitRoute)
        val repo = FakeHikeRepository(listOf(oversizedHike))
        val viewModel = createViewModel(hike = oversizedHike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val errorState = expectMostRecentItem()
            assertThat(errorState.pendingArchiveFileName).isNull()
            assertThat(errorState.exportSuccess).isFalse()
            assertThat(errorState.actionError).isEqualTo(HikeDetailError.ARCHIVE_TOO_LARGE)
            assertThat(repo.exportHikeArchiveCalls).isEqualTo(0)
            assertThat(repo.exportHikeArchiveToUriCalls).isEqualTo(0)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun archiveGrowingPastPerPhotoLimitAfterDestinationPickedReportsTooLarge() = runTest {
        val photo = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val hike = sampleDetailHike().copy(photos = listOf(photo))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
        }
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().pendingArchiveFileName).isNotNull()

            repo.putPhotoBytesForTest("p-1", ByteArray(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES.toInt() + 1))
            viewModel.onArchiveExportDestinationPicked("content://exports/grew.zip")
            advanceUntilIdle()

            val afterSave = expectMostRecentItem()
            assertThat(afterSave.exportSuccess).isFalse()
            assertThat(afterSave.actionError).isEqualTo(HikeDetailError.ARCHIVE_TOO_LARGE)
            assertThat(repo.lastExportedArchiveUri).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(hike: Hike, repo: FakeHikeRepository): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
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
        proEntitlementRepository = FakeProEntitlementRepository(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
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
