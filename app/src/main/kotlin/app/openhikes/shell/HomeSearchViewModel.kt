package app.openhikes.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSearch
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.model.SearchQueryAction
import app.openhikes.core.model.SearchQueryPolicy
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.feature.map.MapSearchUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Coordinates Unified Map Search across personal hikes ([HikeSearch]), OpenStreetMap waymarked
 * trails ([CommunitySessionStore] title search), and region-biased place search
 * ([MapPlaceSearchSource]), framing selected places on the map and focusing [WeatherRepository].
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel
class HomeSearchViewModel @Inject constructor(
    hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    recordingController: RecordingController,
    trailWalkController: TrailWalkController,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val communitySessionStore: CommunitySessionStore,
    private val mapPlaceSearchSource: MapPlaceSearchSource,
    private val mapCameraTracker: MapCameraTracker,
    private val weatherRepository: WeatherRepository
) : ViewModel() {
    private val hikeSearch = HikeSearch()
    private val queryPolicy = SearchQueryPolicy()
    private val queryFlow = MutableStateFlow("")
    private val placeSuggestionsFlow = MutableStateFlow<List<MapPlaceSuggestion>>(emptyList())
    private val isSubmittingPlaceFlow = MutableStateFlow(false)
    private val searchFailureFlow = MutableStateFlow<MapSearchFailure?>(null)

    private var suggestJob: Job? = null
    private var submitJob: Job? = null

    private val distanceUnitFlow = userSettingsRepository.userSettings
        .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
        .map { it.distanceUnit }
        .distinctUntilChanged()

    private val activityFlow = combine(
        recordingController.state.map { session ->
            session.sessionId?.takeIf { session.isActive }?.let(::HikeId)
        }.distinctUntilChanged(),
        trailWalkController.sessionState,
        mapClaimCoordinator.activeClaim
    ) { recordingId, walkSession, activeClaim ->
        SearchActivityState(
            selectedHikeId = activeClaim?.selectedHikeId,
            recordingHikeId = recordingId,
            walkedHikeId = walkSession.walkedHikeId,
            walkedPhase = walkSession.phase
        )
    }

    private val hikeMatchesFlow = combine(queryFlow, hikeRepository.hikes) { query, hikes ->
        val importedMap = LinkedHashMap<String, HikeId>()
        for (hike in hikes) {
            val listingId = hike.importedFromListingId
            if (listingId != null && listingId !in importedMap) {
                importedMap[listingId] = hike.id
            }
        }
        val matching = if (query.isBlank()) {
            hikeSearch.clear()
            emptyList()
        } else {
            hikeSearch.rankedHikes(searchText = query, hikes = hikes)
        }
        HikeMatchProjection(query = query, matchingHikes = matching, importedByListingId = importedMap)
    }

    private val placeStateFlow = combine(
        placeSuggestionsFlow,
        isSubmittingPlaceFlow,
        searchFailureFlow
    ) { suggestions, isSubmitting, failure ->
        PlaceSearchProjection(
            suggestions = suggestions,
            isSubmitting = isSubmitting,
            failure = failure
        )
    }

    private val communityStateFlow = combine(
        communitySessionStore.matchingListings,
        communitySessionStore.snapshot
    ) { matching, snapshot ->
        CommunitySearchProjection(
            matchingListings = matching,
            nearbyListings = snapshot.listings,
            isBrowsing = snapshot.isBrowsing
        )
    }

    val uiState: StateFlow<MapSearchUiState> = combine(
        hikeMatchesFlow,
        communityStateFlow,
        placeStateFlow,
        distanceUnitFlow,
        activityFlow
    ) { hikeMatches, community, places, distanceUnit, activity ->
        MapSearchUiState(
            query = hikeMatches.query,
            matchingHikes = hikeMatches.matchingHikes,
            matchingCommunityListings = community.matchingListings,
            placeSuggestions = places.suggestions,
            nearbyCommunityListings = community.nearbyListings,
            isBrowsingCommunity = community.isBrowsing,
            importedHikesByListingId = hikeMatches.importedByListingId,
            distanceUnit = distanceUnit,
            selectedHikeId = activity.selectedHikeId,
            recordingHikeId = activity.recordingHikeId,
            walkedHikeId = activity.walkedHikeId,
            walkedPhase = activity.walkedPhase,
            isSubmittingPlace = places.isSubmitting,
            searchFailure = places.failure
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MapSearchUiState()
    )

    fun onQueryChanged(query: String) {
        if (queryFlow.value == query) return
        queryFlow.value = query
        communitySessionStore.scheduleTitleSearch(query)
        when (val action = queryPolicy.action(query)) {
            SearchQueryAction.Cancel -> {
                cancelPlaceTasks()
                placeSuggestionsFlow.value = emptyList()
                isSubmittingPlaceFlow.value = false
            }
            SearchQueryAction.Ignore -> Unit
            is SearchQueryAction.Request -> schedulePlaceSuggestions(action.fragment)
        }
    }

    fun onSearchFocusChanged(focused: Boolean, currentQuery: String) {
        if (focused) {
            if (currentQuery.isNotBlank()) {
                communitySessionStore.searchTitlesNow(currentQuery)
                if (placeSuggestionsFlow.value.isEmpty() && queryPolicy.committedQuery == null) {
                    schedulePlaceSuggestions(currentQuery.trim())
                }
            }
        } else {
            suggestJob?.cancel()
            suggestJob = null
            if (currentQuery.isBlank()) {
                hikeSearch.clear()
            }
        }
    }

    fun onSelectHike(
        hikeId: HikeId,
        onClearSearch: () -> Unit,
        onOpenHike: (HikeId) -> Unit,
        onOpenRecording: () -> Unit
    ) {
        val isActiveRecording = uiState.value.recordingHikeId == hikeId
        clearSearchInternal()
        onClearSearch()
        if (isActiveRecording) {
            onOpenRecording()
        } else {
            onOpenHike(hikeId)
        }
    }

    fun onSelectCommunityListing(
        listing: CommunityListing,
        onOpenSavedHike: (HikeId) -> Unit,
        onOpenPreview: (String) -> Unit
    ) {
        suggestJob?.cancel()
        suggestJob = null
        val savedId = uiState.value.importedHikesByListingId[listing.id]
        if (savedId != null) {
            onOpenSavedHike(savedId)
        } else {
            onOpenPreview(listing.id)
        }
    }

    fun onSelectPlace(place: MapPlaceSuggestion, onUpdateSearchText: (String) -> Unit, onPlaceFramed: () -> Unit) {
        cancelPlaceTasks()
        queryPolicy.commit(place.title)
        queryFlow.value = place.title
        placeSuggestionsFlow.value = emptyList()
        isSubmittingPlaceFlow.value = false
        onUpdateSearchText(place.title)
        framePlaceOnMap(place)
        focusWeatherOnPlace(place, fallbackName = place.title)
        onPlaceFramed()
    }

    fun onSubmitQuery(query: String, onPlaceFramed: () -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        communitySessionStore.searchTitlesNow(trimmed)
        queryPolicy.commit(trimmed)
        suggestJob?.cancel()
        suggestJob = null
        placeSuggestionsFlow.value = emptyList()
        submitJob?.cancel()
        val region = mapCameraTracker.currentCommunityRegionOrNull()
        isSubmittingPlaceFlow.value = true
        submitJob = viewModelScope.launch {
            val result = mapPlaceSearchSource.resolve(query = trimmed, biasRegion = region)
            isSubmittingPlaceFlow.value = false
            when (result) {
                is MapSearchResult.Found -> {
                    framePlaceOnMap(result.place)
                    focusWeatherOnPlace(result.place, fallbackName = trimmed)
                    onPlaceFramed()
                }
                is MapSearchResult.Failed -> {
                    searchFailureFlow.value = result.failure
                }
            }
        }
    }

    fun onClearSearch() {
        clearSearchInternal()
    }

    fun onDismissSearchFailure() {
        searchFailureFlow.value = null
    }

    private fun schedulePlaceSuggestions(fragment: String) {
        suggestJob?.cancel()
        val region = mapCameraTracker.currentCommunityRegionOrNull()
        suggestJob = viewModelScope.launch {
            delay(PLACE_SUGGEST_DEBOUNCE_MILLIS)
            if (queryFlow.value.trim() != fragment) return@launch
            val suggestions = mapPlaceSearchSource.suggest(query = fragment, biasRegion = region)
            if (queryFlow.value.trim() == fragment) {
                placeSuggestionsFlow.value = suggestions
            }
        }
    }

    private fun framePlaceOnMap(place: MapPlaceSuggestion) {
        val commandId = mapClaimCoordinator.nextCommandId()
        val bounds = place.bounds
        val command = if (bounds != null && !bounds.isSinglePoint) {
            MapCameraCommand.FitBounds(id = commandId, bounds = bounds)
        } else {
            MapCameraCommand.MoveTo(
                id = commandId,
                center = place.coordinate,
                zoom = place.suggestedZoom
            )
        }
        mapClaimCoordinator.requestCameraCommand(
            routeKey = MapClaimCoordinator.ROOT_CAMERA_KEY,
            command = command
        )
    }

    private fun focusWeatherOnPlace(place: MapPlaceSuggestion, fallbackName: String) {
        val coordinate = place.bounds?.center ?: place.coordinate
        val name = place.title.trim().ifEmpty { fallbackName }
        weatherRepository.focusOnPlace(coordinate = coordinate, name = name)
    }

    private fun clearSearchInternal() {
        cancelPlaceTasks()
        queryPolicy.reset()
        queryFlow.value = ""
        placeSuggestionsFlow.value = emptyList()
        isSubmittingPlaceFlow.value = false
        searchFailureFlow.value = null
        hikeSearch.clear()
        communitySessionStore.clearTitleSearch()
    }

    private fun cancelPlaceTasks() {
        suggestJob?.cancel()
        suggestJob = null
        submitJob?.cancel()
        submitJob = null
    }

    private data class SearchActivityState(
        val selectedHikeId: HikeId?,
        val recordingHikeId: HikeId?,
        val walkedHikeId: HikeId?,
        val walkedPhase: TrailWalkPhase?
    )

    private data class HikeMatchProjection(
        val query: String,
        val matchingHikes: List<HikeSummary>,
        val importedByListingId: Map<String, HikeId>
    )

    private data class PlaceSearchProjection(
        val suggestions: List<MapPlaceSuggestion>,
        val isSubmitting: Boolean,
        val failure: MapSearchFailure?
    )

    private data class CommunitySearchProjection(
        val matchingListings: List<CommunityListing>,
        val nearbyListings: List<CommunityListing>,
        val isBrowsing: Boolean
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val PLACE_SUGGEST_DEBOUNCE_MILLIS = 200L
    }
}
