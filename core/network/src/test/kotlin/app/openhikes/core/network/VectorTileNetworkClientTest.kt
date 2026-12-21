package app.openhikes.core.network

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VectorTileNetworkClientTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun cancellingFirstReaderKeepsTheResponseForAnotherReaderAndTheCache() = runTest {
        val received = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                received.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                return MockResponse.Builder().body("shared").build()
            }
        }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val client = tileClient(io)
            val tile = TileAddress(4, 8, 5)
            val first = async(start = CoroutineStart.UNDISPATCHED) { client.fetchBasemapTile(tile) }
            val second = try {
                assertThat(received.await(10, TimeUnit.SECONDS)).isTrue()
                // The policy answers synchronously. Undispatched runs through joining to await().
                val joined = async(start = CoroutineStart.UNDISPATCHED) { client.fetchBasemapTile(tile) }
                first.cancelAndJoin()
                assertThat(joined.isCompleted).isFalse()
                joined
            } finally {
                release.countDown()
            }
            val expected = VectorTileFetchResult.Tile("shared".encodeToByteArray())
            assertThat(second.await()).isEqualTo(expected)
            assertThat(client.fetchBasemapTile(tile)).isEqualTo(expected)
            assertThat(server.requestCount).isEqualTo(1)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun abandonedOrNewlyOfflineQueuedDownloadsDoNotReachTheServer() = runTest {
        val policy = TestTileNetworkPolicy()
        val client = tileClient(StandardTestDispatcher(testScheduler), policy)
        val tile = TileAddress(4, 8, 5)
        server.enqueue(MockResponse.Builder().code(404).build())
        async(UnconfinedTestDispatcher(testScheduler)) { client.fetchBasemapTile(tile) }.cancelAndJoin()
        val queued = async(start = CoroutineStart.UNDISPATCHED) { client.fetchBasemapTile(tile) }
        policy.setOnline(false)
        assertThat(queued.await()).isEqualTo(VectorTileFetchResult.Offline)
        assertThat(server.requestCount).isEqualTo(0)
        policy.setOnline(true)
        repeat(2) {
            assertThat(client.fetchBasemapTile(tile)).isEqualTo(VectorTileFetchResult.Missing)
        }
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aReaderDelayedBeforeCacheAdmissionSeesTheCompletedTile() = runTest {
        val release = CompletableDeferred<Unit>()
        val policy = TestTileNetworkPolicy()
        policy.beforeDecision = { release.await() }
        val client = tileClient(StandardTestDispatcher(testScheduler), policy)
        val tile = TileAddress(4, 8, 5)
        server.enqueue(MockResponse.Builder().body("ready").build())
        server.enqueue(MockResponse.Builder().code(404).build())
        val delayed = async(start = CoroutineStart.UNDISPATCHED) { client.fetchBasemapTile(tile) }
        policy.beforeDecision = {}
        val ready = client.fetchBasemapTile(tile)
        release.complete(Unit)
        assertThat(delayed.await()).isEqualTo(ready)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aRefusedRequestCanBeRetried() = runTest {
        server.enqueue(MockResponse.Builder().code(403).build())
        server.enqueue(MockResponse.Builder().body("retried").build())
        val client = tileClient(StandardTestDispatcher(testScheduler))
        val tile = TileAddress(4, 8, 5)
        assertThat(client.fetchBasemapTile(tile)).isEqualTo(VectorTileFetchResult.Refused)
        assertThat(client.fetchBasemapTile(tile)).isEqualTo(VectorTileFetchResult.Tile("retried".encodeToByteArray()))
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aTileLoadedOnlineIsAnsweredWithNoConnectionByThisLaunchAndTheNext() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = TestTileNetworkPolicy()
        val client = tileClient(dispatcher, policy)
        server.enqueue(MockResponse.Builder().body("ground").build())
        server.enqueue(MockResponse.Builder().code(204).build())
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
        assertThat(client.fetchExtrasTile(GROUND)).isEqualTo(VectorTileFetchResult.Missing)

        policy.setOnline(false)
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))

        // A launch of its own: nothing in memory, the same directory.
        val relaunched = tileClient(dispatcher, policy)
        assertThat(relaunched.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
        assertThat(relaunched.fetchExtrasTile(GROUND)).isEqualTo(VectorTileFetchResult.Missing)
        assertThat(relaunched.fetchBasemapTile(NEXT_TO_GROUND)).isEqualTo(VectorTileFetchResult.Offline)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aTileBrowsedFromTheArchiveInUseCostsNoRequestUntilItExpires() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock()
        server.enqueue(MockResponse.Builder().body("ground").build())
        server.enqueue(MockResponse.Builder().body("asked again").build())
        tileClient(dispatcher, clock = clock).fetchBasemapTile(GROUND)

        assertThat(tileClient(dispatcher, clock = clock).fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
        assertThat(server.requestCount).isEqualTo(1)

        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        assertThat(tileClient(dispatcher, clock = clock).fetchBasemapTile(GROUND)).isEqualTo(tile("asked again"))
    }

    @Test
    fun anOlderArchivesTileIsReplacedByTheServerAndDrawnOnlyWhenTheServerDoesNotAnswer() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = TestTileNetworkPolicy()
        browsedTiles(TestClock()).write(
            "basemap-4-8-5",
            BrowsedVectorTiles.StoredTile("planet-20261101", "older".encodeToByteArray())
        )

        policy.setOnline(false)
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(tile("older"))
        assertThat(tileClient(dispatcher, policy).heldBasemapTile(GROUND)).isEqualTo("older".encodeToByteArray())

        policy.setOnline(true)
        server.enqueue(MockResponse.Builder().code(503).build())
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(tile("older"))

        server.enqueue(MockResponse.Builder().body("newer").build())
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(tile("newer"))
        policy.setOnline(false)
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(tile("newer"))
    }

    @Test
    fun clearingTheBrowsedTilesLeavesNothingToAnswerWithoutAConnection() = runTest {
        val policy = TestTileNetworkPolicy()
        val browsed = browsedTiles(TestClock())
        val client = tileClient(StandardTestDispatcher(testScheduler), policy, browsed = browsed)
        server.enqueue(MockResponse.Builder().body("ground").build())
        client.fetchBasemapTile(GROUND)
        assertThat(browsed.hasEntries()).isTrue()

        browsed.clear()

        policy.setOnline(false)
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Offline)
        assertThat(client.heldBasemapTile(GROUND)).isNull()
        assertThat(browsed.byteCount()).isEqualTo(0L)
    }

    @Test
    fun aPausedArchiveIsStillToldApartFromNoConnection() = runTest {
        val policy = TestTileNetworkPolicy()
        val client = tileClient(StandardTestDispatcher(testScheduler), policy)
        server.enqueue(MockResponse.Builder().code(503).build())
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Unavailable)
        assertThat(client.fetchBasemapTile(NEXT_TO_GROUND)).isEqualTo(VectorTileFetchResult.Unavailable)

        policy.setOnline(false)

        assertThat(client.fetchBasemapTile(NEXT_TO_GROUND)).isEqualTo(VectorTileFetchResult.Offline)
        assertThat(server.requestCount).isEqualTo(1)
    }

    private fun tile(content: String) = VectorTileFetchResult.Tile(content.encodeToByteArray())

    private fun browsedTiles(clock: TestClock) =
        BrowsedVectorTiles(File(tempFolder.root, BrowsedVectorTiles.CACHE_DIR_NAME), clock)

    private fun TestScope.tileClient(
        dispatcher: CoroutineDispatcher,
        policy: TestTileNetworkPolicy = TestTileNetworkPolicy(),
        clock: TestClock = TestClock(),
        browsed: BrowsedVectorTiles = browsedTiles(clock)
    ): VectorTileNetworkClient {
        val http = OkHttpClient()
        val base = server.url("/").toString().trimEnd('/')
        val manager = VectorTileArchivesManager(
            manifestDataSource = HttpVectorTileManifestDataSource(http, base, dispatcher),
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = base,
            stateFile = File(tempFolder.root, VectorTileArchivesManager.STATE_FILE_NAME),
            ioDispatcher = dispatcher
        )
        return VectorTileNetworkClient(http, manager, policy, browsed, clock, dispatcher, backgroundScope)
    }

    @Test
    fun refreshesManifestOnHttp410AndRetriesAgainstNewArchive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(initialEpochMillis = 1_000_000L)
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header(OpenHikesUserAgent.HEADER_NAME, OpenHikesUserAgent.build(AppBuildInfo("1.0", 1)))
                        .build()
                )
            }
            .build()
        val seenUserAgents = mutableListOf<String?>()
        val expectedTileBytes = "new-archive-mvt-bytes".encodeToByteArray()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seenUserAgents.add(request.headers[OpenHikesUserAgent.HEADER_NAME])
                return when (request.target) {
                    "/planet-20261118/4/8/5.mvt" -> MockResponse.Builder().code(410).build()
                    "/manifest.json" -> MockResponse.Builder()
                        .code(200)
                        .body(
                            """
                            {
                              "version": 1,
                              "revision": 12,
                              "basemaps": [
                                { "name": "planet-20261125", "schema": 4, "maximumZoom": 15 }
                              ],
                              "extras": [
                                { "name": "extras-20261125-00", "generation": 2, "minimumZoom": 4 }
                              ]
                            }
                            """.trimIndent()
                        )
                        .build()

                    "/planet-20261125/4/8/5.mvt" -> MockResponse.Builder()
                        .code(200)
                        .body(okio.Buffer().write(expectedTileBytes))
                        .build()

                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val policy = TestTileNetworkPolicy()
        val manifestSource = HttpVectorTileManifestDataSource(okHttp, baseUrl, dispatcher)
        val archivesManager = VectorTileArchivesManager(
            manifestDataSource = manifestSource,
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempFolder.root, VectorTileArchivesManager.STATE_FILE_NAME),
            ioDispatcher = dispatcher
        )
        val client = VectorTileNetworkClient(
            okHttpClient = okHttp,
            archivesManager = archivesManager,
            tileNetworkPolicy = policy,
            browsedTiles = browsedTiles(clock),
            clock = clock,
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
        )

        val result = client.fetchBasemapTile(TileAddress(4, 8, 5))
        assertThat(result).isEqualTo(VectorTileFetchResult.Tile(expectedTileBytes))
        assertThat(archivesManager.activeSource.value?.basemapArchiveName).isEqualTo("planet-20261125")
        assertThat(seenUserAgents.filterNotNull().first()).contains("OpenHikes/1.0 (Android;")
    }

    @Test
    fun extrasHttp503PausesOnlyExtrasArchiveAndNotBasemap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(initialEpochMillis = 2_000_000L)
        val okHttp = OkHttpClient()
        val basemapBytes = "basemap-tile".encodeToByteArray()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/extras-20261122-00/6/30/20.mvt" -> MockResponse.Builder()
                    .code(503)
                    .addHeader("Retry-After", "120")
                    .build()

                "/planet-20261118/6/30/20.mvt" -> MockResponse.Builder()
                    .code(200)
                    .body(okio.Buffer().write(basemapBytes))
                    .build()

                else -> MockResponse.Builder().code(404).build()
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val policy = TestTileNetworkPolicy()
        val manifestSource = HttpVectorTileManifestDataSource(okHttp, baseUrl, dispatcher)
        val archivesManager = VectorTileArchivesManager(
            manifestDataSource = manifestSource,
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempFolder.root, VectorTileArchivesManager.STATE_FILE_NAME),
            ioDispatcher = dispatcher
        )
        val client = VectorTileNetworkClient(
            okHttpClient = okHttp,
            archivesManager = archivesManager,
            tileNetworkPolicy = policy,
            browsedTiles = browsedTiles(clock),
            clock = clock,
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
        )

        val extrasResult = client.fetchExtrasTile(TileAddress(6, 30, 20))
        assertThat(extrasResult).isEqualTo(VectorTileFetchResult.Unavailable)

        val source = archivesManager.activeSource.value!!
        assertThat(client.isArchivePaused(source.extras!!.archiveUrl)).isTrue()
        assertThat(client.isArchivePaused(source.basemapUrl)).isFalse()

        val basemapResult = client.fetchBasemapTile(TileAddress(6, 30, 20))
        assertThat(basemapResult).isEqualTo(VectorTileFetchResult.Tile(basemapBytes))
    }

    private class TestTileNetworkPolicy : TileNetworkPolicy {
        private val conditionsFlow = MutableStateFlow(TileNetworkConditions())
        override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        var beforeDecision: suspend () -> Unit = {}

        override suspend fun awaitDecision(purpose: TileNetworkPurpose): TileNetworkDecision {
            beforeDecision()
            return decide(purpose)
        }

        fun setOnline(online: Boolean) {
            conditionsFlow.value = TileNetworkConditions(isOnline = online)
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)
    }

    private companion object {
        val GROUND = TileAddress(4, 8, 5)
        val NEXT_TO_GROUND = TileAddress(4, 9, 5)
    }
}
