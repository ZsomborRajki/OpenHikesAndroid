package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.TileNetworkConditions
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

    @Test
    fun offlineStopSearchAndReverseLookupsNeverReachTheGeocoderAndResumeOnceOnline() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = false))
        val source = sourceWith(policy)

        assertThat(source.search("Thumsee").getOrThrow()).isEmpty()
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

        assertThat(source.search("Thumsee").getOrThrow()).isEmpty()
        assertThat(source.reverseName(THUMSEE)).isNull()
        assertThat(source.reverseAddress(THUMSEE)).isNull()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    @Test
    fun dataSaverOnUnmeteredNetworkStillSearchesAndNamesStopsAndPins() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = false, isDataSaverEnabled = true))
        val source = sourceWith(policy)

        val results = source.search("Thumsee").getOrThrow()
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

        assertThat(source.search("Thumsee").getOrThrow().map { it.coordinate }).containsExactly(THUMSEE)
    }

    @Test
    fun malformedReverseCoordinatesLeaveTheStopNameUnset() = runTest {
        geocoder.addresses = listOf(thumseeAddress().apply { longitude = Double.POSITIVE_INFINITY })
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.reverseName(THUMSEE)).isNull()
    }

    @Test
    fun lookupsQueuedBeforeTheNetworkDropsNeverReachTheGeocoder() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = true))
        val io = HeldDispatcher()
        val source = sourceWith(policy, io)
        val caller = UnconfinedTestDispatcher(testScheduler)

        val search = async(caller) { source.search("Thumsee").getOrThrow() }
        val name = async(caller) { source.reverseName(THUMSEE) }
        val address = async(caller) { source.reverseAddress(THUMSEE) }
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        io.release()

        assertThat(search.await()).isEmpty()
        assertThat(name.await()).isNull()
        assertThat(address.await()).isNull()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    @Test
    fun silentStopSearchFinishesAtTheDeadlineAndCanBeRetried() = runTest {
        geocoder.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        val search = async { source.search("Thumsee").getOrThrow() }

        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        assertThat(search.isCompleted).isFalse()
        advanceTimeBy(1)
        runCurrent()
        assertThat(search.isCompleted).isTrue()
        assertThat(search.await()).isEmpty()

        geocoder.forwardListeners.single().onGeocode(mutableListOf(thumseeAddress()))
        geocoder.respondsImmediately = true
        assertThat(source.search("Thumsee").getOrThrow().map { it.name }).containsExactly("Thumsee")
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
            source.search("Thumsee")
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
