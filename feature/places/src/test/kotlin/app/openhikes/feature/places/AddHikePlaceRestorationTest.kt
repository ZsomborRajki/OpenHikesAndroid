package app.openhikes.feature.places

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android may end the app while the camera takes a picture of a new place. *Add Place* then comes
 * back as the hiker left it, and *Add* saves one place with every photo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddHikePlaceRestorationTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val photoFileIo = FakePhotoFileIo()
    private val hikes = FakeHikeRepository(listOf(thumseeLoop(HIKE_ID)))
    private var savedState = ScreenSavedState()
    private lateinit var stagingDir: File
    private lateinit var app: App

    @Before
    fun setUp() {
        stagingDir = tempFolder.newFolder("staged_place_photos")
        app = App()
    }

    @Test
    fun everythingInTheFormComesBackAndIsAdded() = runTest {
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG, assetLocalIdentifier = "media:7")
        app.form.onNameChange("Windy Col", kindLabel = "Viewpoint")
        app.form.onSymbolChange(TrailPlaceSymbol.SHELTER)
        app.form.onNoteChange("Bench behind the hut.\nNo water ")
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        app.finishCameraMove()
        app.panTo(PANNED)
        val before = app.form.uiState.value

        endProcess()
        advanceUntilIdle()

        assertThat(app.form.uiState.value).isEqualTo(before)
        assertThat(app.form.coordinate.value).isEqualTo(PANNED)
        app.form.onConfirmAdd()
        advanceUntilIdle()

        val place = hike().places.single()
        assertThat(app.form.uiState.value.addedPlaceId).isEqualTo(place.id)
        assertThat(place.name).isEqualTo("Windy Col")
        assertThat(place.symbolKind).isEqualTo(TrailPlaceSymbol.SHELTER)
        assertThat(place.note).isEqualTo("Bench behind the hut.\nNo water")
        assertThat(place.coordinate).isEqualTo(PANNED)
        assertThat(hike().photos.map { it.placeId }).containsExactly(place.id, place.id)
        assertThat(hike().photos.map { it.assetLocalIdentifier }).containsExactly("media:7", null).inOrder()
        assertThat(hike().photos.last().capturedAtEpochMillis).isEqualTo(30_000L)
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aPictureTakenWhileTheAppWasGoneJoinsThePhotosBeforeIt() = runTest {
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        app.form.onSetStagingPhoto(true)

        endProcess()
        // The camera's answer is handed over as the form is shown, before anything else has run.
        app.form.onStageCameraPhoto(PICKED_JPEG, capturedAtEpochMillis = 40_000L)
        advanceUntilIdle()

        val form = app.form.uiState.value
        assertThat(form.stagedPhotos.map { it.capturedAtEpochMillis }).containsExactly(30_000L, 40_000L).inOrder()
        assertThat(form.stagedPhotos.all { it.previewBytes != null }).isTrue()
        assertThat(form.isStagingPhoto).isFalse()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().photos.map { it.capturedAtEpochMillis }).containsExactly(30_000L, 40_000L).inOrder()
    }

    @Test
    fun aPlaceSavedBeforeItsPhotoFailedIsFinishedAndNotAddedAgain() = runTest {
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        hikes.nextPhotoSaveFailure = IOException("Disk temporarily full")
        app.form.onConfirmAdd()
        advanceUntilIdle()
        val saved = hike().places.single()
        assertThat(hike().photos).isEmpty()
        app.form.onNoteChange("Added on the second try")

        endProcess()
        advanceUntilIdle()
        assertThat(app.form.uiState.value.addedPlaceId).isNull()
        app.finishCameraMove()
        app.camera.update(MapCameraState(center = HIKER, zoom = 15.0))
        advanceUntilIdle()
        app.panTo(HIKER)
        app.form.onConfirmAdd()
        advanceUntilIdle()

        val place = hike().places.single()
        assertThat(place.id).isEqualTo(saved.id)
        assertThat(place.coordinate).isEqualTo(saved.coordinate)
        assertThat(place.note).isEqualTo("Added on the second try")
        assertThat(hike().photos.single().placeId).isEqualTo(saved.id)
        assertThat(app.form.uiState.value.addedPlaceId).isEqualTo(saved.id)
    }

    @Test
    fun anAddThatFinishedAfterTheStateWasSavedIsNotRepeated() = runTest {
        val attaching = CompletableDeferred<Unit>()
        hikes.photoSaveGate = attaching
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        // The hiker leaves the app, which goes on for a while before Android ends it.
        savedState.save()
        attaching.complete(Unit)
        advanceUntilIdle()
        assertThat(hike().photos).hasSize(1)

        restart()
        advanceUntilIdle()

        assertThat(app.form.uiState.value.stagedPhotos).isEmpty()
        app.finishCameraMove()
        app.panTo(HIKER)
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().places.single().coordinate).isEqualTo(INITIAL)
        assertThat(hike().photos).hasSize(1)
        assertThat(app.form.uiState.value.addedPlaceId).isEqualTo(hike().places.single().id)
    }

    @Test
    fun aPhotoWhoseFileWasLeftWhenTheAppEndedIsNotAttachedTwice() = runTest {
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG)
        app = App(deletesFiles = false)
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        savedState.save()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().photos).hasSize(2)
        assertThat(stagedFiles()).hasSize(2)

        restart()
        advanceUntilIdle()

        assertThat(app.form.uiState.value.stagedPhotos).isEmpty()
        assertThat(app.photos.alert.value).isNull()
        assertThat(stagedFiles()).isEmpty()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().photos).hasSize(2)
    }

    @Test
    fun aMapThatOpensElsewhereMovesToTheRestoredPinAndNotThePinToIt() = runTest {
        app.finishCameraMove()
        app.panTo(PANNED)

        endProcess()
        advanceUntilIdle()

        val move = app.claims.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(move.center).isEqualTo(PANNED)
        assertThat(move.zoom).isNull()
        // The launch opens the map on the hiker, and it passes under the pin on its way.
        app.camera.update(MapCameraState(center = HIKER, zoom = 14.0))
        advanceUntilIdle()
        app.panTo(HIKER)
        app.camera.update(MapCameraState(center = INITIAL, zoom = 14.0))
        advanceUntilIdle()
        assertThat(app.form.coordinate.value).isEqualTo(PANNED)

        app.finishCameraMove()
        app.panTo(INITIAL)
        assertThat(app.form.coordinate.value).isEqualTo(INITIAL)
    }

    @Test
    fun aRefusedPinSurvivesRepeatedRestorationUntilTheHikerPans() = runTest {
        app.finishCameraMove()
        app.camera.onUserCameraGesture()
        app.panTo(PANNED)
        hikes.nextPlaceSaveFailure = IOException("Disk full")
        app.form.onConfirmAdd()
        advanceUntilIdle()

        repeat(2) {
            endProcess()
            advanceUntilIdle()
            app.panTo(INITIAL)
            app.finishCameraMove()
            app.camera.update(MapCameraState(center = HIKER, zoom = 15.0))
            advanceUntilIdle()
            app.panTo(HIKER)
            assertThat(app.form.coordinate.value).isEqualTo(PANNED)
            assertThat(app.placement.placementCoordinate).isEqualTo(PANNED)
        }

        app.camera.onUserCameraGesture()
        app.panTo(INITIAL)
        assertThat(app.placement.showCenterPlacementPin).isTrue()
        assertThat(app.form.coordinate.value).isEqualTo(INITIAL)
        endProcess()
        advanceUntilIdle()
        app.finishCameraMove()
        app.panTo(HIKER)
        assertThat(app.form.coordinate.value).isEqualTo(HIKER)
    }

    @Test
    fun locationTrackingAfterRefusalCannotShowACenterPinOverADifferentSpot() = runTest {
        app.finishCameraMove()
        hikes.nextPlaceSaveFailure = IOException("Disk full")
        app.form.onConfirmAdd()
        advanceUntilIdle()
        app.form.onDismissSaveRefusal()
        app.finishCameraMove()

        // My Location and the zoom buttons animate without a gesture. A panel offsets the projection.
        app.camera.update(MapCameraState(center = HIKER, zoom = 15.0))
        advanceUntilIdle()
        app.panTo(HIKER)
        app.camera.update(MapCameraState(center = HIKER, zoom = 16.0))
        advanceUntilIdle()
        app.panTo(PANNED)
        assertThat(app.placement.showCenterPlacementPin).isFalse()
        assertThat(app.placement.placementCoordinate).isEqualTo(INITIAL)
        assertThat(app.form.coordinate.value).isEqualTo(INITIAL)

        app.camera.onUserCameraGesture()
        app.panTo(HIKER)
        assertThat(app.placement.showCenterPlacementPin).isTrue()
        assertThat(app.placement.placementCoordinate).isNull()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().places.single().coordinate).isEqualTo(HIKER)
    }

    @Test
    fun attachmentFailureUnderSharedHikeRestoresThePinOnlyWhenBackReturnsToTheForm() = runTest {
        app.finishCameraMove()
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        hikes.nextPhotoSaveFailure = IOException("Disk full")
        app.form.onConfirmAdd()
        app.claims.registerClaim(MapClaim(routeKey = COVERING_SCREEN, depth = 9))
        advanceUntilIdle()
        assertThat(app.form.uiState.value.photoAttachFailureCount).isEqualTo(1)
        assertThat(app.claims.pendingCameraCommand.value).isNull()

        app.camera.onUserCameraGesture()
        app.panTo(HIKER)
        app.claims.releaseClaim(COVERING_SCREEN)
        advanceUntilIdle()
        val recovery = app.claims.pendingCameraCommand.value as? MapCameraCommand.MoveTo
        assertThat(recovery?.center).isEqualTo(INITIAL)
        app.panTo(PANNED)
        assertThat(app.form.coordinate.value).isEqualTo(INITIAL)
        assertThat(app.placement.placementCoordinate).isEqualTo(INITIAL)
    }

    @Test
    fun aFormUnderAnotherScreenMovesTheMapOnceThatScreenCloses() = runTest {
        app.finishCameraMove()
        app.panTo(PANNED)
        savedState.save()
        val restored = { restart(isCovered = true) }
        val opened = {
            savedState = ScreenSavedState()
            app = App(isCovered = true)
        }

        for ((show, pin) in listOf(restored to PANNED, opened to INITIAL)) {
            show()
            advanceUntilIdle()
            // The map is the other screen's, and goes where that one sends it.
            app.camera.update(MapCameraState(center = HIKER, zoom = 14.0))
            advanceUntilIdle()
            app.panTo(HIKER)
            assertThat(app.claims.pendingCameraCommand.value).isNull()
            assertThat(app.form.coordinate.value).isEqualTo(pin)

            app.claims.releaseClaim(COVERING_SCREEN)
            advanceUntilIdle()

            assertThat((app.claims.pendingCameraCommand.value as MapCameraCommand.MoveTo).center).isEqualTo(pin)
            app.finishCameraMove()
            app.panTo(PANNED)
            assertThat(app.form.coordinate.value).isEqualTo(PANNED)
        }
    }

    @Test
    fun aPlaceOfNoKindWhosePinWasNeverMovedComesBackSo() = runTest {
        app.form.onSymbolChange(null)

        endProcess()
        advanceUntilIdle()

        assertThat(app.form.uiState.value.symbol).isNull()
        assertThat(app.form.nameDraft.value.isNameTyped).isFalse()
        assertThat(app.form.coordinate.value).isEqualTo(INITIAL)
    }

    @Test
    fun aNoteTooLongToStoreIsSavedAtTheLengthItWouldBeStored() = runTest {
        val note = "Schön, aber steil. ".repeat(20_000)
        app.form.onNameChange("Grat ".repeat(20_000), kindLabel = "Viewpoint")
        app.form.onNoteChange(note)

        assertThat(savedState.save()).isLessThan(SAVED_STATE_BYTES)
        restart()
        advanceUntilIdle()

        assertThat(app.form.noteDraft.value).isEqualTo(BoundedText.boundedOrEmpty(note, TextBound.NOTES))
    }

    @Test
    fun aNoteThatFitsComesBackAsItWasTypedHoweverManyUnitsItsEmojiTake() = runTest {
        val note = "\uD83C\uDF32".repeat(3_000) + "\n"
        app.form.onNoteChange(note)

        endProcess()
        advanceUntilIdle()

        assertThat(app.form.noteDraft.value).isEqualTo(note)
    }

    @Test
    fun aHikeDeletedMeanwhileRefusesTheAddAndTheFormKeepsWhatItHolds() = runTest {
        app.form.onNoteChange("Behind the hut")
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        advanceUntilIdle()
        savedState.save()
        hikes.deleteHike(HIKE_ID)

        restart()
        advanceUntilIdle()
        app.form.onConfirmAdd()
        advanceUntilIdle()

        val form = app.form.uiState.value
        assertThat(form.showSaveRefusal).isTrue()
        assertThat(form.addedPlaceId).isNull()
        assertThat(app.form.noteDraft.value).isEqualTo("Behind the hut")
        assertThat(form.stagedPhotos).hasSize(1)

        app.leaveForm()
        advanceUntilIdle()
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aPhotoStillBeingCopiedWhenTheAppEndedIsReported() = runTest {
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG)
        photoFileIo.readGate = CompletableDeferred()
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()

        endProcess()
        advanceUntilIdle()

        assertThat(app.photos.alert.value).isEqualTo(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED)
        assertThat(app.form.uiState.value.stagedPhotos).isEmpty()
        assertThat(app.form.uiState.value.isStagingPhoto).isFalse()
    }

    @Test
    fun photosWhoseCopyFinishedAfterTheStateWasSavedComeBack() = runTest {
        val copying = CompletableDeferred<Unit>()
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG)
        photoFileIo.readGate = copying
        app.form.onStageCameraPhoto(CAMERA_JPEG, capturedAtEpochMillis = 30_000L)
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        // The hiker leaves the app at once, which goes on copying for a while before Android ends it.
        savedState.save()
        copying.complete(Unit)
        advanceUntilIdle()

        restart()
        advanceUntilIdle()

        val staged = app.form.uiState.value.stagedPhotos
        assertThat(staged.map { it.capturedAtEpochMillis }).containsExactly(30_000L, null).inOrder()
        assertThat(staged.map { it.fromCamera }).containsExactly(true, false).inOrder()
        assertThat(staged.all { it.previewBytes != null }).isTrue()
        assertThat(app.photos.alert.value).isNull()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().photos).hasSize(2)
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aPickCompletedAfterStateWasSavedRefilesTheExistingPhoto() = runTest {
        val existing = hikes.addPickedPhoto(HIKE_ID, PICKED_JPEG, "media:7", INITIAL, null, "existing").getOrThrow()
        val copying = CompletableDeferred<Unit>()
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG, assetLocalIdentifier = "media:7")
        photoFileIo.readGate = copying
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        savedState.save()
        copying.complete(Unit)
        advanceUntilIdle()

        restart()
        advanceUntilIdle()
        assertThat(app.form.uiState.value.stagedPhotos.single().assetLocalIdentifier).isEqualTo("media:7")
        app.form.onConfirmAdd()
        advanceUntilIdle()

        assertThat(hike().photos.single()).isEqualTo(existing.copy(placeId = hike().places.single().id))
        restart()
        advanceUntilIdle()
        assertThat(app.photos.alert.value).isNull()
        assertThat(app.form.uiState.value.stagedPhotos).isEmpty()
        savedState.save()
        advanceUntilIdle()
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aDuplicateReleasedAfterStateWasSavedDoesNotReportAnInterruptedCopy() = runTest {
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG, assetLocalIdentifier = "media:7")
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        val copying = CompletableDeferred<Unit>()
        photoFileIo.readGate = copying
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        savedState.save()
        copying.complete(Unit)
        advanceUntilIdle()
        assertThat(stagingDir.walk().filter { it.isFile && it.length() > 0 }.map { it.name }.toList())
            .containsExactly("original", "asset")

        repeat(2) {
            restart()
            advanceUntilIdle()
            assertThat(app.photos.alert.value).isNull()
            assertThat(app.form.uiState.value.stagedPhotos.single().assetLocalIdentifier).isEqualTo("media:7")
        }
        app.leaveForm()
        advanceUntilIdle()
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aRefileFinishedAfterStateWasSavedDoesNotReportAnInterruptedCopy() = runTest {
        val existing = hikes.addPickedPhoto(HIKE_ID, PICKED_JPEG, "media:7", INITIAL, null, "existing").getOrThrow()
        val copying = CompletableDeferred<Unit>()
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG, assetLocalIdentifier = "media:7")
        photoFileIo.readGate = copying
        app.form.onStageLibraryPhotos(listOf(PICKED_URI))
        advanceUntilIdle()
        savedState.save()
        copying.complete(Unit)
        advanceUntilIdle()
        app.form.onConfirmAdd()
        advanceUntilIdle()
        assertThat(hike().photos.single()).isEqualTo(existing.copy(placeId = hike().places.single().id))
        assertThat(stagingDir.walk().none { it.isFile && it.length() > 0 }).isTrue()

        repeat(2) {
            restart()
            advanceUntilIdle()
            assertThat(app.photos.alert.value).isNull()
            assertThat(app.form.uiState.value.stagedPhotos).isEmpty()
        }
        app.leaveForm()
        advanceUntilIdle()
        assertThat(stagedFiles()).isEmpty()
    }

    @Test
    fun aDuplicateCopyLeftOnDiskAfterStateWasSavedIsReleasedOnRestore() = runTest {
        app = App(deletesFiles = false)
        photoFileIo.registerPickedUri(PICKED_URI, PICKED_JPEG, assetLocalIdentifier = "media:7")
        app.form.onStageLibraryPhotos(listOf(PICKED_URI, PICKED_URI))
        savedState.save()
        advanceUntilIdle()
        assertThat(stagedFiles()).hasSize(2)

        repeat(2) {
            restart()
            advanceUntilIdle()
            assertThat(app.form.uiState.value.stagedPhotos.single().assetLocalIdentifier).isEqualTo("media:7")
            assertThat(app.photos.alert.value).isNull()
        }
        assertThat(stagingDir.walk().filter { it.isFile && it.length() > 0 }.map { it.name }.toList())
            .containsExactly("original", "asset")
        app.leaveForm()
        advanceUntilIdle()
        assertThat(stagedFiles()).isEmpty()
    }

    private fun endProcess() {
        savedState.save()
        restart()
    }

    private fun restart(isCovered: Boolean = false) {
        savedState.restart()
        app = App(isCovered = isCovered)
    }

    private suspend fun hike(): Hike = requireNotNull(hikes.observeHike(HIKE_ID).first())

    private fun stagedFiles(): List<File> = stagingDir.listFiles().orEmpty().toList()

    /**
     * One process of the app with the form open, sharing only the disk and the saved state with the
     * last. The form [isCovered] when it is drawn first under a screen that Back is about to close.
     * One that no longer [deletesFiles] ends before it gets to that.
     */
    private inner class App(isCovered: Boolean = false, deletesFiles: Boolean = true) {
        val claims = MapClaimCoordinator().apply {
            if (isCovered) registerClaim(MapClaim(routeKey = COVERING_SCREEN, depth = 9))
        }
        val camera = MapCameraTracker()
        val photos = PhotoCaptureController()
        private val overlays = TrailPlacesOverlayState()
        val placement get() = overlays.claims.value.values.single().overlay
        val form = AddHikePlaceViewModel(
            rawHikeId = HIKE_ID.value,
            initialLatitude = INITIAL.latitude,
            initialLongitude = INITIAL.longitude,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = claims,
            mapCameraTracker = camera,
            trailPlacesOverlayState = overlays,
            photoCaptureController = photos,
            stagedPlacePhotoStore = DiskStagedPlacePhotoStore(
                rootDir = stagingDir,
                photoFileIo = photoFileIo,
                cleanupScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher)
                    .apply { if (!deletesFiles) cancel() },
                ioDispatcher = mainDispatcherRule.testDispatcher,
                defaultDispatcher = mainDispatcherRule.testDispatcher,
                previewRenderer = { PREVIEW }
            ),
            savedState = savedState.handle
        )
        private val viewModels = ViewModelStore().apply { put("form", form) }

        /** What the map reports once it stands where the last camera command sent it. */
        fun finishCameraMove() = claims.consumeCameraCommand(requireNotNull(claims.pendingCameraCommand.value).id)

        /** The map lies with [coordinate] under the fixed pin. */
        fun panTo(coordinate: GeoCoordinate) =
            requireNotNull(overlays.claims.value.values.single().handler).onPlacementCoordinateChanged(coordinate)

        fun leaveForm() = viewModels.clear()
    }

    private companion object {
        val HIKE_ID = HikeId("h-restored")
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        val PANNED = GeoCoordinate(47.7212, 12.8295)
        val HIKER = GeoCoordinate(47.5571, 12.9222)
        val CAMERA_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01)
        val PICKED_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x02)
        val PREVIEW = byteArrayOf(1, 2, 3)
        const val COVERING_SCREEN = "a shared hike"
        const val PICKED_URI = "content://media/picker/0/restored/media/1"

        /** Well under the megabyte or so that Android shares among everything the app saves. */
        const val SAVED_STATE_BYTES = 64 * 1024
    }
}
