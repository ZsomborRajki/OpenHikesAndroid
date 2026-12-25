package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.model.TrailStopSearchResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
class StopPlaceSearchSourceTest {
    private val geocoder = TestGeocoderBackend(addresses = listOf(thumseeAddress()))
    private val aroundThumsee = CommunityMapRegion(center = THUMSEE, latitudeDelta = 0.2, longitudeDelta = 0.3)
    private val areaBounds = requireNotNull(ForwardPlaceLookup.toGeocoderBounds(aroundThumsee))

    @Test
    fun offlineStopSearchAndReverseLookupsNeverReachTheGeocoderAndResumeOnceOnline() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = false))
        val source = sourceWith(policy)

        assertThat(source.search("Thumsee", aroundThumsee)).isEqualTo(failed(MapSearchFailureReason.OFFLINE))
        assertThat(source.reverseName(THUMSEE)).isNull()
        assertThat(source.reverseAddress(THUMSEE)).isNull()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(geocoder.reverseCoordinates).isEmpty()

        policy.setConditions(TileNetworkConditions(isOnline = true))
        assertThat(source.reverseName(THUMSEE)).isEqualTo("Thumsee, Bad Reichenhall")
        assertThat(geocoder.reverseCoordinates).containsExactly(THUMSEE)
    }

    @Test
    fun meteredDataSaverStopSearchAndReverseLookupsNeverReachTheGeocoder() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        val source = sourceWith(policy)

        assertThat(source.search("Thumsee", aroundThumsee)).isEqualTo(failed(MapSearchFailureReason.DATA_SAVER))
        assertThat(source.reverseName(THUMSEE)).isNull()
        assertThat(source.reverseAddress(THUMSEE)).isNull()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    @Test
    fun dataSaverOnUnmeteredNetworkStillSearchesAndNamesStopsAndPins() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = false, isDataSaverEnabled = true))
        val source = sourceWith(policy)

        val results = source.search("Thumsee", null).places()
        assertThat(results.map { it.name }).containsExactly("Thumsee")
        assertThat(results.single().subtitle).isEqualTo("Thumsee 1, 83435 Bad Reichenhall, Germany")
        assertThat(source.reverseName(THUMSEE)).isEqualTo("Thumsee, Bad Reichenhall")
        assertThat(source.reverseAddress(THUMSEE)).isEqualTo("Thumsee 1, 83435 Bad Reichenhall, Germany")
        assertThat(geocoder.forwardQueries).containsExactly("Thumsee")
        assertThat(geocoder.reverseCoordinates).containsExactly(THUMSEE, THUMSEE)
    }

    @Test
    fun malformedCoordinatesDoNotHideValidStopsInTheSameReply() = runTest {
        geocoder.addresses = listOf(thumseeAddress().apply { latitude = 91.0 }, thumseeAddress())
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.search("Thumsee", null).places().map { it.coordinate }).containsExactly(THUMSEE)
    }

    @Test
    fun malformedReverseCoordinatesLeaveTheStopNameUnset() = runTest {
        geocoder.addresses = listOf(thumseeAddress().apply { longitude = Double.POSITIVE_INFINITY })
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.reverseName(THUMSEE)).isNull()
    }

    @Test
    fun aStopOnAStreetIsNamedInTheCountrysOwnOrder() = runTest {
        val source = sourceWith(TestTileNetworkPolicy())

        val names = listOf(berchtesgadenAddress(), budapestAddress(), newYorkAddress()).map { address ->
            geocoder.addresses = listOf(address)
            source.reverseName(THUMSEE)
        }

        assertThat(names).containsExactly(
            "Hanielstraße 7, Berchtesgaden",
            "Múzeum körút 14-16, Budapest",
            "1071 5th Avenue, New York"
        ).inOrder()
    }

    @Test
    fun anAddressFoundForAStopIsNamedByItsStreet() = runTest {
        geocoder.addresses = listOf(berchtesgadenAddress(), budapestAddress(), newYorkAddress())

        val names = sourceWith(TestTileNetworkPolicy()).search("Museum", null).places().map { it.name }

        assertThat(names).containsExactly("Hanielstraße 7", "Múzeum körút 14-16", "1071 5th Avenue").inOrder()
    }

    @Test
    fun aStopWhereTheGeocoderKnowsOnlyTheAreaStaysUnnamed() = runTest {
        val source = sourceWith(TestTileNetworkPolicy())
        val areas = listOf("83435", "Bad Reichenhall", "Bavaria").map { area ->
            geocoder.addresses = listOf(
                thumseeAddress().apply {
                    featureName = area
                    postalCode = "83435"
                }
            )
            source.reverseName(THUMSEE)
        }

        assertThat(areas).containsExactly(null, null, null)
    }

    @Test
    fun lookupsQueuedBeforeTheNetworkDropsNeverReachTheGeocoder() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = true))
        val io = HeldDispatcher()
        val source = sourceWith(policy, io)
        val caller = UnconfinedTestDispatcher(testScheduler)

        val search = async(caller) { source.search("Thumsee", aroundThumsee) }
        val name = async(caller) { source.reverseName(THUMSEE) }
        val address = async(caller) { source.reverseAddress(THUMSEE) }
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        io.release()

        assertThat(search.await()).isEqualTo(failed(MapSearchFailureReason.DATA_SAVER))
        assertThat(name.await()).isNull()
        assertThat(address.await()).isNull()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    @Test
    fun silentStopSearchFinishesAtTheDeadlineAndCanBeRetried() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee", null) }

        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        assertThat(search.isCompleted).isFalse()
        advanceTimeBy(1)
        runCurrent()
        assertThat(search.isCompleted).isTrue()
        assertThat(search.await()).isEqualTo(failed(MapSearchFailureReason.UNAVAILABLE))

        geocoder.forwardListeners.single().onGeocode(mutableListOf(thumseeAddress()))
        geocoder.respondsImmediately = true
        assertThat(source.search("Thumsee", null).places().map { it.name }).containsExactly("Thumsee")
    }

    @Test
    fun reverseLookupTimeoutLetsTheStopAndPinKeepTheirLocalLabels() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val name = async { source.reverseName(THUMSEE) }
        val address = async { source.reverseAddress(THUMSEE) }

        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        assertThat(name.isCompleted).isFalse()
        assertThat(address.isCompleted).isFalse()
        advanceTimeBy(1)
        runCurrent()
        assertThat(name.isCompleted).isTrue()
        assertThat(address.isCompleted).isTrue()
        assertThat(name.await()).isNull()
        assertThat(address.await()).isNull()

        geocoder.reverseListeners.forEach { it.onGeocode(mutableListOf(thumseeAddress())) }
        geocoder.respondsImmediately = true
        assertThat(source.reverseName(THUMSEE)).isEqualTo("Thumsee, Bad Reichenhall")
    }

    @Test
    fun cancellingForwardAndReverseLookupsDoesNotPublishEmptyResultsOrLateAnswers() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        var searchReturned = false
        var reverseReturned = false
        val search = async {
            source.search("Thumsee", null)
            searchReturned = true
        }
        val reverse = async {
            source.reverseName(THUMSEE)
            reverseReturned = true
        }
        runCurrent()

        search.cancel()
        reverse.cancel()
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf(thumseeAddress()))
        geocoder.reverseListeners.single().onError("late error")
        runCurrent()

        assertThat(search.isCancelled).isTrue()
        assertThat(reverse.isCancelled).isTrue()
        assertThat(searchReturned).isFalse()
        assertThat(reverseReturned).isFalse()
    }

    @Test
    fun aNameFoundInTheVisibleAreaIsNeverLookedForWorldwide() = runTest {
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.search(" Thumsee ", aroundThumsee).places().map { it.name }).containsExactly("Thumsee")
        assertThat(geocoder.forwardQueries).containsExactly("Thumsee")
        assertThat(geocoder.forwardBounds).containsExactly(areaBounds)
    }

    @Test
    fun aNameUnknownInTheVisibleAreaIsLookedForWorldwide() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee", aroundThumsee) }
        runCurrent()

        geocoder.forwardListeners.single().onGeocode(mutableListOf())
        runCurrent()
        assertThat(geocoder.forwardBounds).containsExactly(areaBounds, null).inOrder()
        assertThat(search.isCompleted).isFalse()
        geocoder.forwardListeners.last().onGeocode(mutableListOf(thumseeAddress()))

        assertThat(search.await().places().map { it.coordinate }).containsExactly(THUMSEE)
    }

    @Test
    fun aNameUnknownEverywhereIsNotFoundRatherThanAnOutage() = runTest {
        geocoder.addresses = emptyList()
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.search("Nowhereville", aroundThumsee)).isEqualTo(failed(MapSearchFailureReason.NO_RESULTS))
        assertThat(geocoder.forwardBounds).containsExactly(areaBounds, null).inOrder()
    }

    @Test
    fun theWorldwideLookupAsksTheNetworkPolicyAgain() = runTest {
        geocoder.respondsImmediately = false
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = true))
        val source = sourceWith(policy)
        val search = async { source.search("Thumsee", aroundThumsee) }
        runCurrent()

        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        geocoder.forwardListeners.single().onGeocode(mutableListOf())

        assertThat(search.await()).isEqualTo(failed(MapSearchFailureReason.DATA_SAVER))
        assertThat(geocoder.forwardBounds).containsExactly(areaBounds)
    }

    @Test
    fun aLateMissInTheAreaLeavesTheWorldwideLookupItsWholeTime() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee", aroundThumsee) }
        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        geocoder.forwardListeners.single().onGeocode(mutableListOf())
        runCurrent()
        assertThat(geocoder.forwardQueries).hasSize(2)

        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        assertThat(search.isCompleted).isFalse()
        geocoder.forwardListeners.last().onGeocode(mutableListOf(thumseeAddress()))

        assertThat(search.await().places().map { it.name }).containsExactly("Thumsee")
    }

    @Test
    fun aSilentWorldwideLookupEndsAtItsOwnLimit() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee", aroundThumsee) }
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf())
        runCurrent()

        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS)
        runCurrent()

        assertThat(search.isCompleted).isTrue()
        assertThat(search.await()).isEqualTo(failed(MapSearchFailureReason.UNAVAILABLE))
    }

    @Test
    fun aSearchCancelledInTheAreaNeverGoesWorldwide() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee", aroundThumsee) }
        runCurrent()

        search.cancel()
        runCurrent()
        geocoder.forwardListeners.single().onGeocode(mutableListOf())
        runCurrent()

        assertThat(search.isCancelled).isTrue()
        assertThat(geocoder.forwardBounds).containsExactly(areaBounds)
    }

    @Test
    fun geocoderErrorsAreToldApartFromAnUnknownName() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val messages = listOf("HTTP 404 Not Found", "HTTP 429 quota exceeded", "Service not Available", null)
        val reasons = messages.map { message ->
            val search = async { source.search("Thumsee", aroundThumsee) }
            runCurrent()
            geocoder.forwardListeners.last().onError(message)
            search.await()
        }

        assertThat(reasons).containsExactly(
            failed(MapSearchFailureReason.UNAVAILABLE),
            failed(MapSearchFailureReason.THROTTLED),
            failed(MapSearchFailureReason.UNAVAILABLE),
            failed(MapSearchFailureReason.UNAVAILABLE)
        ).inOrder()
    }

    @Test
    fun aStopIsDescribedAsHomeSearchDescribesTheSamePlace() = runTest {
        geocoder.addresses = listOf(thumseeAddress().apply { setAddressLine(0, null) })
        val homeSearch = AndroidMapPlaceSearchSource(
            context = ApplicationProvider.getApplicationContext<Context>(),
            tileNetworkPolicy = TestTileNetworkPolicy(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            geocoderBackend = geocoder
        )

        val stop = sourceWith(TestTileNetworkPolicy()).search("Thumsee", aroundThumsee).places().single()
        val place = homeSearch.suggest("Thumsee", aroundThumsee).single()

        assertThat(stop.name to stop.subtitle).isEqualTo(place.title to place.subtitle)
        assertThat(stop.subtitle).isEqualTo("Bad Reichenhall, Bavaria, Germany")
    }

    private fun failed(reason: MapSearchFailureReason) = TrailStopSearchAnswer.Failed(reason)

    private fun TrailStopSearchAnswer.places(): List<TrailStopSearchResult> =
        (this as TrailStopSearchAnswer.Found).results

    private fun TestScope.sourceWith(
        policy: TestTileNetworkPolicy,
        ioDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
    ): AndroidStopPlaceSearchSource = AndroidStopPlaceSearchSource(
        context = ApplicationProvider.getApplicationContext<Context>(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
        tileNetworkPolicy = policy,
        ioDispatcher = ioDispatcher,
        forwardGeocoder = geocoder,
        reverseGeocoder = geocoder
    )
}
