package app.openhikes.core.data

import android.content.Context
import android.location.Address
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForwardPlaceLookupTest {
    private val geocoder = TestGeocoderBackend(addresses = listOf(thumseeAddress()))
    private val aroundThumsee = CommunityMapRegion(center = THUMSEE, latitudeDelta = 0.2, longitudeDelta = 0.3)

    @Test
    fun convertsValidRegionsAndSkipsAntimeridianOrInvalidBounds() {
        val bavaria = CommunityMapRegion(
            center = GeoCoordinate(latitude = 47.63, longitude = 13.00),
            latitudeDelta = 0.2,
            longitudeDelta = 0.3
        )
        val bounds = ForwardPlaceLookup.toGeocoderBounds(bavaria)
        assertThat(bounds).isNotNull()
        assertThat(bounds!!.southLat).isWithin(1e-6).of(47.53)
        assertThat(bounds.northLat).isWithin(1e-6).of(47.73)
        assertThat(bounds.westLon).isWithin(1e-6).of(12.85)
        assertThat(bounds.eastLon).isWithin(1e-6).of(13.15)

        val antimeridian = CommunityMapRegion(
            center = GeoCoordinate(latitude = 0.0, longitude = 179.9),
            latitudeDelta = 0.5,
            longitudeDelta = 1.0
        )
        assertThat(ForwardPlaceLookup.toGeocoderBounds(antimeridian)).isNull()

        val nonFinite = CommunityMapRegion(
            center = GeoCoordinate(latitude = 47.63, longitude = 13.00),
            latitudeDelta = Double.NaN,
            longitudeDelta = 0.2
        )
        assertThat(ForwardPlaceLookup.toGeocoderBounds(nonFinite)).isNull()
    }

    @Test
    fun classifiesGeocoderErrorMessagesAccurately() {
        assertThat(ForwardPlaceLookup.classifyGeocoderError("No result found"))
            .isEqualTo(MapSearchFailureReason.NO_RESULTS)
        assertThat(ForwardPlaceLookup.classifyGeocoderError("grpc failed: network unreachable"))
            .isEqualTo(MapSearchFailureReason.OFFLINE)
        assertThat(ForwardPlaceLookup.classifyGeocoderError("Request timed out"))
            .isEqualTo(MapSearchFailureReason.OFFLINE)
        assertThat(ForwardPlaceLookup.classifyGeocoderError("HTTP 429 quota exceeded"))
            .isEqualTo(MapSearchFailureReason.THROTTLED)
        assertThat(ForwardPlaceLookup.classifyGeocoderError("Unknown internal failure"))
            .isEqualTo(MapSearchFailureReason.UNAVAILABLE)
    }

    @Test
    fun tiltedMapLooksInTheAreaItShowsRatherThanOneAroundItsCenter() {
        val inSight = GeoBoundingBox(southLat = 47.60, westLon = 12.70, northLat = 48.20, eastLon = 13.30)
        val tilted = CommunityMapRegion(
            center = GeoCoordinate(latitude = 47.70, longitude = 13.00),
            latitudeDelta = 0.60,
            longitudeDelta = 0.60,
            bounds = inSight
        )

        assertThat(ForwardPlaceLookup.toGeocoderBounds(tilted)).isEqualTo(inSight)
    }

    @Test
    fun aMapAcrossTheAntimeridianOrOfTheWholeWorldPrefersNoArea() {
        val fiji = CommunityMapRegion(
            center = GeoCoordinate(latitude = -16.8, longitude = 179.9),
            latitudeDelta = 1.0,
            longitudeDelta = 1.0,
            bounds = GeoBoundingBox(southLat = -17.3, westLon = 179.4, northLat = -16.3, eastLon = -179.6)
        )
        val world = CommunityMapRegion(
            center = THUMSEE,
            latitudeDelta = 150.0,
            longitudeDelta = 360.0,
            bounds = GeoBoundingBox(southLat = -75.0, westLon = -180.0, northLat = 75.0, eastLon = 180.0)
        )

        assertThat(ForwardPlaceLookup.toGeocoderBounds(fiji)).isNull()
        assertThat(ForwardPlaceLookup.toGeocoderBounds(world)).isNull()
    }

    @Test
    fun aNameTheGeocoderReportsAsUnknownInTheAreaIsStillLookedForWorldwide() = runTest {
        geocoder.respondsImmediately = false
        val answer = async { lookup().find("Thumsee", aroundThumsee, maxResults = 3) }
        runCurrent()

        geocoder.forwardListeners.single().onError("No result found")
        runCurrent()
        assertThat(geocoder.forwardBounds)
            .containsExactly(ForwardPlaceLookup.toGeocoderBounds(aroundThumsee), null)
            .inOrder()
        geocoder.forwardListeners.last().onGeocode(mutableListOf(thumseeAddress()))

        assertThat((answer.await() as ForwardPlaceAnswer.Places).places.map { it.title }).containsExactly("Thumsee")
    }

    @Test
    fun anAreaTheGeocoderCouldNotAnswerForIsNotAskedAboutWorldwide() = runTest {
        geocoder.respondsImmediately = false
        val answer = async { lookup().find("Thumsee", aroundThumsee, maxResults = 3) }
        runCurrent()

        geocoder.forwardListeners.single().onError("Unknown internal failure")

        assertThat(answer.await()).isEqualTo(ForwardPlaceAnswer.Failed(MapSearchFailureReason.UNAVAILABLE))
        assertThat(geocoder.forwardQueries).hasSize(1)
    }

    @Test
    fun aPlaceWithoutAnAddressLineIsDescribedByItsPartsRegionIncluded() {
        val address = Address(Locale.US).apply {
            thoroughfare = "Seestraße"
            locality = "Bad Reichenhall"
            adminArea = "Bavaria"
            countryName = "Germany"
        }

        assertThat(address.fullAddressOrNull()).isEqualTo("Seestraße, Bad Reichenhall, Bavaria, Germany")
    }

    private fun TestScope.lookup(): ForwardPlaceLookup = ForwardPlaceLookup(
        context = ApplicationProvider.getApplicationContext<Context>(),
        tileNetworkPolicy = TestTileNetworkPolicy(),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        geocoderBackend = geocoder
    )
}
