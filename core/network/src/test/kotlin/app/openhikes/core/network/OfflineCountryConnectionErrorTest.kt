package app.openhikes.core.network

import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.model.AppBuildInfo
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.network.di.NetworkProvidesModule
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Which failures of a country transfer [HttpOfflineCountryServer] calls worth another try. */
class OfflineCountryConnectionErrorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val payload = ByteArray(64) { (it + 10).toByte() }
    private val prefix = payload.copyOfRange(0, 16)
    private val file = OfflineCountryFile(
        role = OfflineFileRole.BASEMAP,
        path = "countries/AT-20261117.pmtiles",
        byteCount = payload.size.toLong(),
        sha256 = OfflineCountryDigest.sha256Hex(payload),
        minimumZoom = 0,
        maximumZoom = 14
    )
    private val partial by lazy { File(tempFolder.root, "AT-20261117.pmtiles.part").apply { writeBytes(prefix) } }
    private val destination by lazy { File(tempFolder.root, "AT-20261117.pmtiles") }
    private lateinit var server: MockWebServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        baseUrl = server.url("/").toString()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun everyServerErrorIsWorthAnotherTryAndCarriesItsRetryAfter() = runTest {
        for (code in listOf(500, 502, 503, 504)) {
            server.enqueue(MockResponse.Builder().code(code).addHeader("Retry-After", "7200").build())
            val failure = downloadFailure()

            assertWithMessage("$code").that(failure).isInstanceOf(OfflineConnectionException::class.java)
            assertThat((failure as OfflineConnectionException).retryAfter).isEqualTo("7200")
            assertThat(partial.readBytes()).isEqualTo(prefix)
        }
    }

    @Test
    fun aConnectionThatBreaksOffKeepsWhatCameDownAndIsWorthAnotherTry() = runTest {
        // Cut short of its declared length, as a reset connection is.
        server.enqueue(
            rangeAnswer().body(Buffer().write(payload, 16, 48)).onResponseBody(SocketEffect.CloseSocket()).build()
        )
        val reset = downloadFailure()
        assertThat(reset).isInstanceOf(OfflineConnectionException::class.java)
        assertThat((reset as OfflineConnectionException).retryAfter).isNull()
        val kept = partial.readBytes()
        assertThat(kept).isEqualTo(payload.copyOfRange(0, kept.size))
        assertThat(kept.size).isAtLeast(prefix.size)

        // The same with no declared length: the body simply ends early.
        partial.writeBytes(prefix)
        server.enqueue(rangeAnswer().chunkedBody(Buffer().write(payload, 16, 8), maxChunkSize = 8).build())
        assertThat(downloadFailure()).isInstanceOf(OfflineConnectionException::class.java)
        assertThat(partial.readBytes()).isEqualTo(payload.copyOfRange(0, 24))
    }

    @Test
    fun noAnswerAtAllIsWorthAnotherTry() = runTest {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        assertThat(downloadFailure()).isInstanceOf(OfflineConnectionException::class.java)

        server.close()
        assertThat(downloadFailure()).isInstanceOf(OfflineConnectionException::class.java)
        assertThat(partial.readBytes()).isEqualTo(prefix)
    }

    @Test
    fun refusalsIgnoredRangesAndBodiesThatAddNothingAreFinal() = runTest {
        val finalAnswers = mapOf(
            "404" to MockResponse.Builder().code(404).addHeader("Retry-After", "60").build(),
            "416" to MockResponse.Builder().code(416).build(),
            "429" to MockResponse.Builder().code(429).addHeader("Retry-After", "60").build(),
            "ignored range" to MockResponse.Builder().code(200).body(Buffer().write(payload)).build(),
            "wrong start" to MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 0-63/64").body(Buffer().write(payload)).build(),
            "no bytes" to rangeAnswer().chunkedBody(Buffer(), maxChunkSize = 8).build()
        )
        for ((name, answer) in finalAnswers) {
            server.enqueue(answer)
            val failure = downloadFailure()

            assertWithMessage(name).that(failure).isInstanceOf(IOException::class.java)
            assertWithMessage(name).that(failure).isNotInstanceOf(OfflineConnectionException::class.java)
            assertThat(partial.readBytes()).isEqualTo(prefix)
        }
    }

    @Test
    fun aDiskThatTakesNoMoreIsFinal() = runTest {
        // A folder in the partial file's place: the answer is fine and only the write fails.
        assertThat(partial.delete()).isTrue()
        assertThat(partial.mkdirs()).isTrue()
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(payload)).build())
        val failure = downloadFailure()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure).isNotInstanceOf(OfflineConnectionException::class.java)
    }

    @Test
    fun aBusyServerIsAskedOnceAndItsRetryAfterReachesTheDownloadAsItWasSent() = runTest {
        // OkHttp would ask again at once after 0, and throw a NumberFormatException on the one beyond an Int.
        val client = NetworkProvidesModule.provideDownloadOkHttpClient(AppBuildInfo("1.0", 1))
        val sent = listOf("0", "2147483648", "7200", "Tue, 17 Nov 2026 08:00:00 GMT", null)
        val outcomes = sent.map { retryAfter ->
            val requestsBefore = server.requestCount
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(503)
                    .apply { retryAfter?.let { addHeader("Retry-After", it) } }
                    .build()
            }
            val failure = downloadFailure(client)
            val received = (failure as? OfflineConnectionException)?.retryAfter
            Triple(failure?.javaClass, received, server.requestCount - requestsBefore)
        }

        assertThat(outcomes)
            .containsExactlyElementsIn(sent.map { Triple(OfflineConnectionException::class.java, it, 1) })
            .inOrder()
    }

    private fun rangeAnswer(): MockResponse.Builder =
        MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 16-63/64")

    private suspend fun TestScope.downloadFailure(
        client: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
    ): Throwable? {
        val countryServer = HttpOfflineCountryServer(
            manifestClient = client,
            downloadClient = client,
            serverBaseUrl = baseUrl,
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )
        return runCatching { countryServer.downloadFile(file, partial, destination) {} }.exceptionOrNull()
    }
}
