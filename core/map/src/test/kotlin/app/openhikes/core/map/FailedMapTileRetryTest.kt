package app.openhikes.core.map

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.data.ReliefHeightsAnswer
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ReliefHeights
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TileNetworkDecision
import app.openhikes.core.model.TileNetworkPolicyEvaluator
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileArchiveManifest
import app.openhikes.core.network.BrowsedVectorTiles
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileArchivesManager
import app.openhikes.core.network.VectorTileManifestDataSource
import app.openhikes.core.network.VectorTileNetworkClient
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.maplibre.compose.resource.MapResourceLoad
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The live map's four kinds of source after a short fault: the server turns requests away and then
 * answers them again, the phone counts as online throughout, and nobody touches the map.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FailedMapTileRetryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tile = TileCoordinate(zoomLevel = 14, x = 8_550, y = 5_800)

    @Test
    fun aBasemapTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = Fault(this)
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun anExtrasTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = Fault(this)
        val source = FakeVectorSource(this, fault.extras.askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun aNameTileIsDrawnOnceItsServerAnswersAgain() = runTest {
        val fault = Fault(this)
        val source = FakeVectorSource(this, fault.names().askedAgainBy(fault.retries))
        assertDrawnAfterShortFault(fault, source)
    }

    @Test
    fun aNameTileDrawnWithoutItsExtrasIsReplacedOnceTheyCanBeRead() = runTest {
        val fault = Fault(this)
        fault.answer = { url -> if ("extras" in url) SERVER_ERROR else OK }
        val names = fault.names()
        val source = FakeVectorSource(this, names.askedAgainBy(fault.retries))
        backgroundScope.launch {
            fault.retries.whileOnScreen {
                names.extrasRetries.collectInvalidations(isTileVisible = { true }, onInvalidate = source::invalidate)
            }
        }

        source.show(tile)
        advanceBy(10.seconds)
        assertThat(source.answers).isEqualTo(1)

        fault.answer = { OK }
        advanceBy(2.minutes)
        assertThat(source.answers).isEqualTo(2)
        assertThat(fault.requests.filter { "extras" in it }).hasSize(2)

        advanceBy(30.minutes)
        assertThat(source.answers).isEqualTo(2)
    }

    @Test
    fun aReliefTileIsDrawnOnceItsSquaresCanBeRead() = runTest {
        val fault = Fault(this)
        val relief = fault.relief(readableOnline = { fault.answer("relief") == OK })
        fault.answer = { SERVER_ERROR }
        var drawn: MapResourceLoad? = null
        backgroundScope.launch { drawn = relief.loadUrl(RELIEF_URL) }

        advanceBy(10.seconds)
        assertThat(drawn).isNull()
        assertThat(fault.reliefReads).isEqualTo(1)

        fault.answer = { OK }
        advanceBy(2.minutes)
        assertThat(drawn).isInstanceOf(MapResourceLoad.Bytes::class.java)
        assertThat(fault.reliefReads).isEqualTo(2)

        advanceBy(30.minutes)
        assertThat(fault.reliefReads).isEqualTo(2)
    }

    @Test
    fun aServersRetryAfterIsWaitedOutEvenPastTheLongestDelay() = runTest {
        val fault = Fault(this)
        fault.answer = { SERVER_ERROR }
        fault.retryAfter = 10.minutes
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))

        source.show(tile)
        advanceBy(1.seconds)
        assertThat(fault.requests).hasSize(1)

        fault.answer = { OK }
        advanceBy(9.minutes)
        assertThat(fault.requests).hasSize(1)
        assertThat(source.drawn).isEmpty()

        advanceBy(1.minutes + 1.seconds)
        assertThat(fault.requests).hasSize(2)
        assertThat(source.drawn).containsExactly(tile)
    }

    @Test
    fun nothingIsAskedForWithDataSaverOn() = runTest {
        val fault = Fault(this)
        fault.answer = { SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)

        fault.policy.set(TileNetworkConditions(isOnline = true, isMetered = true, isDataSaverEnabled = true))
        fault.answer = { OK }
        advanceBy(30.minutes)

        assertThat(fault.requests).hasSize(1)
        // Left to the rule for a connection that comes back, which makes the sources anew.
        assertThat(source.failed).containsExactly(tile)
        fault.missing.connectionCameBack()
        assertThat(fault.missing.areDue.value).isTrue()
    }

    @Test
    fun aTileThatLeftTheViewIsNotAskedForAgain() = runTest {
        val fault = Fault(this)
        fault.answer = { SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)

        source.leave(tile)
        advanceBy(30.minutes)

        assertThat(fault.requests).hasSize(1)
    }

    @Test
    fun nothingIsAskedForWhileTheMapIsNotOnScreen() = runTest {
        val fault = Fault(this)
        fault.answer = { SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(fault.retries))
        source.show(tile)
        advanceBy(1.seconds)

        fault.onScreen.cancel()
        fault.answer = { OK }
        advanceBy(30.minutes)
        assertThat(fault.requests).hasSize(1)

        backgroundScope.launch { fault.retries.keepOnScreen() }
        testScheduler.runCurrent()
        assertThat(source.drawn).containsExactly(tile)
    }

    @Test
    fun aPictureOfTheMapHearsAtOnceThatATileFailed() = runTest {
        val fault = Fault(this)
        fault.answer = { SERVER_ERROR }
        val source = FakeVectorSource(this, fault.basemap.askedAgainBy(null))

        source.show(tile)
        testScheduler.runCurrent()

        assertThat(source.failed).containsExactly(tile)
    }

    /** Requests are turned away for ten seconds, as in the fault first seen on a device. */
    private fun TestScope.assertDrawnAfterShortFault(fault: Fault, source: FakeVectorSource) {
        fault.answer = { throw IOException("Connection refused") }
        source.show(tile)
        advanceBy(10.seconds)
        assertThat(source.drawn).isEmpty()
        val duringTheFault = fault.requests.size

        fault.answer = { OK }
        advanceBy(45.seconds)
        // The archive's pause has not run out.
        assertThat(fault.requests).hasSize(duringTheFault)

        advanceBy(15.seconds)
        assertThat(source.drawn).containsExactly(tile)
        assertThat(source.failed).isEmpty()

        val toDrawIt = fault.requests.size
        advanceBy(30.minutes)
        assertThat(fault.requests).hasSize(toDrawIt)
    }

    private fun TestScope.advanceBy(duration: Duration) {
        testScheduler.advanceTimeBy(duration)
        testScheduler.runCurrent()
    }

    /** The app's own providers and network client over a server that [answer]s as told. */
    private inner class Fault(scope: TestScope) {
        var answer: (String) -> Int = { OK }
        var retryAfter: Duration? = null
        val requests = mutableListOf<String>()
        var reliefReads = 0
        val policy = SwitchedPolicy()
        val missing = MissingMapTiles()

        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(scope.testScheduler.currentTime)
        }
        val retries = LiveMapTileRetries(clock)
        val onScreen: Job = scope.backgroundScope.launch { retries.keepOnScreen() }

        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            val code = answer(url)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .apply { retryAfter?.let { header("Retry-After", it.inWholeSeconds.toString()) } }
                .body(MapboxVectorTile.encode(MapboxVectorTile(emptyMap())).plus(EMPTY_LAYER).toResponseBody())
                .build()
        }.build()

        private val client = VectorTileNetworkClient(
            okHttpClient = http,
            archivesManager = VectorTileArchivesManager(
                manifestDataSource = object : VectorTileManifestDataSource {
                    override suspend fun fetchManifest(): VectorTileArchiveManifest = error("Not asked for here")
                },
                tileNetworkPolicy = policy,
                clock = clock,
                serverBaseUrl = "https://tiles.example",
                stateFile = folder.root.resolve("archives.json"),
                ioDispatcher = dispatcher
            ),
            tileNetworkPolicy = policy,
            browsedTiles = BrowsedVectorTiles(folder.newFolder("browsed"), clock),
            clock = clock,
            ioDispatcher = dispatcher,
            applicationScope = scope.backgroundScope
        )

        val basemap = OpenHikesBasemapTileProvider(NoOfflineArchives, client, KeptVectorTiles.None).notingIn(missing)
        val extras = OpenHikesExtrasTileProvider(NoOfflineArchives, client, KeptVectorTiles.None).notingIn(missing)

        fun names() = OpenHikesLabelTileProviderFactory(policy, dispatcher).create(
            basemapProvider = basemap,
            extrasProvider = extras,
            extrasMinZoom = 4,
            extrasMaxZoom = 14,
            spec = OpenHikesLabelSpec("en", DistanceUnit.METRIC, Locale.US),
            nowMs = clock::monotonicMillis
        )

        fun relief(readableOnline: () -> Boolean) = OpenHikesReliefResourceProvider(
            reliefSquaresSource = object : ReliefSquaresSource {
                override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
                    reliefReads++
                    return if (allowNetwork && readableOnline()) {
                        ReliefHeightsAnswer.Heights(slope(tile))
                    } else {
                        ReliefHeightsAnswer.Unavailable(partial = null)
                    }
                }

                override suspend fun heldHeights(tile: TileAddress) = ReliefHeightsAnswer.Unavailable(partial = null)

                override suspend fun holdsSquares(tile: TileAddress): Boolean = false
            },
            renderer = OpenHikesReliefTileRenderer(),
            tileNetworkPolicy = policy,
            missingTiles = MissingReliefTiles(),
            retries = retries,
            defaultDispatcher = dispatcher
        )
    }

    /**
     * A custom vector source as MapLibre Native runs one: a request runs until it is answered or the
     * tile leaves the view, a tile that failed is not asked for again, by an invalidation either, and
     * one that was answered stays drawn until its replacement arrives.
     */
    private class FakeVectorSource(private val scope: TestScope, private val provider: VectorTileProvider) {
        val drawn = mutableSetOf<TileCoordinate>()
        val failed = mutableSetOf<TileCoordinate>()
        var answers = 0
        private val requests = mutableMapOf<TileCoordinate, Job>()

        fun show(tile: TileCoordinate) {
            requests[tile] = scope.backgroundScope.launch {
                try {
                    provider.loadTile(tile)
                    drawn += tile
                    answers++
                } catch (_: IOException) {
                    failed += tile
                }
            }
        }

        fun leave(tile: TileCoordinate) {
            requests.remove(tile)?.cancel()
        }

        fun invalidate(tile: TileCoordinate) {
            if (tile in drawn) show(tile)
        }
    }

    private class SwitchedPolicy : TileNetworkPolicy {
        override val conditions = MutableStateFlow(TileNetworkConditions(isOnline = true))
        private val allowed = MutableStateFlow(true)
        override val allowsInteractiveRequests: StateFlow<Boolean> = allowed

        fun set(next: TileNetworkConditions) {
            conditions.value = next
            allowed.value = decide(TileNetworkPurpose.INTERACTIVE).isAllowed
        }

        override fun decide(purpose: TileNetworkPurpose): TileNetworkDecision =
            TileNetworkPolicyEvaluator.evaluate(purpose, conditions.value)
    }

    private object NoOfflineArchives : OfflineTileArchiveSource {
        override val archiveRevision = MutableStateFlow(1L)
        override val maximumBasemapZoom = MutableStateFlow(0)
        override val maximumExtrasZoom = MutableStateFlow(0)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }

    private companion object {
        const val OK = 200
        const val SERVER_ERROR = 503
        const val RELIEF_URL = "openhikes-relief://shade/light/r1_g0/14/8550/5800.png"

        /** One layer named "x" with no features: a tile that is not empty and draws nothing. */
        val EMPTY_LAYER = byteArrayOf(0x1A, 0x05, 0x0A, 0x01, 0x78, 0x78, 0x02)

        fun slope(tile: TileAddress): ReliefHeights {
            val side = 32
            val margin = 4
            val width = side + 2 * margin
            val values = FloatArray(width * width) { index -> 1100f - (index / width) * 12f }
            return ReliefHeights(
                tile = tile,
                side = side,
                margin = margin,
                heights = values,
                broad = values.copyOf(),
                metersPerSample = FloatArray(width) { 10f }
            )
        }
    }
}
