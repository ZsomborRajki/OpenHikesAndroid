package app.openhikes.core.network

import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.model.VectorTileSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

/** What the tile server's answers mean for every set of squares, and when a square is asked for again. */
@OptIn(ExperimentalCoroutinesApi::class)
class SquareArchiveServerTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private val clock = TestClock(Instant.parse("2026-12-01T08:00:00Z"))
    private val conditions = MutableStateFlow(TileNetworkConditions(isOnline = true))
    private val kept = mutableListOf<String>()
    private var connectionFault: (() -> Unit)? = null
    private var whileAsking: (() -> Unit)? = null
    private var whileReadingManifest: (() -> Unit)? = null
    private var manifestReads = 0

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("square-archive-server-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun aSquareIsDecodedAndKeptAsItWasSent() = runTest {
        answerWith(200, body = "square")

        assertThat(archives().read(HERE)).isEqualTo(SquareAnswer.Found("square"))
        assertThat(kept).containsExactly("square")
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/$ARCHIVE/$HERE")
    }

    @Test
    fun groundWithNothingOnItIsKeptAsEmpty() = runTest {
        val archives = archives()
        answerWith(204)
        answerWith(200, body = "")

        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found(EMPTY_SQUARE))
        assertThat(archives.read(THERE)).isEqualTo(SquareAnswer.Found(EMPTY_SQUARE))
        // An empty square written out, as older versions kept them, is kept as an empty file too.
        answerWith(200, body = EMPTY_SQUARE)
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found(EMPTY_SQUARE))
        assertThat(kept).containsExactly("", "", "")
    }

    @Test
    fun aMissingSquareIsAFailureThatIsNotKeptAndIsAskedForAgainAfterAMinute() = runTest {
        val archives = archives()
        answerWith(404)

        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(kept).isEmpty()

        // However often it is asked for, by a map that moves or a recording that goes on.
        clock.advanceBy(Duration.ofMillis(SquareArchiveServer.FAILED_RETRY_MILLIS - 1L))
        repeat(5) { assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE) }
        assertThat(server.requestCount).isEqualTo(1)

        answerWith(200, body = "elsewhere")
        assertThat(archives.read(THERE)).isEqualTo(SquareAnswer.Found("elsewhere"))

        clock.advanceBy(Duration.ofMillis(1L))
        answerWith(200, body = "back")
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("back"))
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun aMissingSquareIsAskedOfANewArchiveAtOnce() = runTest {
        val manager = archivesManager()
        val archives = archives(manager)
        answerWith(404)
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)

        manager.adopt(manifest(NEXT_ARCHIVE, revision = 101))
        answerWith(200, body = "back")

        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("back"))
    }

    @Test
    fun aServerErrorIsAskedAboutAgainAtOnceUnlessEveryFailureIsLeftAlone() = runTest {
        val archives = archives()
        val unprompted = archives(leavesEveryFailure = true)
        answerWith(500)
        answerWith(200, body = "back")
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("back"))

        answerWith(500)
        assertThat(unprompted.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(unprompted.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun aDroppedConnectionIsOfflineOnlyWhenTheNetworkWentWithIt() = runTest {
        val archives = archives()
        var attempts = 0
        connectionFault = { attempts++ }
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)

        connectionFault = {
            attempts++
            conditions.value = TileNetworkConditions(isOnline = false)
        }
        assertThat(archives.read(HERE)).isEqualTo(OFFLINE)
        assertThat(attempts).isEqualTo(2)
    }

    @Test
    fun aSquareLostWithTheNetworkIsAskedForAsSoonAsItIsBack() = runTest {
        val archives = archives(leavesEveryFailure = true)
        connectionFault = { conditions.value = TileNetworkConditions(isOnline = false) }
        assertThat(archives.read(HERE)).isEqualTo(OFFLINE)

        connectionFault = null
        conditions.value = TileNetworkConditions(isOnline = true)
        answerWith(200, body = "back")

        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("back"))
    }

    @Test
    fun aRateLimitHoldsEverySquareForItsRetryAfter() = runTest {
        val waits = mapOf(
            "120" to Duration.ofSeconds(120),
            "Tue, 01 Dec 2026 08:05:00 GMT" to Duration.ofMinutes(5),
            "86400" to Duration.ofMillis(RetryAfterParser.MAX_DELAY_MILLIS),
            null to Duration.ofMillis(SquareArchiveServer.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS),
            "soon" to Duration.ofMillis(SquareArchiveServer.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS)
        )
        for ((retryAfter, wait) in waits) {
            clock.set(Instant.parse("2026-12-01T08:00:00Z"))
            val archives = archives()
            answerWith(429, retryAfter = retryAfter)
            assertThat(archives.read(HERE)).isEqualTo(RATE_LIMITED)
            val asked = server.requestCount

            clock.advanceBy(wait.minusMillis(1L))
            assertThat(archives.read(THERE)).isEqualTo(RATE_LIMITED)
            assertThat(server.requestCount).isEqualTo(asked)

            clock.advanceBy(Duration.ofMillis(1L))
            answerWith(204)
            assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found(EMPTY_SQUARE))
        }
    }

    @Test
    fun aServerThatIsDownHoldsEverySquareOnlyWhenItSaysForHowLong() = runTest {
        val archives = archives()
        answerWith(503)
        answerWith(503, retryAfter = "120")
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)

        assertThat(archives.read(THERE)).isEqualTo(RATE_LIMITED)
        assertThat(server.requestCount).isEqualTo(2)

        clock.advanceBy(Duration.ofSeconds(120L))
        answerWith(204)
        assertThat(archives.read(THERE)).isEqualTo(SquareAnswer.Found(EMPTY_SQUARE))
    }

    /** OkHttp left to itself asks again at once for the first, and throws for the second. */
    @Test
    fun aServerThatIsDownIsAskedOnceWhateverDelayItNames() = runTest {
        val archives = archives()
        answerWith(503, retryAfter = "0")
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(archives.pauseRemainingMillis()).isEqualTo(0L)

        answerWith(503, retryAfter = "99999999999")
        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(archives.pauseRemainingMillis()).isEqualTo(RetryAfterParser.MAX_DELAY_MILLIS)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun aRetiredArchiveHasTheManifestReadAgainAndTheSquareAskedOfTheNextOne() = runTest {
        val archives = archives(archivesManager(refreshed = NEXT_ARCHIVE))
        answerWith(410)
        answerWith(200, body = "newer")

        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("newer"))
        assertThat(manifestReads).isEqualTo(1)
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/$ARCHIVE/$HERE")
        assertThat(server.takeRequest().url.encodedPath).isEqualTo("/$NEXT_ARCHIVE/$HERE")
    }

    @Test
    fun aRetiredArchiveWithNoSuccessorIsUncoveredAndLeftAloneForAMinute() = runTest {
        val archives = archives()
        answerWith(410)

        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Uncovered)
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Uncovered)
        assertThat(server.requestCount).isEqualTo(1)

        clock.advanceBy(Duration.ofMillis(SquareArchiveServer.FAILED_RETRY_MILLIS))
        answerWith(410)
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Uncovered)
        assertThat(manifestReads).isEqualTo(2)
        assertThat(kept).isEmpty()
    }

    @Test
    fun aSuccessorThatIsRetiredTooIsAFailure() = runTest {
        val archives = archives(archivesManager(refreshed = NEXT_ARCHIVE))
        answerWith(410)
        answerWith(410)

        assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
        assertThat(server.requestCount).isEqualTo(2)
    }

    /** What a reader that joined the read after the archive was replaced gets. */
    @Test
    fun aSquareThatFailsInAnArchiveReplacedMeanwhileIsAskedOfTheNewOneOnce() = runTest {
        val manager = archivesManager()
        val archives = archives(manager)
        whileAsking = { runBlocking { manager.adopt(manifest(NEXT_ARCHIVE, revision = 101)) } }
        answerWith(404)
        answerWith(200, body = "newer")
        assertThat(archives.read(HERE)).isEqualTo(SquareAnswer.Found("newer"))

        answerWith(500)
        assertThat(archives.read(THERE)).isEqualTo(UNAVAILABLE)
        assertThat(server.requestCount).isEqualTo(3)
        assertThat(manifestReads).isEqualTo(0)
    }

    @Test
    fun aBatchAsksTheNextArchiveOnceForEachSquareTheRetiredOneDidNotAnswer() = runTest {
        val answers = mapOf(
            "/$ARCHIVE/$HERE" to 404,
            "/$ARCHIVE/$THERE" to 410,
            "/$ARCHIVE/$BEYOND" to 204,
            "/$NEXT_ARCHIVE/$HERE" to 404,
            "/$NEXT_ARCHIVE/$THERE" to 500
        )
        val requested = answerEach(answers)
        val archives = archives(archivesManager(refreshed = NEXT_ARCHIVE))

        assertThat(readBatch(archives, BEYOND, HERE, THERE)).containsExactly(
            BEYOND,
            SquareAnswer.Found(EMPTY_SQUARE),
            HERE,
            UNAVAILABLE,
            THERE,
            UNAVAILABLE
        )
        assertThat(requested).containsExactlyElementsIn(answers.keys)
        assertThat(manifestReads).isEqualTo(1)
    }

    @Test
    fun aBatchAsksTheNextArchiveNothingTheNetworkPolicyRefusesByThen() = runTest {
        val requested = answerEach(mapOf("/$ARCHIVE/$HERE" to 404, "/$ARCHIVE/$THERE" to 410))
        whileReadingManifest = {
            conditions.value = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        }

        assertThat(readBatch(archives(archivesManager(refreshed = NEXT_ARCHIVE)), HERE, THERE).values.toSet())
            .containsExactly(DATA_SAVER)
        assertThat(requested).hasSize(2)
    }

    @Test
    fun nothingIsKeptForACallerCancelledWhileItsSquareIsDecoded() = runTest {
        val archives = archives()
        answerWith(200, body = "square")
        launch {
            val cancelling = SquareFormat(empty = EMPTY_SQUARE) { bytes ->
                coroutineContext.cancel()
                bytes.decodeToString()
            }
            archives.square(cancelling, TileNetworkPurpose.INTERACTIVE, keep = { kept += it.decodeToString() }) {
                "${it.trails?.archiveUrl}/$HERE"
            }
        }.join()

        assertThat(server.requestCount).isEqualTo(1)
        assertThat(kept).isEmpty()
    }

    @Test
    fun bytesThatAreNoSquareOrTooManyAreNeverKeptAndLeftAloneForAMinute() = runTest {
        val archives = archives()
        answerWith(200, body = UNREADABLE)
        answerWith(200, body = "x".repeat(SquareArchiveServer.MAXIMUM_SQUARE_BYTES.toInt() + 1))

        repeat(2) {
            assertThat(archives.read(HERE)).isEqualTo(UNAVAILABLE)
            assertThat(archives.read(THERE)).isEqualTo(UNAVAILABLE)
        }

        assertThat(server.requestCount).isEqualTo(2)
        assertThat(kept).isEmpty()
    }

    @Test
    fun nothingIsAskedForAgainstTheNetworkPolicyWhichIsNamedOrWithNoArchiveListed() = runTest {
        val unlisted = archives(archivesManager(archive = null))
        assertThat(unlisted.read(HERE)).isEqualTo(SquareAnswer.Uncovered)

        val archives = archives()
        conditions.value = TileNetworkConditions(isOnline = false)
        assertThat(archives.read(HERE)).isEqualTo(OFFLINE)
        conditions.value = TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true)
        assertThat(archives.read(HERE)).isEqualTo(DATA_SAVER)
        assertThat(archives.read(HERE, TileNetworkPurpose.SPECULATIVE)).isEqualTo(DATA_SAVER)
        // The phone is online and Data Saver is off, so what holds a prefetch back is neither.
        conditions.value = TileNetworkConditions(isOnline = true, isMetered = true)
        assertThat(archives.read(HERE, TileNetworkPurpose.SPECULATIVE)).isEqualTo(UNAVAILABLE)

        assertThat(server.requestCount).isEqualTo(0)
    }

    private suspend fun SquareArchiveServer.read(
        place: String,
        purpose: TileNetworkPurpose = TileNetworkPurpose.INTERACTIVE
    ): Any = square(FORMAT, purpose, keep = { kept += it.decodeToString() }) { source ->
        source.trails?.let { "${it.archiveUrl}/$place" }
    }.outageOrSelf()

    private suspend fun TestScope.readBatch(archives: SquareArchiveServer, vararg places: String): Map<String, Any> {
        val urlIn = { source: VectorTileSource, place: String -> source.trails?.let { "${it.archiveUrl}/$place" } }
        return archives.readAll(places.toList(), urlIn) { batch ->
            batch.associateWith { place ->
                async(UnconfinedTestDispatcher(testScheduler)) {
                    archives.square(FORMAT, TileNetworkPurpose.INTERACTIVE, keep = {}) { urlIn(it, place) }
                }
            }
        }.mapValues { (_, answer) -> answer.outageOrSelf() }
    }

    private fun SquareAnswer<String>.outageOrSelf(): Any = (this as? SquareAnswer.Failed)?.outage ?: this

    /** Answers each path with its status, and lists the paths asked for. */
    private fun answerEach(statuses: Map<String, Int>): List<String> {
        val requested = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested += request.target
                return MockResponse.Builder().code(statuses.getValue(request.target)).build()
            }
        }
        return requested
    }

    private suspend fun TestScope.archives(
        manager: VectorTileArchivesManager? = null,
        leavesEveryFailure: Boolean = false
    ): SquareArchiveServer = SquareArchiveServer(
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            connectionFault?.let { fault ->
                fault()
                throw IOException("dropped")
            }
            whileAsking?.invoke()
            chain.proceed(chain.request())
        }.keepRetryAfterFromOkHttp().build(),
        archivesManager = manager ?: archivesManager(),
        tileNetworkPolicy = policy,
        clock = clock,
        leavesEveryFailure = leavesEveryFailure
    )

    private suspend fun TestScope.archivesManager(
        archive: String? = ARCHIVE,
        refreshed: String? = archive
    ): VectorTileArchivesManager = VectorTileArchivesManager(
        manifestDataSource = object : VectorTileManifestDataSource {
            override suspend fun fetchManifest(): VectorTileArchiveManifest {
                manifestReads++
                whileReadingManifest?.invoke()
                return manifest(refreshed, revision = 101)
            }
        },
        tileNetworkPolicy = policy,
        clock = clock,
        serverBaseUrl = server.url("/").toString().trimEnd('/'),
        stateFile = File(Files.createTempDirectory(tempDir.toPath(), "archives").toFile(), "archives.json"),
        ioDispatcher = UnconfinedTestDispatcher(),
        applicationScope = backgroundScope
    ).also { it.adopt(manifest(archive, revision = 100)) }

    private val policy = object : TileNetworkPolicy {
        override val conditions: StateFlow<TileNetworkConditions> = this@SquareArchiveServerTest.conditions
        override val allowsInteractiveRequests: StateFlow<Boolean> = MutableStateFlow(true)
        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    private fun answerWith(code: Int, body: String? = null, retryAfter: String? = null) {
        val response = MockResponse.Builder().code(code)
        body?.let(response::body)
        retryAfter?.let { response.addHeader("Retry-After", it) }
        server.enqueue(response.build())
    }

    private companion object {
        const val ARCHIVE = "trails-20261122-00"
        const val NEXT_ARCHIVE = "trails-20261201-11"
        const val HERE = "11/771/550.bin"
        const val THERE = "11/772/550.bin"
        const val BEYOND = "11/773/550.bin"
        const val EMPTY_SQUARE = "nothing here"
        const val UNREADABLE = "?"
        val OFFLINE = SquareOutage.OFFLINE
        val DATA_SAVER = SquareOutage.DATA_SAVER
        val RATE_LIMITED = SquareOutage.RATE_LIMITED
        val UNAVAILABLE = SquareOutage.UNAVAILABLE

        val FORMAT = SquareFormat(
            empty = EMPTY_SQUARE,
            decode = { bytes -> bytes.decodeToString().takeIf { it != UNREADABLE } }
        )

        fun manifest(trails: String?, revision: Int) = VectorTileArchiveManifest(
            version = 1,
            revision = revision,
            basemaps = listOf(
                VectorTileArchiveManifest.BasemapArchive("planet-20261201", schema = 4, maximumZoom = 15)
            ),
            trails = listOfNotNull(trails).map {
                VectorTileArchiveManifest.SquareArchive(it, generation = 1, zoom = 11)
            }
        )
    }
}
