package app.openhikes.core.map

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherSubject
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Route line rendered for a Community trail on the live map (faded when listed, full strength when
 * previewed).
 */
@Immutable
data class MapCommunityRouteItem(
    val listingId: String,
    val coordinates: List<GeoCoordinate>,
    val tintHex: String,
    val isPreviewed: Boolean
)

/**
 * Trailhead signpost pin rendered for a Community trail on the live map.
 */
@Immutable
data class MapCommunityPinItem(
    val listingId: String,
    val title: String,
    val coordinate: GeoCoordinate,
    val tintHex: String,
    val isImported: Boolean,
    val spokenLabel: String
)

/**
 * Single or clustered area Wikimedia Commons photograph pin rendered on the Community map.
 */
@Immutable
data class MapCommonsPhotoPinItem(
    val groupId: String,
    val coordinate: GeoCoordinate,
    val coverFilePath: String?,
    val count: Int,
    val spokenLabel: String
) {
    val isGroup: Boolean
        get() = count > 1
}

/**
 * Floating *Search This Area* pill and optional dismissible notice banner shown over the map while
 * *Community trails* is on.
 */
@Immutable
data class MapCommunitySearchPillState(
    val isVisible: Boolean = false,
    val isSearching: Boolean = false,
    val isEnabled: Boolean = true,
    val notice: CuratedTrailNotice? = null
)

/**
 * Full Community map rendering snapshot isolated from root shell chrome recompositions.
 */
@Immutable
data class MapCommunityOverlay(
    val routes: List<MapCommunityRouteItem> = emptyList(),
    val pins: List<MapCommunityPinItem> = emptyList(),
    val areaPhotoGroups: List<MapCommonsPhotoPinItem> = emptyList(),
    val searchPill: MapCommunitySearchPillState? = null,
    /** A title search can open a preview outside the area that supplied [pins]. */
    val previewWeather: WeatherSubject.Place? = null
) {
    val hasVisibleContent: Boolean
        get() = routes.isNotEmpty() || pins.isNotEmpty() || areaPhotoGroups.isNotEmpty()
}

/**
 * Navigation target requested by tapping a Community pin, route line, or area photo pin on the map.
 */
sealed interface CommunityMapNavigationEvent {
    val token: Long

    data class OpenPreview(override val token: Long, val listingId: String) : CommunityMapNavigationEvent

    data class OpenSavedHike(override val token: Long, val hikeId: HikeId) : CommunityMapNavigationEvent

    data class OpenCommonsPhoto(override val token: Long, val photoId: String) : CommunityMapNavigationEvent

    data class OpenCommonsPhotoGroup(override val token: Long, val groupId: String) : CommunityMapNavigationEvent
}

/**
 * Callbacks delivering Community pin/route/area-photo/search-pill taps back to the Community
 * session controller.
 */
interface CommunityMapInteractionHandler {
    fun onTapCommunityPin(listingId: String) = Unit

    fun onTapCommunityRoute(listingId: String) = Unit

    fun onTapAreaPhotoPin(groupId: String) = Unit

    fun onTapSearchThisArea() = Unit

    fun onDismissNotice() = Unit
}

/**
 * Isolated state holder publishing Community routes, trailhead pins, area Wikimedia Commons photo
 * pins, floating *Search This Area* pill state, and map-triggered navigation requests without
 * forcing root screen recompositions. A navigation request is the hiker's newest choice from the tap
 * on, before the shell has opened it; see [MapFocusGate.noteChoice].
 */
@Singleton
class CommunityOverlayState @Inject constructor(private val mapFocusGate: MapFocusGate) {
    /** For a map nothing else waits to take over, with a gate of its own. */
    constructor() : this(MapFocusGate())

    private val overlayFlow = MutableStateFlow<MapCommunityOverlay?>(null)
    private val navigationEventFlow = MutableStateFlow<CommunityMapNavigationEvent?>(null)
    private var nextEventToken = 0L

    @Volatile
    var interactionHandler: CommunityMapInteractionHandler? = null
        private set

    val overlay: StateFlow<MapCommunityOverlay?> = overlayFlow.asStateFlow()
    val navigationEvent: StateFlow<CommunityMapNavigationEvent?> = navigationEventFlow.asStateFlow()

    fun setOverlay(overlay: MapCommunityOverlay?, handler: CommunityMapInteractionHandler? = interactionHandler) {
        interactionHandler = handler
        overlayFlow.value = overlay
    }

    fun emitNavigation(builder: (Long) -> CommunityMapNavigationEvent) {
        mapFocusGate.noteChoice()
        nextEventToken += 1L
        navigationEventFlow.value = builder(nextEventToken)
    }

    fun consumeNavigation(token: Long) {
        if (navigationEventFlow.value?.token == token) {
            navigationEventFlow.value = null
        }
    }

    fun clear() {
        interactionHandler = null
        overlayFlow.value = null
    }
}
