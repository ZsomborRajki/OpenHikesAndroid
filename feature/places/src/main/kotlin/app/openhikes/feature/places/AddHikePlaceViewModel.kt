package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.BoundedText
import app.openhikes.core.common.TextBound
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.StagedPhotoFile
import app.openhikes.core.data.StagedPlacePhotoStore
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.navigation.AddHikePlaceRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the Add Place form holds.
 *
 * @property isNameTyped whether the hiker gave the place a name, settled at each edit of the field
 *   and never worked out again from the text: once the kind or the phone's language has changed, a
 *   typed name can read like the kind's word. Until they do, the place goes by its kind, which the
 *   screen puts in the name field in its own language ([withKindName]), and is stored without a
 *   name, like every other unnamed place.
 */
@Immutable
data class AddHikePlaceUiState(
    val name: String = "",
    val isNameTyped: Boolean = false,
    val symbol: TrailPlaceSymbol? = TrailPlaceSymbol.VIEWPOINT,
    val note: String = "",
    val stagedPhotos: List<StagedPlacePhoto> = emptyList(),
    val isStagingPhoto: Boolean = false,
    val isSaving: Boolean = false,
    val showSaveRefusal: Boolean = false,
    val photoAttachFailureCount: Int = 0,
    val addedPlaceId: String? = null
) {
    val canConfirmAdd: Boolean
        get() = !isSaving && !isStagingPhoto

    fun displayName(unnamedFallback: String, symbolLabelProvider: (TrailPlaceSymbol) -> String): String {
        val typed = name.trim()
        return typed.ifEmpty { symbol?.let(symbolLabelProvider) ?: unnamedFallback }
    }

    /**
     * The form as the hiker reads it: named [kindLabel], its kind's word, until they type a name.
     * That word typed by hand stays as typed, or the space of "Water tower" would be taken away.
     */
    fun withKindName(kindLabel: String): AddHikePlaceUiState =
        if (isNameTyped || name.trim() == kindLabel) this else copy(name = kindLabel)
}

/**
 * ViewModel for [AddHikePlaceRoute] holding the new place draft, fixed center placement pin,
 * lightweight handles to disk-staged photos, and live coordinate tracking as the hiker pans the
 * map under the pin.
 *
 * Android may end the app's process while the camera is in front. The form then comes back from its
 * [AddHikePlaceDraft], which names every part of it that is kept.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = AddHikePlaceViewModel.Factory::class)
class AddHikePlaceViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("lat") initialLatitude: Double,
    @Assisted("lon") initialLongitude: Double,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val mapCameraTracker: MapCameraTracker,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val photoCaptureController: PhotoCaptureController,
    private val stagedPlacePhotoStore: StagedPlacePhotoStore,
    savedState: SavedStateHandle
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("hikeId") rawHikeId: String,
            @Assisted("lat") initialLatitude: Double,
            @Assisted("lon") initialLongitude: Double
        ): AddHikePlaceViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    val cameraCaptureTempStore: CameraCaptureTempStore?
        get() = photoCaptureController.tempStore
    private val initialCoordinate = GeoCoordinate(latitude = initialLatitude, longitude = initialLongitude)
    private val routeKey = AddHikePlaceRoute(
        hikeId = hikeId,
        initialLatitude = initialLatitude,
        initialLongitude = initialLongitude
    )

    /** The form as the process before left it, `null` when the hiker has just opened it. */
    private val restoredDraft = AddHikePlaceDraft.restoredFrom(savedState)
    private val placeId = restoredDraft?.placeId ?: UUID.randomUUID().toString()

    /**
     * What the hike holds for this place once an *Add* has put it there. A photo that then fails
     * leaves this form up and editable, so the next *Add* writes whatever changed since onto this
     * place rather than finishing with these older details.
     */
    private var savedPlace: TrailPoint? = null

    private val uiStateFlow = MutableStateFlow(restoredDraft?.toForm() ?: AddHikePlaceUiState())
    val uiState: StateFlow<AddHikePlaceUiState> = uiStateFlow.asStateFlow()

    private val coordinateFlow = MutableStateFlow(restoredDraft?.coordinate ?: initialCoordinate)

    /** Where the place would land. Moves with every frame of a pan, so it is kept out of [uiState]. */
    val coordinate: StateFlow<GeoCoordinate> = coordinateFlow.asStateFlow()

    private val ownedStagedIds: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    @Volatile
    private var isCleared = false

    private var isExternalPickerBusy = false
    private var isResumingDraft = false

    /** One entry for each staging under way: what the hiker is told if it leaves a photo out. */
    private val stagingUnderWay = mutableListOf<PhotoCaptureAlert>()

    @Volatile
    private var latestHikePins: List<MapPlacePin> = emptyList()

    @Volatile
    private var hasProjectedCoordinate = false

    private val openingMoveId = mapClaimCoordinator.nextCommandId()

    /**
     * Whether the map has yet to be brought back to a restored form's pin. It starts wherever the
     * launch opens it, on the hiker's own position for one, and what lies under the pin until the
     * move is over is no spot the hiker chose. A hand on the map ends the move as well.
     */
    private val isMapReturningToPin: Boolean
        get() = restoredDraft != null && mapClaimCoordinator.pendingCameraCommand.value?.id == openingMoveId

    private val placementInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onPlacementCoordinateChanged(coordinate: GeoCoordinate) {
            hasProjectedCoordinate = true
            if (!isMapReturningToPin) coordinateFlow.value = coordinate
        }
    }

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(routeKey = routeKey, depth = INITIAL_CLAIM_DEPTH, selectedHikeId = hikeId)
        )
        photoCaptureController.registerSubject(
            PhotoCaptureSubject(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                hikeId = hikeId,
                placeId = null,
                showFloatingMapButtons = false
            )
        )
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.MoveTo(
                id = openingMoveId,
                center = coordinateFlow.value,
                // The map restores how far the hiker had zoomed in by itself.
                zoom = PLACEMENT_ZOOM.takeIf { restoredDraft == null }
            )
        )
        AddHikePlaceDraft.keepIn(savedState) {
            AddHikePlaceDraft.of(
                placeId = placeId,
                form = uiStateFlow.value,
                coordinate = coordinateFlow.value,
                cutOffStaging = stagingUnderWay.firstOrNull()
            )
        }
        restoredDraft?.let(::resume)
        publishPlacementOverlay()
        observeHikePins()
        observeMapCenter()
    }

    /**
     * Takes up what the process before left of [draft]: its photos' files, which are in use again
     * before the next sweep for abandoned ones, and what *Add* had already done with them. *Add*
     * waits until that is known; the previews follow at their own pace.
     */
    private fun resume(draft: AddHikePlaceDraft) {
        ownedStagedIds.addAll(draft.photoIds)
        stagedPlacePhotoStore.reclaim(draft.photoIds)
        draft.cutOffStaging?.let(photoCaptureController::showAlert)
        isResumingDraft = true
        refreshStagingBusy()
        viewModelScope.launch {
            val held = hikeRepository.observeHike(hikeId).first()?.places?.firstOrNull { it.id == placeId }
            if (held != null) resumeAdd(held, draft.photoIds)
            isResumingDraft = false
            refreshStagingBusy()
            drawPreviews(draft.photoIds)
        }
    }

    /**
     * Goes on from an *Add* that had put the place on the hike, as [held], before the process ended,
     * so the next one writes to that place. It may have run on after the draft was saved, and deletes
     * the file of each photo it attaches: a photo of [photoIds] without one is on the hike.
     */
    private suspend fun resumeAdd(held: TrailPoint, photoIds: List<String>) {
        savedPlace = TrailPoint(
            id = held.id,
            hikeId = hikeId,
            coordinate = held.coordinate,
            name = held.name,
            symbol = held.symbol,
            note = held.note
        )
        val attachedIds = photoIds.filterNot { stagedPlacePhotoStore.hasOriginal(it) }.toSet()
        ownedStagedIds.removeAll(attachedIds)
        uiStateFlow.update { current ->
            current.copy(stagedPhotos = current.stagedPhotos.filterNot { it.id in attachedIds })
        }
    }

    /** A photo of [photoIds] that has left the form since has no file to draw. */
    private suspend fun drawPreviews(photoIds: List<String>) {
        for (id in photoIds) {
            val preview = stagedPlacePhotoStore.drawPreview(id) ?: continue
            uiStateFlow.update { current ->
                current.copy(
                    stagedPhotos = current.stagedPhotos.map { if (it.id == id) it.copy(previewBytes = preview) else it }
                )
            }
        }
    }

    override fun onCleared() {
        isCleared = true
        val toRelease = (ownedStagedIds.toList() + uiStateFlow.value.stagedPhotos.map { it.id }).distinct()
        ownedStagedIds.clear()
        stagedPlacePhotoStore.releaseInBackground(toRelease)
        trailPlacesOverlayState.clearClaim(routeKey)
        photoCaptureController.releaseSubject(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    fun onSetStagingPhoto(busy: Boolean) {
        isExternalPickerBusy = busy
        refreshStagingBusy()
    }

    fun onStageCameraPhoto(bytes: ByteArray, capturedAtEpochMillis: Long?) {
        isExternalPickerBusy = false
        launchStaging(PhotoCaptureAlert.CAMERA_SAVE_FAILED) {
            val staged = stagedPlacePhotoStore.stageCameraBytes(bytes)
            when {
                staged == null -> Unit
                isCleared -> stagedPlacePhotoStore.releaseInBackground(listOf(staged.id))
                else -> {
                    ownedStagedIds.add(staged.id)
                    uiStateFlow.update { current ->
                        current.copy(
                            stagedPhotos = current.stagedPhotos + StagedPlacePhoto(
                                id = staged.id,
                                capturedAtEpochMillis = capturedAtEpochMillis,
                                fromCamera = true,
                                previewBytes = staged.previewBytes
                            )
                        )
                    }
                }
            }
            staged != null
        }
    }

    /**
     * Runs [stage] while *Add* waits for it, then shows [failure] if it answers `false`: a photo was
     * left out.
     */
    private fun launchStaging(failure: PhotoCaptureAlert, stage: suspend () -> Boolean) {
        stagingUnderWay += failure
        refreshStagingBusy()
        viewModelScope.launch {
            val hasEveryPhoto = try {
                stage()
            } finally {
                stagingUnderWay -= failure
                refreshStagingBusy()
            }
            if (!hasEveryPhoto) photoCaptureController.showAlert(failure)
        }
    }

    fun onStageCameraCaptureFailed() {
        isExternalPickerBusy = false
        refreshStagingBusy()
        photoCaptureController.showAlert(PhotoCaptureAlert.CAMERA_SAVE_FAILED)
    }

    /**
     * Streams the picked [uriStrings] one at a time into private non-backed-up temporary storage,
     * keeping each picture's library identity and a bounded preview in UI state so aggregate RAM
     * stays bounded. A pick that cannot be read, is too large, or cannot be written is left out
     * and reported once the rest are staged; a picture already staged under the same identity,
     * picked twice or picked again, is staged once and its duplicate temporary file is deleted.
     */
    fun onStageLibraryPhotos(uriStrings: List<String>) {
        isExternalPickerBusy = false
        if (uriStrings.isEmpty()) {
            refreshStagingBusy()
            return
        }
        launchStaging(PhotoCaptureAlert.LIBRARY_IMPORT_FAILED) {
            var unreadable = 0
            for (uriString in uriStrings) {
                val staged = stagedPlacePhotoStore.stagePickedUri(uriString)
                when {
                    staged == null -> unreadable++
                    isCleared -> {
                        stagedPlacePhotoStore.releaseInBackground(listOf(staged.id))
                        break
                    }
                    else -> appendOrReleaseStagedPick(staged)
                }
            }
            unreadable == 0
        }
    }

    private fun appendOrReleaseStagedPick(staged: StagedPhotoFile) {
        var appended = false
        uiStateFlow.update { current ->
            val alreadyStaged = staged.assetLocalIdentifier != null &&
                current.stagedPhotos.any { it.assetLocalIdentifier == staged.assetLocalIdentifier }
            if (alreadyStaged) {
                appended = false
                current
            } else {
                appended = true
                current.copy(
                    stagedPhotos = current.stagedPhotos + StagedPlacePhoto(
                        id = staged.id,
                        capturedAtEpochMillis = null,
                        fromCamera = false,
                        assetLocalIdentifier = staged.assetLocalIdentifier,
                        previewBytes = staged.previewBytes
                    )
                )
            }
        }
        if (appended) {
            ownedStagedIds.add(staged.id)
        } else {
            stagedPlacePhotoStore.releaseInBackground(listOf(staged.id))
        }
    }

    /**
     * Drops [stagedId] from the draft and deletes its original through the store's application-owned
     * cleanup, so leaving the screen right after cannot strand the file. Refused while *Add* is
     * attaching photos: that pass works from the photos it started with and would read a deleted one.
     */
    fun onRemoveStagedPhoto(stagedId: String) {
        val current = uiStateFlow.value
        if (current.isSaving || current.stagedPhotos.none { it.id == stagedId }) return
        ownedStagedIds.remove(stagedId)
        uiStateFlow.update { state ->
            state.copy(stagedPhotos = state.stagedPhotos.filterNot { it.id == stagedId })
        }
        stagedPlacePhotoStore.releaseInBackground(listOf(stagedId))
    }

    private fun refreshStagingBusy() {
        val busy = isExternalPickerBusy || isResumingDraft || stagingUnderWay.isNotEmpty()
        uiStateFlow.update { current ->
            if (current.isStagingPhoto == busy) current else current.copy(isStagingPhoto = busy)
        }
    }

    /**
     * Takes what the hiker typed. As on iOS, text that only repeats [kindLabel], the kind's word on
     * the screen at that moment, is no name of its own: the place goes by its kind, and follows it.
     */
    fun onNameChange(name: String, kindLabel: String) {
        uiStateFlow.update { it.copy(name = name, isNameTyped = name.trim() != kindLabel) }
    }

    /** Changes the kind, and with it the name of a place the hiker gave none; a typed name stays. */
    fun onSymbolChange(next: TrailPlaceSymbol?) {
        uiStateFlow.update { it.copy(symbol = next) }
        publishPlacementOverlay()
    }

    fun onNoteChange(note: String) {
        uiStateFlow.update { it.copy(note = note) }
    }

    fun onConfirmAdd() {
        val current = uiStateFlow.value
        if (!current.canConfirmAdd) return
        val targetPlace = buildDraftPlace(current)
        val stagedSnapshot = current.stagedPhotos
        uiStateFlow.update { it.copy(isSaving = true, showSaveRefusal = false, photoAttachFailureCount = 0) }
        viewModelScope.launch {
            if (!persistPlace(targetPlace)) {
                uiStateFlow.update { it.copy(isSaving = false, showSaveRefusal = true) }
                return@launch
            }
            val failed = commitStagedPhotos(targetPlace, stagedSnapshot)
            if (failed.isEmpty()) {
                uiStateFlow.update {
                    it.copy(
                        isSaving = false,
                        stagedPhotos = emptyList(),
                        photoAttachFailureCount = 0,
                        addedPlaceId = targetPlace.id
                    )
                }
            } else {
                val failedIds = failed.map { it.id }.toSet()
                uiStateFlow.update { state ->
                    state.copy(
                        isSaving = false,
                        // From the form, not from [stagedSnapshot]: a preview may have come since.
                        stagedPhotos = state.stagedPhotos.filter { it.id in failedIds },
                        photoAttachFailureCount = failed.size
                    )
                }
            }
        }
    }

    /**
     * Adds [draft] to the hike the first time. Afterwards it writes the form over the saved place
     * only when the form has changed, so retrying the photos alone needs no place write.
     */
    private suspend fun persistPlace(draft: TrailPoint): Boolean {
        val saved = savedPlace
        if (saved == draft) return true
        val result = if (saved == null) {
            hikeRepository.addPlace(hikeId, draft)
        } else {
            hikeRepository.editPlace(
                hikeId = hikeId,
                placeId = saved.id,
                name = draft.name,
                symbol = draft.symbolKind,
                note = draft.note,
                coordinate = draft.coordinate.takeIf { it != saved.coordinate }
            )
        }
        // An edit that changed no row (the place was removed meanwhile) is no saved edit: the form
        // and its staged photos stay for the refusal alert rather than going to a missing place.
        val isSaved = if (saved == null) result.isSuccess else result.getOrNull() == true
        if (isSaved) savedPlace = draft
        return isSaved
    }

    fun onContinueWithoutFailedPhotos() {
        val savedId = savedPlace?.id ?: return
        val remainingIds = uiStateFlow.value.stagedPhotos.map { it.id }
        remainingIds.forEach(ownedStagedIds::remove)
        stagedPlacePhotoStore.releaseInBackground(remainingIds)
        uiStateFlow.update {
            it.copy(
                stagedPhotos = emptyList(),
                photoAttachFailureCount = 0,
                addedPlaceId = savedId
            )
        }
    }

    fun onDismissPhotoAttachError() {
        uiStateFlow.update { it.copy(photoAttachFailureCount = 0) }
    }

    private fun buildDraftPlace(current: AddHikePlaceUiState): TrailPoint {
        val storedName = if (current.isNameTyped) BoundedText.boundedOrEmpty(current.name, TextBound.TITLE) else ""
        return TrailPoint(
            id = placeId,
            hikeId = hikeId,
            coordinate = coordinateFlow.value,
            name = storedName,
            symbol = current.symbol?.rawValue,
            note = BoundedText.boundedOrEmpty(current.note, TextBound.NOTES)
        )
    }

    private suspend fun commitStagedPhotos(place: TrailPoint, staged: List<StagedPlacePhoto>): List<StagedPlacePhoto> {
        if (staged.isEmpty()) return emptyList()
        val saveToLibrary = try {
            userSettingsRepository.userSettings.first().savePhotosToLibrary
        } catch (_: IOException) {
            false
        }
        val failed = ArrayList<StagedPlacePhoto>()
        for (item in staged) {
            val bytes = stagedPlacePhotoStore.readOriginalBytes(item.id)
            if (bytes == null) {
                failed.add(item)
                continue
            }
            val result = if (item.fromCamera) {
                hikeRepository.addCameraPhoto(
                    hikeId = hikeId,
                    rawBytes = bytes,
                    capturedAtEpochMillis = item.capturedAtEpochMillis,
                    coordinate = place.coordinate,
                    placeId = place.id,
                    saveToSystemLibrary = saveToLibrary
                )
            } else {
                hikeRepository.addPickedPhoto(
                    hikeId = hikeId,
                    bytes = bytes,
                    assetLocalIdentifier = item.assetLocalIdentifier,
                    fallbackCoordinate = place.coordinate,
                    placeId = place.id
                )
            }
            if (result.isSuccess) {
                ownedStagedIds.remove(item.id)
                stagedPlacePhotoStore.releaseInBackground(listOf(item.id))
            } else {
                failed.add(item)
            }
        }
        return failed
    }

    fun onDismissSaveRefusal() {
        uiStateFlow.update { it.copy(showSaveRefusal = false) }
    }

    fun consumeAddedNavigation() {
        uiStateFlow.update { it.copy(addedPlaceId = null) }
    }

    private fun observeHikePins() {
        viewModelScope.launch {
            hikeRepository.observeHike(hikeId).collect { hike ->
                latestHikePins = hike?.places.orEmpty().map { place ->
                    MapPlacePin(
                        id = place.id,
                        coordinate = place.coordinate,
                        symbol = place.symbolKind,
                        name = place.name
                    )
                }
                publishPlacementOverlay()
            }
        }
    }

    private fun observeMapCenter() {
        viewModelScope.launch {
            mapCameraTracker.cameraState.drop(1).collect { camera ->
                if (!hasProjectedCoordinate && !isMapReturningToPin) {
                    coordinateFlow.value = camera.center
                }
            }
        }
    }

    private fun publishPlacementOverlay() {
        trailPlacesOverlayState.setClaim(
            TrailPlacesClaim(
                routeKey = routeKey,
                overlay = MapTrailPlacesOverlay(
                    pins = latestHikePins,
                    showCenterPlacementPin = true,
                    placementSymbol = uiStateFlow.value.symbol
                ),
                handler = placementInteractionHandler
            )
        )
    }

    private companion object {
        const val INITIAL_CLAIM_DEPTH = 3
        const val PLACEMENT_ZOOM = 16.0
    }
}
