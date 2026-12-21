package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.model.TileNetworkConditions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
    private val bavaria = CommunityMapRegion(center = THUMSEE, latitudeDelta = 0.2, longitudeDelta = 0.3)
    private val backend = TestGeocoderBackend(addresses = listOf(thumseeAddress()))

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
            tileNetworkPolicy = TestTileNetworkPolicy(TileNetworkConditions(isOnline = false)),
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
            tileNetworkPolicy = TestTileNetworkPolicy(),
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
    fun malformedCoordinatesDoNotHideValidPlacesInTheSameReply() = runTest {
        backend.addresses = listOf(
            thumseeAddress().apply { latitude = Double.NaN },
            thumseeAddress().apply { longitude = 181.0 },
            thumseeAddress()
        )
        val source = sourceWith(TestTileNetworkPolicy())

        assertThat(source.suggest("Thumsee").map { it.coordinate }).containsExactly(THUMSEE)
        assertThat((source.resolve("Thumsee") as MapSearchResult.Found).place.coordinate).isEqualTo(THUMSEE)
    }

    @Test
    fun androidSourceTimesOutStalledGeocoderIntoRetryableFailureAndRecoversOnRetry() = runTest {
        backend.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())

        val resolve = async { source.resolve("Thumsee", bavaria) }
        val suggest = async { source.suggest("Thumsee", bavaria) }
        advanceTimeBy(GEOCODER_REQUEST_TIMEOUT_MILLIS - 1)
        assertThat(resolve.isCompleted).isFalse()
        assertThat(suggest.isCompleted).isFalse()
        advanceTimeBy(1)
        runCurrent()
        assertThat(resolve.isCompleted).isTrue()
        assertThat(suggest.isCompleted).isTrue()

        assertThat(resolve.await())
            .isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.UNAVAILABLE)))
        assertThat(suggest.await()).isEmpty()
        assertThat(backend.forwardQueries).hasSize(2)

        backend.forwardListeners.first().onGeocode(mutableListOf(thumseeAddress()))
        backend.respondsImmediately = true
        val retried = source.resolve("Thumsee")
        assertThat(retried).isInstanceOf(MapSearchResult.Found::class.java)
        assertThat((retried as MapSearchResult.Found).place.title).isEqualTo("Thumsee")
    }

    @Test
    fun lateCallbacksFromACancelledSearchCannotCompleteItsReplacement() = runTest {
        backend.respondsImmediately = false
        val source = sourceWith(TestTileNetworkPolicy())
        var returned = false
        val cancelled = async {
            source.resolve("old query", bavaria)
            returned = true
        }
        runCurrent()
        val oldListener = backend.forwardListeners.single()
        cancelled.cancel()
        runCurrent()

        val replacement = async { source.suggest("Thumsee") }
        runCurrent()
        oldListener.onGeocode(mutableListOf())
        oldListener.onError("late error")
        runCurrent()
        assertThat(cancelled.isCancelled).isTrue()
        assertThat(returned).isFalse()
        assertThat(replacement.isCompleted).isFalse()
        assertThat(backend.forwardQueries).containsExactly("old query", "Thumsee").inOrder()

        backend.forwardListeners.last().onGeocode(mutableListOf(thumseeAddress()))
        backend.forwardListeners.last().onError("duplicate error")
        assertThat(replacement.await().map { it.title }).containsExactly("Thumsee")
    }

    @Test
    fun dataSaverEnabledWhileQueuedBlocksBothSearchAndSuggestions() = runTest {
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = true))
        val ioDispatcher = HeldDispatcher()
        val source = sourceWith(policy, ioDispatcher)
        val caller = UnconfinedTestDispatcher(testScheduler)

        val resolve = async(caller) { source.resolve("Thumsee", bavaria) }
        val suggest = async(caller) { source.suggest("Thumsee", bavaria) }
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
        ioDispatcher.release()

        assertThat(resolve.await()).isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE)))
        assertThat(suggest.await()).isEmpty()
        assertThat(backend.forwardQueries).isEmpty()
    }

    @Test
    fun viewportMissRechecksDataSaverBeforeGlobalFallback() = runTest {
        backend.respondsImmediately = false
        val policy = TestTileNetworkPolicy(TileNetworkConditions(isMetered = true))
        val source = sourceWith(policy)
        val bounds = AndroidMapPlaceSearchSource.toGeocoderBounds(bavaria)

        val blocked = async { source.resolve("Thumsee", bavaria) }
        runCurrent()
        backend.forwardListeners.single().onGeocode(mutableListOf())
        policy.setConditions(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))

        assertThat(blocked.await()).isEqualTo(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE)))
        assertThat(backend.forwardBounds).containsExactly(bounds)

        policy.setConditions(TileNetworkConditions(isMetered = false, isDataSaverEnabled = true))
        val allowed = async { source.resolve("Thumsee", bavaria) }
        runCurrent()
        backend.forwardListeners.last().onGeocode(mutableListOf())
        runCurrent()
        assertThat(backend.forwardBounds).containsExactly(bounds, bounds, null).inOrder()
        backend.forwardListeners.last().onGeocode(mutableListOf(thumseeAddress()))
        assertThat((allowed.await() as MapSearchResult.Found).place.title).isEqualTo("Thumsee")
    }

    @Test
    fun platformGeocoderNeverHangsWhenNoCallbackArrives() = runTest {
        ShadowGeocoder.setIsPresent(true)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = AndroidMapPlaceSearchSource(
            context = context,
            tileNetworkPolicy = TestTileNetworkPolicy(),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            requestTimeoutMillis = 500L
        )

        val result = source.resolve("Watzmann")
        assertThat(result).isInstanceOf(MapSearchResult.Failed::class.java)
    }

    private fun TestScope.sourceWith(
        policy: TestTileNetworkPolicy,
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
    ): AndroidMapPlaceSearchSource = AndroidMapPlaceSearchSource(
        context = ApplicationProvider.getApplicationContext<Context>(),
        tileNetworkPolicy = policy,
        ioDispatcher = ioDispatcher,
        geocoderBackend = backend
    )
}
