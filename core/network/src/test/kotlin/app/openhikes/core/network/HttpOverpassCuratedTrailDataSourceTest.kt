package app.openhikes.core.network

import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailShape
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HttpOverpassCuratedTrailDataSourceTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("overpass-curated-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun singleRequestDecodesCachesAndServesCachedTrailsForArea() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(FULL_RELATION_JSON).build()
        }

        val clock = TestClock(1_780_000_000_000L)
        val dataSource =
            createDataSource(
                allowsNetwork = true,
                clock = clock,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            )
        val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 5_000.0)
        val outcome = dataSource.queryTrails(area, limit = 10)

        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val trails = (outcome as CuratedTrailOutcome.Trails).trails
        assertThat(trails).hasSize(1)
        assertThat(trails.single().title).isEqualTo("Almbachklamm Trail")
        assertThat(server.requestCount).isEqualTo(1)

        val cached = dataSource.readCachedTrails(area, limit = 10)
        assertThat(cached).hasSize(1)
        assertThat(cached.single().relationId).isEqualTo(10_411L)
    }

    @Test
    fun wideAreaRunsTwoPassListingThenGeometryAndSharedRetryDeadlineBlocksAfter429() = runTest {
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls += 1
                return when (calls) {
                    1 -> MockResponse.Builder().code(200).body(LISTING_ONLY_JSON).build()
                    2 -> MockResponse.Builder().code(200).body(FULL_RELATION_JSON).build()
                    else -> MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
                }
            }
        }

        val clock = TestClock(1_780_000_000_000L)
        val deadline = OverpassRetryDeadline(clock)
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = clock,
            retryDeadline = deadline,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val wideArea = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val outcome = dataSource.queryTrails(wideArea, limit = 10)
        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        assertThat((outcome as CuratedTrailOutcome.Trails).trails).hasSize(1)
        assertThat(server.requestCount).isEqualTo(2)

        // Third call receives 429; fourth call is blocked locally without hitting server.
        val limited = dataSource.queryTrails(wideArea, limit = 10)
        val blocked = dataSource.queryTrails(wideArea, limit = 10)
        assertThat(limited).isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(blocked).isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun timedOutHttp200WithPartialElementsIsNotMarkedComplete() = runTest {
        val timedOutBody = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "tags": { "type": "route", "route": "hiking", "name": "Almbachklamm Trail" },
                  "members": [
                    {
                      "type": "way",
                      "role": "",
                      "geometry": [
                        { "lat": 47.6680, "lon": 13.0250 },
                        { "lat": 47.6740, "lon": 13.0190 }
                      ]
                    }
                  ]
                }
              ],
              "remark": "runtime error: Query timed out in \"query\" at line 1 after 25 seconds."
            }
        """.trimIndent()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(timedOutBody).build()
        }
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = TestClock(1_780_000_000_000L),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 5_000.0)
        val outcome = dataSource.queryTrails(area, limit = 10)
        assertThat(outcome).isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
    }

    @Test
    fun aTemporaryFileAKilledProcessLeftIsGoneOnceTheCacheIsRead() = runTest {
        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = false,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val leftover = leftoverTemporaryFile(File(tempDir, "overpass_cache"), "rel_10411.json", clock)
        val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 5_000.0)

        assertThat(dataSource.readCachedTrails(area, limit = 10)).isEmpty()

        assertThat(leftover.exists()).isFalse()
    }

    @Test
    fun wideAreaKeepsListingMetadataAndBoundsWhenGeometryReturns429() = runTest {
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls += 1
                return when (calls) {
                    1 -> MockResponse.Builder().code(200).body(LISTING_ONLY_JSON).build()
                    else -> MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
                }
            }
        }

        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val wideArea = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val outcome = dataSource.queryTrails(wideArea, limit = 10)

        assertThat(server.requestCount).isEqualTo(2)
        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val partial = outcome as CuratedTrailOutcome.Trails
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(partial.trails).hasSize(1)

        val listed = partial.trails.single()
        assertThat(listed.relationId).isEqualTo(10_411L)
        assertThat(listed.title).isEqualTo("Almbachklamm Trail")
        assertThat(listed.facts.shape).isEqualTo(TrailShape.LOOP)
        assertThat(listed.hasRoute).isFalse()
        assertThat(listed.route).isEmpty()
        assertThat(listed.trailhead).isNull()
        assertThat(listed.distanceMeters).isEqualTo(0.0)
        assertThat(listed.bounds).isEqualTo(
            CuratedTrailBoundingBox(south = 47.668, west = 13.012, north = 47.681, east = 13.025)
        )
        assertThat(listed.pinCoordinate).isEqualTo(listed.bounds.center)
        assertThat(File(tempDir, "overpass_cache").list().orEmpty().toList()).isEmpty()
        assertThat(dataSource.readCachedTrails(wideArea, limit = 10)).isEmpty()
    }

    @Test
    fun wideAreaKeepsListingsWhenGeometryRequestIsInterrupted() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(LISTING_ONLY_JSON).build()
        }

        var attempt = 0
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    attempt += 1
                    if (attempt == 2) throw IOException("Connection reset by peer")
                    chain.proceed(chain.request())
                }
            )
            .build()

        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = clock,
            httpClient = httpClient,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val wideArea = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val outcome = dataSource.queryTrails(wideArea, limit = 10)

        assertThat(outcome).isInstanceOf(CuratedTrailOutcome.Trails::class.java)
        val partial = outcome as CuratedTrailOutcome.Trails
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.UNAVAILABLE)
        assertThat(partial.trails.map { it.relationId }).containsExactly(10_411L)
        assertThat(partial.trails.single().hasRoute).isFalse()
        assertThat(dataSource.readCachedTrails(wideArea, limit = 10)).isEmpty()
    }

    @Test
    fun wideAreaPreservesOrderAndCachedLinesAlongsideListedOnlyRowsOnGeometry429() = runTest {
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls += 1
                return when (calls) {
                    1 -> MockResponse.Builder().code(200).body(MULTI_LISTING_JSON).build()
                    else -> MockResponse.Builder().code(429).addHeader("Retry-After", "60").build()
                }
            }
        }

        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        dataSource.cacheTrails(listOf(trail(relationId = 10_412L, distanceMeters = 3_200.0)))

        val wideArea = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val outcome = dataSource.queryTrails(wideArea, limit = 10)

        assertThat(server.requestCount).isEqualTo(2)
        val partial = outcome as CuratedTrailOutcome.Trails
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(partial.trails.map { it.relationId }).containsExactly(10_411L, 10_412L, 10_413L).inOrder()
        assertThat(partial.trails[0].hasRoute).isFalse()
        assertThat(partial.trails[0].trailhead).isNull()
        assertThat(partial.trails[0].distanceMeters).isEqualTo(0.0)
        assertThat(partial.trails[1].hasRoute).isTrue()
        assertThat(partial.trails[1].distanceMeters).isEqualTo(3_200.0)
        assertThat(partial.trails[2].hasRoute).isFalse()
        assertThat(partial.trails[2].trailhead).isNull()
        assertThat(File(tempDir, "overpass_cache").list().orEmpty().toList()).containsExactly("rel_10412.json")
    }

    @Test
    fun wideAreaDropsCandidateConfirmedUndrawableBySuccessfulGeometryResponse() = runTest {
        var calls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls += 1
                return when (calls) {
                    1 -> MockResponse.Builder().code(200).body(MULTI_LISTING_JSON).build()
                    else -> MockResponse.Builder().code(200).body(FULL_RELATION_JSON).build()
                }
            }
        }

        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = true,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val wideArea = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val outcome = dataSource.queryTrails(wideArea, limit = 10)

        assertThat(server.requestCount).isEqualTo(2)
        val complete = outcome as CuratedTrailOutcome.Trails
        assertThat(complete.isComplete).isTrue()
        assertThat(complete.outage).isNull()
        assertThat(complete.trails.map { it.relationId }).containsExactly(10_411L)
    }

    @Test
    fun cacheTrailsRefusesListedOnlyPlaceholder() = runTest {
        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = false,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val placeholder = CuratedTrail(
            relationId = 10_411L,
            title = "Almbachklamm Trail",
            route = emptyList(),
            distanceMeters = 0.0,
            trailhead = null,
            bounds = CuratedTrailBoundingBox(south = 47.668, west = 13.012, north = 47.681, east = 13.025)
        )

        dataSource.cacheTrails(listOf(placeholder))

        assertThat(File(tempDir, "overpass_cache").list().orEmpty().toList()).isEmpty()
    }

    @Test
    fun aTrailThatCannotBeEncodedIsSkippedAndTheTrailsAfterItAreStillKept() = runTest {
        val clock = TestClock(1_780_000_000_000L)
        val dataSource = createDataSource(
            allowsNetwork = false,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // JSON has no NaN, so this trail's record cannot be encoded.
        dataSource.cacheTrails(listOf(trail(relationId = 1L, distanceMeters = Double.NaN), trail(relationId = 2L)))

        assertThat(File(tempDir, "overpass_cache").list().orEmpty().toList()).containsExactly("rel_2.json")
    }

    private fun trail(relationId: Long, distanceMeters: Double = 1_400.0): CuratedTrail = CuratedTrail(
        relationId = relationId,
        title = "Almbachklamm Trail",
        route = listOf(RouteCoordinate(latitude = 47.668, longitude = 13.025), RouteCoordinate(47.681, 13.012)),
        distanceMeters = distanceMeters,
        trailhead = GeoCoordinate(latitude = 47.668, longitude = 13.025),
        bounds = CuratedTrailBoundingBox(south = 47.668, west = 13.012, north = 47.681, east = 13.025)
    )

    private fun createDataSource(
        allowsNetwork: Boolean,
        clock: TestClock,
        retryDeadline: OverpassRetryDeadline = OverpassRetryDeadline(clock),
        httpClient: OkHttpClient = OkHttpClient(),
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher
    ): HttpOverpassCuratedTrailDataSource {
        val conditions = TileNetworkConditions(isOnline = allowsNetwork)
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = MutableStateFlow(conditions)
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(allowsNetwork)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditions, simulatesOffline = !allowsNetwork)
        }
        val client = OverpassClient(
            httpClient = httpClient,
            tileNetworkPolicy = policy,
            retryDeadline = retryDeadline,
            endpointUrl = server.url("/api/interpreter").toString()
        )
        return HttpOverpassCuratedTrailDataSource(
            overpassClient = client,
            clock = clock,
            cacheDir = File(tempDir, "overpass_cache"),
            ioDispatcher = ioDispatcher
        )
    }

    private companion object {
        val MULTI_LISTING_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "bounds": { "minlat": 47.668, "minlon": 13.012, "maxlat": 47.681, "maxlon": 13.025 },
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Almbachklamm Trail",
                    "roundtrip": "yes"
                  }
                },
                {
                  "type": "relation",
                  "id": 10412,
                  "bounds": { "minlat": 47.669, "minlon": 13.013, "maxlat": 47.680, "maxlon": 13.024 },
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Cached Gorge Trail"
                  }
                },
                {
                  "type": "relation",
                  "id": 10413,
                  "bounds": { "minlat": 47.670, "minlon": 13.014, "maxlat": 47.679, "maxlon": 13.023 },
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Uncached Ridge Path"
                  }
                }
              ]
            }
        """.trimIndent()

        val LISTING_ONLY_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "bounds": { "minlat": 47.668, "minlon": 13.012, "maxlat": 47.681, "maxlon": 13.025 },
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Almbachklamm Trail",
                    "roundtrip": "yes"
                  }
                }
              ]
            }
        """.trimIndent()

        val FULL_RELATION_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "tags": {
                    "type": "route",
                    "route": "hiking",
                    "name": "Almbachklamm Trail",
                    "osmc:symbol": "red:white:red_bar",
                    "ref": "411",
                    "roundtrip": "yes"
                  },
                  "members": [
                    {
                      "type": "way",
                      "ref": 1,
                      "role": "",
                      "geometry": [
                        { "lat": 47.6680, "lon": 13.0250 },
                        { "lat": 47.6740, "lon": 13.0190 },
                        { "lat": 47.6810, "lon": 13.0120 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
