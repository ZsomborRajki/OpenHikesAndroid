package app.openhikes.core.network

import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpOverpassPlaceDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var cacheDir: File
    private val clock = TestClock(1_780_000_000_000L)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cacheDir = Files.createTempDirectory("overpass-places-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        cacheDir.deleteRecursively()
    }

    @Test
    fun blockedTargetDoesNotLoseLaterPlacesOrSkipTrimming() = runTest {
        val blocked = File(cacheDir, "node_1001.json")
        assertThat(blocked.mkdir()).isTrue()
        repeat(500) { index ->
            File(cacheDir, "old_$index.json").apply {
                writeText("{}")
                setLastModified(clock.nowEpochMillis() - 1L)
            }
        }
        server.enqueue(MockResponse.Builder().code(200).body(denseValleyJson()).build())
        val source = dataSource(TileNetworkConditions(isOnline = true), testScheduler)
        val live = source.queryPlaces(TrailPointQuery.searchBoxes(VALLEY), TrailPlaceSymbol.entries.toSet())

        assertThat((live as TrailPointSearchResult.Places).places).hasSize(CAR_PARKS + 1)
        assertThat(File(cacheDir, "node_1000.json").isFile).isTrue()
        assertThat(File(cacheDir, "node_1002.json").isFile).isTrue()
        assertThat(cacheDir.listFiles().orEmpty().count { it.isFile }).isEqualTo(500)
        assertThat(source.readCachedPlaces(VALLEY, setOf(TrailPlaceSymbol.SUMMIT), STAND_IN).single().name)
            .isEqualTo("Watzmann")
    }

    @Test
    fun interruptedReplacementLeavesPreviousPlaceReadableOffline() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(denseValleyJson()).build())
        val symbols = setOf(TrailPlaceSymbol.SUMMIT)
        dataSource(TileNetworkConditions(isOnline = true), testScheduler)
            .queryPlaces(TrailPointQuery.searchBoxes(VALLEY), symbols)
        val cache = CacheDirectory(cacheDir, ".json", clock, beforeMoveIntoPlace = { error("interrupted") })
        assertThat(cache.write("node_1", "{}".encodeToByteArray())).isFalse()

        val offline = dataSource(TileNetworkConditions(isOnline = false), testScheduler)
        assertThat(offline.readCachedPlaces(VALLEY, symbols, STAND_IN).single().name).isEqualTo("Watzmann")
        assertThat(cacheDir.list().orEmpty().toList()).containsExactly("node_1.json")
    }

    @Test
    fun theDiskCacheStandsInWithTheKindsShownBeforeTheLimitIsSpent() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(denseValleyJson()).build())
        val online = dataSource(TileNetworkConditions(isOnline = true), testScheduler)
        val live = online.queryPlaces(TrailPointQuery.searchBoxes(VALLEY), TrailPlaceSymbol.entries.toSet())
        assertThat((live as TrailPointSearchResult.Places).places).hasSize(CAR_PARKS + 1)

        val offline = dataSource(TileNetworkConditions(isOnline = false), testScheduler)
        val summits = offline.readCachedPlaces(VALLEY, setOf(TrailPlaceSymbol.SUMMIT), STAND_IN)
        val everyKind = offline.readCachedPlaces(VALLEY, TrailPlaceSymbol.entries.toSet(), STAND_IN)

        assertThat(summits.map { it.name }).containsExactly("Watzmann")
        assertThat(everyKind).hasSize(STAND_IN)
        assertThat(everyKind.map { it.symbolKind }.toSet()).containsExactly(TrailPlaceSymbol.PARKING)
        assertThat(offline.readCachedPlaces(VALLEY, emptySet(), STAND_IN)).isEmpty()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun dataSaverOnAMeteredNetworkRefusesTheSearchWithNoRequestAndTheCacheStillAnswers() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body(denseValleyJson()).build())
        dataSource(TileNetworkConditions(isOnline = true), testScheduler)
            .queryPlaces(TrailPointQuery.searchBoxes(VALLEY), TrailPlaceSymbol.entries.toSet())

        val saving = dataSource(
            TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true),
            testScheduler
        )
        val refused = saving.queryPlaces(TrailPointQuery.searchBoxes(VALLEY), setOf(TrailPlaceSymbol.SUMMIT))
        val standIn = saving.readCachedPlaces(VALLEY, setOf(TrailPlaceSymbol.SUMMIT), STAND_IN)

        assertThat(refused).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.DATA_SAVER))
        assertThat(standIn.map { it.name }).containsExactly("Watzmann")
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun cornerPlaceInsideBoxSurvivesImmediateOfflineCacheReadWhileCircularSearchExcludesIt() = runTest {
        val boxBounds = GeoBoundingBox(
            southLat = 47.60889,
            westLon = 12.95352,
            northLat = 47.63111,
            eastLon = 12.98648
        )
        val boundedArea = PlaceSearchArea.fromBounds(boxBounds)
        val edgeJson = """{"elements":[{"type":"node","id":23,"lat":47.630008,"lon":12.984848,""" +
            """"tags":{"natural":"peak","name":"Edge"}}]}"""
        server.enqueue(MockResponse.Builder().code(200).body(edgeJson).build())

        val online = dataSource(TileNetworkConditions(isOnline = true), testScheduler)
        val live = online.queryPlaces(TrailPointQuery.searchBoxes(boundedArea), setOf(TrailPlaceSymbol.SUMMIT))
        assertThat((live as TrailPointSearchResult.Places).places.map { it.name }).containsExactly("Edge")

        val offline = dataSource(TileNetworkConditions(isOnline = false), testScheduler)
        val cached = offline.readCachedPlaces(boundedArea, setOf(TrailPlaceSymbol.SUMMIT), limit = 200)
        assertThat(cached.map { it.name }).containsExactly("Edge")

        // An intentional circular search with the inscribed radius still excludes the corner.
        val circularArea = PlaceSearchArea(center = GeoCoordinate(47.62, 12.97), radiusMeters = 1_236.53)
        assertThat(offline.readCachedPlaces(circularArea, setOf(TrailPlaceSymbol.SUMMIT), limit = 200)).isEmpty()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun anAreaReachingIntoTheBoxWithItsCenterOutsideIsKeptLiveAndFromTheCache() = runTest {
        val boundedArea = PlaceSearchArea.fromBounds(
            GeoBoundingBox(southLat = 47.60889, westLon = 12.95352, northLat = 47.63111, eastLon = 12.98648)
        )
        // Overpass answers `out tags bb`: the campsite's pin is its bounds' center, north of the box.
        val campJson = """{"elements":[{"type":"way","id":77,"bounds":{"minlat":47.6300,"minlon":12.9800,""" +
            """"maxlat":47.6340,"maxlon":12.9840},"tags":{"tourism":"camp_site","name":"Meadow Camp"}}]}"""
        server.enqueue(MockResponse.Builder().code(200).body(campJson).build())

        val online = dataSource(TileNetworkConditions(isOnline = true), testScheduler)
        val live = online.queryPlaces(TrailPointQuery.searchBoxes(boundedArea), setOf(TrailPlaceSymbol.CAMP))
        val livePlaces = (live as TrailPointSearchResult.Places).places
        assertThat(livePlaces.map { it.name }).containsExactly("Meadow Camp")
        assertThat(boundedArea.contains(livePlaces.single().coordinate)).isFalse()
        val sentQuery = URLDecoder.decode(server.takeRequest().body?.utf8().orEmpty(), Charsets.UTF_8)
        assertThat(sentQuery).contains("out tags bb;")

        val offline = dataSource(TileNetworkConditions(isOnline = false), testScheduler)
        val cached = offline.readCachedPlaces(boundedArea, setOf(TrailPlaceSymbol.CAMP), limit = 200)
        // The cache keeps the one kind a place was drawn as, never every kind its tags answer to.
        assertThat(cached).isEqualTo(livePlaces.map { it.copy(kinds = emptyList()) })

        val circularArea = PlaceSearchArea(center = GeoCoordinate(47.62, 12.97), radiusMeters = 1_236.53)
        assertThat(offline.readCachedPlaces(circularArea, setOf(TrailPlaceSymbol.CAMP), limit = 200)).isEmpty()
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aSearchReplacedByAnotherChoiceOfKindsLeavesOnlyTheNewRequestAndItsPlaces() = runBlocking<Unit> {
        val httpClient = OkHttpClient()
        val boxes = TrailPointQuery.searchBoxes(VALLEY)
        // Answered by what each request asks for, so it does not matter which reaches the server first.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val query = URLDecoder.decode(request.body?.utf8().orEmpty(), Charsets.UTF_8)
                return if ("parking" in query) {
                    MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()
                } else {
                    MockResponse.Builder().code(200).body(denseValleyJson()).build()
                }
            }
        }
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            val source = dataSource(TileNetworkConditions(isOnline = true), ioDispatcher, httpClient)
            val replaced = async { source.queryPlaces(boxes, setOf(TrailPlaceSymbol.PARKING)) }
            yield()
            assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull()

            replaced.cancel()
            val current = source.queryPlaces(boxes, setOf(TrailPlaceSymbol.SUMMIT))

            val end = withTimeout(5_000L) { runCatching { replaced.await() } }
            assertThat(end.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
            assertThat((current as TrailPointSearchResult.Places).places.map { it.name }).containsExactly("Watzmann")
            assertThat(httpClient.dispatcher.runningCallsCount()).isEqualTo(0)
            assertThat(server.requestCount).isEqualTo(2)
            assertThat(cacheDir.list().orEmpty().toList()).containsExactly("node_1.json")
        }
    }

    private fun dataSource(
        network: TileNetworkConditions,
        scheduler: TestCoroutineScheduler
    ): HttpOverpassPlaceDataSource = dataSource(network, UnconfinedTestDispatcher(scheduler))

    private fun dataSource(
        network: TileNetworkConditions,
        ioDispatcher: CoroutineDispatcher,
        httpClient: OkHttpClient = OkHttpClient()
    ): HttpOverpassPlaceDataSource {
        val interactive = TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, network)
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(network)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(interactive.isAllowed)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, network)
        }
        val client = OverpassClient(
            httpClient = httpClient,
            tileNetworkPolicy = policy,
            retryDeadline = OverpassRetryDeadline(clock),
            endpointUrl = server.url("/api/interpreter").toString()
        )
        return HttpOverpassPlaceDataSource(
            overpassClient = client,
            clock = clock,
            cacheDir = cacheDir,
            ioDispatcher = ioDispatcher
        )
    }

    private companion object {
        const val CAR_PARKS = TrailPointQuery.MAXIMUM_STORED_RESULTS + 50
        const val STAND_IN = TrailPointQuery.MAXIMUM_STORED_RESULTS
        val VALLEY = PlaceSearchArea(center = GeoCoordinate(47.62, 12.5), radiusMeters = 4_000.0)

        /** More car parks round the valley's middle than a stand-in reads, and one summit 2.45 km out. */
        fun denseValleyJson(): String {
            val parking = List(CAR_PARKS) { index ->
                val latitude = 47.62 + (index % 10) * 0.0004
                val longitude = 12.5 - (index / 10) * 0.0004
                """{"type":"node","id":${1_000 + index},"lat":$latitude,"lon":$longitude,""" +
                    """"tags":{"amenity":"parking"}}"""
            }
            val summit = """{"type":"node","id":1,"lat":47.642,"lon":12.5,""" +
                """"tags":{"natural":"peak","name":"Watzmann"}}"""
            return """{"elements":[${(parking + summit).joinToString(",")}]}"""
        }
    }
}
