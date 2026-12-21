package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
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
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal interface ForwardGeocoderBackend {
    fun isPresent(): Boolean

    fun lookup(
        context: Context,
        locale: Locale,
        query: String,
        maxResults: Int,
        bounds: GeoBoundingBox?,
        listener: Geocoder.GeocodeListener
    )
}

internal object PlatformForwardGeocoderBackend : ForwardGeocoderBackend {
    override fun isPresent(): Boolean = Geocoder.isPresent()

    override fun lookup(
        context: Context,
        locale: Locale,
        query: String,
        maxResults: Int,
        bounds: GeoBoundingBox?,
        listener: Geocoder.GeocodeListener
    ) {
        val geocoder = Geocoder(context, locale)
        if (bounds != null && !bounds.isSinglePoint) {
            geocoder.getFromLocationName(
                query,
                maxResults,
                bounds.southLat,
                bounds.westLon,
                bounds.northLat,
                bounds.eastLon,
                listener
            )
        } else {
            geocoder.getFromLocationName(query, maxResults, listener)
        }
    }
}

/**
 * Android [Geocoder]-backed [MapPlaceSearchSource] honoring [TileNetworkPolicy], biasing lookups
 * to the settled map viewport with a global fallback so distant exact matches remain reachable.
 */
@Singleton
internal class AndroidMapPlaceSearchSource internal constructor(
    private val context: Context,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val ioDispatcher: CoroutineDispatcher,
    private val requestTimeoutMillis: Long = GEOCODER_REQUEST_TIMEOUT_MILLIS,
    private val geocoderBackend: ForwardGeocoderBackend = PlatformForwardGeocoderBackend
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

    override suspend fun suggest(query: String, biasRegion: CommunityMapRegion?): List<MapPlaceSuggestion> {
        val trimmed = query.trim()
        val canQuery = trimmed.isNotEmpty() &&
            geocoderBackend.isPresent() &&
            tileNetworkPolicy.allowsGeocoderLookup()
        if (!canQuery) return emptyList()
        return withContext(ioDispatcher) {
            when (val outcome = runForwardSearch(trimmed, biasRegion, MAX_SUGGESTIONS)) {
                is ForwardOutcome.Results -> outcome.places
                is ForwardOutcome.Error -> emptyList()
            }
        }
    }

    override suspend fun resolve(query: String, biasRegion: CommunityMapRegion?): MapSearchResult {
        val trimmed = query.trim()
        return when {
            trimmed.isEmpty() -> MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
            !tileNetworkPolicy.allowsGeocoderLookup() ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE))
            !geocoderBackend.isPresent() ->
                MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.UNAVAILABLE))
            else -> withContext(ioDispatcher) {
                when (val outcome = runForwardSearch(trimmed, biasRegion, MAX_RESOLVE_RESULTS)) {
                    is ForwardOutcome.Results -> outcome.places.firstOrNull()?.let { MapSearchResult.Found(it) }
                        ?: MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS))
                    is ForwardOutcome.Error -> MapSearchResult.Failed(MapSearchFailure(outcome.reason))
                }
            }
        }
    }

    private suspend fun runForwardSearch(
        query: String,
        biasRegion: CommunityMapRegion?,
        maxResults: Int
    ): ForwardOutcome {
        val locale = Locale.getDefault()
        val biasBounds = biasRegion?.let(::toGeocoderBounds)
        val firstPass = queryForward(locale, query, biasBounds, maxResults)
        return when (firstPass) {
            is ForwardOutcome.Error -> firstPass
            is ForwardOutcome.Results -> if (firstPass.places.isNotEmpty() || biasBounds == null) {
                firstPass
            } else {
                // Global fallback mirrors iOS `.default` regionPriority: visible map ranks first
                // without fencing out a distant destination the hiker is about to drive to.
                queryForward(locale, query, bounds = null, maxResults = maxResults)
            }
        }
    }

    private suspend fun queryForward(
        locale: Locale,
        query: String,
        bounds: GeoBoundingBox?,
        maxResults: Int
    ): ForwardOutcome {
        val answer = tileNetworkPolicy.requestGeocoder(requestTimeoutMillis) { listener ->
            geocoderBackend.lookup(context, locale, query, maxResults, bounds, listener)
        }
        return when (answer) {
            is GeocoderAnswer.Addresses -> ForwardOutcome.Results(
                answer.values.mapIndexedNotNull { index, address -> address.toPlaceSuggestionOrNull(index) }
            )
            is GeocoderAnswer.Error -> ForwardOutcome.Error(classifyGeocoderError(answer.message))
            GeocoderAnswer.NetworkDenied -> ForwardOutcome.Error(MapSearchFailureReason.OFFLINE)
        }
    }

    private fun Address.toPlaceSuggestionOrNull(index: Int): MapPlaceSuggestion? {
        val title = if (hasLatitude() && hasLongitude()) {
            HikeTitle.bounded(featureName)
                ?: HikeTitle.bounded(thoroughfare)
                ?: HikeTitle.bounded(locality)
                ?: HikeTitle.bounded(adminArea)
                ?: HikeTitle.bounded(countryName)
                ?: HikeTitle.bounded(getAddressLine(0))
        } else {
            null
        }
        return title?.let { resolvedTitle ->
            val fullLine = formatFullAddress(this).orEmpty()
            val subtitle = if (fullLine.equals(resolvedTitle, ignoreCase = true)) "" else fullLine
            val coordinate = GeoCoordinate(latitude = latitude, longitude = longitude)
            MapPlaceSuggestion(
                id = "place-$index-${coordinate.latitude}-${coordinate.longitude}",
                title = resolvedTitle,
                subtitle = subtitle,
                coordinate = coordinate,
                suggestedZoom = suggestedZoomFor(this)
            )
        }
    }

    private fun suggestedZoomFor(address: Address): Double = when {
        !address.thoroughfare.isNullOrBlank() || !address.subThoroughfare.isNullOrBlank() ->
            MapPlaceSuggestion.STREET_PLACE_ZOOM
        !address.featureName.isNullOrBlank() &&
            address.featureName != address.locality &&
            address.featureName != address.adminArea &&
            address.featureName != address.countryName -> MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
        !address.locality.isNullOrBlank() || !address.subAdminArea.isNullOrBlank() ->
            MapPlaceSuggestion.CITY_PLACE_ZOOM
        !address.adminArea.isNullOrBlank() -> MapPlaceSuggestion.REGION_PLACE_ZOOM
        !address.countryName.isNullOrBlank() -> MapPlaceSuggestion.COUNTRY_PLACE_ZOOM
        else -> MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
    }

    private fun formatFullAddress(address: Address): String? = HikeTitle.bounded(address.getAddressLine(0))
        ?: HikeTitle.bounded(
            listOfNotNull(
                address.thoroughfare?.takeIf { it.isNotBlank() },
                address.locality?.takeIf { it.isNotBlank() },
                address.adminArea?.takeIf { it.isNotBlank() && it != address.locality },
                address.countryName?.takeIf { it.isNotBlank() }
            ).joinToString(", ")
        )

    private sealed interface ForwardOutcome {
        data class Results(val places: List<MapPlaceSuggestion>) : ForwardOutcome

        data class Error(val reason: MapSearchFailureReason) : ForwardOutcome
    }

    companion object {
        private const val MAX_SUGGESTIONS = 6
        private const val MAX_RESOLVE_RESULTS = 3
        private const val MAX_LATITUDE = 85.0
        private const val MAX_LONGITUDE = 180.0
        private const val HALF = 2.0

        private val NO_RESULTS_KEYWORDS = listOf("not found", "no result")
        private val OFFLINE_KEYWORDS = listOf(
            "offline",
            "network",
            "timed out",
            "timeout",
            "unreachable",
            "unknown host",
            "no address",
            "grpc"
        )
        private val THROTTLED_KEYWORDS = listOf("throttle", "quota", "rate", "429", "busy")

        internal fun toGeocoderBounds(region: CommunityMapRegion): GeoBoundingBox? {
            val latDelta = region.latitudeDelta
            val lonDelta = region.longitudeDelta
            val hasValidSpan = latDelta.isFinite() && lonDelta.isFinite() && latDelta > 0.0 && lonDelta > 0.0
            val south = (region.center.latitude - latDelta / HALF).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val north = (region.center.latitude + latDelta / HALF).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val rawWest = region.center.longitude - lonDelta / HALF
            val rawEast = region.center.longitude + lonDelta / HALF
            // Skip bounding box if viewport crosses the antimeridian because Geocoder requires west <= east.
            val withinWorld = rawWest >= -MAX_LONGITUDE && rawEast <= MAX_LONGITUDE
            val hasArea = south < north && rawWest < rawEast
            return if (hasValidSpan && withinWorld && hasArea) {
                GeoBoundingBox(
                    southLat = south,
                    westLon = rawWest,
                    northLat = north,
                    eastLon = rawEast
                )
            } else {
                null
            }
        }

        internal fun classifyGeocoderError(errorMessage: String?): MapSearchFailureReason {
            val normalized = errorMessage?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when {
                NO_RESULTS_KEYWORDS.any { it in normalized } -> MapSearchFailureReason.NO_RESULTS
                OFFLINE_KEYWORDS.any { it in normalized } -> MapSearchFailureReason.OFFLINE
                THROTTLED_KEYWORDS.any { it in normalized } -> MapSearchFailureReason.THROTTLED
                else -> MapSearchFailureReason.UNAVAILABLE
            }
        }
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
