package app.openhikes.feature.photos

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeCommonsPhotoRefetchRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikePhotoViewerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun ordersChronologicallyAndTracksShareability() = runTest {
        val harness = createViewerHarness()
        advanceUntilIdle()

        val initial = harness.viewModel.uiState.value
        assertThat(initial.photos.map { it.id }).containsExactly("p1", "p2", "p3").inOrder()
        assertThat(initial.currentPhotoId).isEqualTo("p1")
        assertThat(initial.canShareCurrent).isTrue()
        assertThat(initial.canStepPrevious).isFalse()
        assertThat(initial.canStepNext).isTrue()

        harness.viewModel.onAction(HikePhotoViewerAction.StepNext)
        harness.viewModel.onAction(HikePhotoViewerAction.StepNext)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhotoId).isEqualTo("p3")
        assertThat(harness.viewModel.uiState.value.canShareCurrent).isFalse()
        assertThat(harness.viewModel.uiState.value.canStepNext).isFalse()
    }

    @Test
    fun pagesWithMapFollowReExpandsOnTapOrCalloutAndCleansUpOnClear() = runTest {
        val harness = createViewerHarness()
        val store = ViewModelStore().apply { put("viewer", harness.viewModel) }
        advanceUntilIdle()

        // Show on map selects pin, emits FitBounds, sets route highlight, and requests reveal token.
        harness.viewModel.onAction(HikePhotoViewerAction.ShowOnMap)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.isMapRevealed).isTrue()
        assertThat(harness.viewModel.uiState.value.pendingRevealMapToken).isGreaterThan(0L)
        assertThat(harness.coordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)
        assertThat(harness.highlight.highlight.value?.coordinate).isEqualTo(harness.p1.coordinate)
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p1")

        // Stepping to p2 while revealed moves camera & highlight; unanchored p3 clears them.
        harness.viewModel.onAction(HikePhotoViewerAction.StepNext)
        advanceUntilIdle()
        val moveCmd = harness.coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(moveCmd?.center).isEqualTo(harness.p2.coordinate)
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p2")

        harness.viewModel.onAction(HikePhotoViewerAction.StepNext)
        advanceUntilIdle()
        assertThat(harness.highlight.highlight.value).isNull()
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isNull()

        // Tapping photo surface or map callout re-expands full height.
        harness.viewModel.onAction(HikePhotoViewerAction.TapPhotoSurface)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.isMapRevealed).isFalse()
        val prevExpandToken = harness.viewModel.uiState.value.pendingExpandFullHeightToken
        assertThat(prevExpandToken).isGreaterThan(0L)

        harness.overlayState.claims.value.values.single().handler?.onTapPhotoCallout("p1")
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhotoId).isEqualTo("p1")
        assertThat(harness.viewModel.uiState.value.pendingExpandFullHeightToken).isGreaterThan(prevExpandToken)

        store.clear()
        assertThat(harness.overlayState.claims.value).isEmpty()
        assertThat(harness.highlight.highlight.value).isNull()
        assertThat(harness.coordinator.activeClaim.value).isNull()
    }

    private class ViewerHarness(
        val p1: HikePhoto,
        val p2: HikePhoto,
        val coordinator: MapClaimCoordinator,
        val highlight: RouteHighlightState,
        val overlayState: TrailPhotosOverlayState,
        val viewModel: HikePhotoViewerViewModel,
        val repo: FakeHikeRepository
    )

    private fun createViewerHarness(): ViewerHarness {
        val hikeId = HikeId("h1")
        val p2 = HikePhoto(
            id = "p2",
            hikeId = hikeId,
            capturedAtEpochMillis = 2_000L,
            coordinate = GeoCoordinate(47.7200, 12.8320)
        )
        val p1 = HikePhoto(
            id = "p1",
            hikeId = hikeId,
            capturedAtEpochMillis = 1_000L,
            coordinate = GeoCoordinate(47.7190, 12.8310)
        )
        val p3Unanchored = HikePhoto(
            id = "p3",
            hikeId = hikeId,
            capturedAtEpochMillis = 3_000L,
            coordinate = null
        )
        val repo = FakeHikeRepository(listOf(sampleHike(hikeId, listOf(p2, p3Unanchored, p1)))).apply {
            putPhotoBytesForTest("p1", SAMPLE_JPEG_BYTES)
            putPhotoBytesForTest("p2", SAMPLE_JPEG_BYTES)
        }
        val coordinator = MapClaimCoordinator()
        val highlight = RouteHighlightState()
        val overlayState = TrailPhotosOverlayState()
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p1",
            hikeRepository = repo,
            mapClaimCoordinator = coordinator,
            routeHighlightState = highlight,
            trailPhotosOverlayState = overlayState,
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        return ViewerHarness(p1, p2, coordinator, highlight, overlayState, viewModel, repo)
    }

    @Test
    fun confirmsDeleteAdvancesToNeighborAndClosesOnLastPhoto() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = FakeHikeRepository(listOf(sampleHike(hikeId, listOf(p1, p2)))).apply {
            putPhotoBytesForTest("p1", SAMPLE_JPEG_BYTES)
            putPhotoBytesForTest("p2", SAMPLE_JPEG_BYTES)
        }
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p1",
            hikeRepository = repo,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        advanceUntilIdle()
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        assertThat(viewModel.uiState.value.showDeleteDialog).isTrue()

        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.showDeleteDialog).isFalse()
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2")
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        assertThat(viewModel.uiState.value.shouldClose).isFalse()

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.photos).isEmpty()
        assertThat(viewModel.uiState.value.shouldClose).isTrue()
    }

    @Test
    fun classifiesUnavailableReasonsForPlaceOnlyMissingAndLicensedPhotos() = runTest {
        val hikeId = HikeId("h1")
        val placeOnly = HikePhoto(
            id = "place-only",
            hikeId = hikeId,
            capturedAtEpochMillis = 1_000L,
            isPlaceOnly = true
        )
        val missingLocal = HikePhoto(
            id = "missing-local",
            hikeId = hikeId,
            capturedAtEpochMillis = 2_000L
        )
        val missingLicensed = HikePhoto(
            id = "missing-licensed",
            hikeId = hikeId,
            capturedAtEpochMillis = 3_000L,
            importedAuthorName = "Author",
            license = HikePhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:Test.jpg"
            )
        )
        val repo = FakeHikeRepository(listOf(sampleHike(hikeId, listOf(placeOnly, missingLocal, missingLicensed))))
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "place-only",
            hikeRepository = repo,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        advanceUntilIdle()
        assertThat(viewModel.loadPageContent(placeOnly))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.PLACE_ONLY))
        assertThat(viewModel.loadPageContent(missingLocal))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_ON_THIS_DEVICE))
        assertThat(viewModel.loadPageContent(missingLicensed))
            .isEqualTo(PhotoPageContent.Unavailable(PhotoUnavailableReason.NOT_DOWNLOADED))
    }

    @Test
    fun shareActionPreparesUniqueShareFileWithReadableDisplayName() = runTest {
        val harness = createViewerHarness()
        advanceUntilIdle()

        harness.viewModel.onAction(HikePhotoViewerAction.ShareCurrent)
        advanceUntilIdle()

        val prepared = harness.viewModel.uiState.value.pendingSharePhoto
        assertThat(prepared).isNotNull()
        assertThat(prepared?.displayName).isEqualTo("Thumsee Loop-1.jpeg")
        assertThat(prepared?.file?.exists()).isTrue()

        harness.viewModel.onAction(HikePhotoViewerAction.ConsumeShareFile)
        assertThat(harness.viewModel.uiState.value.pendingSharePhoto).isNull()
        prepared?.file?.delete()
    }

    @Test
    fun aDoubleTapOnShareWritesOneCopyAndOpensOneSheet() = runTest {
        val harness = createViewerHarness()
        advanceUntilIdle()

        harness.viewModel.onAction(HikePhotoViewerAction.ShareCurrent)
        harness.viewModel.onAction(HikePhotoViewerAction.ShareCurrent)
        advanceUntilIdle()
        val prepared = checkNotNull(harness.viewModel.uiState.value.pendingSharePhoto)
        // A tap while the copy waits for the sheet is ignored too.
        harness.viewModel.onAction(HikePhotoViewerAction.ShareCurrent)
        advanceUntilIdle()

        assertThat(harness.repo.sharePhotoPreparations).isEqualTo(1)
        assertThat(harness.viewModel.uiState.value.pendingSharePhoto).isEqualTo(prepared)

        harness.viewModel.onAction(HikePhotoViewerAction.ConsumeShareFile)
        harness.viewModel.onAction(HikePhotoViewerAction.ShareCurrent)
        advanceUntilIdle()
        assertThat(harness.repo.sharePhotoPreparations).isEqualTo(2)
        prepared.file.delete()
        harness.viewModel.uiState.value.pendingSharePhoto?.file?.delete()
    }

    @Test
    fun confirmDeleteDeletesConfirmedPhotoEvenAfterLatePageSelection() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        assertThat(viewModel.uiState.value.showDeleteDialog).isTrue()
        assertThat(viewModel.uiState.value.pendingDelete).isEqualTo(PendingPhotoDeletion(hikeId, "p1"))

        viewModel.onAction(HikePhotoViewerAction.SelectPhoto("p2"))
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2")
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        assertThat(viewModel.uiState.value.showDeleteDialog).isFalse()
    }

    @Test
    fun staleConfirmDeleteTargetAndDismissDeleteDoNotDeleteAnything() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        // ConfirmDeleteTarget matching another hike or stale photo does not confirm active dialog for p2.
        viewModel.onAction(HikePhotoViewerAction.RequestDeletePhoto("p2"))
        viewModel.onAction(
            HikePhotoViewerAction.ConfirmDeleteTarget(PendingPhotoDeletion(hikeId, "p1"))
        )
        viewModel.onAction(
            HikePhotoViewerAction.ConfirmDeleteTarget(PendingPhotoDeletion(HikeId("other"), "p2"))
        )
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).isEmpty()
        assertThat(viewModel.uiState.value.pendingDelete).isEqualTo(PendingPhotoDeletion(hikeId, "p2"))

        viewModel.onAction(HikePhotoViewerAction.DismissDelete)
        assertThat(viewModel.uiState.value.pendingDelete).isNull()
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).isEmpty()
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p1", "p2").inOrder()
    }

    @Test
    fun repeatedConfirmAndUnrequestedConfirmDeleteNeverDeleteAnotherPhoto() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        // Confirm without a pending request does nothing.
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()
        assertThat(repo.removedPhotoCalls).isEmpty()

        // Repeated confirm taps consume the request once.
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2")
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
    }

    @Test
    fun repositoryUpdateRemovingConfirmedPhotoDismissesStaleDialog() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        assertThat(viewModel.uiState.value.showDeleteDialog).isTrue()

        // External repository update removes p1 before user confirms.
        repo.updateHike(sampleHike(hikeId, listOf(p2)))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showDeleteDialog).isFalse()
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")

        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).isEmpty()
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2")
    }

    @Test
    fun repositoryUpdateAddingBeforeConfirmedPhotoStillDeletesConfirmedIdentity() = runTest {
        val hikeId = HikeId("h1")
        val p0 = HikePhoto(id = "p0", hikeId = hikeId, capturedAtEpochMillis = 500L)
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        repo.updateHike(sampleHike(hikeId, listOf(p0, p1, p2)))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.showDeleteDialog).isTrue()
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p0", "p2").inOrder()
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
    }

    @Test
    fun outOfOrderPageChangeDuringInFlightDeleteDoesNotMoveBackToDeletedPhoto() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val p3 = HikePhoto(id = "p3", hikeId = hikeId, capturedAtEpochMillis = 3_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2, p3)))
        val gate = CompletableDeferred<Unit>()
        repo.removeGate = gate
        val viewModel = createViewModel(hikeId, "p1", repo)
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        runCurrent()

        // Late/out-of-order page change arrives while delete is in flight.
        viewModel.onAction(HikePhotoViewerAction.SelectPhoto("p2"))
        // Repeated request or confirm while deleting is ignored.
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)

        gate.complete(Unit)
        advanceUntilIdle()

        // Out-of-order late emission of deleted p1 is ignored.
        viewModel.onAction(HikePhotoViewerAction.SelectPhoto("p1"))
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2", "p3").inOrder()
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
    }

    @Test
    fun failedDeletePreservesSelectedImageAndAllowsRetry() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(
            id = "p1",
            hikeId = hikeId,
            capturedAtEpochMillis = 1_000L,
            coordinate = GeoCoordinate(47.7190, 12.8310)
        )
        val p2 = HikePhoto(
            id = "p2",
            hikeId = hikeId,
            capturedAtEpochMillis = 2_000L,
            coordinate = GeoCoordinate(47.7200, 12.8320)
        )
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2)))
        val gate = CompletableDeferred<Unit>()
        repo.removeGate = gate
        repo.delegate.nextPhotoRemoveFailure = IOException("Disk busy")
        val coordinator = MapClaimCoordinator()
        val highlight = RouteHighlightState()
        val overlayState = TrailPhotosOverlayState()
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p1",
            hikeRepository = repo,
            mapClaimCoordinator = coordinator,
            routeHighlightState = highlight,
            trailPhotosOverlayState = overlayState,
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.ShowOnMap)
        advanceUntilIdle()
        coordinator.consumeCameraCommand(requireNotNull(coordinator.pendingCameraCommand.value).id)

        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        runCurrent()

        // Selected image must stay on p1 while awaiting refusal/answer.
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p1")

        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.errorMessage).isEqualTo(PhotoViewerError.DELETE_FAILED)
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p1", "p2").inOrder()
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(p1.coordinate)
        assertThat(overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p1")
        assertThat(coordinator.pendingCameraCommand.value).isNull()

        // Retry succeeds and advances both gallery and map to p2.
        repo.removeGate = null
        viewModel.onAction(HikePhotoViewerAction.DismissError)
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.errorMessage).isNull()
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2")
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(p2.coordinate)
        assertThat(overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p2")
        val moveCmd = coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(moveCmd?.center).isEqualTo(p2.coordinate)
    }

    @Test
    fun deletingLocatedThenLocatedThenUnlocatedWithMapVisibleSyncsAndClearsHighlightAndPin() = runTest {
        val harness = createViewerHarness()
        advanceUntilIdle()

        // 1. Show located p1 on map.
        harness.viewModel.onAction(HikePhotoViewerAction.ShowOnMap)
        advanceUntilIdle()
        assertThat(harness.highlight.highlight.value?.coordinate).isEqualTo(harness.p1.coordinate)
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p1")
        val fitCmd = harness.coordinator.pendingCameraCommand.value as? MapCameraCommand.FitBounds
        assertThat(fitCmd).isNotNull()
        harness.coordinator.consumeCameraCommand(requireNotNull(fitCmd).id)

        // 2. Delete p1 -> advances to located p2; pin, highlight, and map camera move to p2.
        harness.viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        harness.viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.photos.map { it.id }).containsExactly("p2", "p3").inOrder()
        assertThat(harness.viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        assertThat(harness.highlight.highlight.value?.coordinate).isEqualTo(harness.p2.coordinate)
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p2")
        val moveCmd = harness.coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(moveCmd?.center).isEqualTo(harness.p2.coordinate)
        harness.coordinator.consumeCameraCommand(requireNotNull(moveCmd).id)

        // 3. Delete p2 -> advances to unlocated p3; clears pin and highlight without moving camera.
        harness.viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        harness.viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.photos.map { it.id }).containsExactly("p3")
        assertThat(harness.viewModel.uiState.value.currentPhotoId).isEqualTo("p3")
        assertThat(harness.highlight.highlight.value).isNull()
        assertThat(harness.overlayState.claims.value.values.single().overlay.pins).isEmpty()
        assertThat(harness.overlayState.claims.value.values.single().overlay.selectedPinId).isNull()
        assertThat(harness.coordinator.pendingCameraCommand.value).isNull()

        // 4. Delete unlocated p3 -> closes gallery and clears overlay/highlight/claim.
        harness.viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        harness.viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.photos).isEmpty()
        assertThat(harness.viewModel.uiState.value.shouldClose).isTrue()
        assertThat(harness.highlight.highlight.value).isNull()
        assertThat(harness.overlayState.claims.value).isEmpty()
        assertThat(harness.coordinator.activeClaim.value).isNull()
    }

    @Test
    fun deletingSharedCoordinateAndTrailingPhotoMovesMapHighlightAndPinToNeighbor() = runTest {
        val hikeId = HikeId("h1")
        val sharedSpot = GeoCoordinate(47.7190, 12.8310)
        val otherSpot = GeoCoordinate(47.7210, 12.8330)
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L, coordinate = otherSpot)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L, coordinate = sharedSpot)
        val p3 = HikePhoto(id = "p3", hikeId = hikeId, capturedAtEpochMillis = 3_000L, coordinate = sharedSpot)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2, p3)))
        val coordinator = MapClaimCoordinator()
        val highlight = RouteHighlightState()
        val overlayState = TrailPhotosOverlayState()
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p2",
            hikeRepository = repo,
            mapClaimCoordinator = coordinator,
            routeHighlightState = highlight,
            trailPhotosOverlayState = overlayState,
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.ShowOnMap)
        advanceUntilIdle()
        coordinator.consumeCameraCommand(requireNotNull(coordinator.pendingCameraCommand.value).id)

        // Delete p2 sharing sharedSpot with p3 -> pin id updates from p2 to p3 at same coordinate.
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p3")
        assertThat(overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p3")
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(sharedSpot)
        val sharedMove = coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(sharedMove?.center).isEqualTo(sharedSpot)
        coordinator.consumeCameraCommand(requireNotNull(sharedMove).id)

        // Delete trailing p3 -> moves back to p1 (neighbor) and updates highlight, pin, and camera.
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p1")
        assertThat(overlayState.claims.value.values.single().overlay.selectedPinId).isEqualTo("p1")
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(otherSpot)
        val neighborMove = coordinator.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(neighborMove?.center).isEqualTo(otherSpot)
    }

    @Test
    fun repositoryDeletingHikeDuringConfirmationClosesViewerAndClearsMapState() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(
            id = "p1",
            hikeId = hikeId,
            capturedAtEpochMillis = 1_000L,
            coordinate = GeoCoordinate(47.7190, 12.8310)
        )
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1)))
        val coordinator = MapClaimCoordinator()
        val highlight = RouteHighlightState()
        val overlayState = TrailPhotosOverlayState()
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p1",
            hikeRepository = repo,
            mapClaimCoordinator = coordinator,
            routeHighlightState = highlight,
            trailPhotosOverlayState = overlayState,
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.ShowOnMap)
        viewModel.onAction(HikePhotoViewerAction.RequestDelete)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.showDeleteDialog).isTrue()

        repo.updateHike(null)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.shouldClose).isTrue()
        assertThat(viewModel.uiState.value.showDeleteDialog).isFalse()
        assertThat(highlight.highlight.value).isNull()
        assertThat(overlayState.claims.value).isEmpty()
        assertThat(coordinator.activeClaim.value).isNull()

        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()
        assertThat(repo.removedPhotoCalls).isEmpty()
    }

    @Test
    fun successfulDeleteNeverOverwritesFresherRepositorySnapshot() = runTest {
        val hikeId = HikeId("h1")
        val p1 = HikePhoto(id = "p1", hikeId = hikeId, capturedAtEpochMillis = 1_000L)
        val p2 = HikePhoto(id = "p2", hikeId = hikeId, capturedAtEpochMillis = 2_000L)
        val p3 = HikePhoto(id = "p3", hikeId = hikeId, capturedAtEpochMillis = 3_000L)
        val repo = TestPhotoHikeRepository(sampleHike(hikeId, listOf(p1, p2))).apply {
            // The repository publishes its new snapshot (which also gained p3 from another writer)
            // before removePhoto() returns, as Room does when the transaction commits first.
            concurrentPhotosAfterRemove = listOf(p3)
            yieldAfterRemoveEmission = true
        }
        val viewModel = HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = "p1",
            hikeRepository = repo,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        advanceUntilIdle()

        viewModel.onAction(HikePhotoViewerAction.RequestDeletePhoto("p1"))
        viewModel.onAction(HikePhotoViewerAction.ConfirmDelete)
        advanceUntilIdle()

        assertThat(repo.removedPhotoCalls).containsExactly(hikeId to "p1")
        assertThat(viewModel.uiState.value.photos.map { it.id }).containsExactly("p2", "p3").inOrder()
        assertThat(viewModel.uiState.value.currentPhotoId).isEqualTo("p2")
        assertThat(viewModel.uiState.value.isDeleting).isFalse()
    }

    private fun createViewModel(hikeId: HikeId, startPhotoId: String, repo: HikeRepository): HikePhotoViewerViewModel =
        HikePhotoViewerViewModel(
            rawHikeId = hikeId.value,
            photoPinWords = EnglishPhotoPinWords,
            startPhotoId = startPhotoId,
            hikeRepository = repo,
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            commonsPhotoRefetch = FakeCommonsPhotoRefetchRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

    private class TestPhotoHikeRepository(
        initialHike: Hike,
        val delegate: FakeHikeRepository = FakeHikeRepository(listOf(initialHike))
    ) : HikeRepository by delegate {
        private val hikeStream = MutableStateFlow<Hike?>(initialHike)
        var removeGate: CompletableDeferred<Unit>? = null
        var concurrentPhotosAfterRemove: List<HikePhoto> = emptyList()
        var yieldAfterRemoveEmission = false
        val removedPhotoCalls = mutableListOf<Pair<HikeId, String>>()

        override fun observeHike(hikeId: HikeId): Flow<Hike?> =
            hikeStream.map { hike -> hike?.takeIf { it.id == hikeId } }

        fun updateHike(hike: Hike?) {
            hikeStream.value = hike
        }

        override suspend fun removePhoto(hikeId: HikeId, photoId: String): Result<Unit> {
            removedPhotoCalls += hikeId to photoId
            removeGate?.await()
            val result = delegate.removePhoto(hikeId, photoId)
            if (result.isSuccess) {
                hikeStream.value = hikeStream.value?.let { current ->
                    if (current.id == hikeId) {
                        current.copy(
                            photos = current.photos.filterNot { it.id == photoId } + concurrentPhotosAfterRemove
                        )
                    } else {
                        current
                    }
                }
                if (yieldAfterRemoveEmission) yield()
            }
            return result
        }
    }

    private fun sampleHike(hikeId: HikeId, photos: List<HikePhoto>): Hike = Hike(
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
