package app.openhikes.core.map

import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.network.OpenHikesUserAgent
import app.openhikes.core.network.di.NetworkProvidesModule
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class MapHttpFetcherTest {
    private lateinit var server: MockWebServer
    private val buildInfo = AppBuildInfo(versionName = "1.4.0", versionCode = 14)

    @Before
    fun startServer() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun stopServer() {
        server.close()
    }

    @Test
    fun mapRequestsWaitForASlowConnectionAsLongAsMapLibreDid() = runTest {
        val client = fetcher().httpClient

        // MapLibre's own transport: 30 seconds to connect, and no limit on a download still moving.
        assertThat(client.connectTimeoutMillis).isEqualTo(TimeUnit.SECONDS.toMillis(30).toInt())
        assertThat(client.readTimeoutMillis).isEqualTo(0)
        assertThat(client.writeTimeoutMillis).isEqualTo(0)
        assertThat(client.callTimeoutMillis).isEqualTo(0)
    }

    @Test
    fun mapRequestsAreTheTileClientsOwnWithItsUserAgentAndNoCache() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("tile").build())
        val fetcher = fetcher()

        val response = fetcher.fetch(MapHttpRequest(server.url("/1/2/3.png").toString()), conditional = true)

        assertThat(response?.code).isEqualTo(200)
        assertThat(server.takeRequest().headers[OpenHikesUserAgent.HEADER_NAME])
            .isEqualTo(OpenHikesUserAgent.build(buildInfo))
        assertThat(fetcher.httpClient.cache).isNull()
    }

    @Test
    fun aRequestTheGateRefusesOnceItHasItsSlotIsNeverSent() = runTest {
        val response = fetcher().fetch(
            MapHttpRequest(server.url("/1/2/3.png").toString()),
            conditional = true,
            maySend = { false }
        )

        assertThat(response).isNull()
        assertThat(server.requestCount).isEqualTo(0)
    }

    private fun TestScope.fetcher() = MapHttpFetcher(
        tileClient = NetworkProvidesModule.provideTileOkHttpClient(buildInfo),
        clock = TestClock(),
        ioDispatcher = StandardTestDispatcher(testScheduler)
    )
}
