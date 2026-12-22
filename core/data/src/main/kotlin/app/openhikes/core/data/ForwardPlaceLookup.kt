package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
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
 * It looks in the area the map shows first and, only when no place found there is on that map, once
 * more worldwide: the visible map ranks first without fencing out a distant destination, as iOS's
 * `.default` region priority does. Android's geocoder takes the area as a hint and may answer from
 * outside it, so what it found decides by where it is whether the second lookup goes out, and is
 * never thrown away: a place just past the edge of the map may be the one meant.
 *
 * Each of the two lookups asks the live network policy again and has [requestTimeoutMillis] of its
 * own. The limit is there for a geocoder that has gone silent, and one that has just answered for the
 * area has not, so a slow first answer must not leave the second no time. Canceling the caller
 * cancels whichever is under way.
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
                findOnMapFirst(trimmed, region?.let(::toGeocoderBounds), maxResults)
            }
        }
    }

    /**
     * Places on the map come first, then the others the geocoder gave for the area, then the rest of
     * the world's, each group in the geocoder's own order. A worldwide lookup that fails takes nothing
     * from what the first one found.
     */
    private suspend fun findOnMapFirst(query: String, area: GeoBoundingBox?, maxResults: Int): ForwardPlaceAnswer {
        if (area == null) return ask(query, bounds = null, maxResults = maxResults)
        val near = ask(query, area, maxResults)
        val isNoneOnMap = near is ForwardPlaceAnswer.Places && near.places.none { area.covers(it.coordinate) }
        val worldwide = if (isNoneOnMap) ask(query, bounds = null, maxResults = maxResults) else null
        val found = listOfNotNull(near, worldwide)
            .filterIsInstance<ForwardPlaceAnswer.Places>()
            .flatMap { it.places }
            .distinctBy { it.copy(id = "") }
            .sortedByDescending { area.covers(it.coordinate) }
            .take(maxResults)
        return if (found.isEmpty()) worldwide ?: near else ForwardPlaceAnswer.Places(found)
    }

    private fun GeoBoundingBox.covers(coordinate: GeoCoordinate): Boolean =
        coordinate.latitude in southLat..northLat && coordinate.longitude in westLon..eastLon

    private suspend fun ask(query: String, bounds: GeoBoundingBox?, maxResults: Int): ForwardPlaceAnswer {
        val locale = Locale.getDefault()
        val answer = tileNetworkPolicy.requestGeocoder(requestTimeoutMillis) { listener ->
            geocoderBackend.lookup(context, locale, query, maxResults, bounds, listener)
        }
        // Both lookups' places can share one list, whose rows need ids of their own.
        val idPrefix = if (bounds == null) "place" else "near"
        return when (answer) {
            is GeocoderAnswer.Addresses -> ForwardPlaceAnswer.Places(
                answer.values.mapIndexedNotNull { index, address ->
                    address.toPlaceSuggestionOrNull("$idPrefix-$index")
                }
            )
            is GeocoderAnswer.Error -> when (val reason = classifyGeocoderError(answer.message)) {
                // The geocoder was asked, and answered.
                MapSearchFailureReason.NO_RESULTS -> NOTHING_FOUND
                // The connection may have gone, or Data Saver come on, while the geocoder was asked.
                else -> ForwardPlaceAnswer.Failed(
                    tileNetworkPolicy.geocoderDenialReason()?.toSearchFailureReason() ?: reason
                )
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

    private fun Address.toPlaceSuggestionOrNull(idStart: String): MapPlaceSuggestion? {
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
                id = "$idStart-${coordinate.latitude}-${coordinate.longitude}",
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

        private val NO_RESULTS_MESSAGES = setOf("no result", "no results", "no result found", "no results found")
        private val THROTTLED_KEYWORDS = listOf("throttl", "quota", "rate limit", "too many requests", "429", "busy")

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

        /**
         * What a geocoder's error text says. Android promises neither a text nor its form, so only one
         * that says nothing else counts as an unknown name ("404 Not Found" is a broken service), and
         * none counts as offline: the network policy knows that, the words do not.
         */
        internal fun classifyGeocoderError(errorMessage: String?): MapSearchFailureReason {
            val normalized = errorMessage?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
            return when {
                normalized in NO_RESULTS_MESSAGES -> MapSearchFailureReason.NO_RESULTS
                THROTTLED_KEYWORDS.any { it in normalized } -> MapSearchFailureReason.THROTTLED
                else -> MapSearchFailureReason.UNAVAILABLE
            }
        }
    }
}
