package app.openhikes.core.data

import android.content.Context
import android.location.Address
import android.location.Geocoder
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowGeocoder

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapPlaceSearchSourceTest {
    @Test
    fun convertsValidRegionsAndSkipsAntimeridianOrInvalidBounds() {
        val bavaria = CommunityMapRegion(
            center = GeoCoordinate(latitude = 47.63, longitude = 13.00),
            latitudeDelta = 0.2,
            longitudeDelta = 0.3
        )
        val bounds = AndroidMapPlaceSearchSource.toGeocoderBounds(bavaria)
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
        assertThat(AndroidMapPlaceSearchSource.toGeocoderBounds(antimeridian)).isNull()

        val nonFinite = CommunityMapRegion(
            center = GeoCoordinate(latitude = 47.63, longitude = 13.00),
            latitudeDelta = Double.NaN,
            longitudeDelta = 0.2
        )
        assertThat(AndroidMapPlaceSearchSource.toGeocoderBounds(nonFinite)).isNull()
    }

    @Test
    fun classifiesGeocoderErrorMessagesAccurately() {
        assertThat(AndroidMapPlaceSearchSource.classifyGeocoderError("No result found"))
            .isEqualTo(MapSearchFailureReason.NO_RESULTS)
        assertThat(AndroidMapPlaceSearchSource.classifyGeocoderError("grpc failed: network unreachable"))
            .isEqualTo(MapSearchFailureReason.OFFLINE)
        assertThat(AndroidMapPlaceSearchSource.classifyGeocoderError("Request timed out"))
            .isEqualTo(MapSearchFailureReason.OFFLINE)
        assertThat(AndroidMapPlaceSearchSource.classifyGeocoderError("HTTP 429 quota exceeded"))
            .isEqualTo(MapSearchFailureReason.THROTTLED)
        assertThat(AndroidMapPlaceSearchSource.classifyGeocoderError("Unknown internal failure"))
            .isEqualTo(MapSearchFailureReason.UNAVAILABLE)
    }

    @Test
    fun androidSourceReturnsOfflineWhenInteractiveNetworkDenied() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = AndroidMapPlaceSearchSource(
            context = context,
            tileNetworkPolicy = StubTileNetworkPolicy(isOnline = false),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertThat(source.suggest("Berchtesgaden")).isEmpty()
        assertThat(source.resolve("Berchtesgaden"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE)))
        assertThat(source.resolve("   "))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS)))
    }

    @Test
    fun launchAwareSourceServesDeterministicScenariosAndIsolatesUnrelatedUiTests() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configHolder = LaunchConfigHolder(
            LaunchConfig(isUiTesting = true, mapSearchScenarioName = MapSearchLaunchScenarios.SEEDED)
        )
        val liveSource = AndroidMapPlaceSearchSource(
            context = context,
            tileNetworkPolicy = StubTileNetworkPolicy(isOnline = true),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val source = LaunchAwareMapPlaceSearchSource(liveSource = liveSource, launchConfigHolder = configHolder)

        val suggestions = source.suggest("konigssee")
        assertThat(suggestions.map { it.title }).containsExactly("Königssee")
        val resolved = source.resolve("budapest")
        assertThat(resolved).isInstanceOf(MapSearchResult.Found::class.java)
        assertThat((resolved as MapSearchResult.Found).place.title).isEqualTo("Budapest")
        assertThat(source.resolve("Nowhereville"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS)))

        configHolder.mergeWith {
            LaunchConfig(isUiTesting = true, mapSearchScenarioName = MapSearchLaunchScenarios.OFFLINE)
        }
        assertThat(source.suggest("Budapest")).isEmpty()
        assertThat(source.resolve("Budapest"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE)))

        configHolder.mergeWith {
            LaunchConfig(isUiTesting = true, mapSearchScenarioName = MapSearchLaunchScenarios.THROTTLED)
        }
        assertThat(source.resolve("Budapest"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.THROTTLED)))

        configHolder.mergeWith { LaunchConfig(isUiTesting = true, mapSearchScenarioName = null) }
        assertThat(source.suggest("Budapest")).isEmpty()
        assertThat(source.resolve("Budapest"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.NO_RESULTS)))
    }

    @Test
    fun androidSourceTimesOutStalledGeocoderIntoRetryableFailureAndRecoversOnRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var shouldRespond = false
        val backend = object : ForwardGeocoderBackend {
            override fun isPresent(): Boolean = true

            override fun lookup(
                context: Context,
                locale: Locale,
                query: String,
                maxResults: Int,
                bounds: GeoBoundingBox?,
                listener: Geocoder.GeocodeListener
            ) {
                if (shouldRespond) {
                    val address = Address(locale).apply {
                        featureName = "Watzmann"
                        locality = "Berchtesgaden"
                        countryName = "Germany"
                        latitude = 47.5546
                        longitude = 12.9221
                    }
                    listener.onGeocode(mutableListOf(address))
                }
            }
        }
        val source = AndroidMapPlaceSearchSource(
            context = context,
            tileNetworkPolicy = StubTileNetworkPolicy(isOnline = true),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            requestTimeoutMillis = 500L,
            geocoderBackend = backend
        )

        assertThat(source.resolve("Watzmann"))
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.UNAVAILABLE)))
        assertThat(source.suggest("Watzmann")).isEmpty()

        shouldRespond = true
        val retried = source.resolve("Watzmann")
        assertThat(retried).isInstanceOf(MapSearchResult.Found::class.java)
        assertThat((retried as MapSearchResult.Found).place.title).isEqualTo("Watzmann")
    }

    @Test
    fun platformGeocoderNeverHangsWhenNoCallbackArrives() = runTest {
        ShadowGeocoder.setIsPresent(true)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = AndroidMapPlaceSearchSource(
            context = context,
            tileNetworkPolicy = StubTileNetworkPolicy(isOnline = true),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            requestTimeoutMillis = 500L
        )

        val result = source.resolve("Watzmann")
        assertThat(result).isInstanceOf(MapSearchResult.Failed::class.java)
    }

    private class StubTileNetworkPolicy(private val isOnline: Boolean) : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> =
            MutableStateFlow(TileNetworkConditions(isOnline = isOnline))
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(isOnline)

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkPolicyEvaluator.evaluate(
            purpose = purpose,
            conditions = conditions.value,
            simulatesOffline = !isOnline
        )
    }
}
