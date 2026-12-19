package app.openhikes.core.map

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.AndroidTileNetworkPolicy
import app.openhikes.core.network.ObservedNetworkCapabilities
import app.openhikes.core.network.SystemNetworkListener
import app.openhikes.core.network.SystemNetworkRegistration
import app.openhikes.core.network.SystemNetworkSnapshot
import app.openhikes.core.network.SystemNetworkSource
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.network.VectorTileManifestDataSource
import app.openhikes.core.network.VectorTileNetworkClient
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.maplibre.compose.sources.TileCoordinate
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidMapNetworkPolicyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val appScope = CoroutineScope(SupervisorJob() + testDispatcher)

    @After
    fun tearDown() {
        appScope.cancel()
    }

    @Test
    fun reactsLiveToDataSaverBroadcastAndLaunchConfigOfflineChanges() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        val shadowConnectivity = shadowOf(connectivityManager)
        val activeNetwork = requireNotNull(connectivityManager.activeNetwork)

        val meteredCaps = ShadowNetworkCapabilities.newInstance()
        val shadowCaps = shadowOf(meteredCaps)
        shadowCaps.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowCaps.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowConnectivity.setNetworkCapabilities(activeNetwork, meteredCaps)
        shadowConnectivity.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED)

        val launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production)
        val tilePolicy = AndroidTileNetworkPolicy(
            context = context,
            launchConfigHolder = launchConfigHolder,
            appScope = appScope
        )
        val policy = AndroidMapNetworkPolicy(tilePolicy)

        policy.allowsInteractiveMapRequests.test {
            assertThat(awaitItem()).isTrue()

            // Enable Android Data Saver on metered connection and broadcast change
            shadowConnectivity.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
            @Suppress("DEPRECATION")
            context.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(awaitItem()).isFalse()

            // Exempted (whitelisted) app under Data Saver -> remote requests resume
            shadowConnectivity.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED)
            @Suppress("DEPRECATION")
            context.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(awaitItem()).isTrue()

            // Disable Data Saver -> stays true; debug offline launch override blocks remote requests
            shadowConnectivity.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED)
            @Suppress("DEPRECATION")
            context.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED))
            shadowOf(Looper.getMainLooper()).idle()

            launchConfigHolder.mergeWith { it.copy(isUiTesting = true, simulatesOffline = true) }
            assertThat(awaitItem()).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun rendererAndTileConsumersShareOneRegistrationAndRecoverUncachedTilesAfterLastCollectorStops() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val downloadedAddress = TileAddress(z = 5, x = 17, y = 11)
        val downloadedBytes = "downloaded-pmtiles-mvt".encodeToByteArray()
        val uncachedA = TileCoordinate(5, 1L, 1L)
        val uncachedB = TileCoordinate(5, 2L, 2L)
        val uncachedC = TileCoordinate(5, 3L, 3L)
        val uncachedD = TileCoordinate(5, 4L, 4L)
        val networkBytes = "online-mvt".encodeToByteArray()
        val networkHits = AtomicInteger(0)

        val server = MockWebServer().apply {
            this.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    networkHits.incrementAndGet()
                    return MockResponse.Builder()
                        .code(200)
                        .body(Buffer().write(networkBytes))
                        .build()
                }
            }
            start()
        }

        try {
            val wifi = "wifi-1"
            val cell = "cell-2"
            val source = FakeSystemNetworkSource(
                initialSnapshot = SystemNetworkSnapshot(
                    activeNetworkId = wifi,
                    capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false),
                    isDataSaverEnabled = false
                )
            )
            val tilePolicy = AndroidTileNetworkPolicy(
                source = source,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                appScope = scope,
                stopTimeoutMillis = AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS
            )
            val mapPolicy = AndroidMapNetworkPolicy(tilePolicy)

            val offlineSource = object : OfflineTileArchiveSource {
                override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
                override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(14)
                override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(14)
                override fun readBasemapTile(address: TileAddress): ByteArray? =
                    if (address == downloadedAddress) downloadedBytes else null
                override fun readExtrasTile(address: TileAddress): ByteArray? = null
                override fun containsTile(address: TileAddress): Boolean = address == downloadedAddress
            }
            val baseUrl = server.url("/").toString().trimEnd('/')
            val archivesManager = VectorTileArchivesManager(
                manifestDataSource = object : VectorTileManifestDataSource {
                    override suspend fun fetchManifest(): VectorTileArchiveManifest = error("Unused in test")
                },
                tileNetworkPolicy = tilePolicy,
                clock = TestClock(),
                serverBaseUrl = baseUrl,
                stateFile = File(tempFolder.root, "archives-${System.nanoTime()}.json"),
                ioDispatcher = dispatcher
            )
            val networkClient = VectorTileNetworkClient(
                okHttpClient = OkHttpClient(),
                archivesManager = archivesManager,
                tileNetworkPolicy = tilePolicy,
                clock = TestClock(),
                ioDispatcher = dispatcher
            )
            val provider = OpenHikesBasemapTileProvider(offlineSource, networkClient, tilePolicy, KeptVectorTiles.None)

            val mapValues = mutableListOf<Boolean>()
            val tileValues = mutableListOf<Boolean>()
            val mapCollector = launch(dispatcher) { mapPolicy.allowsInteractiveMapRequests.collect { mapValues += it } }
            val tileCollector = launch(dispatcher) { tilePolicy.allowsInteractiveRequests.collect { tileValues += it } }
            runCurrent()

            // Simultaneous consumers share a single Android registration.
            assertThat(source.registerCount).isEqualTo(1)
            assertThat(mapValues).containsExactly(true)
            assertThat(tileValues).containsExactly(true)

            // Wi-Fi: uncached tile hits network; downloaded tile comes from archive without hitting network.
            assertThat(provider.loadTile(uncachedA)).isEqualTo(networkBytes)
            assertThat(networkHits.get()).isEqualTo(1)
            assertThat(provider.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(downloadedBytes)
            assertThat(networkHits.get()).isEqualTo(1)

            // Wi-Fi -> metered cellular with Data Saver.
            val listener = requireNotNull(source.activeListener)
            listener.onAvailable(cell)
            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            listener.onDataSaverChanged(true)
            runCurrent()
            assertThat(mapValues).containsExactly(true, false).inOrder()
            assertThat(tileValues).containsExactly(true, false).inOrder()

            // Uncached tile skips network; downloaded tile still resolves from archive.
            val blockedError = runCatching { provider.loadTile(uncachedB) }.exceptionOrNull()
            assertThat(blockedError).isInstanceOf(TileUnavailableException::class.java)
            assertThat(networkHits.get()).isEqualTo(1)
            assertThat(provider.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(downloadedBytes)

            // Capability change on the same network (unmetered) -> both agree online.
            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = false))
            runCurrent()
            assertThat(mapValues).containsExactly(true, false, true).inOrder()
            assertThat(tileValues).containsExactly(true, false, true).inOrder()
            assertThat(provider.loadTile(uncachedC)).isEqualTo(networkBytes)
            assertThat(networkHits.get()).isEqualTo(2)

            // Late loss of the old Wi-Fi network is ignored.
            listener.onLost(wifi)
            runCurrent()
            assertThat(mapPolicy.allowsInteractiveMapRequests.value).isTrue()
            assertThat(tilePolicy.allowsInteractiveRequests.value).isTrue()

            // Return to metered + Data Saver (false), then stop every collector and wait for cleanup.
            listener.onCapabilitiesChanged(cell, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            runCurrent()
            assertThat(mapPolicy.allowsInteractiveMapRequests.value).isFalse()
            assertThat(tilePolicy.allowsInteractiveRequests.value).isFalse()

            mapCollector.cancel()
            tileCollector.cancel()
            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(source.unregisterCount).isEqualTo(1)

            // Connectivity recovers to Wi-Fi while no collector is active (StateFlow still holds stale false).
            assertThat(tilePolicy.allowsInteractiveRequests.value).isFalse()
            source.snapshot = SystemNetworkSnapshot(
                activeNetworkId = "wifi-3",
                capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false),
                isDataSaverEnabled = false
            )

            // Uncached tile lookup recovers without any consumer waking the flow.
            assertThat(provider.loadTile(uncachedD)).isEqualTo(networkBytes)
            assertThat(networkHits.get()).isEqualTo(3)
            // Downloaded tile continues to resolve from archive.
            assertThat(provider.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(downloadedBytes)
            assertThat(networkHits.get()).isEqualTo(3)
        } finally {
            server.close()
            scope.cancel()
        }
    }

    private class FakeSystemNetworkSource(initialSnapshot: SystemNetworkSnapshot) : SystemNetworkSource {
        var snapshot: SystemNetworkSnapshot = initialSnapshot
        var registerCount: Int = 0
            private set
        var unregisterCount: Int = 0
            private set
        var activeListener: SystemNetworkListener? = null
            private set

        override fun readSnapshot(): SystemNetworkSnapshot = snapshot

        override fun register(listener: SystemNetworkListener): SystemNetworkRegistration {
            registerCount += 1
            activeListener = listener
            return SystemNetworkRegistration {
                unregisterCount += 1
                if (activeListener === listener) activeListener = null
            }
        }
    }
}
