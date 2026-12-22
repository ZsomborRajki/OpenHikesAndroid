package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.PlaceSymbolFilterSaves
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.location.RecordingController
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.MapTrailPlacesOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.PhotoCaptureSubject
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesMapInteractionHandler
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.OrderedHikePhotos
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.PlacesNearbyEntry
import app.openhikes.core.model.PlacesNearbyFrame
import app.openhikes.core.model.TrailPlaceHolding
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WikidataPlace
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class PlacesNearbyUiState(
    val isSearching: Boolean = false,
    val outage: PlaceSearchOutage? = null,
    val hasAnsweredEmpty: Boolean = false,
    val isZoomedOutTooFar: Boolean = false,
    val shownSymbols: Set<TrailPlaceSymbol> = TrailPointQuery.searchableSymbols.toSet(),
    val failedFilterSymbols: Set<TrailPlaceSymbol> = emptySet(),
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val entries: List<PlacesNearbyEntry> = emptyList(),
    val selectedCard: SelectedAroundCard? = null,
    val showSaveRefusal: Boolean = false,
    val pendingShare: PendingPlaceShare? = null,
    val showShareFailure: Boolean = false
)

@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel(assistedFactory = PlacesNearbyViewModel.Factory::class)
class PlacesNearbyViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("lat") initialLatitude: Double?,
    @Assisted("lon") initialLongitude: Double?,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val trailPointSource: TrailPointSource,
    wikidataPlaceLookup: WikidataPlaceLookup,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val mapCameraTracker: MapCameraTracker,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    private val photoCaptureController: PhotoCaptureController
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("hikeId") rawHikeId: String,
            @Assisted("lat") initialLatitude: Double?,
            @Assisted("lon") initialLongitude: Double?
        ): PlacesNearbyViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    private val routeKey = PlacesNearbyRoute(hikeId, initialLatitude, initialLongitude)

    private val searchState = MutableStateFlow(NearbySearchState())
    private val selectedIdState = MutableStateFlow<String?>(null)
    private val selectedWikidata = SelectedPlaceWikidataLookup(viewModelScope, wikidataPlaceLookup)
    private val showSaveRefusalState = MutableStateFlow(false)
    private val shareState = MutableStateFlow(PlaceShareState())
    private val pendingLongPressState = MutableStateFlow<GeoCoordinate?>(null)

    /**
     * A long press dropped on the map, waiting for the route to open Add Place. Kept apart from
     * [uiState], which waits for the hike and the saved settings, so a drop made before they are
     * read opens Add Place at once.
     */
    val pendingLongPressCoordinate: StateFlow<GeoCoordinate?> = pendingLongPressState.asStateFlow()
    private val filterSaves = PlaceSymbolFilterSaves(viewModelScope, userSettingsRepository)
    private val placesInteractionHandler = object : TrailPlacesMapInteractionHandler {
        override fun onTapPlacePin(placeId: String) = onSelectPlace(placeId)
        override fun onTapCandidatePin(placeId: String) = onSelectPlace(placeId)
        override fun onLongPressMap(coordinate: GeoCoordinate) {
            pendingLongPressState.value = coordinate
        }
    }

    private var lastAreaAsked: PlaceSearchArea? = null
    private var lastSymbolsAsked: Set<TrailPlaceSymbol> = emptySet()
    private var originCoordinate: GeoCoordinate? = if (initialLatitude != null && initialLongitude != null) {
        GeoCoordinate(initialLatitude, initialLongitude)
    } else {
        null
    }
    private var latestShownSymbols: Set<TrailPlaceSymbol>? = null
    private var latestHeldPlaces: List<TrailPoint> = emptyList()
    private var searchJob: Job? = null

    private val settingsFlow = userSettingsRepository.userSettings.catch { ex ->
        if (ex is IOException) emit(UserSettings()) else throw ex
    }

    private val filterSavesFlow = combine(
        filterSaves.shownValues,
        filterSaves.failedSymbols
    ) { shownValues, failedSymbols ->
        NearbyFilterSavesBundle(shownValues, failedSymbols)
    }

    private val noticesFlow = combine(
        showSaveRefusalState,
        shareState
    ) { refusal, share -> refusal to share }

    private val selectionBundleFlow = combine(
        selectedIdState,
        selectedWikidata.place,
        noticesFlow,
        filterSavesFlow
    ) { selectedId, wikidata, notices, filterState ->
        NearbySelectionBundle(selectedId, wikidata, notices.first, notices.second, filterState)
    }

    val uiState: StateFlow<PlacesNearbyUiState> = combine(
        hikeRepository.observeHike(hikeId),
        settingsFlow,
        searchState,
        selectionBundleFlow,
        mapCameraTracker.canSearchVisibleArea
    ) { hike, settings, search, sel, canSearchArea ->
        val heldPlaces = hike?.places.orEmpty()
        latestHeldPlaces = heldPlaces
        val heldRows = heldPlaces.map { TrailPlaceRow(place = it) }
        val filteredCandidates = search.found
            .filter { row -> row.place.symbolKind?.let { it in settings.shownSearchPlaceSymbols } ?: true }
        val unheldIds = TrailPlaceHolding.unheld(
            filteredCandidates.map { it.place },
            hike?.places.orEmpty()
        ).map { it.id }.toSet()
        val candidates = filteredCandidates.filter { it.id in unheldIds }
        val entries = PlacesNearbyEntry.sorted(held = heldRows, candidates = candidates, origin = originCoordinate)
        val selectedCard = resolveSelectedCard(
            selectedId = sel.selectedId,
            heldRows = heldRows,
            foundRows = search.found,
            wikidata = sel.wikidata,
            hikePhotos = hike?.photos.orEmpty()
        )
        publishMapClaim(
            heldRows = heldRows,
            candidates = candidates,
            isSearching = search.isSearching,
            shownSymbols = settings.shownSearchPlaceSymbols,
            canSearchArea = canSearchArea
        )
        PlacesNearbyUiState(
            isSearching = search.isSearching,
            outage = search.outage,
            hasAnsweredEmpty = search.hasAnswered && entries.isEmpty(),
            isZoomedOutTooFar = !canSearchArea && !search.isSearching,
            shownSymbols = filterSaves.resolveShownSymbols(
                storedShown = settings.shownSearchPlaceSymbols,
                shownMap = sel.filterSaves.shownValues
            ),
            failedFilterSymbols = sel.filterSaves.failedSymbols,
            distanceUnit = settings.distanceUnit,
            entries = entries,
            selectedCard = selectedCard,
            showSaveRefusal = sel.showSaveRefusal,
            pendingShare = sel.share.pending,
            showShareFailure = sel.share.hasFailed
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = PlacesNearbyUiState()
    )

    init {
        mapClaimCoordinator.registerClaim(MapClaim(routeKey = routeKey, depth = INITIAL_CLAIM_DEPTH))
        // The map takes a long press as soon as the screen is there; the pins follow once the
        // hike's places and the settings have been read.
        publishMapClaim(
            heldRows = emptyList(),
            candidates = emptyList(),
            isSearching = false,
            shownSymbols = emptySet(),
            canSearchArea = false
        )
        frameOpeningArea()
        observeSymbolWidening()
    }

    override fun onCleared() {
        searchJob?.cancel()
        selectedWikidata.clear()
        trailPlacesOverlayState.clearClaim(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    fun onToggleSymbol(symbol: TrailPlaceSymbol, visible: Boolean) {
        filterSaves.toggle(symbol, visible)
    }

    fun onRetryFilterSave() {
        filterSaves.retryFailed()
    }

    fun onDismissFilterSaveError() {
        filterSaves.dismissFailures()
    }

    fun onRetry() {
        val area = lastAreaAsked ?: mapCameraTracker.currentSearchableArea() ?: return
        val symbols = latestShownSymbols ?: return
        askArea(area, symbols)
    }

    fun onSearchVisibleArea() {
        val area = mapCameraTracker.currentSearchableArea() ?: return
        lastAreaAsked = area
        val symbols = latestShownSymbols ?: return
        askArea(area, symbols)
    }

    fun onAddPlace(placeId: String) {
        val place = searchState.value.found.firstOrNull { it.id == placeId }?.place ?: return
        viewModelScope.launch {
            val result = hikeRepository.addPlace(hikeId, place)
            if (result.isFailure) {
                showSaveRefusalState.value = true
            }
        }
    }

    fun onSelectPlace(placeId: String) {
        selectedIdState.value = placeId
        val place = latestHeldPlaces.firstOrNull { it.id == placeId }
            ?: searchState.value.found.firstOrNull { it.id == placeId }?.place
        selectedWikidata.select(place?.osm?.wikidata)
    }

    fun onCloseCard() {
        selectedIdState.value = null
        selectedWikidata.clear()
    }

    fun onTakeCardPhoto(placeId: String, coordinate: GeoCoordinate) {
        photoCaptureController.requestCamera(
            PhotoCaptureSubject(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                hikeId = hikeId,
                placeId = placeId,
                showFloatingMapButtons = false,
                anchorProvider = { coordinate }
            )
        )
    }

    fun onAddCardPhotos(placeId: String, coordinate: GeoCoordinate) {
        photoCaptureController.requestLibrary(
            PhotoCaptureSubject(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                hikeId = hikeId,
                placeId = placeId,
                showFloatingMapButtons = false,
                anchorProvider = { coordinate }
            )
        )
    }

    suspend fun loadPhotoThumbnailBytes(photo: HikePhoto): ByteArray? = hikeRepository.readPhotoThumbnailBytes(photo)

    fun onDismissSaveRefusal() {
        showSaveRefusalState.value = false
    }

    fun onRequestShareCard(title: String) {
        val place = uiState.value.selectedCard?.row?.place ?: return
        shareState.update { current ->
            if (current.pending != null) {
                current
            } else {
                current.copy(
                    pending = PendingPlaceShare(
                        title = title,
                        coordinate = place.coordinate,
                        osmUrl = place.osm?.url
                    ),
                    hasFailed = false
                )
            }
        }
    }

    /**
     * Takes the pending share and clears it in the same step, so a route recreated before
     * [uiState] catches up finds nothing to open and never starts a second chooser.
     */
    fun claimShare(): PendingPlaceShare? = shareState.getAndUpdate { it.copy(pending = null) }.pending

    fun onShareSheetResult(opened: Boolean) {
        if (!opened) shareState.update { it.copy(hasFailed = true) }
    }

    fun onDismissShareFailure() {
        shareState.update { it.copy(hasFailed = false) }
    }

    fun consumeLongPressCoordinate() {
        pendingLongPressState.value = null
    }

    private fun frameOpeningArea() {
        val traceCoords = recordingController.trace.value.points.map { it.coordinate }
        val position = originCoordinate ?: traceCoords.lastOrNull()
        val region = PlacesNearbyFrame.region(line = traceCoords, position = position)
        if (region != null) {
            if (originCoordinate == null) originCoordinate = position ?: region.center
            mapClaimCoordinator.requestOpeningCameraCommand(
                routeKey = routeKey,
                command = MapCameraCommand.FitBounds(
                    id = mapClaimCoordinator.nextCommandId(),
                    bounds = region
                )
            )
            lastAreaAsked = PlacesNearbyFrame.areaOf(region)
        } else {
            val fallback = mapCameraTracker.currentSearchableArea()
            if (fallback != null) {
                if (originCoordinate == null) originCoordinate = fallback.center
                lastAreaAsked = fallback
            }
        }
    }

    private fun observeSymbolWidening() {
        viewModelScope.launch {
            settingsFlow.map { it.shownSearchPlaceSymbols }.distinctUntilChanged().collect { shown ->
                filterSaves.onStored(shown)
                latestShownSymbols = shown
                if (shown.isEmpty()) cancelSearch()
                val area = lastAreaAsked
                if (area != null && shown.isNotEmpty() && !shown.all(lastSymbolsAsked::contains)) {
                    askArea(area, shown)
                }
            }
        }
    }

    /** Withdraws a search still out, which the next kind switched on asks for again. */
    private fun cancelSearch() {
        if (searchJob?.isActive != true) return
        searchJob?.cancel()
        lastSymbolsAsked = emptySet()
        searchState.update { it.copy(isSearching = false) }
    }

    private fun askArea(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>) {
        if (!trailPointSource.isAvailable || symbols.isEmpty()) return
        searchJob?.cancel()
        lastAreaAsked = area
        lastSymbolsAsked = symbols
        searchState.update { it.copy(isSearching = true, outage = null) }
        searchJob = viewModelScope.launch {
            when (val result = trailPointSource.places(area, symbols)) {
                is TrailPointSearchResult.Places -> mergeFound(result.places, outage = null)
                is TrailPointSearchResult.Failed -> {
                    val cached = trailPointSource.cachedPlaces(area, symbols, TrailPointQuery.MAXIMUM_STORED_RESULTS)
                    mergeFound(cached, outage = result.outage)
                }
            }
        }
    }

    private fun mergeFound(incoming: List<TrailPoint>, outage: PlaceSearchOutage?) {
        searchState.update { current ->
            val merged = ArrayList(current.found)
            val seenOsm = current.found.mapNotNull { it.place.osm?.elementKey }.toMutableSet()
            val seenIds = current.found.map { it.id }.toMutableSet()
            for (place in incoming) {
                val osmKey = place.osm?.elementKey
                val alreadyHave = place.id in seenIds || (osmKey != null && osmKey in seenOsm)
                if (!alreadyHave) {
                    merged.add(TrailPlaceRow(place = place))
                    seenIds.add(place.id)
                    if (osmKey != null) seenOsm.add(osmKey)
                }
            }
            current.copy(
                isSearching = false,
                outage = outage,
                hasAnswered = true,
                found = merged
            )
        }
    }

    private fun resolveSelectedCard(
        selectedId: String?,
        heldRows: List<TrailPlaceRow>,
        foundRows: List<TrailPlaceRow>,
        wikidata: WikidataPlace?,
        hikePhotos: List<HikePhoto>
    ): SelectedAroundCard? {
        val pair = selectedId?.let { id ->
            heldRows.firstOrNull { it.id == id }?.let { it to true }
                ?: foundRows.firstOrNull { it.id == id }?.let { candidate ->
                    val heldMatch = heldRows.firstOrNull { held ->
                        TrailPlaceHolding.holds(candidate.place, listOf(held.place))
                    }
                    if (heldMatch != null) heldMatch to true else candidate to false
                }
        }
        return pair?.let { (row, isOnHike) ->
            val item = row.place.osm?.wikidata
            val cardPhotos = if (isOnHike) {
                OrderedHikePhotos.from(hikePhotos.filter { it.placeId == row.id }).photos
            } else {
                emptyList()
            }
            SelectedAroundCard(
                row = row,
                isOnHike = isOnHike,
                wikidataPlace = item?.let { wikidata?.takeIf { loaded -> loaded.item == it } },
                photos = cardPhotos
            )
        }
    }

    private fun publishMapClaim(
        heldRows: List<TrailPlaceRow>,
        candidates: List<TrailPlaceRow>,
        isSearching: Boolean,
        shownSymbols: Set<TrailPlaceSymbol>,
        canSearchArea: Boolean
    ) {
        trailPlacesOverlayState.setClaim(
            TrailPlacesClaim(
                routeKey = routeKey,
                overlay = MapTrailPlacesOverlay(
                    pins = heldRows.map { row ->
                        MapPlacePin(
                            id = row.id,
                            coordinate = row.place.coordinate,
                            symbol = row.place.symbolKind,
                            title = row.place.name.ifBlank { row.place.symbol ?: DEFAULT_PIN_TITLE }
                        )
                    },
                    candidates = candidates.map { row ->
                        MapPlacePin(
                            id = row.id,
                            coordinate = row.place.coordinate,
                            symbol = row.place.symbolKind,
                            title = row.place.name.ifBlank { row.place.symbol ?: DEFAULT_PIN_TITLE },
                            isCandidate = true
                        )
                    },
                    allowLongPressDrop = true
                ),
                handler = placesInteractionHandler,
                searchAreaPill = MapSearchAreaPillState(
                    isVisible = trailPointSource.isAvailable && shownSymbols.isNotEmpty(),
                    isSearching = isSearching,
                    isEnabled = canSearchArea && !isSearching,
                    onSearchArea = ::onSearchVisibleArea
                )
            )
        )
    }

    private data class NearbySearchState(
        val isSearching: Boolean = false,
        val outage: PlaceSearchOutage? = null,
        val hasAnswered: Boolean = false,
        val found: List<TrailPlaceRow> = emptyList()
    )

    private data class NearbyFilterSavesBundle(
        val shownValues: Map<TrailPlaceSymbol, Boolean> = emptyMap(),
        val failedSymbols: Set<TrailPlaceSymbol> = emptySet()
    )

    private data class NearbySelectionBundle(
        val selectedId: String?,
        val wikidata: WikidataPlace?,
        val showSaveRefusal: Boolean,
        val share: PlaceShareState,
        val filterSaves: NearbyFilterSavesBundle = NearbyFilterSavesBundle()
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 2
        const val DEFAULT_PIN_TITLE = "Place"
    }
}
