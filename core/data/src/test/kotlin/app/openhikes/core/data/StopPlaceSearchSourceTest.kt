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
