package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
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
import app.openhikes.core.map.MapSearchAreaPillState
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class PlacesNearbyUiState(
    val isSearching: Boolean = false,
    val outage: PlaceSearchOutage? = null,
    /** Every kind is switched off, so nothing is asked and the list can only hold the hike's own places. */
    val needsKind: Boolean = false,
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
    hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val trailPointSource: TrailPointSource,
    wikidataPlaceLookup: WikidataPlaceLookup,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val mapCameraTracker: MapCameraTracker,
    private val trailPlacesOverlayState: TrailPlacesOverlayState,
    photoCaptureController: PhotoCaptureController,
    savedState: SavedStateHandle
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

    internal val cards = PlaceSearchCards(
        scope = viewModelScope,
        savedState = savedState,
        hikeRepository = hikeRepository,
        wikidataPlaceLookup = wikidataPlaceLookup,
        photoCaptureController = photoCaptureController,
        routeKey = routeKey,
        depth = INITIAL_CLAIM_DEPTH,
        held = { latestHeldPlaces },
        found = { searchState.value.found },
        shownSymbols = { latestShownSymbols.orEmpty() }
    )
    internal val haptics = cards.haptics

    // A map drop opens Add Place even before the hike and settings have been read.
    val pendingLongPressCoordinate = cards.pendingLongPressCoordinate
    private val filterSaves = PlaceSymbolFilterSaves(viewModelScope, userSettingsRepository)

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

    private val selectionBundleFlow = combine(
        cards.state,
        filterSavesFlow,
        ::SelectionBundle
    )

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
        val filteredCandidates = search.found.mapNotNull { it.drawnAmong(settings.shownSearchPlaceSymbols) }
        val unheldIds = TrailPlaceHolding.unheld(
            filteredCandidates.map { it.place },
            hike?.places.orEmpty()
        ).map { it.id }.toSet()
        val candidates = filteredCandidates.filter { it.id in unheldIds }
        val entries = PlacesNearbyEntry.sorted(held = heldRows, candidates = candidates, origin = originCoordinate)
        val selectedCard = cards.resolve(
            state = sel.card,
            heldRows = heldRows,
            foundRows = search.found,
            photos = hike?.photos.orEmpty(),
            shownSymbols = settings.shownSearchPlaceSymbols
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
            needsKind = settings.shownSearchPlaceSymbols.isEmpty(),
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
            showSaveRefusal = sel.card.showSaveRefusal,
            pendingShare = sel.card.share.pending,
            showShareFailure = sel.card.share.hasFailed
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
        cards.clearLookup()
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

    fun onAddPlace(placeId: String) = cards.add(placeId)

    fun onSelectPlace(placeId: String) = cards.select(placeId)

    fun onCloseCard() = cards.close()

    fun consumeLongPressCoordinate() = cards.consumeLongPressCoordinate()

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
                is TrailPointSearchResult.Places ->
                    mergeFound(result.places, outage = null, cachedIds = result.cachedIds)
                is TrailPointSearchResult.Failed -> {
                    val cached = trailPointSource.cachedPlaces(area, symbols, TrailPointQuery.MAXIMUM_STORED_RESULTS)
                    mergeFound(cached, outage = result.outage)
                }
            }
        }
    }

    private fun mergeFound(
        incoming: List<TrailPoint>,
        outage: PlaceSearchOutage?,
        cachedIds: Set<String> = emptySet()
    ) {
        searchState.update { current ->
            val merged = mergePlaceSearch(current.found, incoming.map(::TrailPlaceRow)) {
                outage == null && it.id !in cachedIds
            }
            current.copy(
                isSearching = false,
                outage = outage,
                hasAnswered = true,
                found = merged.rows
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
                overlay = placeSearchOverlay(heldRows = heldRows, candidates = candidates),
                handler = cards,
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

    private data class SelectionBundle(
        val card: PlaceCardState,
        val filterSaves: NearbyFilterSavesBundle = NearbyFilterSavesBundle()
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 2
    }
}
