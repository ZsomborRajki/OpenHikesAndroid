package app.openhikes.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CommunityQueryPolicy
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeLineSketchCache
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
import app.openhikes.core.model.outlinesByHike
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.feature.hikes.activityUnderWay
import app.openhikes.feature.map.MapSearchUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What a submitted search for [query] came back with, and the moment it was submitted ([focus]).
 * Compared by identity, so the same place found twice is two answers.
 */
internal class PlaceSearchAnswer(val query: String, val result: MapSearchResult, val focus: MapFocusToken)

/**
 * Coordinates Unified Map Search across personal hikes ([HikeSearch]), OpenStreetMap waymarked
 * trails ([CommunitySessionStore] title search), and region-biased place search
 * ([MapPlaceSearchSource]), framing selected places on the map and focusing [WeatherRepository].
 *
 * A submitted search can be answered long after the hiker has moved on, whether or not it was
 * cancelled. Its answer waits in [placeSearchAnswer] for the home screen, and opens a place or says
 * why there is none only if [MapFocusGate] says nothing newer has happened since; see
 * [onPlaceSearchAnswered]. A lookup the hiker has moved on from is cancelled as soon as the gate
 * says so, so it never goes on to ask the network a second time.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@HiltViewModel
class HomeSearchViewModel @Inject constructor(
    hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val mapFocusGate: MapFocusGate,
    private val communitySessionStore: CommunitySessionStore,
    private val mapPlaceSearchSource: MapPlaceSearchSource,
    private val mapCameraTracker: MapCameraTracker,
    private val weatherRepository: WeatherRepository,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    private val hikeSearch = HikeSearch()
    private val queryPolicy = SearchQueryPolicy()
    private val queryFlow = MutableStateFlow("")
    private val placeSuggestionsFlow = MutableStateFlow(PlaceSuggestionSnapshot())
    private val isSubmittingPlaceFlow = MutableStateFlow(false)
    private val searchFailureFlow = MutableStateFlow<MapSearchFailure?>(null)
    private val placeSearchAnswerFlow = MutableStateFlow<PlaceSearchAnswer?>(null)

    /**
     * A submitted search's answer until the home screen takes it with [onPlaceSearchAnswered]. Held
     * as state, not handed to the screen that submitted, which a rotation may have replaced.
     */
    internal val placeSearchAnswer: StateFlow<PlaceSearchAnswer?> = placeSearchAnswerFlow.asStateFlow()

    private var suggestJob: Job? = null
    private var submitJob: Job? = null
    private var suggestGeneration: Long = 0L
    private var suggestionGesture: Long? = null
    private var submitGeneration: Long = 0L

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
        queryFlow,
        placeSuggestionsFlow,
        isSubmittingPlaceFlow,
        searchFailureFlow
    ) { query, snapshot, isSubmitting, failure ->
        val trimmedQuery = query.trim()
        val activeSuggestions = if (snapshot.key?.query == trimmedQuery) snapshot.suggestions else emptyList()
        PlaceSearchProjection(
            suggestions = activeSuggestions,
            isSubmitting = isSubmitting,
            failure = failure
        )
    }

    /**
     * An empty query matches nothing, whatever [communitySessionStore] holds: it lives as long as the
     * process, so it may still hold the trails that an activity closed by now was looking for. Once a
     * name is typed, the store itself drops the trails of any other.
     */
    private val communityStateFlow = combine(
        queryFlow,
        communitySessionStore.matchingListings,
        communitySessionStore.snapshot
    ) { query, matching, snapshot ->
        CommunitySearchProjection(
            matchingListings = if (query.isBlank()) emptyList() else matching,
            nearbyListings = snapshot.listings,
            isBrowsing = snapshot.isBrowsing
        )
    }

    val uiState: StateFlow<MapSearchUiState> = combine(
        hikeMatchesFlow,
        communityStateFlow,
        placeStateFlow,
        combine(distanceUnitFlow, libraryStorage.unavailability(), ::Pair),
        activityFlow
    ) { hikeMatches, community, places, (distanceUnit, isLibraryUnavailable), activity ->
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
            searchFailure = places.failure,
            isLibraryUnavailable = isLibraryUnavailable
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = MapSearchUiState()
    )

    private val lineSketches = HikeLineSketchCache.forLibrary()

    /**
     * Each matching hike's row line, fitted off the main thread from the library's map outlines
     * and kept apart from [uiState] so a line landing redraws only its own row's tile.
     */
    val rowLines: StateFlow<Map<HikeId, HikeLineSketch>> = hikeRepository.libraryLines
        .map { lines -> lineSketches.sketches(lines.outlinesByHike()) }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyMap()
        )

    /**
     * Each Community result's row line, keyed by listing id: fitted where the listings are held
     * ([CommunitySessionStore.rowLines]), never by a row.
     */
    val communityRowLines: StateFlow<Map<String, HikeLineSketch>> = communitySessionStore.rowLines

    fun onQueryChanged(query: String) {
        if (queryFlow.value == query) return
        queryFlow.value = query
        communitySessionStore.scheduleTitleSearch(query)
        when (val action = queryPolicy.action(query)) {
            SearchQueryAction.Cancel -> {
                cancelPlaceTasks()
                clearPlaceSuggestions()
                searchFailureFlow.value = null
            }
            SearchQueryAction.Ignore -> Unit
            is SearchQueryAction.Request -> {
                cancelSubmitTask()
                searchFailureFlow.value = null
                schedulePlaceSuggestions(action.fragment)
            }
        }
    }

    /**
     * The hiker opened or left the search field. [isTakenOver] is when a search already open only
     * moved here from the other layout's field, as it does when the phone turns. Its trails have been
     * asked for, and asking again would not be recognized as the same question: the new layout leaves
     * another part of the map in sight, which reads as a map the hiker has moved.
     */
    fun onSearchFocusChanged(focused: Boolean, currentQuery: String, isTakenOver: Boolean = false) {
        if (focused) {
            val trimmed = currentQuery.trim()
            if (trimmed.isNotEmpty()) {
                val isAskedFor = isTakenOver && queryFlow.value == currentQuery
                if (queryFlow.value != currentQuery) {
                    queryFlow.value = currentQuery
                }
                if (!isAskedFor) communitySessionStore.searchTitlesNow(trimmed)
                val continuesSearch = isAskedFor && suggestionGesture == mapCameraTracker.gestureRevision
                if (queryPolicy.committedQuery == null && !continuesSearch) {
                    schedulePlaceSuggestions(trimmed)
                }
            }
        } else if (currentQuery.isBlank()) {
            cancelSuggestTask()
            hikeSearch.clear()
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
        cancelPlaceTasks()
        val savedId = uiState.value.importedHikesByListingId[listing.id]
        if (savedId != null) {
            onOpenSavedHike(savedId)
        } else {
            onOpenPreview(listing.id)
        }
    }

    /**
     * Frames [place] on the map and hands it to [onPlaceFramed], which opens its sheet and pin.
     */
    fun onSelectPlace(
        place: MapPlaceSuggestion,
        onUpdateSearchText: (String) -> Unit,
        onPlaceFramed: (MapPlaceSuggestion) -> Unit
    ) {
        cancelPlaceTasks()
        queryPolicy.commit(place.title)
        queryFlow.value = place.title
        clearPlaceSuggestions()
        searchFailureFlow.value = null
        onUpdateSearchText(place.title)
        framePlaceOnMap(place)
        focusWeatherOnPlace(place, fallbackName = place.title)
        onPlaceFramed(place)
    }

    /** Resolves [query] to a single place, or the reason there is none, in [placeSearchAnswer]. */
    fun onSubmitQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        queryFlow.value = query
        communitySessionStore.searchTitlesNow(trimmed)
        queryPolicy.commit(trimmed)
        cancelPlaceTasks()
        clearPlaceSuggestions()
        searchFailureFlow.value = null
        val token = submitGeneration
        val focus = mapFocusGate.claim(underWay())
        val region = mapCameraTracker.currentCommunityRegionOrNull()
        isSubmittingPlaceFlow.value = true
        submitJob = viewModelScope.launch {
            val movedOn = launch {
                combine(mapFocusGate.revision, recordingController.state, trailWalkController.sessionState) { _, _, _ ->
                    mapFocusGate.holds(focus, underWay())
                }.first { holds -> !holds }
                cancelSubmitTask()
            }
            val result = try {
                mapPlaceSearchSource.resolve(query = trimmed, biasRegion = region)
            } finally {
                movedOn.cancel()
                if (submitGeneration == token) {
                    isSubmittingPlaceFlow.value = false
                }
            }
            if (submitGeneration == token) {
                placeSearchAnswerFlow.value = PlaceSearchAnswer(query = trimmed, result = result, focus = focus)
            }
        }
    }

    /**
     * Takes the answer in [placeSearchAnswer]: frames the place found and hands it to
     * [onPlaceFramed], or shows why none was. A place the geocoder left unnamed takes the hiker's
     * own words as its name. An answer the hiker has moved on from is dropped without a word: they
     * opened or started something, left the search, or typed on.
     */
    internal fun onPlaceSearchAnswered(onPlaceFramed: (MapPlaceSuggestion) -> Unit) {
        val answer = placeSearchAnswerFlow.value ?: return
        placeSearchAnswerFlow.value = null
        if (queryFlow.value.trim() != answer.query || !mapFocusGate.holds(answer.focus, underWay())) return
        when (val result = answer.result) {
            is MapSearchResult.Found -> {
                framePlaceOnMap(result.place)
                focusWeatherOnPlace(result.place, fallbackName = answer.query)
                onPlaceFramed(result.place.copy(title = result.place.title.trim().ifEmpty { answer.query }))
            }
            is MapSearchResult.Failed -> searchFailureFlow.value = result.failure
        }
    }

    fun onClearSearch() {
        clearSearchInternal()
    }

    fun onDismissSearchFailure() {
        searchFailureFlow.value = null
    }

    private fun underWay() = activityUnderWay(recordingController.state.value, trailWalkController.sessionState.value)

    private fun schedulePlaceSuggestions(fragment: String) {
        val initialRegion = mapCameraTracker.currentCommunityRegionOrNull()
        if (placeSuggestionsFlow.value.key?.matches(fragment, initialRegion) == true) {
            suggestionGesture = mapCameraTracker.gestureRevision
            return
        }
        cancelSuggestTask()
        clearPlaceSuggestions()
        val token = suggestGeneration
        val gesture = mapCameraTracker.gestureRevision
        suggestionGesture = gesture
        suggestJob = viewModelScope.launch {
            delay(PLACE_SUGGEST_DEBOUNCE_MILLIS)
            if (suggestGeneration != token || queryFlow.value.trim() != fragment) return@launch
            val requestRegion = mapCameraTracker.currentCommunityRegionOrNull()
            val suggestions = mapPlaceSearchSource.suggest(query = fragment, biasRegion = requestRegion)
            val stillCurrent = suggestGeneration == token &&
                queryFlow.value.trim() == fragment &&
                gesture == mapCameraTracker.gestureRevision
            if (stillCurrent) {
                placeSuggestionsFlow.value = PlaceSuggestionSnapshot(
                    key = if (suggestions.isNotEmpty()) {
                        PlaceSuggestionKey(query = fragment, region = requestRegion)
                    } else {
                        null
                    },
                    suggestions = suggestions
                )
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
        clearPlaceSuggestions()
        searchFailureFlow.value = null
        hikeSearch.clear()
        communitySessionStore.clearTitleSearch()
    }

    private fun clearPlaceSuggestions() {
        placeSuggestionsFlow.value = PlaceSuggestionSnapshot()
    }

    private fun cancelSuggestTask() {
        suggestionGesture = null
        suggestGeneration += 1L
        suggestJob?.cancel()
        suggestJob = null
    }

    private fun cancelSubmitTask() {
        submitGeneration += 1L
        submitJob?.cancel()
        submitJob = null
        isSubmittingPlaceFlow.value = false
        placeSearchAnswerFlow.value = null
    }

    private fun cancelPlaceTasks() {
        cancelSuggestTask()
        cancelSubmitTask()
    }

    private data class PlaceSuggestionKey(val query: String, val region: CommunityMapRegion?) {
        fun matches(otherQuery: String, otherRegion: CommunityMapRegion?): Boolean =
            query == otherQuery && CommunityQueryPolicy.isEquivalentRegion(region, otherRegion)
    }

    private data class PlaceSuggestionSnapshot(
        val key: PlaceSuggestionKey? = null,
        val suggestions: List<MapPlaceSuggestion> = emptyList()
    )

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
