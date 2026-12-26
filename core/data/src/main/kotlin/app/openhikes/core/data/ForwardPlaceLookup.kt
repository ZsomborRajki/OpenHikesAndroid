package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.TownPlaceQuery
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
 * The geocoder can answer from outside the area it was given. When nothing it found is in sight,
 * ask worldwide as well. If the hiker named a town and a place in it, but the geocoder missed the
 * place, try those same words once in the other order without bounds ([TownPlaceQuery]). The town
 * center can be in sight while the street the hiker meant is just off the map.
 *
 * Each lookup checks the live network policy again. A slow answer for the visible area leaves the
 * worldwide lookup its full [requestTimeoutMillis]. The extra try with the town moved is shorter
 * because a place is already waiting to be shown. Canceling the caller cancels whichever is under way.
 */
internal class ForwardPlaceLookup(
    private val context: Context,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val ioDispatcher: CoroutineDispatcher,
    private val geocoderBackend: ForwardGeocoderBackend,
    private val requestTimeoutMillis: Long = GEOCODER_REQUEST_TIMEOUT_MILLIS
) {
    suspend fun find(query: String, region: CommunityMapRegion?, maxResults: Int = MAX_RESULTS): ForwardPlaceAnswer {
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
     * Prefer matches for the whole query, then places on the map, preserving provider order within
     * each group. A failed request never loses earlier places or triggers another request.
     */
    private suspend fun findOnMapFirst(query: String, area: GeoBoundingBox?, maxResults: Int): ForwardPlaceAnswer {
        val first = ask(query, area, maxResults)
        val missedMap = area != null && first.places.none { area.covers(it.place.coordinate) }
        val worldwide = if (missedMap && first.failure == null) {
            ask(query, bounds = null, maxResults)
        } else {
            null
        }
        fun onMap(hit: Hit) = area?.covers(hit.place.coordinate) == true
        val originals = (first.places + worldwide?.places.orEmpty()).sortedByDescending(::onMap)
        val failure = first.failure ?: worldwide?.failure
        if (originals.isEmpty()) return failure?.let { ForwardPlaceAnswer.Failed(it) } ?: NOTHING_FOUND

        // A provider can put an off-map namesake first. Use the town in sight unless the hiker named a region.
        val search = originals.firstNotNullOfOrNull { hit ->
            TownPlaceQuery.from(query, hit.address.locality)?.let { TownSearch(it, hit.address) }
        }
        val (matching, other) = originals.partition { search?.matches(it) == true }
        val best = if (failure == null && search != null && matching.isEmpty()) {
            val timeout = minOf(requestTimeoutMillis, ALTERNATE_TIMEOUT_MILLIS)
            ask(search.query.alternate, bounds = null, maxResults, timeout).places
                .filter(search::matches)
                .sortedByDescending(::onMap)
        } else {
            matching
        }
        val ranked = best.sortedByDescending { search?.matchesRegion(it) == true }
        val found = (ranked + other)
            .map { it.place }
            .distinct()
            .take(maxResults)
            .mapIndexed { index, place ->
                place.copy(id = "place-$index-${place.coordinate.latitude}-${place.coordinate.longitude}")
            }
        return ForwardPlaceAnswer.Places(found)
    }

    private fun GeoBoundingBox.covers(coordinate: GeoCoordinate): Boolean =
        coordinate.latitude in southLat..northLat && coordinate.longitude in westLon..eastLon

    private data class Hit(val place: MapPlaceSuggestion, val address: Address)

    private class TownSearch(val query: TownPlaceQuery, private val town: Address) {
        fun matchesRegion(hit: Hit): Boolean = with(hit.address) {
            // A shared country alone cannot distinguish two Springfields in different states.
            if (sameCountry(hit.address) && !compatible(town.adminArea, adminArea)) {
                query.matchesRegion(hit.place, locality, adminArea)
            } else {
                query.matchesRegion(hit.place, locality, adminArea, countryName, countryCode)
            }
        }

        fun matches(hit: Hit): Boolean {
            if (matchesRegion(hit)) return true
            val address = hit.address
            // County lines can run through a city, as in Kansas City, Missouri.
            return sameCountry(address) &&
                compatible(town.adminArea, address.adminArea) &&
                query.matches(hit.place, address.locality)
        }

        private fun sameCountry(address: Address): Boolean =
            if (town.countryCode.isNullOrBlank() || address.countryCode.isNullOrBlank()) {
                compatible(town.countryName, address.countryName)
            } else {
                compatible(town.countryCode, address.countryCode)
            }

        // Geocoder fields are optional. Only explicit disagreements rule a place out.
        private fun compatible(first: String?, second: String?): Boolean =
            first.isNullOrBlank() || second.isNullOrBlank() || first.trim().equals(second.trim(), ignoreCase = true)
    }

    private data class Reply(val places: List<Hit> = emptyList(), val failure: MapSearchFailureReason? = null)

    private suspend fun ask(
        query: String,
        bounds: GeoBoundingBox?,
        maxResults: Int,
        timeoutMillis: Long = requestTimeoutMillis
    ): Reply {
        val locale = Locale.getDefault()
        val answer = tileNetworkPolicy.requestGeocoder(timeoutMillis) { listener ->
            geocoderBackend.lookup(context, locale, query, maxResults, bounds, listener)
        }
        return when (answer) {
            is GeocoderAnswer.Addresses -> Reply(
                answer.values.mapNotNull { address ->
                    address.toPlaceSuggestionOrNull()?.let { Hit(it, address) }
                }
            )
            is GeocoderAnswer.Error -> when (val reason = classifyGeocoderError(answer.message)) {
                // The geocoder was asked, and answered.
                MapSearchFailureReason.NO_RESULTS -> Reply()
                // The connection may have gone, or Data Saver come on, while the geocoder was asked.
                else -> Reply(
                    failure = tileNetworkPolicy.geocoderDenialReason()?.toSearchFailureReason() ?: reason
                )
            }
            is GeocoderAnswer.NetworkDenied -> Reply(failure = answer.reason.toSearchFailureReason())
        }
    }

    private fun TileNetworkDenialReason.toSearchFailureReason(): MapSearchFailureReason =
        if (this == TileNetworkDenialReason.LOW_DATA_MODE) {
            MapSearchFailureReason.DATA_SAVER
        } else {
            MapSearchFailureReason.OFFLINE
        }

    private fun Address.toPlaceSuggestionOrNull(): MapPlaceSuggestion? {
        val coordinate = coordinateOrNull() ?: return null
        val title = toGeocodedAddress().name()
            ?: HikeTitle.bounded(locality)
            ?: HikeTitle.bounded(adminArea)
            ?: HikeTitle.bounded(countryName)
            ?: HikeTitle.bounded(getAddressLine(0))
        return title?.let { resolvedTitle ->
            val fullLine = fullAddressOrNull().orEmpty()
            val subtitle = if (fullLine.equals(resolvedTitle, ignoreCase = true)) "" else fullLine
            MapPlaceSuggestion(
                // Assign row ids after combining and deduplicating the replies.
                id = "",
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
        // A better match late in the reply should be in the running on submission as well as while typing.
        private const val MAX_RESULTS = 8
        private const val ALTERNATE_TIMEOUT_MILLIS = 2_000L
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
