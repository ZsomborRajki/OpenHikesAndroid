package app.openhikes.core.data

import android.content.Context
import android.location.Address
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TrailStopSearchAnswer
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaceSearchRelevanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val geocoder = TestGeocoderBackend().apply { respondsImmediately = false }
    private val policy = TestTileNetworkPolicy()
    private val city = Address(Locale.US).apply {
        featureName = "Budapest"
        locality = "Budapest"
        countryName = "Hungary"
        latitude = 47.497912
        longitude = 19.040235
        setAddressLine(0, "Budapest, Hungary")
    }
    private val center = CommunityMapRegion(GeoCoordinate(47.50, 19.05), latitudeDelta = 0.1, longitudeDelta = 0.1)
    private val street = street("Vásár utca", 47.4933811, 19.0730896)
    private val square = street("Vásár tér", 47.4422693, 19.1449835)

    private val oregon = CommunityMapRegion(GeoCoordinate(45.52, -122.68), latitudeDelta = 0.1, longitudeDelta = 0.1)
    private val portlandOregon = portland("Oregon", oregon.center)
    private val portlandMaine = portland("Maine", GeoCoordinate(43.66, -70.26))

    @Test
    fun aTownAloneIsNotTheWholeAnswerAndSubmitOpensTheBestSuggestion() = runTest {
        val source = home()
        val suggestions = async { source.suggest(" Budapest Vásár ", center) }
        answer(city)
        assertThat(geocoder.forwardQueries).containsExactly("Budapest Vásár", "Vásár Budapest").inOrder()
        assertThat(geocoder.forwardBounds).containsExactly(ForwardPlaceLookup.toGeocoderBounds(center), null).inOrder()
        answer(square, street, street, city)

        val places = suggestions.await()
        assertThat(places.map { it.title }).containsExactly("Vásár utca", "Vásár tér", "Budapest").inOrder()
        assertThat(places.map { it.id }).containsNoDuplicates()

        val submitted = async { source.resolve("Budapest Vásár", center) }
        answer(city)
        answer(square, street)
        assertThat((submitted.await() as MapSearchResult.Found).place).isEqualTo(places.first())
    }

    @Test
    fun aStreetInAnotherSpringfieldDoesNotReplaceTheTownOnTheMap() = runTest {
        val illinois = CommunityMapRegion(GeoCoordinate(39.80, -89.65), latitudeDelta = 0.1, longitudeDelta = 0.1)
        val town = Address(Locale.US).apply {
            locality = "Springfield"
            adminArea = "Illinois"
            countryCode = "US"
            latitude = illinois.center.latitude
            longitude = illinois.center.longitude
        }
        val suggestions = async { home().suggest("Springfield Main Street", illinois) }
        answer(town)
        answer(
            street("Main Street", 42.10, -72.59).apply {
                locality = "Springfield"
                adminArea = "Massachusetts"
                countryCode = "US"
                countryName = "United States"
            }
        )

        assertThat(geocoder.forwardQueries).containsExactly("Springfield Main Street", "Main Street Springfield")
            .inOrder()
        assertThat(suggestions.await().single().coordinate).isEqualTo(illinois.center)
    }

    @Test
    fun theTownInSightDeterminesTheCountryEvenWhenTheProviderListsANamesakeFirst() = runTest {
        val namesake = street("Vásár tér", 31.7, -83.3).apply { countryName = "United States" }
        val suggestions = async { home().suggest("Budapest Vásár", center) }
        answer(namesake, city)
        answer(street)

        assertThat(suggestions.await().map { it.title })
            .containsExactly("Vásár utca", "Budapest", "Vásár tér")
            .inOrder()
    }

    @Test
    fun aStateNamedInTheQueryOutranksTheTownInSightWithoutARetry() = runTest {
        val suggestions = async { home().suggest("Portland Maine", oregon) }
        answer(portlandOregon, portlandMaine)

        assertThat(geocoder.forwardQueries).containsExactly("Portland Maine")
        assertThat(suggestions.await().map { it.subtitle })
            .containsExactly("Portland, Maine, United States", "Portland, Oregon, United States")
            .inOrder()
    }

    @Test
    fun aStateNamedInTheQueryAlsoWinsOnRetry() = runTest {
        val submitted = async { home().resolve("Portland Maine", oregon) }
        answer(portlandOregon)
        answer(portlandMaine)

        assertThat((submitted.await() as MapSearchResult.Found).place.subtitle)
            .isEqualTo("Portland, Maine, United States")
    }

    @Test
    fun aNamedStateAndLandmarkTogetherOutrankTheTownOnTheMap() = runTest {
        val oldPort = portland("Maine", GeoCoordinate(43.65, -70.25)).apply {
            featureName = "Old Port"
            setAddressLine(0, "Old Port, Portland, ME")
        }
        val suggestions = async { home().suggest("Portland Maine Old Port", oregon) }
        answer(portlandOregon, portlandMaine, oldPort)

        assertThat(geocoder.forwardQueries).containsExactly("Portland Maine Old Port")
        assertThat(suggestions.await().first().title).isEqualTo("Old Port")
    }

    @Test
    fun aStateMatchAloneCannotSatisfyALandmarkSearchOnRetry() = runTest {
        val suggestions = async { home().suggest("Portland Maine Old Port", oregon) }
        answer(portlandOregon)
        answer(
            portlandMaine,
            portland("Maine", GeoCoordinate(43.65, -70.25)).apply { featureName = "Old Port" }
        )

        assertThat(suggestions.await().map { it.title }).containsExactly("Old Port", "Portland").inOrder()
    }

    @Test
    fun aSharedCountryCannotOverrideAConflictingStateForALandmark() = runTest {
        val suggestions = async { home().suggest("Portland US Old Port", oregon) }
        answer(portlandOregon)
        answer(portlandMaine.apply { featureName = "Old Port" })

        assertThat(suggestions.await().single().subtitle).isEqualTo("Portland, Oregon, United States")
    }

    @Test
    fun aCountryNamedInTheQueryCanOverrideTheMapOnRetry() = runTest {
        val submitted = async { home().resolve("Portland Australia", oregon) }
        answer(portlandOregon)
        answer(
            portland("Victoria", GeoCoordinate(-38.35, 141.60)).apply {
                countryCode = "AU"
                countryName = "Australia"
                setAddressLine(0, "Portland, Victoria, Australia")
            }
        )

        assertThat((submitted.await() as MapSearchResult.Found).place.subtitle)
            .isEqualTo("Portland, Victoria, Australia")
    }

    @Test
    fun aStreetAcrossTheCountyLineCanStillBeInTheSameCity() = runTest {
        val suggestions = async { home().suggest("Kansas City North Oak") }
        answer(
            Address(Locale.US).apply {
                locality = "Kansas City"
                adminArea = "Missouri"
                subAdminArea = "Jackson County"
                countryCode = "US"
                latitude = 39.10
                longitude = -94.58
            }
        )
        answer(
            street("North Oak Trafficway", 39.20, -94.58).apply {
                locality = "Kansas City"
                adminArea = "Missouri"
                subAdminArea = "Clay County"
                countryCode = "US"
                countryName = "United States"
            }
        )

        assertThat(suggestions.await().map { it.title })
            .containsExactly("North Oak Trafficway", "Kansas City")
            .inOrder()
    }

    private fun portland(state: String, point: GeoCoordinate) = Address(Locale.US).apply {
        locality = "Portland"
        adminArea = state
        countryCode = "US"
        countryName = "United States"
        latitude = point.latitude
        longitude = point.longitude
        setAddressLine(0, "Portland, $state, United States")
    }

    @Test
    fun aDistantTownFoundOnlyWorldwideCanStillLeadToAStop() = runTest {
        val source = AndroidStopPlaceSearchSource(
            context,
            LaunchConfigHolder(LaunchConfig()),
            policy,
            StandardTestDispatcher(testScheduler),
            forwardGeocoder = geocoder
        )
        val alps = CommunityMapRegion(THUMSEE, latitudeDelta = 0.2, longitudeDelta = 0.3)
        val search = async { source.search("Budapest Vásár", alps) }
        answer()
        answer(city)
        answer(street, square)

        assertThat(geocoder.forwardQueries).containsExactly("Budapest Vásár", "Budapest Vásár", "Vásár Budapest")
            .inOrder()
        assertThat(geocoder.forwardBounds).containsExactly(ForwardPlaceLookup.toGeocoderBounds(alps), null, null)
            .inOrder()
        val stops = (search.await() as TrailStopSearchAnswer.Found).results
        assertThat(stops.map { it.name }).containsExactly("Vásár utca", "Vásár tér", "Budapest").inOrder()
    }

    @Test
    fun aMatchingStreetInTheFirstReplyOutranksTheTownWithoutAnotherRequest() = runTest {
        val suggestions = async { home().suggest("Budapest vasar", center) }
        answer(city, square)

        assertThat(suggestions.await().map { it.title }).containsExactly("Vásár tér", "Budapest").inOrder()
        assertThat(geocoder.forwardQueries).containsExactly("Budapest vasar")
    }

    @Test
    fun submitConsidersTheSameEightCandidatesAsSuggestions() = runTest {
        geocoder.respondsImmediately = true
        geocoder.addresses = List(7) { street("Street $it", 47.50, 19.05) } + street + square
        val source = home()
        val places = source.suggest("Budapest Vásár", center)
        val submitted = source.resolve("Budapest Vásár", center)

        assertThat(places).hasSize(8)
        assertThat(places.first().title).isEqualTo("Vásár utca")
        assertThat((submitted as MapSearchResult.Found).place).isEqualTo(places.first())
        assertThat(geocoder.forwardQueries).containsExactly("Budapest Vásár", "Budapest Vásár")
    }

    @Test
    fun withoutAMapOnlyRelevantMatchesInTheRequestedTownAreAdded() = runTest {
        val suggestions = async { home().suggest("Budapest, Vásár") }
        answer(city)
        answer(
            street("Vásár tér", 47.67, 19.07).apply { locality = "Szentendre" },
            street("Vám utca", 47.50, 19.04),
            street("Vásárhelyi Pál utca", 47.47, 19.04)
        )

        assertThat(suggestions.await().map { it.title }).containsExactly("Vásárhelyi Pál utca", "Budapest").inOrder()
        assertThat(geocoder.forwardQueries).containsExactly("Budapest, Vásár", "Vásár Budapest").inOrder()
    }

    @Test
    fun aTownAndItsCountryAlreadyAnswerTheQuestion() = runTest {
        geocoder.respondsImmediately = true
        geocoder.addresses = listOf(city)
        val source = home()
        source.suggest("Budapest, Hungary", center)
        source.suggest("Budapest", center)

        assertThat(geocoder.forwardQueries).containsExactly("Budapest, Hungary", "Budapest").inOrder()
    }

    @Test
    fun dataSaverComingOnBeforeTheExtraRequestLeavesTheTown() = runTest {
        val suggestions = async { home().suggest("Budapest Vásár", center) }
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf(city))
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))

        assertThat(suggestions.await().single().title).isEqualTo("Budapest")
        assertThat(geocoder.forwardQueries).containsExactly("Budapest Vásár")
    }

    @Test
    fun aWorldwideErrorDoesNotTriggerAnotherTryEvenWhenTheFirstReplyWasJustTheTown() = runTest {
        val alps = CommunityMapRegion(THUMSEE, latitudeDelta = 0.2, longitudeDelta = 0.3)
        val suggestions = async { home().suggest("Budapest Vásár", alps) }
        answer(city)
        geocoder.forwardListeners.last().onError("HTTP 429")

        assertThat(suggestions.await().single().title).isEqualTo("Budapest")
        assertThat(geocoder.forwardQueries).containsExactly("Budapest Vásár", "Budapest Vásár")
    }

    @Test
    fun aFailedOrSilentExtraRequestDoesNotLoseTheFirstAnswer() = runTest {
        val source = home()
        val throttled = async { source.suggest("Budapest Vásár", center) }
        answer(city)
        geocoder.forwardListeners.last().onError("HTTP 429")
        assertThat(throttled.await().single().title).isEqualTo("Budapest")

        val silent = async { source.suggest("Budapest Vásár", center) }
        answer(city)
        advanceTimeBy(2_000L)
        runCurrent()
        assertThat(silent.isCompleted).isTrue()
        assertThat(silent.await().single().title).isEqualTo("Budapest")
        assertThat(geocoder.forwardQueries).hasSize(4)
    }

    @Test
    fun typingOnCancelsTheExtraRequestAndIgnoresItsLateReply() = runTest {
        val suggestions = async { home().suggest("Budapest Vásár", center) }
        answer(city)
        suggestions.cancel()
        answer(square)

        assertThat(suggestions.isCancelled).isTrue()
        assertThat(geocoder.forwardQueries).hasSize(2)
    }

    private fun TestScope.answer(vararg addresses: Address) {
        runCurrent()
        geocoder.forwardListeners.last().onGeocode(addresses.toMutableList())
        runCurrent()
    }

    private fun street(name: String, lat: Double, lon: Double) = Address(Locale.US).apply {
        featureName = name
        thoroughfare = name
        locality = "Budapest"
        countryName = "Hungary"
        latitude = lat
        longitude = lon
    }

    private fun TestScope.home() = AndroidMapPlaceSearchSource(
        context,
        policy,
        StandardTestDispatcher(testScheduler),
        geocoderBackend = geocoder
    )
}
