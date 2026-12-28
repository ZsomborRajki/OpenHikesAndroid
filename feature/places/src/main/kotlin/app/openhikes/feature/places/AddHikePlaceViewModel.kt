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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A typed name stays typed even if a later kind or language change makes it read like the kind.
 * Until the hiker gives a name, the field shows the localized kind and the stored name is empty.
 */
@Immutable
internal data class PlaceNameDraft(val text: String = "", val isNameTyped: Boolean = false) {
    fun displayedName(kindLabel: String): String = if (isNameTyped || text.trim() == kindLabel) text else kindLabel
}

@Immutable
data class AddHikePlaceUiState(
    val symbol: TrailPlaceSymbol? = TrailPlaceSymbol.VIEWPOINT,
    val stagedPhotos: List<StagedPlacePhoto> = emptyList(),
    val isStagingPhoto: Boolean = false,
    val isSaving: Boolean = false,
    val showSaveRefusal: Boolean = false,
    val photoAttachFailureCount: Int = 0,
    val addedPlaceId: String? = null
) {
    /** Add takes one snapshot for the place and all its photos. Only a failure reopens the form. */
    val canEdit: Boolean
        get() = !isSaving && addedPlaceId == null

    val canConfirmAdd: Boolean
        get() = canEdit && !isStagingPhoto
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
    private val placeId = restoredDraft?.placeId ?: newId()

    /**
     * What the hike holds for this place once an *Add* has put it there. A photo that then fails
     * leaves this form up and editable, so the next *Add* writes whatever changed since onto this
     * place rather than finishing with these older details.
     */
    private var savedPlace: TrailPoint? = null

    private val uiStateFlow = MutableStateFlow(restoredDraft?.toForm() ?: AddHikePlaceUiState())
    val uiState: StateFlow<AddHikePlaceUiState> = uiStateFlow.asStateFlow()

    // A keystroke changes only the field and, for the name, the title above it.
    private val nameFlow = MutableStateFlow(
        restoredDraft?.let { PlaceNameDraft(it.name, it.isNameTyped) } ?: PlaceNameDraft()
    )
    internal val nameDraft: StateFlow<PlaceNameDraft> = nameFlow.asStateFlow()
    private val noteFlow = MutableStateFlow(restoredDraft?.note.orEmpty())
    internal val noteDraft: StateFlow<String> = noteFlow.asStateFlow()

    private val coordinateFlow = MutableStateFlow(restoredDraft?.coordinate ?: initialCoordinate)

    /** Where the place would land. Moves with every frame of a pan, so it is kept out of [uiState]. */
    val coordinate: StateFlow<GeoCoordinate> = coordinateFlow.asStateFlow()

    private val ownedStagedIds: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    @Volatile
    private var isCleared = false

    private var isExternalPickerBusy = false
    private var isResumingDraft = false

    /** Photos on their way into the form, whose files are being written. */
    private val photosBeingCopied = mutableListOf<StagedPlacePhoto>()

    // Only the latest snapshot can name a pick without knowing its eventual library identity.
    private var savedWithoutIdentity = restoredDraft?.picksWithoutIdentity().orEmpty()

    @Volatile
    private var latestHikePins: List<MapPlacePin> = emptyList()

    @Volatile
    private var hasProjectedCoordinate = false

    private val openingMoveId = mapClaimCoordinator.nextCommandId()
    private var hasSentOpeningMove = false

    /**
     * A failed Add restores the chosen spot. Even after the return move finishes or is cancelled,
     * a queued projection may describe another frame. Only a fresh gesture chooses a new spot.
     */
    private var gestureAtRecovery = mapCameraTracker.gestureRevision.takeIf { restoredDraft?.isPinAnchored == true }

    /**
     * Whether the map has yet to be brought to the pin, so that what lies under it is no spot the
     * hiker chose. Another screen may still own the map ([moveMapToPin]). For a restored form it
     * also starts wherever the launch opens it, on the hiker's own position for one, until the move
     * is over. A hand on the map ends the move as well.
     */
    private val isPinProtected: Boolean
        get() = mapClaimCoordinator.activeClaim.value?.routeKey != routeKey ||
            gestureAtRecovery == mapCameraTracker.gestureRevision ||
            !hasSentOpeningMove ||
            (restoredDraft != null && mapClaimCoordinator.pendingCameraCommand.value?.id == openingMoveId)

    private val placementInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onPlacementCoordinateChanged(coordinate: GeoCoordinate) {
            if (!uiStateFlow.value.canEdit) return
            hasProjectedCoordinate = true
            if (isPinProtected) return
            coordinateFlow.value = coordinate
            if (gestureAtRecovery != null) {
                gestureAtRecovery = null
                publishPlacementOverlay()
            }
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
                placeId = null
            )
        )
        moveMapToPin()
        AddHikePlaceDraft.keepIn(savedState) {
            AddHikePlaceDraft.of(
                placeId = placeId,
                form = uiStateFlow.value,
                name = nameFlow.value,
                note = noteFlow.value,
                coordinate = coordinateFlow.value,
                photosBeingCopied = photosBeingCopied,
                // Android may take the snapshot while Add is still writing the place or its photos.
                isPinAnchored = gestureAtRecovery != null || !uiStateFlow.value.canEdit
            ).also(::rememberSavedPicks)
        }
        restoredDraft?.let(::resume)
        publishPlacementOverlay()
        observeHikePins()
        observeMapCenter()
    }

    private fun rememberSavedPicks(draft: AddHikePlaceDraft) {
        val obsolete = savedWithoutIdentity - draft.photoIds.toSet()
        ownedStagedIds.removeAll(obsolete)
        stagedPlacePhotoStore.releaseInBackground(obsolete)
        savedWithoutIdentity = draft.picksWithoutIdentity()
    }

    private fun AddHikePlaceDraft.picksWithoutIdentity(): Set<String> =
        photos.filter { !it.fromCamera && it.assetLocalIdentifier == null }.mapTo(mutableSetOf()) { it.id }

    /** A saved pick can disappear under a different id. Keep proof until the snapshot is replaced. */
    private fun releaseStagedPhoto(id: String, reusedAnotherId: Boolean) {
        val keepCompletion = reusedAnotherId && !isCleared && id in savedWithoutIdentity
        if (keepCompletion) ownedStagedIds.add(id) else ownedStagedIds.remove(id)
        stagedPlacePhotoStore.releaseInBackground(listOf(id), keepCompletion = keepCompletion)
    }

    /**
     * Sends the map to the pin as soon as this form owns the map, which takes a move from no other
     * screen. A form may be drawn first under one that Back is only about to close.
     */
    private fun moveMapToPin() {
        viewModelScope.launch {
            mapClaimCoordinator.activeClaim
                .map { it?.routeKey == routeKey }
                .distinctUntilChanged()
                .collect { ownsMap ->
                    if (ownsMap && (!hasSentOpeningMove || gestureAtRecovery != null)) {
                        requestPinMove()
                    }
                }
        }
    }

    private fun requestPinMove() {
        // A shared hike may have covered the form during attachment or interrupted its return.
        // Ignore gestures on that screen and wait for the form to own the camera again.
        if (mapClaimCoordinator.activeClaim.value?.routeKey != routeKey) return
        val recovering = gestureAtRecovery != null
        if (recovering) gestureAtRecovery = mapCameraTracker.gestureRevision
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.MoveTo(
                id = if (recovering) mapClaimCoordinator.nextCommandId() else openingMoveId,
                center = coordinateFlow.value,
                zoom = PLACEMENT_ZOOM.takeIf { !recovering && restoredDraft == null }
            )
        )
        hasSentOpeningMove = true
    }

    /**
     * Takes up what the process before left of [draft]: its photos' files, which are in use again
     * before the next sweep for abandoned ones, and what *Add* had already done with them. *Add*
     * waits until that is known; the previews follow at their own pace.
     *
     * The hike says which photos an *Add* has attached, even one that ran on after the draft was
     * saved. A pick filed under another id or released as a duplicate may have only a completion
     * marker left. A missing original without either explanation was cut off while copying.
     */
    private fun resume(draft: AddHikePlaceDraft) {
        ownedStagedIds.addAll(draft.photoIds)
        stagedPlacePhotoStore.reclaim(draft.photoIds)
        isResumingDraft = true
        refreshStagingBusy()
        viewModelScope.launch {
            val hike = hikeRepository.observeHike(hikeId).first()
            savedPlace = hike?.places?.firstOrNull { it.id == placeId }?.let(::asWrittenByThisForm)
            val attached = hike?.photos.orEmpty().filter { it.placeId == placeId }
            val originals = draft.photoIds.associateWith { stagedPlacePhotoStore.restore(it) }
            val restored = draft.photos.map {
                it.copy(assetLocalIdentifier = originals[it.id]?.assetLocalIdentifier ?: it.assetLocalIdentifier)
            }
            val (done, open) = restored.partition { photo -> attached.any(photo::isStoredAs) }
            val missing = open.filter { originals[it.id] == null }
            val (completed, cutOff) = missing.partition { stagedPlacePhotoStore.wasCompleted(it.id) }
            // Android can restore this same snapshot again. Only an attachment under the staged
            // id can still be recognized without either the original or a completion marker.
            val (filed, refiled) = done.partition { photo -> attached.any { it.id == photo.id } }
            dropStagedPhotos((filed + cutOff).map { it.id })
            dropStagedPhotos((refiled + completed).map { it.id }, reusedAnotherId = true)
            restoreIdentities(restored)
            cutOff.firstOrNull()?.let { reportLeftOut(fromCamera = it.fromCamera) }
            isResumingDraft = false
            refreshStagingBusy()
            drawPreviews(draft.photoIds)
        }
    }

    /** The process may have ended before a second copy of the same pick was released. */
    private fun restoreIdentities(restored: List<AddHikePlaceDraft.Photo>) {
        val identities = restored.associate { it.id to it.assetLocalIdentifier }
        val seen = mutableSetOf<String>()
        val photos = uiStateFlow.value.stagedPhotos.map { photo ->
            identities[photo.id]?.let { photo.copy(assetLocalIdentifier = it) } ?: photo
        }
        val duplicates = photos.filter { it.assetLocalIdentifier?.let(seen::add) == false }
        uiStateFlow.update { it.copy(stagedPhotos = photos) }
        dropStagedPhotos(duplicates.map { it.id }, reusedAnotherId = true)
    }

    private fun asWrittenByThisForm(held: TrailPoint) = TrailPoint(
        id = held.id,
        hikeId = hikeId,
        coordinate = held.coordinate,
        name = held.name,
        symbol = held.symbol,
        note = held.note
    )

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
        if (!uiStateFlow.value.canEdit) return
        isExternalPickerBusy = busy
        refreshStagingBusy()
    }

    fun onStageCameraPhoto(bytes: ByteArray, capturedAtEpochMillis: Long?) {
        if (!uiStateFlow.value.canEdit) return
        isExternalPickerBusy = false
        val photo = StagedPlacePhoto(newId(), capturedAtEpochMillis = capturedAtEpochMillis, fromCamera = true)
        stage(listOf(photo)) { stagedPlacePhotoStore.stageCameraBytes(photo.id, bytes) }
    }

    /**
     * Has [copy] write the file of each of [photos], one at a time, and adds those it could write to
     * the form. *Add* waits for it, and a photo left out is reported once the rest are staged.
     */
    private fun stage(photos: List<StagedPlacePhoto>, copy: suspend (id: String) -> StagedPhotoFile?) {
        photosBeingCopied += photos
        refreshStagingBusy()
        viewModelScope.launch {
            val leftOut = photos.filter { photo ->
                val staged = copy(photo.id)
                if (staged != null) appendOrReleaseStaged(photo, staged)
                photosBeingCopied -= photo
                staged == null
            }
            refreshStagingBusy()
            leftOut.firstOrNull()?.let { reportLeftOut(fromCamera = it.fromCamera) }
        }
    }

    private fun reportLeftOut(fromCamera: Boolean) = photoCaptureController.showAlert(
        if (fromCamera) PhotoCaptureAlert.CAMERA_SAVE_FAILED else PhotoCaptureAlert.LIBRARY_IMPORT_FAILED
    )

    fun onStageCameraCaptureFailed() {
        isExternalPickerBusy = false
        refreshStagingBusy()
        reportLeftOut(fromCamera = true)
    }

    /** Nothing on the phone opened a photo picker, so the form no longer waits for a pick. */
    fun onLibraryPickerUnavailable() {
        isExternalPickerBusy = false
        refreshStagingBusy()
        reportLeftOut(fromCamera = false)
    }

    /**
     * Streams the picked [uriStrings] one at a time into private non-backed-up temporary storage,
     * keeping each picture's library identity and a bounded preview in UI state so aggregate RAM
     * stays bounded. A pick that cannot be read, is too large, or cannot be written is left out
     * and reported once the rest are staged; a picture already staged under the same identity,
     * picked twice or picked again, is staged once and its duplicate temporary file is deleted.
     */
    fun onStageLibraryPhotos(uriStrings: List<String>) {
        if (!uiStateFlow.value.canEdit) return
        isExternalPickerBusy = false
        val uris = uriStrings.associateBy { newId() }
        val photos = uris.keys.map { StagedPlacePhoto(it, capturedAtEpochMillis = null, fromCamera = false) }
        stage(photos) { id -> stagedPlacePhotoStore.stagePickedUri(id, uris.getValue(id)) }
    }

    private fun appendOrReleaseStaged(photo: StagedPlacePhoto, staged: StagedPhotoFile) {
        val alreadyStaged = staged.assetLocalIdentifier != null &&
            uiStateFlow.value.stagedPhotos.any { it.assetLocalIdentifier == staged.assetLocalIdentifier }
        if (isCleared || alreadyStaged) {
            releaseStagedPhoto(photo.id, reusedAnotherId = alreadyStaged)
            return
        }
        ownedStagedIds.add(photo.id)
        uiStateFlow.update { current ->
            current.copy(
                stagedPhotos = current.stagedPhotos + photo.copy(
                    assetLocalIdentifier = staged.assetLocalIdentifier,
                    previewBytes = staged.previewBytes
                )
            )
        }
    }

    /**
     * Drops [stagedId] from the draft and deletes its original through the store's application-owned
     * cleanup, so leaving the screen right after cannot strand the file. Refused while *Add* is
     * attaching photos: that pass works from the photos it started with and would read a deleted one.
     */
    fun onRemoveStagedPhoto(stagedId: String) {
        val current = uiStateFlow.value
        if (!current.canEdit || current.stagedPhotos.none { it.id == stagedId }) return
        dropStagedPhotos(listOf(stagedId))
    }

    private fun dropStagedPhotos(ids: List<String>, reusedAnotherId: Boolean = false) {
        if (ids.isEmpty()) return
        uiStateFlow.update { current ->
            current.copy(stagedPhotos = current.stagedPhotos.filterNot { it.id in ids })
        }
        ids.forEach { releaseStagedPhoto(it, reusedAnotherId) }
    }

    private fun refreshStagingBusy() {
        val busy = isExternalPickerBusy || isResumingDraft || photosBeingCopied.isNotEmpty()
        uiStateFlow.update { current ->
            if (current.isStagingPhoto == busy) current else current.copy(isStagingPhoto = busy)
        }
    }

    /**
     * Takes what the hiker typed. As on iOS, text that only repeats [kindLabel], the kind's word on
     * the screen at that moment, is no name of its own: the place goes by its kind, and follows it.
     */
    fun onNameChange(name: String, kindLabel: String) {
        if (!uiStateFlow.value.canEdit) return
        nameFlow.value = PlaceNameDraft(text = name, isNameTyped = name.trim() != kindLabel)
    }

    /** Changes the kind, and with it the name of a place the hiker gave none; a typed name stays. */
    fun onSymbolChange(next: TrailPlaceSymbol?) {
        if (!uiStateFlow.value.canEdit) return
        uiStateFlow.update { it.copy(symbol = next) }
        publishPlacementOverlay()
    }

    fun onNoteChange(note: String) {
        if (!uiStateFlow.value.canEdit) return
        noteFlow.value = note
    }

    fun onConfirmAdd() {
        val current = uiStateFlow.value
        if (!current.canConfirmAdd) return
        val targetPlace = buildDraftPlace(current)
        val stagedSnapshot = current.stagedPhotos
        uiStateFlow.update { it.copy(isSaving = true, showSaveRefusal = false, photoAttachFailureCount = 0) }
        publishPlacementOverlay()
        viewModelScope.launch {
            if (!persistPlace(targetPlace)) {
                uiStateFlow.update { it.copy(isSaving = false, showSaveRefusal = true) }
            } else {
                finishAttachment(targetPlace, stagedSnapshot)
            }
            if (uiStateFlow.value.canEdit) {
                // Even with the same camera, the sheet or window may have resized under the hidden pin.
                gestureAtRecovery = mapCameraTracker.gestureRevision
                requestPinMove()
                publishPlacementOverlay()
            }
        }
    }

    private suspend fun finishAttachment(targetPlace: TrailPoint, stagedSnapshot: List<StagedPlacePhoto>) {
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
        if (uiStateFlow.value.photoAttachFailureCount == 0) return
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
        val name = nameFlow.value
        val storedName = if (name.isNameTyped) BoundedText.boundedOrEmpty(name.text, TextBound.TITLE) else ""
        return TrailPoint(
            id = placeId,
            hikeId = hikeId,
            coordinate = coordinateFlow.value,
            name = storedName,
            symbol = current.symbol?.rawValue,
            note = BoundedText.boundedOrEmpty(noteFlow.value, TextBound.NOTES)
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
                    saveToSystemLibrary = saveToLibrary,
                    photoId = item.id
                )
            } else {
                hikeRepository.addPickedPhoto(
                    hikeId = hikeId,
                    bytes = bytes,
                    assetLocalIdentifier = item.assetLocalIdentifier,
                    fallbackCoordinate = place.coordinate,
                    placeId = place.id,
                    photoId = item.id
                )
            }
            if (result.isSuccess) {
                releaseStagedPhoto(item.id, reusedAnotherId = result.getOrThrow().id != item.id)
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
                // During recovery only a projected gesture can switch the anchored pin back to center.
                val needsCenter = !hasProjectedCoordinate && gestureAtRecovery == null
                if (needsCenter && !isPinProtected && uiStateFlow.value.canEdit) {
                    coordinateFlow.value = camera.center
                }
            }
        }
    }

    private fun publishPlacementOverlay() {
        val editable = uiStateFlow.value.canEdit
        val recovering = gestureAtRecovery != null
        trailPlacesOverlayState.setClaim(
            TrailPlacesClaim(
                routeKey = routeKey,
                overlay = MapTrailPlacesOverlay(
                    pins = latestHikePins,
                    showCenterPlacementPin = editable && !recovering,
                    placementCoordinate = coordinateFlow.value.takeIf { editable && recovering },
                    placementSymbol = uiStateFlow.value.symbol
                ),
                handler = placementInteractionHandler
            )
        )
    }

    private companion object {
        const val INITIAL_CLAIM_DEPTH = 3
        const val PLACEMENT_ZOOM = 16.0

        fun newId(): String = UUID.randomUUID().toString()
    }
}
