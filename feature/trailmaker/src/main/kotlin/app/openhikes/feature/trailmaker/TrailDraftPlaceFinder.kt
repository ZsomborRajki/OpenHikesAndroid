package app.openhikes.feature.trailmaker

import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointRanking
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where Trail Maker's *Search This Area* asks, and where its pins and pill go: the place source
 * *Places Around Trail* already asks (place squares first, then Overpass under the app's network
 * policy), the map's place pins keyed by the deepest screen, the camera the area is read from, and,
 * with the *Photos* chip on, the Wikimedia Commons source shared with *Community trails* and
 * the directory for its downloads.
 */
class TrailMakerPlaceSources @Inject constructor(
    val trailPointSource: TrailPointSource,
    val overlayState: TrailPlacesOverlayState,
    val cameraTracker: MapCameraTracker,
    val commonsPhotoSource: CommonsPhotoSource,
    val photoStaging: TrailDraftPhotoStaging
)

/**
 * What the last *Search This Area* in Trail Maker has to say for itself. An area with nothing
 * mapped in it is not a failure, and is told apart from one that could not be asked: offline, held
 * back by Data Saver, or refused by a busy or unreachable OpenStreetMap.
 */
enum class TrailPlaceSearchNotice {
    NOTHING_HERE,

    /**
     * OpenStreetMap answered, and every place it named is one the drawing already holds: not
     * [NOTHING_HERE], which would send the hiker elsewhere for places whose pins are on the map.
     */
    EVERYTHING_HELD,
    OFFLINE,
    DATA_SAVER,
    RATE_LIMITED,
    UNAVAILABLE,

    /**
     * The photo search with the *Photos* chip could not be asked: offline, under Data Saver,
     * Wikimedia Commons asked us to wait, or it could not be reached. Said of photos and Commons,
     * not of OpenStreetMap, which may have answered the same tap.
     */
    PHOTOS_OFFLINE,
    PHOTOS_DATA_SAVER,
    PHOTOS_RATE_LIMITED,
    PHOTOS_UNAVAILABLE
}

/**
 * *Search This Area* in Trail Maker: one tap, one request, never a pan.
 *
 * Nothing is asked until the hiker taps, and a second tap while one is out is refused rather than
 * queued, as on iOS: Overpass allows a handful of requests per address, and the maker already
 * spends one per leg. The area is read from the camera when the tap lands, so a pan while the
 * answer is out neither cancels it nor asks again; the answer is for the area that was asked about.
 *
 * A refused search (offline, Data Saver, a busy server) still offers what this device already holds
 * of the area, as *Places Around Trail* does, and says it was refused. At most
 * [TrailPointQuery.MAXIMUM_RESULTS] are kept from one answer, those nearest the line, or the middle
 * of the area before there is one, and none already found.
 */
internal class TrailDraftPlaceFinder(
    private val scope: CoroutineScope,
    private val sources: TrailMakerPlaceSources,
    private val defaultDispatcher: CoroutineDispatcher,
    private val routeProvider: () -> List<RouteCoordinate>,
    private val foundProvider: () -> List<TrailPoint>,
    private val onFound: (List<TrailPoint>) -> Unit,
    private val onStateChanged: () -> Unit
) {
    private var job: Job? = null

    var isSearching: Boolean = false
        private set

    var notice: TrailPlaceSearchNotice? = null
        private set

    /** Whether this launch can ask at all. False for UI tests that leave place search dormant. */
    val isAvailable: Boolean
        get() = sources.trailPointSource.isAvailable

    /**
     * Asks about the area on the map now for [symbols]. Answers whether a request went out: none
     * while one is out, with no kind switched on, or with the map too wide to ask about.
     */
    fun searchVisibleArea(
        symbols: Set<TrailPlaceSymbol>,
        area: PlaceSearchArea? = sources.cameraTracker.currentSearchableArea()
    ): Boolean {
        val asks = !isSearching && isAvailable && symbols.isNotEmpty() && area != null
        if (asks) {
            isSearching = true
            notice = null
            onStateChanged()
            job = scope.launch {
                val source = sources.trailPointSource
                val (found, outage) = when (val result = source.places(area, symbols)) {
                    is TrailPointSearchResult.Places -> result.places to null
                    is TrailPointSearchResult.Failed ->
                        source.cachedPlaces(area, symbols, TrailPointQuery.MAXIMUM_STORED_RESULTS) to result.outage
                }
                val route = routeProvider()
                val held = foundProvider()
                val offered = withContext(defaultDispatcher) {
                    TrailPointRanking.offered(found = found, route = route, area = area, excluding = held)
                }
                isSearching = false
                notice = outage?.toNotice() ?: when {
                    found.isEmpty() -> TrailPlaceSearchNotice.NOTHING_HERE
                    offered.isEmpty() -> TrailPlaceSearchNotice.EVERYTHING_HELD
                    else -> null
                }
                onFound(offered)
                onStateChanged()
            }
        }
        return asks
    }

    /** Forgets what the last search said, for a tap that does not ask for places. */
    fun forgetNotice() {
        notice = null
    }

    /** Withdraws a search still out: on save, on leaving, and when the screen goes. */
    fun cancel() {
        job?.cancel()
        job = null
        isSearching = false
        notice = null
    }

    private fun PlaceSearchOutage.toNotice(): TrailPlaceSearchNotice = when (this) {
        PlaceSearchOutage.OFFLINE -> TrailPlaceSearchNotice.OFFLINE
        PlaceSearchOutage.DATA_SAVER -> TrailPlaceSearchNotice.DATA_SAVER
        PlaceSearchOutage.RATE_LIMITED -> TrailPlaceSearchNotice.RATE_LIMITED
        PlaceSearchOutage.UNAVAILABLE -> TrailPlaceSearchNotice.UNAVAILABLE
    }
}
