package app.openhikes.core.network

import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailLookup
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceCorridorSearch
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OverpassClientPolicyTest {
    private lateinit var workDir: File

    @Before
    fun setUp() {
        workDir = File("build/test-work/overpass-policy-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun meteredDataSaverBetweenPassesBlocksGeometryPassAndKeepsListingsAndCachedTrails() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        harness.responder = { call, _ ->
            if (call == 1) {
                harness.setNetwork(METERED_DATA_SAVER)
                jsonResponse(200, LISTING_ONE_TRAIL_JSON)
            } else {
                jsonResponse(200, EMPTY_ELEMENTS_JSON)
            }
        }

        val denied = harness.trails.queryTrails(WIDE_AREA, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(denied.trails.map { it.relationId }).containsExactly(10_411L)
        assertThat(denied.trails.single().hasRoute).isFalse()
        assertThat(denied.isComplete).isFalse()
        assertThat(denied.outage).isEqualTo(CuratedTrailOutage.DATA_SAVER)
        assertThat(harness.requestCount.get()).isEqualTo(1)

        // With one candidate already cached, pass 2 is still blocked; the cached trail keeps its
        // route and the uncached listing remains listed-only in order.
        harness.setNetwork(ONLINE_UNMETERED)
        harness.trails.cacheTrails(listOf(sampleTrail(10_411L, "Almbachklamm Trail")))
        harness.requestCount.set(0)
        harness.responder = { call, _ ->
            if (call == 1) {
                harness.setNetwork(METERED_DATA_SAVER)
                jsonResponse(200, LISTING_TWO_TRAILS_JSON)
            } else {
                jsonResponse(200, EMPTY_ELEMENTS_JSON)
            }
        }

        val partial = harness.trails.queryTrails(WIDE_AREA, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(partial.trails.map { it.relationId }).containsExactly(10_411L, 10_412L).inOrder()
        assertThat(partial.trails[0].hasRoute).isTrue()
        assertThat(partial.trails[1].hasRoute).isFalse()
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.DATA_SAVER)
        assertThat(harness.requestCount.get()).isEqualTo(1)
    }

    @Test
    fun sharedWaitBetweenPassesBlocksGeometryPassAndKeepsListingsAndCachedTrails() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        harness.responder = { call, _ ->
            if (call == 1) {
                harness.deadline.recordRateLimit("300")
                jsonResponse(200, LISTING_ONE_TRAIL_JSON)
            } else {
                jsonResponse(200, EMPTY_ELEMENTS_JSON)
            }
        }

        val denied = harness.trails.queryTrails(WIDE_AREA, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(denied.trails.map { it.relationId }).containsExactly(10_411L)
        assertThat(denied.trails.single().hasRoute).isFalse()
        assertThat(denied.isComplete).isFalse()
        assertThat(denied.outage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(harness.requestCount.get()).isEqualTo(1)

        harness.clock.advanceBy(Duration.ofSeconds(300))
        harness.trails.cacheTrails(listOf(sampleTrail(10_411L, "Almbachklamm Trail")))
        harness.requestCount.set(0)
        harness.responder = { call, _ ->
            if (call == 1) {
                harness.deadline.recordRateLimit("300")
                jsonResponse(200, LISTING_TWO_TRAILS_JSON)
            } else {
                jsonResponse(200, EMPTY_ELEMENTS_JSON)
            }
        }

        val partial = harness.trails.queryTrails(WIDE_AREA, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(partial.trails.map { it.relationId }).containsExactly(10_411L, 10_412L).inOrder()
        assertThat(partial.trails[0].hasRoute).isTrue()
        assertThat(partial.trails[1].hasRoute).isFalse()
        assertThat(partial.isComplete).isFalse()
        assertThat(partial.outage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(harness.requestCount.get()).isEqualTo(1)
    }

    @Test
    fun unmeteredDataSaverPreservesAccessAcrossListingGeometryPreviewAndPlaces() = runTest {
        val harness = createHarness(
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            initialNetwork = TileNetworkConditions(isOnline = true, isMetered = false, isDataSaverEnabled = true)
        )
        harness.responder = { call, _ ->
            when (call) {
                1 -> jsonResponse(200, LISTING_ONE_TRAIL_JSON)
                2 -> jsonResponse(200, FULL_TRAIL_10411_JSON)
                3 -> jsonResponse(200, FULL_TRAIL_10412_JSON)
                else -> jsonResponse(200, SINGLE_PEAK_JSON)
            }
        }

        val wide = harness.trails.queryTrails(WIDE_AREA, limit = 10) as CuratedTrailOutcome.Trails
        assertThat(wide.trails.map { it.relationId }).containsExactly(10_411L)
        assertThat(wide.isComplete).isTrue()

        val preview = harness.trails.fetchTrail(10_412L)
        assertThat(preview.trailOrNull?.relationId).isEqualTo(10_412L)

        val places = harness.places.queryPlaces(
            TrailPointQuery.searchBoxes(PLACE_AREA),
            setOf(TrailPlaceSymbol.SUMMIT)
        ) as TrailPointSearchResult.Places
        assertThat(places.places.map { it.name }).containsExactly("Watzmann")
        assertThat(harness.requestCount.get()).isEqualTo(4)
    }

    @Test
    fun directPreviewChecksDataSaverAndSharedWaitWhileServingCacheAndRecordingWaits() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        harness.trails.cacheTrails(listOf(sampleTrail(10_411L, "Almbachklamm Trail")))

        harness.setNetwork(METERED_DATA_SAVER)
        assertThat(harness.trails.fetchTrail(10_411L).trailOrNull?.relationId).isEqualTo(10_411L)
        assertThat(harness.trails.fetchTrail(10_412L))
            .isEqualTo(CuratedTrailLookup.Failed(CuratedTrailOutage.DATA_SAVER))
        assertThat(harness.requestCount.get()).isEqualTo(0)

        harness.setNetwork(ONLINE_UNMETERED)
        harness.deadline.recordRateLimit("60")
        assertThat(harness.trails.fetchTrail(10_411L).trailOrNull?.relationId).isEqualTo(10_411L)
        assertThat(harness.trails.fetchTrail(10_412L))
            .isEqualTo(CuratedTrailLookup.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(0)

        // Direct preview 200 timeout remark sets the shared busy wait for places too.
        harness.clock.advanceBy(Duration.ofSeconds(60))
        harness.responder = { _, _ -> jsonResponse(200, TIMED_OUT_REMARK_JSON) }
        assertThat(harness.trails.fetchTrail(10_412L))
            .isEqualTo(CuratedTrailLookup.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)

        val blockedPlaces = harness.places.queryPlaces(
            TrailPointQuery.searchBoxes(PLACE_AREA),
            setOf(TrailPlaceSymbol.SUMMIT)
        )
        assertThat(blockedPlaces).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)
    }

    @Test
    fun gatewayTimeoutAndServiceUnavailableShareBoundedRetryAfterAcrossTrailsAndPlaces() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        harness.responder = { _, _ -> jsonResponse(504, "", retryAfter = "300") }

        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)

        harness.clock.advanceBy(Duration.ofSeconds(61))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)

        harness.clock.advanceBy(Duration.ofSeconds(239))
        harness.responder = { _, _ -> jsonResponse(504, "", retryAfter = "300") }
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(2)

        harness.clock.advanceBy(Duration.ofSeconds(299))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(2)

        // 503 Retry-After clamps at 15 min; 500 Retry-After is ignored and sets no wait.
        harness.clock.advanceBy(Duration.ofSeconds(1))
        harness.responder = { _, _ -> jsonResponse(503, "", retryAfter = "3600") }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        harness.clock.advanceBy(Duration.ofMillis(RetryAfterParser.MAX_DELAY_MILLIS - 1L))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(3)

        harness.clock.advanceBy(Duration.ofMillis(1L))
        harness.responder = { _, _ -> jsonResponse(500, "", retryAfter = "300") }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE))
        assertThat(harness.requestCount.get()).isEqualTo(5)
    }

    @Test
    fun busyAndAbortedResponsesUseShorterWaitThanQuotaAndNonBusyRemarkNeverClaimsRateLimit() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))

        // 429 without Retry-After -> 60s quota wait.
        harness.responder = { _, _ -> jsonResponse(429, "") }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        harness.clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)

        harness.clock.advanceBy(
            Duration.ofMillis(
                OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS -
                    OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS
            )
        )

        // 200 timed-out remark -> RATE_LIMITED with shorter 15s busy wait shared across callers.
        harness.responder = { _, _ -> jsonResponse(200, TIMED_OUT_REMARK_JSON) }
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(2)

        harness.clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS))

        // 200 quota remark -> 60s quota wait (still blocked at 15s).
        harness.responder = { _, _ -> jsonResponse(200, QUOTA_REMARK_JSON) }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        harness.clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(3)

        harness.clock.advanceBy(
            Duration.ofMillis(
                OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS -
                    OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS
            )
        )

        // Non-busy remark reports UNAVAILABLE with no wait on both places and trails.
        harness.responder = { _, _ -> jsonResponse(200, PARSE_ERROR_REMARK_JSON) }
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE))
        assertThat(harness.requestCount.get()).isEqualTo(5)
    }

    @Test
    fun malformedAndDateRetryAfterHeadersRespectPolicyWithoutAutomaticRetries() = runTest {
        val harness = createHarness(
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            startInstant = Instant.parse("2026-11-23T08:00:00Z")
        )

        // Malformed 429 header -> 1 request, 60s default.
        harness.responder = { _, _ -> jsonResponse(429, "", retryAfter = "+60") }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)
        harness.clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS - 1L))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(1)

        // Malformed 504 header -> 1 request, 15s busy default.
        harness.clock.advanceBy(Duration.ofMillis(1L))
        harness.responder = { _, _ -> jsonResponse(504, "", retryAfter = "not-a-date") }
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(2)
        harness.clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS - 1L))
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(2)

        // Valid future IMF-fixdate on 504 -> exact 150s wait from current fake clock.
        harness.clock.advanceBy(Duration.ofMillis(1L))
        harness.responder = { _, _ -> jsonResponse(504, "", retryAfter = "Mon, 23 Nov 2026 08:03:45 GMT") }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(3)
        harness.clock.advanceBy(Duration.ofSeconds(149))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.RATE_LIMITED))
        assertThat(harness.requestCount.get()).isEqualTo(3)
        harness.clock.advanceBy(Duration.ofSeconds(1))
        harness.responder = { _, _ -> jsonResponse(200, SINGLE_PEAK_JSON) }
        val recovered = harness.places.queryPlaces(
            TrailPointQuery.searchBoxes(PLACE_AREA),
            setOf(TrailPlaceSymbol.SUMMIT)
        ) as TrailPointSearchResult.Places
        assertThat(recovered.places.map { it.name }).containsExactly("Watzmann")
        assertThat(harness.requestCount.get()).isEqualTo(4)
    }

    @Test
    fun timedOutCorridorQueryStopsRemainingStretchesAndKeepsCachedPlaces() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        val route = List(31) { step -> RouteCoordinate(latitude = 47.50 + step * 0.01, longitude = 12.50) }
        val stretches = TrailPlaceCorridorSearch.areas(route)
        assertThat(stretches.size).isGreaterThan(2)

        // Pre-populate disk cache with one summit along a later stretch.
        val cachedCoord = stretches[1].center
        val cachedPeakJson = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 42,
                  "lat": ${cachedCoord.latitude},
                  "lon": ${cachedCoord.longitude},
                  "tags": { "natural": "peak", "name": "Cached Corridor Peak" }
                }
              ]
            }
        """.trimIndent()
        harness.responder = { _, _ -> jsonResponse(200, cachedPeakJson) }
        harness.places.queryPlaces(TrailPointQuery.searchBoxes(stretches[1]), setOf(TrailPlaceSymbol.SUMMIT))
        harness.requestCount.set(0)

        // First stretch times out with HTTP 200 remark; stretches 2..N send zero requests.
        harness.responder = { _, _ -> jsonResponse(200, TIMED_OUT_REMARK_JSON) }
        val source = object : TrailPointSource {
            override val isAvailable: Boolean = true

            override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>) =
                harness.places.queryPlaces(TrailPointQuery.searchBoxes(area), symbols)

            override suspend fun cachedPlaces(
                area: PlaceSearchArea,
                symbols: Set<TrailPlaceSymbol>,
                limit: Int
            ): List<TrailPoint> = harness.places.readCachedPlaces(area, symbols, limit)
        }

        val outcome = TrailPlaceCorridorSearch.search(
            route = route,
            excluding = emptyList(),
            source = source,
            symbols = setOf(TrailPlaceSymbol.SUMMIT)
        )
        assertThat(harness.requestCount.get()).isEqualTo(1)
        assertThat(outcome.outage).isEqualTo(PlaceSearchOutage.RATE_LIMITED)
        assertThat(outcome.places.map { it.name }).containsExactly("Cached Corridor Peak")
    }

    @Test
    fun aSilentServerCostsACorridorSearchOneWaitAndTheNextSearchNothing() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        val route = List(31) { step -> RouteCoordinate(latitude = 47.50 + step * 0.01, longitude = 12.50) }
        val source = object : TrailPointSource {
            override val isAvailable: Boolean = true

            override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>) =
                harness.places.queryPlaces(TrailPointQuery.searchBoxes(area), symbols)
        }
        harness.responder = { _, _ -> throw SocketTimeoutException("timeout") }

        val silent = TrailPlaceCorridorSearch.search(route, emptyList(), source, setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(silent.outage).isEqualTo(PlaceSearchOutage.UNAVAILABLE)
        assertThat(harness.requestCount.get()).isEqualTo(1)

        harness.requestCount.set(0)
        harness.responder = { _, _ -> jsonResponse(200, EMPTY_ELEMENTS_JSON) }
        val answered = TrailPlaceCorridorSearch.search(route, emptyList(), source, setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(answered.outage).isNull()
        assertThat(harness.requestCount.get()).isEqualTo(TrailPlaceCorridorSearch.areas(route).size)
    }

    @Test
    fun ioExceptionSaysWhatHoldsRequestsBackByThenAndUnavailableWhenNothingDoesWithoutRetries() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        harness.responder = { _, _ -> throw IOException("connection reset") }

        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.UNAVAILABLE))
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.UNAVAILABLE))
        assertThat(harness.requestCount.get()).isEqualTo(2)

        // Flip to metered Data Saver mid-flight before throwing IOException.
        harness.responder = { _, _ ->
            harness.setNetwork(METERED_DATA_SAVER)
            throw IOException("aborted on metered")
        }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.DATA_SAVER))

        harness.setNetwork(ONLINE_UNMETERED)
        assertThat(
            harness.places.queryPlaces(TrailPointQuery.searchBoxes(PLACE_AREA), setOf(TrailPlaceSymbol.SUMMIT))
        ).isEqualTo(TrailPointSearchResult.Failed(PlaceSearchOutage.DATA_SAVER))
        assertThat(harness.requestCount.get()).isEqualTo(4)

        // Lose the network mid-flight instead.
        harness.setNetwork(ONLINE_UNMETERED)
        harness.responder = { _, _ ->
            harness.setNetwork(OFFLINE)
            throw IOException("connection lost")
        }
        assertThat(harness.trails.queryTrails(NARROW_AREA, limit = 10))
            .isEqualTo(CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE))
        assertThat(harness.requestCount.get()).isEqualTo(5)
    }

    private fun createHarness(
        ioDispatcher: CoroutineDispatcher,
        initialNetwork: TileNetworkConditions = ONLINE_UNMETERED,
        startInstant: Instant = Instant.parse("2026-06-15T08:00:00Z"),
        initialResponder: (Int, Request) -> Response = { _, _ -> jsonResponse(200, EMPTY_ELEMENTS_JSON) }
    ): Harness {
        val clock = TestClock(startInstant)
        val deadline = OverpassRetryDeadline(clock)
        val conditionsFlow = MutableStateFlow(initialNetwork)
        val interactiveFlow = MutableStateFlow(
            TileNetworkPolicyEvaluator.evaluate(TileNetworkPurpose.INTERACTIVE, initialNetwork).isAllowed
        )
        val policy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> = conditionsFlow
            override val allowsInteractiveRequests: StateFlow<Boolean> = interactiveFlow
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
                TileNetworkPolicyEvaluator.evaluate(purpose, conditionsFlow.value)
        }
        val requestCount = AtomicInteger(0)
        lateinit var harness: Harness
        val interceptor = Interceptor { chain ->
            val call = requestCount.incrementAndGet()
            harness.responder(call, chain.request())
        }
        val httpClient = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val client = OverpassClient(
            httpClient = httpClient,
            tileNetworkPolicy = policy,
            retryDeadline = deadline,
            endpointUrl = "https://overpass.test/api/interpreter"
        )
        val trails = HttpOverpassCuratedTrailDataSource(
            overpassClient = client,
            clock = clock,
            cacheDir = File(workDir, "trails-${System.nanoTime()}"),
            ioDispatcher = ioDispatcher
        )
        val places = HttpOverpassPlaceDataSource(
            overpassClient = client,
            clock = clock,
            cacheDir = File(workDir, "places-${System.nanoTime()}"),
            ioDispatcher = ioDispatcher
        )
        harness = Harness(
            clock = clock,
            deadline = deadline,
            trails = trails,
            places = places,
            requestCount = requestCount,
            setNetwork = { next ->
                conditionsFlow.value = next
                interactiveFlow.value = TileNetworkPolicyEvaluator.evaluate(
                    TileNetworkPurpose.INTERACTIVE,
                    next
                ).isAllowed
            },
            responder = initialResponder
        )
        return harness
    }

    private fun jsonResponse(code: Int, body: String, retryAfter: String? = null): Response {
        val builder = Response.Builder()
            .request(Request.Builder().url("https://overpass.test/api/interpreter").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) builder.header("Retry-After", retryAfter)
        return builder.build()
    }

    private fun sampleTrail(relationId: Long, title: String): CuratedTrail = CuratedTrail(
        relationId = relationId,
        title = title,
        route = listOf(RouteCoordinate(47.668, 13.025), RouteCoordinate(47.681, 13.012)),
        distanceMeters = 1_800.0,
        trailhead = GeoCoordinate(47.668, 13.025),
        bounds = CuratedTrailBoundingBox(south = 47.668, west = 13.012, north = 47.681, east = 13.025)
    )

    private class Harness(
        val clock: TestClock,
        val deadline: OverpassRetryDeadline,
        val trails: HttpOverpassCuratedTrailDataSource,
        val places: HttpOverpassPlaceDataSource,
        val requestCount: AtomicInteger,
        val setNetwork: (TileNetworkConditions) -> Unit,
        var responder: (Int, Request) -> Response
    )

    private companion object {
        val ONLINE_UNMETERED = TileNetworkConditions(isOnline = true, isMetered = false, isDataSaverEnabled = false)
        val OFFLINE = TileNetworkConditions(isOnline = false)
        val METERED_DATA_SAVER = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        val NARROW_AREA = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 5_000.0)
        val WIDE_AREA = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 25_000.0)
        val PLACE_AREA = PlaceSearchArea(center = GeoCoordinate(47.62, 12.50), radiusMeters = 4_000.0)

        const val EMPTY_ELEMENTS_JSON = """{"elements":[]}"""
        const val TIMED_OUT_REMARK_JSON =
            """{"elements":[],"remark":"runtime error: Query timed out in \"query\" at line 1 after 25 seconds."}"""
        const val QUOTA_REMARK_JSON =
            """{"elements":[],"remark":"runtime error: open64: Dispatcher_Client::request_read_and_idx::rate_limited"}"""
        const val PARSE_ERROR_REMARK_JSON =
            """{"elements":[],"remark":"error: parse error: unexpected token"}"""
        const val SINGLE_PEAK_JSON =
            """{"elements":[{"type":"node","id":1,"lat":47.642,"lon":12.5,"tags":{"natural":"peak","name":"Watzmann"}}]}"""

        val LISTING_ONE_TRAIL_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "bounds": { "minlat": 47.668, "minlon": 13.012, "maxlat": 47.681, "maxlon": 13.025 },
                  "tags": { "type": "route", "route": "hiking", "name": "Almbachklamm Trail" }
                }
              ]
            }
        """.trimIndent()

        val LISTING_TWO_TRAILS_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10411,
                  "bounds": { "minlat": 47.668, "minlon": 13.012, "maxlat": 47.681, "maxlon": 13.025 },
                  "tags": { "type": "route", "route": "hiking", "name": "Almbachklamm Trail" }
                },
                {
                  "type": "relation",
                  "id": 10412,
                  "bounds": { "minlat": 47.669, "minlon": 13.013, "maxlat": 47.682, "maxlon": 13.026 },
                  "tags": { "type": "route", "route": "hiking", "name": "Ettenberg Loop" }
                }
              ]
            }
        """.trimIndent()

        val FULL_TRAIL_10411_JSON = """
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
                        { "lat": 47.6810, "lon": 13.0120 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val FULL_TRAIL_10412_JSON = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 10412,
                  "tags": { "type": "route", "route": "hiking", "name": "Ettenberg Loop" },
                  "members": [
                    {
                      "type": "way",
                      "role": "",
                      "geometry": [
                        { "lat": 47.6690, "lon": 13.0260 },
                        { "lat": 47.6820, "lon": 13.0130 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
