package app.openhikes.core.network

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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
    fun aTileTooLongIsRefusedWithoutAskingAgainAtOnceOrKeepingIt() = runTest {
        val limit = VectorTileNetworkClient.MAX_TILE_BYTES
        server.enqueue(paddedAnswer("ground", limit + 1).build())
        server.enqueue(paddedAnswer("ground", limit).build())
        val browsed = browsedTiles(TestClock())
        val client = tileClient(StandardTestDispatcher(testScheduler), browsed = browsed)

        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Refused)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(client.heldBasemapTile(GROUND)).isNull()
        assertThat(browsed.hasEntries()).isFalse()

        // Its archive is not paused for it, and a tile at the limit is drawn.
        val atTheLimit = client.fetchBasemapTile(NEXT_TO_GROUND) as VectorTileFetchResult.Tile
        assertThat(atTheLimit.bytes.size.toLong()).isEqualTo(limit)
    }

    @Test
    fun aTileTooLongIsNotDownloadedAgainForHoursHoweverOftenTheMapAsks() = runTest {
        val clock = TestClock()
        server.enqueue(paddedAnswer("ground", VectorTileNetworkClient.MAX_TILE_BYTES + 1).build())
        server.enqueue(MockResponse.Builder().body("ground").build())
        val client = tileClient(StandardTestDispatcher(testScheduler), clock = clock)

        repeat(3) {
            assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Refused)
            clock.advanceMonotonicBy(Duration.ofMinutes(5))
        }
        assertThat(server.requestCount).isEqualTo(1)

        clock.advanceMonotonicBy(Duration.ofMillis(VectorTileNetworkClient.TOO_LONG_PAUSE_MILLIS))
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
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

        val client = tileClient(dispatcher, clock = clock)
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
        assertThat(server.requestCount).isEqualTo(1)

        clock.advanceBy(Duration.ofMillis(BrowsedVectorTiles.EXPIRY_MILLIS + 1L))
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("asked again"))
    }

    @Test
    fun aTileHeldInMemoryIsNotDrawnPastSevenDaysFromItsFetch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock()
        val policy = TestTileNetworkPolicy()
        server.enqueue(MockResponse.Builder().body("ground").build())
        val fetched = tileClient(dispatcher, policy, clock)
        fetched.fetchBasemapTile(GROUND)
        policy.setOnline(false)
        // This one reads it from the disk a day later, which does not make it a day younger.
        clock.advanceBy(Duration.ofDays(1))
        val readBack = tileClient(dispatcher, policy, clock)
        assertThat(readBack.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))

        clock.advanceBy(Duration.ofDays(6))
        for (client in listOf(fetched, readBack)) {
            assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))
        }
        clock.advanceBy(Duration.ofMillis(1))
        for (client in listOf(fetched, readBack)) {
            assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Offline)
        }
    }

    @Test
    fun aTileStillOnItsWayWhenTheCacheIsClearedIsDrawnButNotKept() = runTest {
        val policy = TestTileNetworkPolicy()
        val browsed = browsedTiles(TestClock())
        val client = tileClient(StandardTestDispatcher(testScheduler), policy, browsed = browsed)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runBlocking { browsed.clear() }
                return MockResponse.Builder().body("ground").build()
            }
        }

        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(tile("ground"))

        policy.setOnline(false)
        assertThat(browsed.hasEntries()).isFalse()
        assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Offline)
    }

    @Test
    fun anOlderArchivesLateAnswerLeavesTheTileOfTheArchiveInUse() = runTest {
        // Threads of their own: one request waits for its answer while the other is made.
        Executors.newCachedThreadPool().asCoroutineDispatcher().use { io ->
            val policy = TestTileNetworkPolicy()
            val manager = archivesManager(io, policy)
            val client = tileClient(io, policy, manager = manager)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.target.startsWith("/planet-20261220/")) {
                        MockResponse.Builder().body("current").build()
                    } else {
                        // The server moves on and the new archive's tile is kept before this answer comes.
                        runBlocking {
                            manager.adopt(MOVED_MANIFEST)
                            client.fetchBasemapTile(GROUND)
                        }
                        MockResponse.Builder().code(204).build()
                    }
            }

            assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Missing)
            assertThat(server.requestCount).isEqualTo(2)

            policy.setOnline(false)
            assertThat(tileClient(io, policy, manager = manager).fetchBasemapTile(GROUND)).isEqualTo(tile("current"))
        }
    }

    @Test
    fun aNewArchiveIsNotAskedWhenTheNetworkIsNoLongerAllowed() = runTest {
        Executors.newCachedThreadPool().asCoroutineDispatcher().use { io ->
            val policy = TestTileNetworkPolicy()
            val manager = archivesManager(io, policy)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    runBlocking { manager.adopt(MOVED_MANIFEST) }
                    policy.setOnline(false)
                    return MockResponse.Builder().code(410).build()
                }
            }
            val client = tileClient(io, policy, manager = manager)

            assertThat(client.fetchBasemapTile(GROUND)).isEqualTo(VectorTileFetchResult.Offline)
            assertThat(server.requestCount).isEqualTo(1)
        }
    }

    @Test
    fun anOlderArchivesTileIsReplacedByTheServerAndDrawnOnlyWhenTheServerDoesNotAnswer() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val policy = TestTileNetworkPolicy()
        val older = "older".encodeToByteArray()
        browsedTiles(TestClock()).run {
            val stored = BrowsedVectorTiles.StoredTile("planet-20261101", older, TestClock().nowEpochMillis())
            write("basemap-4-8-5", stored, clears()) { true }
        }
        val olderTile = VectorTileFetchResult.Tile(older, isOutdated = true)

        policy.setOnline(false)
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(olderTile)
        assertThat(tileClient(dispatcher, policy).heldBasemapTile(GROUND)).isEqualTo(older)

        policy.setOnline(true)
        server.enqueue(MockResponse.Builder().code(503).build())
        assertThat(tileClient(dispatcher, policy).fetchBasemapTile(GROUND)).isEqualTo(olderTile)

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
        assertThat(client.fetchBasemapTile(NEXT_TO_GROUND)).isEqualTo(
            VectorTileFetchResult.Paused(VectorTileNetworkClient.DEFAULT_FAILURE_PAUSE_MILLIS)
        )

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
        browsed: BrowsedVectorTiles = browsedTiles(clock),
        manager: VectorTileArchivesManager = archivesManager(dispatcher, policy, clock)
    ): VectorTileNetworkClient =
        VectorTileNetworkClient(OkHttpClient(), manager, policy, browsed, clock, dispatcher, backgroundScope)

    private fun TestScope.archivesManager(
        dispatcher: CoroutineDispatcher,
        policy: TestTileNetworkPolicy,
        clock: TestClock = TestClock()
    ): VectorTileArchivesManager {
        val base = server.url("/").toString().trimEnd('/')
        return VectorTileArchivesManager(
            manifestDataSource = HttpVectorTileManifestDataSource(OkHttpClient(), base, dispatcher),
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = base,
            stateFile = File(tempFolder.root, VectorTileArchivesManager.STATE_FILE_NAME),
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
        )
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
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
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
    fun aTileThatLeavesTheScreenLeavesTheNewArchiveToTheNextTile() = runTest {
        val listAsked = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target == "/manifest.json" -> {
                    listAsked.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    MockResponse.Builder().body(Json.encodeToString(MOVED_MANIFEST)).build()
                }

                request.target.startsWith("/planet-20261220/") -> MockResponse.Builder().body("new").build()
                else -> MockResponse.Builder().code(410).build()
            }
        }
        // Threads of their own: the test waits for the list to be asked for while a tile asks for it.
        Executors.newCachedThreadPool().asCoroutineDispatcher().use { io ->
            val client = tileClient(io)
            val first = async(io) { client.fetchBasemapTile(GROUND) }
            val second = try {
                assertThat(listAsked.await(10, TimeUnit.SECONDS)).isTrue()
                first.cancelAndJoin()
                async(io) { client.fetchBasemapTile(NEXT_TO_GROUND) }
            } finally {
                release.countDown()
            }

            assertThat(second.await()).isEqualTo(tile("new"))
        }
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
            ioDispatcher = dispatcher,
            applicationScope = backgroundScope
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
        assertThat(client.pauseRemainingMillis(source.extras!!.archiveUrl)).isGreaterThan(0L)
        assertThat(client.pauseRemainingMillis(source.basemapUrl)).isEqualTo(0L)
        // The phone's clock set back a day does not make the pause a day longer.
        clock.set(clock.now().minus(Duration.ofDays(1)))
        assertThat(client.pauseRemainingMillis(source.extras!!.archiveUrl)).isEqualTo(120_000L)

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
        val MOVED_MANIFEST = VectorTileArchiveManifest(
            version = VectorTileArchiveManifest.CURRENT_VERSION,
            revision = 1_000,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261220", schema = 4, maximumZoom = 15)
            ),
            extras = emptyList()
        )
    }
}
