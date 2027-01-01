package app.openhikes.feature.places

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.NearbyPlaceSuggestions
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.model.UserSettings
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A mapped place where the hiker stands. One already [isOnHike] is listed but not offered again. */
@Immutable
data class RecordingPlaceSuggestionItem(
    val place: TrailPoint,
    val distanceMeters: Double,
    val isOnHike: Boolean = false
)

@Immutable
data class RecordingAddPlaceUiState(
    val coordinate: GeoCoordinate? = null,
    val canFindNearby: Boolean = false,
    val canSearchMappedHere: Boolean = false,
    val isSearching: Boolean = false,
    val suggestions: List<RecordingPlaceSuggestionItem> = emptyList(),
    val outage: PlaceSearchOutage? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val showSaveRefusal: Boolean = false,
    val openedPlaceId: String? = null,
    val showPlacesNearbyTip: Boolean = false
) {
    /** Whether the list has a place to add, and not only ones the hike has. */
    val offersPlace: Boolean
        get() = suggestions.any { !it.isOnHike }
}

@HiltViewModel(assistedFactory = RecordingAddPlaceViewModel.Factory::class)
class RecordingAddPlaceViewModel @AssistedInject constructor(
    @Assisted("hikeId") rawHikeId: String,
    @Assisted("lat") latitude: Double?,
    @Assisted("lon") longitude: Double?,
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val firstRunTipsRepository: FirstRunTipsRepository,
    private val trailPointSource: TrailPointSource
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("hikeId") rawHikeId: String,
            @Assisted("lat") latitude: Double?,
            @Assisted("lon") longitude: Double?
        ): RecordingAddPlaceViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    val coordinate: GeoCoordinate? = if (latitude != null && longitude != null) {
        GeoCoordinate(latitude, longitude)
    } else {
        null
    }

    private val localState = MutableStateFlow(
        RecordingAddPlaceUiState(
            coordinate = coordinate,
            canFindNearby = trailPointSource.isAvailable,
            canSearchMappedHere = trailPointSource.isAvailable && coordinate != null,
            // From the first frame, or the screen would open saying that nothing is mapped here.
            isSearching = trailPointSource.isAvailable && coordinate != null
        )
    )
    private val found = MutableStateFlow<List<TrailPoint>>(emptyList())

    val uiState: StateFlow<RecordingAddPlaceUiState> = combine(
        localState,
        found,
        hikeRepository.observeHike(hikeId).map { it?.places.orEmpty() }.distinctUntilChanged(),
        userSettingsRepository.userSettings.catch { ex ->
            if (ex is IOException) emit(UserSettings()) else throw ex
        },
        firstRunTipsRepository.state
    ) { state, found, held, settings, tipsState ->
        state.copy(
            suggestions = suggestionItems(found, held),
            distanceUnit = settings.distanceUnit,
            showPlacesNearbyTip = state.canFindNearby &&
                tipsState.currentRecordingTip == FirstRunTip.PLACES_NEARBY
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = localState.value.copy(
            showPlacesNearbyTip = localState.value.canFindNearby &&
                firstRunTipsRepository.state.value.currentRecordingTip == FirstRunTip.PLACES_NEARBY
        )
    )

    init {
        firstRunTipsRepository.markUsed(FirstRunTip.ADD_PLACE)
        loadSuggestions()
    }

    fun onPickSuggestion(place: TrailPoint) {
        viewModelScope.launch {
            val result = hikeRepository.addPlace(hikeId, place)
            if (result.isFailure) {
                localState.update { it.copy(showSaveRefusal = true) }
                return@launch
            }
            val hike = hikeRepository.observeHike(hikeId).first()
            val targetId = hike?.places?.firstOrNull { held ->
                val osm = place.osm
                val other = held.osm
                held.id == place.id || (osm != null && other != null && osm.isSameElement(other))
            }?.id
            if (targetId != null) {
                localState.update { it.copy(openedPlaceId = targetId) }
            }
        }
    }

    fun onDismissSaveRefusal() {
        localState.update { it.copy(showSaveRefusal = false) }
    }

    fun consumeOpenedPlace() {
        localState.update { it.copy(openedPlaceId = null) }
    }

    fun onOpenPlacesNearby() {
        firstRunTipsRepository.markUsed(FirstRunTip.PLACES_NEARBY)
    }

    fun onDismissPlacesNearbyTip() {
        firstRunTipsRepository.dismiss(FirstRunTip.PLACES_NEARBY)
    }

    private fun loadSuggestions() {
        val here = coordinate ?: return
        if (!trailPointSource.isAvailable) return
        val area = NearbyPlaceSuggestions.area(here)
        viewModelScope.launch {
            // Suggestions offer every kind, whatever the search screens' filters hide.
            val everyKind = TrailPlaceSymbol.entries.toSet()
            found.value = trailPointSource.cachedPlaces(area, everyKind, TrailPointQuery.MAXIMUM_STORED_RESULTS)
            when (val live = trailPointSource.places(area, everyKind)) {
                is TrailPointSearchResult.Places -> {
                    found.value = live.places
                    localState.update { it.copy(isSearching = false) }
                }
                is TrailPointSearchResult.Failed -> {
                    localState.update { it.copy(isSearching = false, outage = live.outage) }
                }
            }
        }
    }

    private fun suggestionItems(found: List<TrailPoint>, held: List<TrailPoint>): List<RecordingPlaceSuggestionItem> {
        val here = coordinate ?: return emptyList()
        return NearbyPlaceSuggestions.suggestions(found, here, held).map { entry ->
            val place = entry.row.place
            RecordingPlaceSuggestionItem(
                place = place,
                distanceMeters = RouteGeometry.distanceMeters(here, place.coordinate),
                isOnHike = entry.isAdded
            )
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
