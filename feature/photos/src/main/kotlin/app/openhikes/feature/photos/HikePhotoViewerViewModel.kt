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
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsCopy
import app.openhikes.core.model.CommonsPhotoRefetchOutcome
import app.openhikes.core.model.CommonsRefetchHold
import app.openhikes.core.model.GeoCoordinate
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
import java.util.concurrent.atomic.AtomicLong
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
 * Coordinates the full-screen photograph viewer: chronological ordering, map-pin synchronization,
 * Show-on-map / re-expand transitions, share preparation, and confirmed deletion.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = HikePhotoViewerViewModel.Factory::class)
class HikePhotoViewerViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("startPhotoId") startPhotoId: String,
    private val hikeRepository: HikeRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    routeHighlightState: RouteHighlightState,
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

    /** The viewer's own pin: closing takes it off, and leaves the one the screen beneath put back. */
    private val routeHighlightState = routeHighlightState.pin()

    private val routeKey = HikePhotoViewerRoute(hikeId = hikeId, startPhotoId = startPhotoId)
    private val actionTokens = AtomicLong(0L)
    private val stateFlow = MutableStateFlow(HikePhotoViewerUiState(currentPhotoId = startPhotoId))
    private var orderedPhotos: OrderedHikePhotos = OrderedHikePhotos.Empty
    private var lastTintHex: String = DEFAULT_TINT_HEX
    private var hasReceivedFirstHike = false
    private var deletingPhotoId: String? = null
    private var syncedMapState: SyncedMapPhoto? = null
    private var shareJob: Job? = null

    val uiState: StateFlow<HikePhotoViewerUiState> = stateFlow.asStateFlow()

    private val mapHandler = object : TrailPhotosMapInteractionHandler {
        override fun onTapPhotoPin(pinId: String) {
            trailPhotosOverlayState.selectPhoto(routeKey, pinId)
        }

        override fun onTapPhotoCallout(photoId: String) {
            onOpenFromMapPin(photoId)
        }

        override fun onDismissPhotoCallout() {
            trailPhotosOverlayState.selectPhoto(routeKey, null)
        }

        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
            hikeRepository.readPhotoThumbnailBytes(photo)
    }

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
            HikePhotoViewerAction.StepPrevious -> stepBy(-1)
            HikePhotoViewerAction.StepNext -> stepBy(1)
            HikePhotoViewerAction.ShowOnMap -> showCurrentOnMap()
            HikePhotoViewerAction.TapPhotoSurface -> handlePhotoSurfaceTap()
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
            HikePhotoViewerAction.ConsumeRevealMap -> stateFlow.update { it.copy(pendingRevealMapToken = 0L) }
            HikePhotoViewerAction.ConsumeExpandFullHeight ->
                stateFlow.update { it.copy(pendingExpandFullHeightToken = 0L) }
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
        routeHighlightState.clear()
        trailPhotosOverlayState.clearClaim(routeKey)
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
        var resolvedCurrentId: String? = null
        stateFlow.update { current ->
            val currentId = resolveCurrentPhotoId(
                previousPhotos = previousPhotos,
                previousCurrentId = current.currentPhotoId,
                nextPhotos = nextOrdered
            )
            resolvedCurrentId = currentId
            current.copy(
                hikeTitle = hike.displayTitle,
                photos = sorted,
                currentPhotoId = currentId,
                shareablePhotoIds = shareable,
                pendingDelete = revalidatePendingDelete(current.pendingDelete, nextOrdered),
                shouldClose = false
            )
        }
        syncOverlaysAndMap(photos = sorted, currentPhotoId = resolvedCurrentId)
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
        if (stateFlow.value.isMapRevealed) {
            followPhotoOnMap(photoId)
        }
    }

    private fun stepBy(delta: Int) {
        val state = stateFlow.value
        val nextIndex = state.currentIndex + delta
        if (nextIndex in state.photos.indices) {
            selectPhoto(state.photos[nextIndex].id)
        }
    }

    private fun showCurrentOnMap() {
        val current = stateFlow.value.currentPhoto ?: return
        val coordinate = current.coordinate ?: return
        routeHighlightState.move(
            MapRouteHighlight(
                hikeId = hikeId,
                coordinate = coordinate,
                tintHex = lastTintHex
            )
        )
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = TrailPhotosOverlayState.photoSpotBounds(coordinate)
            )
        )
        trailPhotosOverlayState.selectPhoto(routeKey, current.id)
        syncedMapState = SyncedMapPhoto(current.id, coordinate, lastTintHex)
        stateFlow.update {
            it.copy(
                isMapRevealed = true,
                pendingRevealMapToken = actionTokens.incrementAndGet()
            )
        }
    }

    private fun followPhotoOnMap(photoId: String) {
        val coordinate = orderedPhotos.photo(photoId)?.coordinate
        if (coordinate != null) {
            routeHighlightState.move(
                MapRouteHighlight(
                    hikeId = hikeId,
                    coordinate = coordinate,
                    tintHex = lastTintHex
                )
            )
            trailPhotosOverlayState.selectPhoto(routeKey, photoId)
            mapClaimCoordinator.requestCameraCommand(
                routeKey = routeKey,
                command = MapCameraCommand.MoveTo(
                    id = mapClaimCoordinator.nextCommandId(),
                    center = coordinate,
                    zoom = null
                )
            )
        } else {
            routeHighlightState.clear()
            trailPhotosOverlayState.selectPhoto(routeKey, null)
        }
        syncedMapState = SyncedMapPhoto(photoId, coordinate, lastTintHex)
    }

    private fun handlePhotoSurfaceTap() {
        if (!stateFlow.value.isMapRevealed) return
        syncedMapState = null
        routeHighlightState.clear()
        trailPhotosOverlayState.selectPhoto(routeKey, null)
        stateFlow.update {
            it.copy(
                isMapRevealed = false,
                pendingExpandFullHeightToken = actionTokens.incrementAndGet()
            )
        }
    }

    private fun onOpenFromMapPin(photoId: String) {
        if (orderedPhotos.indexOf(photoId) == null) return
        syncedMapState = null
        routeHighlightState.clear()
        trailPhotosOverlayState.selectPhoto(routeKey, null)
        stateFlow.update {
            it.copy(
                currentPhotoId = photoId,
                isMapRevealed = false,
                pendingExpandFullHeightToken = actionTokens.incrementAndGet()
            )
        }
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
            syncedMapState = null
            routeHighlightState.clear()
            trailPhotosOverlayState.clearClaim(routeKey)
            return
        }
        val nextOrdered = OrderedHikePhotos.from(remaining)
        orderedPhotos = nextOrdered
        var resolvedCurrentId: String? = null
        stateFlow.update { current ->
            val currentId = resolveCurrentPhotoId(
                previousPhotos = previousPhotos,
                previousCurrentId = current.currentPhotoId,
                nextPhotos = nextOrdered
            )
            resolvedCurrentId = currentId
            current.copy(
                photos = nextOrdered.photos,
                currentPhotoId = currentId,
                shareablePhotoIds = current.shareablePhotoIds - deletedPhotoId,
                pendingDelete = revalidatePendingDelete(current.pendingDelete, nextOrdered),
                isDeleting = false,
                shouldClose = false
            )
        }
        syncOverlaysAndMap(
            photos = nextOrdered.photos,
            currentPhotoId = resolvedCurrentId,
            forcePinReselect = true
        )
    }

    private fun closeViewer(hikeTitle: String) {
        deletingPhotoId = null
        syncedMapState = null
        routeHighlightState.clear()
        trailPhotosOverlayState.clearClaim(routeKey)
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

    private fun syncOverlaysAndMap(
        photos: List<HikePhoto>,
        currentPhotoId: String?,
        forcePinReselect: Boolean = false
    ) {
        val isMapRevealed = stateFlow.value.isMapRevealed
        publishPhotoPinsOverlay(photos = photos, selectedPhotoId = currentPhotoId.takeIf { isMapRevealed })
        if (!isMapRevealed || currentPhotoId == null) return

        val coordinate = orderedPhotos.photo(currentPhotoId)?.coordinate
        val previousSynced = syncedMapState
        val photoChanged = previousSynced?.photoId != currentPhotoId
        val coordinateChanged = previousSynced?.coordinate != coordinate
        val tintChanged = previousSynced?.tintHex != lastTintHex

        if (photoChanged || coordinateChanged) {
            followPhotoOnMap(currentPhotoId)
        } else if (tintChanged && coordinate != null) {
            routeHighlightState.move(
                MapRouteHighlight(
                    hikeId = hikeId,
                    coordinate = coordinate,
                    tintHex = lastTintHex
                )
            )
            syncedMapState = SyncedMapPhoto(currentPhotoId, coordinate, lastTintHex)
        } else if (forcePinReselect) {
            trailPhotosOverlayState.selectPhoto(routeKey, currentPhotoId.takeIf { coordinate != null })
        }
    }

    private fun publishPhotoPinsOverlay(photos: List<HikePhoto>, selectedPhotoId: String?) {
        val pins = PhotoMapPin.pinsFor(photos).map { pin ->
            MapPhotoPinItem(
                pin = pin,
                tintHex = lastTintHex,
                spokenLabel = PhotoPresentationFormatter.pinSpokenLabel(pin, photoPinWords),
                subtitle = PhotoPresentationFormatter.pinSubtitle(pin, photoPinWords),
                previewAccessibilityLabel = PhotoPresentationFormatter.pinPreviewLabel(pin, photoPinWords)
            )
        }
        val selectedPinId = selectedPhotoId?.let { id -> pins.firstOrNull { item -> item.contains(id) }?.id }
        val existingOverlay = trailPhotosOverlayState.claimFor(routeKey)?.overlay
        val updatedOverlay = MapTrailPhotosOverlay(
            pins = pins,
            selectedPinId = selectedPinId,
            selectionToken = existingOverlay?.selectionToken ?: 0L
        )
        if (existingOverlay == updatedOverlay) return
        trailPhotosOverlayState.setClaim(
            TrailPhotosClaim(
                routeKey = routeKey,
                overlay = updatedOverlay,
                handler = mapHandler
            )
        )
    }

    private data class SyncedMapPhoto(val photoId: String, val coordinate: GeoCoordinate?, val tintHex: String)

    private companion object {
        const val VIEWER_CLAIM_DEPTH = 3
        const val DEFAULT_TINT_HEX = "#2E7D32"
    }
}
