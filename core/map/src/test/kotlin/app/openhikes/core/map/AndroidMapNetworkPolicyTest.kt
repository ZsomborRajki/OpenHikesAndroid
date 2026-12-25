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
import app.openhikes.core.network.BrowsedVectorTiles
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
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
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
    fun rendererAndTileConsumersShareOneRegistrationAndAgreeAcrossTheCallbackSequence() = runTest {
        withTileFixture { fixture ->
            val mapValues = mutableListOf<Boolean>()
            val tileValues = mutableListOf<Boolean>()
            val mapCollector = launch(fixture.dispatcher) {
                fixture.mapPolicy.allowsInteractiveMapRequests.collect { mapValues += it }
            }
            val tileCollector = launch(fixture.dispatcher) {
                fixture.tilePolicy.allowsInteractiveRequests.collect { tileValues += it }
            }
            runCurrent()

            // Simultaneous consumers share a single Android registration.
            assertThat(fixture.source.registerCount).isEqualTo(1)
            assertThat(mapValues).containsExactly(true)
            assertThat(tileValues).containsExactly(true)
            assertThat(fixture.loadUncachedReachesNetwork(1L)).isTrue()
            fixture.assertDownloadedTileStaysLocal()

            // Wi-Fi -> metered cellular with Data Saver: an uncached tile skips the network.
            val listener = requireNotNull(fixture.source.activeListener)
            listener.onAvailable(CELL)
            listener.onCapabilitiesChanged(CELL, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            listener.onDataSaverChanged(true)
            runCurrent()
            assertThat(mapValues).containsExactly(true, false).inOrder()
            assertThat(tileValues).containsExactly(true, false).inOrder()
            assertThat(fixture.loadUncachedReachesNetwork(2L)).isFalse()
            fixture.assertDownloadedTileStaysLocal()

            // Capability change on the same network (unmetered) -> both agree online.
            listener.onCapabilitiesChanged(CELL, ObservedNetworkCapabilities(hasInternet = true, isMetered = false))
            runCurrent()
            assertThat(mapValues).containsExactly(true, false, true).inOrder()
            assertThat(tileValues).containsExactly(true, false, true).inOrder()
            assertThat(fixture.loadUncachedReachesNetwork(3L)).isTrue()

            // Late loss of the old Wi-Fi network is ignored.
            listener.onLost(WIFI)
            runCurrent()
            assertThat(fixture.mapPolicy.allowsInteractiveMapRequests.value).isTrue()
            assertThat(fixture.tilePolicy.allowsInteractiveRequests.value).isTrue()
            mapCollector.cancel()
            tileCollector.cancel()
        }
    }

    @Test
    fun uncachedTilesRecoverAfterTheLastCollectorStoppedWithoutReadingOnTheLoader() = runTest {
        withTileFixture { fixture ->
            val collector = launch(fixture.dispatcher) { fixture.mapPolicy.allowsInteractiveMapRequests.collect {} }
            runCurrent()
            val listener = requireNotNull(fixture.source.activeListener)
            listener.onAvailable(CELL)
            listener.onCapabilitiesChanged(CELL, ObservedNetworkCapabilities(hasInternet = true, isMetered = true))
            listener.onDataSaverChanged(true)
            runCurrent()
            assertThat(fixture.mapPolicy.allowsInteractiveMapRequests.value).isFalse()

            collector.cancel()
            advanceTimeBy(AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS + 1L)
            runCurrent()
            assertThat(fixture.source.unregisterCount).isEqualTo(1)

            // Connectivity recovers to Wi-Fi while no collector is active (the flow still holds false).
            fixture.source.snapshot = SystemNetworkSnapshot(
                activeNetworkId = "wifi-3",
                capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false)
            )
            assertThat(fixture.tilePolicy.allowsInteractiveRequests.value).isFalse()

            // An uncached tile recovers without any consumer waking the flow, bootstrapping one
            // observation rather than reading Android's services on the loading caller.
            val readsOffObservation = fixture.source.readsWhileUnregistered
            assertThat(fixture.loadUncachedReachesNetwork(4L)).isTrue()
            assertThat(fixture.loadUncachedReachesNetwork(5L)).isTrue()
            assertThat(fixture.source.registerCount).isEqualTo(2)
            assertThat(fixture.source.readsWhileUnregistered).isEqualTo(readsOffObservation)
            fixture.assertDownloadedTileStaysLocal()
        }
    }

    private suspend fun TestScope.withTileFixture(block: suspend TestScope.(TileFixture) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val networkHits = AtomicInteger(0)
        val server = MockWebServer().apply {
            this.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    networkHits.incrementAndGet()
                    return MockResponse.Builder().code(200).body(Buffer().write(NETWORK_BYTES)).build()
                }
            }
            start()
        }
        try {
            val source = FakeSystemNetworkSource(
                initialSnapshot = SystemNetworkSnapshot(
                    activeNetworkId = WIFI,
                    capabilities = ObservedNetworkCapabilities(hasInternet = true, isMetered = false)
                )
            )
            val tilePolicy = AndroidTileNetworkPolicy(
                source = source,
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
                appScope = scope,
                stopTimeoutMillis = AndroidTileNetworkPolicy.STOP_TIMEOUT_MILLIS
            )
            val archivesManager = VectorTileArchivesManager(
                manifestDataSource = object : VectorTileManifestDataSource {
                    override suspend fun fetchManifest(): VectorTileArchiveManifest = error("Unused in test")
                },
                tileNetworkPolicy = tilePolicy,
                clock = TestClock(),
                serverBaseUrl = server.url("/").toString().trimEnd('/'),
                stateFile = File(tempFolder.root, "archives-${System.nanoTime()}.json"),
                ioDispatcher = dispatcher,
                applicationScope = backgroundScope
            )
            val networkClient = VectorTileNetworkClient(
                okHttpClient = OkHttpClient(),
                archivesManager = archivesManager,
                tileNetworkPolicy = tilePolicy,
                browsedTiles = BrowsedVectorTiles(tempFolder.newFolder(), TestClock()),
                clock = TestClock(),
                ioDispatcher = dispatcher,
                applicationScope = backgroundScope
            )
            val provider = OpenHikesBasemapTileProvider(DownloadedTile, networkClient, KeptVectorTiles.None)
            block(
                TileFixture(dispatcher, source, tilePolicy, AndroidMapNetworkPolicy(tilePolicy), provider, networkHits)
            )
        } finally {
            server.close()
            scope.cancel()
        }
    }

    private class TileFixture(
        val dispatcher: TestDispatcher,
        val source: FakeSystemNetworkSource,
        val tilePolicy: AndroidTileNetworkPolicy,
        val mapPolicy: AndroidMapNetworkPolicy,
        private val provider: OpenHikesBasemapTileProvider,
        private val networkHits: AtomicInteger
    ) {
        /** Loads an uncached tile and answers whether it came from the network rather than being refused. */
        suspend fun loadUncachedReachesNetwork(x: Long): Boolean {
            val hitsBefore = networkHits.get()
            val loaded = runCatching { provider.loadTile(TileCoordinate(5, x, x)) }
            loaded.exceptionOrNull()?.let { assertThat(it).isInstanceOf(TileUnavailableException::class.java) }
            val reached = networkHits.get() == hitsBefore + 1
            if (reached) assertThat(loaded.getOrNull()).isEqualTo(NETWORK_BYTES)
            return reached
        }

        suspend fun assertDownloadedTileStaysLocal() {
            val hitsBefore = networkHits.get()
            assertThat(provider.loadTile(TileCoordinate(5, 17L, 11L))).isEqualTo(DOWNLOADED_BYTES)
            assertThat(networkHits.get()).isEqualTo(hitsBefore)
        }
    }

    private object DownloadedTile : OfflineTileArchiveSource {
        private val downloaded = TileAddress(z = 5, x = 17, y = 11)
        override val archiveRevision: StateFlow<Long> = MutableStateFlow(1L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(14)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(14)
        override fun readBasemapTile(address: TileAddress): ByteArray? =
            if (address == downloaded) DOWNLOADED_BYTES else null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = address == downloaded
    }

    private class FakeSystemNetworkSource(initialSnapshot: SystemNetworkSnapshot) : SystemNetworkSource {
        var snapshot: SystemNetworkSnapshot = initialSnapshot
        var registerCount: Int = 0
            private set
        var unregisterCount: Int = 0
            private set
        var activeListener: SystemNetworkListener? = null
            private set
        var readsWhileUnregistered: Int = 0
            private set

        override fun readSnapshot(): SystemNetworkSnapshot {
            if (activeListener == null) readsWhileUnregistered += 1
            return snapshot
        }

        override fun register(listener: SystemNetworkListener): SystemNetworkRegistration {
            registerCount += 1
            activeListener = listener
            return SystemNetworkRegistration {
                unregisterCount += 1
                if (activeListener === listener) activeListener = null
            }
        }
    }

    private companion object {
        const val WIFI = "wifi-1"
        const val CELL = "cell-2"
        val NETWORK_BYTES = "online-mvt".encodeToByteArray()
        val DOWNLOADED_BYTES = "downloaded-pmtiles-mvt".encodeToByteArray()
    }
}
