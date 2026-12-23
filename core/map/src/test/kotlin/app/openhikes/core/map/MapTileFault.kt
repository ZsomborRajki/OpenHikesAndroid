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
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Locale
import kotlin.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

/** The app's own providers and network client over a server that [answer]s as told. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MapTileFault(scope: TestScope, folder: File) {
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
    val inSight: Job = scope.backgroundScope.launch { retries.keepInSight() }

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
            stateFile = folder.resolve("archives.json"),
            ioDispatcher = dispatcher,
            applicationScope = scope.backgroundScope
        ),
        tileNetworkPolicy = policy,
        browsedTiles = BrowsedVectorTiles(folder.resolve("browsed"), clock),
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

    private val noSquares = object : ReliefSquaresSource {
        override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer = heldHeights(tile)

        override suspend fun heldHeights(tile: TileAddress): ReliefHeightsAnswer =
            ReliefHeightsAnswer.Unavailable(partial = null)

        override suspend fun holdsSquares(tile: TileAddress): Boolean = false
    }

    fun contours() = OpenHikesReliefContourTileProviderFactory(noSquares, policy, MissingReliefTiles(), dispatcher)

    fun relief(
        unavailable: (TileAddress) -> ReliefHeightsAnswer = { ReliefHeightsAnswer.Unavailable(partial = null) },
        readableOnline: () -> Boolean
    ) = OpenHikesReliefResourceProvider(
        reliefSquaresSource = object : ReliefSquaresSource {
            override suspend fun heights(tile: TileAddress, allowNetwork: Boolean): ReliefHeightsAnswer {
                reliefReads++
                return if (allowNetwork && readableOnline()) {
                    ReliefHeightsAnswer.Heights(slope(tile))
                } else {
                    unavailable(tile)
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

    companion object {
        const val OK = 200
        const val SERVER_ERROR = 503

        /** One layer named "x" with no features: a tile that is not empty and draws nothing. */
        private val EMPTY_LAYER = byteArrayOf(0x1A, 0x05, 0x0A, 0x01, 0x78, 0x78, 0x02)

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

/**
 * A custom vector source as MapLibre Native runs one: a request runs until it is answered or the
 * tile leaves the view, a tile that failed is not asked for again, by an invalidation either, and
 * one that was answered stays drawn until its replacement arrives.
 */
internal class FakeVectorSource(private val scope: TestScope, private val provider: VectorTileProvider) {
    val drawn = mutableSetOf<TileCoordinate>()
    val failed = mutableSetOf<TileCoordinate>()
    var answers = 0

    /** The tiles asked for and neither answered, failed, nor left. */
    val waiting: Set<TileCoordinate> get() = requests.filterValues { it.isActive }.keys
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

internal class SwitchedPolicy : TileNetworkPolicy {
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
