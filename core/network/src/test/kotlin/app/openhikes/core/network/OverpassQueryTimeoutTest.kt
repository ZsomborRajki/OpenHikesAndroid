package app.openhikes.core.network

import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Test

/**
 * Reads each request's timeouts beside the `[timeout:]` its query carries, so a search cannot be
 * given another query's patience.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OverpassQueryTimeoutTest {
    private val workDir = Files.createTempDirectory("overpass-timeouts").toFile()
    private val clock = TestClock(1_780_000_000_000L)
    private val asked = mutableListOf<Asked>()
    private val client = OverpassClient(
        httpClient = OkHttpClient.Builder().addInterceptor(::record).build(),
        tileNetworkPolicy = object : TileNetworkPolicy {
            override val conditions: StateFlow<TileNetworkConditions> =
                MutableStateFlow(TileNetworkConditions(isOnline = true))
            override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
            override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision = TileNetworkDecision.Allowed
        },
        retryDeadline = OverpassRetryDeadline(clock),
        endpointUrl = "https://overpass.test/api/interpreter"
    )

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun everySearchWaitsForTheTimeItsOwnQueryGivesTheServer() = runTest {
        val ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        val trails = HttpOverpassCuratedTrailDataSource(client, clock, workDir.resolve("trails"), ioDispatcher)
        val places = HttpOverpassPlaceDataSource(client, clock, workDir.resolve("places"), ioDispatcher)

        trails.queryTrails(CommunitySearchArea(center = CENTER, radiusMeters = 5_000.0), limit = 10)
        trails.queryTrails(CommunitySearchArea(center = CENTER, radiusMeters = 25_000.0), limit = 10)
        trails.fetchTrail(10_412L)
        places.queryPlaces(
            TrailPointQuery.searchBoxes(PlaceSearchArea(center = CENTER, radiusMeters = 4_000.0)),
            setOf(TrailPlaceSymbol.SUMMIT)
        )

        val listing = Asked(ofServerSeconds = 25, readSeconds = 60, overallSeconds = 80)
        val lines = Asked(ofServerSeconds = 30, readSeconds = 65, overallSeconds = 85)
        assertThat(asked).containsExactly(listing, listing, lines, lines, listing).inOrder()
    }

    private fun record(chain: Interceptor.Chain): Response {
        val query = URLDecoder.decode(
            Buffer().also { checkNotNull(chain.request().body).writeTo(it) }.readUtf8(),
            Charsets.UTF_8
        )
        asked += Asked(
            ofServerSeconds = checkNotNull(SERVER_TIMEOUT.find(query)).groupValues[1].toLong(),
            readSeconds = TimeUnit.MILLISECONDS.toSeconds(chain.readTimeoutMillis().toLong()),
            overallSeconds = TimeUnit.NANOSECONDS.toSeconds(chain.call().timeout().timeoutNanos())
        )
        return Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(ONE_LISTED_TRAIL_JSON.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private data class Asked(val ofServerSeconds: Long, val readSeconds: Long, val overallSeconds: Long)

    private companion object {
        val CENTER = GeoCoordinate(47.674, 13.019)
        val SERVER_TIMEOUT = Regex("""\[timeout:(\d+)]""")
        const val ONE_LISTED_TRAIL_JSON =
            """{"elements":[{"type":"relation","id":10411,""" +
                """"bounds":{"minlat":47.668,"minlon":13.012,"maxlat":47.681,"maxlon":13.025},""" +
                """"tags":{"type":"route","route":"hiking","name":"Almbachklamm Trail"}}]}"""
    }
}
