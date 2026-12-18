package app.openhikes.feature.photos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.data.CommonsPhotoRefetchRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.ui.components.PhotoPresentationFormatter
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.navigation.HikePhotoViewerRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the full-screen photograph viewer: chronological ordering, Show on Map, share
 * preparation, and confirmed deletion.
 *
 * The viewer covers the map, so it publishes no photo pins of its own. It holds the deepest map
 * claim only so Show on Map can frame the photo's spot; the pin it opens belongs to the screen it
 * closes onto (see [MapClaimCoordinator.claimBeneath] and [TrailPhotosOverlayState.openPhotoPin]).
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = HikePhotoViewerViewModel.Factory::class)
class HikePhotoViewerViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("startPhotoId") startPhotoId: String,
    private val hikeRepository: HikeRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val commonsPhotoRefetch: CommonsPhotoRefetchRepository,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val photoPinWords: PhotoPinWords
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("hikeId") rawHikeId: String,
            @Assisted("startPhotoId") startPhotoId: String
        ): HikePhotoViewerViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)

    private val routeKey = HikePhotoViewerRoute(hikeId = hikeId, startPhotoId = startPhotoId)
    private val stateFlow = MutableStateFlow(HikePhotoViewerUiState(currentPhotoId = startPhotoId))
    private var orderedPhotos: OrderedHikePhotos = OrderedHikePhotos.Empty
    private var lastTintHex: String = DEFAULT_TINT_HEX
    private var hasReceivedFirstHike = false
    private var deletingPhotoId: String? = null
    private var shareJob: Job? = null

    val uiState: StateFlow<HikePhotoViewerUiState> = stateFlow.asStateFlow()

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = VIEWER_CLAIM_DEPTH,
                selectedHikeId = hikeId
            )
        )
        viewModelScope.launch {
            hikeRepository.observeHike(hikeId).collectLatest { hike ->
                applyHikeSnapshot(hike)
            }
        }
    }

    fun onAction(action: HikePhotoViewerAction) {
        when (action) {
            is HikePhotoViewerAction.SelectPhoto -> selectPhoto(action.photoId)
            HikePhotoViewerAction.ShowOnMap -> showCurrentOnMap()
            HikePhotoViewerAction.ShareCurrent -> shareCurrentPhoto()
            HikePhotoViewerAction.RequestDelete -> requestDelete(photoId = null)
            is HikePhotoViewerAction.RequestDeletePhoto -> requestDelete(photoId = action.photoId)
            HikePhotoViewerAction.ConfirmDelete -> confirmDelete(expectedTarget = null)
            is HikePhotoViewerAction.ConfirmDeleteTarget -> confirmDelete(expectedTarget = action.target)
            else -> handleTransientAction(action)
        }
    }

    private fun handleTransientAction(action: HikePhotoViewerAction) {
        when (action) {
            HikePhotoViewerAction.DismissDelete -> stateFlow.update { it.copy(pendingDelete = null) }
            HikePhotoViewerAction.DismissError -> stateFlow.update { it.copy(errorMessage = null) }
            HikePhotoViewerAction.ConsumeCloseOntoMap -> stateFlow.update { it.copy(closesOntoMap = false) }
            HikePhotoViewerAction.ConsumeShareFile -> stateFlow.update { it.copy(pendingSharePhoto = null) }
            HikePhotoViewerAction.ShareSheetFailed -> stateFlow.update {
                it.copy(pendingSharePhoto = null, errorMessage = PhotoViewerError.SHARE_FAILED)
            }
            is HikePhotoViewerAction.RetryDownload -> retryDownload(action.photoId)
            else -> Unit
        }
    }

    suspend fun loadPageContent(photo: HikePhoto): PhotoPageContent {
        if (photo.recordsPlaceOnly) {
            return PhotoPageContent.Unavailable(PhotoUnavailableReason.PLACE_ONLY)
        }
        val exists = hikeRepository.hasPhotoFile(photo)
        return if (!exists) {
            stateFlow.update { it.copy(shareablePhotoIds = it.shareablePhotoIds - photo.id) }
            val reason = when {
                CommonsCopy.of(photo) == null -> PhotoUnavailableReason.NOT_ON_THIS_DEVICE
                photo.id in stateFlow.value.goneFromCommonsPhotoIds -> PhotoUnavailableReason.GONE_FROM_COMMONS
                else -> PhotoUnavailableReason.NOT_DOWNLOADED
            }
            PhotoPageContent.Unavailable(reason)
        } else {
            stateFlow.update { it.copy(shareablePhotoIds = it.shareablePhotoIds + photo.id) }
            val bytes = hikeRepository.readPhotoBytes(photo)
            if (bytes != null && bytes.isNotEmpty()) {
                PhotoPageContent.Ready(bytes)
            } else {
                PhotoPageContent.Unavailable(PhotoUnavailableReason.UNREADABLE)
            }
        }
    }

    override fun onCleared() {
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    private suspend fun applyHikeSnapshot(hike: Hike?) {
        if (hike == null) {
            if (hasReceivedFirstHike) {
                orderedPhotos = OrderedHikePhotos.Empty
                closeViewer(hikeTitle = stateFlow.value.hikeTitle)
            }
            return
        }
        if (hike.id == hikeId) {
            hasReceivedFirstHike = true
            val nextOrdered = withContext(defaultDispatcher) { OrderedHikePhotos.from(hike.photos) }
            if (nextOrdered.isEmpty) {
                orderedPhotos = OrderedHikePhotos.Empty
                closeViewer(hikeTitle = hike.displayTitle)
            } else {
                applyNonEmptySnapshot(hike, nextOrdered)
            }
        }
    }

    private suspend fun applyNonEmptySnapshot(hike: Hike, nextOrdered: OrderedHikePhotos) {
        val sorted = nextOrdered.photos
        val shareable = resolveShareableIds(sorted)
        lastTintHex = hike.tintHex
        val previousPhotos = orderedPhotos
        orderedPhotos = nextOrdered
        stateFlow.update { current ->
            val currentId = resolveCurrentPhotoId(
                previousPhotos = previousPhotos,
                previousCurrentId = current.currentPhotoId,
                nextPhotos = nextOrdered
            )
            current.copy(
                hikeTitle = hike.displayTitle,
                photos = sorted,
                currentPhotoId = currentId,
                shareablePhotoIds = shareable,
                pendingDelete = revalidatePendingDelete(current.pendingDelete, nextOrdered),
                shouldClose = false
            )
        }
    }

    private suspend fun resolveShareableIds(photos: List<HikePhoto>): Set<String> {
        val result = HashSet<String>(photos.size)
        for (photo in photos) {
            if (!photo.recordsPlaceOnly && hikeRepository.hasPhotoFile(photo)) {
                result.add(photo.id)
            }
        }
        return result
    }

    private fun selectPhoto(photoId: String) {
        if (photoId == deletingPhotoId && stateFlow.value.currentPhotoId != photoId) return
        if (orderedPhotos.indexOf(photoId) == null || stateFlow.value.currentPhotoId == photoId) return
        stateFlow.update { it.copy(currentPhotoId = photoId) }
    }

    /**
     * Frames the photo's spot and opens its pin on the screen the viewer closes onto: the hike, the
     * place or the recording beneath. A photo that screen leaves off the map gets a pin of its own
     * there until the screen next draws its photos. The route then closes the viewer.
     */
    private fun showCurrentOnMap() {
        val current = stateFlow.value.currentPhoto ?: return
        val coordinate = current.coordinate ?: return
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = TrailPhotosOverlayState.photoSpotBounds(coordinate)
            )
        )
        mapClaimCoordinator.handCameraBeneath(routeKey)
        mapClaimCoordinator.claimBeneath(routeKey)?.let { beneath ->
            trailPhotosOverlayState.openPhotoPin(beneath.routeKey, current.id, pinHolding(current.id))
        }
        stateFlow.update { it.copy(closesOntoMap = true) }
    }

    private fun pinHolding(photoId: String): MapPhotoPinItem? =
        PhotoMapPin.pinsFor(orderedPhotos.photos).firstOrNull { pin -> pin.contains(photoId) }
            ?.let { pin ->
                MapPhotoPinItem(
                    pin = pin,
                    tintHex = lastTintHex,
                    spokenLabel = PhotoPresentationFormatter.pinSpokenLabel(pin, photoPinWords),
                    subtitle = PhotoPresentationFormatter.pinSubtitle(pin, photoPinWords),
                    previewAccessibilityLabel = PhotoPresentationFormatter.pinPreviewLabel(pin, photoPinWords)
                )
            }

    /**
     * Copies the visible photo for the share sheet. A tap while a copy is being written, or while
     * one waits for the sheet, is ignored, so a double tap writes one copy and opens one sheet.
     */
    private fun shareCurrentPhoto() {
        val state = stateFlow.value
        val current = state.currentPhoto ?: return
        if (shareJob?.isActive == true || state.pendingSharePhoto != null) return
        val positionOneBased = state.currentIndex + 1
        shareJob = viewModelScope.launch {
            hikeRepository.prepareSharePhotoFile(
                hikeTitle = state.hikeTitle,
                positionOneBased = positionOneBased,
                photo = current
            ).fold(
                onSuccess = { prepared ->
                    stateFlow.update { currentState -> currentState.copy(pendingSharePhoto = prepared) }
                },
                onFailure = {
                    stateFlow.update { currentState ->
                        currentState.copy(errorMessage = PhotoViewerError.SHARE_FAILED)
                    }
                }
            )
        }
    }

    /**
     * Try Again on a Commons copy whose file is missing: asks Commons once, however often it is
     * tapped, and reloads the page when the picture lands or Commons says it is gone. A result for
     * a photo deleted meanwhile changes nothing.
     */
    private fun retryDownload(photoId: String) {
        val photo = orderedPhotos.photo(photoId) ?: return
        if (CommonsCopy.of(photo) == null || photoId in stateFlow.value.downloadingPhotoIds) return
        stateFlow.update { it.copy(downloadingPhotoIds = it.downloadingPhotoIds + photoId) }
        viewModelScope.launch {
            try {
                applyRefetchOutcome(photoId, commonsPhotoRefetch.refetch(photo))
            } finally {
                stateFlow.update { it.copy(downloadingPhotoIds = it.downloadingPhotoIds - photoId) }
            }
        }
    }

    private fun applyRefetchOutcome(photoId: String, outcome: CommonsPhotoRefetchOutcome) {
        when (outcome) {
            CommonsPhotoRefetchOutcome.Restored -> reloadPage(photoId, goneFromCommons = false)
            CommonsPhotoRefetchOutcome.GoneFromCommons -> reloadPage(photoId, goneFromCommons = true)
            is CommonsPhotoRefetchOutcome.NotNow -> if (orderedPhotos.indexOf(photoId) != null) {
                val error = when (outcome.hold) {
                    CommonsRefetchHold.OFFLINE -> PhotoViewerError.DOWNLOAD_OFFLINE
                    CommonsRefetchHold.DATA_SAVER -> PhotoViewerError.DOWNLOAD_DATA_SAVER
                    CommonsRefetchHold.UNANSWERED -> PhotoViewerError.DOWNLOAD_FAILED
                }
                stateFlow.update { it.copy(errorMessage = error) }
            }
            CommonsPhotoRefetchOutcome.PhotoRemoved, CommonsPhotoRefetchOutcome.NotACommonsCopy -> Unit
        }
    }

    private fun reloadPage(photoId: String, goneFromCommons: Boolean) {
        if (orderedPhotos.indexOf(photoId) == null) return
        stateFlow.update {
            it.copy(
                goneFromCommonsPhotoIds = if (goneFromCommons) {
                    it.goneFromCommonsPhotoIds + photoId
                } else {
                    it.goneFromCommonsPhotoIds - photoId
                },
                pageReloadKeys = it.pageReloadKeys + (photoId to (it.pageReloadKeys[photoId] ?: 0) + 1)
            )
        }
    }

    private fun requestDelete(photoId: String?) {
        val state = stateFlow.value
        val targetId = (photoId ?: state.currentPhoto?.id)
            ?.takeIf { !state.isDeleting && !state.shouldClose && orderedPhotos.photo(it) != null }
            ?: return
        stateFlow.update {
            it.copy(
                pendingDelete = PendingPhotoDeletion(hikeId = hikeId, photoId = targetId),
                errorMessage = null
            )
        }
    }

    private fun confirmDelete(expectedTarget: PendingPhotoDeletion?) {
        val state = stateFlow.value
        val target = state.pendingDelete
        if (target == null || (expectedTarget != null && expectedTarget != target)) return
        stateFlow.update { it.copy(pendingDelete = null) }
        val isValidTarget = !state.isDeleting &&
            !state.shouldClose &&
            target.hikeId == hikeId &&
            orderedPhotos.photo(target.photoId) != null
        if (isValidTarget) {
            startPhotoDeletion(target)
        }
    }

    private fun startPhotoDeletion(target: PendingPhotoDeletion) {
        deletingPhotoId = target.photoId
        stateFlow.update { it.copy(isDeleting = true, errorMessage = null) }
        viewModelScope.launch {
            hikeRepository.removePhoto(hikeId = target.hikeId, photoId = target.photoId).fold(
                onSuccess = { handleDeleteSucceeded(target.photoId) },
                onFailure = {
                    deletingPhotoId = null
                    stateFlow.update { currentState ->
                        currentState.copy(
                            isDeleting = false,
                            errorMessage = PhotoViewerError.DELETE_FAILED
                        )
                    }
                }
            )
        }
    }

    /**
     * Drops [deletedPhotoId] from the gallery without suspending. A repository snapshot may land at
     * any suspension point, and this local edit must never overwrite a fresher list. Removing one
     * photo keeps the rest in gallery order, so the re-sort below is a linear pass over sorted data.
     */
    private fun handleDeleteSucceeded(deletedPhotoId: String) {
        deletingPhotoId = null
        val previousPhotos = orderedPhotos
        if (previousPhotos.photo(deletedPhotoId) == null) {
            stateFlow.update { it.copy(isDeleting = false) }
            return
        }
        val remaining = previousPhotos.photos.filterNot { it.id == deletedPhotoId }
        if (remaining.isEmpty()) {
            orderedPhotos = OrderedHikePhotos.Empty
            return
        }
        val nextOrdered = OrderedHikePhotos.from(remaining)
        orderedPhotos = nextOrdered
        stateFlow.update { current ->
            val currentId = resolveCurrentPhotoId(
                previousPhotos = previousPhotos,
                previousCurrentId = current.currentPhotoId,
                nextPhotos = nextOrdered
            )
            current.copy(
                photos = nextOrdered.photos,
                currentPhotoId = currentId,
                shareablePhotoIds = current.shareablePhotoIds - deletedPhotoId,
                pendingDelete = revalidatePendingDelete(current.pendingDelete, nextOrdered),
                isDeleting = false,
                shouldClose = false
            )
        }
    }

    private fun closeViewer(hikeTitle: String) {
        deletingPhotoId = null
        mapClaimCoordinator.releaseClaim(routeKey)
        stateFlow.update {
            it.copy(
                hikeTitle = hikeTitle,
                photos = emptyList(),
                currentPhotoId = null,
                shareablePhotoIds = emptySet(),
                pendingDelete = null,
                isDeleting = false,
                shouldClose = true
            )
        }
    }

    private fun resolveCurrentPhotoId(
        previousPhotos: OrderedHikePhotos,
        previousCurrentId: String?,
        nextPhotos: OrderedHikePhotos
    ): String? = when {
        nextPhotos.isEmpty -> null
        previousCurrentId != null && nextPhotos.indexOf(previousCurrentId) != null -> previousCurrentId
        else -> {
            val prevList = previousPhotos.photos
            val previousIndex = previousCurrentId?.let { previousPhotos.indexOf(it) }
            val candidate = if (previousIndex != null) {
                ((previousIndex + 1)..prevList.lastIndex).firstNotNullOfOrNull { idx ->
                    prevList[idx].id.takeIf { nextPhotos.indexOf(it) != null }
                } ?: ((previousIndex - 1) downTo 0).firstNotNullOfOrNull { idx ->
                    prevList[idx].id.takeIf { nextPhotos.indexOf(it) != null }
                }
            } else {
                null
            }
            candidate ?: nextPhotos.photos.first().id
        }
    }

    private fun revalidatePendingDelete(
        pending: PendingPhotoDeletion?,
        photos: OrderedHikePhotos
    ): PendingPhotoDeletion? = pending?.takeIf {
        it.hikeId == hikeId && photos.photo(it.photoId) != null
    }

    private companion object {
        const val VIEWER_CLAIM_DEPTH = 3
        const val DEFAULT_TINT_HEX = "#2E7D32"
    }
}
