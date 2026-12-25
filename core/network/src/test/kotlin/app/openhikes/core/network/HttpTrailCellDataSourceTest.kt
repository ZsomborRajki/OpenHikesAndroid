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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
    fun enforces429CooldownAndSaysWhatHoldsRequestsBackWhenPolicyBlocks() = runTest {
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

        val savingHarness = createDataSource(
            allowsNetwork = false,
            conditions = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            cacheSubdir = "saving"
        )
        val saving = savingHarness.dataSource.readCells(listOf(cellA))
        assertThat(saving).isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.DATA_SAVER))
        assertThat(server.requestCount).isEqualTo(1)
        onlineHarness.scope.cancel()
        offlineHarness.scope.cancel()
        savingHarness.scope.cancel()
    }

    @Test
    fun cancellingFirstReaderKeepsCoalescedFetchAliveForSecondReader() {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        serveCell(sampleTrailCellBytes())
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, cell)
        val second = harness.readOn(secondLane, cell)
        firstLane.run()
        secondLane.run()
        io.run() // Both readers miss the disk.
        firstLane.run() // The first reader starts the shared fetch and waits on it.
        secondLane.run() // The second reader joins it before it has asked the server.
        assertThat(server.requestCount).isEqualTo(0)

        first.cancel()
        firstLane.run()
        assertThat(first.isCancelled).isTrue()
        io.run() // The shared fetch asks the server, keeps the cell, and ends.
        settle(io, secondLane)

        assertThat(cellsOf(second)[cell]?.relations).hasSize(1)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(keptFile(cell).isFile).isTrue()
        harness.scope.cancel()
    }

    @Test
    fun secondReaderAfterTheCancelledFirstReadersFetchEndedReadsTheCellFromDisk() {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        serveCell(sampleTrailCellBytes())
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, cell)
        firstLane.run()
        io.run() // The first reader misses the disk,
        firstLane.run() // starts the shared fetch, and waits on it.
        first.cancel()
        firstLane.run()
        io.run() // With no reader left waiting, the shared fetch asks the server, keeps the cell, and ends.
        assertThat(server.requestCount).isEqualTo(1)

        val second = harness.readOn(secondLane, cell)
        settle(io, secondLane)

        assertThat(cellsOf(second)[cell]?.relations).hasSize(1)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(keptFile(cell).isFile).isTrue()
        harness.scope.cancel()
    }

    @Test
    fun secondReaderThatMissedTheDiskBeforeTheWriteAndTheFetchAfterItEndedAsksTheServerNoMore() {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        serveCell(sampleTrailCellBytes())
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, cell)
        val second = harness.readOn(secondLane, cell)
        firstLane.run()
        secondLane.run()
        io.run() // Both readers miss the disk.
        firstLane.run() // The first reader starts the shared fetch and waits on it.
        first.cancel()
        firstLane.run()
        io.run() // The shared fetch keeps the cell and ends before the second reader looks for it.
        assertThat(server.requestCount).isEqualTo(1)

        settle(io, secondLane) // The second reader finds no fetch in flight and starts one.

        assertThat(cellsOf(second)[cell]?.relations).hasSize(1)
        assertThat(server.requestCount).isEqualTo(1)
        harness.scope.cancel()
    }

    @Test
    fun sharedFetchWhoseScopeEndsDuringItsRequestKeepsNothingOnDisk() {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val payload = sampleTrailCellBytes()
        val io = Lane()
        val readerLane = Lane()
        val harness = createDataSourceOn(io)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                harness.scope.cancel()
                return MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
            }
        }

        val reader = harness.readOn(readerLane, cell)
        settle(io, readerLane)

        assertThat(reader.isCompleted).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(File(tempDir, "trail_cells").listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun aCellThatDoesNotDecodeIsAnsweredUnavailableAndNeverKept() = runTest {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        serveCell(byteArrayOf(1, 2, 3))
        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        assertThat(harness.dataSource.readCells(listOf(cell)))
            .isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.UNAVAILABLE))
        assertThat(keptFile(cell).exists()).isFalse()
        assertThat(harness.dataSource.readCells(listOf(cell)))
            .isEqualTo(TrailCellsBatchAnswer.Unreachable(CuratedTrailOutage.UNAVAILABLE))
        // The same bytes are not downloaded again for a minute.
        assertThat(server.requestCount).isEqualTo(1)

        harness.clock.advanceBy(Duration.ofSeconds(61L))
        harness.dataSource.readCells(listOf(cell))
        assertThat(server.requestCount).isEqualTo(2)
        harness.scope.cancel()
    }

    /** The missing cell is answered before the retired one has the manifest read again. */
    @Test
    fun aBatchThatMeetsARetiredArchiveHalfwayIsCompletedFromTheNewOne() = runTest {
        val missing = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val retired = TrailCell(row = missing.row, column = missing.column + 1)
        val payload = sampleTrailCellBytes()
        val requested = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested += request.target
                return when {
                    request.target.startsWith("/trails-20261122-00/") ->
                        MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
                    request.target.endsWith("/${missing.column}/${missing.row}.bin") ->
                        MockResponse.Builder().code(404).build()
                    else -> MockResponse.Builder().code(410).build()
                }
            }
        }
        val manifestFetches = AtomicInteger(0)
        val harness = createDataSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            manifestProvider = {
                if (manifestFetches.incrementAndGet() == 1) {
                    manifestWithTrails("trails-20261120-00", revision = 11)
                } else {
                    manifestWithTrails("trails-20261122-00", revision = 12)
                }
            }
        )

        val answer = harness.dataSource.readCells(listOf(missing, retired))

        assertThat((answer as TrailCellsBatchAnswer.Complete).cells.keys).containsExactly(missing, retired)
        assertThat(requested).hasSize(4)
        assertThat(requested).containsNoDuplicates()
        harness.scope.cancel()
    }

    @Test
    fun temporaryFilesAKilledProcessLeftAreGoneOnceTheCacheIsReadAgain() = runTest {
        val cell = TrailCellGrid.cellContaining(GeoCoordinate(47.674, 13.019))
        val harness = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val leftAt = harness.clock.nowEpochMillis() - Duration.ofHours(2).toMillis()
        val kept = keptFile(cell).apply {
            parentFile?.mkdirs()
            writeBytes(sampleTrailCellBytes())
            setLastModified(harness.clock.nowEpochMillis())
        }
        val leftovers = listOf(
            File(kept.parentFile, "${kept.name}.7c9e6679-7425-40de-944b-e07fc1f90ae7.tmp"),
            // The kind of name earlier builds gave their temporary files.
            File(kept.parentFile, "${kept.name}.4815162342.tmp")
        ).onEach { leftover ->
            leftover.writeBytes(byteArrayOf(1))
            leftover.setLastModified(leftAt)
        }

        val cached = harness.dataSource.readCachedCells(listOf(cell))

        assertThat(cached[cell]?.relations).hasSize(1)
        assertThat(leftovers.none(File::exists)).isTrue()
        assertThat(kept.parentFile?.list().orEmpty().toList()).containsExactly(kept.name)
        harness.scope.cancel()
    }

    @Test
    fun aBatchOfCellsOverAFullCacheIsTrimmedOnceListingTheDirectoryOnceAndLookingAtEachFileOnce() = runTest {
        val batch = (0 until 35).map { TrailCell(row = 100, column = it) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(204).build()
        }
        val disk = CountingCacheDisk()
        val harness = createDataSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            cacheDisk = disk
        )
        val full = fillTheCache(harness.clock)

        val answer = harness.dataSource.readCells(batch)
        advanceUntilIdle()

        assertThat((answer as TrailCellsBatchAnswer.Complete).cells.keys).containsExactlyElementsIn(batch)
        assertThat(server.requestCount).isEqualTo(35)
        // The sweep at the cache's first read, and one trim for the whole batch.
        assertThat(disk.listings).isEqualTo(2)
        assertThat(disk.looks).isEqualTo(512 + 35)
        assertThat(keptNames()).containsExactlyElementsIn((full.drop(35) + batch).map(::keptFileName))
        harness.scope.cancel()
    }

    @Test
    fun theBatchOfAReaderThatWasCancelledIsStillTrimmedOnceItsDownloadsEnd() {
        val cell = TrailCell(row = 100, column = 0)
        serveCell(sampleTrailCellBytes())
        val io = Lane()
        val readerLane = Lane()
        val harness = createDataSourceOn(io)
        val full = fillTheCache(harness.clock)

        val reader = harness.readOn(readerLane, cell)
        readerLane.run()
        io.run() // The reader misses the disk,
        readerLane.run() // starts the shared fetch, and waits on it.
        reader.cancel()
        readerLane.run()
        settle(io, readerLane) // The shared fetch keeps the cell, and the batch's trim follows.

        assertThat(server.requestCount).isEqualTo(1)
        assertThat(keptNames()).containsExactlyElementsIn((full.drop(1) + cell).map(::keptFileName))
        harness.scope.cancel()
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

    private fun serveCell(payload: ByteArray) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
        }
    }

    private fun keptFile(cell: TrailCell, cacheSubdir: String = "trail_cells"): File =
        File(File(tempDir, cacheSubdir), keptFileName(cell))

    private fun keptFileName(cell: TrailCell): String = "${TrailCellGrid.recordName(cell)}.ohtc"

    private fun keptNames(): List<String> = File(tempDir, "trail_cells").list().orEmpty().toList()

    /**
     * Fills the cache to its limit with cells other than the tests', each kept a second after the
     * one before and all before now; the cells, oldest first.
     */
    private fun fillTheCache(clock: TestClock): List<TrailCell> {
        val count = HttpTrailCellDataSource.MAX_CACHED_FILES
        return (0 until count).map { index ->
            val cell = TrailCell(row = 200, column = index)
            keptFile(cell).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(0))
                setLastModified(clock.nowEpochMillis() - Duration.ofSeconds((count - index).toLong()).toMillis())
            }
            cell
        }
    }

    private fun cellsOf(read: Deferred<TrailCellsBatchAnswer>): Map<TrailCell, TrailCellFile> {
        assertThat(read.isCompleted).isTrue()
        val answer = read.getCompleted()
        assertThat(answer).isInstanceOf(TrailCellsBatchAnswer.Complete::class.java)
        return (answer as TrailCellsBatchAnswer.Complete).cells
    }

    /** A read of [cell] that runs only as far as the test runs [lane]. */
    private fun Harness.readOn(lane: Lane, cell: TrailCell): Deferred<TrailCellsBatchAnswer> =
        CoroutineScope(lane).async { dataSource.readCells(listOf(cell)) }

    private data class Harness(val dataSource: HttpTrailCellDataSource, val clock: TestClock, val scope: CoroutineScope)

    /**
     * A data source whose disk reads and shared fetches run on [io], with the archives manager on
     * a dispatcher of its own so setting it up needs nothing from [io].
     */
    private fun createDataSourceOn(io: Lane): Harness =
        createDataSource(allowsNetwork = true, ioDispatcher = io, archivesDispatcher = UnconfinedTestDispatcher())

    private fun createDataSource(
        allowsNetwork: Boolean,
        ioDispatcher: CoroutineDispatcher,
        cacheSubdir: String = "trail_cells",
        conditions: TileNetworkConditions = TileNetworkConditions(isOnline = allowsNetwork),
        archivesDispatcher: CoroutineDispatcher = ioDispatcher,
        manifestProvider: suspend () -> VectorTileArchiveManifest = {
            manifestWithTrails("trails-20261122-00", revision = 11)
        },
        cacheDisk: CacheDisk = SystemCacheDisk
    ): Harness {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(allowsNetwork)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions)
        }
        val clock = TestClock(1_780_000_000_000L)
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        val manager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest = manifestProvider()
            },
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempDir, "archives_$cacheSubdir.json"),
            ioDispatcher = archivesDispatcher,
            applicationScope = scope
        )
        if (allowsNetwork) {
            runBlocking { manager.refresh() }
            clock.advanceBy(Duration.ofSeconds(65L))
        }
        val dataSource = HttpTrailCellDataSource(
            httpClient = OkHttpClient(),
            archivesManager = manager,
            tileNetworkPolicy = policy,
            clock = clock,
            cacheDir = File(tempDir, cacheSubdir),
            ioDispatcher = ioDispatcher,
            applicationScope = scope,
            cacheDisk = cacheDisk
        )
        return Harness(dataSource = dataSource, clock = clock, scope = scope)
    }
}
