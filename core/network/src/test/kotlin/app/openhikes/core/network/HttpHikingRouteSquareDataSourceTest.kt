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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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

    /**
     * Zooming out over a country asks for a dozen crowded squares at once: two are decoded at a time,
     * and the rest are not all downloaded meanwhile, to wait for that in memory.
     */
    @Test
    fun squaresAskedForTogetherAreDecodedTwoAtATimeAndNoMoreAreDownloadedThanMayWait() = runBlocking {
        val asked = overviewSquares(count = SquareArchiveServer.CONCURRENT_REQUESTS + 2)
        repeat(asked.size) { server.enqueue(square(thumsee)) }

        // Looked at only once all are let go, so that a wrong count fails the test rather than hang it.
        HoldingThreads(count = asked.size + 1).use { threads ->
            val source = newHarness(dispatcher = threads) { bytes ->
                threads.hold()
                RouteSquareFile.decode(bytes)
            }.source
            val reading = async(threads) { source.squares(asked, allowNetwork = true) }
            val decodedTogether = threads.awaitNothingLeftToRun()
            val downloaded = server.requestCount
            threads.release()
            val answer = reading.await()

            assertThat(decodedTogether).isEqualTo(2)
            assertThat(downloaded).isEqualTo(SquareArchiveServer.CONCURRENT_REQUESTS)
            assertThat((answer as HikingRouteSquaresAnswer.Squares).squares).hasSize(asked.size)
            assertThat(server.requestCount).isEqualTo(asked.size)
        }
    }

    /** Joining both would take twice the memory for one square drawn. */
    @Test
    fun aKeptSquarePastItsMonthIsDecodedOnlyWhenNoNewerOneComes() = runTest {
        server.enqueue(square(thumsee))
        val clock = newHarness().also { it.source.squares(listOf(detail), allowNetwork = true) }.clock
        clock.advanceBy(Duration.ofDays(31))
        var decoded = 0
        val countDecoded: (ByteArray) -> RouteSquareFile = { bytes ->
            decoded += 1
            RouteSquareFile.decode(bytes)
        }

        server.enqueue(MockResponse.Builder().code(503).build())
        val failing = newHarness(clock = clock, readFile = countDecoded).source
        val kept = failing.squares(listOf(detail), allowNetwork = true)
        assertThat((kept as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()
        assertThat(decoded).isEqualTo(1)

        server.enqueue(square(thumsee))
        newHarness(clock = clock, readFile = countDecoded).source.squares(listOf(detail), allowNetwork = true)
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(decoded).isEqualTo(2)
    }

    /** A square that could not be read is left alone for a minute; one there was no memory for can be read. */
    @Test
    fun runningOutOfMemoryIsNotTakenForASquareThatCannotBeRead() = runTest {
        repeat(2) { server.enqueue(square(thumsee)) }
        var isShortOfMemory = true
        val source = newHarness { bytes ->
            if (isShortOfMemory) throw OutOfMemoryError("as a decoder short of memory does")
            RouteSquareFile.decode(bytes)
        }.source

        val failure = runCatching { source.squares(listOf(detail), allowNetwork = true) }.exceptionOrNull()
        isShortOfMemory = false
        val answer = source.squares(listOf(detail), allowNetwork = true)

        assertThat(failure).isInstanceOf(OutOfMemoryError::class.java)
        assertThat((answer as HikingRouteSquaresAnswer.Squares).squares.single().lines).isNotEmpty()
    }

    @Test
    fun onlySquaresNotOnThePhoneAreFetchedAheadAndDrawingThemThenAsksNothingMore() = runTest {
        var decoded = 0
        val countDecoded: (ByteArray) -> RouteSquareFile = { bytes ->
            decoded += 1
            RouteSquareFile.decode(bytes)
        }
        val harness = newHarness(readFile = countDecoded)
        harness.source.fetchMissing(listOf(detail), allowNetwork = false)
        assertThat(server.requestCount).isEqualTo(0)

        server.enqueue(square(thumsee))
        harness.source.fetchMissing(listOf(detail), allowNetwork = true)
        harness.source.squares(listOf(detail), allowNetwork = true)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(decoded).isEqualTo(1)

        val relaunched = newHarness(clock = harness.clock, readFile = countDecoded).source
        relaunched.fetchMissing(listOf(detail), allowNetwork = true)
        assertThat(decoded).isEqualTo(1)
        relaunched.squares(listOf(detail), allowNetwork = true)
        assertThat(decoded).isEqualTo(2)
        assertThat(server.requestCount).isEqualTo(1)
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
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also(scopes::add)
        val manager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest =
                    manifest(refreshedRoutes ?: routesArchive, revision = 100)
            },
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempDir, "archives-${scopes.size}.json"),
            ioDispatcher = dispatcher,
            applicationScope = scope
        )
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
