package app.openhikes.core.network

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Before
import org.junit.Test

class CancellableOkHttpCallTest {
    private lateinit var server: MockWebServer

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
    fun cancelsBlockedCallBeforeHeadersWithoutOpeningGateOrWaitingForTimeout() = runBlocking {
        val canceled = AtomicBoolean(false)
        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallBeforeHeaders().use { stalled ->
                val client = longTimeoutClient(canceled)
                val request = Request.Builder().url(stalled.url("/headers-stalled")).build()

                val job = async(ioDispatcher) {
                    client.executeCancellably(request) { response -> response.body.string() }
                }
                assertThat(stalled.started.await(5, TimeUnit.SECONDS)).isTrue()
                job.cancel()
                val failure = withTimeout(5_000L) {
                    runCatching { job.await() }.exceptionOrNull()
                }
                assertThat(failure).isInstanceOf(CancellationException::class.java)
                assertThat(canceled.get()).isTrue()
            }
        }
    }

    @Test
    fun cancelsBlockedCallMidwayThroughBodyWithoutOpeningGateOrWaitingForTimeout() = runBlocking {
        val firstChunkRead = CountDownLatch(1)
        val canceled = AtomicBoolean(false)
        val firstChunk = "first-chunk".encodeToByteArray()

        StalledHttpServer.withTestIoDispatcher { ioDispatcher ->
            StalledHttpServer.stallMidBody(firstChunk, firstChunk.size + 64).use { stalled ->
                val client = longTimeoutClient(canceled)
                val request = Request.Builder().url(stalled.url("/body-stalled")).build()

                val job = async(ioDispatcher) {
                    client.executeCancellably(request) { response ->
                        val input = response.body.byteStream()
                        val buffer = ByteArray(firstChunk.size)
                        var readTotal = 0
                        while (readTotal < firstChunk.size) {
                            val n = input.read(buffer, readTotal, firstChunk.size - readTotal)
                            if (n <= 0) break
                            readTotal += n
                        }
                        firstChunkRead.countDown()
                        input.read()
                    }
                }
                assertThat(firstChunkRead.await(5, TimeUnit.SECONDS)).isTrue()
                job.cancel()
                val failure = withTimeout(5_000L) {
                    runCatching { job.await() }.exceptionOrNull()
                }
                assertThat(failure).isInstanceOf(CancellationException::class.java)
                assertThat(canceled.get()).isTrue()
            }
        }
    }

    @Test
    fun normalCompletionDoesNotCancelCallAndIoFailureRemainsIoException() = runBlocking {
        val canceled = AtomicBoolean(false)
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        server.enqueue(MockResponse.Builder().code(503).body("busy").build())
        val client = longTimeoutClient(canceled)

        val body = client.executeCancellably(Request.Builder().url(server.url("/ok")).build()) { response ->
            response.body.string()
        }
        assertThat(body).isEqualTo("ok")
        assertThat(canceled.get()).isFalse()

        val failure = runCatching {
            client.executeCancellably(Request.Builder().url(server.url("/fail")).build()) { response ->
                throw IOException("HTTP ${response.code}")
            }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(canceled.get()).isFalse()
    }

    private fun longTimeoutClient(canceled: AtomicBoolean): OkHttpClient = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .eventListener(
            object : EventListener() {
                override fun canceled(call: Call) {
                    canceled.set(true)
                }
            }
        )
        .build()
}
