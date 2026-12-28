package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.data.HikeExportReadException
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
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
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.ZipInputStream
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
        val photo = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val hike = sampleDetailHike().copy(photos = listOf(photo))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", sampleJpegBytes())
        }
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
    fun aLargeGpxIsSharedOnlyAfterConfirmationAndCancelDiscardsTheCopy() = runTest {
        val hike = sampleDetailHike()
        val repo = FakeHikeRepository(listOf(hike)).apply { gpxExportsExceedImportLimits = true }
        val viewModel = createViewModel(hike, repo)
        val action = HikeShareAction.Share(HikeExportFormat.GPX)

        viewModel.uiState.test {
            awaitItem()
            viewModel.onShareAction(action)
            advanceUntilIdle()
            val warning = expectMostRecentItem()
            assertThat(warning.gpxLimitPrompt).isEqualTo(HikeGpxLimitPrompt.SHARE)
            assertThat(warning.share.ready).isNull()
            assertThat(repo.preparedShareFiles).hasSize(1)

            viewModel.onGpxLimitPromptChoice(confirmed = false)
            advanceUntilIdle()
            val canceled = expectMostRecentItem()
            assertThat(canceled.gpxLimitPrompt).isNull()
            assertThat(canceled.share.ready).isNull()
            assertThat(repo.preparedShareFiles).isEmpty()

            viewModel.onShareAction(action)
            advanceUntilIdle()
            val fullFile = repo.preparedShareFiles.single()
            viewModel.onShareAction(action)
            viewModel.onGpxLimitPromptChoice(confirmed = true)
            viewModel.onGpxLimitPromptChoice(confirmed = true)
            advanceUntilIdle()
            val confirmed = expectMostRecentItem()
            assertThat(confirmed.gpxLimitPrompt).isNull()
            assertThat(confirmed.share.ready).isSameInstanceAs(fullFile)
            assertThat(repo.preparedShareFiles).containsExactly(fullFile)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anUnreadableHikeReportsAReadFailureForBothSaveAndShare() = runTest {
        val hike = sampleDetailHike()
        val repo = FakeHikeRepository(listOf(hike))
        val viewModel = createViewModel(hike, repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            repo.nextExportFailure = HikeExportReadException()
            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.GPX))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().actionError).isEqualTo(HikeDetailError.EXPORT_UNREADABLE)
            assertThat(repo.preparedGpxSaves).isEmpty()

            viewModel.onDismissMessages()
            advanceUntilIdle()
            repo.nextShareFailure = HikeExportReadException()
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.GPX))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().actionError).isEqualTo(HikeDetailError.EXPORT_UNREADABLE)
            assertThat(repo.preparedShareFiles).isEmpty()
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
            assertThat(viewModel.saveRequest.value?.fileName).isNull()
            assertThat(errorState.exportSuccess).isFalse()
            assertThat(errorState.actionError).isEqualTo(HikeDetailError.ARCHIVE_TOO_LARGE)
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
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()

            repo.putPhotoBytesForTest("p-1", ByteArray(HikeArchiveLimits.STANDARD_MAX_PHOTO_BYTES.toInt() + 1))
            viewModel.deliverPickedDocument("content://exports/grew.zip")
            advanceUntilIdle()

            val afterSave = expectMostRecentItem()
            assertThat(afterSave.exportSuccess).isFalse()
            assertThat(afterSave.actionError).isEqualTo(HikeDetailError.ARCHIVE_TOO_LARGE)
            assertThat(repo.lastExportedArchiveUri).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun partialMissingOriginalsPromptBeforeSaveAndShareAndWriteExactPartialZipWhenConfirmed() = runTest {
        val p1 = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val p2 = HikePhoto(id = "p-2", hikeId = HikeId("h1"), capturedAtEpochMillis = 20_000L)
        val hike = sampleDetailHike().copy(photos = listOf(p1, p2))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", sampleJpegBytes())
        }
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Save prompts before opening the picker; cancelling leaves nothing written.
            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val savePromptState = expectMostRecentItem()
            val savePrompt = savePromptState.archivePhotosPrompt
            assertThat(savePrompt?.target).isEqualTo(HikeArchiveExportTarget.SAVE_TO_FILES)
            assertThat(savePrompt?.isPartial).isTrue()
            assertThat(savePrompt?.availability?.includedCount).isEqualTo(1)
            assertThat(savePrompt?.availability?.missingCount).isEqualTo(1)
            assertThat(viewModel.saveRequest.value?.fileName).isNull()

            viewModel.onArchivePromptAction(HikeArchivePromptAction.Dismiss)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().archivePhotosPrompt).isNull()
            assertThat(repo.exportHikeArchiveToUriCalls).isEqualTo(0)

            // Confirming opens the picker and writes only the available photo.
            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            viewModel.onArchivePromptAction(HikeArchivePromptAction.Confirm)
            advanceUntilIdle()
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()

            viewModel.deliverPickedDocument("content://exports/partial.zip")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().exportSuccess).isTrue()
            assertThat(zipEntryNames(repo.lastExportedArchiveUri!!.second))
                .containsExactlyElementsIn(archiveEntries(hike, 1))

            // Share prompts before writing the share file; confirming writes the exact partial ZIP.
            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val sharePrompt = expectMostRecentItem().archivePhotosPrompt
            assertThat(sharePrompt?.target).isEqualTo(HikeArchiveExportTarget.SHARE)
            assertThat(sharePrompt?.availability?.includedCount).isEqualTo(1)
            assertThat(sharePrompt?.availability?.missingCount).isEqualTo(1)
            assertThat(repo.preparedShareFiles).isEmpty()

            viewModel.onArchivePromptAction(HikeArchivePromptAction.Confirm)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().share.ready?.mimeType).isEqualTo("application/zip")
            assertThat(zipEntryNames(repo.lastSharedArchiveZipBytes!!))
                .containsExactlyElementsIn(archiveEntries(hike, 1))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun allOriginalsMissingRefusesArchiveAndOffersStandaloneGpxForSaveAndShare() = runTest {
        val p1 = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val p2 = HikePhoto(id = "p-2", hikeId = HikeId("h1"), capturedAtEpochMillis = 20_000L)
        val hike = sampleDetailHike().copy(photos = listOf(p1, p2))
        val repo = FakeHikeRepository(listOf(hike))
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val savePrompt = expectMostRecentItem().archivePhotosPrompt
            assertThat(savePrompt?.target).isEqualTo(HikeArchiveExportTarget.SAVE_TO_FILES)
            assertThat(savePrompt?.isPartial).isFalse()
            assertThat(savePrompt?.availability?.includedCount).isEqualTo(0)
            assertThat(savePrompt?.availability?.missingCount).isEqualTo(2)

            viewModel.onArchivePromptAction(HikeArchivePromptAction.Confirm)
            advanceUntilIdle()
            assertThat(viewModel.saveRequest.value?.fileName).endsWith(".gpx")
            assertThat(viewModel.saveRequest.value?.format).isEqualTo(HikeExportFormat.GPX)

            viewModel.deliverPickedDocument(null)
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val sharePrompt = expectMostRecentItem().archivePhotosPrompt
            assertThat(sharePrompt?.target).isEqualTo(HikeArchiveExportTarget.SHARE)
            assertThat(sharePrompt?.isPartial).isFalse()

            viewModel.onArchivePromptAction(HikeArchivePromptAction.Confirm)
            advanceUntilIdle()
            val afterShareConfirm = expectMostRecentItem()
            assertThat(afterShareConfirm.share.ready?.mimeType).isEqualTo("application/gpx+xml")
            assertThat(repo.lastSharedArchiveZipBytes).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun placeOnlyMarkersDoNotTriggerPartialPromptAndMarkersOnlyOffersGpx() = runTest {
        val realPhoto = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val placeMarker = HikePhoto(
            id = "m-1",
            hikeId = HikeId("h1"),
            capturedAtEpochMillis = 20_000L,
            coordinate = GeoCoordinate(47.719, 12.831),
            isPlaceOnly = true
        )
        val hike = sampleDetailHike().copy(photos = listOf(realPhoto, placeMarker))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", sampleJpegBytes())
        }
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.archivePhotosPrompt).isNull()
            assertThat(state.share.ready?.mimeType).isEqualTo("application/zip")
            assertThat(zipEntryNames(repo.lastSharedArchiveZipBytes!!))
                .containsExactlyElementsIn(archiveEntries(hike, 1))

            cancelAndIgnoreRemainingEvents()
        }

        val markersOnlyHike = sampleDetailHike().copy(photos = listOf(placeMarker))
        val markersRepo = FakeHikeRepository(listOf(markersOnlyHike))
        val markersVm = createViewModel(hike = markersOnlyHike, repo = markersRepo)
        markersVm.uiState.test {
            awaitItem()
            advanceUntilIdle()

            markersVm.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val markersState = expectMostRecentItem()
            assertThat(markersState.archivePhotosPrompt?.isPartial).isFalse()
            assertThat(markersVm.saveRequest.value).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun photoRemovedWhileFilesIsOpenRefusesWriteAndRetryWithAllAvailableExportsCompleteZip() = runTest {
        val p1 = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val p2 = HikePhoto(id = "p-2", hikeId = HikeId("h1"), capturedAtEpochMillis = 20_000L)
        val hike = sampleDetailHike().copy(photos = listOf(p1, p2))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", sampleJpegBytes())
            putPhotoBytesForTest("p-2", sampleJpegBytes())
        }
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()

            // Remove p-2 while the Files picker is open: write-time check refuses and re-prompts.
            repo.removePhotoBytesForTest("p-2")
            viewModel.deliverPickedDocument("content://exports/complete.zip")
            advanceUntilIdle()
            val afterRemoval = expectMostRecentItem()
            assertThat(afterRemoval.exportSuccess).isFalse()
            assertThat(afterRemoval.actionError).isNull()
            assertThat(afterRemoval.archivePhotosPrompt?.isPartial).isTrue()
            assertThat(afterRemoval.archivePhotosPrompt?.availability?.missingPhotoIds).containsExactly("p-2")
            assertThat(repo.lastExportedArchiveUri).isNull()

            // Dismiss, restore p-2, and retry: exports directly with both photos and no prompt.
            viewModel.onArchivePromptAction(HikeArchivePromptAction.Dismiss)
            repo.putPhotoBytesForTest("p-2", sampleJpegBytes())
            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            val retryState = expectMostRecentItem()
            assertThat(retryState.archivePhotosPrompt).isNull()
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()

            viewModel.deliverPickedDocument("content://exports/complete.zip")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().exportSuccess).isTrue()
            assertThat(zipEntryNames(repo.lastExportedArchiveUri!!.second))
                .containsExactlyElementsIn(archiveEntries(hike, 2))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun photoRowDeletedWhileFilesIsOpenAsksAgainInsteadOfSavingTheRestAsComplete() = runTest {
        val p1 = HikePhoto(id = "p-1", hikeId = HikeId("h1"), capturedAtEpochMillis = 10_000L)
        val p2 = HikePhoto(id = "p-2", hikeId = HikeId("h1"), capturedAtEpochMillis = 20_000L)
        val hike = sampleDetailHike().copy(photos = listOf(p1, p2))
        val repo = FakeHikeRepository(listOf(hike)).apply {
            putPhotoBytesForTest("p-1", sampleJpegBytes())
            putPhotoBytesForTest("p-2", sampleJpegBytes())
        }
        val viewModel = createViewModel(hike = hike, repo = repo)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onShareAction(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE))
            advanceUntilIdle()
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()

            // The row and its file go while Files is open; the set offered at preflight still counts.
            repo.removePhoto(HikeId("h1"), "p-2").getOrThrow()
            viewModel.deliverPickedDocument("content://exports/complete.zip")
            advanceUntilIdle()
            val afterRemoval = expectMostRecentItem()
            assertThat(afterRemoval.exportSuccess).isFalse()
            assertThat(afterRemoval.archivePhotosPrompt?.isPartial).isTrue()
            assertThat(afterRemoval.archivePhotosPrompt?.availability?.missingPhotoIds).containsExactly("p-2")
            assertThat(repo.lastExportedArchiveUri).isNull()

            // Keeping what is available asks for a destination again and saves the one photo left.
            viewModel.onArchivePromptAction(HikeArchivePromptAction.Confirm)
            advanceUntilIdle()
            assertThat(viewModel.saveRequest.value?.fileName).isNotNull()
            viewModel.deliverPickedDocument("content://exports/complete.zip")
            advanceUntilIdle()
            assertThat(expectMostRecentItem().exportSuccess).isTrue()
            assertThat(zipEntryNames(repo.lastExportedArchiveUri!!.second))
                .containsExactlyElementsIn(archiveEntries(hike, 1))

            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Entry names follow the archive's local-date stem, so they never depend on the host's zone. */
    private fun archiveEntries(hike: Hike, photoCount: Int): List<String> {
        val stem = HikePhotoArchiveBuilder.archiveStem(hike)
        return listOf("$stem/$stem.gpx") + (1..photoCount).map { "$stem/Photos/photo-$it.jpeg" }
    }

    private fun zipEntryNames(bytes: ByteArray): List<String> {
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                names.add(entry.name)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return names
    }

    private fun createViewModel(hike: Hike, repo: FakeHikeRepository): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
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
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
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

private fun sampleJpegBytes(): ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
