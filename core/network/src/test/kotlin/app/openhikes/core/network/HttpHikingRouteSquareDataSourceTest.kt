package app.openhikes.core.network

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteSquare
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.testing.CountryRouteSquareFixture
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The hiking-routes squares as the map asks for them: fetched by name from the archive the tile
 * server's manifest lists, kept on disk and in memory, drawn whole or not at all, and never asked
 * for while the network is refused or under test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HttpHikingRouteSquareDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val scopes = ArrayList<CoroutineScope>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("hiking-route-squares-test").toFile()
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun aSquareIsAskedForByNameKeptOnDiskAndDrawnFromMemoryAfterwards() = runTest {
        server.enqueue(square(thumsee))
        val harness = newHarness()

        val first = harness.source.squares(listOf(detail), allowNetwork = true)
        val second = harness.source.squares(listOf(detail), allowNetwork = true)
        val relaunched = newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = false)

        val lines = (first as HikingRouteSquaresAnswer.Squares).squares.single().lines
        assertThat(lines).isNotEmpty()
        assertThat(second).isEqualTo(first)
        assertThat((relaunched as HikingRouteSquaresAnswer.Squares).squares.single().pointCount)
            .isEqualTo(first.squares.single().pointCount)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/routes-20261201-11/11/771/550.bin")
    }

    @Test
    fun groundWithNoTileIsGroundWithNoRoutesAndIsKeptAsSuch() = runTest {
        server.enqueue(MockResponse.Builder().code(204).build())
        server.enqueue(MockResponse.Builder().code(200).build())
        val harness = newHarness()
        val sea = RouteSquareGrid.square(RouteSquareLevel.REGION, latitude = 40.0, longitude = -30.0)

        val answer = harness.source.squares(listOf(detail, sea), allowNetwork = true)
        val again = newHarness(clock = harness.clock).source.squares(listOf(detail, sea), allowNetwork = false)

        assertThat((answer as HikingRouteSquaresAnswer.Squares).squares.map { it.lines }).containsExactly(
            emptyList<Any>(),
            emptyList<Any>()
        )
        assertThat(again).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aSquareTheServerSaysIsMissingIsNotTakenForGroundWithNoRoutes() = runTest {
        server.enqueue(MockResponse.Builder().code(404).build())
        val harness = newHarness()

        assertThat(harness.source.squares(listOf(detail), allowNetwork = true))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = false))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)

        harness.clock.advanceBy(Duration.ofSeconds(61))
        server.enqueue(square(thumsee))
        val back = harness.source.squares(listOf(detail), allowNetwork = true)

        assertThat((back as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aKeptSquarePastItsMonthIsStillDrawnWhenTheServerSaysItIsMissing() = runTest {
        server.enqueue(square(thumsee))
        val harness = newHarness()
        harness.source.squares(listOf(detail), allowNetwork = true)
        harness.clock.advanceBy(Duration.ofDays(31))

        server.enqueue(MockResponse.Builder().code(404).build())
        val online = newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = true)
        val offline = newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = false)

        assertThat((online as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()
        assertThat((offline as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()
        assertThat(server.requestCount).isEqualTo(2)
    }

    /** Older versions wrote the same file for ground with no routes and for a square missing by mistake. */
    @Test
    fun anEmptySquareAnOlderVersionKeptIsDrawnOfflineAndAskedForAgainOnceOnline() = runTest {
        val clock = newHarness().clock
        fun keepAsOlderVersionsDid() = CacheDirectory(File(tempDir, "squares"), ".ohrs", clock)
            .write(RouteSquareGrid.recordName(detail), RouteSquareFile.EMPTY.encode())
        keepAsOlderVersionsDid()

        val offline = newHarness(clock = clock).source.squares(listOf(detail), allowNetwork = false)
        assertThat((offline as HikingRouteSquaresAnswer.Squares).squares.single().lines).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)

        server.enqueue(square(thumsee))
        val online = newHarness(clock = clock).source.squares(listOf(detail), allowNetwork = true)
        assertThat((online as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()

        keepAsOlderVersionsDid()
        server.enqueue(MockResponse.Builder().code(204).build())
        repeat(2) { newHarness(clock = clock).source.squares(listOf(detail), allowNetwork = true) }
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun nothingIsAskedForWhileTheNetworkIsRefusedAndNothingKeptIsUnavailable() = runTest {
        val answer = newHarness().source.squares(listOf(detail), allowNetwork = false)

        assertThat(answer).isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(server.requestCount).isEqualTo(0)
    }

    /** A tile is drawn whole or not at all, and a square that failed is left for a minute. */
    @Test
    fun aTileShortOfOneSquareGetsNoneAndTheFailedSquareIsLeftForAMinute() = runTest {
        val neighbor = RouteSquareGrid.square(RouteSquareLevel.DETAIL, latitude = 47.72, longitude = 13.1)
        server.enqueue(square(thumsee))
        server.enqueue(MockResponse.Builder().code(500).build())
        val harness = newHarness()

        assertThat(harness.source.squares(listOf(detail, neighbor), allowNetwork = true))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(harness.source.squares(listOf(neighbor), allowNetwork = true))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(server.requestCount).isEqualTo(2)

        harness.clock.advanceBy(Duration.ofSeconds(61))
        server.enqueue(MockResponse.Builder().code(204).build())
        val retried = harness.source.squares(listOf(detail, neighbor), allowNetwork = true)

        assertThat((retried as HikingRouteSquaresAnswer.Squares).squares).hasSize(2)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun aSquareThisBuildCannotReadIsNotKeptOrDrawn() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write("OHRS?".encodeToByteArray())).build())
        val harness = newHarness()

        assertThat(harness.source.squares(listOf(detail), allowNetwork = true))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(File(tempDir, "squares").listFiles().orEmpty().filter { it.name.endsWith(".ohrs") }).isEmpty()
    }

    @Test
    fun aRetiredArchiveHasTheManifestReadAgainAndTheSquareAskedOfTheNewOne() = runTest {
        server.enqueue(MockResponse.Builder().code(410).build())
        server.enqueue(square(thumsee))
        val harness = newHarness(refreshedRoutes = "routes-20261215-00")

        val answer = harness.source.squares(listOf(detail), allowNetwork = true)

        assertThat(answer).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/routes-20261201-11/11/771/550.bin")
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/routes-20261215-00/11/771/550.bin")
    }

    @Test
    fun aManifestWithNoRoutesArchiveThisBuildReadsDrawsNothing() = runTest {
        val answer = newHarness(routesArchive = null).source.squares(listOf(detail), allowNetwork = true)

        assertThat(answer).isEqualTo(HikingRouteSquaresAnswer.Unavailable)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aKeptSquarePastItsMonthIsFetchedAgainOnlineAndStillDrawnOffline() = runTest {
        server.enqueue(square(thumsee))
        val harness = newHarness()
        harness.source.squares(listOf(detail), allowNetwork = true)
        harness.clock.advanceBy(Duration.ofDays(31))

        val offline = newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = false)
        server.enqueue(MockResponse.Builder().code(503).build())
        val failing = newHarness(clock = harness.clock).source.squares(listOf(detail), allowNetwork = true)

        assertThat(offline).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(failing).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aStaleSquareDrawnOfflineIsReadAgainOnceTheNetworkComesBack() = runTest {
        server.enqueue(square(thumsee))
        val harness = newHarness()
        harness.source.squares(listOf(detail), allowNetwork = true)
        harness.clock.advanceBy(Duration.ofDays(31))
        val source = newHarness(clock = harness.clock).source

        val offline = source.squares(listOf(detail), allowNetwork = false)
        server.enqueue(MockResponse.Builder().code(503).build())
        val failed = source.squares(listOf(detail), allowNetwork = true)
        val withinRetryWindow = source.squares(listOf(detail), allowNetwork = true)

        assertThat(offline).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(failed).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(withinRetryWindow).isInstanceOf(HikingRouteSquaresAnswer.Squares::class.java)
        assertThat(server.requestCount).isEqualTo(2)

        harness.clock.advanceBy(Duration.ofSeconds(61))
        server.enqueue(square(thumsee))
        source.squares(listOf(detail), allowNetwork = true)
        source.squares(listOf(detail), allowNetwork = true)

        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun aSquareThatArrivesIsAnnouncedSoTilesDrawnWithoutItAskAgain() = runTest {
        server.enqueue(square(thumsee))
        val harness = newHarness()

        harness.source.arrivals.test {
            harness.source.squares(listOf(detail), allowNetwork = true)
            assertThat(awaitItem()).containsExactly(detail)
            harness.source.squares(listOf(detail), allowNetwork = true)
            expectNoEvents()
        }
    }

    @Test
    fun aUiTestingLaunchNeverReachesTheServerAndDrawsNoRoutes() = runTest {
        val answer = newHarness(launchConfig = LaunchConfig(isUiTesting = true)).source
            .squares(listOf(detail), allowNetwork = true)

        assertThat((answer as HikingRouteSquaresAnswer.Squares).squares.single().lines).isEmpty()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun aTemporaryFileAKilledProcessLeftIsGoneOnceTheCacheIsRead() = runTest {
        val harness = newHarness()
        val leftover = leftoverTemporaryFile(
            File(tempDir, "squares"),
            "${RouteSquareGrid.recordName(detail)}.ohrs",
            harness.clock
        )

        assertThat(harness.source.squares(listOf(detail), allowNetwork = false))
            .isEqualTo(HikingRouteSquaresAnswer.Unavailable)

        assertThat(leftover.exists()).isFalse()
        assertThat(server.requestCount).isEqualTo(0)
    }

    /** Zooming out over a country asks for a dozen crowded squares at once, too many to decode together. */
    @Test
    fun squaresAskedForTogetherAreDecodedTwoAtATime() = runBlocking {
        val asked = overviewSquares(count = 6)
        repeat(asked.size) { server.enqueue(square(thumsee)) }
        val third = CyclicBarrier(HttpHikingRouteSquareDataSource.MAXIMUM_DECODED_AT_ONCE + 1)
        val metThree = AtomicBoolean()
        val threads = Executors.newFixedThreadPool(asked.size).asCoroutineDispatcher()

        val answer = threads.use { dispatcher ->
            val source = newHarness(dispatcher = dispatcher) { bytes ->
                // Passes only once three squares are being decoded together, and gives up otherwise.
                runCatching { third.await(BARRIER_MILLIS, TimeUnit.MILLISECONDS) }.onSuccess { metThree.set(true) }
                RouteSquareFile.decode(bytes)
            }.source
            source.squares(asked, allowNetwork = true)
        }

        assertThat((answer as HikingRouteSquaresAnswer.Squares).squares).hasSize(asked.size)
        assertThat(metThree.get()).isFalse()
    }

    @Test
    fun crowdedSquaresAreLetGoByWhatTheirLinesTakeNotByTheirPoints() = runTest {
        val crowded = CountryRouteSquareFixture.square(south = 46, west = 8)
        val asked = overviewSquares(count = 8)
        repeat(asked.size) { server.enqueue(square(thumsee)) }
        var decoded = 0
        val source = newHarness {
            decoded += 1
            crowded
        }.source

        for (square in asked) source.squares(listOf(square), allowNetwork = true)
        assertThat(decoded).isEqualTo(asked.size)
        source.squares(listOf(asked.last()), allowNetwork = true)
        assertThat(decoded).isEqualTo(asked.size)

        // Eight take 45 MB, over the 32 MB held, so the first is read from disk again.
        source.squares(listOf(asked.first()), allowNetwork = true)
        assertThat(decoded).isEqualTo(asked.size + 1)
    }

    private fun overviewSquares(count: Int): List<RouteSquare> = (0 until count).map { index ->
        RouteSquareGrid.square(RouteSquareLevel.OVERVIEW, latitude = 47.0, longitude = 1.0 + 4 * index)
    }

    private class Harness(val source: HttpHikingRouteSquareDataSource, val clock: TestClock)

    private suspend fun TestScope.newHarness(
        clock: TestClock = TestClock(START_EPOCH_MILLIS),
        routesArchive: String? = "routes-20261201-11",
        refreshedRoutes: String? = null,
        launchConfig: LaunchConfig = LaunchConfig(),
        readFile: (ByteArray) -> RouteSquareFile = RouteSquareFile::decode
    ): Harness = newHarness(
        dispatcher = UnconfinedTestDispatcher(testScheduler),
        clock = clock,
        routesArchive = routesArchive,
        refreshedRoutes = refreshedRoutes,
        launchConfig = launchConfig,
        readFile = readFile
    )

    @Suppress("LongParameterList")
    private suspend fun newHarness(
        dispatcher: CoroutineDispatcher,
        clock: TestClock = TestClock(START_EPOCH_MILLIS),
        routesArchive: String? = "routes-20261201-11",
        refreshedRoutes: String? = null,
        launchConfig: LaunchConfig = LaunchConfig(),
        readFile: (ByteArray) -> RouteSquareFile
    ): Harness {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> =
                MutableStateFlow(TileNetworkConditions(isOnline = true))
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value, simulatesOffline = false)
        }
        val manager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest =
                    manifest(refreshedRoutes ?: routesArchive, revision = 100)
            },
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempDir, "archives-${scopes.size}.json"),
            ioDispatcher = dispatcher
        )
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also(scopes::add)
        manager.adopt(manifest(routesArchive, revision = 99))
        val source = object : HttpHikingRouteSquareDataSource(
            httpClient = OkHttpClient(),
            archivesManager = manager,
            tileNetworkPolicy = policy,
            clock = clock,
            launchConfigHolder = LaunchConfigHolder(launchConfig),
            cacheDir = File(tempDir, "squares"),
            ioDispatcher = dispatcher,
            applicationScope = scope
        ) {
            override fun decode(bytes: ByteArray): RouteSquareFile = readFile(bytes)
        }
        return Harness(source = source, clock = clock)
    }

    private fun square(file: RouteSquareFile): MockResponse =
        MockResponse.Builder().code(200).body(Buffer().write(file.encode())).build()

    private companion object {
        const val START_EPOCH_MILLIS = 1_780_000_000_000L
        const val BARRIER_MILLIS = 300L

        val detail: RouteSquare = RouteSquareGrid.square(RouteSquareLevel.DETAIL, latitude = 47.72, longitude = 12.84)

        val thumsee = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(
                RouteSquareFile.Route(9_001, mapOf("network" to "iwn", "ref" to "E4")),
                RouteSquareFile.Route(9_004, mapOf("network" to "lwn", "ref" to "T1"))
            ),
            lines = listOf(
                RouteSquareFile.Line(
                    RouteNetwork.INTERNATIONAL,
                    listOf(0),
                    listOf(RouteSquareFile.Point(47_705_000, 12_800_000), RouteSquareFile.Point(47_718_000, 12_830_000))
                ),
                RouteSquareFile.Line(
                    RouteNetwork.LOCAL,
                    listOf(1),
                    listOf(RouteSquareFile.Point(47_718_000, 12_830_000), RouteSquareFile.Point(47_724_000, 12_825_000))
                )
            )
        )

        fun manifest(routes: String?, revision: Int) = VectorTileArchiveManifest(
            version = 1,
            revision = revision,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261201", schema = 4, maximumZoom = 15)
            ),
            routes = listOfNotNull(routes).map {
                VectorTileArchiveManifest.SquareArchive(it, generation = 1, zoom = 11)
            }
        )
    }
}
