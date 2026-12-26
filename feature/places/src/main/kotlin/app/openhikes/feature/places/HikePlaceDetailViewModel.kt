package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailPlaceOrder
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.ui.components.PhotoPresentationFormatter
import app.openhikes.core.ui.format.PhotoPinWords
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.hapticsOnChange
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

@Immutable
data class HikePlaceDetailUiState(
    val row: TrailPlaceRow? = null,
    val placePhotos: List<HikePhoto> = emptyList(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val wikidataPlace: WikidataPlace? = null,
    val isLoaded: Boolean = false,
    /** This launch could not open the saved hikes, so what is not here is not gone. */
    val isLibraryUnavailable: Boolean = false,
    val isEditing: Boolean = false,
    val isSavingEdit: Boolean = false,
    val editSymbol: TrailPlaceSymbol? = null,
    val showRemoveDialog: Boolean = false,
    val showSaveRefusal: Boolean = false,
    val pendingShare: PendingPlaceShare? = null,
    val showShareFailure: Boolean = false,
    val pendingOpenPlaceId: String? = null,
    val pendingOpenPhotoId: String? = null
)

/**
 * ViewModel for [HikePlaceDetailRoute]: one place of a hike and, if it is the hiker's own, its edit.
 *
 * Android may end the app's process while the hiker looks something up in another app. An open edit
 * then comes back from its [HikePlaceEditDraft] once the hike shows that the place is still there.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = HikePlaceDetailViewModel.Factory::class)
class HikePlaceDetailViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("placeId") val placeId: String,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val wikidataPlaceLookup: WikidataPlaceLookup,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val photoCaptureController: PhotoCaptureController,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    private val photoPinWords: PhotoPinWords,
    savedState: SavedStateHandle,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("hikeId") rawHikeId: String,
            @Assisted("placeId") placeId: String
        ): HikePlaceDetailViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    private val routeKey = HikePlaceDetailRoute(hikeId = hikeId, placeId = placeId)

    /** The edit as the process before left it, `null` when none was open. */
    private val restoredDraft = HikePlaceEditDraft.restoredFrom(savedState)
    private val editorState = MutableStateFlow(
        EditorOverlayState(
            edit = when (restoredDraft?.isBeingSaved) {
                null -> EditStage.NONE
                false -> EditStage.OPEN
                true -> EditStage.SAVE_UNANSWERED
            },
            symbol = restoredDraft?.symbol
        )
    )
    private val editNameFlow = MutableStateFlow(restoredDraft?.name.orEmpty())
    private val editNoteFlow = MutableStateFlow(restoredDraft?.note.orEmpty())

    /** The name being typed. It changes with every key, so it and [editNote] are kept out of [uiState]. */
    val editName: StateFlow<String> = editNameFlow.asStateFlow()

    /** The note being typed. */
    val editNote: StateFlow<String> = editNoteFlow.asStateFlow()

    private val wikidataState = MutableStateFlow<WikidataPlace?>(null)
    private val pendingOpenPlaceIdState = MutableStateFlow<String?>(null)
    internal val pinHaptics = pendingOpenPlaceIdState.hapticsOnChange(InteractionHaptic.TARGET_HIT)
    private val pendingOpenPhotoIdState = MutableStateFlow<String?>(null)

    /** The 12/24-hour clock the photo pins announce their times on, as the route last saw it. */
    private val clockPreferenceState = MutableStateFlow(photoPinWords.is24HourClock())
    private var lastLoadedWikidataItem: String? = null

    @Volatile
    private var latestPlaceCoordinate: GeoCoordinate? = null

    private val rowsFlow = hikeRepository.observeHike(hikeId)
        .map { hike -> hike?.let { it.places to it.route } }
        .distinctUntilChanged()
        .map { pair ->
            if (pair == null) {
                null
            } else {
                TrailPlaceOrder.ordered(pair.first, pair.second)
            }
        }
        .flowOn(defaultDispatcher)

    private val placePhotosFlow = hikeRepository.observeHike(hikeId)
        .map { hike ->
            hike?.let { OrderedHikePhotos.from(it.photosOfPlace(placeId)).photos }.orEmpty()
        }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)

    private val settingsFlow = userSettingsRepository.userSettings.catch { ex ->
        if (ex is IOException) emit(UserSettings()) else throw ex
    }

    private val pendingNavFlow = combine(
        pendingOpenPlaceIdState,
        pendingOpenPhotoIdState,
        placePhotosFlow
    ) { openPlace, openPhoto, photos -> Triple(openPlace, openPhoto, photos) }

    val uiState: StateFlow<HikePlaceDetailUiState> = combine(
        rowsFlow,
        combine(settingsFlow, libraryStorage.unavailability(), ::Pair),
        wikidataState,
        editorState,
        pendingNavFlow
    ) { rows, (settings, isLibraryUnavailable), wikidata, editor, nav ->
        val row = rows?.firstOrNull { it.id == placeId }
        latestPlaceCoordinate = row?.place?.coordinate
        val resolvedWikidata = row?.place?.osm?.wikidata?.let { item ->
            wikidata?.takeIf { it.item == item }
        }
        HikePlaceDetailUiState(
            row = row,
            placePhotos = nav.third,
            distanceUnit = settings.distanceUnit,
            wikidataPlace = resolvedWikidata,
            isLoaded = true,
            isLibraryUnavailable = isLibraryUnavailable,
            // A restored edit is of a place that may be gone, or that this launch cannot read.
            isEditing = editor.isEditing && row?.place?.isHikersOwn == true,
            isSavingEdit = editor.edit == EditStage.SAVING || editor.edit == EditStage.SAVE_UNANSWERED,
            editSymbol = editor.symbol,
            showRemoveDialog = editor.showRemoveDialog,
            showSaveRefusal = editor.showSaveRefusal,
            pendingShare = editor.pendingShare,
            showShareFailure = editor.showShareFailure,
            pendingOpenPlaceId = nav.first,
            pendingOpenPhotoId = nav.second
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HikePlaceDetailUiState()
    )

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(routeKey = routeKey, depth = INITIAL_CLAIM_DEPTH, selectedHikeId = hikeId)
        )
        photoCaptureController.registerSubject(
            PhotoCaptureSubject(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                hikeId = hikeId,
                placeId = placeId,
                anchorProvider = { latestPlaceCoordinate }
            )
        )
        HikePlaceEditDraft.keepIn(savedState, ::openEdit)
        if (editorState.value.edit == EditStage.SAVE_UNANSWERED) {
            viewModelScope.launch { settleUnansweredSave(readPlace()) }
        }
        observePlacePins()
        observePlacePhotoPins()
        observeWikidataItem()
    }

    private fun openEdit(): HikePlaceEditDraft? {
        val editor = editorState.value
        if (editor.edit == EditStage.NONE) return null
        return HikePlaceEditDraft.of(
            name = editNameFlow.value,
            symbol = editor.symbol,
            note = editNoteFlow.value,
            isBeingSaved = editor.edit != EditStage.OPEN
        )
    }

    /** Waits for as long as the hike cannot be read or does not have the place. */
    private suspend fun readPlace(): TrailPoint = hikeRepository.observeHike(hikeId)
        .mapNotNull { hike -> hike?.places?.firstOrNull { it.id == placeId } }
        .first()

    /**
     * Ends the restored edit if [place] shows that its *Save* still reached the hike before the
     * process ended, and opens it again if it did not. Until the place is read the draft stays as it is.
     */
    private fun settleUnansweredSave(place: TrailPoint) {
        if (editorState.value.edit != EditStage.SAVE_UNANSWERED) return
        val isSaved = restoredDraft?.isStoredAs(place) == true
        editorState.update { it.copy(edit = if (isSaved) EditStage.NONE else EditStage.OPEN) }
    }

    override fun onCleared() {
        trailPlacesOverlayState.clearClaim(routeKey)
        trailPhotosOverlayState.clearClaim(routeKey)
        photoCaptureController.releaseSubject(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    fun onTakePhoto() {
        photoCaptureController.requestCamera()
    }

    fun onAddPhotos() {
        photoCaptureController.requestLibrary()
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun consumeOpenPhoto() {
        pendingOpenPhotoIdState.value = null
    }

    fun onShowOnMap() {
        val coordinate = uiState.value.row?.place?.coordinate ?: return
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.MoveTo(
                id = mapClaimCoordinator.nextCommandId(),
                center = coordinate,
                zoom = SHOW_ON_MAP_ZOOM
            )
        )
    }

    fun onStartEdit() {
        val place = uiState.value.row?.place?.takeIf { it.isHikersOwn } ?: return
        // The screen may show the place before the restored edit is settled, which this must not type over.
        settleUnansweredSave(place)
        if (editorState.value.edit != EditStage.NONE) return
        editNameFlow.value = place.name
        editNoteFlow.value = place.note
        editorState.update {
            it.copy(
                edit = EditStage.OPEN,
                symbol = place.symbolKind,
                showSaveRefusal = false
            )
        }
    }

    fun onEditNameChange(name: String) {
        editNameFlow.value = name
    }

    fun onEditSymbolChange(symbol: TrailPlaceSymbol?) {
        editorState.update { it.copy(symbol = symbol) }
    }

    fun onEditNoteChange(note: String) {
        editNoteFlow.value = note
    }

    fun onCancelEdit() {
        editorState.update { it.copy(edit = EditStage.NONE) }
    }

    /** Saves the edit, once: until the hike has answered, another tap does nothing. */
    fun onSaveEdit() {
        if (editorState.value.edit != EditStage.OPEN) return
        val saving = editorState.updateAndGet { it.copy(edit = EditStage.SAVING, saves = it.saves + 1) }
        val name = editNameFlow.value
        val note = editNoteFlow.value
        viewModelScope.launch {
            val result = hikeRepository.editPlace(
                hikeId = hikeId,
                placeId = placeId,
                name = name,
                symbol = saving.symbol,
                note = note
            )
            editorState.update {
                val edit = when {
                    // Canceled meanwhile. It stays closed, and an edit opened since is not this one.
                    it.edit != EditStage.SAVING || it.saves != saving.saves -> it.edit
                    result.isSuccess -> EditStage.NONE
                    else -> EditStage.OPEN
                }
                it.copy(edit = edit, showSaveRefusal = result.isFailure)
            }
        }
    }

    fun onRequestRemove() {
        editorState.update { it.copy(showRemoveDialog = true) }
    }

    fun onCancelRemove() {
        editorState.update { it.copy(showRemoveDialog = false) }
    }

    fun onConfirmRemove() {
        editorState.update { it.copy(showRemoveDialog = false) }
        viewModelScope.launch {
            val result = hikeRepository.removePlace(hikeId, placeId)
            if (result.isFailure) {
                editorState.update { it.copy(showSaveRefusal = true) }
            }
        }
    }

    fun onDismissSaveRefusal() {
        editorState.update { it.copy(showSaveRefusal = false) }
    }

    fun onRequestShare(title: String) {
        val place = uiState.value.row?.place ?: return
        editorState.update { current ->
            if (current.pendingShare != null) {
                current
            } else {
                current.copy(
                    pendingShare = PendingPlaceShare(
                        title = title,
                        coordinate = place.coordinate,
                        osmUrl = place.osm?.url
                    ),
                    showShareFailure = false
                )
            }
        }
    }

    /**
     * Takes the pending share and clears it in the same step, so a route recreated before
     * [uiState] catches up finds nothing to open and never starts a second chooser.
     */
    fun claimShare(): PendingPlaceShare? = editorState.getAndUpdate { it.copy(pendingShare = null) }.pendingShare

    fun onShareSheetResult(opened: Boolean) {
        if (!opened) editorState.update { it.copy(showShareFailure = true) }
    }

    fun onDismissShareFailure() {
        editorState.update { it.copy(showShareFailure = false) }
    }

    /** The route's report of the reader's 12/24-hour clock, so the photo pins announce times on it. */
    fun onClockPreferenceChanged(is24Hour: Boolean) {
        clockPreferenceState.value = is24Hour
    }

    fun consumeOpenPlace() {
        pendingOpenPlaceIdState.value = null
    }

    private fun observePlacePins() {
        viewModelScope.launch {
            combine(
                rowsFlow,
                settingsFlow.map { it.showsPlacePins }.distinctUntilChanged()
            ) { rows, showsPins ->
                val pins = if (showsPins && rows != null) {
                    rows.map { row ->
                        MapPlacePin(
                            id = row.id,
                            coordinate = row.place.coordinate,
                            symbol = row.place.symbolKind,
                            name = row.place.name
                        )
                    }
                } else {
                    emptyList()
                }
                pins
            }.collect { pins ->
                trailPlacesOverlayState.setClaim(
                    TrailPlacesClaim(
                        routeKey = routeKey,
                        overlay = MapTrailPlacesOverlay(pins = pins),
                        handler = object : TrailPlacesMapInteractionHandler {
                            override fun onTapPlacePin(placeId: String) {
                                // Switching pins replaces this entry, taking an open edit with it.
                                if (editorState.value.edit != EditStage.NONE) return
                                if (placeId != this@HikePlaceDetailViewModel.placeId) {
                                    pendingOpenPlaceIdState.value = placeId
                                }
                            }
                        }
                    )
                )
            }
        }
    }

    private fun observePlacePhotoPins() {
        viewModelScope.launch {
            combine(
                hikeRepository.observeHike(hikeId)
                    .map { hike -> hike?.let { it.photosOfPlace(placeId) to it.tintHex } }
                    .distinctUntilChanged(),
                clockPreferenceState
            ) { pair, is24Hour -> pair?.let { Triple(it.first, it.second, is24Hour) } }
                .collect { pair ->
                    if (pair == null || pair.first.isEmpty()) {
                        trailPhotosOverlayState.clearClaim(routeKey)
                    } else {
                        val tint = pair.second.ifBlank { RouteTint.DEFAULT_HEX }
                        val is24Hour = pair.third
                        val pins = PhotoMapPin.pinsFor(pair.first).map { pin ->
                            MapPhotoPinItem(
                                pin = pin,
                                tintHex = tint,
                                spokenLabel = PhotoPresentationFormatter.pinSpokenLabel(
                                    pin,
                                    photoPinWords,
                                    is24Hour = is24Hour
                                ),
                                subtitle = PhotoPresentationFormatter.pinSubtitle(pin, photoPinWords),
                                previewAccessibilityLabel = PhotoPresentationFormatter.pinPreviewLabel(
                                    pin,
                                    photoPinWords,
                                    is24Hour = is24Hour
                                )
                            )
                        }
                        trailPhotosOverlayState.setClaim(
                            TrailPhotosClaim(
                                routeKey = routeKey,
                                overlay = MapTrailPhotosOverlay(pins = pins),
                                handler = object : TrailPhotosMapInteractionHandler {
                                    override fun onTapPhotoPin(pinId: String) {
                                        trailPhotosOverlayState.togglePin(routeKey, pinId)
                                    }

                                    override fun onTapPhotoCallout(photoId: String) {
                                        trailPhotosOverlayState.closeCallout(routeKey)
                                        pendingOpenPhotoIdState.value = photoId
                                    }

                                    override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
                                        hikeRepository.readPhotoThumbnailBytes(photo)
                                }
                            )
                        )
                    }
                }
        }
    }

    private fun observeWikidataItem() {
        viewModelScope.launch {
            rowsFlow
                .map { rows -> rows?.firstOrNull { it.id == placeId }?.place?.osm?.wikidata }
                .distinctUntilChanged()
                .collect { item ->
                    if (item == null) {
                        lastLoadedWikidataItem = null
                        wikidataState.value = null
                    } else if (item != lastLoadedWikidataItem) {
                        lastLoadedWikidataItem = item
                        wikidataState.value = wikidataPlaceLookup.cached(item)
                        wikidataState.value = wikidataPlaceLookup.lookup(item)
                    }
                }
        }
    }

    private enum class EditStage {
        NONE,
        OPEN,

        /** *Save* was tapped, and the edit stays open until the hike has it. */
        SAVING,

        /** The process ended while [SAVING]: only the hike can tell whether it has the edit. */
        SAVE_UNANSWERED
    }

    private data class EditorOverlayState(
        val edit: EditStage = EditStage.NONE,
        /** How many saves were begun, which tells the answer to the last one from a late one. */
        val saves: Int = 0,
        val symbol: TrailPlaceSymbol? = null,
        val showRemoveDialog: Boolean = false,
        val showSaveRefusal: Boolean = false,
        val pendingShare: PendingPlaceShare? = null,
        val showShareFailure: Boolean = false
    ) {
        val isEditing: Boolean
            get() = edit == EditStage.OPEN || edit == EditStage.SAVING
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 2
        const val SHOW_ON_MAP_ZOOM = 16.0
    }
}
