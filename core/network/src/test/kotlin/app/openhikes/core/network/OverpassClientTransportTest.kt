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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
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

        val outcome = ask()

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(deadline.isCoolingDown()).isTrue()
    }

    @Test
    fun retryAfterBeyondIntRangeIsCappedInsteadOfCrashing() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "2147483648").build())

        val outcome = ask()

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

        val outcome = ask(client)

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.DATA_SAVER))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun waitRecordedByAnotherCallerWhileConnectingSendsNothing() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val client = client(onLookup = { deadline.recordRateLimit("300") })

        val outcome = ask(client)

        assertThat(outcome).isEqualTo(OverpassOutcome.Failed(OverpassFailure.RATE_LIMITED))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test
    fun redirectIsNotFollowed() {
        server.enqueue(
            MockResponse.Builder().code(307).addHeader("Location", server.url("/elsewhere").toString()).build()
        )
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(ask()).isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun requestTimeoutIsNotRepeated() {
        server.enqueue(MockResponse.Builder().code(408).build())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(ask()).isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun connectionDroppedAfterSendingIsNotRepeated() {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        assertThat(ask()).isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun anAnswerLaterThanTwentySecondsArrives() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        val outcome = ask(client(socketFactory = SilentServerSocketFactory(LATEST_ANSWER_SECONDS)))

        assertThat(outcome).isEqualTo(OverpassOutcome.Success("ok"))
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun aServerSilentPastTheWholeWaitIsGivenUpOnAndMayBeAskedAgainAtOnce() {
        // Counted here: the silence takes no time, so the client may hang up before the server counts.
        var lookups = 0
        val client = client(
            onLookup = { lookups += 1 },
            socketFactory = SilentServerSocketFactory(PAST_THE_WAIT_SECONDS)
        )

        assertThat(ask(client)).isEqualTo(OverpassOutcome.Failed(OverpassFailure.TIMED_OUT))
        assertThat(ask(client)).isEqualTo(OverpassOutcome.Failed(OverpassFailure.TIMED_OUT))
        assertThat(lookups).isEqualTo(2)
    }

    @Test
    fun anAnswerTooLongIsNoAnswerAndHoldsNothingBack() {
        val limit = OverpassClient.MAX_ANSWER_BYTES
        server.enqueue(paddedAnswer("{}", limit + 1).build())
        server.enqueue(paddedAnswer("{}", limit).build())
        fun lengthRead() = runBlocking { client().execute(QUERY, SERVER_TIMEOUT_SECONDS) { it.size.toLong() } }

        assertThat(lengthRead()).isEqualTo(OverpassOutcome.Failed(OverpassFailure.UNAVAILABLE))
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(deadline.isCoolingDown()).isFalse()

        assertThat(lengthRead()).isEqualTo(OverpassOutcome.Success(limit))
    }

    @Test
    fun aSearchLeftBeforeTheAnswerCancelsItsRequest() = StalledHttpServer.stallBeforeHeaders().use { stalled ->
        assertLeavingCancels(stalled)
    }

    @Test
    fun aSearchLeftHalfwayThroughALargeAnswerStopsReadingIt() {
        val firstHalf = ByteArray(HALF_ANSWER_BYTES) { ' '.code.toByte() }
        StalledHttpServer.stallMidBody(firstHalf, totalLength = 2 * HALF_ANSWER_BYTES).use(::assertLeavingCancels)
    }

    /** Leaves a search while its read waits on [stalled], and checks nothing of it is left behind. */
    private fun assertLeavingCancels(stalled: StalledHttpServer) = runBlocking {
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            val httpClient = stalled.client()
            val client = client(httpClient, endpointUrl = stalled.url("/api/interpreter"))
            val decoded = AtomicBoolean(false)

            val search = async(ioDispatcher) {
                client.execute(QUERY, SERVER_TIMEOUT_SECONDS) {
                    decoded.set(true)
                    it.decodeToString()
                }
            }

            stalled.assertCancelReleasesStalledRead(search)
            assertThat(decoded.get()).isFalse()
            assertThat(httpClient.dispatcher.runningCallsCount()).isEqualTo(0)
            assertThat(httpClient.connectionPool.connectionCount()).isEqualTo(0)
            assertThat(deadline.isCoolingDown()).isFalse()
        }
    }

    private fun ask(client: OverpassClient = client()): OverpassOutcome<String> = runBlocking {
        client.execute(QUERY, SERVER_TIMEOUT_SECONDS) { it.decodeToString() }
    }

    private fun client(
        onLookup: () -> Unit = {},
        socketFactory: SocketFactory = SocketFactory.getDefault()
    ): OverpassClient {
        val dns = Dns { hostname ->
            onLookup()
            listOf(InetAddress.getByName(hostname))
        }
        val httpClient = OkHttpClient.Builder()
            .dns(dns)
            .socketFactory(socketFactory)
            .readTimeout(SHARED_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
        return client(httpClient, server.url("/api/interpreter").toString())
    }

    private fun client(httpClient: OkHttpClient, endpointUrl: String): OverpassClient = OverpassClient(
        httpClient = httpClient,
        tileNetworkPolicy = policy,
        retryDeadline = deadline,
        endpointUrl = endpointUrl
    )

    private companion object {
        /** What the app's manifest client, the one Overpass is asked through, waits for a read. */
        const val SHARED_READ_TIMEOUT_SECONDS = 20L

        const val SERVER_TIMEOUT_SECONDS = 25

        /** The whole of the query's 25 seconds, after the 15 the server may hold it in its queue. */
        const val LATEST_ANSWER_SECONDS = 40L
        const val PAST_THE_WAIT_SECONDS = 61L
        const val HALF_ANSWER_BYTES = 64 * 1024
        const val QUERY = "[out:json];node(1);out;"
        val ONLINE_UNMETERED = TileNetworkConditions(isOnline = true, isMetered = false, isDataSaverEnabled = false)
        val METERED_DATA_SAVER = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
    }
}
