package app.openhikes.core.network

import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.net.InetAddress
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Counts what actually reaches a server, so OkHttp's own follow-ups and retries are visible: the
 * gate must hold at the moment of sending, and nothing may repeat a POST by itself.
 */
class OverpassClientTransportTest {
    private lateinit var server: MockWebServer
    private val clock = TestClock(Instant.parse("2026-06-15T08:00:00Z"))
    private val deadline = OverpassRetryDeadline(clock)
    private val conditions = MutableStateFlow(ONLINE_UNMETERED)
    private val policy = object : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = this@OverpassClientTransportTest.conditions
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun serviceUnavailableWithZeroRetryAfterIsNotReplayed() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        val outcome = client().execute(QUERY) { it.decodeToString() }

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(deadline.isCoolingDown()).isTrue()
    }

    @Test
    fun retryAfterBeyondIntRangeIsCappedInsteadOfCrashing() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "2147483648").build())

        val outcome = client().execute(QUERY) { it.decodeToString() }

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(1)
        clock.advanceBy(Duration.ofMillis(RetryAfterParser.MAX_DELAY_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun dataSaverTurnedOnWhileConnectingSendsNothing() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val client = client(onLookup = { conditions.value = METERED_DATA_SAVER })

        val outcome = client.execute(QUERY) { it.decodeToString() }

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.OFFLINE))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun waitRecordedByAnotherCallerWhileConnectingSendsNothing() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val client = client(onLookup = { deadline.recordRateLimit("300") })

        val outcome = client.execute(QUERY) { it.decodeToString() }

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun redirectIsNotFollowed() {
        server.enqueue(
            MockResponse.Builder().code(307).addHeader("Location", server.url("/elsewhere").toString()).build()
        )
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(client().execute(QUERY) { it.decodeToString() })
            .isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun requestTimeoutIsNotRepeated() {
        server.enqueue(MockResponse.Builder().code(408).build())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(client().execute(QUERY) { it.decodeToString() })
            .isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun connectionDroppedAfterSendingIsNotRepeated() {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(client().execute(QUERY) { it.decodeToString() })
            .isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    private fun client(onLookup: () -> Unit = {}): OverpassClient {
        val dns = Dns { hostname ->
            onLookup()
            listOf(InetAddress.getByName(hostname))
        }
        return OverpassClient(
            httpClient = OkHttpClient.Builder().dns(dns).build(),
            tileNetworkPolicy = policy,
            retryDeadline = deadline,
            endpointUrl = server.url("/api/interpreter").toString()
        )
    }

    private companion object {
        const val QUERY = "[out:json];node(1);out;"
        val ONLINE_UNMETERED = TileNetworkConditions(isOnline = true, isMetered = false, isDataSaverEnabled = false)
        val METERED_DATA_SAVER = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
    }
}
