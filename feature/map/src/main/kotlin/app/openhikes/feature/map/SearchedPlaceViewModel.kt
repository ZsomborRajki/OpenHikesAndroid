package app.openhikes.feature.map

import androidx.lifecycle.ViewModel
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPlaceMarker
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.ui.navigation.SearchedPlaceRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel

/**
 * Pins the place the hiker looked up for as long as its sheet is the deepest screen on the back
 * stack, through a [MapClaim] like every other map-owning screen: a screen pushed over the place
 * that owns the map hides the pin, and closing the place takes it away.
 */
@HiltViewModel(assistedFactory = SearchedPlaceViewModel.Factory::class)
class SearchedPlaceViewModel @AssistedInject constructor(
    @Assisted private val route: SearchedPlaceRoute,
    private val mapClaimCoordinator: MapClaimCoordinator
) : ViewModel() {
    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = route,
                depth = INITIAL_CLAIM_DEPTH,
                placeMarker = MapPlaceMarker(
                    coordinate = GeoCoordinate(latitude = route.latitude, longitude = route.longitude),
                    title = route.title
                )
            )
        )
    }

    override fun onCleared() {
        mapClaimCoordinator.releaseClaim(route)
    }

    @AssistedFactory
    interface Factory {
        fun create(route: SearchedPlaceRoute): SearchedPlaceViewModel
    }

    private companion object {
        const val INITIAL_CLAIM_DEPTH = 1
    }
}
