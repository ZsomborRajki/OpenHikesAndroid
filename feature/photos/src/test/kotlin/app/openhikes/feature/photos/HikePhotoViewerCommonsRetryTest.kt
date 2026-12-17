package app.openhikes.feature.photos

import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeCommonsPhotoRefetchRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Try Again on a saved Commons copy whose picture is missing from this device. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikePhotoViewerCommonsRetryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hikeId = HikeId("h1")
    private val copy = HikePhoto(
        id = "commons-copy",
        hikeId = hikeId,
        capturedAtEpochMillis = 1_000L,
        importedAuthorName = "Clara Berg",
        license = HikePhotoLicense(
            name = "CC BY-SA 4.0",
            url = "https://creativecommons.org/licenses/by-sa/4.0/",
            sourceUrl = "https://commons.wikimedia.org/wiki/File:Falls.jpg",
            fileSha1 = "abc123"
        )
    )
    private val own = HikePhoto(id = "own", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
    private val hikeRepository = FakeHikeRepository(listOf(sampleHike(listOf(copy, own))))
    private val refetch = FakeCommonsPhotoRefetchRepository { photo ->
        hikeRepository.putPhotoBytesForTest(photo.id, SAMPLE_JPEG_BYTES)
    }

    @Test
    fun repeatedTapsDownloadOnceAndTheLandedPictureReloadsThePage() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()
        assertThat(viewModel.loadPageContent(copy))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_DOWNLOADED))
        refetch.defaultOutcome = CommonsPhotoRefetchOutcome.Restored
        refetch.hold()

        viewModel.onAction(HikePhotoViewerAction.RetryDownload(copy.id))
        viewModel.onAction(HikePhotoViewerAction.RetryDownload(copy.id))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.downloadingPhotoIds).containsExactly(copy.id)

        refetch.release()
        advanceUntilIdle()

        assertThat(refetch.requestedPhotoIds).containsExactly(copy.id)
        val state = viewModel.uiState.value
        assertThat(state.downloadingPhotoIds).isEmpty()
        assertThat(state.pageReloadKeys[copy.id]).isEqualTo(1)
        assertThat(viewModel.loadPageContent(copy)).isEqualTo(PhotoPageContent.Ready(SAMPLE_JPEG_BYTES))
        assertThat(viewModel.uiState.value.shareablePhotoIds).contains(copy.id)
        // The row is the same row, with its credit: nothing was added to the hike.
        assertThat(viewModel.uiState.value.photos).containsExactly(copy, own).inOrder()
    }

    @Test
    fun aCopyCommonsCanNoLongerGiveShowsAsGone() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()
        refetch.defaultOutcome = CommonsPhotoRefetchOutcome.GoneFromCommons

        viewModel.onAction(HikePhotoViewerAction.RetryDownload(copy.id))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.pageReloadKeys[copy.id]).isEqualTo(1)
        assertThat(viewModel.uiState.value.errorMessage).isNull()
        assertThat(viewModel.loadPageContent(copy))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.GONE_FROM_COMMONS))
    }

    @Test
    fun aTemporaryFailureSaysWhyAndKeepsTryAgain() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()
        val expected = mapOf(
            CommonsRefetchHold.OFFLINE to PhotoViewerError.DOWNLOAD_OFFLINE,
            CommonsRefetchHold.DATA_SAVER to PhotoViewerError.DOWNLOAD_DATA_SAVER,
            CommonsRefetchHold.UNANSWERED to PhotoViewerError.DOWNLOAD_FAILED
        )

        for ((hold, error) in expected) {
            refetch.nextOutcomes.addLast(CommonsPhotoRefetchOutcome.NotNow(hold))
            viewModel.onAction(HikePhotoViewerAction.RetryDownload(copy.id))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.errorMessage).isEqualTo(error)
            viewModel.onAction(HikePhotoViewerAction.DismissError)
        }

        assertThat(refetch.requestedPhotoIds).hasSize(3)
        assertThat(viewModel.loadPageContent(copy))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_DOWNLOADED))
    }

    @Test
    fun theHikersOwnPhotoIsNeverAskedAboutAndALateResultForADeletedPhotoChangesNothing() = runTest {
        val viewModel = createViewModel()
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RetryDownload(own.id))
        advanceUntilIdle()
        assertThat(refetch.requestedPhotoIds).isEmpty()
        assertThat(viewModel.loadPageContent(own))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_ON_THIS_DEVICE))

        refetch.defaultOutcome = CommonsPhotoRefetchOutcome.NotNow(CommonsRefetchHold.UNANSWERED)
        refetch.hold()
        viewModel.onAction(HikePhotoViewerAction.RetryDownload(copy.id))
        advanceUntilIdle()
        viewModel.onAction(HikePhotoViewerAction.SelectPhoto(copy.id))
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()
        refetch.release()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.photos.map { it.id }).containsExactly(own.id)
        assertThat(state.errorMessage).isNull()
        assertThat(state.pageReloadKeys).isEmpty()
        assertThat(state.downloadingPhotoIds).isEmpty()
    }

    private fun createViewModel() = HikePhotoViewerViewModel(
        rawHikeId = hikeId.value,
        photoPinWords = EnglishPhotoPinWords,
        startPhotoId = copy.id,
        hikeRepository = hikeRepository,
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        commonsPhotoRefetch = refetch,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun sampleHike(photos: List<HikePhoto>): Hike = Hike(
        id = hikeId,
        title = "Thumsee Loop",
        distanceMeters = 1_200.0,
        dateEpochMillis = 1_000L,
        route = listOf(
            RouteCoordinate(47.7184, 12.8317, timestampEpochMillis = 1_000L),
            RouteCoordinate(47.7210, 12.8330, timestampEpochMillis = 5_000L)
        ),
        photos = photos
    )

    private companion object {
        val SAMPLE_JPEG_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
    }
}
