package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TileNetworkDenialReason
import app.openhikes.core.network.TileNetworkPolicy
import java.util.Locale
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

/** What [ForwardPlaceLookup] came back with. */
internal sealed interface ForwardPlaceAnswer {
    /** The geocoder was asked, and knows these places by that name: best first, or none at all. */
    data class Places(val places: List<MapPlaceSuggestion>) : ForwardPlaceAnswer

    /** Nobody could be asked, or the geocoder gave no answer. Never [MapSearchFailureReason.NO_RESULTS]. */
    data class Failed(val reason: MapSearchFailureReason) : ForwardPlaceAnswer
}

/**
 * Typed text to places, for home search ([AndroidMapPlaceSearchSource]) and Trail Maker's stop search
 * ([AndroidStopPlaceSearchSource]) alike, so both look in the same area, follow the same network
 * policy and describe a place the same way.
 *
 * It looks in the area the map shows first and, only when nothing there goes by that name, once more
 * worldwide: the visible map ranks first without fencing out a distant destination, as iOS's
 * `.default` region priority does. Each of the two lookups asks the live network policy again, and
 * canceling the caller cancels whichever is under way.
 */
internal class ForwardPlaceLookup(
    private val context: Context,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val ioDispatcher: CoroutineDispatcher,
    private val geocoderBackend: ForwardGeocoderBackend,
    private val requestTimeoutMillis: Long = GEOCODER_REQUEST_TIMEOUT_MILLIS
) {
    suspend fun find(query: String, region: CommunityMapRegion?, maxResults: Int): ForwardPlaceAnswer {
        val trimmed = query.trim()
        val denial = tileNetworkPolicy.geocoderDenialReason()
        return when {
            trimmed.isEmpty() -> NOTHING_FOUND
            denial != null -> ForwardPlaceAnswer.Failed(denial.toSearchFailureReason())
            !geocoderBackend.isPresent() -> ForwardPlaceAnswer.Failed(MapSearchFailureReason.UNAVAILABLE)
            else -> withContext(ioDispatcher) {
                val near = region?.let(::toGeocoderBounds)?.let { ask(trimmed, it, maxResults) }
                near?.takeUnless { it == NOTHING_FOUND } ?: ask(trimmed, bounds = null, maxResults = maxResults)
            }
        }
    }

    private suspend fun ask(query: String, bounds: GeoBoundingBox?, maxResults: Int): ForwardPlaceAnswer {
        val locale = Locale.getDefault()
        val answer = tileNetworkPolicy.requestGeocoder(requestTimeoutMillis) { listener ->
            geocoderBackend.lookup(context, locale, query, maxResults, bounds, listener)
        }
        return when (answer) {
            is GeocoderAnswer.Addresses -> ForwardPlaceAnswer.Places(
                answer.values.mapIndexedNotNull { index, address -> address.toPlaceSuggestionOrNull(index) }
            )
            is GeocoderAnswer.Error -> when (val reason = classifyGeocoderError(answer.message)) {
                // Some geocoders report a name they do not know as an error: they were asked, and answered.
                MapSearchFailureReason.NO_RESULTS -> NOTHING_FOUND
                else -> ForwardPlaceAnswer.Failed(reason)
            }
            is GeocoderAnswer.NetworkDenied -> ForwardPlaceAnswer.Failed(answer.reason.toSearchFailureReason())
        }
    }

    private fun TileNetworkDenialReason.toSearchFailureReason(): MapSearchFailureReason =
        if (this == TileNetworkDenialReason.LOW_DATA_MODE) {
            MapSearchFailureReason.DATA_SAVER
        } else {
            MapSearchFailureReason.OFFLINE
        }

    private fun Address.toPlaceSuggestionOrNull(index: Int): MapPlaceSuggestion? {
        val coordinate = coordinateOrNull() ?: return null
        val title = HikeTitle.bounded(featureName)
            ?: HikeTitle.bounded(thoroughfare)
            ?: HikeTitle.bounded(locality)
            ?: HikeTitle.bounded(adminArea)
            ?: HikeTitle.bounded(countryName)
            ?: HikeTitle.bounded(getAddressLine(0))
        return title?.let { resolvedTitle ->
            val fullLine = fullAddressOrNull().orEmpty()
            val subtitle = if (fullLine.equals(resolvedTitle, ignoreCase = true)) "" else fullLine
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

    companion object {
        private val NOTHING_FOUND = ForwardPlaceAnswer.Places(emptyList())
        private const val MAX_LATITUDE = 85.0
        private const val MAX_LONGITUDE = 180.0
        private const val WHOLE_WORLD_DEGREES = 360.0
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

        /**
         * The box to look in first, or `null` when no box can say what [region] shows: across the
         * antimeridian, because the geocoder needs west before east, and the whole world, which
         * would prefer nothing and cost a second lookup.
         *
         * A turned or tilted map's own projected box is taken as it is. Its center is no middle of
         * that box, since a tilted map reaches much farther ahead than behind, so one built around the
         * center (all there is before the map has projected its view) would leave out ground in sight.
         */
        internal fun toGeocoderBounds(region: CommunityMapRegion): GeoBoundingBox? =
            (region.bounds ?: boundsAroundCenter(region))?.takeIf { box ->
                box.southLat < box.northLat &&
                    box.westLon < box.eastLon &&
                    box.eastLon - box.westLon < WHOLE_WORLD_DEGREES
            }

        private fun boundsAroundCenter(region: CommunityMapRegion): GeoBoundingBox? {
            val latDelta = region.latitudeDelta
            val lonDelta = region.longitudeDelta
            val hasValidSpan = latDelta.isFinite() && lonDelta.isFinite() && latDelta > 0.0 && lonDelta > 0.0
            val south = (region.center.latitude - latDelta / HALF).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val north = (region.center.latitude + latDelta / HALF).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val rawWest = region.center.longitude - lonDelta / HALF
            val rawEast = region.center.longitude + lonDelta / HALF
            val withinWorld = rawWest >= -MAX_LONGITUDE && rawEast <= MAX_LONGITUDE
            return if (hasValidSpan && withinWorld) {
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
