package app.openhikes.core.network

import app.openhikes.core.common.places.PlaceSquareFile
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.PlaceSquare
import app.openhikes.core.model.PlaceSquareGrid
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpPlaceSquareDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("place-squares-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun fetchesDecodesCachesAndServesFromDiskWithoutSecondRequest() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(sampleSquareBytes())).build())

        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val first = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())
        val second = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())
        val cached = harness.dataSource.cachedPlacesNear(THUMSEE_AREA, TrailPlaceSymbol.entries.toSet(), limit = 10)

        assertThat(first).isInstanceOf(PlaceSquaresAnswer.Places::class.java)
        val places = (first as PlaceSquaresAnswer.Places).places
        assertThat(places.map { it.name }).containsExactly("Thumsee Kopf")
        assertThat(second).isEqualTo(first)
        assertThat(cached.map { it.name }).containsExactly("Thumsee Kopf")
        assertThat(server.requestCount).isEqualTo(1)
        harness.scope.cancel()
    }

    @Test
    fun returnsOfflineOutageWhenUncachedAndOffline() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        val harness = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        val result = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())

        assertThat(result).isEqualTo(PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.OFFLINE))
        assertThat(server.requestCount).isEqualTo(0)
        harness.scope.cancel()
    }

    @Test
    fun namesDataSaverWhenItHoldsBackASquareNotKept() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        val harness = createDataSource(
            allowsNetwork = false,
            conditions = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val result = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())

        assertThat(result).isEqualTo(PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.DATA_SAVER))
        assertThat(server.requestCount).isEqualTo(0)
        harness.scope.cancel()
    }

    @Test
    fun downloadedSquaresAnswerTheSearchWithTheNetworkRefused() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        val thumsee = PlaceSquareGrid.squaresCovering(box).single()
        val harness = createDataSource(
            allowsNetwork = false,
            downloaded = mapOf(thumsee to sampleSquareBytes()),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val answer = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())
        val cached = harness.dataSource.cachedPlacesNear(THUMSEE_AREA, TrailPlaceSymbol.entries.toSet(), limit = 10)

        assertThat((answer as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Thumsee Kopf")
        assertThat(cached.map { it.name }).containsExactly("Thumsee Kopf")
        assertThat(server.requestCount).isEqualTo(0)
        harness.scope.cancel()
    }

    @Test
    fun cornerPlaceMatchesAcrossLiveDownloadedAndCachedPlaceSquareSearches() = runTest {
        val boxBounds = GeoBoundingBox(
            southLat = 47.60889,
            westLon = 12.95352,
            northLat = 47.63111,
            eastLon = 12.98648
        )
        val boundedArea = PlaceSearchArea.fromBounds(boxBounds)
        val boxes = TrailPointQuery.searchBoxes(boundedArea)
        val squareBytes = PlaceSquareFile(
            places = listOf(
                PlaceSquareFile.Place(
                    element = PlaceSquareFile.Element.NODE,
                    id = 23L,
                    point = PlaceSquareFile.Point(latitude = 47_630_008, longitude = 12_984_848),
                    tags = mapOf("natural" to "peak", "name" to "Edge")
                )
            )
        ).encode()
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(squareBytes)).build())

        val liveHarness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val live = liveHarness.dataSource.placesInBoxes(boxes, setOf(TrailPlaceSymbol.SUMMIT))
        assertThat((live as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Edge")
        val cached = liveHarness.dataSource.cachedPlacesNear(boundedArea, setOf(TrailPlaceSymbol.SUMMIT), limit = 200)
        assertThat(cached.map { it.name }).containsExactly("Edge")
        liveHarness.scope.cancel()

        val square = PlaceSquareGrid.squaresCovering(boxes.single()).single()
        val downloadedHarness = createDataSource(
            allowsNetwork = false,
            downloaded = mapOf(square to squareBytes),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val downloaded = downloadedHarness.dataSource.placesInBoxes(boxes, setOf(TrailPlaceSymbol.SUMMIT))
        val downloadedCached = downloadedHarness.dataSource.cachedPlacesNear(
            boundedArea,
            setOf(TrailPlaceSymbol.SUMMIT),
            limit = 200
        )
        assertThat((downloaded as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Edge")
        assertThat(downloadedCached.map { it.name }).containsExactly("Edge")
        downloadedHarness.scope.cancel()
    }

    @Test
    fun serverAnswersOnlyTheSquaresNoDownloadHoldsAndUnreadableDownloadsFallThrough() = runTest {
        val straddling = PlaceSearchBox(south = 47.70, west = 12.90, north = 47.75, east = 13.10)
        val (west, east) = PlaceSquareGrid.squaresCovering(straddling)
        server.enqueue(MockResponse.Builder().code(204).build())
        val downloads = mutableMapOf(west to sampleSquareBytes())
        val harness = createDataSource(
            allowsNetwork = true,
            downloaded = downloads,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        val partly = harness.dataSource.placesInBoxes(listOf(straddling), TrailPlaceSymbol.entries.toSet())
        assertThat(partly).isInstanceOf(PlaceSquaresAnswer.Places::class.java)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(server.takeRequest().target).contains("/9/${east.column}/${east.row}.bin")

        // A download whose bytes this build cannot read is left to the server, as if none held it.
        downloads[west] = "not a square".encodeToByteArray()
        server.enqueue(MockResponse.Builder().code(204).build())
        val unreadable = harness.dataSource.placesInBoxes(listOf(straddling), TrailPlaceSymbol.entries.toSet())
        assertThat(unreadable).isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(server.takeRequest().target).contains("/9/${west.column}/${west.row}.bin")
        harness.scope.cancel()
    }

    @Test
    fun handlesHttp204EmptyAndHttp429RateLimitCooldown() = runTest {
        val cachedBox = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        val emptyBox = PlaceSearchBox(south = 46.10, west = 10.10, north = 46.20, east = 10.20)
        val limitedBoxA = PlaceSearchBox(south = 45.10, west = 9.10, north = 45.20, east = 9.20)
        val limitedBoxB = PlaceSearchBox(south = 44.10, west = 8.10, north = 44.20, east = 8.20)
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(sampleSquareBytes())).build())
        server.enqueue(MockResponse.Builder().code(204).build())
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "60").build())
        server.enqueue(MockResponse.Builder().code(204).build())

        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        assertThat(harness.dataSource.placesInBoxes(listOf(cachedBox), TrailPlaceSymbol.entries.toSet()))
            .isInstanceOf(PlaceSquaresAnswer.Places::class.java)
        assertThat(harness.dataSource.placesInBoxes(listOf(emptyBox), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        assertThat(harness.dataSource.placesInBoxes(listOf(limitedBoxA), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(3)

        // During cooldown, uncached boxes fail immediately while cached squares remain available.
        assertThat(harness.dataSource.placesInBoxes(listOf(limitedBoxB), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.dataSource.placesInBoxes(listOf(cachedBox), TrailPlaceSymbol.entries.toSet()))
            .isInstanceOf(PlaceSquaresAnswer.Places::class.java)
        assertThat(server.requestCount).isEqualTo(3)

        harness.clock.advanceBy(Duration.ofSeconds(61L))
        assertThat(harness.dataSource.placesInBoxes(listOf(limitedBoxB), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        assertThat(server.requestCount).isEqualTo(4)
        harness.scope.cancel()
    }

    @Test
    fun aSquareTheServerSaysIsMissingIsNotTakenForGroundWithNoPlaces() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        server.enqueue(MockResponse.Builder().code(404).build())
        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        assertThat(harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.UNAVAILABLE))
        assertThat(File(tempDir, "place_squares").listFiles().orEmpty()).isEmpty()

        harness.clock.advanceBy(Duration.ofSeconds(61L))
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(sampleSquareBytes())).build())
        val back = harness.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())

        assertThat((back as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Thumsee Kopf")
        harness.scope.cancel()
    }

    /** Older versions wrote the same file for ground with no places and for a square missing by mistake. */
    @Test
    fun anEmptySquareAnOlderVersionKeptAnswersOfflineAndIsAskedForAgainOnceOnline() = runTest {
        val box = PlaceSearchBox(south = 47.70, west = 12.80, north = 47.75, east = 12.90)
        val offline = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        keepAsOlderVersionsDid(box, offline.clock)

        assertThat(offline.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet()))
            .isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        offline.scope.cancel()

        val online = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(sampleSquareBytes())).build())
        val back = online.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet())
        assertThat((back as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Thumsee Kopf")

        keepAsOlderVersionsDid(box, online.clock)
        server.enqueue(MockResponse.Builder().code(204).build())
        repeat(2) {
            assertThat(online.dataSource.placesInBoxes(listOf(box), TrailPlaceSymbol.entries.toSet()))
                .isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        }
        assertThat(server.requestCount).isEqualTo(2)
        online.scope.cancel()
    }

    @Test
    fun oneFailedCheckOfAnOlderVersionsEmptySquarePutsOffTheOthersForAMinute() = runTest {
        val boxes = listOf(
            PlaceSearchBox(south = 46.10, west = 10.10, north = 46.20, east = 10.20),
            PlaceSearchBox(south = 44.10, west = 8.10, north = 44.20, east = 8.20)
        )
        val harness = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        boxes.forEach { keepAsOlderVersionsDid(it, harness.clock) }
        server.enqueue(MockResponse.Builder().code(500).build())

        repeat(2) {
            assertThat(harness.dataSource.placesInBoxes(boxes, TrailPlaceSymbol.entries.toSet()))
                .isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        }
        assertThat(server.requestCount).isEqualTo(1)

        harness.clock.advanceBy(Duration.ofSeconds(61L))
        repeat(2) { server.enqueue(MockResponse.Builder().code(204).build()) }
        harness.dataSource.placesInBoxes(boxes, TrailPlaceSymbol.entries.toSet())
        assertThat(server.requestCount).isEqualTo(3)
        harness.scope.cancel()
    }

    @Test
    fun aDenseDownloadedSquareAnswersEveryPathWithTheKindsShownBeforeTheLimit() = runTest {
        val square = PlaceSquareGrid.squaresCovering(TrailPointQuery.searchBoxes(VALLEY).single()).single()
        val harness = createDataSource(
            allowsNetwork = false,
            downloaded = mapOf(square to denseValleyBytes()),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val summits = setOf(TrailPlaceSymbol.SUMMIT)

        val live = harness.dataSource.placesInBoxes(TrailPointQuery.searchBoxes(VALLEY), summits)
        val standIn = harness.dataSource.cachedPlacesNear(VALLEY, summits, TrailPointQuery.MAXIMUM_STORED_RESULTS)
        val everyKind = harness.dataSource.cachedPlacesNear(
            VALLEY,
            TrailPlaceSymbol.entries.toSet(),
            TrailPointQuery.MAXIMUM_STORED_RESULTS
        )

        assertThat((live as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Watzmann")
        assertThat(standIn).isEqualTo(live.places)
        assertThat(everyKind).hasSize(TrailPointQuery.MAXIMUM_STORED_RESULTS)
        assertThat(everyKind.map { it.symbolKind }.toSet()).containsExactly(TrailPlaceSymbol.PARKING)
        assertThat(server.requestCount).isEqualTo(0)
        harness.scope.cancel()
    }

    @Test
    fun aDenseKeptSquareStandsInWithTheKindsShownOnceTheNetworkIsGone() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(denseValleyBytes())).build())
        val online = createDataSource(allowsNetwork = true, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val boxes = TrailPointQuery.searchBoxes(VALLEY)
        val live = online.dataSource.placesInBoxes(boxes, setOf(TrailPlaceSymbol.SUMMIT))
        online.scope.cancel()

        val offline = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val refused = offline.dataSource.placesInBoxes(boxes, setOf(TrailPlaceSymbol.VIEWPOINT))
        val standIn = offline.dataSource.cachedPlacesNear(
            VALLEY,
            setOf(TrailPlaceSymbol.SUMMIT),
            TrailPointQuery.MAXIMUM_STORED_RESULTS
        )

        assertThat((live as PlaceSquaresAnswer.Places).places.map { it.name }).containsExactly("Watzmann")
        // The kept square still answers a live search; the stand-in reads the same square.
        assertThat(refused).isEqualTo(PlaceSquaresAnswer.Places(emptyList()))
        assertThat(standIn).isEqualTo(live.places)
        assertThat(server.requestCount).isEqualTo(1)
        offline.scope.cancel()
    }

    @Test
    fun theStandInReadsNothingForNoKindsOrNoRoom() = runTest {
        val square = PlaceSquareGrid.squaresCovering(TrailPointQuery.searchBoxes(VALLEY).single()).single()
        val harness = createDataSource(
            allowsNetwork = false,
            downloaded = mapOf(square to denseValleyBytes()),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        assertThat(harness.dataSource.cachedPlacesNear(VALLEY, emptySet(), limit = 10)).isEmpty()
        assertThat(harness.dataSource.cachedPlacesNear(VALLEY, TrailPlaceSymbol.entries.toSet(), limit = 0)).isEmpty()
        harness.scope.cancel()
    }

    @Test
    fun aTemporaryFileAKilledProcessLeftIsGoneOnceTheCacheIsRead() = runTest {
        val square = PlaceSquareGrid.squaresCovering(TrailPointQuery.searchBoxes(VALLEY).single()).single()
        val harness = createDataSource(allowsNetwork = false, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val leftover = leftoverTemporaryFile(
            File(tempDir, "place_squares"),
            "${PlaceSquareGrid.recordName(square)}.ohps",
            harness.clock
        )

        assertThat(harness.dataSource.cachedPlacesNear(VALLEY, TrailPlaceSymbol.entries.toSet(), limit = 10)).isEmpty()

        assertThat(leftover.exists()).isFalse()
        harness.scope.cancel()
    }

    private fun keepAsOlderVersionsDid(box: PlaceSearchBox, clock: TestClock) {
        val directory = CacheDirectory(File(tempDir, "place_squares"), ".ohps", clock)
        PlaceSquareGrid.squaresCovering(box).forEach { square ->
            directory.write(PlaceSquareGrid.recordName(square), PlaceSquareFile(emptyList()).encode())
        }
    }

    /** More car parks round the valley's middle than a stand-in reads, and one summit 2.45 km out. */
    private fun denseValleyBytes(): ByteArray {
        val parking = List(TrailPointQuery.MAXIMUM_STORED_RESULTS + 50) { index ->
            PlaceSquareFile.Place(
                element = PlaceSquareFile.Element.NODE,
                id = 1_000L + index,
                point = PlaceSquareFile.Point(
                    latitude = 47_620_000 + (index % 10) * 400,
                    longitude = 12_500_000 - (index / 10) * 400
                ),
                tags = mapOf("amenity" to "parking")
            )
        }
        val summit = PlaceSquareFile.Place(
            element = PlaceSquareFile.Element.NODE,
            id = 1L,
            point = PlaceSquareFile.Point(latitude = 47_642_000, longitude = 12_500_000),
            tags = mapOf("natural" to "peak", "name" to "Watzmann")
        )
        return PlaceSquareFile(places = parking + summit).encode()
    }

    private fun sampleSquareBytes(): ByteArray = PlaceSquareFile(
        places = listOf(
            PlaceSquareFile.Place(
                element = PlaceSquareFile.Element.NODE,
                id = 9_100_004L,
                point = PlaceSquareFile.Point(latitude = 47_721_500, longitude = 12_841_363),
                tags = mapOf(
                    "natural" to "peak",
                    "name" to "Thumsee Kopf",
                    "ele" to "712",
                    "wikidata" to "Q4115189"
                )
            )
        )
    ).encode()

    private companion object {
        val THUMSEE_AREA = PlaceSearchArea(center = GeoCoordinate(47.72, 12.84), radiusMeters = 3_000.0)

        /** A 4 km circle well inside the 1° square at 47° N, 12° E. */
        val VALLEY = PlaceSearchArea(center = GeoCoordinate(47.62, 12.5), radiusMeters = 4_000.0)
    }

    private data class Harness(
        val dataSource: HttpPlaceSquareDataSource,
        val clock: TestClock,
        val scope: CoroutineScope
    )

    private fun createDataSource(
        allowsNetwork: Boolean,
        downloaded: Map<PlaceSquare, ByteArray> = emptyMap(),
        conditions: TileNetworkConditions = TileNetworkConditions(isOnline = allowsNetwork),
        ioDispatcher: CoroutineDispatcher
    ): Harness {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(allowsNetwork)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions)
        }
        val clock = TestClock(1_780_000_000_000L)
        val manifest = VectorTileArchiveManifest(
            version = 1,
            revision = 99,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261118", schema = 4, maximumZoom = 15)
            ),
            places = listOf(VectorTileArchiveManifest.SquareArchive("places-20261122-00", generation = 1, zoom = 9))
        )
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        val manager = VectorTileArchivesManager(
            manifestDataSource = object : VectorTileManifestDataSource {
                override suspend fun fetchManifest(): VectorTileArchiveManifest = manifest
            },
            tileNetworkPolicy = policy,
            clock = clock,
            serverBaseUrl = baseUrl,
            stateFile = File(tempDir, "archives.json"),
            ioDispatcher = ioDispatcher,
            applicationScope = scope
        )
        val dataSource = HttpPlaceSquareDataSource(
            httpClient = OkHttpClient(),
            archivesManager = manager,
            tileNetworkPolicy = policy,
            clock = clock,
            cacheDir = File(tempDir, "place_squares"),
            downloadedSquares = { squares -> downloaded.filterKeys { it in squares } },
            ioDispatcher = ioDispatcher,
            applicationScope = scope
        )
        return Harness(dataSource = dataSource, clock = clock, scope = scope)
    }
}
