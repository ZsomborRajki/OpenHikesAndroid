package app.openhikes.core.data

import android.content.Context
import android.location.Address
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.network.TileNetworkPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Seam for Trail Maker stop search and reverse geocoding of tapped stops & dropped pins.
 */
interface StopPlaceSearchSource {
    /**
     * Places that go by [query], looked for in [biasRegion] first (what the map shows, or `null` before
     * it shows anything) and worldwide only when nothing there does.
     */
    suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer

    suspend fun reverseName(coordinate: GeoCoordinate): String?

    suspend fun reverseAddress(coordinate: GeoCoordinate): String?
}

@Singleton
internal class AndroidStopPlaceSearchSource internal constructor(
    private val context: Context,
    private val launchConfigHolder: LaunchConfigHolder,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val ioDispatcher: CoroutineDispatcher,
    forwardGeocoder: ForwardGeocoderBackend = PlatformForwardGeocoderBackend,
    private val reverseGeocoder: ReverseGeocoderBackend = PlatformReverseGeocoderBackend
) : StopPlaceSearchSource {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        tileNetworkPolicy: TileNetworkPolicy,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        context = context,
        launchConfigHolder = launchConfigHolder,
        tileNetworkPolicy = tileNetworkPolicy,
        ioDispatcher = ioDispatcher,
        forwardGeocoder = PlatformForwardGeocoderBackend,
        reverseGeocoder = PlatformReverseGeocoderBackend
    )

    private val placeLookup = ForwardPlaceLookup(
        context = context,
        tileNetworkPolicy = tileNetworkPolicy,
        ioDispatcher = ioDispatcher,
        geocoderBackend = forwardGeocoder
    )

    /**
     * One deadline holds for the area and the worldwide lookup together: the sheet shows the same
     * spinner for both, so an area that comes up empty late must not double the wait.
     */
    override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer {
        if (launchConfigHolder.current.value.isUiTesting) {
            return TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)
        }
        val answer = withTimeoutOrNull(GEOCODER_REQUEST_TIMEOUT_MILLIS) {
            placeLookup.find(query, biasRegion, MAX_SEARCH_RESULTS)
        }
        return when (answer) {
            is ForwardPlaceAnswer.Places -> if (answer.places.isEmpty()) {
                TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)
            } else {
                TrailStopSearchAnswer.Found(answer.places.map { it.toStopSearchResult() })
            }
            is ForwardPlaceAnswer.Failed -> TrailStopSearchAnswer.Failed(answer.reason)
            null -> TrailStopSearchAnswer.Failed(MapSearchFailureReason.UNAVAILABLE)
        }
    }

    override suspend fun reverseName(coordinate: GeoCoordinate): String? {
        if (!canLookUp(reverseGeocoder.isPresent())) return null
        return withContext(ioDispatcher) {
            val address = lookUpAddressNow(coordinate) ?: return@withContext null
            formatStopName(address, coordinate)
        }
    }

    override suspend fun reverseAddress(coordinate: GeoCoordinate): String? {
        if (!canLookUp(reverseGeocoder.isPresent())) return null
        return withContext(ioDispatcher) {
            val address = lookUpAddressNow(coordinate) ?: return@withContext null
            address.fullAddressOrNull()
        }
    }

    private suspend fun lookUpAddressNow(coordinate: GeoCoordinate): Address? =
        if (launchConfigHolder.current.value.isUiTesting) {
            null
        } else {
            reverseGeocoder.firstAddress(context, coordinate, tileNetworkPolicy)
        }

    /**
     * The platform geocoder answers from a network service, so reverse lookups follow the same
     * interactive network policy as [ForwardPlaceLookup]: nothing goes out offline or on a metered
     * network under Data Saver. A stop then keeps its role label, and a pin its coordinates.
     */
    private fun canLookUp(isGeocoderPresent: Boolean): Boolean = !launchConfigHolder.current.value.isUiTesting &&
        isGeocoderPresent &&
        tileNetworkPolicy.allowsGeocoderLookup()

    private fun MapPlaceSuggestion.toStopSearchResult(): TrailStopSearchResult =
        TrailStopSearchResult(id = id, name = title, subtitle = subtitle, coordinate = coordinate)

    private fun formatStopName(address: Address, requested: GeoCoordinate): String? {
        if (address.hasLatitude() && address.hasLongitude()) {
            val resolved = address.coordinateOrNull()
            if (resolved == null || RouteGeometry.distanceMeters(requested, resolved) > FARTHEST_STOP_NAME_METERS) {
                return null
            }
        }
        val street = address.thoroughfare?.takeIf { it.isNotBlank() }
        val feature = address.featureName?.takeIf { it.isNotBlank() && it != address.postalCode }
        val locality = address.locality?.takeIf { it.isNotBlank() }
        val raw = when {
            feature != null && street != null && feature != street ->
                joinWithLocality("$feature $street", locality)
            street != null -> joinWithLocality(street, locality)
            feature != null && feature != locality && feature != address.adminArea ->
                joinWithLocality(feature, locality)
            else -> null
        }
        return HikeTitle.bounded(raw)
    }

    private fun joinWithLocality(place: String, locality: String?): String =
        if (!locality.isNullOrBlank() && locality != place) "$place, $locality" else place

    private companion object {
        const val MAX_SEARCH_RESULTS = 8
        const val FARTHEST_STOP_NAME_METERS = 1_000.0
    }
}
