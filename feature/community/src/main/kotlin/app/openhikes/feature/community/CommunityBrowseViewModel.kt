package app.openhikes.feature.community

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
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
 * Active recording or trail-following hike pinned above the Community browse list.
 */
@Immutable
data class ActiveCommunityHikeBanner(
    val hikeId: HikeId?,
    val title: String,
    val distanceMeters: Double,
    val tintHex: String,
    val isRecording: Boolean
)

/**
 * Immutable UI state rendered by [CommunityBrowseScreen].
 */
@Immutable
data class CommunityBrowseUiState(
    val phase: CommunityBrowsePhase = CommunityBrowsePhase.IDLE,
    val listings: List<CommunityListing> = emptyList(),
    val matchingListings: List<CommunityListing> = emptyList(),
    val importedHikesByListingId: Map<String, HikeId> = emptyMap(),
    val areaName: String? = null,
    val isZoomTooWide: Boolean = false,
    val failureOutage: CuratedTrailOutage? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val activeHike: ActiveCommunityHikeBanner? = null
) {
    val hasCuratedListings: Boolean
        get() = listings.any { it.isCurated }

    val hasCuratedMatches: Boolean
        get() = matchingListings.any { it.isCurated }
}

/**
 * ViewModel for the root *Community* tab coordinating [CommunitySessionStore], imported-hike
 * badges, pinned active walks/recordings, zoom-ceiling reactivity, and local title search.
 */
@HiltViewModel
class CommunityBrowseViewModel @Inject constructor(
    private val sessionStore: CommunitySessionStore,
    private val curatedTrailSource: CuratedTrailSource,
    hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    recordingController: RecordingController,
    trailWalkController: TrailWalkController,
    private val mapCameraTracker: MapCameraTracker
) : ViewModel() {
    private val searchQueryFlow = MutableStateFlow("")
    private val matchingListingsFlow = MutableStateFlow<List<CommunityListing>>(emptyList())

    private val importedMapFlow = hikeRepository.hikes
        .map { hikes ->
            val map = LinkedHashMap<String, HikeId>()
            for (hike in hikes) {
                val listingId = hike.importedFromListingId
                if (listingId != null && listingId !in map) {
                    map[listingId] = hike.id
                }
            }
            map
        }
        .distinctUntilChanged()

    private val activeHikeFlow = combine(
        recordingController.state,
        trailWalkController.sessionState,
        hikeRepository.hikes
    ) { recording, walk, hikes ->
        resolveActiveBanner(recording, walk, hikes)
    }.distinctUntilChanged()

    private val distanceUnitFlow = userSettingsRepository.userSettings
        .catch { error -> if (error is IOException) emit(UserSettings()) else throw error }
        .map { it.distanceUnit }
        .distinctUntilChanged()

    val uiState: StateFlow<CommunityBrowseUiState> = combine(
        sessionStore.snapshot,
        matchingListingsFlow,
        importedMapFlow,
        distanceUnitFlow,
        activeHikeFlow
    ) { snapshot, matches, importedMap, distanceUnit, activeHike ->
        CommunityBrowseUiState(
            phase = snapshot.phase,
            listings = snapshot.listings,
            matchingListings = matches,
            importedHikesByListingId = importedMap,
            areaName = snapshot.areaName,
            isZoomTooWide = snapshot.isZoomTooWide,
            failureOutage = snapshot.failureOutage,
            distanceUnit = distanceUnit,
            activeHike = activeHike
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = CommunityBrowseUiState()
    )

    init {
        viewModelScope.launch {
            importedMapFlow.collect { map ->
                sessionStore.updateImportedHikes(map)
            }
        }
        viewModelScope.launch {
            mapCameraTracker.canSearchCommunityArea.collect {
                sessionStore.updateZoomEligibility()
            }
        }
        viewModelScope.launch {
            combine(searchQueryFlow, sessionStore.snapshot.map { it.listings }.distinctUntilChanged()) { query, _ ->
                query
            }.collect { query ->
                val trimmed = query.trim()
                matchingListingsFlow.value = if (trimmed.isEmpty()) {
                    emptyList()
                } else {
                    curatedTrailSource.trailsMatching(trimmed, SEARCH_MATCH_LIMIT).map { it.toListing() }
                }
            }
        }
    }

    fun onStartBrowsing() {
        sessionStore.startBrowsing()
    }

    fun onStopBrowsing() {
        sessionStore.stopBrowsing()
    }

    fun onSearchQueryChanged(query: String) {
        searchQueryFlow.value = query
    }

    fun onRetry() {
        sessionStore.retrySearch()
    }

    fun onSearchThisArea() {
        sessionStore.searchCurrentRegion()
    }

    private fun resolveActiveBanner(
        recording: app.openhikes.core.location.RecordingSessionState,
        walk: app.openhikes.core.location.TrailWalkSessionState,
        hikes: List<HikeSummary>
    ): ActiveCommunityHikeBanner? = when {
        recording.isActive -> {
            val recordingId = recording.sessionId?.let(::HikeId)
            val draft = recordingId?.let { id -> hikes.firstOrNull { it.id == id } }
            ActiveCommunityHikeBanner(
                hikeId = recordingId,
                title = recording.draftTitle?.takeIf(String::isNotBlank) ?: draft?.displayTitle.orEmpty(),
                distanceMeters = draft?.distanceMeters ?: 0.0,
                tintHex = draft?.tintHex ?: app.openhikes.core.model.RouteTint.DEFAULT_HEX,
                isRecording = true
            )
        }
        walk.isWalkActive && walk.walkedHikeId != null -> {
            val hike = hikes.firstOrNull { it.id == walk.walkedHikeId }
            ActiveCommunityHikeBanner(
                hikeId = walk.walkedHikeId,
                title = hike?.displayTitle ?: walk.walkedHikeTitle,
                distanceMeters = hike?.distanceMeters ?: 0.0,
                tintHex = hike?.tintHex ?: "#2E7D32",
                isRecording = false
            )
        }
        else -> null
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SEARCH_MATCH_LIMIT = 25
    }
}
