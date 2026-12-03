package app.openhikes.core.network

import app.openhikes.core.common.community.TrailCellFile
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RawTrailRelation
import app.openhikes.core.model.RawTrailWay
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpTrailCellDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("trail-cells-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun fetchesDecodesCachesTrailsAndEmptyCellsWithoutSecondNetworkRequest() = runTest {
        val populatedCell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val emptyCell = TrailCell(row = populatedCell.row, column = populatedCell.column + 1)
        val populatedBytes = sampleTrailCellBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/trails-20261122-00/11/${populatedCell.column}/${populatedCell.row}.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(populatedBytes)).build()
                "/trails-20261122-00/11/${emptyCell.column}/${emptyCell.row}.bin" ->
                    MockResponse.Builder().code(204).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }

        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val first = harness.dataSource.readCells(listOf(populatedCell, emptyCell))
        val second = harness.dataSource.readCells(listOf(populatedCell, emptyCell))

        assertThat(first).isInstanceOf(TrailCellsBatchAnswer.Complete::class.java)
        val complete = first as TrailCellsBatchAnswer.Complete
        assertThat(complete.cells[populatedCell]?.relations).hasSize(1)
        assertThat(complete.cells[emptyCell]).isEqualTo(TrailCellFile.EMPTY)
        assertThat(second).isEqualTo(first)
        assertThat(server.requestCount).isEqualTo(2)
        harness.scope.cancel()
    }

    @Test
    fun retiresArchiveOn410RefreshesManifestAndRetriesBatch() = runTest {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val payload = sampleTrailCellBytes()
        val manifestFetches = AtomicInteger(0)
        val v1 = manifestWithTrails("trails-20261120-00", revision = 11)
        val v2 = manifestWithTrails("trails-20261122-00", revision = 12)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/trails-20261120-00/11/${cell.column}/${cell.row}.bin" -> MockResponse.Builder().code(410).build()
                "/trails-20261122-00/11/${cell.column}/${cell.row}.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }

        val harness = createDataSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            manifestProvider = { if (manifestFetches.incrementAndGet() == 1) v1 else v2 }
        )
        val answer = harness.dataSource.readCells(listOf(cell))

        assertThat(answer).isInstanceOf(TrailCellsBatchAnswer.Complete::class.java)
        assertThat((answer as TrailCellsBatchAnswer.Complete).cells[cell]?.relations).hasSize(1)
        assertThat(manifestFetches.get()).isEqualTo(2)
        harness.scope.cancel()
    }

    @Test
    fun enforces429CooldownAndReturnsOfflineWhenPolicyBlocks() = runTest {
        val cellA = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val cellB = TrailCell(row = cellA.row, column = cellA.column + 1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
        }

        val onlineHarness = createDataSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            cacheSubdir = "cooldown"
        )
        val rateLimited = onlineHarness.dataSource.readCells(listOf(cellA))
        val duringCooldown = onlineHarness.dataSource.readCells(listOf(cellB))
        assertThat(rateLimited).isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.RATE_LIMITED))
        assertThat(duringCooldown).isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(1)

        val offlineHarness = createDataSource(
            allowsNetwork = false,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            cacheSubdir = "offline"
        )
        val offline = offlineHarness.dataSource.readCells(listOf(cellA))
        assertThat(offline).isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.OFFLINE))
        onlineHarness.scope.cancel()
        offlineHarness.scope.cancel()
    }

    private fun sampleTrailCellBytes(): ByteArray = TrailCellFile.fromRaw(
        listOf(
            RawTrailRelation(
                relationId = 10_411L,
                tags = mapOf("type" to "route", "route" to "hiking", "name" to "Almbachklamm Trail"),
                ways = listOf(
                    RawTrailWay(
                        role = "",
                        coordinates = listOf(
                            GeoCoordinate(47.6680, 13.0250),
                            GeoCoordinate(47.6740, 13.0190),
                            GeoCoordinate(47.6810, 13.0120)
                        )
                    )
                )
            )
        )
    ).encode()

    private fun manifestWithTrails(name: String, revision: Int): VectorTileArchiveManifest = VectorTileArchiveManifest(
        version = 1,
        revision = revision,
        basemaps = listOf(
            VectorTileArchiveManifest.BasemapArchive("planet-20261118", schema = 4, maximumZoom = 15)
        ),
        trails = listOf(
            VectorTileArchiveManifest.SquareArchive(name = name, generation = 1, zoom = 11)
        )
    )

    private data class Harness(val dataSource: HttpTrailCellDataSource, val clock: TestClock, val scope: CoroutineScope)

    private fun createDataSource(
        allowsNetwork: Boolean,
        ioDispatcher: CoroutineDispatcher,
        cacheSubdir: String = "trail_cells",
        manifestProvider: suspend () -> VectorTileArchiveManifest = {
            manifestWithTrails("trails-20261122-00", revision = 11)
        }
    ): Harness {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val conditions = TileNetworkConditions(isOnline = allowsNetwork)
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(allowsNetwork)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions, simulatesOffline = !allowsNetwork)
        }
        val clock = TestClock(1_780_000_000_000L)
        val manager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest = manifestProvider()
            },
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempDir, "archives_$cacheSubdir.json"),
            ioDispatcher = ioDispatcher
        )
        if (allowsNetwork) {
            runBlocking { manager.refresh() }
            clock.advanceBy(Duration.ofSeconds(65L))
        }
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        val dataSource = HttpTrailCellDataSource(
            httpClient = OkHttpClient(),
            archivesManager = manager,
            tileNetworkPolicy = policy,
            clock = clock,
            cacheDir = File(tempDir, cacheSubdir),
            ioDispatcher = ioDispatcher,
            applicationScope = scope
        )
        return Harness(dataSource = dataSource, clock = clock, scope = scope)
    }
}
