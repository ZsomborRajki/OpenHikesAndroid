package app.openhikes.core.data

import android.content.Context
import android.location.Address
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TileNetworkConditions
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
        val expected = mapOf(
            "No result found" to MapSearchFailureReason.NO_RESULTS,
            " no results. " to MapSearchFailureReason.NO_RESULTS,
            "HTTP 429 quota exceeded" to MapSearchFailureReason.THROTTLED,
            "HTTP 404 Not Found" to MapSearchFailureReason.UNAVAILABLE,
            "Host not found" to MapSearchFailureReason.UNAVAILABLE,
            "No result: network unreachable" to MapSearchFailureReason.UNAVAILABLE,
            "grpc failed" to MapSearchFailureReason.UNAVAILABLE,
            "Request timed out" to MapSearchFailureReason.UNAVAILABLE,
            "Failed to generate a reply" to MapSearchFailureReason.UNAVAILABLE,
            null to MapSearchFailureReason.UNAVAILABLE
        )

        assertThat(expected.keys.associateWith(ForwardPlaceLookup::classifyGeocoderError)).isEqualTo(expected)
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
    fun placesOnTheMapComeBeforeOthersTheGeocoderGaveForItAndNobodyIsAskedWorldwide() = runTest {
        geocoder.addresses = listOf(
            kirchberg("Luxembourg", 49.63, 6.16),
            kirchberg("Bad Reichenhall", 47.72, 12.86),
            kirchberg("Tirol", 47.45, 12.31),
            kirchberg("Piding", 47.76, 12.91)
        )

        assertThat(lookup().find("Kirchberg", aroundThumsee, maxResults = 8).localities())
            .containsExactly("Bad Reichenhall", "Piding", "Luxembourg", "Tirol")
            .inOrder()
        assertThat(geocoder.forwardQueries).hasSize(1)
    }

    @Test
    fun placesOffTheMapAreKeptAndLookedForWorldwideAsWell() = runTest {
        geocoder.respondsImmediately = false
        val answer = async { lookup().find("Kirchberg", aroundThumsee, maxResults = 4) }
        runCurrent()

        geocoder.forwardListeners.single().onGeocode(mutableListOf(kirchberg("Tirol", 47.45, 12.31)))
        runCurrent()
        assertThat(geocoder.forwardBounds)
            .containsExactly(ForwardPlaceLookup.toGeocoderBounds(aroundThumsee), null)
            .inOrder()
        geocoder.forwardListeners.last().onGeocode(
            mutableListOf(
                kirchberg("Luxembourg", 49.63, 6.16),
                kirchberg("Tirol", 47.45, 12.31),
                kirchberg("Bad Reichenhall", 47.72, 12.86),
                kirchberg("Bern", 47.08, 7.58),
                kirchberg("Hunsrück", 49.94, 7.41)
            )
        )

        assertThat(answer.await().localities())
            .containsExactly("Bad Reichenhall", "Tirol", "Luxembourg", "Bern")
            .inOrder()
    }

    @Test
    fun rowsOfBothLookupsHaveIdsOfTheirOwn() = runTest {
        geocoder.respondsImmediately = false
        val answer = async { lookup().find("Kirchberg", aroundThumsee, maxResults = 8) }
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf(kirchberg("Tirol", 47.45, 12.31)))
        runCurrent()
        geocoder.forwardListeners.last().onGeocode(mutableListOf(kirchberg("Kitzbühel", 47.45, 12.31)))

        val places = (answer.await() as ForwardPlaceAnswer.Places).places
        assertThat(places).hasSize(2)
        assertThat(places.map { it.id }).containsNoDuplicates()
    }

    @Test
    fun placesOffTheMapAreShownWhenTheWorldwideLookupFails() = runTest {
        geocoder.respondsImmediately = false
        val answer = async { lookup().find("Kirchberg", aroundThumsee, maxResults = 8) }
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf(kirchberg("Tirol", 47.45, 12.31)))
        runCurrent()

        geocoder.forwardListeners.last().onError("Service not Available")

        assertThat(answer.await().localities()).containsExactly("Tirol")
        assertThat(geocoder.forwardQueries).hasSize(2)
    }

    @Test
    fun anErrorIsPutDownToTheConnectionOnlyWhenTheNetworkPolicySaysSo() = runTest {
        geocoder.respondsImmediately = false
        val policy = TestTileNetworkPolicy()
        val reasons = listOf(
            TileNetworkConditions(),
            TileNetworkConditions(isOnline = false),
            TileNetworkConditions(isMetered = true, isDataSaverEnabled = true)
        ).map { conditionsAtTheError ->
            policy.setConditions(TileNetworkConditions())
            val answer = async { lookup(policy).find("Thumsee", aroundThumsee, maxResults = 3) }
            runCurrent()
            policy.setConditions(conditionsAtTheError)
            geocoder.forwardListeners.last().onError("grpc failed")
            (answer.await() as ForwardPlaceAnswer.Failed).reason
        }

        assertThat(reasons).containsExactly(
            MapSearchFailureReason.UNAVAILABLE,
            MapSearchFailureReason.OFFLINE,
            MapSearchFailureReason.DATA_SAVER
        ).inOrder()
    }

    @Test
    fun anAddressIsTitledByItsStreetAndNotByItsHouseNumberAlone() = runTest {
        geocoder.addresses = listOf(berchtesgadenAddress(), budapestAddress(), newYorkAddress())

        val places = (lookup().find("Museum", region = null, maxResults = 3) as ForwardPlaceAnswer.Places).places

        assertThat(places.map { it.title })
            .containsExactly("Hanielstraße 7", "Múzeum körút 14-16", "1071 5th Avenue")
            .inOrder()
        assertThat(places.first().subtitle).isEqualTo("Hanielstraße 7, 83471 Berchtesgaden, Germany")
    }

    @Test
    fun aPlaceWithANameOfItsOwnKeepsItAsItsTitleAndAPostcodeSearchedForStays() = runTest {
        val museum = budapestAddress().apply {
            featureName = "Arany János szobor"
            setAddressLine(0, "Budapest, Arany János szobor, Múzeum krt. 14-16, 1088 Hungary")
        }
        val postcode = thumseeAddress().apply {
            featureName = "83471"
            postalCode = "83471"
            setAddressLine(0, "83471 Schönau am Königssee, Germany")
        }
        geocoder.addresses = listOf(thumseeAddress(), museum, postcode)

        val answer = lookup().find("Museum", region = null, maxResults = 3) as ForwardPlaceAnswer.Places

        assertThat(answer.places.map { it.title }).containsExactly("Thumsee", "Arany János szobor", "83471").inOrder()
    }

    @Test
    fun aBlankFieldSaysAsLittleAsAMissingOne() = runTest {
        geocoder.addresses = listOf(
            berchtesgadenAddress().apply {
                featureName = " "
                subThoroughfare = ""
            },
            berchtesgadenAddress().apply {
                featureName = ""
                thoroughfare = " "
                subThoroughfare = ""
            }
        )

        val answer = lookup().find("Museum", region = null, maxResults = 3) as ForwardPlaceAnswer.Places

        assertThat(answer.places.map { it.title }).containsExactly("Hanielstraße", "Berchtesgaden").inOrder()
    }

    @Test
    fun aHouseNumberTheGeocoderGivesNoStreetForLeavesTheTownAsTheTitle() = runTest {
        geocoder.addresses = listOf(
            thumseeAddress().apply {
                featureName = "213"
                locality = "Harrachov"
                setAddressLine(0, null)
            }
        )

        val answer = lookup().find("Harrachov 213", region = null, maxResults = 3) as ForwardPlaceAnswer.Places

        assertThat(answer.places.single().title).isEqualTo("Harrachov")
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

    private fun kirchberg(place: String, latitude: Double, longitude: Double) = Address(Locale.US).apply {
        featureName = "Kirchberg"
        locality = place
        this.latitude = latitude
        this.longitude = longitude
    }

    /** Which Kirchbergs these are, in order. */
    private fun ForwardPlaceAnswer.localities(): List<String> =
        (this as ForwardPlaceAnswer.Places).places.map { it.subtitle }

    private fun TestScope.lookup(policy: TestTileNetworkPolicy = TestTileNetworkPolicy()) = ForwardPlaceLookup(
        context = ApplicationProvider.getApplicationContext<Context>(),
        tileNetworkPolicy = policy,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        geocoderBackend = geocoder
    )
}
