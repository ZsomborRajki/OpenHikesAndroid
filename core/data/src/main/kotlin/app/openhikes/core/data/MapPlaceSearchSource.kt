package app.openhikes.core.data

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeNameMatch
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.network.TileNetworkPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher

/**
 * Android geocoder-backed [MapPlaceSearchSource]: every rule of the lookup is [ForwardPlaceLookup]'s,
 * which Trail Maker's stop search shares.
 */
@Singleton
internal class AndroidMapPlaceSearchSource internal constructor(
    context: Context,
    tileNetworkPolicy: TileNetworkPolicy,
    ioDispatcher: CoroutineDispatcher,
    requestTimeoutMillis: Long = GEOCODER_REQUEST_TIMEOUT_MILLIS,
    geocoderBackend: ForwardGeocoderBackend = PlatformForwardGeocoderBackend
) : MapPlaceSearchSource {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        tileNetworkPolicy: TileNetworkPolicy,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        tileNetworkPolicy = tileNetworkPolicy,
        ioDispatcher = ioDispatcher,
        requestTimeoutMillis = GEOCODER_REQUEST_TIMEOUT_MILLIS,
        geocoderBackend = PlatformForwardGeocoderBackend
    )

    private val placeLookup = ForwardPlaceLookup(
        context = context,
        tileNetworkPolicy = tileNetworkPolicy,
        ioDispatcher = ioDispatcher,
        geocoderBackend = geocoderBackend,
        requestTimeoutMillis = requestTimeoutMillis
    )

    override suspend fun suggest(query: String, biasRegion: CommunityMapRegion?): List<MapPlaceSuggestion> =
        when (val answer = placeLookup.find(query, biasRegion, MAX_SUGGESTIONS)) {
            is ForwardPlaceAnswer.Places -> answer.places
            is ForwardPlaceAnswer.Failed -> emptyList()
        }

    override suspend fun resolve(query: String, biasRegion: CommunityMapRegion?): MapSearchResult =
        when (val answer = placeLookup.find(query, biasRegion, MAX_RESOLVE_RESULTS)) {
            is ForwardPlaceAnswer.Places -> answer.places.firstOrNull()?.let { MapSearchResult.Found(it) }
                ?: MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
            is ForwardPlaceAnswer.Failed -> MapSearchResult.Failed(MapSearchFailure(answer.reason))
        }

    private companion object {
        const val MAX_SUGGESTIONS = 6
        const val MAX_RESOLVE_RESULTS = 3
    }
}

/**
 * Production and launch-aware [MapPlaceSearchSource] supplying deterministic Alpine and Budapest
 * place fixtures during UI tests (`ui_test_map_search=seeded|offline|throttled|empty|unavailable`)
 * without touching Android's Geocoder service.
 */
@Singleton
internal class LaunchAwareMapPlaceSearchSource @Inject constructor(
    private val liveSource: AndroidMapPlaceSearchSource,
    private val launchConfigHolder: LaunchConfigHolder
) : MapPlaceSearchSource {
    override suspend fun suggest(query: String, biasRegion: CommunityMapRegion?): List<MapPlaceSuggestion> {
        val config = launchConfigHolder.current.value
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return when (config.mapSearchScenarioName) {
            MapSearchLaunchScenarios.SEEDED -> matchSeededPlaces(trimmed)
            MapSearchLaunchScenarios.OFFLINE,
            MapSearchLaunchScenarios.THROTTLED,
            MapSearchLaunchScenarios.EMPTY,
            MapSearchLaunchScenarios.UNAVAILABLE -> emptyList()
            null -> if (config.isUiTesting) emptyList() else liveSource.suggest(trimmed, biasRegion)
            else -> emptyList()
        }
    }

    override suspend fun resolve(query: String, biasRegion: CommunityMapRegion?): MapSearchResult {
        val config = launchConfigHolder.current.value
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
        return when (config.mapSearchScenarioName) {
            MapSearchLaunchScenarios.SEEDED -> matchSeededPlaces(trimmed).firstOrNull()
                ?.let { MapSearchResult.Found(it) }
                ?: MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
            MapSearchLaunchScenarios.OFFLINE ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE))
            MapSearchLaunchScenarios.THROTTLED ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.THROTTLED))
            MapSearchLaunchScenarios.EMPTY ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
            MapSearchLaunchScenarios.UNAVAILABLE ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.UNAVAILABLE))
            null -> if (config.isUiTesting) {
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
            } else {
                liveSource.resolve(trimmed, biasRegion)
            }
            else -> MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
        }
    }

    private fun matchSeededPlaces(query: String): List<MapPlaceSuggestion> {
        val indices = HikeNameMatch.rankedIndices(SEEDED_PLACES.map { it.title }, query)
        return indices.map { SEEDED_PLACES[it] }
    }

    companion object {
        val SEEDED_PLACES: List<MapPlaceSuggestion> = listOf(
            MapPlaceSuggestion(
                id = "seed-place-berchtesgaden",
                title = "Berchtesgaden",
                subtitle = "Bavaria, Germany",
                coordinate = GeoCoordinate(latitude = 47.6302, longitude = 13.0018),
                bounds = GeoBoundingBox(
                    southLat = 47.600,
                    westLon = 12.960,
                    northLat = 47.660,
                    eastLon = 13.045
                ),
                suggestedZoom = MapPlaceSuggestion.CITY_PLACE_ZOOM
            ),
            MapPlaceSuggestion(
                id = "seed-place-koenigssee",
                title = "Königssee",
                subtitle = "Schönau am Königssee, Bavaria, Germany",
                coordinate = GeoCoordinate(latitude = 47.5504, longitude = 12.9760),
                suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
            ),
            MapPlaceSuggestion(
                id = "seed-place-watzmann",
                title = "Watzmann",
                subtitle = "Berchtesgaden Alps, Germany",
                coordinate = GeoCoordinate(latitude = 47.5546, longitude = 12.9221),
                suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
            ),
            MapPlaceSuggestion(
                id = "seed-place-budapest",
                title = "Budapest",
                subtitle = "Hungary",
                coordinate = GeoCoordinate(latitude = 47.4979, longitude = 19.0402),
                bounds = GeoBoundingBox(
                    southLat = 47.380,
                    westLon = 18.920,
                    northLat = 47.610,
                    eastLon = 19.220
                ),
                suggestedZoom = MapPlaceSuggestion.CITY_PLACE_ZOOM
            ),
            MapPlaceSuggestion(
                id = "seed-place-thumsee",
                title = "Thumsee",
                subtitle = "Bad Reichenhall, Bavaria, Germany",
                coordinate = GeoCoordinate(latitude = 47.7215, longitude = 12.8250),
                suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
            )
        )
    }
}
