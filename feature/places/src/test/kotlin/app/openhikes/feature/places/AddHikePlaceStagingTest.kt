package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.photos.PhotoAssetIdentity
import app.openhikes.core.common.photos.PickedImageLocation
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Add Place's photo staging: removal, duplicates, failures and the temporary files a draft owns. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddHikePlaceStagingTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val photoFileIo = FakePhotoFileIo()
    private lateinit var stagingDir: File
    private lateinit var stagedPhotoStore: DiskStagedPlacePhotoStore
    private var pickCount = 0

    @Before
    fun setUp() {
        stagingDir = tempFolder.newFolder("staged_place_photos")
        stagedPhotoStore = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher),
            ioDispatcher = mainDispatcherRule.testDispatcher,
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            previewRenderer = { null }
        )
    }

    /** Registers [bytes] as a picked picture and returns its URI, with [assetId] as its identity. */
    private fun pick(bytes: ByteArray, assetId: String? = null): String =
        "content://media/picker/0/test/media/${++pickCount}".also { photoFileIo.registerPickedUri(it, bytes, assetId) }

    @Test
    fun editsWhileAddIsAttachingAreRefusedAndBothPhotosAreSaved() = runTest {
        val hikeId = HikeId("h-remove-while-saving")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = ridgeRepository(hikeId)
        val overlay = TrailPlacesOverlayState()
        val viewModel = createViewModel(repo, hikeId, initial, overlayState = overlay)
        advanceUntilIdle()
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET), pick(NEW_JPEG, NEW_ASSET)))
        advanceUntilIdle()
        val (first, second) = viewModel.uiState.value.stagedPhotos
        val gate = CompletableDeferred<Unit>()
        repo.photoSaveGate = gate

        viewModel.onConfirmAdd()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.isSaving).isTrue()
        assertThat(overlay.claims.value.values.single().overlay.showCenterPlacementPin).isFalse()
        viewModel.onRemoveStagedPhoto(second.id)
        viewModel.onSetStagingPhoto(true)
        viewModel.onStageLibraryPhotos(listOf(pick(TINY_JPEG, "media:99")))
        viewModel.onContinueWithoutFailedPhotos()
        viewModel.onNameChange("Windy Col", "Viewpoint")
        viewModel.onNoteChange("Exposed")
        viewModel.onSymbolChange(null)
        requireNotNull(overlay.claims.value.values.single().handler)
            .onPlacementCoordinateChanged(GeoCoordinate(47.7, 12.8))
        advanceUntilIdle()
        assertThat(viewModel.coordinate.value).isEqualTo(initial)
        assertThat(viewModel.nameDraft.value.text).isEmpty()
        assertThat(viewModel.noteDraft.value).isEmpty()
        assertThat(viewModel.uiState.value.symbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(viewModel.uiState.value.isStagingPhoto).isFalse()

        // The attachment pass started with both photos, so neither may vanish from under it.
        assertThat(viewModel.uiState.value.stagedPhotos).containsExactly(first, second).inOrder()
        assertThat(stagedPhotoStore.fileForId(second.id).exists()).isTrue()

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.addedPlaceId).isNotNull()
        assertThat(viewModel.uiState.value.photoAttachFailureCount).isEqualTo(0)
        assertThat(repo.observeHike(hikeId).first()!!.photos.map { it.assetLocalIdentifier })
            .containsExactly(KNOWN_ASSET, NEW_ASSET)
        assertThat(stagingDir.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun removingAPhotoThenLeavingBeforeItsDeleteRunsStillDeletesIt() = runTest {
        val hikeId = HikeId("h-remove-then-cancel")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val viewModel = createViewModel(ridgeRepository(hikeId), hikeId, initial)
        val store = ViewModelStore().apply { put("add", viewModel) }
        advanceUntilIdle()
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET), pick(NEW_JPEG, NEW_ASSET)))
        advanceUntilIdle()
        val removed = viewModel.uiState.value.stagedPhotos.first()

        // Cancel closes the route in the same frame, before any scheduled delete could run.
        viewModel.onRemoveStagedPhoto(removed.id)
        store.clear()
        advanceUntilIdle()

        assertThat(stagedPhotoStore.fileForId(removed.id).exists()).isFalse()
        assertThat(stagingDir.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun formStaysEditableWhilePicksAreReadAndAddWaitsForThem() = runTest {
        val hikeId = HikeId("h-reading")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val viewModel = createViewModel(ridgeRepository(hikeId), hikeId, initial)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        photoFileIo.readGate = gate

        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG), pick(NEW_JPEG)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.isStagingPhoto).isTrue()
        assertThat(viewModel.uiState.value.canConfirmAdd).isFalse()
        viewModel.onNameChange("Lookout", kindLabel = "Viewpoint")
        assertThat(viewModel.nameDraft.value.text).isEqualTo("Lookout")

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(2)
        assertThat(viewModel.uiState.value.canConfirmAdd).isTrue()
    }

    @Test
    fun repeatedPicksDeduplicateAcrossTripsAndKeepDistinctProvidersWithSameNumericId() = runTest {
        val hikeId = HikeId("h-providers")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = ridgeRepository(hikeId)
        val viewModel = createViewModel(repo, hikeId, initial)
        advanceUntilIdle()

        val alpsId = requireNotNull(
            PhotoAssetIdentity.resolve(
                PickedImageLocation("content", "app.openhikes.test.alps", listOf("photos", "7")),
                currentUserId = 0
            ) { "7" }
        )
        val lakesId = requireNotNull(
            PhotoAssetIdentity.resolve(
                PickedImageLocation("content", "app.openhikes.test.lakes", listOf("photos", "7")),
                currentUserId = 0
            ) { "7" }
        )
        assertThat(alpsId).isNotEqualTo(lakesId)

        // First trip stages Alps #7 and a duplicate of Alps #7; duplicate temp file is deleted immediately.
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, alpsId), pick(KNOWN_JPEG, alpsId)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(1)
        assertThat(stagingDir.listFiles().orEmpty()).hasLength(1)

        // Second trip picks Alps #7 again alongside Lakes #7 (same numeric id, different provider).
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, alpsId), pick(NEW_JPEG, lakesId)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos.map { it.assetLocalIdentifier })
            .containsExactly(alpsId, lakesId)
            .inOrder()
        assertThat(stagingDir.listFiles().orEmpty()).hasLength(2)

        viewModel.onConfirmAdd()
        advanceUntilIdle()

        val savedPhotos = repo.observeHike(hikeId).first()!!.photos
        assertThat(savedPhotos.map { it.assetLocalIdentifier }).containsExactly(alpsId, lakesId)
        assertThat(stagingDir.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun storageAndSizeFailuresKeepGoodItemsPlaceTextAndPin() = runTest {
        val hikeId = HikeId("h-failures")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val panned = GeoCoordinate(47.7255, 12.8399)
        val photoController = PhotoCaptureController()
        val overlayState = TrailPlacesOverlayState()
        val tightStore = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher),
            ioDispatcher = mainDispatcherRule.testDispatcher,
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            maxImageBytes = 16,
            previewRenderer = { null }
        )
        photoFileIo.maxImageBytes = 16
        val viewModel = createViewModel(
            repo = ridgeRepository(hikeId),
            hikeId = hikeId,
            initial = initial,
            photoController = photoController,
            overlayState = overlayState,
            store = tightStore
        )
        advanceUntilIdle()

        viewModel.onNameChange("Windy Ridge", kindLabel = "Viewpoint")
        viewModel.onNoteChange("Shelter behind the cairn")
        requireNotNull(overlayState.claims.value.values.single().handler).onPlacementCoordinateChanged(panned)

        // Stage one good library photo alongside one oversized pick.
        val oversized = ByteArray(32) { 0x55 }
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET), pick(oversized, NEW_ASSET)))
        advanceUntilIdle()

        assertThat(photoController.alert.value).isEqualTo(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(1)
        assertThat(viewModel.nameDraft.value.text).isEqualTo("Windy Ridge")
        assertThat(viewModel.noteDraft.value).isEqualTo("Shelter behind the cairn")
        assertThat(viewModel.coordinate.value).isEqualTo(panned)
        assertThat(stagingDir.listFiles().orEmpty()).hasLength(1)

        // Oversized camera capture surfaces CAMERA_SAVE_FAILED without losing the good pick or form state.
        photoController.dismissAlert()
        viewModel.onStageCameraPhoto(oversized, capturedAtEpochMillis = 20_000L)
        advanceUntilIdle()

        assertThat(photoController.alert.value).isEqualTo(PhotoCaptureAlert.CAMERA_SAVE_FAILED)
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(1)
        assertThat(viewModel.nameDraft.value.text).isEqualTo("Windy Ridge")
        assertThat(viewModel.noteDraft.value).isEqualTo("Shelter behind the cairn")
        assertThat(viewModel.coordinate.value).isEqualTo(panned)
        assertThat(stagingDir.listFiles().orEmpty()).hasLength(1)
    }

    @Test
    fun removingAbandoningCommittingAndLaterLaunchSweepReleaseOnlyTheRightTempFiles() = runTest {
        val hikeId = HikeId("h-cleanup")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = ridgeRepository(hikeId)
        val firstViewModel = createViewModel(repo, hikeId, initial)
        val secondViewModel = createViewModel(repo, hikeId, initial)
        val firstStore = ViewModelStore().apply { put("first", firstViewModel) }
        val secondStore = ViewModelStore().apply { put("second", secondViewModel) }
        advanceUntilIdle()

        firstViewModel.onStageCameraPhoto(KNOWN_JPEG, capturedAtEpochMillis = 10_000L)
        firstViewModel.onStageLibraryPhotos(listOf(pick(NEW_JPEG, NEW_ASSET)))
        secondViewModel.onStageLibraryPhotos(listOf(pick(TINY_JPEG, "media:99")))
        advanceUntilIdle()

        val firstIds = firstViewModel.uiState.value.stagedPhotos.map { it.id }
        val secondId = secondViewModel.uiState.value.stagedPhotos.single().id
        assertThat(stagingDir.listFiles().orEmpty()).hasLength(3)

        // Removing one item deletes only that file.
        firstViewModel.onRemoveStagedPhoto(firstIds.first())
        advanceUntilIdle()
        assertThat(stagedPhotoStore.fileForId(firstIds.first()).exists()).isFalse()
        assertThat(stagedPhotoStore.fileForId(firstIds.last()).exists()).isTrue()
        assertThat(stagedPhotoStore.fileForId(secondId).exists()).isTrue()

        // Abandoning the first draft releases only its remaining file, leaving the second draft intact.
        firstStore.clear()
        advanceUntilIdle()
        assertThat(stagedPhotoStore.fileForId(firstIds.last()).exists()).isFalse()
        assertThat(stagedPhotoStore.fileForId(secondId).exists()).isTrue()

        // A dead-process leftover is swept on launch without touching the active second draft.
        val deadProcessFile = File(stagingDir, "staged-from-dead-process.img").apply { writeBytes(TINY_JPEG) }
        assertThat(stagedPhotoStore.sweepAbandoned()).isEqualTo(1)
        assertThat(deadProcessFile.exists()).isFalse()
        assertThat(stagedPhotoStore.fileForId(secondId).exists()).isTrue()

        // Partial commit failure keeps the failed file; Continue Without releases it.
        repo.nextPhotoSaveFailure = IOException("Disk full")
        secondViewModel.onConfirmAdd()
        advanceUntilIdle()
        assertThat(stagedPhotoStore.fileForId(secondId).exists()).isTrue()

        secondViewModel.onContinueWithoutFailedPhotos()
        advanceUntilIdle()
        assertThat(stagedPhotoStore.fileForId(secondId).exists()).isFalse()
        assertThat(stagingDir.listFiles().orEmpty()).isEmpty()
        secondStore.clear()
    }

    private fun ridgeRepository(hikeId: HikeId) = FakeHikeRepository(
        listOf(
            Hike(
                id = hikeId,
                title = "Ridge Loop",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
            )
        )
    )

    private fun createViewModel(
        repo: FakeHikeRepository,
        hikeId: HikeId,
        initial: GeoCoordinate,
        photoController: PhotoCaptureController = PhotoCaptureController(),
        overlayState: TrailPlacesOverlayState = TrailPlacesOverlayState(),
        store: DiskStagedPlacePhotoStore = stagedPhotoStore
    ) = AddHikePlaceViewModel(
        rawHikeId = hikeId.value,
        initialLatitude = initial.latitude,
        initialLongitude = initial.longitude,
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
        trailPlacesOverlayState = overlayState,
        photoCaptureController = photoController,
        stagedPlacePhotoStore = store,
        savedState = SavedStateHandle()
    )

    private companion object {
        val TINY_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val KNOWN_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x07)
        val NEW_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x08)
        const val KNOWN_ASSET = "media:7"
        const val NEW_ASSET = "media:8"
    }
}
