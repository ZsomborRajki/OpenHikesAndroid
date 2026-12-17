package app.openhikes.feature.places

import androidx.lifecycle.ViewModelStore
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
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddHikePlaceViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val photoFileIo = FakePhotoFileIo()
    private var pickCount = 0

    /** Registers [bytes] as a picked picture and returns its URI, with [assetId] as its identity. */
    private fun pick(bytes: ByteArray, assetId: String? = null): String =
        "content://media/picker/0/test/media/${++pickCount}".also { photoFileIo.registerPickedUri(it, bytes, assetId) }

    @Test
    fun tracksKindLabelUntilTypedUpdatesCoordinateFromMapPanAndPersistsPlace() = runTest {
        val hikeId = HikeId("h1")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val panned = GeoCoordinate(47.7212, 12.8295)
        val repo = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Thumsee Loop",
                    distanceMeters = 1_000.0,
                    dateEpochMillis = 10_000L,
                    route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
                )
            )
        )
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) }
        val overlayState = TrailPlacesOverlayState()
        val coordinator = MapClaimCoordinator()
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = coordinator,
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        val store = ViewModelStore().apply { put("add", viewModel) }
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.symbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(overlayState.claims.value.values.single().overlay.showCenterPlacementPin).isTrue()

        // Changing kind while name still matches previous kind carries name along.
        viewModel.onSymbolChange(TrailPlaceSymbol.WATER, previousKindLabel = "Viewpoint", nextKindLabel = "Water")
        assertThat(viewModel.uiState.value.name).isEqualTo("Water")
        assertThat(viewModel.uiState.value.symbol).isEqualTo(TrailPlaceSymbol.WATER)

        // Once user types a custom name, changing kind preserves it.
        viewModel.onNameChange("Cold Spring")
        viewModel.onSymbolChange(TrailPlaceSymbol.SHELTER, previousKindLabel = "Water", nextKindLabel = "Shelter")
        assertThat(viewModel.uiState.value.name).isEqualTo("Cold Spring")

        // Panning the map updates the draft coordinate live.
        cameraTracker.update(MapCameraState(center = panned, zoom = 16.0))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.coordinate).isEqualTo(panned)

        viewModel.onNoteChange("Fresh water near bench")
        viewModel.onConfirmAdd(currentKindLabel = "Shelter")
        advanceUntilIdle()

        val addedId = viewModel.uiState.value.addedPlaceId
        assertThat(addedId).isNotNull()
        val persisted = repo.observeHike(hikeId).first()!!.places.single()
        assertThat(persisted.id).isEqualTo(addedId)
        assertThat(persisted.name).isEqualTo("Cold Spring")
        assertThat(persisted.symbolKind).isEqualTo(TrailPlaceSymbol.SHELTER)
        assertThat(persisted.coordinate).isEqualTo(panned)
        assertThat(persisted.note).isEqualTo("Fresh water near bench")

        store.clear()
        assertThat(overlayState.claims.value).isEmpty()
        assertThat(coordinator.activeClaim.value).isNull()
    }

    @Test
    fun usesProjectedReticleCoordinateOverRawCameraCenterWhenSaving() = runTest {
        val hikeId = HikeId("h2")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val reticlePoint = GeoCoordinate(47.7242, 12.8351)
        val shiftedCameraCenter = GeoCoordinate(47.7000, 12.8000)
        val repo = FakeHikeRepository(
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
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.claims.value.values.single().handler)
        handler.onPlacementCoordinateChanged(reticlePoint)
        cameraTracker.update(MapCameraState(center = shiftedCameraCenter, zoom = 16.0))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.coordinate).isEqualTo(reticlePoint)
        viewModel.onNameChange("Reticle Spot")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        assertThat(repo.observeHike(hikeId).first()!!.places.single().coordinate).isEqualTo(reticlePoint)
    }

    @Test
    fun retainsFailedStagedPhotosForRetryWithoutDuplicatingPlace() = runTest {
        val hikeId = HikeId("h-staged")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = FakeHikeRepository(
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
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        val jpegA = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01)
        val jpegB = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x02)
        viewModel.onNameChange("Summit Bench")
        viewModel.onStageCameraPhoto(jpegA, capturedAtEpochMillis = 12_000L)
        viewModel.onStageLibraryPhotos(listOf(pick(jpegB)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(2)

        // First staged photo fails while the second succeeds; place is saved once and only the failed photo remains.
        repo.nextPhotoSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val afterFirstAttempt = viewModel.uiState.value
        assertThat(afterFirstAttempt.addedPlaceId).isNull()
        assertThat(afterFirstAttempt.photoAttachFailureCount).isEqualTo(1)
        assertThat(afterFirstAttempt.stagedPhotos).hasSize(1)
        assertThat(afterFirstAttempt.stagedPhotos.single().fromCamera).isTrue()
        val savedAfterFirst = repo.observeHike(hikeId).first()!!
        assertThat(savedAfterFirst.places).hasSize(1)
        assertThat(savedAfterFirst.photos).hasSize(1)

        // Retrying attaches only the remaining failed photo without creating a second place.
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val afterRetry = viewModel.uiState.value
        assertThat(afterRetry.photoAttachFailureCount).isEqualTo(0)
        assertThat(afterRetry.stagedPhotos).isEmpty()
        assertThat(afterRetry.addedPlaceId).isEqualTo(savedAfterFirst.places.single().id)
        val savedAfterRetry = repo.observeHike(hikeId).first()!!
        assertThat(savedAfterRetry.places).hasSize(1)
        assertThat(savedAfterRetry.photos).hasSize(2)
    }

    @Test
    fun addingAgainAfterPartialPhotoFailureSavesEditsMadeSinceThePlaceWasSaved() = runTest {
        val hikeId = HikeId("h-edit-after-partial")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val moved = GeoCoordinate(47.7231, 12.8274)
        val repo = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Summit Loop",
                    distanceMeters = 1_000.0,
                    dateEpochMillis = 10_000L,
                    route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
                )
            )
        )
        val overlayState = TrailPlacesOverlayState()
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        viewModel.onNameChange("Summit Bench")
        viewModel.onStageCameraPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()), 12_000L)
        repo.nextPhotoSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.photoAttachFailureCount).isEqualTo(1)
        val placeId = repo.observeHike(hikeId).first()!!.places.single().id

        // Dismissing the alert leaves the form up, and the hiker keeps editing it before adding again.
        viewModel.onDismissPhotoAttachError()
        viewModel.onNameChange("North Summit Bench")
        viewModel.onSymbolChange(TrailPlaceSymbol.WATER, previousKindLabel = "Viewpoint", nextKindLabel = "Water")
        viewModel.onNoteChange("Spring just below")
        requireNotNull(overlayState.claims.value.values.single().handler).onPlacementCoordinateChanged(moved)
        viewModel.onConfirmAdd(currentKindLabel = "Water")
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.addedPlaceId).isEqualTo(placeId)
        val saved = repo.observeHike(hikeId).first()!!
        val place = saved.places.single()
        assertThat(place.name).isEqualTo("North Summit Bench")
        assertThat(place.symbolKind).isEqualTo(TrailPlaceSymbol.WATER)
        assertThat(place.note).isEqualTo("Spring just below")
        assertThat(place.coordinate).isEqualTo(moved)
        val photo = saved.photos.single()
        assertThat(photo.placeId).isEqualTo(placeId)
        assertThat(photo.coordinate).isEqualTo(moved)
    }

    @Test
    fun refusedEditAfterPartialPhotoFailureKeepsFormAndPhotosForAnotherTry() = runTest {
        val hikeId = HikeId("h-edit-refused")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = FakeHikeRepository(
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
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        viewModel.onNameChange("Ridge Bench")
        viewModel.onStageLibraryPhotos(listOf(pick(TINY_JPEG)))
        advanceUntilIdle()
        repo.nextPhotoSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()
        viewModel.onDismissPhotoAttachError()

        // The renamed place cannot be written, so no photo is filed under the stale details.
        viewModel.onNameChange("Upper Ridge Bench")
        repo.nextPlaceSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val refused = viewModel.uiState.value
        assertThat(refused.showSaveRefusal).isTrue()
        assertThat(refused.addedPlaceId).isNull()
        assertThat(refused.name).isEqualTo("Upper Ridge Bench")
        assertThat(refused.stagedPhotos).hasSize(1)
        val afterRefusal = repo.observeHike(hikeId).first()!!
        assertThat(afterRefusal.places.single().name).isEqualTo("Ridge Bench")
        assertThat(afterRefusal.photos).isEmpty()

        viewModel.onDismissSaveRefusal()
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val saved = repo.observeHike(hikeId).first()!!
        assertThat(viewModel.uiState.value.addedPlaceId).isEqualTo(saved.places.single().id)
        assertThat(saved.places.single().name).isEqualTo("Upper Ridge Bench")
        assertThat(saved.photos.single().placeId).isEqualTo(saved.places.single().id)
    }

    @Test
    fun editOfAPlaceRemovedMeanwhileIsRefusedAndKeepsFormAndPhotos() = runTest {
        val hikeId = HikeId("h-edit-removed")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = FakeHikeRepository(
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
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        viewModel.onNameChange("Ridge Bench")
        viewModel.onStageLibraryPhotos(listOf(pick(TINY_JPEG)))
        advanceUntilIdle()
        repo.nextPhotoSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()
        viewModel.onDismissPhotoAttachError()

        // The place is removed elsewhere, so the edit changes no row and must not count as saved.
        val placeId = repo.observeHike(hikeId).first()!!.places.single().id
        repo.removePlace(hikeId, placeId).getOrThrow()
        viewModel.onNameChange("Upper Ridge Bench")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val refused = viewModel.uiState.value
        assertThat(refused.showSaveRefusal).isTrue()
        assertThat(refused.addedPlaceId).isNull()
        assertThat(refused.name).isEqualTo("Upper Ridge Bench")
        assertThat(refused.stagedPhotos).hasSize(1)
        assertThat(repo.observeHike(hikeId).first()!!.photos).isEmpty()
    }

    @Test
    fun continueWithoutFailedPhotosNavigatesAndKeepsSavedPlace() = runTest {
        val hikeId = HikeId("h-continue")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Lake Loop",
                    distanceMeters = 1_000.0,
                    dateEpochMillis = 10_000L,
                    route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
                )
            )
        )
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        viewModel.onNameChange("Lake Pier")
        viewModel.onStageCameraPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()), 15_000L)
        repo.nextPhotoSaveFailure = IOException("Disk full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.photoAttachFailureCount).isEqualTo(1)

        viewModel.onContinueWithoutFailedPhotos()
        val finalState = viewModel.uiState.value
        val persistedPlace = repo.observeHike(hikeId).first()!!.places.single()
        assertThat(finalState.addedPlaceId).isEqualTo(persistedPlace.id)
        assertThat(finalState.stagedPhotos).isEmpty()
        assertThat(finalState.photoAttachFailureCount).isEqualTo(0)
    }

    @Test
    fun failedCameraCaptureClearsBusyStateAndPreservesLibraryOptInWhenStagedPhotoSaves() = runTest {
        val hikeId = HikeId("h-opt-in")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Lake Loop",
                    distanceMeters = 1_000.0,
                    dateEpochMillis = 10_000L,
                    route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
                )
            )
        )
        val photoController = PhotoCaptureController()
        val viewModel = AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = initial.latitude,
            initialLongitude = initial.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings(savePhotosToLibrary = true)),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = initial, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = photoController,
            photoFileIo = photoFileIo
        )
        advanceUntilIdle()

        viewModel.onSetStagingPhoto(true)
        assertThat(viewModel.uiState.value.canConfirmAdd).isFalse()

        viewModel.onStageCameraCaptureFailed()
        assertThat(viewModel.uiState.value.isStagingPhoto).isFalse()
        assertThat(viewModel.uiState.value.canConfirmAdd).isTrue()
        assertThat(photoController.alert.value).isEqualTo(PhotoCaptureAlert.CAMERA_SAVE_FAILED)

        val captureTime = 1_781_530_000_000L
        val stagedPayload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        viewModel.onStageCameraPhoto(stagedPayload, captureTime)
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val savedPhoto = repo.observeHike(hikeId).first()!!.photos.single()
        assertThat(savedPhoto.capturedAtEpochMillis).isEqualTo(captureTime)
        assertThat(repo.mirroredCameraPhotoIds).containsExactly(savedPhoto.id)
    }

    @Test
    fun pickingAPhotoTheHikeHoldsRefilesItOnceAlongsideANewPickAndReportsAFailedRead() = runTest {
        val hikeId = HikeId("h-refile")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = ridgeRepository(hikeId)
        val onHike = repo.addPickedPhoto(hikeId, KNOWN_JPEG, KNOWN_ASSET, fallbackCoordinate = ELSEWHERE).getOrThrow()
        val photoController = PhotoCaptureController()
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(repo, hikeId, initial, photoController, overlayState)
        advanceUntilIdle()

        viewModel.onNameChange("Summit Bench")
        viewModel.onStageLibraryPhotos(
            listOf(pick(KNOWN_JPEG, KNOWN_ASSET), pick(NEW_JPEG, NEW_ASSET), "content://media/picker/0/test/media/gone")
        )
        advanceUntilIdle()

        // The unreadable pick is reported, the two readable ones stay staged with their identities,
        // and staging leaves the hike's own photo where it was.
        assertThat(photoController.alert.value).isEqualTo(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        assertThat(viewModel.uiState.value.isStagingPhoto).isFalse()
        assertThat(viewModel.uiState.value.stagedPhotos.map { it.assetLocalIdentifier })
            .containsExactly(KNOWN_ASSET, NEW_ASSET)
            .inOrder()
        assertThat(repo.observeHike(hikeId).first()!!.photos).containsExactly(onHike)

        // Filing the known photo fails once; the retry carries its identity and refiles it.
        repo.nextPhotoSaveFailure = IOException("Disk temporarily full")
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.photoAttachFailureCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.stagedPhotos.single().assetLocalIdentifier).isEqualTo(KNOWN_ASSET)
        viewModel.onConfirmAdd(currentKindLabel = "Viewpoint")
        advanceUntilIdle()

        val hike = repo.observeHike(hikeId).first()!!
        val place = hike.places.single()
        assertThat(viewModel.uiState.value.addedPlaceId).isEqualTo(place.id)
        assertThat(hike.photos).hasSize(2)
        val refiled = hike.photos.single { it.id == onHike.id }
        assertThat(refiled).isEqualTo(onHike.copy(placeId = place.id))
        val added = hike.photos.single { it.id != onHike.id }
        assertThat(added.assetLocalIdentifier).isEqualTo(NEW_ASSET)
        assertThat(added.placeId).isEqualTo(place.id)
        assertThat(added.coordinate).isEqualTo(place.coordinate)
        assertThat(overlayState.claims.value.values.single().overlay.pins.map { it.id }).containsExactly(place.id)
    }

    @Test
    fun aPictureStagedTwiceIsStagedOnceAndCancelingLeavesTheHikePhotoAlone() = runTest {
        val hikeId = HikeId("h-cancel")
        val initial = GeoCoordinate(47.7185, 12.8318)
        val repo = ridgeRepository(hikeId)
        val onHike = repo.addPickedPhoto(hikeId, KNOWN_JPEG, KNOWN_ASSET, fallbackCoordinate = ELSEWHERE).getOrThrow()
        val viewModel = createViewModel(repo, hikeId, initial)
        val store = ViewModelStore().apply { put("add", viewModel) }
        advanceUntilIdle()

        // The same picture twice in one pick, then once more, is staged once.
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET), pick(KNOWN_JPEG, KNOWN_ASSET)))
        advanceUntilIdle()
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(1)

        // Removing the staged pick, staging it again and canceling the form never touch the photo.
        viewModel.onRemoveStagedPhoto(viewModel.uiState.value.stagedPhotos.single().id)
        viewModel.onStageLibraryPhotos(listOf(pick(KNOWN_JPEG, KNOWN_ASSET)))
        advanceUntilIdle()
        store.clear()
        advanceUntilIdle()

        val hike = repo.observeHike(hikeId).first()!!
        assertThat(hike.places).isEmpty()
        assertThat(hike.photos).containsExactly(onHike)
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
        viewModel.onNameChange("Lookout")
        assertThat(viewModel.uiState.value.name).isEqualTo("Lookout")

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.stagedPhotos).hasSize(2)
        assertThat(viewModel.uiState.value.canConfirmAdd).isTrue()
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
        overlayState: TrailPlacesOverlayState = TrailPlacesOverlayState()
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
        photoFileIo = photoFileIo
    )

    private companion object {
        val TINY_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val KNOWN_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x07)
        val NEW_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x08)
        const val KNOWN_ASSET = "media:7"
        const val NEW_ASSET = "media:8"
        val ELSEWHERE = GeoCoordinate(47.7202, 12.8301)
    }
}
