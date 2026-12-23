package app.openhikes.core.network

import app.openhikes.core.common.elevation.ElevationSquareFile
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquareGrid
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
class HttpElevationSquareDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("elevation-squares-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun fetchesDecodesCachesSeaAndLandSquaresAndServesFromDiskWithoutSecondRequest() = runTest {
        val landSquare = ElevationSquare(row = 338, column = 1_542)
        val seaSquare = ElevationSquare(row = 338, column = 1_543)
        val landBytes = buildValidSquareBytes(landSquare, constantHeight = 612)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/elevation-20261126-20/12/1542/338.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(landBytes)).build()
                "/elevation-20261126-20/12/1543/338.bin" ->
                    MockResponse.Builder().code(204).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }

        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val first = harness.dataSource.readSquares(listOf(landSquare, seaSquare))
        val second = harness.dataSource.readSquares(listOf(landSquare, seaSquare))

        assertThat(first).isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)
        val loaded = (first as ElevationSquaresBatchAnswer.Loaded).squares
        assertThat(loaded[landSquare]?.heightAt(0)).isEqualTo(612.0)
        assertThat(loaded.containsKey(seaSquare)).isTrue()
        assertThat(loaded[seaSquare]).isNull()
        assertThat(second).isEqualTo(first)
        assertThat(server.requestCount).isEqualTo(2)
        harness.scope.cancel()
    }

    @Test
    fun retiresArchiveOnHttp410RefreshesManifestOnceAndRetriesBatch() = runTest {
        val square = ElevationSquare(row = 338, column = 1_542)
        val updatedBytes = buildValidSquareBytes(square, constantHeight = 845)
        val manifestFetches = AtomicInteger(0)
        val v1Manifest = manifestWithElevation("elevation-20261120-00", revision = 20)
        val v2Manifest = manifestWithElevation("elevation-20261126-20", revision = 21)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/elevation-20261120-00/12/1542/338.bin" -> MockResponse.Builder().code(410).build()
                "/elevation-20261126-20/12/1542/338.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(updatedBytes)).build()
                else -> MockResponse.Builder().code(404).build()
            }
        }

        val harness = createDataSource(
            allowsNetwork = true,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            manifestProvider = {
                if (manifestFetches.incrementAndGet() == 1) v1Manifest else v2Manifest
            }
        )
        val answer = harness.dataSource.readSquares(listOf(square))

        assertThat(answer).isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)
        assertThat((answer as ElevationSquaresBatchAnswer.Loaded).squares[square]?.heightAt(0)).isEqualTo(845.0)
        assertThat(manifestFetches.get()).isEqualTo(2)
        harness.scope.cancel()
    }

    @Test
    fun honorsHttp429CooldownOfflinePolicyAndRejectsWrongDimensions() = runTest {
        val cachedSquare = ElevationSquare(row = 338, column = 1_542)
        val limitedSquare = ElevationSquare(row = 338, column = 1_543)
        val thirdSquare = ElevationSquare(row = 338, column = 1_544)
        val wrongDimsSquare = ElevationSquare(row = 338, column = 1_545)
        val validBytes = buildValidSquareBytes(cachedSquare, constantHeight = 500)
        val badDimBytes = ElevationSquareFile(rows = 4, columns = 4, heights = ShortArray(16) { 100 }).encode()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
                "/elevation-20261126-20/12/1542/338.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(validBytes)).build()
                "/elevation-20261126-20/12/1543/338.bin" ->
                    MockResponse.Builder().code(429).addHeader("Retry-After", "90").build()
                "/elevation-20261126-20/12/1544/338.bin" ->
                    MockResponse.Builder().code(204).build()
                "/elevation-20261126-20/12/1545/338.bin" ->
                    MockResponse.Builder().code(200).body(Buffer().write(badDimBytes)).build()
                else -> MockResponse.Builder().code(500).build()
            }
        }

        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        assertThat(harness.dataSource.readSquares(listOf(cachedSquare)))
            .isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)
        assertThat(keptFile(cachedSquare).isFile).isTrue()
        assertThat(harness.dataSource.readSquares(listOf(wrongDimsSquare)))
            .isEqualTo(ElevationSquaresBatchAnswer.Unreachable)
        // A square of the wrong size is never kept.
        assertThat(keptFile(wrongDimsSquare).exists()).isFalse()
        assertThat(harness.dataSource.readSquares(listOf(limitedSquare)))
            .isEqualTo(ElevationSquaresBatchAnswer.Unreachable)
        val countAfter429 = server.requestCount

        // During cooldown, uncached requests fail without hitting the network while cached squares still work.
        assertThat(harness.dataSource.readSquares(listOf(thirdSquare)))
            .isEqualTo(ElevationSquaresBatchAnswer.Unreachable)
        assertThat(server.requestCount).isEqualTo(countAfter429)
        assertThat(harness.dataSource.readSquares(listOf(cachedSquare)))
            .isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)

        harness.clock.advanceBy(Duration.ofSeconds(91L))
        assertThat(harness.dataSource.readSquares(listOf(thirdSquare)))
            .isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)
        assertThat(server.requestCount).isEqualTo(countAfter429 + 1)

        // Offline policy refuses uncached requests immediately without network access.
        val offlineHarness = createDataSource(
            allowsNetwork = false,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            cacheSubdir = "offline_squares"
        )
        assertThat(offlineHarness.dataSource.readSquares(listOf(thirdSquare)))
            .isEqualTo(ElevationSquaresBatchAnswer.Unreachable)
        assertThat(server.requestCount).isEqualTo(countAfter429 + 1)

        harness.scope.cancel()
        offlineHarness.scope.cancel()
    }

    @Test
    fun aRetryAfterWithA503IsWaitedOutAsWithA429AndA503WithoutOneAsksForNoPause() = runTest {
        val square = ElevationSquare(row = 338, column = 1_542)
        var retryAfter: String? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(503)
                .apply { retryAfter?.let { addHeader("Retry-After", it) } }.build()
        }
        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        assertThat(harness.dataSource.fetchAvailableSquares(listOf(square))).isEmpty()
        assertThat(harness.dataSource.pauseRemainingMillis()).isEqualTo(0L)

        retryAfter = "600"
        harness.dataSource.fetchAvailableSquares(listOf(square))
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(harness.dataSource.pauseRemainingMillis()).isEqualTo(600_000L)

        // The phone's clock set back a day does not make the pause a day longer.
        harness.clock.set(harness.clock.now().minus(Duration.ofDays(1)))
        harness.clock.advanceBy(Duration.ofSeconds(599L))
        harness.dataSource.fetchAvailableSquares(listOf(square))
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(harness.dataSource.pauseRemainingMillis()).isEqualTo(1_000L)

        harness.clock.advanceBy(Duration.ofSeconds(1L))
        harness.dataSource.fetchAvailableSquares(listOf(square))
        assertThat(server.requestCount).isEqualTo(3)
        harness.scope.cancel()
    }

    @Test
    fun cancellingFirstReaderKeepsCoalescedFetchAliveForSecondReader() {
        val square = ElevationSquare(row = 338, column = 1_542)
        serveSquare(square, constantHeight = 777)
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, square)
        val second = harness.readOn(secondLane, square)
        firstLane.run()
        secondLane.run()
        io.run() // Both readers miss the disk.
        firstLane.run() // The first reader starts the shared fetch and waits on it.
        secondLane.run() // The second reader joins it before it has asked the server.
        assertThat(server.requestCount).isEqualTo(0)

        first.cancel()
        firstLane.run()
        assertThat(first.isCancelled).isTrue()
        io.run() // The shared fetch asks the server, keeps the square, and ends.
        settle(io, secondLane)

        assertThat(heightOf(second, square)).isEqualTo(777.0)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(keptFile(square).isFile).isTrue()
        harness.scope.cancel()
    }

    @Test
    fun secondReaderAfterTheCancelledFirstReadersFetchEndedReadsTheSquareFromDisk() {
        val square = ElevationSquare(row = 338, column = 1_542)
        serveSquare(square, constantHeight = 777)
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, square)
        firstLane.run()
        io.run() // The first reader misses the disk,
        firstLane.run() // starts the shared fetch, and waits on it.
        first.cancel()
        firstLane.run()
        io.run() // With no reader left waiting, the shared fetch asks the server, keeps the square, and ends.
        assertThat(server.requestCount).isEqualTo(1)

        val second = harness.readOn(secondLane, square)
        settle(io, secondLane)

        assertThat(heightOf(second, square)).isEqualTo(777.0)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(keptFile(square).isFile).isTrue()
        harness.scope.cancel()
    }

    @Test
    fun secondReaderThatMissedTheDiskBeforeTheWriteAndTheFetchAfterItEndedAsksTheServerNoMore() {
        val square = ElevationSquare(row = 338, column = 1_542)
        serveSquare(square, constantHeight = 777)
        val io = Lane()
        val firstLane = Lane()
        val secondLane = Lane()
        val harness = createDataSourceOn(io)

        val first = harness.readOn(firstLane, square)
        val second = harness.readOn(secondLane, square)
        firstLane.run()
        secondLane.run()
        io.run() // Both readers miss the disk.
        firstLane.run() // The first reader starts the shared fetch and waits on it.
        first.cancel()
        firstLane.run()
        io.run() // The shared fetch keeps the square and ends before the second reader looks for it.
        assertThat(server.requestCount).isEqualTo(1)

        settle(io, secondLane) // The second reader finds no fetch in flight and starts one.

        assertThat(heightOf(second, square)).isEqualTo(777.0)
        assertThat(server.requestCount).isEqualTo(1)
        harness.scope.cancel()
    }

    @Test
    fun sharedFetchWhoseScopeEndsDuringItsRequestKeepsNothingOnDisk() {
        val square = ElevationSquare(row = 338, column = 1_542)
        val payload = buildValidSquareBytes(square, constantHeight = 777)
        val io = Lane()
        val readerLane = Lane()
        val harness = createDataSourceOn(io)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                harness.scope.cancel()
                return MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
            }
        }

        val reader = harness.readOn(readerLane, square)
        settle(io, readerLane)

        assertThat(reader.isCompleted).isTrue()
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(File(tempDir, "elevation_squares").listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun stopsQueuedRequestsImmediatelyAfterHttp429AndSharesConcurrencyGateAcrossBatches() = runBlocking {
        val squares = List(18) { idx -> ElevationSquare(row = 338, column = 1_600 + idx) }
        val activeCalls = AtomicInteger(0)
        val peakActiveCalls = AtomicInteger(0)
        val firstWaveStarted = CountDownLatch(8)
        val releaseFirstWave = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = activeCalls.incrementAndGet()
                peakActiveCalls.accumulateAndGet(active, ::maxOf)
                firstWaveStarted.countDown()
                releaseFirstWave.await(5, TimeUnit.SECONDS)
                activeCalls.decrementAndGet()
                return MockResponse.Builder().code(429).addHeader("Retry-After", "90").build()
            }
        }

        Executors.newFixedThreadPool(16).asCoroutineDispatcher().use { pool ->
            val harness = createDataSource(allowsNetwork = true, ioDispatcher = pool, cacheSubdir = "rate_limit_batch")
            val firstBatch = async(pool) { harness.dataSource.readSquares(squares.take(9)) }
            val secondBatch = async(pool) { harness.dataSource.readSquares(squares.drop(9)) }
            assertThat(firstWaveStarted.await(5, TimeUnit.SECONDS)).isTrue()
            releaseFirstWave.countDown()

            val results = listOf(firstBatch, secondBatch).awaitAll()
            assertThat(results).containsExactly(
                ElevationSquaresBatchAnswer.Unreachable,
                ElevationSquaresBatchAnswer.Unreachable
            )
            // Shared gate caps simultaneous in-flight calls at 8, and queued requests abort once 429 lands.
            assertThat(peakActiveCalls.get()).isAtMost(8)
            assertThat(server.requestCount).isAtMost(8)
            harness.scope.cancel()
        }
    }

    @Test
    fun overlappingWritersUseSeparateTempFilesWithoutCorruptingLandCacheToSea() {
        val square = ElevationSquare(row = 338, column = 1_542)
        val name = ElevationSquareGrid.recordName(square)
        val cacheDir = File(tempDir, "concurrent_writers")
        val clock = TestClock(1_780_000_000_000L)
        val landTempFiles = mutableListOf<File>()
        val seaTempFiles = mutableListOf<File>()
        // A second writer of the same square: another cache over the same directory.
        val seaWriter = ElevationSquareDiskCache(cacheDir, clock, beforeMoveIntoPlace = { seaTempFiles += it })
        val landWriter = ElevationSquareDiskCache(cacheDir, clock, beforeMoveIntoPlace = { landTemp ->
            landTempFiles += landTemp
            // The sea writer writes and renames its square while the land writer's is still in
            // its temporary file.
            seaWriter.writeAndTrim(name, ByteArray(0))
        })

        landWriter.writeAndTrim(name, buildValidSquareBytes(square, constantHeight = 910))

        assertThat(seaTempFiles.single()).isNotEqualTo(landTempFiles.single())
        // The land writer renamed last, so its whole square is the one kept, never the sea's.
        assertThat(landWriter.readSquares(listOf(square))[square]?.heightAt(0)).isEqualTo(910.0)
        assertThat(cacheDir.listFiles { f -> f.name.endsWith(".tmp") }.orEmpty()).isEmpty()
    }

    @Test
    fun readCachedSquaresAndFetchAvailableSquaresSurvivePartialFailureAndOfflineMode() = runTest {
        val squareA = ElevationSquare(row = 338, column = 1543)
        val squareB = ElevationSquare(row = 338, column = 1544)
        val bytesA = buildValidSquareBytes(squareA, 740)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.endsWith("/12/${squareA.column}/${squareA.row}.bin") ->
                    MockResponse.Builder().code(200).body(Buffer().write(bytesA)).build()
                else -> MockResponse.Builder().code(500).build()
            }
        }
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val online = createDataSource(
            allowsNetwork = true,
            ioDispatcher = dispatcher,
            cacheSubdir = "partial_cache"
        )
        try {
            val available = online.dataSource.fetchAvailableSquares(listOf(squareA, squareB))
            assertThat(available.keys).containsExactly(squareA)
            assertThat(available[squareA]?.heightAt(0)).isEqualTo(740.0)
        } finally {
            online.scope.cancel()
        }

        val offline = createDataSource(
            allowsNetwork = false,
            ioDispatcher = dispatcher,
            cacheSubdir = "partial_cache"
        )
        offline.clock.advanceBy(Duration.ofSeconds(65L))
        try {
            val cached = offline.dataSource.readCachedSquares(listOf(squareA, squareB))
            assertThat(cached.keys).containsExactly(squareA)
            assertThat(cached[squareA]?.heightAt(0)).isEqualTo(740.0)
        } finally {
            offline.scope.cancel()
        }
    }

    /** The missing square is answered before the retired one has the manifest read again. */
    @Test
    fun aBatchThatMeetsARetiredArchiveHalfwayIsCompletedFromTheNewOne() = runTest {
        val missing = ElevationSquare(row = 338, column = 1_542)
        val retired = ElevationSquare(row = 338, column = 1_543)
        val requested = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested += request.target
                return when {
                    request.target.startsWith("/elevation-20261126-20/") -> MockResponse.Builder().code(204).build()
                    request.target.endsWith("/1542/338.bin") -> MockResponse.Builder().code(404).build()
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
                    manifestWithElevation("elevation-20261120-00", revision = 20)
                } else {
                    manifestWithElevation("elevation-20261126-20", revision = 21)
                }
            }
        )

        assertThat(harness.dataSource.readSquares(listOf(missing, retired)))
            .isEqualTo(ElevationSquaresBatchAnswer.Loaded(mapOf(missing to null, retired to null)))
        assertThat(requested).hasSize(4)
        assertThat(requested).containsNoDuplicates()
        harness.scope.cancel()
    }

    @Test
    fun aTemporaryFileAKilledProcessLeftIsGoneOnceTheCacheIsRead() = runTest {
        val square = ElevationSquare(row = 338, column = 1_542)
        val harness = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val leftover = leftoverTemporaryFile(File(tempDir, "elevation_squares"), keptFile(square).name, harness.clock)

        assertThat(harness.dataSource.readCachedSquares(listOf(square))).isEmpty()

        assertThat(leftover.exists()).isFalse()
        harness.scope.cancel()
    }

    private fun buildValidSquareBytes(square: ElevationSquare, constantHeight: Short): ByteArray {
        val rows = ElevationSquareGrid.ROWS_PER_SQUARE
        val cols = ElevationSquareGrid.columnsPerSquare(square.row)
        return ElevationSquareFile(rows = rows, columns = cols, heights = ShortArray(rows * cols) { constantHeight })
            .encode()
    }

    private fun manifestWithElevation(name: String, revision: Int): VectorTileArchiveManifest =
        VectorTileArchiveManifest(
            version = 1,
            revision = revision,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261118", schema = 4, maximumZoom = 15)
            ),
            elevation = listOf(
                VectorTileArchiveManifest.SquareArchive(name = name, generation = 1, zoom = 12)
            )
        )

    private fun serveSquare(square: ElevationSquare, constantHeight: Short) {
        val payload = buildValidSquareBytes(square, constantHeight)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(Buffer().write(payload)).build()
        }
    }

    private fun keptFile(square: ElevationSquare, cacheSubdir: String = "elevation_squares"): File =
        File(File(tempDir, cacheSubdir), "${ElevationSquareGrid.recordName(square)}.ohel")

    private fun heightOf(read: Deferred<ElevationSquaresBatchAnswer>, square: ElevationSquare): Double? {
        assertThat(read.isCompleted).isTrue()
        val answer = read.getCompleted()
        assertThat(answer).isInstanceOf(ElevationSquaresBatchAnswer.Loaded::class.java)
        return (answer as ElevationSquaresBatchAnswer.Loaded).squares[square]?.heightAt(0)
    }

    /** A read of [square] that runs only as far as the test runs [lane]. */
    private fun Harness.readOn(lane: Lane, square: ElevationSquare): Deferred<ElevationSquaresBatchAnswer> =
        CoroutineScope(lane).async { dataSource.readSquares(listOf(square)) }

    private data class Harness(
        val dataSource: HttpElevationSquareDataSource,
        val clock: TestClock,
        val scope: CoroutineScope
    )

    /**
     * A data source whose disk reads and shared fetches run on [io], with the archives manager on
     * a dispatcher of its own so setting it up needs nothing from [io].
     */
    private fun createDataSourceOn(io: Lane): Harness =
        createDataSource(allowsNetwork = true, ioDispatcher = io, archivesDispatcher = UnconfinedTestDispatcher())

    private fun createDataSource(
        allowsNetwork: Boolean,
        ioDispatcher: CoroutineDispatcher,
        cacheSubdir: String = "elevation_squares",
        archivesDispatcher: CoroutineDispatcher = ioDispatcher,
        manifestProvider: suspend () -> VectorTileArchiveManifest = {
            manifestWithElevation("elevation-20261126-20", revision = 20)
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
        val dataSource = HttpElevationSquareDataSource(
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
