package app.openhikes.core.data

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.ElevationFetchResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailPlaceCorridorSearch
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailStopLandmarks
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.network.PlaceSquareDataSource
import app.openhikes.core.network.PlaceSquaresAnswer
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What the app's own map data says about a Trail Maker stop: the named place standing there, the
 * path under it, and how high it is.
 *
 * The platform geocoder answers from a network service and, on a hillside, with the postcode a
 * kilometre away. OpenStreetMap knows the hut, the saddle, and the name of the path, and the
 * elevation squares know the height; all three are data the app already keeps on the device.
 *
 * ## Nothing here asks Overpass
 *
 * Places are read from the pre-built place squares alone (a downloaded area's first, then the kept
 * squares, then the tile server under the interactive network policy), never through the
 * `TrailPointSource` whose second answer is an Overpass query. The trail graph is read with
 * [TrailGraphProvider.cachedGraphOnly], which never reaches the network. So a stop put down where
 * neither can answer is simply not named from here.
 */
interface TrailStopGround {
    /** Whether this launch reads anything at all; false keeps a UI test's rows deterministic. */
    val isAvailable: Boolean

    /** The nearest named place within [TrailStopLandmarks.PLACE_REACH_METERS], or `null`. */
    suspend fun placeName(near: GeoCoordinate): String?

    /** Named stops along a drawn route, from place squares alone. */
    suspend fun placesAlong(route: List<RouteCoordinate>): List<TrailPlaceRow>

    /** The path or hiking route the stop is on, and whether the graph that would say was there. */
    suspend fun trail(at: GeoCoordinate): TrailStopTrail

    /** How high the stop stands in meters, or `null` where no height is known. */
    suspend fun height(at: GeoCoordinate): Double?
}

@Singleton
internal class LocalTrailStopGround @Inject constructor(
    private val placeSquares: PlaceSquareDataSource,
    private val trailGraphProvider: TrailGraphProvider,
    private val elevationSource: RouteElevationSource,
    private val launchConfigHolder: LaunchConfigHolder,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : TrailStopGround {
    override val isAvailable: Boolean
        get() = readsMapData || elevationSource.isAvailable

    /**
     * UI tests leave places and the graph dormant, as the place and graph sources do, unless they
     * run the no-signal scenario whose answers come from the downloaded areas a test wrote.
     */
    private val readsMapData: Boolean
        get() {
            val config = launchConfigHolder.current.value
            return !config.isUiTesting || config.readsDownloadedAreasWithNoSignal
        }

    // Places are read whole on the IO dispatcher: the namer asks from the main thread, and the place
    // squares pick out a square's places on the caller's.
    override suspend fun placeName(near: GeoCoordinate): String? {
        if (!readsMapData) return null
        return withContext(ioDispatcher) {
            val area = PlaceSearchArea(center = near, radiusMeters = TrailStopLandmarks.PLACE_REACH_METERS)
            val symbols = TrailPlaceSymbol.entries.toSet()
            val places = when (val answer = placeSquares.placesInBoxes(TrailPointQuery.searchBoxes(area), symbols)) {
                is PlaceSquaresAnswer.Places -> answer.places
                // A square the server could not send may still be kept from an earlier read.
                else -> placeSquares.cachedPlacesNear(area, symbols, CACHED_PLACE_LIMIT)
            }
            TrailStopLandmarks.nearestPlaceName(places, near)
        }
    }

    override suspend fun placesAlong(route: List<RouteCoordinate>): List<TrailPlaceRow> = withContext(ioDispatcher) {
        if (!readsMapData) return@withContext emptyList()
        val symbols = TrailPlaceSymbol.entries.toSet()
        val found = TrailPlaceCorridorSearch.areas(route).flatMap { area ->
            when (val answer = placeSquares.placesInBoxes(TrailPointQuery.searchBoxes(area), symbols)) {
                is PlaceSquaresAnswer.Places -> answer.places
                else -> placeSquares.cachedPlacesNear(area, symbols, TrailPointQuery.MAXIMUM_STORED_RESULTS)
            }
        }
        TrailPlaceCorridorSearch.kept(found.filter { it.name.isNotBlank() }, route, excluding = emptyList())
    }

    override suspend fun trail(at: GeoCoordinate): TrailStopTrail {
        // A launch with no graph at all answers Unnamed: nothing could arrive later to ask again about.
        if (!readsMapData || !trailGraphProvider.isAvailable) return TrailStopTrail.Unnamed
        return when (val graph = trailGraphProvider.cachedGraphOnly(listOf(at))) {
            null -> TrailStopTrail.Unread
            else -> when (val name = withContext(defaultDispatcher) { TrailStopLandmarks.trailName(graph, at) }) {
                null -> TrailStopTrail.Unnamed
                else -> TrailStopTrail.Named(name)
            }
        }
    }

    override suspend fun height(at: GeoCoordinate): Double? {
        if (!elevationSource.isAvailable) return null
        return withContext(ioDispatcher) {
            val answer = elevationSource.heights(listOf(at)) as? ElevationFetchResult.Heights
            answer?.heights?.singleOrNull()?.takeIf { it.isFinite() }
        }
    }

    private companion object {
        const val CACHED_PLACE_LIMIT = 16
    }
}
