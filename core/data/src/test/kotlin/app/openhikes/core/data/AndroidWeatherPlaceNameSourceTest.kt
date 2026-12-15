package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.WeatherPlaceDescription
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
class AndroidWeatherPlaceNameSourceTest {
    private val geocoder = TestGeocoderBackend(addresses = listOf(thumseeAddress()))

    @Test
    fun offlineForecastPlaceNameNeverReachesTheGeocoderAndResumesOnceOnline() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = false))
        val source = sourceWith(policy)

        assertThat(source.resolvePlace(THUMSEE)).isNull()
        assertThat(geocoder.reverseCoordinates).isEmpty()

        policy.setConditions(TileNetworkConditions(isOnline = true))
        assertThat(source.resolvePlace(THUMSEE)).isEqualTo(WeatherPlaceDescription(cityName = "Bad Reichenhall"))
        assertThat(geocoder.reverseCoordinates).containsExactly(THUMSEE)
    }

    @Test
    fun meteredDataSaverForecastPlaceNameNeverReachesTheGeocoder() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        val source = sourceWith(policy)

        assertThat(source.resolvePlace(THUMSEE)).isNull()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    @Test
    fun dataSaverOnUnmeteredNetworkStillNamesTheForecastPlace() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = false, isDataSaverEnabled = true))
        val source = sourceWith(policy)

        assertThat(source.resolvePlace(THUMSEE)).isEqualTo(WeatherPlaceDescription(cityName = "Bad Reichenhall"))
        assertThat(geocoder.reverseCoordinates).containsExactly(THUMSEE)
    }

    @Test
    fun lookupQueuedBeforeDataSaverTakesOverNeverReachesTheGeocoder() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = true))
        val io = HeldDispatcher()
        val source = sourceWith(policy, io)

        val lookup = async(UnconfinedTestDispatcher(testScheduler)) { source.resolvePlace(THUMSEE) }
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        io.release()

        assertThat(lookup.await()).isNull()
        assertThat(geocoder.reverseCoordinates).isEmpty()
    }

    private fun TestScope.sourceWith(
        policy: TestTileNetworkPolicy,
        ioDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
    ): AndroidWeatherPlaceNameSource = AndroidWeatherPlaceNameSource(
        context = ApplicationProvider.getApplicationContext<Context>(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
        tileNetworkPolicy = policy,
        ioDispatcher = ioDispatcher,
        geocoder = geocoder
    )
}
